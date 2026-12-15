param(
    [Parameter(Mandatory = $true)]
    [string]$EdtHome,
    [string]$ProjectRoot = (Resolve-Path "$PSScriptRoot\..").Path,
    [string]$BundleJar
)

$ErrorActionPreference = 'Stop'
$bundle = Join-Path $ProjectRoot 'bundles/ru.xelgo.edt.contextlinks.ui'
$classes = Join-Path $bundle 'target/classes'
$pluginsDirectory = Join-Path (Resolve-Path -LiteralPath $EdtHome).Path 'plugins'
$output = Join-Path $ProjectRoot 'target/initial-infobase-wizard-tests'
New-Item -ItemType Directory -Force -Path $output | Out-Null
if ($BundleJar) {
    $classes = (Resolve-Path -LiteralPath $BundleJar).Path
}
# The EDT installation contains compatibility copies of Guava. Native EDT 2026 classes
# require the modern Stopwatch API, so put the newest bundle before the wildcard.
$guava = Get-ChildItem -LiteralPath $pluginsDirectory -Filter 'com.google.guava_*.jar' |
    Sort-Object { [version]([regex]::Match($_.Name, '_(\d+\.\d+\.\d+)').Groups[1].Value) } -Descending |
    Select-Object -First 1
$classpath = "$output;$classes;$($guava.FullName);$pluginsDirectory/*"
$test = Join-Path $ProjectRoot 'tests/ru/xelgo/edt/contextlinks/core/InitialInfobaseInitializationWizardTest.java'
$swapTest = Join-Path $ProjectRoot 'tests/ru/xelgo/edt/contextlinks/core/SourceTreeReplacementTest.java'
$dialogTest = Join-Path $ProjectRoot 'tests/ru/xelgo/edt/contextlinks/ui/ReplaceProjectDialogTest.java'
& javac -encoding UTF-8 --release 17 -classpath $classpath -d $output $test $swapTest $dialogTest
if ($LASTEXITCODE -ne 0) { throw 'Initial infobase wizard test compilation failed.' }
& java -Xverify:all "-Dedt.plugins=$pluginsDirectory" -classpath $classpath org.junit.runner.JUnitCore `
    ru.xelgo.edt.contextlinks.core.InitialInfobaseInitializationWizardTest `
    ru.xelgo.edt.contextlinks.core.SourceTreeReplacementTest `
    ru.xelgo.edt.contextlinks.ui.ReplaceProjectDialogTest
if ($LASTEXITCODE -ne 0) { throw 'Initial infobase wizard regression tests failed.' }
