/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.host.Log;

/** Builds a non-interactive Git process with the repository and transport settings pinned. */
final class GitEnvironment
{
    private GitEnvironment()
    {
    }

    /**
     * The sentinel "signing program": an ABSOLUTE path that cannot exist, so git fails to sign
     * immediately instead of opening a pinentry dialog. Absolute (not a bare name) so it is never
     * resolved through {@code PATH}, where an executable of that name could in principle exist.
     */
    private static final String SIGNING_DISABLED_PROGRAM =
        "/nonexistent/edt-mcp-signing-disabled"; //$NON-NLS-1$

    /** Seconds the {@code git config --get core.sshCommand} probe may take before it is killed. */
    private static final int CONFIG_PROBE_TIMEOUT_SECONDS = 5;

    /**
     * The process a validated command runs as: the command with the non-interactive config, run in
     * {@code workTree}, stderr merged, the hardened environment - and, for {@code init}, the
     * repository-format pins of {@link #applyInitDefaults}. Package-visible so a test can see what
     * the process would get without running it.
     *
     * @param argv the validated argument vector ({@code git} first)
     * @param workTree the directory git runs in
     * @return the configured, not yet started process builder
     */
    static ProcessBuilder processFor(List<String> argv, File workTree)
    {
        ProcessBuilder builder = new ProcessBuilder(withNonInteractiveConfig(argv));
        builder.directory(workTree);
        builder.redirectErrorStream(true);
        hardenEnv(builder.environment(), workTree, argv.get(0));
        if (argv.size() > 1 && (GitCommand.INIT.equals(argv.get(1)) || GitCommand.CLONE.equals(argv.get(1))))
        {
            // A clone creates a repository too: of an EMPTY remote it takes the machine's default
            // format, and a core.sharedRepository of the machine makes it a shared one.
            applyInitDefaults(builder.command(), builder.environment());
        }
        return builder;
    }

    /**
     * The {@code -c} pins {@code init} runs with (#934), each a setting of the MACHINE that would make
     * {@code init} create what its grammar refuses on the command line:
     * <ul>
     * <li>{@code core.sharedRepository=false} - a {@code core.sharedRepository} in the user's or the
     * system configuration makes a plain {@code init} a shared one (measured on git 2.35:
     * {@code group} writes {@code sharedrepository = 1} and {@code receive.denyNonFastforwards}), the
     * same as the refused {@code --shared};</li>
     * <li>{@code init.defaultObjectFormat=sha1} and {@code init.defaultRefFormat=files} - the
     * configuration spellings of {@code --object-format} / {@code --ref-format}; git versions that
     * do not know them ignore them.</li>
     * </ul>
     * Command-line configuration overrides every configuration file. The other defaults stay the
     * user's, as in their terminal: {@code init.defaultBranch}, {@code init.templateDir} (the hooks
     * a template installs run with the user's authority anyway, like every repository hook here).
     */
    private static final List<String> INIT_CONFIG_PINS = List.of(
        "-c", "core.sharedRepository=false", //$NON-NLS-1$ //$NON-NLS-2$
        "-c", "init.defaultObjectFormat=sha1", //$NON-NLS-1$ //$NON-NLS-2$
        "-c", "init.defaultRefFormat=files"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Pins the format of the repository {@code init} creates, whatever the machine's environment and
     * configuration say: the {@link #INIT_CONFIG_PINS} after the executable, and the environment
     * variables that choose the format ({@code GIT_DEFAULT_HASH}, {@code GIT_DEFAULT_REF_FORMAT}) set
     * to the defaults. The hash matters most: a SHA-256 repository is one the bundled JGit 6.8 opens but
     * cannot read a single object of (measured), and {@code GIT_DEFAULT_HASH=sha256} in EDT's
     * environment produced exactly that from a plain {@code init} (measured on git 2.35). The variables
     * are SET rather than removed: in git's own precedence a variable wins over its configuration key
     * ({@code init.defaultObjectFormat} / {@code init.defaultRefFormat}), so setting both leaves the
     * same answer whichever of the two a given git version consults.
     *
     * @param command the command to run ({@code git} first), modified in place
     * @param env the process environment, modified in place
     */
    static void applyInitDefaults(List<String> command, Map<String, String> env)
    {
        command.addAll(1, INIT_CONFIG_PINS);
        env.put("GIT_DEFAULT_HASH", "sha1"); //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_DEFAULT_REF_FORMAT", "files"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Returns the ssh command the repository's configuration asks for, or {@code null} when none is
     * configured. Read with a plain {@code git config --get} in the work tree, so it honours the same
     * repo / global / system precedence git itself would apply.
     * <p>
     * Only consulted to decide whether we may install our own non-interactive ssh command - never
     * executed here.
     *
     * @param workTree the repository work tree to read the configuration in
     * @param gitExecutable the main call's executable token, preserving the host's lookup
     * @return the configured command, or {@code null} when unset, empty or unreadable
     */
    private static String configuredSshCommand(File workTree, String gitExecutable)
    {
        Process process = null;
        try
        {
            ProcessBuilder probe =
                new ProcessBuilder(withNonInteractiveConfig(
                    List.of(gitExecutable, "config", "--get", "core.sshCommand"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            probe.directory(workTree);
            probe.redirectErrorStream(true);
            scrubInheritedGitEnv(probe.environment());
            process = probe.start();
            // Drain CONCURRENTLY with the timed wait. Reading first would hang forever on a git that
            // never returns (a config include on a stalled network path); waiting first would hang
            // git itself once an oversized value fills the pipe - and that false timeout would make
            // us install our own ssh command over the user's.
            AtomicReference<String> firstLine = new AtomicReference<>();
            Thread drain = drainProbe(process, firstLine);
            if (!process.waitFor(CONFIG_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            {
                GitProcessTree.killTree(process);
                // killTree only signals the process - it never closes OUR read end, so a drain still
                // blocked on a pipe a surviving grandchild holds needs this to finish.
                joinDrain(drain);
                GitProcess.closeQuietly(process.getInputStream());
                return null;
            }
            if (!joinDrain(drain))
            {
                // Still stuck on the pipe: there is no value here we could trust - and the reader
                // must not be left blocked forever, so close our end the way runGit does.
                GitProcess.closeQuietly(process.getInputStream());
                return null;
            }
            return probeValue(process.exitValue(), firstLine.get());
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
        catch (IOException | RuntimeException e) // NOSONAR the probe must never fail the git call
        {
            Log.error(GitFailureLog.typesOnly("git: reading core.sshCommand failed", e), null); //$NON-NLS-1$
            return null;
        }
        finally
        {
            if (process != null)
            {
                if (process.isAlive())
                {
                    GitProcessTree.killTree(process);
                }
                GitProcess.closeQuietly(process.getInputStream());
            }
        }
    }

    private static String probeValue(int exitCode, String value)
    {
        if (exitCode != 0 || value == null || value.isBlank())
        {
            return null;
        }
        return value.trim();
    }

    private static Thread drainProbe(Process process, AtomicReference<String> firstLine)
    {
        Thread drain = new Thread(() -> {
            try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
            {
                firstLine.set(reader.readLine());
                // keep draining so git can finish writing
                reader.transferTo(Writer.nullWriter());
            }
            catch (IOException e) // NOSONAR the probe result is best-effort by design
            {
                firstLine.set(null);
            }
        }, "git-config-probe"); //$NON-NLS-1$
        drain.setDaemon(true);
        drain.start();
        return drain;
    }

    /**
     * Waits briefly for the probe's drain thread to finish.
     *
     * @param drain the drain thread
     * @return {@code true} when it finished, so its captured value is complete and visible here
     */
    private static boolean joinDrain(Thread drain)
    {
        try
        {
            drain.join(GitProcess.DRAIN_JOIN_MILLIS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
        return !drain.isAlive();
    }

    /**
     * The hardening options this tool prepends to every git call, exposed so a unit test can assert
     * the non-interactive guarantees without spawning git. Package-private on purpose.
     *
     * @return the config tokens applied to a call
     */
    static List<String> nonInteractiveConfigForTest()
    {
        return withNonInteractiveConfig(List.of("git")); //$NON-NLS-1$
    }

    /**
     * Inserts {@code -c core.askPass=} right after the {@code git} executable, so a {@code core.askPass}
     * configured in the machine's gitconfig cannot pop a GUI credential dialog for this call. The
     * caller-supplied tokens are untouched (and {@code --config}/{@code --config-env} stay blocked for
     * them), so this adds no new injection surface.
     *
     * @param argv the parsed command ({@code git} first)
     * @return a new argv with the non-interactive config option applied
     */
    private static List<String> withNonInteractiveConfig(List<String> argv)
    {
        List<String> command = new ArrayList<>(argv.size() + 2);
        command.add(argv.get(0));
        command.add("-c"); //$NON-NLS-1$
        command.add("core.askPass="); //$NON-NLS-1$
        // GIT_TERMINAL_PROMPT / core.askPass cover git's own prompts, NOT a credential HELPER: a
        // GUI-capable one (Git Credential Manager) pops its own window when no credential is cached.
        // credential.interactive=false is the documented knob that keeps such a helper silent, so a
        // missing credential fails fast instead of blocking an unattended call on a dialog. Helpers
        // that do not know the key ignore it, so a cached credential still works as before.
        command.add("-c"); //$NON-NLS-1$
        command.add("credential.interactive=false"); //$NON-NLS-1$
        // A configured commit.gpgSign / tag.gpgSign would launch gpg-agent's pinentry - a GUI prompt
        // none of the other settings cover. Signing is work an unattended agent cannot complete, so it
        // is off for this call; the caller cannot force it back on (-S / --gpg-sign are blocked).
        command.add("-c"); //$NON-NLS-1$
        command.add("commit.gpgSign=false"); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("tag.gpgSign=false"); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("push.gpgSign=false"); //$NON-NLS-1$
        // tag.forceSignAnnotated=true signs an annotated tag even with tag.gpgSign=false.
        command.add("-c"); //$NON-NLS-1$
        command.add("tag.forceSignAnnotated=false"); //$NON-NLS-1$
        // THE signing guarantee: with no usable gpg program, any signing request - however it was
        // spelled, and whatever the repository config says - fails immediately with a git error
        // instead of opening the gpg-agent pinentry dialog an unattended session cannot answer.
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.openpgp.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.x509.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.ssh.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        // With gpg.format=ssh and no user.signingKey, git runs this helper BEFORE the signing program
        // - a configured one could prompt. Empty it so key discovery cannot become interactive.
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.ssh.defaultKeyCommand="); //$NON-NLS-1$
        // Keep repository-specified helper programs out of unattended reads. Filters and
        // credential helpers remain a trust boundary. Git treats /dev/null as the disabled hooks path.
        command.addAll(List.of("-c", "safe.bareRepository=explicit", "-c", "core.fsmonitor=false", //$NON-NLS-1$
            "-c", "core.hooksPath=/dev/null")); //$NON-NLS-1$
        if (argv.size() > 1)
        {
            String subcommand = argv.get(1);
            command.add(subcommand);
            if ("diff".equals(subcommand) || "show".equals(subcommand) || "log".equals(subcommand)) //$NON-NLS-1$
            {
                command.add("--no-ext-diff"); //$NON-NLS-1$
                command.add("--no-textconv"); //$NON-NLS-1$
            }
            command.addAll(argv.subList(2, argv.size()));
        }
        return command;
    }

    /**
     * Sets the safe, non-interactive git environment and drops inherited {@code GIT_*} variables that
     * could redirect git to another repository, config, object store, exec-path or proxy program than the
     * resolved one. Auth-related variables (SSH, credential helpers, {@code HOME}, {@code PATH}) and the
     * machine's own {@code ~/.gitconfig} are deliberately KEPT: authentication and repository config are
     * the machine's, exactly like the developer's terminal.
     */
    private static void hardenEnv(Map<String, String> env, File workTree, String gitExecutable)
    {
        env.put("GIT_TERMINAL_PROMPT", "0"); // a missing credential fails fast, never a hanging prompt //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_PAGER", "cat"); // never invoke a pager (would block) //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_OPTIONAL_LOCKS", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        // git's own messages untranslated, so its diagnostic prefixes are the ones GitProcess matches.
        env.put("LC_ALL", "C"); //$NON-NLS-1$ //$NON-NLS-2$
        env.put("LANGUAGE", "C"); //$NON-NLS-1$ //$NON-NLS-2$
        // Restrict transports to the safe, well-known set so a remote like 'ext::sh -c <cmd>' / 'fd::'
        // (transport-helper protocols that run an arbitrary command) is refused regardless of config.
        // WITHOUT 'file': a remote already configured as 'file:///elsewhere' (a backup mirror, a
        // network drive, leftover config) would otherwise be reachable BY NAME - 'push backup' carries
        // no URL for any parser guard to inspect, and git would read, or on a push WRITE, a repository
        // outside the project. This env setting also overrides a repo-level protocol.file.allow.
        env.put("GIT_ALLOW_PROTOCOL", "git:ssh:http:https:ftp:ftps"); //$NON-NLS-1$ //$NON-NLS-2$
        // A command that needs an editor (e.g. 'commit' with no -m) fails fast instead of hanging on one.
        env.put("GIT_EDITOR", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_SEQUENCE_EDITOR", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        // OpenSSH >= 8.4: never fall back to a GUI askpass, whatever ssh command ends up running.
        env.put("SSH_ASKPASS_REQUIRE", "never"); //$NON-NLS-1$ //$NON-NLS-2$
        // GIT_TERMINAL_PROMPT=0 silences git's OWN prompt but not the ssh child: OpenSSH defaults to
        // BatchMode=no, so a key with a passphrase (or an unknown host) would block a push/fetch on an
        // interactive prompt. Force ssh non-interactive too - unattended safety, the project rule.
        // BUT only when the user has NOT configured an ssh command: GIT_SSH_COMMAND overrides
        // core.sshCommand, so setting it unconditionally would discard the custom identity / port /
        // wrapper that makes the remote work in the user's own terminal. When they configured one we
        // leave it alone and rely on the askpass settings above plus the call timeout.
        if (env.get("GIT_SSH_COMMAND") == null && configuredSshCommand(workTree, gitExecutable) == null) //$NON-NLS-1$
        {
            env.put("GIT_SSH_COMMAND", "ssh -oBatchMode=yes"); //$NON-NLS-1$ //$NON-NLS-2$
            // An inherited GIT_SSH_VARIANT (e.g. 'plink') would make git format the arguments for
            // another client than the OpenSSH one forced just above.
            env.put("GIT_SSH_VARIANT", "ssh"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        scrubInheritedGitEnv(env);
    }

    /**
     * Removes the inherited variables that would redirect git to another repository, feed it inline
     * configuration, or open an interactive credential dialog.
     * <p>
     * Applied to the {@link #configuredSshCommand} probe as well as the real call: the probe decides
     * whether an ssh command is configured, so it has to read the configuration the real call will
     * actually use - a {@code GIT_CONFIG_*} the real call drops must not steer that answer.
     *
     * @param env the process environment to scrub in place
     */
    private static void scrubInheritedGitEnv(Map<String, String> env)
    {
        for (String redirect : new String[]{
            "GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_NAMESPACE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_EXEC_PATH", "GIT_SHALLOW_FILE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "GIT_CONFIG", "GIT_CONFIG_GLOBAL", "GIT_CONFIG_SYSTEM", "GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "GIT_EXTERNAL_DIFF", "GIT_PROXY_COMMAND", //$NON-NLS-1$ //$NON-NLS-2$
            // An askpass helper would pop a GUI credential dialog in a desktop EDT session (git tries
            // GIT_ASKPASS, then core.askPass, then SSH_ASKPASS) - drop the env ones here; the config
            // one is neutralized per-call with '-c core.askPass=' (see buildCommand).
            "GIT_ASKPASS", "SSH_ASKPASS"}) // interactive credential dialogs //$NON-NLS-1$ //$NON-NLS-2$
        {
            env.remove(redirect);
        }
        // The whole GIT_TRACE* family, not just the legacy variable: a Trace2 target
        // (GIT_TRACE2 / GIT_TRACE2_EVENT / GIT_TRACE2_PERF) may be an absolute path or a socket, so
        // an inherited one would write every command's argv outside the repository.
        // Case-insensitively: Windows environment lookup ignores case, so an inherited
        // 'Git_Trace2_Event' would survive an exact-prefix test and still write outside the repo.
        env.keySet().removeIf(name -> name.toUpperCase(Locale.ROOT).startsWith("GIT_TRACE")); //$NON-NLS-1$
    }
}
