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

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.TransitiveContext;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;

/** Prefilters candidate modules and loads their ASTs with diagnostics. */
public final class CandidateModules
{
    private CandidateModules()
    {
    }

    /**
     * How many candidate modules are parsed and walked inside ONE {@link Display#syncExec}.
     *
     * <p>The model work has to happen on the UI thread, but it does not have to happen in a single
     * runnable: holding that thread for the whole traversal would freeze the IDE for up to the
     * entire time budget. Chunking hands it back between batches. The value trades UI latency
     * against thread-hop overhead; parsing one module dwarfs one hop, so a small batch is safe.
     */
    static final int UI_CHUNK_SIZE = 25;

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
     * @param modulePath the source-relative module path that failed to load
     * @return the {@link ToolResult#error} JSON string
     */
    static String moduleLoadFailure(String modulePath)
    {
        return ToolResult.error("Could not load EMF model for " + modulePath //$NON-NLS-1$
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
        IFolder srcFolder = project.getFolder("src"); //$NON-NLS-1$
        if (!srcFolder.exists())
        {
            return scan;
        }
        try
        {
            srcFolder.accept(res -> {
                if (expired.getAsBoolean())
                {
                    // Returning false only prunes this subtree, so the visitor keeps being called;
                    // the flag is what makes the shortfall visible to the caller.
                    scan.cutShort = true;
                    return false;
                }
                if (res.getType() != IResource.FILE
                    || !"bsl".equalsIgnoreCase(((IFile)res).getFileExtension())) //$NON-NLS-1$
                {
                    return true;
                }
                IFile file = (IFile)res;
                String text = readCandidateText(file);
                if (text == null)
                {
                    if (alreadyCounted.add(file.getProjectRelativePath().toString()))
                    {
                        diag.addUnreadableFile();
                    }
                    return true;
                }
                if (mentionsAnyIdentifier(text, foldedNames))
                {
                    scan.files.add(file);
                }
                return true;
            });
        }
        catch (Exception e)
        {
            rethrowIfContextRestart(e, project.getName());
            Log.error("Error scanning project for caller candidates", e); //$NON-NLS-1$
            diag.markEnumerationFailed();
        }
        return scan;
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
            if (foldedNames.contains(foldCase(text.substring(start, index))))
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
            if (BslMethodRecovery.isParseUnverified(res) && ctx.unverified.add(relToSrc))
            {
                // Xtext recovers from a syntax error and still hands back a Module - a PARTIAL one.
                // An invocation swallowed by that recovery is invisible to any AST walk, so this
                // module cannot be called fully searched. It is still scanned: whatever did parse
                // is real, and reporting nothing would lose more than it protects.
                //
                // Counted once per MODULE, not once per scan: the same module is re-scanned at
                // every level, and reporting "5 modules parsed with errors" for one broken module
                // would be a number about our own loop rather than about the project.
                diag.addUnverifiedModule();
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
}
