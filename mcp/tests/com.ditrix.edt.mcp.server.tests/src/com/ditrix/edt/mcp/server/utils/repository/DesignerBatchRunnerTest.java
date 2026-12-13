/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.utils.ExternalProcess;
import com.ditrix.edt.mcp.server.utils.SecretScrubber;

/**
 * {@link DesignerBatchRunner} against a fake Designer: credentials only in the {@code /@} file, the file owner-only and
 * gone after every ending, {@code /L en} always, the empty list refused without a launch, scrubbed errors and one
 * launch per infobase.
 */
public class DesignerBatchRunnerTest
{
    /** Dummy credentials: distinctive so that any leak is found by a plain search. */
    private static final String ADDRESS = "tcp://repo-host/DummyRepo"; //$NON-NLS-1$
    private static final String USER = "dummy-repo-user"; //$NON-NLS-1$
    private static final String PASSWORD = "Dummy Pass q 42"; //$NON-NLS-1$

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private Path directory;
    private Path infobase;

    @Before
    public void setUp() throws IOException
    {
        Path root = temp.getRoot().toPath().toRealPath();
        directory = root.resolve("batch"); //$NON-NLS-1$
        infobase = Files.createDirectories(root.resolve("repo-ib")); //$NON-NLS-1$
    }

    private DesignerBatchRunner runner(DesignerProcessLauncher launcher)
    {
        return new DesignerBatchRunner(directory, launcher, new RepositoryOperationLock());
    }

    private DesignerBatchRunner.Request lock(List<String> objects)
    {
        return request(DesignerCommand.of(RepositoryOperation.LOCK).objects(objects));
    }

    private DesignerBatchRunner.Request request(DesignerCommand command)
    {
        return new DesignerBatchRunner.Request(Path.of("/opt/1cv8/1cv8"), DesignerInfobase.file(infobase), //$NON-NLS-1$
            new RepositoryCredentials(ADDRESS, USER, PASSWORD), command, 60_000L, 1_000L);
    }

    private void assertNoBatchFiles() throws IOException
    {
        if (Files.isDirectory(directory))
        {
            try (var files = Files.list(directory))
            {
                assertEquals(List.of(), files.toList());
            }
        }
    }

    @Test
    public void credentialsAreNeverOnTheCommandLine() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$

        assertEquals(4, designer.argv.size());
        assertEquals("DESIGNER", designer.argv.get(1)); //$NON-NLS-1$
        assertEquals("/@", designer.argv.get(2)); //$NON-NLS-1$
        String commandLine = String.join(" ", designer.argv); //$NON-NLS-1$
        for (String secret : List.of(ADDRESS, USER, PASSWORD, "repo-host", "Dummy Pass")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertFalse(secret, commandLine.contains(secret));
        }
    }

    @Test
    public void parameterFileHoldsEverythingWithEnglishAndIsOwnerOnly() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        runner(designer).run(lock(List.of("\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.\u0422\u043e\u0432\u0430\u0440\u044b"))); //$NON-NLS-1$

        assertEquals((byte)0xEF, designer.parameterBytes[0]);
        List<String> p = designer.parameters;
        assertEquals("/F", p.get(0)); //$NON-NLS-1$
        assertEquals(infobase.toString(), p.get(1));
        assertEquals(ADDRESS, p.get(p.indexOf("/ConfigurationRepositoryF") + 1)); //$NON-NLS-1$
        assertEquals(USER, p.get(p.indexOf("/ConfigurationRepositoryN") + 1)); //$NON-NLS-1$
        assertEquals(PASSWORD, p.get(p.indexOf("/ConfigurationRepositoryP") + 1)); //$NON-NLS-1$
        assertEquals("en", p.get(p.indexOf("/L") + 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(p.containsAll(DesignerCommand.STARTUP_SWITCHES));
        assertTrue(p.contains("/ConfigurationRepositoryLock")); //$NON-NLS-1$
        assertTrue(p.indexOf("/Out") > 0); //$NON-NLS-1$
        if (designer.parameterPermissions != null)
        {
            assertEquals("rw-------", designer.parameterPermissions); //$NON-NLS-1$
        }
        // The object list: UTF-8 with a BOM, the English type token.
        assertNotNull(designer.objectListBytes);
        assertEquals((byte)0xEF, designer.objectListBytes[0]);
        String objects = new String(designer.objectListBytes, 3, designer.objectListBytes.length - 3,
            StandardCharsets.UTF_8);
        assertTrue(objects, objects.contains("fullName=\"Catalog.\u0422\u043e\u0432\u0430\u0440\u044b\"")); //$NON-NLS-1$
        assertTrue(objects, objects.contains("xmlns=\"http://v8.1c.ru/8.3/config/objects\"")); //$NON-NLS-1$
        assertNoBatchFiles();
    }

    @Test
    public void filesAreDeletedAfterFailure() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(1,
            "Object is locked for editing by another user: Catalog.Products (admin)"); //$NON-NLS-1$
        DesignerOutcome outcome = runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.FAILED, outcome.status());
        assertFalse(Files.exists(designer.parameterFile));
        assertFalse(Files.exists(designer.objectListFile));
        assertFalse(Files.exists(designer.outFile));
        assertNoBatchFiles();
    }

    @Test
    public void timeOutIsUnknownAndFilesAreDeleted() throws Exception
    {
        FakeDesigner designer = new FakeDesigner(out -> new ExternalProcess.Result(-1, new byte[0], new byte[0], true));
        DesignerOutcome outcome = runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        assertTrue(outcome.timedOut());
        assertNoBatchFiles();
    }

    @Test
    public void exceptionIsScrubbedAndFilesAreDeleted() throws Exception
    {
        FakeDesigner designer = new FakeDesigner(out -> {
            throw new IOException("cannot run with " + PASSWORD + " for " + USER + " at " + ADDRESS, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                new IllegalStateException("nested " + PASSWORD)); //$NON-NLS-1$
        });
        DesignerRunException failure = assertThrows(DesignerRunException.class,
            () -> runner(designer).run(lock(List.of("Catalog.Products")))); //$NON-NLS-1$
        String message = failure.getMessage();
        assertFalse(message, message.contains(PASSWORD));
        assertFalse(message, message.contains(USER));
        assertFalse(message, message.contains("repo-host")); //$NON-NLS-1$
        assertTrue(message, message.contains(SecretScrubber.MARKER));
        assertTrue(message, message.contains("IllegalStateException")); //$NON-NLS-1$
        assertEquals(null, failure.getCause());
        assertNoBatchFiles();
    }

    @Test
    public void interruptIsPropagatedAndFilesAreDeleted() throws Exception
    {
        FakeDesigner designer = new FakeDesigner(out -> {
            throw new InterruptedException();
        });
        RepositoryOperationLock locks = new RepositoryOperationLock();
        DesignerBatchRunner runner = new DesignerBatchRunner(directory, designer, locks);
        assertThrows(InterruptedException.class, () -> runner.run(lock(List.of("Catalog.Products")))); //$NON-NLS-1$
        assertNoBatchFiles();
        // The lock was released.
        locks.acquire(DesignerInfobase.file(infobase).lockKey(), 0L).close();
    }

    @Test
    public void emptyObjectListIsRefusedWithoutLaunching()
    {
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class,
            () -> DesignerCommand.of(RepositoryOperation.LOCK).objects(List.of()));
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
            () -> runner(designer).run(request(DesignerCommand.of(RepositoryOperation.COMMIT))));
        assertTrue(missing.getMessage(), missing.getMessage().contains("whole configuration")); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class,
            () -> DesignerCommand.of(RepositoryOperation.UNLOCK).wholeConfiguration());
        assertEquals(0, designer.launches.get());
        assertFalse(Files.exists(directory));
    }

    @Test
    public void wholeConfigurationUpdateHasNoObjectList() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        runner(designer).run(request(DesignerCommand.of(RepositoryOperation.UPDATE).wholeConfiguration()
            .option("-force"))); //$NON-NLS-1$
        assertFalse(designer.parameters.contains("-Objects")); //$NON-NLS-1$
        assertTrue(designer.parameters.contains("-force")); //$NON-NLS-1$
        assertEquals("en", designer.parameters.get(designer.parameters.indexOf("/L") + 1)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void outputIsScrubbed() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(1, "Repository " + ADDRESS + " rejected user " + USER //$NON-NLS-1$ //$NON-NLS-2$
            + " with password " + PASSWORD); //$NON-NLS-1$
        DesignerOutcome outcome = runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        String text = String.join("\n", outcome.unrecognizedLines()) + outcome.reason(); //$NON-NLS-1$
        assertFalse(text, text.contains(PASSWORD));
        assertFalse(text, text.contains(USER));
        assertFalse(text, text.contains("repo-host")); //$NON-NLS-1$
        assertTrue(text, text.contains(SecretScrubber.MARKER));
    }

    @Test
    public void leftoversAreCleanedAndOtherFilesKept() throws Exception
    {
        Path privateDirectory = DesignerBatchFiles.prepare(directory);
        Path stale = DesignerBatchFiles.create(privateDirectory, DesignerBatchFiles.PREFIX + "old.params", //$NON-NLS-1$
            "secret".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        Path staleLog = Files.writeString(privateDirectory.resolve(DesignerBatchFiles.PREFIX + "old.out"), "log"); //$NON-NLS-1$ //$NON-NLS-2$
        Path other = Files.writeString(privateDirectory.resolve("keep.txt"), "keep"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(2, DesignerBatchFiles.cleanLeftovers(privateDirectory));
        assertFalse(Files.exists(stale));
        assertFalse(Files.exists(staleLog));
        assertTrue(Files.exists(other));
        assertEquals(0, DesignerBatchFiles.cleanLeftovers(directory.resolve("absent"))); //$NON-NLS-1$
    }

    @Test
    public void launchesOnOneInfobaseRunOneAtATime() throws Exception
    {
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FakeDesigner designer = new FakeDesigner(out -> {
            int now = running.incrementAndGet();
            maxRunning.accumulateAndGet(now, Math::max);
            firstEntered.countDown();
            release.await(10, TimeUnit.SECONDS);
            running.decrementAndGet();
            Files.writeString(out, ""); //$NON-NLS-1$
            return new ExternalProcess.Result(0, new byte[0], new byte[0], false);
        });
        DesignerBatchRunner runner = runner(designer);
        DesignerBatchRunner.Request request = new DesignerBatchRunner.Request(Path.of("/opt/1cv8/1cv8"), //$NON-NLS-1$
            DesignerInfobase.file(infobase), new RepositoryCredentials(ADDRESS, USER, PASSWORD),
            DesignerCommand.of(RepositoryOperation.LOCK).objects(List.of("Catalog.Products")), 60_000L, 10_000L); //$NON-NLS-1$
        // The same infobase through another spelling of its path shares the lock.
        DesignerBatchRunner.Request sameInfobase = new DesignerBatchRunner.Request(Path.of("/opt/1cv8/1cv8"), //$NON-NLS-1$
            DesignerInfobase.file(infobase.resolve("..").resolve(infobase.getFileName())), //$NON-NLS-1$
            new RepositoryCredentials(ADDRESS, USER, PASSWORD),
            DesignerCommand.of(RepositoryOperation.LOCK).objects(List.of("Catalog.Products")), 60_000L, 10_000L); //$NON-NLS-1$
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try
        {
            Future<DesignerOutcome> first = pool.submit(() -> runner.run(request));
            assertTrue(firstEntered.await(10, TimeUnit.SECONDS));
            Future<DesignerOutcome> second = pool.submit(() -> runner.run(sameInfobase));
            Thread.sleep(200);
            assertEquals(1, designer.launches.get());
            release.countDown();
            assertEquals(DesignerOutcome.Status.SUCCEEDED, first.get(10, TimeUnit.SECONDS).status());
            assertEquals(DesignerOutcome.Status.SUCCEEDED, second.get(10, TimeUnit.SECONDS).status());
            assertEquals(2, designer.launches.get());
            assertEquals(1, maxRunning.get());
        }
        finally
        {
            pool.shutdownNow();
        }
        assertNoBatchFiles();
    }

    @Test
    public void busyInfobaseIsRefusedAfterTheWaitWithoutLaunching() throws Exception
    {
        RepositoryOperationLock locks = new RepositoryOperationLock();
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        DesignerBatchRunner runner = new DesignerBatchRunner(directory, designer, locks);
        ExecutorService holder = Executors.newSingleThreadExecutor();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try
        {
            holder.submit(() -> {
                try (RepositoryOperationLock.Lease lease = locks.acquire(DesignerInfobase.file(infobase).lockKey(), 0L))
                {
                    held.countDown();
                    release.await(10, TimeUnit.SECONDS);
                }
                return null;
            });
            assertTrue(held.await(10, TimeUnit.SECONDS));
            assertThrows(RepositoryOperationLock.Busy.class, () -> runner.run(lock(List.of("Catalog.Products")))); //$NON-NLS-1$
            assertEquals(0, designer.launches.get());
            // Another infobase does not wait.
            Path otherInfobase = Files.createDirectories(infobase.resolveSibling("other-ib")); //$NON-NLS-1$
            runner.run(new DesignerBatchRunner.Request(Path.of("/opt/1cv8/1cv8"), DesignerInfobase.file(otherInfobase), //$NON-NLS-1$
                new RepositoryCredentials(ADDRESS, USER, PASSWORD),
                DesignerCommand.of(RepositoryOperation.LOCK).objects(List.of("Catalog.Products")), 60_000L, 0L)); //$NON-NLS-1$
            assertEquals(1, designer.launches.get());
        }
        finally
        {
            release.countDown();
            holder.shutdownNow();
        }
    }

    @Test
    public void infobaseLoginStaysInTheFileAndIsScrubbed() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(1, "Infobase login ib-admin / ib-secret-77 refused"); //$NON-NLS-1$
        DesignerOutcome outcome = runner(designer).run(new DesignerBatchRunner.Request(Path.of("/opt/1cv8/1cv8"), //$NON-NLS-1$
            DesignerInfobase.file(infobase).withLogin("ib-admin", "ib-secret-77"), //$NON-NLS-1$ //$NON-NLS-2$
            new RepositoryCredentials(ADDRESS, USER, ""), //$NON-NLS-1$
            DesignerCommand.of(RepositoryOperation.LOCK).objects(List.of("Catalog.Products")), 60_000L, 0L)); //$NON-NLS-1$
        assertEquals("ib-admin", designer.parameters.get(designer.parameters.indexOf("/N") + 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ib-secret-77", designer.parameters.get(designer.parameters.indexOf("/P") + 1)); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(designer.parameters.contains("/ConfigurationRepositoryP")); //$NON-NLS-1$
        assertFalse(String.join(" ", designer.argv).contains("ib-secret-77")); //$NON-NLS-1$ //$NON-NLS-2$
        String text = String.join("\n", outcome.unrecognizedLines()); //$NON-NLS-1$
        assertFalse(text, text.contains("ib-secret-77")); //$NON-NLS-1$
        assertFalse(text, text.contains("ib-admin")); //$NON-NLS-1$
    }

    @Test
    public void launchWithoutEnglishIsAnImplementationError()
    {
        assertThrows(IllegalStateException.class, () -> DesignerBatchRunner.requireEnglish(
            List.of(DesignerCommand.Parameter.key("/F"), DesignerCommand.Parameter.value("x"), //$NON-NLS-1$ //$NON-NLS-2$
                DesignerCommand.Parameter.key("/L"), DesignerCommand.Parameter.value("ru")))); //$NON-NLS-1$ //$NON-NLS-2$
        DesignerBatchRunner.requireEnglish(
            List.of(DesignerCommand.Parameter.key("/L"), DesignerCommand.Parameter.value("en"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void parameterFileHasExactBytes()
    {
        // The expectation is written out by hand, not produced by the quoting code under test.
        byte[] bytes = DesignerCommand.parameterFile(List.of(DesignerCommand.Parameter.key("/F"), //$NON-NLS-1$
            DesignerCommand.Parameter.value("C:\\Bases\\My Base"), DesignerCommand.Parameter.key("/P"), //$NON-NLS-1$ //$NON-NLS-2$
            DesignerCommand.Parameter.value(""), DesignerCommand.Parameter.key("/L"), //$NON-NLS-1$ //$NON-NLS-2$
            DesignerCommand.Parameter.value("en"), DesignerCommand.Parameter.key("/AppAutoCheckVersion-"), //$NON-NLS-1$ //$NON-NLS-2$
            DesignerCommand.Parameter.key("-force"), DesignerCommand.Parameter.value("\u0422\u0435\u0441\u0442"))); //$NON-NLS-1$ //$NON-NLS-2$
        byte[] expected = {(byte)0xEF, (byte)0xBB, (byte)0xBF, '/', 'F', ' ', '"', 'C', ':', '\\', 'B', 'a', 's', 'e',
            's', '\\', 'M', 'y', ' ', 'B', 'a', 's', 'e', '"', ' ', '/', 'P', ' ', '"', '"', ' ', '/', 'L', ' ', '"', 'e',
            'n', '"', ' ', '/', 'A', 'p', 'p', 'A', 'u', 't', 'o', 'C', 'h', 'e', 'c', 'k', 'V', 'e', 'r', 's', 'i', 'o',
            'n', '-', ' ', '-', 'f', 'o', 'r', 'c', 'e', ' ', '"', (byte)0xD0, (byte)0xA2, (byte)0xD0, (byte)0xB5,
            (byte)0xD1, (byte)0x81, (byte)0xD1, (byte)0x82, '"'};
        assertArrayEquals(expected, bytes);
    }

    @Test
    public void runnerWritesExactParameterLine() throws Exception
    {
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$
        String expected = "\uFEFF/F \"" + infobase + "\"" //$NON-NLS-1$ //$NON-NLS-2$
            + " /ConfigurationRepositoryF \"tcp://repo-host/DummyRepo\"" //$NON-NLS-1$
            + " /ConfigurationRepositoryN \"dummy-repo-user\"" //$NON-NLS-1$
            + " /ConfigurationRepositoryP \"Dummy Pass q 42\"" //$NON-NLS-1$
            + " /L \"en\" /DisableStartupDialogs /DisableStartupMessages /AppAutoCheckVersion-" //$NON-NLS-1$
            + " /Out \"" + designer.outFile + "\"" //$NON-NLS-1$ //$NON-NLS-2$
            + " /ConfigurationRepositoryLock -Objects \"" + designer.objectListFile + "\""; //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(expected, new String(designer.parameterBytes, StandardCharsets.UTF_8));
    }

    @Test
    public void lineBreakInThePasswordIsRefusedWithoutTheSecret()
    {
        String secret = "Dummy-Secret-77"; //$NON-NLS-1$
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
            () -> new RepositoryCredentials(ADDRESS, USER, secret + "\n/ConfigurationRepositoryF other")); //$NON-NLS-1$
        assertFalse(refused.getMessage(), refused.getMessage().contains(secret));
        assertTrue(refused.getMessage(), refused.getMessage().contains("password")); //$NON-NLS-1$
        // Every line separator and control character Java or Designer might split on, in every credential.
        for (String bad : List.of("\r", "\n", "\u0000", "\u001F", "\u007F", "\u0085", "\u2028", "\u2029", "\"")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        {
            String value = secret + bad + "x"; //$NON-NLS-1$
            List<IllegalArgumentException> failures = List.of(
                assertThrows(IllegalArgumentException.class, () -> new RepositoryCredentials(value, USER, PASSWORD)),
                assertThrows(IllegalArgumentException.class, () -> new RepositoryCredentials(ADDRESS, value, PASSWORD)),
                assertThrows(IllegalArgumentException.class, () -> new RepositoryCredentials(ADDRESS, USER, value)),
                assertThrows(IllegalArgumentException.class,
                    () -> DesignerInfobase.file(infobase).withLogin(value, null)),
                assertThrows(IllegalArgumentException.class,
                    () -> DesignerInfobase.file(infobase).withLogin(null, value)),
                assertThrows(IllegalArgumentException.class, () -> DesignerInfobase.server("srv", value)), //$NON-NLS-1$
                assertThrows(IllegalArgumentException.class, () -> DesignerInfobase.server(value, "ib")), //$NON-NLS-1$
                assertThrows(IllegalArgumentException.class,
                    () -> DesignerCommand.of(RepositoryOperation.COMMIT).option("-comment", value)), //$NON-NLS-1$
                assertThrows(IllegalArgumentException.class,
                    () -> DesignerCommand.of(RepositoryOperation.REPORT).argument(value)),
                // The central check in the file writer, whatever built the value.
                assertThrows(IllegalArgumentException.class, () -> DesignerCommand.parameterFile(
                    List.of(DesignerCommand.Parameter.key("/P"), DesignerCommand.Parameter.value(value))))); //$NON-NLS-1$
            for (IllegalArgumentException failure : failures)
            {
                assertFalse(failure.getMessage(), failure.getMessage().contains(secret));
            }
        }
    }

    @Test
    public void quoteInAPathIsRefusedCentrallyWithoutLaunching() throws Exception
    {
        Path root = temp.getRoot().toPath().toRealPath();
        String quotedName = "a\"b"; //$NON-NLS-1$
        Path quoted;
        try
        {
            quoted = root.resolve(quotedName);
        }
        catch (InvalidPathException unsupported)
        {
            // Exercise the same writer directly when the filesystem cannot represent the path.
            String value = root + java.io.File.separator + quotedName;
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> DesignerCommand.parameterFile(List.of(DesignerCommand.Parameter.key("/Out"), //$NON-NLS-1$
                    DesignerCommand.Parameter.value(value))));
            assertTrue(failure.getMessage(), failure.getMessage().contains("double quote")); //$NON-NLS-1$
            assertFalse(failure.getMessage(), failure.getMessage().contains(value));
            return;
        }
        FakeDesigner designer = FakeDesigner.exiting(0, ""); //$NON-NLS-1$
        DesignerBatchRunner runner = new DesignerBatchRunner(quoted, designer, new RepositoryOperationLock());
        DesignerRunException failure = assertThrows(DesignerRunException.class,
            () -> runner.run(lock(List.of("Catalog.Products")))); //$NON-NLS-1$
        assertTrue(failure.getMessage(), failure.getMessage().contains("double quote")); //$NON-NLS-1$
        assertFalse(failure.getMessage(), failure.getMessage().contains(PASSWORD));
        assertEquals(0, designer.launches.get());
        try (var files = Files.list(quoted))
        {
            assertEquals(List.of(), files.toList());
        }
    }

    @Test
    public void optionValuesCannotInjectSwitchesOrLines()
    {
        DesignerCommand command = DesignerCommand.of(RepositoryOperation.COMMIT);
        assertThrows(IllegalArgumentException.class, () -> command.option("-comment", "line one\nline two")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("-comment", "/L")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("-comment", "-force")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("-comment", "bad\ud800")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("-comment", "\udc00bad")); //$NON-NLS-1$ //$NON-NLS-2$
        command.option("-comment", "emoji \ud83d\ude00 ok"); //$NON-NLS-1$ //$NON-NLS-2$
        // The same rule for a free-text argument; a path argument is exempt (a POSIX path starts with '/').
        DesignerCommand report = DesignerCommand.of(RepositoryOperation.REPORT);
        assertThrows(IllegalArgumentException.class, () -> report.argument("/tmp/out.mxl")); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class, () -> report.argument("-x")); //$NON-NLS-1$
        report.pathArgument("/tmp/out.mxl"); //$NON-NLS-1$
        IllegalArgumentException badName = assertThrows(IllegalArgumentException.class,
            () -> command.option("-secret-name!")); //$NON-NLS-1$
        assertFalse(badName.getMessage(), badName.getMessage().contains("secret-name")); //$NON-NLS-1$
        assertThrows(IllegalArgumentException.class, () -> DesignerInfobase.server("srv\\evil", "ib")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("-comment", "say \"hi\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("-Objects", "x.xml")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalArgumentException.class, () -> command.option("/ConfigurationRepositoryP")); //$NON-NLS-1$
        command.option("-comment", "Task 42: fix 'quotes'"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void readerFailureAfterStartIsUnknownNotFailure() throws Exception
    {
        FakeDesigner designer = new FakeDesigner(out -> {
            throw new DesignerProcessLauncher.StartedButUnreadException(
                new TimeoutException("output reader still open, user " + USER)); //$NON-NLS-1$
        });
        DesignerOutcome outcome = runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        assertTrue(outcome.reason(), outcome.reason().contains("may have been changed")); //$NON-NLS-1$
        assertTrue(outcome.reason(), outcome.reason().contains(
            "Designer child process may still be running; the repository state is unknown")); //$NON-NLS-1$
        assertFalse(outcome.reason(), outcome.reason().contains(USER));
        assertNoBatchFiles();
    }

    @Test
    public void unreadableLogAfterStartIsUnknown() throws Exception
    {
        // A directory where the log should be: reading it fails after Designer ran.
        FakeDesigner designer = new FakeDesigner(out -> {
            Files.createDirectory(out);
            return new ExternalProcess.Result(0, new byte[0], new byte[0], false);
        });
        DesignerOutcome outcome = runner(designer).run(lock(List.of("Catalog.Products"))); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        assertNoBatchFiles();
    }

    @Test
    public void existingFileIsNotDeletedByCreate() throws Exception
    {
        Path privateDirectory = DesignerBatchFiles.prepare(directory);
        Path existing = Files.writeString(privateDirectory.resolve(DesignerBatchFiles.PREFIX + "taken.params"), //$NON-NLS-1$
            "keep"); //$NON-NLS-1$
        assertThrows(FileAlreadyExistsException.class, () -> DesignerBatchFiles.create(privateDirectory,
            DesignerBatchFiles.PREFIX + "taken.params", new byte[] {1})); //$NON-NLS-1$
        assertEquals("keep", Files.readString(existing)); //$NON-NLS-1$
    }

    @Test
    public void cutLogDropsTheIncompleteLineSoNoPartialSecretSurvives() throws Exception
    {
        String secret = "DummyPassword-123456789"; //$NON-NLS-1$
        SecretScrubber scrubber = new SecretScrubber(List.of(secret));
        String echo = "Password: " + secret; //$NON-NLS-1$
        // A complete line, then a long line whose echoed secret ends one byte beyond the read limit.
        String content = "first line\n" + "z".repeat(DesignerBatchFiles.MAX_LOG_BYTES - echo.length() + 1 - 11) //$NON-NLS-1$ //$NON-NLS-2$
            + echo + "\nafter\n"; //$NON-NLS-1$
        Path privateDirectory = DesignerBatchFiles.prepare(directory);
        Path log = Files.writeString(privateDirectory.resolve(DesignerBatchFiles.PREFIX + "big.out"), content); //$NON-NLS-1$
        DesignerBatchFiles.LogText read = DesignerBatchFiles.readLog(log);
        assertTrue(read.cut());
        assertEquals("first line\n", read.text()); //$NON-NLS-1$

        DesignerOutcome outcome = DesignerOutputParser.parse(0, false, read.text(), read.cut(), "", scrubber); //$NON-NLS-1$
        assertEquals(DesignerOutcome.Status.UNKNOWN, outcome.status());
        assertFalse(outcome.unrecognizedLines().toString().contains("Dummy")); //$NON-NLS-1$

        // Even a cut text handed to the parser as it is cannot expose the secret prefix.
        String partial = "Password: " + secret.substring(0, secret.length() - 1); //$NON-NLS-1$
        DesignerOutcome guarded = DesignerOutputParser.parse(0, false, "first line\n" + partial, true, "", scrubber); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(DesignerOutcome.Status.UNKNOWN, guarded.status());
        assertFalse(guarded.unrecognizedLines().toString().contains("Dummy")); //$NON-NLS-1$
    }

    @Test
    public void batchDirectoryIsOwnerOnly() throws Exception
    {
        Path privateDirectory = DesignerBatchFiles.prepare(directory);
        Assume.assumeTrue(
            Files.getFileAttributeView(privateDirectory, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS) != null);
        assertEquals("rwx------", PosixFilePermissions.toString( //$NON-NLS-1$
            Files.getPosixFilePermissions(privateDirectory, LinkOption.NOFOLLOW_LINKS)));
    }

    @Test
    public void lockEntriesArePrunedWhenUnused() throws Exception
    {
        RepositoryOperationLock locks = new RepositoryOperationLock();
        DesignerBatchRunner runner = new DesignerBatchRunner(directory, FakeDesigner.exiting(0, ""), locks); //$NON-NLS-1$
        for (int i = 0; i < 3; i++)
        {
            Path other = Files.createDirectories(infobase.resolveSibling("ib-" + i)); //$NON-NLS-1$
            runner.run(new DesignerBatchRunner.Request(Path.of("/opt/1cv8/1cv8"), DesignerInfobase.file(other), //$NON-NLS-1$
                new RepositoryCredentials(ADDRESS, USER, PASSWORD),
                DesignerCommand.of(RepositoryOperation.LOCK).objects(List.of("Catalog.Products")), 60_000L, 0L)); //$NON-NLS-1$
        }
        assertEquals(0, locks.size());
        try (RepositoryOperationLock.Lease held = locks.acquire("k", 0L)) //$NON-NLS-1$
        {
            assertThrows(RepositoryOperationLock.Busy.class, () -> {
                // Another thread: the lock is reentrant for this one.
                ExecutorService other = Executors.newSingleThreadExecutor();
                try
                {
                    other.submit(() -> locks.acquire("k", 0L)).get(10, TimeUnit.SECONDS); //$NON-NLS-1$
                }
                catch (java.util.concurrent.ExecutionException e)
                {
                    throw e.getCause();
                }
                finally
                {
                    other.shutdownNow();
                }
            });
            assertEquals(1, locks.size());
        }
        assertEquals(0, locks.size());
    }
}
