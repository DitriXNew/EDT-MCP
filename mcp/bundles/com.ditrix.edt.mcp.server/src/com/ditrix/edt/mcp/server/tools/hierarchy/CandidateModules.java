/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.host.Runnables;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.TransitiveContext;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslScopeCaches;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;
import com.ditrix.edt.mcp.server.utils.InOrderPool;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/** Prefilters candidate modules and loads their ASTs with diagnostics. */
public final class CandidateModules
{
    private CandidateModules()
    {
    }

    /**
     * How many candidate modules are parsed and walked inside ONE BM read and heavy-parse slot.
     *
     * <p>The model work has to happen inside a BM read, but not inside a single one: holding it for
     * the whole traversal would keep BM writers waiting for up to the entire time budget. Chunking
     * gives them a gap between batches. Parsing one module dwarfs opening one read, so a small batch
     * is safe.
     */
    static final int READ_CHUNK_SIZE = 25;

    /**
     * Explanatory suffix appended to the module-load-failure error. Shared by every direction so
     * the message stays identical (deduplicated from three inline literals).
     */
    private static final String MODULE_LOAD_FAILURE_SUFFIX =
        ". Call hierarchy requires BSL AST (EMF). Check EDT Error Log for details."; //$NON-NLS-1$

    /**
     * Builds the identical "could not load the BSL AST for this module" error JSON shared by every
     * direction. Names the failing module path and points at the EDT Error Log.
     *
     * @param moduleFile the module file that failed to load
     * @return the {@link ToolResult#error} JSON string
     */
    static String moduleLoadFailure(IFile moduleFile)
    {
        return ToolResult.error("Could not load EMF model for " + CallerReport.moduleLabel(moduleFile) //$NON-NLS-1$
            + MODULE_LOAD_FAILURE_SUFFIX).toJson();
    }

    /**
     * Lets cancellation and EDT context-restart failures escape catches that degrade to a partial
     * answer, so {@link com.ditrix.edt.mcp.server.utils.ReadToolExecution#dispatchReadTool} can retry the read instead of
     * returning an empty or truncated result as if it were complete.
     * The shared classifier checks only the dispatcher's captured requested/base names (including
     * retained evidence on its single retry); outside a dispatch it checks the known project alone,
     * without resolving its base under UI/BM locks.
     */
    public static void rethrowIfContextRestart(Exception failure, String projectName)
    {
        if (failure instanceof org.eclipse.core.runtime.OperationCanceledException canceled)
        {
            throw canceled;
        }
        if (Thread.currentThread().isInterrupted())
        {
            throw new org.eclipse.core.runtime.OperationCanceledException();
        }
        if (PlatformFailures.restartReason(failure, projectName) != null)
        {
            if (failure instanceof RuntimeException runtime)
            {
                throw runtime;
            }
            throw new IllegalStateException(failure);
        }
    }

    /**
     * Fast read of a BSL file's text for the prefilter (filesystem first, workspace API fallback).
     */
    private static String readCandidateText(IFile file)
    {
        try
        {
            if (file.getLocation() != null)
            {
                java.io.File osFile = file.getLocation().toFile();
                if (osFile.isFile())
                {
                    return new String(java.nio.file.Files.readAllBytes(osFile.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            return BslModuleText.readFileText(file);
        }
        catch (Exception e)
        {
            rethrowIfContextRestart(e, file.getProject().getName());
            // An unreadable file silently leaves the candidate set, which is indistinguishable from
            // "this file mentions nothing". Log it so the failure is at least recoverable from the
            // Error Log; both caller paths count it and label the result incomplete.
            Log.warning("Could not read BSL candidate " //$NON-NLS-1$
                + file.getFullPath() + ": " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Collects the {@code .bsl} files that mention ANY of the given method names as a whole
     * identifier. Runs OFF the UI thread: it touches only the workspace and the filesystem.
     * <p>
     * Matching whole identifier tokens rather than substrings is what keeps a level to one pass: a
     * substring test would have to be repeated per name (project text x frontier size), while
     * scanning identifiers once and looking each up costs one pass regardless of how many names are
     * being searched for. It cannot lose a caller either - a static call writes the method's name as
     * a complete identifier - and it rejects candidates a substring test would have parsed for
     * nothing (a file whose only "Add" is inside {@code AddItem}).
     *
     * @param project the EDT project
     * @param foldedNames the frontier method names, already run through {@link #foldCase}
     * @param diag the accumulator for files that could not be read or enumerated
     * @param expired the cooperative time signal
     * @param alreadyCounted paths already reported as unreadable, so one bad file is one bad file
     *            however many levels re-read it
     * @return the candidate files and whether the scan was cut short, never {@code null}
     */
    static CandidateScan collectCandidatesMentioningAny(IProject project, Set<String> foldedNames,
        CallGraphTraversal.Diagnostics diag, BooleanSupplier expired, Set<String> alreadyCounted)
    {
        CandidateScan scan = new CandidateScan();
        IFolder srcFolder = project.getFolder(BslModuleUtils.SOURCE_FOLDER);
        if (!srcFolder.exists())
        {
            return scan;
        }
        try
        {
            List<IFile> files = new ArrayList<>();
            scan.cutShort = !collectFiles(srcFolder, files, expired, skipped -> diag.markEnumerationFailed(),
                other -> { });
            byte[] verdicts = prefilterInOrder(files, CandidateModules::readCandidateText,
                text -> mentionsAnyIdentifier(text, foldedNames), expired, prefilterThreads());
            for (int i = 0; i < verdicts.length; i++)
            {
                IFile file = files.get(i);
                switch (verdicts[i])
                {
                    case PREFILTER_MENTIONS -> scan.files.add(file);
                    case PREFILTER_UNREADABLE -> {
                        if (alreadyCounted.add(file.getProjectRelativePath().toString()))
                        {
                            diag.addUnreadableFile();
                        }
                    }
                    case PREFILTER_NOT_EXAMINED -> scan.cutShort = true;
                    default -> { /* a file without the name is simply not a candidate */ }
                }
            }
        }
        catch (Exception e)
        {
            rethrowIfContextRestart(e, project.getName());
            Log.error("Error scanning project for caller candidates", e); //$NON-NLS-1$
            diag.markEnumerationFailed();
        }
        return scan;
    }

    /** Shared inventory for call hierarchy and method moves. Never follow a link out of a project. */
    public static boolean collectFiles(IFolder folder, List<IFile> files, BooleanSupplier expired,
        java.util.function.Consumer<IResource> skipped, java.util.function.Consumer<IFile> otherFile)
        throws org.eclipse.core.runtime.CoreException
    {
        boolean[] complete = { true };
        folder.accept(resource -> {
            if (expired.getAsBoolean())
            {
                complete[0] = false;
                return false;
            }
            if (WorkspacePaths.leavesProject(resource))
            {
                skipped.accept(resource);
                return false;
            }
            if (resource instanceof IFile file)
            {
                if ("bsl".equalsIgnoreCase(file.getFileExtension()))
                {
                    files.add(file);
                }
                else
                {
                    otherFile.accept(file);
                }
            }
            return true;
        });
        return complete[0];
    }

    /**
     * The outcome of one prefilter pass: the modules worth parsing, and whether the pass was
     * abandoned before it had looked at all of them.
     */
    static final class CandidateScan
    {
        final List<IFile> files = new ArrayList<>();
        boolean cutShort;
    }

    /** Prefilter verdict: the file does not mention any searched name. */
    public static final byte PREFILTER_NO_MENTION = 0;

    /** Prefilter verdict: the file mentions a searched name and is a candidate. */
    public static final byte PREFILTER_MENTIONS = 1;

    /** Prefilter verdict: the file could not be read. */
    public static final byte PREFILTER_UNREADABLE = 2;

    /** Prefilter verdict: the time budget ran out before the file was examined. */
    public static final byte PREFILTER_NOT_EXAMINED = 3;

    static int prefilterThreads()
    {
        return InOrderPool.defaultThreads();
    }

    /**
     * Reads and tests {@code files} on a bounded pool ({@link InOrderPool}) and returns one verdict
     * per file in INPUT order, so the candidates keep the order a serial pass would give them. A file
     * the time budget reached first is {@link #PREFILTER_NOT_EXAMINED}, and so is every file after it, so the
     * examined files are a prefix as in a serial pass. A failure of {@code reader}
     * other than an unreadable file (which it reports as {@code null}) is rethrown as it is; of several,
     * the one of the earliest file that failed. {@code reader} runs on pool threads in the caller's read
     * scope ({@link ProjectRestartEvidence#propagateReadScope}), so it classifies a failure as the caller would.
     * Public so the headless tests can pin the order and the failure rules directly.
     *
     * @param files the files in visit order
     * @param reader reads one file, {@code null} when it cannot be read
     * @param mentions whether a file's text mentions any searched name
     * @param expired the cooperative time signal, checked before each file
     * @param threads the pool size
     * @return the verdicts, index-aligned with {@code files}
     */
    public static <T> byte[] prefilterInOrder(List<T> files, java.util.function.Function<T, String> reader,
        java.util.function.Predicate<String> mentions, BooleanSupplier expired, int threads)
    {
        byte[] verdicts = new byte[files.size()];
        boolean[] cut = new boolean[1];
        java.util.function.Consumer<Runnable> inReadScope = ProjectRestartEvidence.propagateReadScope(Runnable::run);
        InOrderPool.forEachInOrder(files, file -> {
            String[] read = new String[1];
            inReadScope.accept(() -> read[0] = reader.apply(file));
            String text = read[0];
            if (text == null)
            {
                return PREFILTER_UNREADABLE;
            }
            return mentions.test(text) ? PREFILTER_MENTIONS : PREFILTER_NO_MENTION;
        }, expired, threads, "MCP-callers-prefilter", //$NON-NLS-1$
            (i, verdict) -> {
                // Threads stop mid-batch at different points; keep the examined files a prefix.
                cut[0] |= verdict == null;
                verdicts[i] = cut[0] ? PREFILTER_NOT_EXAMINED : verdict;
            });
        return verdicts;
    }

    /**
     * True when {@code text} contains any of {@code lowerNames} as a WHOLE identifier (letters,
     * digits and underscore, case-insensitive). Scans the text once and stops at the first hit.
     * Package-visible so the headless tests can pin the whole-identifier rule directly.
     *
     * @param text the source text to scan (may be {@code null})
     * @param foldedNames the identifiers to look for, already run through {@link #foldCase}
     *            (may be empty)
     * @return {@code true} when at least one name occurs as a complete identifier
     */
    public static boolean mentionsAnyIdentifier(String text, Set<String> foldedNames)
    {
        if (text == null || foldedNames == null || foldedNames.isEmpty())
        {
            return false;
        }
        // Folding keeps the length of every BMP identifier character, so a token whose length no
        // name has cannot match: skip it before the substring and the fold, which dominate the pass.
        int maxLength = 0;
        for (String name : foldedNames)
        {
            maxLength = Math.max(maxLength, name.length());
        }
        boolean[] nameLengths = new boolean[maxLength + 1];
        for (String name : foldedNames)
        {
            nameLengths[name.length()] = true;
        }
        int length = text.length();
        int index = 0;
        while (index < length)
        {
            if (!isIdentifierChar(text.charAt(index)))
            {
                index++;
                continue;
            }
            int start = index;
            while (index < length && isIdentifierChar(text.charAt(index)))
            {
                index++;
            }
            int tokenLength = index - start;
            if (tokenLength <= maxLength && nameLengths[tokenLength]
                && foldedNames.contains(foldCase(text.substring(start, index))))
            {
                return true;
            }
        }
        return false;
    }

    /** Shared identifier folding for text, target maps and matching/preparation admission. */
    public static String foldCase(String name)
    {
        return BslCallTargetResolver.foldCase(name);
    }

    /**
     * Whether a character may appear inside a BSL identifier: a BMP letter, a digit, or the
     * underscore. Anything else terminates the identifier.
     * <p>
     * Deliberately char-based, so a surrogate half - which is not a letter - SPLITS the token.
     * A supplementary letter is not a BSL identifier character in the first place, and the two
     * possible errors here are not symmetric: splitting too eagerly only costs one extra module
     * parse, while joining too eagerly swallows the real identifier next to it and loses a caller
     * with nothing in the report to show it was skipped. The prefilter always errs toward
     * selecting a candidate.
     *
     * @param c the character to classify
     * @return {@code true} when {@code c} continues an identifier
     */
    private static boolean isIdentifierChar(char c)
    {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /**
     * Loads one candidate module through the request's resource set, counting every way it can fail
     * to load instead of treating the failure as "this module calls nothing".
     *
     * @param ctx the per-request context
     * @param relToSrc the candidate's source-relative path
     * @param diag the accumulator for modules that could not be loaded or parsed
     * @return the parsed module, or {@code null} when it could not be loaded
     */
    static Module loadCandidate(TransitiveContext ctx, String relToSrc,
        CallGraphTraversal.Diagnostics diag)
    {
        try
        {
            URI uri = URI.createPlatformResourceURI(ctx.projectName + "/src/" + relToSrc, true); //$NON-NLS-1$
            Resource res = ctx.resourceSet.getResource(uri, true);
            if (res == null || res.getContents().isEmpty()
                || !(res.getContents().get(0) instanceof Module))
            {
                if (ctx.unloadable.add(relToSrc))
                {
                    diag.addUnloadableModule();
                }
                return null;
            }
            BslMethodRecovery.ParseGap gap = BslMethodRecovery.parseGap(res);
            if (gap != null && ctx.unverified.putIfAbsent(relToSrc, gap) == null)
            {
                // Xtext recovers from a syntax error and still hands back a Module - a PARTIAL one.
                // An invocation swallowed by that recovery is invisible to any AST walk, so this
                // module cannot be called fully searched. It is still scanned: whatever did parse
                // is real, and reporting nothing would lose more than it protects.
                //
                // Counted once per MODULE, not once per scan: the same module is re-scanned at
                // every level, and reporting "5 modules parsed with errors" for one broken module
                // would be a number about our own loop rather than about the project.
                if (gap.syntax() == null)
                {
                    diag.addUnparsedModule();
                }
                else
                {
                    diag.addSyntaxErrorModule();
                }
            }
            return (Module)res.getContents().get(0);
        }
        catch (Exception e)
        {
            // An EDT context restart is not an unloadable module: let it reach the transitive
            // handler, which answers the retryable "restarting" error instead of a partial graph.
            rethrowIfContextRestart(e, ctx.projectName);
            Log.warning("Failed to load candidate module " + relToSrc //$NON-NLS-1$
                + ": " + e.getMessage()); //$NON-NLS-1$
            if (ctx.unloadable.add(relToSrc))
            {
                diag.addUnloadableModule();
            }
            return null;
        }
    }

    /**
     * Unloads every resource the walk added to the request's resource set. Resolving a candidate's
     * calls fills EDT's shared {@code BslCachedScopeProvider} with scopes keyed by the module's and
     * its methods' unique names; they keep the parsed module reachable after the request - about
     * 2 MB of heap per module, until EDT restarts or that module is reparsed. So the walk drops
     * those entries ({@code clearScopes}, EDT's own call when it reparses a module) and then unloads
     * the resource. Runs inside the host slice that loaded them; the resources the set held before
     * the walk are kept.
     *
     * @param ctx the per-request context
     */
    static void unloadWalkResources(TransitiveContext ctx)
    {
        unloadWalkResources(ctx.resourceSet, ctx.initialResources);
    }

    /** Release the resources added by a scan inside the read boundary that loaded them. */
    public static void unloadWalkResources(ResourceSet resources, Set<Resource> initialResources)
    {
        for (Resource resource : List.copyOf(resources.getResources()))
        {
            if (initialResources.contains(resource))
            {
                continue;
            }
            try
            {
                if (!resource.getContents().isEmpty() && resource.getContents().get(0) instanceof Module module)
                {
                    clearCachedScopes(resource.getURI(), module);
                }
                resource.unload();
            }
            catch (RuntimeException e)
            {
                Log.warning("Could not unload caller candidate " + resource.getURI() //$NON-NLS-1$
                    + ": " + e.getMessage()); //$NON-NLS-1$
            }
            resources.getResources().remove(resource);
        }
    }

    /** Logs the failure to clear EDT's scope cache once per JVM: it is the same for every module. */
    private static final java.util.function.Consumer<Throwable> SCOPE_CACHE_FAILURE_WARNING =
        scopeCacheFailureWarning();

    /** @return a receiver that logs the first scope cache failure it is given and ignores the later ones */
    public static java.util.function.Consumer<Throwable> scopeCacheFailureWarning()
    {
        return Runnables.once(e -> Log.warning("BSL scope cache cannot be cleared on this EDT: " + e)); //$NON-NLS-1$
    }

    /** Drops EDT's cached scopes of one module; without the BSL scope provider there is nothing to drop. */
    private static void clearCachedScopes(URI uri, Module module)
    {
        clearCachedScopes(uri, module, SCOPE_CACHE_FAILURE_WARNING);
    }

    /**
     * Drops EDT's cached scopes of one module and hands a failure to {@code warning}; public so a
     * test can see where the failure goes.
     */
    public static void clearCachedScopes(URI uri, Module module, java.util.function.Consumer<Throwable> warning)
    {
        try
        {
            var scopes = BslScopeCaches.provider(uri);
            if (scopes != null)
            {
                scopes.clearScopes(module);
            }
        }
        catch (RuntimeException | LinkageError e)
        {
            // The unload still runs; only the cached scopes of this module stay until EDT reparses it.
            warning.accept(e);
        }
    }
}
