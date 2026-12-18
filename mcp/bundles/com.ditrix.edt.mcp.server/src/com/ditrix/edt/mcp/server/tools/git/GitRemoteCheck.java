/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.git;

import java.io.IOException;
import java.util.List;
import java.util.Set;

import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.git.GitCommonDirectory;

/** Read-only checks on stored Git remotes, including linked worktrees and legacy files. */
final class GitRemoteCheck
{
    private GitRemoteCheck()
    {
    }

    /**
     * The subcommands with anything to do with a remote, in BOTH directions - the set gates two
     * different checks and narrowing it for one of them would unhook the other:
     * <ul>
     * <li>a token in the COMMAND can be a remote URL, so a credential URL there is refused - the
     * {@code scanUrls} gate in {@link GitCommand#parseCommand};</li>
     * <li>the command can print or use a remote already STORED in the configuration, which is why
     * {@link #storedRemoteRefusal} keys on the same set - there {@code remote} matters most, since
     * {@code remote -v} prints every stored URL while carrying no URL of its own.</li>
     * </ul>
     */
    static final Set<String> REMOTE_SUBCOMMANDS =
        Set.of("remote", "push", "fetch", "pull"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ // NOSONAR git subcommand, not the REMOTE_SECTION config section

    /** The git config section that holds the remotes ({@code [remote "<name>"]}). */
    private static final String REMOTE_SECTION = "remote"; //$NON-NLS-1$

    /**
     * The prefix of git's OTHER spelling of a remote, {@code [remote.origin]} - a section whose
     * name carries the remote in it instead of a subsection. Native git reads it and prints such a
     * remote in {@code remote -v}; JGit reports it as a plain section, so it never appears in
     * {@code getSubsections("remote")}.
     */
    private static final String DOTTED_REMOTE_PREFIX = "remote."; //$NON-NLS-1$

    /**
     * The section holding remote GROUPS ({@code [remotes] mygroup = <url> <url>}), whose members
     * {@code git fetch <group>} and {@code git remote update} print one per line as
     * {@code Fetching <value>} - a value that needs no {@code [remote]} subsection to exist.
     */
    private static final String REMOTE_GROUP_SECTION = "remotes"; //$NON-NLS-1$

    /**
     * Where an offending entry lives. Not decoration: each one needs a DIFFERENT repair, and naming
     * a command that leaves the entry in place is the retry loop the refusal exists to prevent.
     */
    enum RemoteSource
    {
        /** A {@code [remote "<name>"]} section, wherever in the merged configuration it sits. */
        CONFIG,

        /** A {@code remotes.<group>} key - a plain config key, not a remote. */
        GROUP,

        /**
         * {@code $GIT_COMMON_DIR/remotes/<name>} or {@code $GIT_COMMON_DIR/branches/<name>} - not
         * config at all, and shared with every worktree of the repository.
         */
        LEGACY_FILE
    }

    /**
     * The {@code remote.<name>.*} keys that carry a URL git prints or connects to. Both are read as
     * a LIST: {@code url} is multi-valued ({@code remote set-url --add}) and {@code remote -v} prints
     * every value, so reading only the first would miss a credential stored in a later one.
     */
    private static final List<String> REMOTE_URL_KEYS =
        List.of("url", "pushurl"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Upper bound on the remote name echoed in a refusal. A config subsection name is untrusted text
     * of arbitrary length, and the message travels back to the client and into client logs.
     */
    private static final int MAX_REMOTE_NAME_CHARS = 80;

    /**
     * Stands in for a remote name that cannot be quoted safely - see {@link #safeRemoteName}. Written
     * as prose rather than a {@code <name>}-style placeholder so it cannot be mistaken for something
     * to type.
     */
    private static final String WITHHELD_REMOTE_NAME = "<name withheld: it may embed a credential>"; //$NON-NLS-1$

    /**
     * Refuses a command that would print or use a STORED remote this tool could not hand back safely
     * - one carrying a credential the output redaction cannot mask, or a raw control character it
     * would never remove ({@link GitUrls#storedTextFlaw}).
     * <p>
     * Only the subcommands that can reach or print a remote are checked ({@link #REMOTE_SUBCOMMANDS});
     * everything else runs untouched, so a poisoned remote never blocks {@code log} or {@code status}.
     * The remotes are read from the {@link Repository} the call already holds - no {@code git config}
     * probe process is added - and both {@code remote.<name>.url} and {@code remote.<name>.pushurl}
     * are read as LISTS, because {@code url} is multi-valued and {@code remote -v} prints every value.
     * The subsection NAME is judged by the same predicate as those values
     * ({@link GitUrls#storedTextFlaw}), because {@code remote -v} prints it too.
     * <p>
     * The configuration is re-read from DISK first ({@link GitRemoteConfig#reloadFromDisk}): the repository object
     * is EGit's and outlives the call, and JGit refreshes its copy only when its snapshot notices a
     * change - which an in-place edit of the same size and mtime does not produce, while the native
     * git below re-reads the file anyway.
     * <p>
     * What {@code repo.getConfig()} covers is the MERGED configuration, base chain included: this
     * repository's config over the user config over the system config - and the user config is
     * itself a chain of git's two files, {@code ~/.gitconfig} over {@code $XDG_CONFIG_HOME/git/config}
     * (JGit's {@code SystemReader.openUserConfig} pairs them in a {@code UserConfigFile}; its own
     * {@code jgit/config} is a THIRD, JGit-only file, not a replacement for the XDG one). A remote
     * defined in any of them is enumerated here.
     * <p>
     * WHERE a remote URL is looked for, and where it is NOT - the list is git's own grammar, not a
     * guess, and what is missing from it is written down rather than left to be discovered:
     * <ul>
     * <li>READ: {@code remote.<name>.url} and {@code .pushurl} (both multi-valued), the subsection
     * NAME, the members of a remote GROUP ({@code [remotes] <group> = ...}), and git's legacy
     * {@code $GIT_COMMON_DIR/remotes/*} / {@code $GIT_COMMON_DIR/branches/*} files - measured: each
     * of those is printed verbatim by a command in {@link #REMOTE_SUBCOMMANDS}.</li>
     * <li>READ, and from the place git reads it rather than the place JGit does: inside a LINKED
     * worktree the configuration and both legacy directories live in the SHARED repository, which
     * JGit 6.8 cannot even name ({@link GitCommonDirectory}). Every source above is taken from
     * there, and the {@code <git dir>/config} JGit does read - which git ignores in a linked
     * worktree - is taken back out ({@link GitRemoteConfig#inheritedChain}), so this check judges neither less nor
     * more than the command it is guarding.</li>
     * <li>NOT read: {@code remote.pushDefault} and {@code branch.<name>.remote} /
     * {@code .pushRemote}. They can hold a URL, but the only place git puts one is a transport
     * error, and there it strips the userinfo itself ({@code fatal: unable to access
     * 'https://example.com/r.git/'} - measured on git 2.35.1, the credential gone). Nothing to
     * leak, so nothing to refuse.</li>
     * <li>NOT read: {@code url.<base>.insteadOf} rewrites and conditional {@code [includeIf]}
     * sections, both below.</li>
     * </ul>
     * Two limits are deliberate and stated in the tool guide: a {@code url.<base>.insteadOf} or
     * {@code .pushInsteadOf} rewrite rule is NOT inspected - both rewrite the effective URL (the
     * second one for push only), and that URL is git's to compute - and of git's two include forms
     * JGit follows only the UNCONDITIONAL one: {@code Config} resolves an {@code [include] path}
     * entry through {@code FileBasedConfig.readIncludedConfig}, so remotes defined in such a file
     * ARE enumerated here, while a conditional {@code [includeIf "..."]} section is not evaluated at
     * all and a remote defined only there is invisible. Both remain covered by the best-effort
     * output redaction, not by this refusal.
     * <p>
     * Fails CLOSED: when the configuration cannot be read at all the command is refused with
     * {@link GitRemoteConfig#CONFIG_UNREADABLE_REFUSAL}, and when a linked worktree's {@code commondir} pointer
     * cannot be resolved with {@link GitRemoteConfig#commonDirRefusal}. Neither text embeds any file
     * content.
     * <p>
     * A limit worth stating, because it is not one this check can close: opening a linked worktree
     * as a JGit repository yields a BARE one (JGit derives the work tree from a configuration it
     * reads from the wrong place), and {@link GitRepositoryCommand#execute} needs a work tree before it gets here. So
     * on the versions this plug-in ships against, a linked worktree fails earlier with its own
     * error rather than reaching this check. The check is written for what git prints, not for what
     * the current opener happens to reach: the day a repository there opens with a work tree - a
     * newer JGit knows the common directory - the blindness would otherwise have shipped with it.
     *
     * @param repo the repository the command would run in (may be {@code null})
     * @param argv the command, with or without its leading {@code git} token (may be {@code null})
     * @return the refusal message, or {@code null} when the command may proceed
     */
    static String storedRemoteRefusal(Repository repo, List<String> argv)
    {
        if (repo == null || !usesRemotes(argv))
        {
            return null;
        }
        GitCommonDirectory common;
        try
        {
            common = GitCommonDirectory.of(repo.getDirectory());
        }
        catch (GitCommonDirectory.FaultException e)
        {
            // Its own refusal, not CONFIG_UNREADABLE_REFUSAL: the file at fault is not a
            // configuration file and the repair is a different one. It names THE fault this pointer
            // hit rather than every fault that exists - the exception carries it, so there is no
            // reason to hand back a list and make the operator work out which line applies to them.
            // That is also what keeps the guides honest: they can promise the refusal identifies the
            // fault because it does.
            Log.error(GitRemoteConfig.commonDirFailureLog(e.fault(), e), null);
            return GitRemoteConfig.commonDirRefusal(e.fault());
        }
        // NOSONAR fail closed: a commondir we cannot resolve hides the whole shared repository
        catch (RuntimeException e)
        {
            Log.error(GitRemoteConfig.commonDirFailureLog(null, e), null);
            return GitRemoteConfig.commonDirRefusal(null);
        }
        try
        {
            StoredConfig config = repo.getConfig();
            Config inherited = GitRemoteConfig.inheritedChain(repo, config, common);
            GitRemoteConfig.reloadFromDisk(inherited);
            Config effective = GitRemoteConfig.effectiveConfig(repo, inherited, common);
            String refusal = configuredRemoteRefusal(effective);
            return refusal != null ? refusal : GitLegacyRemotes.legacyRemoteRefusal(common.directory());
        }
        // NOSONAR fail closed: a configuration that cannot be read cannot be shown to be safe
        catch (IOException | ConfigInvalidException | RuntimeException e)
        {
            // The re-read below throws these two CHECKED; a lazy reload inside JGit wraps the same
            // pair in an unchecked exception. The THROWABLE is deliberately not handed on: its
            // message can quote the configuration (see configReadFailureLog), and the EDT error log
            // is permanent - writing it there would move the leak rather than close it.
            Log.error(GitRemoteConfig.configReadFailureLog(e), null);
            return GitRemoteConfig.CONFIG_UNREADABLE_REFUSAL;
        }
    }

    private static boolean usesRemotes(List<String> argv)
    {
        if (argv == null || argv.isEmpty())
        {
            return false;
        }
        // Accepts both spellings of the vector: parseCommand prepends 'git', while a caller that
        // already knows the subcommand passes it alone.
        String subcommand = argv.get(0);
        if ("git".equals(subcommand)) //$NON-NLS-1$
        {
            if (argv.size() < 2)
            {
                return false;
            }
            subcommand = argv.get(1);
        }
        return REMOTE_SUBCOMMANDS.contains(subcommand);
    }

    private static String configuredRemoteRefusal(Config effective)
    {
        for (String remote : effective.getSubsections(REMOTE_SECTION))
        {
            GitUrls.StoredRemoteFlaw flaw = remoteEntryFlaw(effective, REMOTE_SECTION, remote, remote);
            if (flaw != null)
            {
                return unprintableRemoteRefusal(remote, flaw, RemoteSource.CONFIG);
            }
        }
        // git's other spelling of the same thing: '[remote.origin]' with a dot instead of a
        // subsection. Measured - native git prints such a remote in 'remote -v' like any
        // other, while JGit reports it as a SECTION named 'remote.origin' and
        // getSubsections("remote") returns nothing at all, so the walk above cannot see it.
        // Judged by the same predicate, so the two spellings cannot drift apart.
        for (String section : effective.getSections())
        {
            if (!section.regionMatches(true, 0, DOTTED_REMOTE_PREFIX, 0,
                DOTTED_REMOTE_PREFIX.length()))
            {
                continue;
            }
            String dotted = section.substring(DOTTED_REMOTE_PREFIX.length());
            GitUrls.StoredRemoteFlaw flaw = remoteEntryFlaw(effective, section, null, dotted);
            if (flaw != null)
            {
                return unprintableRemoteRefusal(dotted, flaw, RemoteSource.CONFIG);
            }
        }
        return remoteGroupRefusal(effective);
    }

    private static String remoteGroupRefusal(Config effective)
    {
        // A remote GROUP: 'git fetch <group>' and 'git remote update' print 'Fetching <value>'
        // for each entry, and the value is a URL git never had a [remote] subsection for.
        // RECURSIVE: a group declared in an inherited configuration - or in the
        // config.worktree layer put underneath - is read by git all the same, and the
        // two-argument getNames() would stop at the top link.
        for (String group : effective.getNames(REMOTE_GROUP_SECTION, null, true))
        {
            for (String member : effective.getStringList(REMOTE_GROUP_SECTION, null, group))
            {
                GitUrls.StoredRemoteFlaw flaw = GitUrls.storedTextFlaw(member);
                if (flaw != null)
                {
                    return unprintableRemoteRefusal(group, flaw, RemoteSource.GROUP);
                }
            }
        }
        return null;
    }

    /**
     * What makes one remote entry unsafe to print - judged over its NAME and over every URL stored
     * for it, by the one predicate {@link GitUrls#storedTextFlaw}.
     * <p>
     * The name is judged like the values because git PRINTS it: a subsection name is free
     * configuration text, so {@code [remote "user:s3 cr@example.com"]} is a legal entry and
     * {@code remote -v} puts that name in the output beside a perfectly clean {@code url} - where
     * {@link GitRedaction#redactCredentialUrls} has exactly the blind spot it has on a value. Judging the values
     * alone would build no refusal at all for such an entry. The one difference is a consequence of
     * that predicate rather than a rule of its own: a {@code url} value is a single URL, a name is
     * free text that may merely CONTAIN one anywhere in it, and the walk covers both.
     * <p>
     * An everyday name reaches neither half: {@code origin} - or a Cyrillic one - has no {@code @}
     * at all, and a credential-shaped name the redaction DOES mask correctly is left alone too. This
     * refusal exists for what cannot be masked, not for every {@code @}.
     * <p>
     * The CREDENTIAL flaw outranks a control character found elsewhere in the same entry, so the
     * message names the more specific of the two; see {@link GitUrls#storedTextFlaw}.
     *
     * @param config the repository configuration
     * @param remote the remote's subsection name
     * @return the flaw, or {@code null} when the entry may be printed
     */
    static GitUrls.StoredRemoteFlaw remoteEntryFlaw(Config config, String section, String subsection,
        String name)
    {
        GitUrls.StoredRemoteFlaw flaw = GitUrls.storedTextFlaw(name);
        if (flaw == GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL)
        {
            return flaw;
        }
        for (String key : REMOTE_URL_KEYS)
        {
            for (String url : config.getStringList(section, subsection, key))
            {
                GitUrls.StoredRemoteFlaw urlFlaw = GitUrls.storedTextFlaw(url);
                if (urlFlaw == GitUrls.StoredRemoteFlaw.UNMASKABLE_CREDENTIAL)
                {
                    return urlFlaw;
                }
                if (flaw == null)
                {
                    flaw = urlFlaw;
                }
            }
        }
        return flaw;
    }

    /**
     * The refusal text for a remote this tool may not let git print.
     * <p>
     * The opening clause names WHICH of the two flaws fired ({@link StoredRemoteFlaw}) and the rest
     * of the message is shared: the repair is the same either way - the entry has to go - and an
     * unattended caller needs to know what to look for in a file whose content this message
     * deliberately never echoes.
     * <p>
     * Names the remote and the fix, and NOTHING else: no URL, no host, no configuration value. The
     * message travels back to the client, into the model's context and into client logs, so
     * echoing any part of the offending value would leak exactly what the refusal exists to protect.
     * <p>
     * The name is quoted ONCE, in the opening sentence, and no command carries it: where one needs
     * the name it is written as a literal {@code <name>} placeholder. A subsection name is untrusted
     * configuration text that git accepts shell metacharacters in, and these commands are meant to be
     * pasted into a terminal. That one quotation goes through {@link #safeRemoteName}, which withholds
     * a name that could itself be a credential URL rather than echoing it.
     * <p>
     * It says WHERE the repair has to happen. The check keys on the SUBCOMMAND, so
     * {@code remote set-url} and {@code remote remove} - the two commands that could clear the entry
     * - are refused by this very pre-flight while the entry is still there. A remedy phrased as if
     * this tool could run it would send an unattended caller into an endless retry of a command that
     * can never succeed, so the message points at a terminal instead and states that the four
     * remote-reaching subcommands stay refused until the entry is gone.
     * <p>
     * It names remove-and-re-add rather than {@code set-url}, because that pair is the one repair
     * that fits every shape {@link #remoteEntryFlaw} fires on. A plain
     * {@code git remote set-url <name> <url>} writes {@code url} only, so it would leave a poisoned
     * {@code pushurl} ({@link #REMOTE_URL_KEYS}) exactly where it is; and against a MULTI-valued
     * {@code url} ({@code remote set-url --add}, which is why that key is read as a list) it refuses
     * to run at all ("remote.&lt;name&gt;.url has multiple values"). Either way the poisoned value
     * survives and the next command earns this same refusal - the endless retry again.
     * <p>
     * And it names a SECOND remedy, scoped to a configuration FILE, because every {@code git remote}
     * command is repository-scoped while this check is not: {@link #storedRemoteRefusal} reads
     * {@code repo.getConfig()}, the MERGED configuration (JGit walks the base chain, and a file
     * repository chains repository - user - system), so a remote defined only in {@code ~/.gitconfig}
     * or the system file is refused here too. For that one the repository-scoped commands answer
     * "No such remote" and exit non-zero, which would leave the caller with no way out at all.
     *
     * @param remote the remote's subsection name (untrusted text)
     * @param flaw what makes the entry unprintable
     * @return the actionable, leak-free message
     */
    static String unprintableRemoteRefusal(String remote, GitUrls.StoredRemoteFlaw flaw,
        RemoteSource source)
    {
        return "The remote '" + safeRemoteName(remote) + "' is stored with " + flawClause(flaw) //$NON-NLS-1$ //$NON-NLS-2$
            + " - in one of its URLs, or in the remote's " //$NON-NLS-1$
            + "own name - so the command is refused instead of run, and the offending value is not " //$NON-NLS-1$
            + "echoed here for the same reason. Repair it OUTSIDE this tool, " //$NON-NLS-1$
            + "in a terminal: " + repairClause(source) //$NON-NLS-1$
            + " Retrying through this tool cannot work: while the entry is stored, every " //$NON-NLS-1$
            + "remote, push, fetch and pull command here gets this same refusal."; //$NON-NLS-1$
    }

    /**
     * The repair to advise, chosen by WHERE the entry lives.
     * <p>
     * One clause per source, because the repository's rule is that an error names a fix that
     * actually works: {@code git remote remove} is right for a {@code [remote "<name>"]} section and
     * useless for the other two. Measured, not assumed - {@code git remote remove} against a group
     * leaves {@code remotes.<group>} exactly where it was, and against a remote that lives in
     * {@code config.worktree} it answers {@code error: Could not remove config section
     * 'remote.<name>'} and the remote is still listed afterwards. An advised command that leaves the
     * entry in place would send an unattended caller into the retry loop this text exists to
     * prevent.
     *
     * @param source where the offending entry lives
     * @return the sentence naming the repair, ending in a full stop
     */
    private static String repairClause(RemoteSource source)
    {
        if (source == RemoteSource.GROUP)
        {
            return "a remote GROUP is a plain configuration key, not a remote - " //$NON-NLS-1$
                + "'git remote remove' does not touch it. Drop the key that lists it: " //$NON-NLS-1$
                + "'git config --unset-all remotes.<name>' (add --global or --system when it is " //$NON-NLS-1$
                + "inherited, or --worktree when this repository uses extensions.worktreeConfig), " //$NON-NLS-1$
                + "then re-add the group with addresses that embed no credentials."; //$NON-NLS-1$
        }
        if (source == RemoteSource.LEGACY_FILE)
        {
            // The path is named INDIRECTLY on purpose: in a linked worktree '.git' is a FILE, and
            // these two directories live in the SHARED repository, so '.git/remotes/<name>' is a
            // path that does not exist there. 'rev-parse --git-path' prints the right one in every
            // layout, main worktree and linked alike.
            return "this one is git's LEGACY per-remote file, not configuration - " //$NON-NLS-1$
                + "'git remote remove' does not know it. Delete the file itself: it is " //$NON-NLS-1$
                + "'<name>' under the directory 'git rev-parse --git-path remotes' prints, or " //$NON-NLS-1$
                + "under 'git rev-parse --git-path branches' (in a plain clone those are " //$NON-NLS-1$
                + "'.git/remotes' and '.git/branches'; in a linked worktree they live in the " //$NON-NLS-1$
                + "SHARED repository, not beside the worktree). Then declare the remote with " //$NON-NLS-1$
                + "'git remote add' instead, pointing at a URL that embeds no credentials."; //$NON-NLS-1$
        }
        return "'git remote remove <name>', then 'git remote add' with a name and a " //$NON-NLS-1$
            + "URL that embed no credentials, and let a git credential helper or an ssh key supply " //$NON-NLS-1$
            + "the secret. If the entry is inherited from your user or system git configuration, " //$NON-NLS-1$
            + "those answer 'No such remote' - drop the 'remote.<name>' section from the file that " //$NON-NLS-1$
            + "defines it instead ('git config --global --remove-section remote.<name>', or " //$NON-NLS-1$
            + "--system); and if this repository uses extensions.worktreeConfig, the entry may sit " //$NON-NLS-1$
            + "in the file 'git rev-parse --git-path config.worktree' prints ('.git/config.worktree' " //$NON-NLS-1$
            + "in a plain clone; beside the worktree's own HEAD in a linked one, where '.git' is a " //$NON-NLS-1$
            + "FILE and that path does not exist), where 'git remote remove' answers 'Could not " //$NON-NLS-1$
            + "remove config section' - there it is 'git config --worktree --remove-section " //$NON-NLS-1$
            + "remote.<name>'."; //$NON-NLS-1$
    }

    /**
     * The opening clause that names the flaw: what to look for in the configuration, said without
     * quoting any of it.
     *
     * @param flaw what makes the entry unprintable
     * @return the clause the refusal opens with
     */
    private static String flawClause(GitUrls.StoredRemoteFlaw flaw)
    {
        if (flaw == GitUrls.StoredRemoteFlaw.CONTROL_CHARACTER)
        {
            return "a control character that cannot be masked out of git's output - only " //$NON-NLS-1$
                + "credentials are masked there, never a raw byte - and that must not be copied " //$NON-NLS-1$
                + "verbatim into this tool's response"; //$NON-NLS-1$
        }
        return "a credential that cannot be masked reliably in git's output"; //$NON-NLS-1$
    }

    /**
     * A config subsection name safe to quote back in an error: C0/DEL removed, a name that could
     * itself carry a credential withheld, and the length bounded.
     * <p>
     * Letters of ANY script survive - a Cyrillic remote name is legal, and reducing it to nothing
     * would make the message unactionable, so this is NOT one of the bundle's
     * {@code [^a-zA-Z0-9_-]} strippers.
     * <p>
     * A subsection name is untrusted configuration text, and git enumerates whatever stands there -
     * {@code [remote "https://user:s3cr3t@example.com"]} included. A name carrying {@code @},
     * {@code ?} or {@code #} is therefore withheld WHOLE ({@link #WITHHELD_REMOTE_NAME}) instead of
     * being redacted: those are the three places where a URL MARKS a credential (userinfo, query,
     * fragment), and {@link GitRedaction#redactCredentialUrls} is best-effort by design - it is exactly the
     * reach this refusal exists to stop depending on ({@link GitUrls#unmaskableCredentialUrl}). The
     * everyday names - {@code origin}, {@code upstream}, a fork's - carry none of the three, so the
     * message stays actionable where it matters. What this cannot catch is a secret that is not
     * marked as one - a bearer token as a PATH segment, or as the whole name - and nothing could:
     * such a name is indistinguishable from an ordinary one.
     * <p>
     * When it is a CREDENTIAL in the name that earned the refusal, this always withholds it: that
     * half of {@link GitUrls#storedTextFlaw} needs an {@code @}, so the name carries one. The other half -
     * a control character - is stripped instead and the rest of the name still quoted: a name that
     * carries no {@code @}, {@code ?} or {@code #} marks no credential, and withholding it would cost
     * the operator the one field that says which entry to repair.
     * <p>
     * The WHOLE name is inspected for those three, not just the part that would be printed: with a
     * long name the printed prefix is what a credential would sit in
     * ({@code https://user:<80 characters of secret>@host} is cut before its {@code @}), so deciding
     * on the prefix alone would hand back the secret and drop only the marker. The BUFFER stays
     * bounded to what may be printed - one character past the bound is enough to know the name is
     * longer - so an arbitrarily long name costs no allocation beyond that.
     *
     * @param name the raw subsection name (may be {@code null})
     * @return the name with C0/DEL removed, bounded to {@value #MAX_REMOTE_NAME_CHARS} characters,
     *         or {@link #WITHHELD_REMOTE_NAME} when it could carry a credential
     */
    static String safeRemoteName(String name)
    {
        if (name == null)
        {
            return ""; //$NON-NLS-1$
        }
        // One character past the bound is all that is ever kept: it proves the name is longer than
        // the message may print, which is the only thing the ellipsis branch needs to know.
        int kept = MAX_REMOTE_NAME_CHARS + 1;
        StringBuilder safe = new StringBuilder(Math.min(name.length(), kept));
        for (int i = 0; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F)
            {
                continue;
            }
            if (c == '@' || c == '?' || c == '#')
            {
                return WITHHELD_REMOTE_NAME;
            }
            if (safe.length() < kept)
            {
                safe.append(c);
            }
        }
        return boundedName(safe);
    }

    private static String boundedName(StringBuilder safe)
    {
        if (safe.length() <= MAX_REMOTE_NAME_CHARS)
        {
            return safe.toString();
        }
        String ellipsis = "..."; //$NON-NLS-1$
        int cut = MAX_REMOTE_NAME_CHARS - ellipsis.length();
        // Never split a surrogate pair: a lone high surrogate serializes as a replacement character.
        if (Character.isHighSurrogate(safe.charAt(cut - 1)))
        {
            cut--;
        }
        return safe.substring(0, cut) + ellipsis;
    }
}
