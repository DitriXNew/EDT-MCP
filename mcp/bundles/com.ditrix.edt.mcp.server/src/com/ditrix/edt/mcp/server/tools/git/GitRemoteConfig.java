/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.storage.file.FileBasedConfig;

import com.ditrix.edt.mcp.server.utils.git.GitCommonDirectory;
import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;

/** Loads the effective git configuration for a repository or linked worktree. */
final class GitRemoteConfig
{
    private GitRemoteConfig()
    {
    }

    /** The config section declaring repository-format extensions ({@code [extensions]}). */
    private static final String EXTENSIONS_SECTION = "extensions"; //$NON-NLS-1$

    /** The extension that makes git read a per-worktree configuration file as well. */
    private static final String WORKTREE_CONFIG_KEY = "worktreeConfig"; //$NON-NLS-1$

    /** That file, relative to the git directory - what {@code --git-path config.worktree} resolves to. */
    private static final String WORKTREE_CONFIG_FILE = "config.worktree"; //$NON-NLS-1$

    /** The repository's own configuration file, beside it. */
    private static final String REPOSITORY_CONFIG_FILE = "config"; //$NON-NLS-1$

    /**
     * Refusal for a repository whose configuration cannot be read: the check FAILS CLOSED, because a
     * remote that cannot be inspected cannot be shown to be safe.
     * <p>
     * The underlying exception's MESSAGE is withheld from this text and from what THIS code logs
     * alike - because JGit can quote the offending configuration in it, which is exactly where the
     * credential lives. Only the exception types are logged ({@link #configReadFailureLog}).
     */
    static final String CONFIG_UNREADABLE_REFUSAL =
        "The git configuration could not be read, so this tool cannot tell whether a stored remote " //$NON-NLS-1$
        + "carries a credential it would be unable to mask in git's output. The operation is " //$NON-NLS-1$
        + "refused instead of run blind. The file at fault is not necessarily this repository's own " //$NON-NLS-1$
        + "config: reading it loads the user and the system configuration as well, and a failure in " //$NON-NLS-1$
        + "any of the three - or of a file they '[include]' - arrives here the same way, so check " //$NON-NLS-1$
        + "them in a terminal, repair the broken one and retry. This tool logs only the failure's " //$NON-NLS-1$
        + "exception types: the message itself is withheld, here and in the log, because it can " //$NON-NLS-1$
        + "quote the offending configuration, credentials included."; //$NON-NLS-1$

    /**
     * Refusal for a repository whose {@code commondir} pointer cannot be resolved: the check FAILS
     * CLOSED, because that one file is what says where the whole shared repository lives - its
     * configuration and its legacy remote files alike - and none of it can be inspected without it.
     * <p>
     * Its own text rather than {@link #CONFIG_UNREADABLE_REFUSAL}: the file at fault is not a
     * configuration file, so pointing the caller at the config chain would send them to repair
     * something that is not broken. It names no literal path - a {@code commondir} file does not
     * guarantee the {@code .git/worktrees/<name>} layout that {@code git worktree add} happens to
     * produce - and quotes no content.
     * <p>
     * It names no side, and that is the correction this text exists to record. Which of these
     * conditions kills native git was measured to depend on the PLATFORM - the same
     * {@code commondir} that stops git on Windows is an ordinary relative path on POSIX - so a
     * refusal naming a side was wrong on half the machines whatever it said. It names the fault and
     * leaves git to the terminal. It used to carry a list of the conditions as well, and that list
     * was stale within one round of adding a refusal, which is why nothing enumerates any more.
     * <p>
     * The repair it names is the FILE, not a command, and that too is measured rather than assumed:
     * {@code git worktree repair} does NOT rewrite {@code commondir}. Run against a worktree whose
     * pointer names a directory that does not exist, it left the file byte for byte as it was and
     * reported {@code repair: .git file broken} - about a {@code .git} file that was perfectly
     * intact. Advising it would have sent an operator to fix the wrong thing and back into the
     * retry loop this refusal exists to prevent, which is the standard {@link GitRemoteCheck#repairClause} holds
     * every other refusal in this tool to.
     */
    private static final String COMMON_DIR_UNREADABLE_REFUSAL_HEAD =
        "This is a linked git worktree, and the 'commondir' file in its git directory - the pointer " //$NON-NLS-1$
        + "to the shared repository holding the configuration and the remotes - could not be " //$NON-NLS-1$
        + "resolved to a directory. Without it this tool cannot read the shared configuration, and " //$NON-NLS-1$
        + "cannot even tell whether the per-worktree one is switched on, so the effective set of " //$NON-NLS-1$
        + "remotes cannot be established at all and the operation is refused instead of run blind. "; //$NON-NLS-1$

    /**
     * The head for a refusal that established NOTHING - not that this is a linked worktree, not
     * that it has a {@code commondir}. Used when the fault is unclassified, and when it is
     * {@link GitCommonDirectory.Fault#confirmed()} {@code == false}.
     */
    /**
     * The repair for a failure at the LAYOUT level - the git directory itself could not be read, so
     * there is no pointer to send anyone to.
     */
    private static final String LAYOUT_REPAIR_TAIL =
        "Check the git directory of this project in a terminal: whether it exists, whether it can " //$NON-NLS-1$
        + "be read, and whether its path is one this platform accepts. This tool logs only the " //$NON-NLS-1$
        + "failure's exception types."; //$NON-NLS-1$

    /**
     * The repair when the POINTER is fine and what it names is not reachable - a different fault
     * and a different fix, which is why it is not the tail below.
     */
    private static final String TARGET_REPAIR_TAIL =
        "The 'commondir' file itself may be perfectly good: what it POINTS AT is what could not be " //$NON-NLS-1$
        + "examined. Check that directory in a terminal - that it exists, and that this user may " //$NON-NLS-1$
        + "read it - before editing the pointer, which may need no change at all. This tool logs " //$NON-NLS-1$
        + "only the failure's exception types."; //$NON-NLS-1$

    /**
     * The repair when what the pointer NAMES is not there. Two causes, and this text names both
     * because the fault cannot tell them apart: the pointer may be wrong, or the pointer may be
     * right and its target gone - a dangling symbolic link, an unmounted share. Advising only the
     * first would send an operator to edit a file that is correct.
     */
    private static final String MISSING_TARGET_REPAIR_TAIL =
        "Two things can put you here and this tool cannot tell them apart, so check both: the " //$NON-NLS-1$
        + "'commondir' file may name the wrong place - it holds the path to the shared repository, " //$NON-NLS-1$
        + "absolute or relative to the directory the file sits in ('../..' is what " //$NON-NLS-1$
        + "'git worktree add' writes) - or it may be right and what it names may be gone, which a " //$NON-NLS-1$
        + "dangling link or an unmounted share will do. Look at the target first; it needs no edit " //$NON-NLS-1$
        + "if it is simply missing. Do NOT reach for 'git worktree repair' - measured on git " //$NON-NLS-1$
        + "2.35.1, it does not touch this file at all. This tool logs only the failure's exception " //$NON-NLS-1$
        + "types."; //$NON-NLS-1$

    private static final String UNEXAMINED_REPOSITORY_REFUSAL_HEAD =
        "The git repository for this project could not be examined for stored remotes: reading " //$NON-NLS-1$
        + "the layout of its git directory failed, so the operation is refused instead of run " //$NON-NLS-1$
        + "blind. Check the repository in a terminal. "; //$NON-NLS-1$

    /**
     * The tail of that refusal: the repair, which is the same whichever fault fired.
     * <p>
     * NORMATIVE, not descriptive. It used to say the file "holds one line", which the refusal for
     * an EMPTY pointer then contradicted in its own second sentence; what it means is what the
     * repaired file must look like.
     * <p>
     * And it must not demand more than this code does. "Exactly one line" was such a demand:
     * {@link GitCommonDirectory} strips only TRAILING line terminators, so a path with a newline
     * INSIDE it survives and resolves - and on a POSIX filesystem a newline is a legal character in
     * a filename, so that is a real path, resolved the same way git resolves it. An operator who
     * followed the old advice on such a repository would have replaced a pointer that was merely
     * unreachable with one that was permanently wrong. The advice now describes what is actually
     * read: the path, with any trailing terminators ignored.
     */
    private static final String COMMON_DIR_UNREADABLE_REFUSAL_TAIL =
        "If this worktree has a 'commondir' file, repair that file itself: it must be a regular " //$NON-NLS-1$
        + "file whose contents are the path to the shared repository, with any trailing line " //$NON-NLS-1$
        + "terminators ignored - not necessarily a single line, since a path may legitimately " //$NON-NLS-1$
        + "contain one on some filesystems. " //$NON-NLS-1$
        + "That path may be absolute; when it is relative it is resolved against the " //$NON-NLS-1$
        + "directory the file sits in, which is what 'git worktree add' writes ('../..'). A working " //$NON-NLS-1$
        + "absolute spelling does not need to be made relative. " //$NON-NLS-1$
        + "Do NOT reach for 'git worktree repair' - measured on git 2.35.1, it " //$NON-NLS-1$
        + "does not touch this file at all, and reports the unrelated '.git file broken' while " //$NON-NLS-1$
        + "leaving the fault exactly where it was. This tool logs only the failure's exception " //$NON-NLS-1$
        + "types."; //$NON-NLS-1$

    /**
     * Re-reads the configuration from DISK before anything is judged, rather than trusting the copy
     * JGit is holding.
     * <p>
     * The {@link Repository} is not ours and outlives the call - EGit hands out a cached,
     * reference-counted instance - and {@code getConfig()} refreshes only what JGit's
     * {@code FileSnapshot} NOTICES: a changed size, file key, or mtime. An in-place edit that keeps
     * all three is invisible to it, while the native {@code git} started below re-reads the file
     * regardless. The check would then judge yesterday's clean remote and {@code remote -v} would
     * print today's credential. Reading from disk here costs a few small file reads on the four
     * remote-reaching subcommands and removes that heuristic from the answer altogether.
     * <p>
     * The whole base chain is walked, because a remote can be inherited (repository - user -
     * system). THREE limits are real, and none of them is papered over:
     * <ul>
     * <li>{@code ~/.gitconfig} is held by JGit in a {@code UserConfigFile}, whose {@code load()}
     * OVERRIDE re-reads only when {@code isOutdated()} says so - a forced reload of that one link is
     * not reachable through the public API, so there it stays JGit's own detection. The
     * repository's own {@code .git/config}, the XDG file behind {@code ~/.gitconfig} and the system
     * file are plain {@code FileBasedConfig}s and are re-read unconditionally.</li>
     * <li>An {@code [include]}d file is re-read only when the file that INCLUDES it changed:
     * {@code load()} hashes the bytes it just read and skips the parse when the hash is what it
     * parsed last time, and an include is followed from inside that parse. Editing only the
     * included file therefore stays invisible here, exactly as it is to {@code isOutdated()}, which
     * keeps no snapshot for it either.</li>
     * <li>Nothing here closes the gap between this read and git's own: the configuration can be
     * rewritten after the check and before the process starts. No check-then-run can close that, and
     * the guide says so instead of implying otherwise.</li>
     * </ul>
     * That same hash check is why re-reading the SHARED user and system objects is safe to do on
     * every call: when the bytes on disk are unchanged - the ordinary case - nothing is re-parsed
     * and no in-memory state is replaced, so an unsaved change another part of the IDE is holding
     * survives. When the bytes DID change, the state is replaced - but then JGit's own
     * {@code isOutdated()} would have replaced it on the next read anyway.
     *
     * @param config the configuration to refresh, base chain included
     * @throws IOException when a configuration file cannot be read
     * @throws ConfigInvalidException when one cannot be parsed
     */
    static void reloadFromDisk(Config config) throws IOException, ConfigInvalidException
    {
        for (Config link = config; link != null; link = link.getBaseConfig())
        {
            if (link instanceof FileBasedConfig)
            {
                ((FileBasedConfig)link).load();
            }
        }
    }

    /**
     * The inherited configuration to judge ON TOP OF - JGit's chain, minus the ONE link git does not
     * read in a linked worktree.
     * <p>
     * In the ordinary linked layout JGit's top link is {@code <git dir>/config}, which git ignores:
     * it reads the shared {@code <common dir>/config} instead ({@code rev-parse --git-path config}
     * resolves there, measured). Dropping the link and adding the shared file back is therefore the
     * same file in the one case where the two are the same directory - a {@code commondir} whose
     * content strips to nothing resolves back to the git directory - and the right file in every
     * other case. Either way the layer that ends up in the chain is the one git reads. Leaving that link in the chain would not be harmless-because-empty
     * - "it is empty" is an observation, not an invariant, and the chain does not merge the way a
     * single file does: {@link Config#getSubsections} and {@link Config#getSections} UNION every
     * link, and {@link Config#getStringList} CONCATENATES the base's values with the layer's own
     * (read from JGit's sources, not assumed). So an entry in a file git never opens would be
     * enumerated and could not be shadowed by a clean value above it - a refusal on a healthy
     * repository, the expensive direction.
     * <p>
     * The link is dropped ONLY when it can be IDENTIFIED, and identified by the very expression
     * {@code FileRepository} built it from ({@code getFS().resolve(getDirectory(), "config")}), so
     * on the shapes this plug-in is given the two {@link File}s are the same path by construction.
     * Anything else - a repository whose configuration is not a {@link FileBasedConfig}, or whose
     * top link is some other file - keeps the whole chain, unchanged. That is deliberately not
     * defensive noise:
     * <ul>
     * <li>a blind {@code getBaseConfig()} would, on an unexpected shape, drop the USER configuration
     * and stop judging remotes inherited from it - the same blindness this whole change removes;</li>
     * <li>and it is what keeps a future JGit right without a version check. JGit 7.1 gained
     * {@code Repository.getCommonDirectory()}; there the top link is no longer
     * {@code <git dir>/config}, the test simply fails, nothing is dropped, and the shared layer
     * added below becomes a duplicate - which a predicate that unions and concatenates VALUES
     * cannot be changed by.</li>
     * </ul>
     * Nothing here mutates {@code config}: the repository is EGit's, shared with
     * {@code list_git_branches} and the branch tools, and a check has no business changing what they
     * read. {@link Config#getBaseConfig()} is a plain accessor, and every layer built on top of it
     * is a fresh object private to this call.
     *
     * @param repo the repository the command would run in
     * @param config the merged configuration JGit hands out for it
     * @param common where the shared part of the repository lives
     * @return the configuration chain to build the judgement on
     */
    static Config inheritedChain(Repository repo, StoredConfig config, GitCommonDirectory common)
    {
        File gitDir = repo.getDirectory();
        if (!common.linked() || gitDir == null || !(config instanceof FileBasedConfig))
        {
            return config;
        }
        Config base = config.getBaseConfig();
        File ignored = repo.getFS().resolve(gitDir, REPOSITORY_CONFIG_FILE);
        return base != null && ignored.equals(((FileBasedConfig)config).getFile()) ? base : config;
    }

    /**
     * Adds the SHARED configuration of a linked worktree, and the PER-WORKTREE configuration on top
     * when the repository has it switched on, because JGit does neither - and a remote can live in
     * either and nowhere else.
     * <p>
     * <b>The shared file.</b> In a linked worktree git reads {@code <common dir>/config} as the
     * repository's configuration and never touches the {@code <git dir>/config} JGit reads
     * ({@link #inheritedChain} takes that one out). JGit 6.8 knows nothing about any of it, so
     * without this layer a remote declared in the shared configuration - which is where every remote
     * of every ordinary clone lives - is invisible here while {@code remote -v} prints it.
     * <p>
     * With {@code extensions.worktreeConfig = true} git reads {@code <git dir>/config.worktree}
     * after {@code config} ({@code git rev-parse --git-path config.worktree} resolves it, and for a
     * linked worktree that git dir is the {@code .git/worktrees/<name>} directory JGit already
     * hands back). JGit 6.8 knows nothing about the file: neither {@code config.worktree} nor
     * {@code worktreeConfig} occurs anywhere in its jar, and a live repository carrying the
     * extension opens fine while {@code getConfig().getSubsections("remote")} lists only what
     * {@code .git/config} declares. So {@code remote -v} would print a remote this check never saw.
     * <p>
     * Layered as a BASE-chained {@link FileBasedConfig}, which is how git reads it too: a remote
     * declared only there is enumerated. What happens to one declared in BOTH is not the scalar
     * override it looks like, and the difference matters here: {@link Config#getStringList} - which
     * is what a multi-valued {@code url} is read through - CONCATENATES the base's values with the
     * layer's own, so both are judged and a clean worktree value cannot hide an inherited poisoned
     * one. That is the direction this check wants; it is recorded because the opposite was assumed
     * once. Built fresh on every call, so it needs no place in {@link #reloadFromDisk} - a new
     * object has no cached content to go stale.
     * <p>
     * The switch is read from the SHARED file, never from the merged chain, and NOT gated on
     * {@code core.repositoryformatversion}. All three halves are what git was measured doing
     * (2.35.1), not what its documentation suggests:
     * <ul>
     * <li>the switch and the FILE it switches on live in different places in a linked worktree:
     * {@code extensions.worktreeConfig} in the SHARED config, {@code config.worktree} in the
     * worktree's own git directory. Measured - with the switch in the shared config and the remote
     * in the worktree's {@code config.worktree}, {@code remote -v} prints it from the linked
     * worktree and NOT from the main one. Reading the switch from {@code <git dir>/config} there
     * would find nothing and silently disable this whole layer;</li>
     * </ul>
     * and, unchanged from before:
     * <ul>
     * <li>with the switch only in a user's {@code ~/.gitconfig} - via {@code GIT_CONFIG_GLOBAL} -
     * {@code git remote -v} prints NOTHING from {@code config.worktree}. So an inherited one must
     * turn nothing on here either, or a stale file git ignores would take a repository off the
     * air;</li>
     * <li>with the switch in {@code .git/config} and {@code repositoryformatversion = 0} - the
     * default every ordinary repository carries - git prints the remote from
     * {@code config.worktree} all the same. A version gate here would therefore not be a second
     * belt but a hole: exactly the entries git reads and we would not.</li>
     * </ul>
     * The asymmetry is deliberate. Widening what is INSPECTED can only add refusals, which is the
     * safe direction; narrowing the condition that switches the file on is what keeps a stale
     * entry elsewhere from refusing a healthy repository.
     * <p>
     * The order this produces is git's own: {@code config.worktree} over the shared {@code config}
     * over the user's over the system's. Nothing here writes to the repository - every layer is a
     * fresh {@link FileBasedConfig} private to this call, so the instance EGit shares with
     * {@code list_git_branches} and the branch tools is left exactly as it was found.
     * <p>
     * Package-visible so a test can drive it with a base chain of its own: what it must NOT do -
     * lose the inherited configuration while adding the shared one - is invisible to any fixture
     * built out of files, because a test cannot plant a remote in the machine's {@code ~/.gitconfig}.
     *
     * @param repo the repository the command would run in
     * @param inherited the configuration chain to build on ({@link #inheritedChain})
     * @param common where the shared part of the repository lives
     * @return the configuration to judge - {@code inherited} itself for an ordinary clone with the
     *         extension off
     * @throws IOException when a configuration file cannot be read
     * @throws ConfigInvalidException when one cannot be parsed
     */
    static Config effectiveConfig(Repository repo, Config inherited, GitCommonDirectory common)
        throws IOException, ConfigInvalidException
    {
        File gitDir = repo.getDirectory();
        if (gitDir == null)
        {
            return inherited;
        }
        File sharedConfigFile = new File(common.directory(), REPOSITORY_CONFIG_FILE);
        Config effective = inherited;
        if (common.linked())
        {
            FileBasedConfig shared = new FileBasedConfig(inherited, sharedConfigFile, repo.getFS());
            // A missing file is not an error: load() clears and the layer simply adds nothing.
            shared.load();
            effective = shared;
        }
        if (!worktreeConfigSwitchedOn(sharedConfigFile))
        {
            return effective;
        }
        FileBasedConfig worktree =
            new FileBasedConfig(effective, new File(gitDir, WORKTREE_CONFIG_FILE), repo.getFS());
        // A missing file is not an error here: load() clears and the layer simply adds nothing.
        worktree.load();
        return worktree;
    }

    /**
     * The EDT-log line for the fail-closed path: what failed, and the exception TYPES behind it -
     * never their messages.
     * <p>
     * This path is reached exactly when the configuration file may hold a credential, and a JGit
     * configuration error can quote it, so passing the throwable to a permanent log would move the
     * leak from the response into the EDT error log instead of closing it. The rendering - and the
     * reason for it - lives in {@link GitFailureLog#typesOnly}, shared with the repository-opening
     * failure in {@link GitRepositoryResolver}, which reaches JGit's parser the same way.
     *
     * @param failure the exception the configuration read threw (may be {@code null})
     * @return the message to log; it embeds no configuration content
     */
    static String configReadFailureLog(Throwable failure)
    {
        return GitFailureLog.typesOnly(
            "git: reading the repository config to check stored remotes failed", failure); //$NON-NLS-1$
    }

    /**
     * The refusal for an unusable {@code commondir}, naming THE fault this pointer hit.
     * <p>
     * It names one fault rather than listing every fault that exists, and that is the whole point.
     * The earlier version pasted in every reason and left the operator to work out
     * which line was about their repository - which is also how the list ended up duplicated in two
     * guides, a constant's javadoc and a test, and drifted out of step three review rounds running.
     * The exception carries the fault; there was never a reason to enumerate.
     * <p>
     * Nothing here quotes the file: {@link GitCommonDirectory.Fault#reason()} is fixed text that
     * describes the FILE, never its content.
     *
     * Package-visible so the {@code null} branch is reachable from a test: it fires only on an
     * unchecked failure of the resolution itself, which a fixture cannot provoke, and it is exactly
     * the branch that must NOT borrow the confident head above.
     *
     * @param fault which way the pointer is unusable, or {@code null} when it failed in a way
     *            {@link GitCommonDirectory} does not classify (an unchecked failure)
     * @return the refusal
     */
    static String commonDirRefusal(GitCommonDirectory.Fault fault)
    {
        if (fault == null)
        {
            // Nothing has been established here - not even that this IS a linked worktree, because
            // the failure can come from the very call that would have told us. So this branch says
            // only what it knows, and does not borrow the head above, which asserts both.
            return UNEXAMINED_REPOSITORY_REFUSAL_HEAD
                + "The failure is of a kind this tool does not classify. " //$NON-NLS-1$
                + COMMON_DIR_UNREADABLE_REFUSAL_TAIL;
        }
        // No claim about git, on purpose and after measuring. This sentence used to name a side -
        // "this tool's limit" or "git fails too" - and five of the eleven were wrong against a real
        // git. The decisive one shows the claim was unfixable rather than merely wrong: '\shared'
        // in a commondir kills git on Windows and is an ordinary relative path on POSIX, so no
        // constant could be right on both. What this refusal reports is what this code did.
        String what = "The fault: " + fault.reason() + ". This tool refused rather than run " //$NON-NLS-1$ //$NON-NLS-2$
            + "blind; whether native git can use this repository is not something it determines - " //$NON-NLS-1$
            + "check that in a terminal. "; //$NON-NLS-1$
        if (!fault.confirmed())
        {
            // Nothing established: not that this is a linked worktree, not that it has a commondir.
            return UNEXAMINED_REPOSITORY_REFUSAL_HEAD + what + LAYOUT_REPAIR_TAIL;
        }
        if (fault == GitCommonDirectory.Fault.NOT_A_DIRECTORY)
        {
            // The pointer may be right and the target gone - a dangling link resolves to nothing
            // here just as a wrong path does. Telling the operator to repair the file would send
            // them to edit something that may be perfectly correct.
            return COMMON_DIR_UNREADABLE_REFUSAL_HEAD + what + MISSING_TARGET_REPAIR_TAIL;
        }
        if (fault == GitCommonDirectory.Fault.TARGET_UNREADABLE)
        {
            // The POINTER may be flawless here - one line, the right path - and what it names is
            // what could not be examined. Telling the operator to repair the file would send them
            // to edit something that is already correct, which is the retry loop repairClause holds
            // every other refusal in this tool to.
            return COMMON_DIR_UNREADABLE_REFUSAL_HEAD + what + TARGET_REPAIR_TAIL;
        }
        return COMMON_DIR_UNREADABLE_REFUSAL_HEAD + what + COMMON_DIR_UNREADABLE_REFUSAL_TAIL;
    }

    /**
     * Whether the SHARED configuration file itself switches the per-worktree file on.
     * <p>
     * Read WITHOUT following {@code [include]}, which is what git does - and the difference is not
     * theoretical. Measured on git 2.35.1 with the switch in an included file:
     * {@code git config --get extensions.worktreeConfig} answers {@code true}, and
     * {@code git remote -v} prints NOTHING from {@code config.worktree}; with the same switch
     * written directly in {@code .git/config}, {@code remote -v} prints it. The only difference is
     * where the switch sits, so an included one arms nothing.
     * <p>
     * A {@link FileBasedConfig} follows includes, so using one here armed the per-worktree file
     * where git leaves it alone, and a stale {@code config.worktree} then took every protected
     * command off a repository git considers clean. A plain {@link Config} parsed from the file's
     * own text does not follow includes - {@code readIncludedConfig} is the hook
     * {@code FileBasedConfig} overrides and the base class does not.
     *
     * @param sharedConfigFile the shared configuration file
     * @return {@code true} when that FILE turns the extension on
     * @throws IOException when it cannot be read
     * @throws ConfigInvalidException when it cannot be parsed
     */
    private static boolean worktreeConfigSwitchedOn(File sharedConfigFile)
        throws IOException, ConfigInvalidException
    {
        if (!sharedConfigFile.isFile())
        {
            return false;
        }
        String text = new String(Files.readAllBytes(sharedConfigFile.toPath()),
            StandardCharsets.UTF_8);
        // A UTF-8 BOM is accepted by git and stripped by FileBasedConfig.load(); a plain Config
        // parsed from raw text would choke on it before the first section and turn a perfectly
        // valid configuration into the unreadable-config refusal.
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF')
        {
            text = text.substring(1);
        }
        Config own = new Config();
        own.fromText(text);
        return own.getBoolean(EXTENSIONS_SECTION, WORKTREE_CONFIG_KEY, false);
    }

    /**
     * The EDT-log line for a git directory that could not be resolved - types only, for the same
     * reason as {@link #configReadFailureLog}.
     * <p>
     * The reason is narrower here but not absent: the exception's message carries the path this
     * pointer names, which is repository content and travels into a permanent log. There is no gain
     * in writing it there when the refusal already tells the caller which file to repair.
     * <p>
     * The HEAD is chosen the way the refusal's is, and for the same reason. It used to say
     * "resolving the linked worktree's commondir" unconditionally, which is false for a failure
     * that happened before anything established there was a linked worktree or a {@code commondir}
     * at all. A permanent log is the worst place to leave an assertion nobody checked: it outlives
     * the response that was carefully corrected not to make it.
     *
     * @param fault which way the resolution failed, or {@code null} when it was not classified
     * @param failure the exception the resolution threw (may be {@code null})
     * @return the message to log; it embeds no file content
     */
    static String commonDirFailureLog(GitCommonDirectory.Fault fault, Throwable failure)
    {
        String what = fault != null && fault.confirmed()
            ? "git: resolving the linked worktree's commondir to check stored remotes failed" //$NON-NLS-1$
            : "git: reading a repository's git-directory layout to check stored remotes failed"; //$NON-NLS-1$
        return GitFailureLog.typesOnly(what, failure);
    }
}
