package ru.xelgo.edt.contextlinks.core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.stream.Stream;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;

/** Keep both rename operations on the target volume, even for projects outside the workspace. */
final class SourceTreeReplacement implements AutoCloseable
{
    interface ProjectLifecycle
    {
        void close() throws Exception;
        void openAndRefresh() throws Exception;
    }

    private final Path source;
    private final Path work;
    private final Path incoming;
    private final Path previous;
    private boolean keepBackup;

    SourceTreeReplacement(Path project) throws IOException
    {
        source = project.resolve("src");
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) || project.getParent() == null)
            throw new IOException("Ожидается обычный каталог исходников: " + source);
        work = Files.createTempDirectory(project.getParent(), ".edt-replace-");
        incoming = work.resolve("incoming");
        previous = work.resolve("previous");
    }

    void prepare(Path imported, IProgressMonitor monitor) throws IOException
    {
        Path configuration = imported.resolve("Configuration/Configuration.mdo");
        if (!Files.isRegularFile(configuration, LinkOption.NOFOLLOW_LINKS) || Files.size(configuration) == 0)
            throw new IOException("EDT не выгрузила основную конфигурацию. Исходники не изменены.");
        checkTree(imported, monitor);
        try
        {
            Files.move(imported, incoming, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (AtomicMoveNotSupportedException e)
        {
            IbcmdInitializationTransport.copy(imported, incoming);
        }
    }

    private static void checkTree(Path root, IProgressMonitor monitor) throws IOException
    {
        try (Stream<Path> files = Files.find(root, Integer.MAX_VALUE, (path, attributes) -> {
            if (monitor.isCanceled())
                throw new OperationCanceledException();
            return unsafe(path, attributes);
        }))
        {
            var unsafe = files.findFirst();
            if (unsafe.isPresent())
                throw new IOException("Замена отменена. В src обнаружена ссылка или вложенный проект: " + unsafe.get());
        }
    }

    private static boolean unsafe(Path path, BasicFileAttributes attributes)
    {
        String name = path.getFileName().toString();
        return name.equalsIgnoreCase(".git") || name.equalsIgnoreCase(".project")
            || attributes.isSymbolicLink() || attributes.isOther();
    }

    void install(ProjectLifecycle project, IProgressMonitor monitor) throws Exception
    {
        checkTree(source, monitor);
        if (monitor.isCanceled())
            throw new OperationCanceledException();
        // Cancellation stops before the first rename. Finish or roll back the pair unconditionally.
        boolean installed = false;
        try
        {
            project.close();
            Files.move(source, previous, StandardCopyOption.ATOMIC_MOVE);
            keepBackup = true;
            Files.move(incoming, source, StandardCopyOption.ATOMIC_MOVE);
            installed = true;
            project.openAndRefresh();
            keepBackup = false;
        }
        catch (Exception failure)
        {
            try
            {
                if (installed)
                {
                    project.close();
                    Files.move(source, incoming, StandardCopyOption.ATOMIC_MOVE);
                }
                if (keepBackup)
                    Files.move(previous, source, StandardCopyOption.ATOMIC_MOVE);
                keepBackup = false;
                project.openAndRefresh();
            }
            catch (Exception rollback)
            {
                keepBackup = true;
                failure.addSuppressed(rollback);
                throw new IOException("Проверьте проект и восстановите исходники вручную. Каталог операции: " + work,
                    failure);
            }
            throw failure;
        }
    }

    @Override
    public void close() throws IOException
    {
        if (!keepBackup)
            IbcmdInitializationTransport.delete(work);
    }
}
