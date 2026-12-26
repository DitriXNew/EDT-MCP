/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import com.ditrix.edt.mcp.server.ActivatorSwap;
import com.ditrix.edt.mcp.server.tools.impl.SwitchGitBranchTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryBoundary;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Integration coverage for {@link GitTool}'s EXEC path: a real {@code git} process against a real
 * temporary repository. {@link GitCommandTest} covers the parser and {@link GitToolTest} the metadata; everything below
 * only shows up when a process actually runs — the exit-code and output plumbing, the redaction of
 * a credential that lives in the repository's own config rather than in the command, the fact that
 * real git accepts and stores a credential containing an ASCII space verbatim (the case
 * {@link GitRemoteCheck#storedRemoteRefusal} must refuse, because it cannot be masked), and the failure
 * shape of a command git itself rejects.
 *
 * <p>The repository is built with git itself (not JGit), so the test exercises the same binary the
 * tool will run. Every test is skipped when {@code git} cannot be run, so a machine without it does
 * not fail the build; CI has git, so the coverage is real there.
 *
 * <p><b>Isolation.</b> Helper invocations run with a scrubbed environment: every {@code GIT_*}
 * variable of the developer's shell is dropped (a stray {@code GIT_DIR}/{@code GIT_WORK_TREE} would
 * redirect the setup at another repository), the global/system config files are pointed at a
 * non-existent path, and hooks/templates are disabled per command — so a machine-wide
 * {@code core.hooksPath} can neither fail nor hang the setup. The tool's OWN run is left alone: it
 * hardens its environment itself, and that is part of what is under test.
 *
 * <p>Nothing here touches the Eclipse workspace: {@link GitRepositoryCommand#runGit} takes the work tree
 * directly, which is exactly the seam the project resolution feeds in production.
 */
public class GitToolProcessIntegrationTest
{
    /** Seconds a helper git invocation of this test may take before it is killed and the test fails. */
    private static final int HELPER_TIMEOUT_SECONDS = 60;

    /** Set when {@code git --version} ran successfully; {@code null} makes every test skip. */
    private static String gitExecutable;

    /** Why git was considered unusable — reported in the skip so a silent skip is never a mystery. */
    private static String gitUnavailableReason;

    private Path repository;

    /** Extra temporary folders a test created outside {@link #repository} (the {@code init} tests). */
    private final List<Path> scratch = new ArrayList<>();

    @BeforeClass
    public static void resolveGit()
    {
        try
        {
            HelperResult probe = runHelper(null, Arrays.asList("git", "--version")); //$NON-NLS-1$ //$NON-NLS-2$
            if (probe.exitCode == 0)
            {
                gitExecutable = "git"; //$NON-NLS-1$
            }
            else
            {
                gitUnavailableReason = "'git --version' exited with " + probe.exitCode + ": " //$NON-NLS-1$ //$NON-NLS-2$
                    + probe.output;
            }
        }
        catch (IOException e)
        {
            gitUnavailableReason = "git is not on PATH: " + e.getMessage(); //$NON-NLS-1$
        }
        catch (InterruptedException e)
        {
            // Only an actual interrupt restores the flag — an absent git must not poison the runner.
            Thread.currentThread().interrupt();
            gitUnavailableReason = "interrupted while probing git"; //$NON-NLS-1$
        }
    }

    @Before
    public void createRepository() throws IOException, InterruptedException
    {
        Assume.assumeTrue(String.valueOf(gitUnavailableReason), gitExecutable != null);
        repository = Files.createTempDirectory("git-tool-exec"); //$NON-NLS-1$
        git("init", "-q"); //$NON-NLS-1$ //$NON-NLS-2$
        // A repository-local identity: the machine running the tests may have none configured.
        git("config", "user.email", "tests@example.com"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        git("config", "user.name", "EDT MCP tests"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        git("config", "commit.gpgsign", "false"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Files.write(repository.resolve("tracked.txt"), //$NON-NLS-1$
            "first line\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        git("add", "tracked.txt"); //$NON-NLS-1$ //$NON-NLS-2$
        git("commit", "-q", "-m", "initial commit"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @After
    public void deleteRepository() throws IOException
    {
        deleteTree(repository);
        for (Path folder : scratch)
        {
            deleteTree(folder);
        }
    }

    private static void deleteTree(Path root) throws IOException
    {
        if (root == null || !Files.exists(root))
        {
            return;
        }
        List<String> undeleted = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(root))
        {
            Iterator<Path> deepestFirst = paths.sorted(Comparator.reverseOrder()).iterator();
            while (deepestFirst.hasNext())
            {
                Path path = deepestFirst.next();
                try
                {
                    Files.deleteIfExists(path);
                }
                catch (IOException e)
                {
                    // Windows keeps a handle open a moment after a process exits; do not fail the
                    // test over cleanup, but do not pretend it succeeded either.
                    undeleted.add(path.toString());
                }
            }
        }
        if (!undeleted.isEmpty())
        {
            // deleteOnExit runs its registrations in REVERSE order, so register shallowest-first
            // to have the JVM delete deepest-first; the other way round every directory would be
            // non-empty when its turn came.
            undeleted.stream().sorted().forEach(path -> new java.io.File(path).deleteOnExit());
            System.err.println("git integration test: could not delete " + undeleted.size() //$NON-NLS-1$
                + " temporary path(s), queued for JVM exit: " + undeleted.get(0)); //$NON-NLS-1$
        }
    }

    @Test
    public void statusDisablesConfiguredFsmonitor() throws Exception
    {
        Path marker = repository.resolve("marker");
        Path monitor = repository.resolve("monitor");
        Files.writeString(monitor, "#!/bin/sh\ntouch marker\n");
        assertTrue(monitor.toFile().setExecutable(true));
        git("config", "core.fsmonitor", "./monitor");
        git("status", "--short");
        assertTrue("control: ordinary git must run the monitor", Files.isRegularFile(marker));
        Files.delete(marker);
        JsonObject status = run("status --short");
        assertTrue(status.toString(), status.get("success").getAsBoolean());
        assertTrue(status.toString(), status.get("output").getAsString().contains("monitor"));
        assertFalse(Files.exists(marker));
    }

    @Test
    public void implicitBareRepositoryIsRefused() throws Exception
    {
        git("init", "--bare", "--quiet", "nested.git");
        String json = GitRepositoryCommand.runGit(GitCommand.parseCommand("rev-parse --git-dir"),
            repository.resolve("nested.git").toFile());
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();
        assertFalse(json, result.get("success").getAsBoolean());
        assertTrue(json, result.get("output").getAsString().contains("safe.bareRepository"));
    }

    @Test
    public void readCommandsDisableDiffDrivers() throws Exception
    {
        for (String command : List.of("diff", "show", "log"))
        {
            List<String> argv = GitEnvironment.processFor(List.of("git", command, "--", "path"), repository.toFile()).command();
            assertEquals(List.of(command, "--no-ext-diff", "--no-textconv", "--", "path"),
                argv.subList(argv.indexOf(command), argv.size()));
        }
    }

    @Test
    public void testSucceedingCommandReportsExitCodeAndOutput() throws Exception
    {
        Files.write(repository.resolve("untracked.txt"), //$NON-NLS-1$
            "x\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        JsonObject result = run("status --short"); //$NON-NLS-1$

        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(0, result.get("exitCode").getAsInt()); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("output").getAsString().contains("untracked.txt")); //$NON-NLS-1$ //$NON-NLS-2$
        // The echoed command is the parsed argv, not the raw user string.
        assertEquals("git status --short", result.get("command").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCommandOutputCarriesRealGitData() throws Exception
    {
        JsonObject result = run("log -1 --format=%s"); //$NON-NLS-1$

        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("output").getAsString().contains("initial commit")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFailingCommandIsReportedAsAnErrorWithGitsOwnMessage() throws Exception
    {
        // git itself rejects this: the tool must surface the non-zero exit AND git's message,
        // rather than swallowing it into a bare failure. The message echoes the bad revision, so
        // the assertion holds without depending on git's wording (or locale).
        JsonObject result = run("show no-such-revision-xyz123"); //$NON-NLS-1$

        assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("exitCode").getAsInt() != 0); //$NON-NLS-1$
        assertTrue("git's own message must reach the caller: " + result, //$NON-NLS-1$
            result.get("output").getAsString().contains("no-such-revision-xyz123")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCredentialInTheRepositoryConfigIsRedactedFromRealGitOutput() throws Exception
    {
        // The secret never passes through the command — it lives in the repository config, and git
        // prints it back. Only an output-side redactor can catch that, which is exactly why this
        // case needs a real process.
        git("remote", "add", "origin", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "https://user:s3cr3t-token@example.com/team/repo.git"); //$NON-NLS-1$

        JsonObject result = run("remote -v"); //$NON-NLS-1$
        String output = result.get("output").getAsString(); //$NON-NLS-1$

        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(output, output.contains("origin")); //$NON-NLS-1$
        assertFalse("the secret must not reach the caller: " + output, //$NON-NLS-1$
            output.contains("s3cr3t-token")); //$NON-NLS-1$
        assertTrue(output, output.contains("example.com/team/repo.git")); //$NON-NLS-1$
    }

    @Test
    public void testStoredRemoteWhoseCredentialCarriesAnAsciiSpaceIsRefused() throws Exception
    {
        // Real git accepts a URL whose userinfo contains a space and writes it into the config
        // VERBATIM, so 'remote -v' would print the credential in full: the output redactor cannot
        // delimit an authority that carries whitespace, so such a remote is REFUSED rather than
        // masked. The space is built from its code point - a literal one would be indistinguishable
        // from formatting whitespace on review.
        String poisoned = "https://user:s3cr3t-token" + (char)0x20 //$NON-NLS-1$
            + "spaced@example.com/team/repo.git"; //$NON-NLS-1$
        git("remote", "add", "origin", poisoned); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        try (Repository repo = new FileRepositoryBuilder().findGitDir(repository.toFile()).build())
        {
            // Positive control for the whole test: had the setup dropped or normalised the space,
            // a refusal below would prove nothing. This is the parity the in-process check rests on
            // - what real git PERSISTS is exactly what JGit READS BACK, no probe process needed.
            String storedByRealGit = repo.getConfig().getString("remote", "origin", "url"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertEquals("real git must store the whitespace verbatim and JGit must read it back", //$NON-NLS-1$
                poisoned, storedByRealGit);

            String refusal = GitRemoteCheck.storedRemoteRefusal(repo, GitCommand.parseCommand("remote -v")); //$NON-NLS-1$

            assertNotNull("a stored credential that cannot be masked must be refused, not printed", //$NON-NLS-1$
                refusal);
            // The remote is named, so the caller knows which one to fix...
            assertTrue(refusal, refusal.contains("origin")); //$NON-NLS-1$
            // ...and nothing of the offending value leaks with it: no secret, no host, no URL.
            assertFalse(refusal, refusal.contains("s3cr3t-token")); //$NON-NLS-1$
            assertFalse(refusal, refusal.contains("example.com")); //$NON-NLS-1$
            assertFalse(refusal, refusal.contains("https://")); //$NON-NLS-1$
        }
    }

    @Test
    public void testRunsInTheGivenWorkTreeNotTheProcessDirectory() throws Exception
    {
        // The work tree is passed in, so the result must describe THIS repository even though the
        // JVM's own working directory is somewhere else entirely. Its folder is shown by name only.
        JsonObject result = run("rev-parse --show-toplevel"); //$NON-NLS-1$
        String output = result.get("output").getAsString().trim(); //$NON-NLS-1$

        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(com.ditrix.edt.mcp.server.utils.LocationScrubber.REPOSITORY, output);
    }

    /**
     * Control bytes leave ESCAPED. Git prints a commit message byte for byte, so an {@code ESC[31m}
     * stored in one is an ANSI command to whatever renders this output in a terminal, and a
     * {@code 0x01} is invisible to whatever reads it. Measured on git 2.35.1: {@code log --format=%s}
     * emits both RAW, which is why this needs a real process rather than a unit test of the helper.
     */
    @Test
    public void testControlBytesInGitOutputReachTheCallerEscaped() throws Exception
    {
        commitWithMessage("bad" + (char)0x01 + "msg"); //$NON-NLS-1$ //$NON-NLS-2$
        commitWithMessage((char)0x1B + "[31mred"); //$NON-NLS-1$

        // Positive control for the whole test: real git must PRINT the raw bytes here, or the
        // assertions below would hold against a setup that never stored them in the first place.
        String raw = gitOutput("log", "-2", "--format=%s"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("git itself must print the raw 0x01", raw.indexOf(0x01) >= 0); //$NON-NLS-1$
        assertTrue("git itself must print the raw ESC", raw.indexOf(0x1B) >= 0); //$NON-NLS-1$

        JsonObject result = run("log -2 --format=%s"); //$NON-NLS-1$
        String output = result.get("output").getAsString(); //$NON-NLS-1$

        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(output, output.contains("bad\\x01msg")); //$NON-NLS-1$
        assertTrue(output, output.contains("\\x1b[31mred")); //$NON-NLS-1$
        assertEquals("a raw C0 byte must not reach the caller: " + output, -1, output.indexOf(0x01)); //$NON-NLS-1$
        assertEquals("a raw ESC must not reach the caller: " + output, -1, output.indexOf(0x1B)); //$NON-NLS-1$
    }

    /**
     * Tab and the line break are the STRUCTURE of git's output - {@code status --short} is one entry
     * per line, a diff hunk is indented - so they are exempt from the escaping. (CR is exempt for the
     * same reason and is pinned by the unit table; git prints LF here on every platform.)
     */
    @Test
    public void testTabAndLineBreaksSurviveUnescaped() throws Exception
    {
        commitWithMessage("tab" + (char)0x09 + "here"); //$NON-NLS-1$ //$NON-NLS-2$
        Files.write(repository.resolve("tracked.txt"), //$NON-NLS-1$
            "changed line\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        Files.write(repository.resolve("untracked.txt"), //$NON-NLS-1$
            "x\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$

        String subject = run("log -1 --format=%s").get("output").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(subject, subject.contains("tab" + (char)0x09 + "here")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a tab is structure and must not be escaped: " + subject, //$NON-NLS-1$
            subject.contains("\\x09")); //$NON-NLS-1$

        String status = run("status --short").get("output").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a line break is structure and must not be escaped: " + status, //$NON-NLS-1$
            status.contains("\\x0a")); //$NON-NLS-1$
        assertTrue("the entries must stay on separate lines: " + status, //$NON-NLS-1$
            status.lines().filter(line -> !line.isBlank()).count() >= 2);
    }

    /**
     * The escaping runs AFTER the credential redaction, so it cannot hand back a secret the
     * redaction would otherwise have masked. Both carriers are exercised in one test: a credential
     * stored in the repository's own config (printed by {@code remote -v}) and one git prints out of
     * a commit message that ALSO carries a control byte, so one output holds both at once. (A diff
     * hunk over a file that contains a credential URL and a control byte would do just as well; the
     * commit message is simply the cheapest way to build such an output.)
     */
    @Test
    public void testEscapingDoesNotDefeatTheCredentialRedaction() throws Exception
    {
        git("remote", "add", "origin", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "https://user:s3cr3t-token@example.com/team/repo.git"); //$NON-NLS-1$
        commitWithMessage("see https://user:s3cr3t-token@example.com/team/repo.git" //$NON-NLS-1$
            + (char)0x01 + " end"); //$NON-NLS-1$

        String remotes = run("remote -v").get("output").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(remotes, remotes.contains("origin")); //$NON-NLS-1$
        assertFalse("the stored secret must not reach the caller: " + remotes, //$NON-NLS-1$
            remotes.contains("s3cr3t-token")); //$NON-NLS-1$

        String log = run("log -1 --format=%s").get("output").getAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        // Positive control: the line IS there, so the absence below is not the absence of an output.
        assertTrue(log, log.contains("example.com/team/repo.git")); //$NON-NLS-1$
        assertTrue("the control byte in the same output must be escaped: " + log, //$NON-NLS-1$
            log.contains("\\x01")); //$NON-NLS-1$
        assertFalse("the secret must not reach the caller: " + log, //$NON-NLS-1$
            log.contains("s3cr3t-token")); //$NON-NLS-1$
    }

    // ==================== #656: branch-changing subcommands share set_branch_infobase's lock ====================

    /** Holds {@link BranchBindingLock} on another thread until {@code release} opens; returns once it is held. */
    private static Thread holdTheBindingLock(CountDownLatch release) throws InterruptedException
    {
        CountDownLatch held = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            if (BranchBindingLock.tryLock())
            {
                try
                {
                    held.countDown();
                    release.await(30, TimeUnit.SECONDS);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                finally
                {
                    BranchBindingLock.unlock();
                }
            }
        });
        holder.start();
        assertTrue("the holder must take the lock", held.await(10, TimeUnit.SECONDS)); //$NON-NLS-1$
        return holder;
    }

    /**
     * A switch changes the branch the repository has checked out, so it waits while a binding change of
     * {@code set_branch_infobase} holds the shared lock, and runs once it is released.
     */
    @Test(timeout = 60_000)
    public void testASwitchWaitsWhileABindingChangeHoldsTheSharedLock() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = holdTheBindingLock(release);
        AtomicReference<JsonObject> result = new AtomicReference<>();
        Thread switching = new Thread(() -> {
            try
            {
                result.set(run("switch -c lock-656")); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
        });
        try
        {
            switching.start();
            switching.join(500);
            assertTrue("the switch must wait while a binding change holds the lock: " + result.get(), //$NON-NLS-1$
                switching.isAlive());
            release.countDown();
            switching.join(30_000);
            assertFalse("the switch must run once the lock is released", switching.isAlive()); //$NON-NLS-1$
            assertTrue(String.valueOf(result.get()), result.get().get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals("lock-656", gitOutput("rev-parse", "--abbrev-ref", "HEAD").trim()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        finally
        {
            release.countDown();
            holder.join(10_000);
            switching.join(10_000);
        }
    }

    /**
     * A {@code pull --rebase} (or a {@code pull} with {@code pull.rebase} configured) detaches HEAD while the rebase
     * runs, so a pull changes the branch the repository has checked out like a switch does: it waits while a binding
     * change of {@code set_branch_infobase} holds the shared lock, and runs once it is released.
     */
    @Test(timeout = 60_000)
    public void testAPullWaitsWhileABindingChangeHoldsTheSharedLock() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = holdTheBindingLock(release);
        AtomicReference<JsonObject> result = new AtomicReference<>();
        Thread pulling = new Thread(() -> {
            try
            {
                result.set(run("pull --rebase")); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
        });
        try
        {
            pulling.start();
            pulling.join(500);
            assertTrue("a pull must wait while a binding change holds the lock: " + result.get(), //$NON-NLS-1$
                pulling.isAlive());
            release.countDown();
            pulling.join(30_000);
            assertFalse("the pull must run once the lock is released", pulling.isAlive()); //$NON-NLS-1$
            // The test repository has no upstream, so git itself answers (non-zero): the process ran.
            assertTrue("git must have run the pull: " + result.get(), //$NON-NLS-1$
                result.get() != null && result.get().has("exitCode")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            holder.join(10_000);
            pulling.join(10_000);
        }
    }

    /** A read that changes no branch is not held up by the lock: the lock covers only what can move the branch. */
    @Test(timeout = 60_000)
    public void testAStatusDoesNotWaitForTheSharedLock() throws Exception
    {
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = holdTheBindingLock(release);
        try
        {
            long started = System.nanoTime();
            JsonObject status = run("status --short"); //$NON-NLS-1$
            long tookMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(String.valueOf(status), status.get("success").getAsBoolean()); //$NON-NLS-1$
            // The holder keeps the lock for up to 30 s: a status that waited for it would take that long.
            assertTrue("a status must not wait for the lock (took " + tookMillis + " ms)", //$NON-NLS-1$ //$NON-NLS-2$
                tookMillis < 15_000);
        }
        finally
        {
            release.countDown();
            holder.join(10_000);
        }
    }

    /**
     * {@code git stash branch <name>} checks a new branch out ("Switched to a new branch"), so it changes the branch
     * the repository has checked out like a switch does: it waits while a binding change of
     * {@code set_branch_infobase} holds the shared lock, and runs once it is released.
     */
    @Test(timeout = 60_000)
    public void testAStashBranchWaitsWhileABindingChangeHoldsTheSharedLock() throws Exception
    {
        Files.write(repository.resolve("tracked.txt"), //$NON-NLS-1$
            "stashed line\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$
        git("stash", "-q"); //$NON-NLS-1$ //$NON-NLS-2$
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = holdTheBindingLock(release);
        AtomicReference<JsonObject> result = new AtomicReference<>();
        Thread branching = new Thread(() -> {
            try
            {
                result.set(run("stash branch from-stash-656")); //$NON-NLS-1$
            }
            catch (Exception e)
            {
                throw new IllegalStateException(e);
            }
        });
        try
        {
            branching.start();
            branching.join(500);
            assertTrue("a stash branch must wait while a binding change holds the lock: " + result.get(), //$NON-NLS-1$
                branching.isAlive());
            assertEquals("nothing may be checked out while it waits", "master", //$NON-NLS-1$ //$NON-NLS-2$
                currentBranchOrMaster());
            release.countDown();
            branching.join(30_000);
            assertFalse("the stash branch must run once the lock is released", branching.isAlive()); //$NON-NLS-1$
            assertTrue(String.valueOf(result.get()), result.get().get("success").getAsBoolean()); //$NON-NLS-1$
            assertEquals("from-stash-656", gitOutput("rev-parse", "--abbrev-ref", "HEAD").trim()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        finally
        {
            release.countDown();
            holder.join(10_000);
            branching.join(10_000);
        }
    }

    /** The checked-out branch, with git's default initial branch ('master' or 'main') reported as 'master'. */
    private String currentBranchOrMaster() throws IOException, InterruptedException
    {
        String branch = gitOutput("rev-parse", "--abbrev-ref", "HEAD").trim(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return "main".equals(branch) ? "master" : branch; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The step after a branch-changing command - in production the workspace refresh, where EDT's workspace catches
     * up with the new branch - runs while the shared lock is still held, so no detach takes the lock between the
     * checkout and EDT seeing it. After a command that moves no branch the step runs without the lock.
     */
    @Test(timeout = 60_000)
    public void testTheStepAfterABranchChangeRunsUnderTheSharedLock() throws Exception
    {
        AtomicReference<Boolean> heldAfterSwitch = new AtomicReference<>();
        String switched = GitRepositoryCommand.runGit(GitCommand.parseCommand("switch -c step-656"), repository.toFile(), //$NON-NLS-1$
            () -> heldAfterSwitch.set(BranchBindingLock.isHeldByCurrentThread()));
        assertTrue(switched, JsonParser.parseString(switched).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("the step after a switch must run under the lock", Boolean.TRUE, heldAfterSwitch.get()); //$NON-NLS-1$
        assertFalse("the lock is released once the step is done", BranchBindingLock.isHeldByCurrentThread()); //$NON-NLS-1$

        AtomicReference<Boolean> heldAfterStatus = new AtomicReference<>();
        GitRepositoryCommand.runGit(GitCommand.parseCommand("status --short"), repository.toFile(), //$NON-NLS-1$
            () -> heldAfterStatus.set(BranchBindingLock.isHeldByCurrentThread()));
        assertEquals("the step after a status runs, without the lock", Boolean.FALSE, heldAfterStatus.get()); //$NON-NLS-1$
    }

    /**
     * {@code git init} (#934) creates the repository in the folder, with the initial branch asked for,
     * leaves the files already there untouched and untracked, runs the refresh step, and tells the
     * caller what is left to do in EDT.
     */
    @Test(timeout = 60_000)
    public void testInitCreatesARepositoryInTheFolderOnTheRequestedBranch() throws Exception
    {
        Path folder = scratchFolder();
        Files.write(folder.resolve("Configuration.mdo"), "<mdclass/>\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$
        AtomicReference<Boolean> refreshed = new AtomicReference<>(Boolean.FALSE);

        String json = GitInit.runInit(GitCommand.parseCommand("init -b trunk"), folder.toFile(), //$NON-NLS-1$
            () -> refreshed.set(Boolean.TRUE));
        JsonObject result = JsonParser.parseString(json).getAsJsonObject();

        assertTrue(json, result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(GitInit.INIT_NEXT_STEP, result.get("nextStep").getAsString()); //$NON-NLS-1$
        assertEquals("the workspace refresh runs after the process", Boolean.TRUE, refreshed.get()); //$NON-NLS-1$
        assertTrue("the repository is the folder's own", Files.isDirectory(folder.resolve(".git"))); //$NON-NLS-1$
        try (Repository created = new FileRepositoryBuilder().setGitDir(folder.resolve(".git").toFile()).build()) //$NON-NLS-1$
        {
            assertEquals("refs/heads/trunk", created.getFullBranch()); //$NON-NLS-1$
            assertEquals(folder.toFile().getCanonicalFile(), created.getWorkTree().getCanonicalFile());
        }
        assertEquals("an existing file is left as it was", "<mdclass/>\n", //$NON-NLS-1$ //$NON-NLS-2$
            new String(Files.readAllBytes(folder.resolve("Configuration.mdo")), StandardCharsets.UTF_8)); //$NON-NLS-1$
        HelperResult status = runHelper(folder, Arrays.asList(gitExecutable, "status", "--porcelain")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(status.output, 0, status.exitCode);
        assertTrue("and is untracked - init stages nothing: " + status.output, //$NON-NLS-1$
            status.output.contains("?? Configuration.mdo")); //$NON-NLS-1$
    }

    /** Real git reads the accepted cluster {@code -qb<name>} exactly as the grammar does: quiet, branch main. */
    @Test(timeout = 60_000)
    public void testInitClusterIsReadByGitAsTheGrammarReadsIt() throws Exception
    {
        Path folder = scratchFolder();
        JsonObject result = JsonParser.parseString(
            GitInit.runInit(GitCommand.parseCommand("init -qbmain"), folder.toFile(), null)).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("quiet: git printed nothing", "", result.get("output").getAsString().trim()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        try (Repository created = new FileRepositoryBuilder().setGitDir(folder.resolve(".git").toFile()).build()) //$NON-NLS-1$
        {
            assertEquals("refs/heads/main", created.getFullBranch()); //$NON-NLS-1$
        }
    }

    /** A failed init is a failure with git's message and no next step to follow. */
    @Test(timeout = 60_000)
    public void testAFailedInitCarriesNoNextStep() throws Exception
    {
        Path folder = scratchFolder();
        // A '.git' file git cannot follow makes it fail; the tool's own refusal is bypassed on purpose
        // by driving the run seam directly.
        Files.write(folder.resolve(".git"), "not a gitfile\n".getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = JsonParser.parseString(
            GitInit.runInit(GitCommand.parseCommand("init"), folder.toFile(), null)).getAsJsonObject(); //$NON-NLS-1$
        assertFalse(result.toString(), result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.toString(), result.get("exitCode").getAsInt() != 0); //$NON-NLS-1$
        assertFalse("no next step after a failure: " + result, result.has("nextStep")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * git itself DOES create a repository nested inside another (positive control), which is exactly
     * why the tool's refusal is needed: for a folder inside this test's repository it refuses and says
     * where the repository's root is relative to the project folder, without naming a folder.
     */
    @Test(timeout = 60_000)
    public void testANestedInitIsRefusedAlthoughGitWouldRunIt() throws Exception
    {
        Path nested = Files.createDirectories(repository.resolve("projects").resolve("Sales")); //$NON-NLS-1$ //$NON-NLS-2$
        String refusal = GitRepositoryBoundary.existingRepositoryRefusal(nested.toFile(), "Sales"); //$NON-NLS-1$
        assertNotNull("a folder inside a work tree must be refused", refusal); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("lies inside that repository")); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("whose root is 2 folders above the project folder")); //$NON-NLS-1$
        assertFalse(refusal, refusal.contains(repository.toString()));
        assertFalse(refusal, refusal.contains(repository.toRealPath().toString()));

        Path control = Files.createDirectories(repository.resolve("control")); //$NON-NLS-1$
        HelperResult nestedByGit = runHelper(control, Arrays.asList(gitExecutable, "init", "-q")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("git nests a repository without complaint: " + nestedByGit.output, 0, nestedByGit.exitCode); //$NON-NLS-1$
        assertTrue(Files.isDirectory(control.resolve(".git"))); //$NON-NLS-1$
    }

    /**
     * In a LINKED worktree ({@code git worktree add}) the refusal places the root at the worktree folder -
     * where the project's files are - not at its git directory under {@code .git/worktrees}, which is what
     * the bundled JGit reports for one (it sees a linked worktree as bare).
     */
    @Test(timeout = 60_000)
    public void testANestedInitInALinkedWorktreeNamesTheWorktreeFolder() throws Exception
    {
        Path linked = scratchFolder().resolve("linked"); //$NON-NLS-1$
        git("worktree", "add", "-q", "-b", "linked-934", linked.toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        Path nested = Files.createDirectories(linked.resolve("projects").resolve("Sales")); //$NON-NLS-1$ //$NON-NLS-2$

        String refusal = GitRepositoryBoundary.existingRepositoryRefusal(nested.toFile(), "Sales"); //$NON-NLS-1$

        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("whose root is 2 folders above the project folder")); //$NON-NLS-1$
        assertFalse(refusal, refusal.contains(linked.toRealPath().toString()));
        assertFalse(refusal, refusal.contains("worktrees")); //$NON-NLS-1$
        git("worktree", "remove", "--force", linked.toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The machine can make a plain {@code init} create what the grammar refuses: {@code GIT_DEFAULT_HASH}
     * in EDT's environment a SHA-256 repository (unreadable for the bundled JGit), and
     * {@code core.sharedRepository} in the user's configuration a shared one. Real git, both ways: the
     * hostile setup really does it without the pins (positive control), and does not with them.
     */
    @Test(timeout = 60_000)
    public void testTheInitPinsDefeatAHostileEnvironmentAndConfiguration() throws Exception
    {
        Path home = scratchFolder();
        Path hostileConfig = home.resolve("hostile.gitconfig"); //$NON-NLS-1$
        Files.write(hostileConfig, ("[core]\n\tsharedRepository = group\n" //$NON-NLS-1$
            + "[init]\n\tdefaultObjectFormat = sha256\n\tdefaultRefFormat = reftable\n") //$NON-NLS-1$
            .getBytes(StandardCharsets.UTF_8));
        Map<String, String> hostile = new java.util.HashMap<>();
        hostile.put("GIT_CONFIG_GLOBAL", hostileConfig.toString()); //$NON-NLS-1$
        hostile.put("GIT_DEFAULT_HASH", "sha256"); //$NON-NLS-1$ //$NON-NLS-2$

        Path unpinned = Files.createDirectories(home.resolve("unpinned")); //$NON-NLS-1$
        HelperResult control = runHelperWithEnv(unpinned,
            new ArrayList<>(Arrays.asList(gitExecutable, "init", "-q")), new java.util.HashMap<>(hostile)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(control.output, 0, control.exitCode);
        String controlConfig = new String(Files.readAllBytes(unpinned.resolve(".git").resolve("config")), //$NON-NLS-1$ //$NON-NLS-2$
            StandardCharsets.UTF_8);
        assertTrue("positive control: the hostile setup makes a SHA-256 repository: " + controlConfig, //$NON-NLS-1$
            controlConfig.contains("objectformat = sha256")); //$NON-NLS-1$
        assertTrue("positive control: ... and a shared one: " + controlConfig, //$NON-NLS-1$
            controlConfig.contains("sharedrepository")); //$NON-NLS-1$

        Path pinned = Files.createDirectories(home.resolve("pinned")); //$NON-NLS-1$
        List<String> command = new ArrayList<>(Arrays.asList(gitExecutable, "init", "-q")); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, String> env = new java.util.HashMap<>(hostile);
        GitEnvironment.applyInitDefaults(command, env);
        HelperResult result = runHelperWithEnv(pinned, command, env);
        assertEquals(result.output, 0, result.exitCode);
        String config = new String(Files.readAllBytes(pinned.resolve(".git").resolve("config")), //$NON-NLS-1$ //$NON-NLS-2$
            StandardCharsets.UTF_8);
        assertFalse("the pinned init must create a SHA-1 repository: " + config, config.contains("objectformat")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the pinned init must not create a shared repository: " + config, //$NON-NLS-1$
            config.contains("sharedrepository")); //$NON-NLS-1$
    }

    /** {@link #runHelper} with extra environment variables applied after the scrub. */
    private static HelperResult runHelperWithEnv(Path workingDirectory, List<String> command,
        Map<String, String> extra) throws IOException, InterruptedException
    {
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.directory(workingDirectory.toFile());
        scrubGitEnvironment(builder.environment());
        builder.environment().putAll(extra);
        Process process = builder.start();
        process.getOutputStream().close();
        AtomicReference<String> captured = new AtomicReference<>(""); //$NON-NLS-1$
        Thread drain = new Thread(() -> captured.set(readAllQuietly(process)), "git-helper-drain"); //$NON-NLS-1$
        drain.setDaemon(true);
        drain.start();
        if (!process.waitFor(HELPER_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        {
            killAndAwait(process);
            fail("helper git hung: " + command); //$NON-NLS-1$
        }
        drain.join(TimeUnit.SECONDS.toMillis(5));
        return new HelperResult(process.exitValue(), captured.get());
    }

    /** A temporary folder outside every repository, deleted after the test. */
    private Path scratchFolder() throws IOException
    {
        Path folder = Files.createTempDirectory("git-init-exec"); //$NON-NLS-1$
        scratch.add(folder);
        Assume.assumeTrue("the temporary directory lies inside a git repository on this machine", //$NON-NLS-1$
            GitRepositoryBoundary.existingRepositoryRefusal(folder.toFile(), "scratch") == null); //$NON-NLS-1$
        return folder;
    }

    /**
     * Codex P1 on #928 (round 5): a command of this tool that switches the work tree is a branch change of this
     * server - the step after it gets the change registered before the process ran, the lifecycle
     * {@code switch_git_branch} uses (#922). A command that moves only a ref, or none, gets no change.
     */
    @Test(timeout = 60_000)
    public void testASwitchOfTheWorkTreeIsABranchChangeOfThisServer() throws Exception
    {
        AtomicReference<GitCheckoutSupport.BranchChange> afterSwitch = new AtomicReference<>();
        String switched = GitRepositoryCommand.runGitWith(GitCommand.parseCommand("switch -c reload-922"), repository.toFile(), //$NON-NLS-1$
            afterSwitch::set);
        assertTrue(switched, JsonParser.parseString(switched).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("a switch reaches its step as a registered branch change", afterSwitch.get() != null); //$NON-NLS-1$

        AtomicReference<GitCheckoutSupport.BranchChange> afterBranch = new AtomicReference<>();
        AtomicBoolean branchStepRan = new AtomicBoolean();
        GitRepositoryCommand.runGitWith(GitCommand.parseCommand("branch other-922"), repository.toFile(), change -> { //$NON-NLS-1$
            branchStepRan.set(true);
            afterBranch.set(change);
        });
        assertTrue(branchStepRan.get());
        assertNull("a ref-only command rewrites no work tree", afterBranch.get()); //$NON-NLS-1$

        AtomicBoolean statusStepRan = new AtomicBoolean();
        AtomicReference<GitCheckoutSupport.BranchChange> afterStatus = new AtomicReference<>();
        GitRepositoryCommand.runGitWith(GitCommand.parseCommand("status --short"), repository.toFile(), change -> { //$NON-NLS-1$
            statusStepRan.set(true);
            afterStatus.set(change);
        });
        assertTrue(statusStepRan.get());
        assertNull(afterStatus.get());
    }

    /**
     * Codex P2 on #928 (round 6): the project of a nested repository is not part of the outer repository's branch
     * switch - the switch registers only the projects that repository checks out.
     */
    @Test(timeout = 120_000)
    public void testANestedRepositorysProjectIsNotRegisteredWithTheSwitch() throws Exception
    {
        Path outerDir = Files.createDirectories(repository.resolve("Outer922")); //$NON-NLS-1$
        Path nestedRepo = Files.createDirectories(repository.resolve("nested922")); //$NON-NLS-1$
        Files.createDirectories(nestedRepo.resolve(".git")); //$NON-NLS-1$
        Path innerDir = Files.createDirectories(nestedRepo.resolve("Inner922")); //$NON-NLS-1$
        org.eclipse.core.resources.IProject outer = createProjectAt("GitOuter922r6", outerDir); //$NON-NLS-1$
        org.eclipse.core.resources.IProject inner = createProjectAt("GitInner922r6", innerDir); //$NON-NLS-1$
        try
        {
            AtomicReference<GitCheckoutSupport.BranchChange> change = new AtomicReference<>();
            String switched = GitRepositoryCommand.runGitWith(GitCommand.parseCommand("switch -c nested-922"), //$NON-NLS-1$
                repository.toFile(), change::set);
            assertTrue(switched, JsonParser.parseString(switched).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
            List<String> registered = com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects.names(change.get().projects());
            assertTrue(String.valueOf(registered), registered.contains("GitOuter922r6")); //$NON-NLS-1$
            assertFalse("a nested repository's project is not part of the switch: " + registered, //$NON-NLS-1$
                registered.contains("GitInner922r6")); //$NON-NLS-1$
        }
        finally
        {
            outer.delete(false, true, new org.eclipse.core.runtime.NullProgressMonitor());
            inner.delete(false, true, new org.eclipse.core.runtime.NullProgressMonitor());
        }
    }

    @Test
    public void switchChecksOutTheLocalBranchEvenWhenATagHasTheSameShortName() throws Exception
    {
        String target = gitOutput("rev-parse", "HEAD").trim();
        git("branch", "release-1592");
        Files.writeString(repository.resolve("tracked.txt"), "tag content\n");
        git("commit", "-qam", "tag commit");
        git("tag", "--no-sign", "release-1592");
        String tag = gitOutput("rev-parse", "refs/tags/release-1592").trim();
        assertFalse(tag.equals(target));
        git("update-ref", "refs/remotes/origin/release-1592", tag);
        var project = createProjectAt("GitSwitch1592", Files.createDirectory(repository.resolve("project")));
        // The headless test workspace has no EDT project or infobase manager for a plain project.
        try (var swap = ActivatorSwap.install(activator -> {}))
        {
            var tool = new SwitchGitBranchTool();
            String refused = tool.execute(Map.of("projectName", project.getName(), "branch", "refs/tags/release-1592"));
            assertTrue(refused, refused.contains("which is not a branch"));
            String remote = tool.execute(Map.of("projectName", project.getName(), "branch", "origin/release-1592"));
            assertTrue(remote, remote.contains("remote-tracking ref 'refs/remotes/origin/release-1592'"));
            String hash = tool.execute(Map.of("projectName", project.getName(), "branch", target));
            assertTrue(hash, hash.contains("Branch not found: '" + target + "'"));
            assertEquals(tag, gitOutput("rev-parse", "HEAD").trim());
            String answer = tool.execute(Map.of("projectName", project.getName(), "branch", "release-1592",
                "waitSeconds", "0"));
            JsonObject result = JsonParser.parseString(answer).getAsJsonObject();
            assertTrue(answer, result.get("success").getAsBoolean());
            var job = BackgroundJobs.shared().await(result.get("jobId").getAsString(), 120_000);
            assertEquals(BackgroundJobs.Status.DONE, job.getStatus());
            result = JsonParser.parseString((String)job.getResult()).getAsJsonObject();
            assertTrue(result.toString(), result.get("success").getAsBoolean());
            assertEquals("release-1592", result.get("branch").getAsString());
            assertEquals("refs/heads/release-1592", gitOutput("symbolic-ref", "HEAD").trim());
            assertEquals(target, gitOutput("rev-parse", "HEAD").trim());
            assertEquals("first line", Files.readString(repository.resolve("tracked.txt")).trim());
            assertEquals(tag, gitOutput("rev-parse", "refs/tags/release-1592").trim());
            String already = tool.execute(Map.of("projectName", project.getName(), "branch", "refs/heads/release-1592"));
            assertTrue(already, already.contains("Already on branch 'release-1592'"));
        }
        finally
        {
            project.delete(false, true, null);
        }
    }

    /** An open workspace project whose content lives at {@code location}. */
    private static org.eclipse.core.resources.IProject createProjectAt(String name, Path location) throws Exception
    {
        org.eclipse.core.resources.IWorkspace workspace = org.eclipse.core.resources.ResourcesPlugin.getWorkspace();
        org.eclipse.core.resources.IProject project = workspace.getRoot().getProject(name);
        org.eclipse.core.resources.IProjectDescription description = workspace.newProjectDescription(name);
        description.setLocation(org.eclipse.core.runtime.Path.fromOSString(location.toString()));
        project.create(description, new org.eclipse.core.runtime.NullProgressMonitor());
        project.open(new org.eclipse.core.runtime.NullProgressMonitor());
        return project;
    }

    /** Parses {@code command} through the production parser and runs it in the test repository. */
    private JsonObject run(String command) throws Exception
    {
        List<String> argv = GitCommand.parseCommand(command);
        String json = GitRepositoryCommand.runGit(argv, repository.toFile());
        return JsonParser.parseString(json).getAsJsonObject();
    }

    /**
     * Commits {@code message} verbatim, with no working-tree change of its own.
     * <p>
     * The message travels through a FILE rather than an argv element on purpose: a C0 byte in a
     * process argument would depend on the platform's command-line encoding, and a setup that
     * silently mangled it would make every assertion that reads the message back prove nothing.
     * {@code --cleanup=verbatim} stops git from rewriting what the file holds. The file is created
     * OUTSIDE the repository, or it would itself show up as an untracked entry in
     * {@code status --short}.
     */
    private void commitWithMessage(String message) throws IOException, InterruptedException
    {
        Path messageFile = Files.createTempFile("git-tool-message", ".txt"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            Files.write(messageFile, message.getBytes(StandardCharsets.UTF_8));
            git("commit", "-q", "--allow-empty", "--cleanup=verbatim", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                "-F", messageFile.toString()); //$NON-NLS-1$
        }
        finally
        {
            Files.deleteIfExists(messageFile);
        }
    }

    /** Runs a helper git command directly (test setup, not through the tool under test). */
    private void git(String... args) throws IOException, InterruptedException
    {
        gitOutput(args);
    }

    /**
     * Runs a helper git command directly and returns its output - for a positive control that says
     * what real git PRINTS, independently of what the tool then does with it.
     */
    private String gitOutput(String... args) throws IOException, InterruptedException
    {
        List<String> argv = new ArrayList<>();
        argv.add(gitExecutable);
        // Per-command isolation from a machine-wide hooks path / init template, either of which
        // could make the setup fail or hang on someone's workstation.
        argv.add("-c"); //$NON-NLS-1$
        argv.add("core.hooksPath="); //$NON-NLS-1$
        argv.add("-c"); //$NON-NLS-1$
        argv.add("init.templateDir="); //$NON-NLS-1$
        argv.addAll(Arrays.asList(args));

        HelperResult result = runHelper(repository, argv);
        assertEquals("helper git failed: " + argv + " -> " + result.output, 0, result.exitCode); //$NON-NLS-1$ //$NON-NLS-2$
        return result.output;
    }

    /**
     * Runs a helper process with a scrubbed environment, draining its output on a separate thread
     * so a process that never closes stdout cannot outlive {@link #HELPER_TIMEOUT_SECONDS}.
     */
    private static HelperResult runHelper(Path workingDirectory, List<String> argv)
        throws IOException, InterruptedException
    {
        ProcessBuilder builder = new ProcessBuilder(argv).redirectErrorStream(true);
        if (workingDirectory != null)
        {
            builder.directory(workingDirectory.toFile());
        }
        scrubGitEnvironment(builder.environment());

        Process process = builder.start();
        process.getOutputStream().close();
        AtomicReference<String> captured = new AtomicReference<>(""); //$NON-NLS-1$
        Thread drain = new Thread(() -> captured.set(readAllQuietly(process)), "git-helper-drain"); //$NON-NLS-1$
        drain.setDaemon(true);
        drain.start();
        try
        {
            if (!process.waitFor(HELPER_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            {
                boolean died = killAndAwait(process);
                drain.join(TimeUnit.SECONDS.toMillis(5));
                fail("helper git hung for " + HELPER_TIMEOUT_SECONDS + "s and was killed" //$NON-NLS-1$
                    + (died ? "" : " (it did NOT die)") + ": " + argv + " -> " + captured.get()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            drain.join(TimeUnit.SECONDS.toMillis(5));
            return new HelperResult(process.exitValue(), captured.get());
        }
        finally
        {
            if (process.isAlive())
            {
                killAndAwait(process);
            }
        }
    }

    /**
     * Kills a helper process and waits for it to actually go away, closing its output stream so a
     * drain thread blocked on a survivor's pipe is released too.
     *
     * @param process the process to kill
     * @return {@code true} when it terminated within the grace period
     */
    private static boolean killAndAwait(Process process) throws InterruptedException
    {
        process.destroyForcibly();
        boolean died = process.waitFor(5, TimeUnit.SECONDS);
        try
        {
            process.getInputStream().close();
        }
        catch (IOException e)
        {
            // Already closed by the drain thread - nothing to release.
        }
        return died;
    }

    /**
     * Drops every {@code GIT_*} variable the developer's shell may carry ({@code GIT_DIR} and
     * {@code GIT_WORK_TREE} would silently retarget the setup at another repository, and
     * {@code GIT_CONFIG_COUNT} can inject arbitrary config) and points the global/system config at
     * a path that does not exist, so only the repository-local config applies.
     */
    private static void scrubGitEnvironment(Map<String, String> environment)
    {
        environment.keySet().removeIf(name -> name.toUpperCase(java.util.Locale.ROOT).startsWith("GIT_")); //$NON-NLS-1$
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null/no-such-gitconfig"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("GIT_CONFIG_SYSTEM", "/dev/null/no-such-gitconfig"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("GIT_CONFIG_NOSYSTEM", "1"); //$NON-NLS-1$ //$NON-NLS-2$
        environment.put("GIT_TERMINAL_PROMPT", "0"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Reads a process's merged output to completion; a read failure yields what was read so far. */
    private static String readAllQuietly(Process process)
    {
        try (InputStream in = process.getInputStream();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream())
        {
            byte[] chunk = new byte[4096];
            int read;
            while ((read = in.read(chunk)) > 0)
            {
                buffer.write(chunk, 0, read);
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
        catch (IOException e)
        {
            return "<read failed: " + e.getMessage() + ">"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** Exit code + merged output of a helper process. */
    private static final class HelperResult
    {
        final int exitCode;
        final String output;

        HelperResult(int exitCode, String output)
        {
            this.exitCode = exitCode;
            this.output = output;
        }
    }
}
