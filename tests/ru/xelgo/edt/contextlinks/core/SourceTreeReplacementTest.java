package ru.xelgo.edt.contextlinks.core;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SourceTreeReplacementTest
{
    @Rule public TemporaryFolder root = new TemporaryFolder();
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private Path project;
    private Path incoming;
    private Path old;
    private boolean closed;
    private final SourceTreeReplacement.ProjectLifecycle lifecycle = new SourceTreeReplacement.ProjectLifecycle()
    {
        @Override public void close() { closed = true; }
        @Override public void openAndRefresh() throws IOException
        {
            if (failOpen && !Files.exists(old))
                throw new IOException("refresh failed");
            closed = false;
        }
    };
    private boolean failOpen;

    @Before public void fixture() throws IOException
    {
        project = root.newFolder("project").toPath();
        Files.writeString(project.resolve(".git"), "gitdir: ../test");
        Files.writeString(project.resolve(".project"), "original");
        old = Files.writeString(Files.createDirectory(project.resolve("src")).resolve("obsolete.bsl"), "old");
        incoming = root.newFolder("imported").toPath();
        Files.writeString(Files.createDirectory(incoming.resolve("Configuration")).resolve("Configuration.mdo"), "new");
    }

    @Test public void replacesAllFilesAndPreservesGitAndProject() throws Exception
    {
        try (var swap = new SourceTreeReplacement(project))
        {
            swap.prepare(incoming, monitor);
            swap.install(lifecycle, monitor);
        }
        assertFalse(closed);
        assertFalse(Files.exists(old));
        assertEquals("new", Files.readString(project.resolve("src/Configuration/Configuration.mdo")));
        assertEquals("gitdir: ../test", Files.readString(project.resolve(".git")));
        assertEquals("original", Files.readString(project.resolve(".project")));
        assertEquals(1, root.getRoot().list().length);
    }

    @Test public void cannotInstallIncompleteImport() throws Exception
    {
        Files.writeString(incoming.resolve("Configuration/Configuration.mdo"), "");
        try (var swap = new SourceTreeReplacement(project))
        {
            assertThrows(IOException.class, () -> swap.prepare(incoming, monitor));
        }
        assertEquals("old", Files.readString(old));
    }

    @Test public void cancellationKeepsOriginal() throws Exception
    {
        try (var swap = new SourceTreeReplacement(project))
        {
            swap.prepare(incoming, monitor);
            monitor.setCanceled(true);
            assertThrows(OperationCanceledException.class, () -> swap.install(lifecycle, monitor));
        }
        assertFalse(closed);
        assertEquals("old", Files.readString(old));
    }

    @Test public void failedRefreshReopensOriginal() throws Exception
    {
        failOpen = true;
        try (var swap = new SourceTreeReplacement(project))
        {
            swap.prepare(incoming, monitor);
            assertThrows(IOException.class, () -> swap.install(lifecycle, monitor));
        }
        assertFalse(closed);
        assertEquals("old", Files.readString(old));
        assertFalse(Files.exists(project.resolve("src/Configuration")));
    }

    @Test public void nestedGitIsProtected() throws Exception
    {
        Path nested = Files.createDirectories(project.resolve("src/nested/.git"));
        try (var swap = new SourceTreeReplacement(project))
        {
            swap.prepare(incoming, monitor);
            assertThrows(IOException.class, () -> swap.install(lifecycle, monitor));
        }
        assertTrue(Files.exists(nested));
        assertEquals("old", Files.readString(old));
    }
}
