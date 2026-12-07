param([switch]$InspectOnly)
$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$wireLine = [Console]::In.ReadLine()
if (-not $wireLine) { exit 2 }
$request = $wireLine | ConvertFrom-Json
$platformBin = [string]$request.platformBin
$fileMode = [bool]$request.fileMode
$manageCluster = -not $fileMode -and -not [bool]$request.unsafe
$threadCount = $null
if ($null -ne $request.threads) {
    $threadCount = [int]$request.threads
    if ($threadCount -lt 1 -or $threadCount -gt 256) { throw 'Число потоков ibcmd должно быть от 1 до 256.' }
}
function Emit($value) {
    [Console]::Out.WriteLine(($value | ConvertTo-Json -Depth 12 -Compress))
    [Console]::Out.Flush()
}
$env:PATH = $platformBin + ';' + $env:PATH
Set-Location -LiteralPath $platformBin
Add-Type -TypeDefinition ([IO.File]::ReadAllText((Join-Path $PSScriptRoot 'ComConnector.cs')))
$leaseServer = ([string]$request.sqlServer).ToLowerInvariant()
if ($leaseServer -in @('localhost','127.0.0.1','.', '(local)', $env:COMPUTERNAME.ToLowerInvariant())) {
    $leaseServer = $env:COMPUTERNAME.ToLowerInvariant()
}
$leaseKey = $leaseServer + '|' + ([string]$request.sqlDatabase).ToLowerInvariant()
if ($fileMode) { $leaseKey = 'file|' + [IO.Path]::GetFullPath([string]$request.filePath).TrimEnd('\').ToLowerInvariant() }
$lease = [EdtIbcmdComConnector]::AcquireLease($leaseKey)
$connector = $null
$agent = $null
$cluster = $null
$workingProcess = $null
if ($manageCluster) {
$connector = [EdtIbcmdComConnector]::Create((Join-Path $platformBin 'comcntr.dll'))
$agent = $connector.ConnectAgent([string]$request.agentAddress)
$cluster = @($agent.GetClusters()) | Where-Object { $_.MainPort -eq [int]$request.clusterPort } | Select-Object -First 1
if ($null -eq $cluster) { throw 'Указанный кластер не найден у агента.' }
$null = $agent.Authenticate($cluster, [string]$request.clusterUser, [string]$request.clusterPassword)
$workingProcess = @($agent.GetWorkingProcesses($cluster)) | Where-Object { $_.Running } | Select-Object -First 1
if ($null -eq $workingProcess) { throw 'У кластера нет доступного рабочего процесса.' }
}
$worker = $null
function ConnectWorker {
    if ($null -ne $script:worker) { return }
    $script:worker = $connector.ConnectWorkingProcess($workingProcess.HostName + ':' + $workingProcess.MainPort)
    $null = $script:worker.AuthenticateAdmin([string]$request.clusterUser, [string]$request.clusterPassword)
    $null = $script:worker.AddAuthentication([string]$request.infobaseUser, [string]$request.infobasePassword)
}
function ReleaseWorker {
    if ($null -ne $script:worker) {
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($script:worker)
        $script:worker = $null
    }
    if ($manageCluster) {
        [GC]::Collect()
        [GC]::WaitForPendingFinalizers()
    }
}
function ReleaseInfo($info) {
    if ($null -ne $info -and [Runtime.InteropServices.Marshal]::IsComObject($info)) {
        [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($info)
    }
}
$snapshot = $null
$changed = $false
$detached = $false
$cancelled = $false
$inputTask = [EdtIbcmdComConnector]::ReadLineAsync()

function TargetInfo {
    ConnectWorker
    return @($worker.GetInfoBases()) | Where-Object { $_.Name -ceq [string]$request.infobaseName } | Select-Object -First 1
}
function ShortInfo {
    return @($agent.GetInfoBases($cluster)) | Where-Object { $_.Name -ceq [string]$request.infobaseName } | Select-Object -First 1
}
function HasSessions {
    $sessions = $agent.GetInfoBaseSessions($cluster, (ShortInfo))
    return @($sessions | Where-Object { $null -ne $_ }).Count -gt 0
}
function CanonicalSqlServer([string]$value) {
    $value = $value.Trim().ToLowerInvariant()
    if ($value -in @('localhost','127.0.0.1','.', '(local)', $env:COMPUTERNAME.ToLowerInvariant())) { return 'localhost' }
    return $value
}
function ReadSnapshot($info) {
    $values = [ordered]@{}
    foreach ($property in ($info | Get-Member -MemberType Property)) {
        if ($property.Definition -notmatch '\{set\}') { continue }
        $value = $info.($property.Name)
        if ($value -is [datetime]) { $value = $value.ToString('o') }
        $values[$property.Name] = $value
    }
    return $values
}
function SetSnapshot($info, $values) {
    foreach ($property in $values.PSObject.Properties) {
        $value = $property.Value
        if ($property.Name -in @('DeniedFrom','DeniedTo')) { $value = [datetime]$value }
        $info.($property.Name) = $value
    }
}
function RestoreTarget {
    if (-not $changed) { return }
    ConnectWorker
    $current = TargetInfo
    if ($null -eq $current) {
        $restored = $worker.CreateInfoBaseInfo()
        SetSnapshot $restored $snapshot
        if (-not $restored.Locale) { $restored.Locale = 'ru' }
        # 0 means use the existing SQL database. It NEVER creates or drops a database.
        $null = $worker.CreateInfoBase($restored, 0)
        $script:detached = $false
    } else {
        if ($current.DBName -cne $snapshot.DBName -or $current.DBServerName -cne $snapshot.DBServerName) {
            throw 'Регистрация ИБ уже существует с другой SQL-целью. Автоматическая замена запрещена.'
        }
        SetSnapshot $current $snapshot
        $null = $worker.UpdateInfoBase($current)
    }
    $check = TargetInfo
    if ($null -eq $check -or $check.DBName -cne $snapshot.DBName -or $check.DBServerName -cne $snapshot.DBServerName) {
        throw 'Не удалось подтвердить восстановление регистрации ИБ.'
    }
    $script:changed = $false
}
function QuoteArgument([string]$value) {
    return '"' + ([regex]::Replace(([regex]::Replace($value, '(\\*)"', '$1$1\"')), '(\\+)$', '$1$1')) + '"'
}
function CheckCancellation {
    if ($script:inputTask.IsCompleted) {
        $line = $script:inputTask.GetAwaiter().GetResult()
        if ($null -eq $line) { $script:cancelled = $true; return }
        $control = $line | ConvertFrom-Json
        if ($control.action -ne 'cancel') { throw 'Нарушен порядок команд инициализации.' }
        $script:cancelled = $true
        $script:inputTask = [EdtIbcmdComConnector]::ReadLineAsync()
    }
}
function RunIbcmd([string[]]$commandArguments, [string]$stage, [int]$readTimeoutSeconds = 0) {
    if ($script:cancelled) { throw [OperationCanceledException]::new() }
    $importing = $commandArguments.Count -gt 0 -and $commandArguments[0] -eq 'import' -and $null -ne $threadCount
    if ($importing) { $stage += ' (--threads=' + $threadCount + ')' }
    Emit @{ event='progress'; stage=$stage }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = Join-Path $platformBin 'ibcmd.exe'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $dataDirectory = Join-Path ([IO.Path]::GetDirectoryName([string]$request.configFile)) 'data'
    $allArguments = @('infobase','config') + $commandArguments
    if ($fileMode) {
        $allArguments += @(('--db-path=' + [string]$request.filePath), ('--data=' + $dataDirectory))
    } else {
        $allArguments += @(('--config=' + [string]$request.configFile), ('--data=' + $dataDirectory))
        if (-not [bool]$request.integrated) { $allArguments += '--request-db-pwd' }
    }
    if ([string]$request.infobaseUser) { $allArguments += '--user=' + [string]$request.infobaseUser }
    if ([string]$request.infobasePassword) { $allArguments += '--password=' + [string]$request.infobasePassword }
    if ($importing) {
        $allArguments += '--threads=' + $threadCount
    }
    $start.Arguments = ($allArguments | ForEach-Object { QuoteArgument $_ }) -join ' '
    $process = [Diagnostics.Process]::Start($start)
    $timer = [Diagnostics.Stopwatch]::StartNew()
    if ($readTimeoutSeconds -gt 0) {
        Emit @{ event='progress'; stage=($stage + ' [ibcmd PID ' + $process.Id + ', тайм-аут ' + $readTimeoutSeconds + ' с]') }
    }
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    if (-not $fileMode -and -not [bool]$request.integrated) { $process.StandardInput.WriteLine([string]$request.sqlPassword) }
    $process.StandardInput.Close()
    # Only the initial read-only generation check can be interrupted. Imports and apply remain uninterrupted.
    while (-not $process.WaitForExit(250) -or -not $stdout.IsCompleted -or -not $stderr.IsCompleted) {
        CheckCancellation
        if ($readTimeoutSeconds -gt 0 -and ($script:cancelled -or $timer.Elapsed.TotalSeconds -ge $readTimeoutSeconds)) {
            $childPid = $process.Id
            try {
                try { $process.Kill() }
                catch { if (-not $process.HasExited) { throw } }
                if (-not $process.WaitForExit(5000)) { throw 'Не удалось дождаться остановки проверочного процесса ibcmd.' }
            } finally { $process.Dispose() }
            if ($script:cancelled) { throw [OperationCanceledException]::new() }
            throw ('Проверка доступа к ИБ превысила ' + $readTimeoutSeconds + ' с. Ожидание проверочного ibcmd PID ' + $childPid + ' прекращено. Текущая команда импорта ещё не запускалась.')
        }
        if ($process.HasExited) { [Threading.Thread]::Sleep(50) }
    }
    $output = $stdout.GetAwaiter().GetResult()
    $errorOutput = $stderr.GetAwaiter().GetResult()
    $exitCode = $process.ExitCode
    $process.Dispose()
    CheckCancellation
    if ($exitCode -ne 0) {
        $errorOutput = $output + [Environment]::NewLine + $errorOutput
        foreach ($secret in @($request.sqlUser,$request.sqlPassword,$request.infobasePassword,$request.clusterPassword)) {
            if ([string]$secret) { $errorOutput = $errorOutput.Replace([string]$secret,'[скрыто]') }
        }
        if ($errorOutput.Length -gt 4000) {
            $errorOutput = $errorOutput.Substring(0,2000) + [Environment]::NewLine + '[...]' + [Environment]::NewLine + $errorOutput.Substring($errorOutput.Length-2000)
        }
        throw ('ibcmd: ' + $stage + ', код ' + $exitCode + '. ' + $errorOutput)
    }
    if ($script:cancelled) { throw [OperationCanceledException]::new() }
    return $output
}

try {
    if ($request.recoverySnapshot) {
        if (-not $manageCluster) { throw 'Журнал восстановления требует режима с управлением кластером.' }
        $originalWork = [IO.Path]::GetDirectoryName([string]$request.configFile)
        $pending = Get-CimInstance Win32_Process -Filter "Name='ibcmd.exe'" | Where-Object {
            $_.CommandLine -and $_.CommandLine.IndexOf($originalWork, [StringComparison]::OrdinalIgnoreCase) -ge 0
        }
        if ($null -ne $pending) { throw 'ibcmd ещё работает с этой ИБ. Дождитесь его завершения перед восстановлением.' }
        $snapshot = $request.recoverySnapshot
        $existing = TargetInfo
        if ($null -ne $existing -and $existing.PermissionCode -cne [string]$request.maintenanceCode) {
            if ($existing.DBName -cne $snapshot.DBName -or $existing.DBServerName -cne $snapshot.DBServerName -or
                $existing.SessionsDenied -ne $snapshot.SessionsDenied -or
                $existing.ScheduledJobsDenied -ne $snapshot.ScheduledJobsDenied -or
                $existing.PermissionCode -cne $snapshot.PermissionCode) {
                throw 'Регистрация изменена вне инициализации. Автоматическое восстановление остановлено.'
            }
            Emit @{event='recovered'}
            exit 0
        }
        $changed = $true
        RestoreTarget
        Emit @{ event='recovered' }
        exit 0
    }
    if ($fileMode) {
        if (-not [IO.File]::Exists((Join-Path ([string]$request.filePath) '1Cv8.1CD'))) {
            throw 'В выбранном каталоге не найден файл 1Cv8.1CD.'
        }
    }
    if ($manageCluster) {
    ConnectWorker
    if (HasSessions) { throw 'В ИБ есть активные сеансы. Завершите их перед первичной инициализацией.' }
    $info = TargetInfo
    if ($null -eq $info) { throw 'Информационная база не найдена в кластере.' }
    # Check the registered target BEFORE sending SQL credentials to the entered endpoint.
    if ($info.DBMS -ine 'MSSQLServer' -or $info.DBName -cne [string]$request.sqlDatabase -or
        (CanonicalSqlServer $info.DBServerName) -cne (CanonicalSqlServer ([string]$request.sqlServer))) {
        throw 'SQL-цель не совпадает со свойствами выбранной ИБ в кластере.'
    }
    }
    if ($manageCluster) {
    # Validate the SQL credentials needed to restore registration before detaching.
    # Direct mode uses ibcmd's own connection check instead of a second SQL client.
    Emit @{ event='progress'; stage='Проверка SQL-доступа перед отсоединением ИБ' }
    $sqlBuilder = [System.Data.SqlClient.SqlConnectionStringBuilder]::new()
    $sqlBuilder['Data Source'] = ([string]$request.sqlServer).Replace('/', '\')
    $sqlBuilder['Initial Catalog'] = [string]$request.sqlDatabase
    $sqlBuilder['Integrated Security'] = [bool]$request.integrated
    $sqlBuilder['Encrypt'] = $true
    $sqlBuilder['TrustServerCertificate'] = $true
    $sqlBuilder['Connect Timeout'] = 15
    $sqlBuilder['Pooling'] = $false
    if (-not $request.integrated) {
        $sqlBuilder['User ID'] = [string]$request.sqlUser
        $sqlBuilder['Password'] = [string]$request.sqlPassword
    }
    $sqlConnection = [System.Data.SqlClient.SqlConnection]::new($sqlBuilder.ConnectionString)
    try {
        $sqlConnection.Open()
        $sqlCheck = $sqlConnection.CreateCommand()
        $sqlCheck.CommandText = "SELECT CASE WHEN IS_MEMBER('db_owner')=1 OR IS_SRVROLEMEMBER('sysadmin')=1 THEN 1 ELSE 0 END"
        if ([int]$sqlCheck.ExecuteScalar() -ne 1) { throw 'Для полной загрузки требуются права db_owner в выбранной SQL-базе.' }
    } catch {
        throw ('Проверка SQL-доступа перед отсоединением ИБ: ' + $_.Exception.Message)
    } finally { $sqlConnection.Dispose() }
    }
    if ($manageCluster) {
    $snapshot = (ReadSnapshot $info | ConvertTo-Json -Depth 8 -Compress) | ConvertFrom-Json
    if ($snapshot.DBUser) {
        if (-not [bool]$request.integrated -and $snapshot.DBUser -ceq [string]$request.sqlUser) {
            # The supplied password was validated above. Never restore a masked API placeholder.
            $snapshot.DBPassword = [string]$request.sqlPassword
        } else {
            if (-not $snapshot.DBPassword) {
                throw 'Для восстановления регистрации требуется пароль её SQL-пользователя. Укажите ту же SQL-учётную запись, которую использует кластер.'
            }
            $originalSql = [System.Data.SqlClient.SqlConnectionStringBuilder]::new($sqlBuilder.ConnectionString)
            $originalSql['Integrated Security'] = $false
            $originalSql['User ID'] = [string]$snapshot.DBUser
            $originalSql['Password'] = [string]$snapshot.DBPassword
            $originalConnection = [System.Data.SqlClient.SqlConnection]::new($originalSql.ConnectionString)
            try { $originalConnection.Open() }
            catch { throw 'Не удалось проверить SQL-пароль для восстановления регистрации. Укажите SQL-учётную запись кластера.' }
            finally { $originalConnection.Dispose() }
        }
    }
    ReleaseInfo $info
    $info = $null
    ReleaseWorker
    if (HasSessions) { throw 'Не удалось освободить служебное подключение к ИБ.' }
    }
    if ($null -eq $snapshot) { $snapshot = @{} }
    Emit @{ event='inspected'; snapshot=$snapshot }
    if ($InspectOnly) { exit 0 }
    while ($true) {
        $line = $inputTask.GetAwaiter().GetResult()
        if ($null -eq $line) { break }
        $wireCommand = $line | ConvertFrom-Json
        $inputTask = [EdtIbcmdComConnector]::ReadLineAsync()
        if ($wireCommand.action -eq 'detach') {
            if (-not $manageCluster) { throw 'Операция кластера недоступна в выбранном режиме.' }
            $short = ShortInfo
            if (HasSessions) {
                throw 'В ИБ остались активные сеансы. Завершите их перед первичной инициализацией.'
            }
            $info = TargetInfo
            $info.DBPassword = [string]$snapshot.DBPassword
            $info.SessionsDenied = $true
            $info.ScheduledJobsDenied = $true
            $info.DeniedFrom = [datetime]::Now.AddDays(-1)
            $info.DeniedTo = [datetime]::Now.AddDays(1)
            $info.DeniedMessage = 'Первичная инициализация EDT через ibcmd'
            $info.PermissionCode = [string]$request.maintenanceCode
            $changed = $true
            $null = $worker.UpdateInfoBase($info)
            ReleaseInfo $info
            $info = $null
            ReleaseWorker
            if (HasSessions) {
                throw 'После запрета подключений обнаружены сеансы. Инициализация остановлена.'
            }
            # This flag is deliberately fixed at ZERO: remove registration only, retain SQL data.
            ConnectWorker
            $dropInfo = $worker.CreateInfoBaseInfo()
            $dropInfo.Name = [string]$request.infobaseName
            $null = $worker.DropInfoBase($dropInfo, 0)
            ReleaseInfo $dropInfo
            ReleaseWorker
            $detached = $true
            if ($null -ne (ShortInfo)) { throw 'Кластер не освободил регистрацию ИБ.' }
            Emit @{ event='detached' }
        } elseif ($wireCommand.action -in @('load','export')) {
            $exporting = $wireCommand.action -eq 'export'
            if ($manageCluster -and -not $detached) { throw 'Запись ibcmd разрешена только после отсоединения ИБ.' }
            $extensionArguments = @()
            if ([string]$request.extensionName) { $extensionArguments += '--extension=' + [string]$request.extensionName }
            $null = RunIbcmd @('generation-id') 'Проверка доступа к информационной базе' 120
            $exportBefore = ''
            if ($exporting) {
                $exportBefore = RunIbcmd (@('generation-id') + $extensionArguments) 'Получение поколения ИБ перед выгрузкой'
                [void][IO.Directory]::CreateDirectory([string]$request.destination)
                $exportArguments = @('export', [string]$request.destination)
                if ($request.objects -and @($request.objects).Count -gt 0) {
                    $exportArguments = @('export','objects',('--out=' + [string]$request.destination),'--recursive') + @($request.objects)
                }
                $null = RunIbcmd ($exportArguments + $extensionArguments) 'Выгрузка XML из информационной базы через ibcmd'
            } else {
            $stage = 'Прямой импорт XML в SQL-базу через ibcmd'
            if ($fileMode) { $stage = 'Прямой импорт XML в файловую информационную базу' }
            if ($extensionArguments.Count -gt 0) { $stage = 'Прямой импорт XML расширения через ibcmd' }
            $removeSupport = [bool]$request.removeSupport -and $extensionArguments.Count -eq 0
            if ($removeSupport) {
                $null = RunIbcmd @('support','disable','--force') 'Снятие с поддержки основной конфигурации перед загрузкой'
            }
            $null = RunIbcmd (@('import',[string]$request.source) + $extensionArguments) $stage
            if ($removeSupport) {
                # Imported supplier information can restore support; enforce only the explicit user choice.
                $null = RunIbcmd @('support','disable','--force') 'Снятие с поддержки основной конфигурации после загрузки'
            }
            # EDT delegates confirmed restructuring to its agent; this branch is automatic apply.
            if ([bool]$request.applyDatabase) {
                $null = RunIbcmd (@('apply','--force','--dynamic=disable','--session-terminate=disable') + $extensionArguments) 'Обновление конфигурации базы данных'
            }
            }
            $before = RunIbcmd (@('generation-id') + $extensionArguments) 'Получение поколения конфигурации'
            $null = RunIbcmd (@('export','info',('--out=' + [IO.Path]::GetDirectoryName([string]$request.dumpInfo))) + $extensionArguments) 'Получение ConfigDumpInfo'
            $after = RunIbcmd (@('generation-id') + $extensionArguments) 'Проверка неизменности конфигурации'
            $generation = [regex]::Matches($after,'\b[0-9a-fA-F]{40}\b') | Select-Object -Last 1 -ExpandProperty Value
            if (-not $generation -or -not $before.Contains($generation) -or ($exporting -and -not $exportBefore.Contains($generation))) { throw 'Поколение конфигурации изменилось во время получения состояния.' }
            Emit @{ event='loaded'; generation=$generation }
        } elseif ($wireCommand.action -eq 'restore') {
            RestoreTarget
            Emit @{ event='restored' }
        } elseif ($wireCommand.action -eq 'close') {
            break
        } elseif ($wireCommand.action -eq 'cancel') {
            $cancelled = $true
            throw [OperationCanceledException]::new()
        } else { throw 'Неизвестная команда инициализации.' }
    }
} catch {
    $failure = $_.Exception.Message
    foreach ($secret in @($request.sqlUser,$request.sqlPassword,$request.infobasePassword,$request.clusterPassword)) {
        if ([string]$secret) { $failure = $failure.Replace([string]$secret,'[скрыто]') }
    }
    Emit @{ event='error'; message=$failure; cancelled=$cancelled }
} finally {
    if ($changed) {
        try { RestoreTarget; Emit @{event='restored'} } catch { Emit @{event='restoreFailed'; message='Не удалось восстановить регистрацию. Используйте сохранённый журнал восстановления в EDT.'} }
    }
    ReleaseWorker
    $lease.ReleaseMutex()
    $lease.Dispose()
    Emit @{event='closed'; registrationRestored=(-not $changed)}
}
