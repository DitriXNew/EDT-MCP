/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.handly.xtext.ui.editor.IHandlyXtextDocument;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.contentassist.ContentAssistant;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.jface.text.contentassist.ICompletionProposalExtension5;
import org.eclipse.jface.text.contentassist.IContentAssistProcessor;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.ide.IDE;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.ui.editor.XtextEditor;
import org.eclipse.xtext.ui.editor.XtextSourceViewer;
import org.eclipse.xtext.ui.editor.model.IXtextDocument;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BslScopeCaches;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import io.github.furstenheim.CopyDown;

/**
 * Tool to get content assist (code completion) proposals at a specific position in a BSL file.
 * Opens the file in EDT editor, sets cursor position, and retrieves completion proposals.
 */
public class GetContentAssistTool implements IMcpTool
{
    public static final String NAME = "get_content_assist"; //$NON-NLS-1$

    /** Param/result key: 1-based column position. */
    private static final String KEY_COLUMN = "column"; //$NON-NLS-1$

    /**
     * Maximum total time (ms) to wait for the Xtext editor/resource to become ready before
     * computing content assist. Bounded so the call can never block forever; on timeout the
     * tool returns a ToolResult.error so the caller can retry instead of seeing an empty success.
     */
    private static final long READINESS_TIMEOUT_MS = 1500L;

    /**
     * Delay (ms) between readiness polls. The UI event loop is pumped between polls so the
     * Xtext reconciler (which loads/parses the resource) can make progress.
     */
    private static final long READINESS_POLL_DELAY_MS = 50L;

    /**
     * Maximum total time (ms) to spend stabilizing the proposal set. Even after the resource
     * has parsed, the BSL global scope/index can still be warming, so the content-assist
     * processor may return an empty or growing set on the first compute(s). We re-poll until the
     * count stops growing, bounded by this cap (then accept whatever we have).
     */
    private static final long PROPOSAL_STABILIZE_TIMEOUT_MS = 2500L;

    /** Delay (ms) between proposal-stabilization re-computes; the UI loop is pumped between them. */
    private static final long PROPOSAL_STABILIZE_POLL_MS = 75L;

    /** Shared empty result for the stabilization loop (null/exception compute -> "not ready yet"). */
    private static final ICompletionProposal[] EMPTY_PROPOSALS = new ICompletionProposal[0];

    /**
     * Deterministic proposal ordering. The engine can return proposals in a warm-up-dependent
     * order, so a caller paginating with {@code offset} would otherwise see different items per
     * call. Order by display string (case-insensitive, then case-sensitive as a stable tie-break)
     * so {@code offset}/{@code limit} page reproducibly. Null display strings sort last.
     */
    private static final Comparator<ICompletionProposal> PROPOSAL_ORDER =
        Comparator.comparing(GetContentAssistTool::displayStringOf,
            Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
            .thenComparing(GetContentAssistTool::displayStringOf,
                Comparator.nullsLast(Comparator.<String>naturalOrder()));

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Find valid BSL completion suggestions at a source-code position. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_content_assist')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name", true), true) //$NON-NLS-1$
            .integerProperty("line", "Line number (1-based)", true) //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(KEY_COLUMN, "Column number (1-based)", true) //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Max proposals to return (default: from preferences, max 1000)") //$NON-NLS-1$
            .integerProperty("offset", "Skip first N matching proposals for pagination (default: 0)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("contains", "Keep proposals whose display string contains any of these substrings (comma-separated, e.g. 'Insert,Add')") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty("extendedDocumentation", "Include full documentation per proposal (default: false)") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return ModuleAddressSchema.addAnswerFields(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true)) //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("line", "1-based line where proposals were computed") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(KEY_COLUMN, "1-based column where proposals were computed") //$NON-NLS-1$
            .integerProperty("totalProposals", "Total proposals offered before any filter") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("filteredOut", "Proposals removed by the contains filter") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("skipped", "Proposals consumed by the offset") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("returnedProposals", "Count of proposals returned in this page") //$NON-NLS-1$ //$NON-NLS-2$
            .objectArrayProperty("proposals", "Proposals as { displayString[, documentation] }") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }
    
    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String lineStr = JsonUtils.extractStringArgument(params, "line"); //$NON-NLS-1$
        String columnStr = JsonUtils.extractStringArgument(params, KEY_COLUMN);
        String containsFilter = JsonUtils.extractStringArgument(params, "contains"); //$NON-NLS-1$
        
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, McpKeys.FQN);
        if (err != null)
        {
            return err;
        }

        int line;
        int column;
        try
        {
            // Preserve the below-one error without truncating fractional coordinates.
            double rawLine = Double.parseDouble(lineStr);
            double rawColumn = Double.parseDouble(columnStr);
            if (rawLine < 1 || rawColumn < 1)
            {
                return ToolResult.error("Line and column must be >= 1").toJson(); //$NON-NLS-1$
            }
            line = JsonNumbers.extractStrictInt(params, "line", 0, 1, Integer.MAX_VALUE); //$NON-NLS-1$
            column = JsonNumbers.extractStrictInt(params, KEY_COLUMN, 0, 1, Integer.MAX_VALUE);
        }
        catch (IllegalArgumentException | NullPointerException e)
        {
            return ToolResult.error("Invalid line or column number").toJson(); //$NON-NLS-1$
        }

        int defaultLimit = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, McpKeys.LIMIT, 100);
        int limit = JsonUtils.extractIntArgument(params, McpKeys.LIMIT, defaultLimit);
        limit = Pagination.clampLimit(limit, 1000);

        // Read offset the SAME way as limit (declare-and-read consistency, CLAUDE.md don't #6):
        // the schema declares offset as integer, so parse it via extractIntArgument (accepts
        // "5"/"5.0", rejects "5.7"/"abc" -> 0) rather than the old extractStringArgument +
        // (int) Double.parseDouble path, which silently truncated "5.7" to 5 while limit rejected it.
        int offset = Math.max(0, JsonUtils.extractIntArgument(params, "offset", 0)); //$NON-NLS-1$
        
        boolean extendedDocumentation = JsonUtils.extractBooleanArgument(params, "extendedDocumentation", false); //$NON-NLS-1$

        ContentAssistRequest request =
            new ContentAssistRequest(line, column, limit, offset, containsFilter, extendedDocumentation);
        ModuleAddressArguments.Outcome target = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
            ModuleAddressArguments.Need.EXISTING_FILE);
        if (!target.ok())
        {
            return target.errorJson();
        }
        return getContentAssist(projectName, target.module().file(), request);
    }

    /**
     * Immutable bundle of the per-call content-assist request parameters (caret
     * position plus pagination/filter/format options), threaded unchanged from
     * {@link #getContentAssist} into {@link #executeOnUiThread}. Field values and
     * read order match the previous flat parameter lists exactly.
     */
    private static final class ContentAssistRequest
    {
        final int line;
        final int column;
        final int maxProposals;
        final int proposalOffset;
        final String containsFilter;
        final boolean extendedDocumentation;

        ContentAssistRequest(int line, int column, int maxProposals, int proposalOffset,
                String containsFilter, boolean extendedDocumentation)
        {
            this.line = line;
            this.column = column;
            this.maxProposals = maxProposals;
            this.proposalOffset = proposalOffset;
            this.containsFilter = containsFilter;
            this.extendedDocumentation = extendedDocumentation;
        }
    }

    /** Tells an empty list the engine really gave from one that hides a failure. */
    static final class Outcome
    {
        /** The polling loop ended without a proposal. */
        boolean empty;
        /** The failure of the last computation, or {@code null} when it returned. */
        Exception lastFailure;
    }

    /**
     * Gets content assist proposals at the specified position.
     * Must run on UI thread to access editors.
     *
     * @param projectName EDT project name
     * @param file the resolved module file
     * @param request the caret position and pagination/filter/format options
     * @return JSON result
     */
    private String getContentAssist(String projectName, IFile file,
                                    ContentAssistRequest request)
    {
        // Find the project
        ProjectContext ctx = ProjectContext.of(projectName);

        if (!ctx.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }

        if (!ctx.isOpen())
        {
            return ToolResult.error("Project is closed: " + projectName).toJson(); //$NON-NLS-1$
        }

        if (!file.exists())
        {
            return ToolResult.error("Module '" + ModuleAddressAnswer.ofFile(file).label() //$NON-NLS-1$
                + "' has no source file in project '" + projectName //$NON-NLS-1$
                + "'. Use list_modules to find the modules that exist.").toJson(); //$NON-NLS-1$
        }

        // Xtext swallows the failure of a scope without an index, and the answer would be an empty success.
        BslScopeCaches.dropScopesWithoutIndex(file.getProject());

        return answerOnHost(file, outcome -> executeOnUiThread(file, request, outcome));
    }

    /** The work done in the editor; it records how the computation ended. */
    interface EditorWork
    {
        String run(Outcome outcome) throws Exception; // NOSONAR the editor API declares it
    }

    /** Runs the editor work on the host and refuses an empty success that hides a failure. */
    static String answerOnHost(IFile file, EditorWork work)
    {
        Outcome outcome = new Outcome();
        String result = runOnHost(work, outcome);
        // Checked here and not on the UI thread: finding the base project may take EDT locks.
        boolean lostIndex = outcome.empty && BslScopeCaches.dropScopesWithoutIndex(file.getProject());
        if (lostIndex)
        {
            // The scopes are gone now, and the editor work links the open module again.
            outcome = new Outcome();
            result = runOnHost(work, outcome);
            lostIndex = outcome.empty && BslScopeCaches.dropScopesWithoutIndex(file.getProject());
        }
        return refuseHiddenFailure(result, outcome, ModuleAddressAnswer.ofFile(file).label(), lostIndex);
    }

    private static String runOnHost(EditorWork work, Outcome outcome)
    {
        AtomicReference<String> resultRef = new AtomicReference<>();

        // Execute on UI thread
        ReadToolExecution.dispatch(() -> {
            try
            {
                resultRef.set(work.run(outcome));
            }
            catch (Exception e)
            {
                Log.error("Error getting content assist", e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(e.getMessage()).toJson()); //$NON-NLS-1$
            }
        });

        return resultRef.get();
    }

    /**
     * Replaces an empty success that hides a failure with an error.
     *
     * @param result the tool's answer
     * @param outcome how the computation ended
     * @param module the module as the answer names it
     * @param lostIndex whether EDT's cached scopes had no index when the computation ended
     * @return the answer, or the error
     */
    static String refuseHiddenFailure(String result, Outcome outcome, String module, boolean lostIndex)
    {
        if (!outcome.empty)
        {
            return result;
        }
        if (lostIndex)
        {
            return ToolResult.error("No proposals could be computed for module '" + module //$NON-NLS-1$
                + "': EDT was rebuilding its index. Repeat the call.").toJson(); //$NON-NLS-1$
        }
        if (outcome.lastFailure != null)
        {
            return ToolResult.error("EDT failed to compute proposals for module '" + module + "': " //$NON-NLS-1$ //$NON-NLS-2$
                + PlatformFailures.withoutObjectIdentity(PlatformFailures.describe(outcome.lastFailure))
                + ". Check the module with get_project_errors, then try again; the EDT log has the details.").toJson(); //$NON-NLS-1$
        }
        return result;
    }

    /**
     * Executes content assist on UI thread.
     */
    private String executeOnUiThread(IFile file, ContentAssistRequest request, Outcome outcome) throws Exception
    {
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null)
        {
            return ToolResult.error("No active workbench window").toJson(); //$NON-NLS-1$
        }
        
        IWorkbenchPage page = window.getActivePage();
        if (page == null)
        {
            return ToolResult.error("No active workbench page").toJson(); //$NON-NLS-1$
        }
        
        // Open or activate the editor
        IEditorPart editorPart = IDE.openEditor(page, file, true);
        if (editorPart == null)
        {
            return ToolResult.error("Could not open editor for file").toJson(); //$NON-NLS-1$
        }
        
        // Check if it's an Xtext editor
        XtextEditor xtextEditor = editorPart.getAdapter(XtextEditor.class);
        if (xtextEditor == null)
        {
            return ToolResult.error("File is not a BSL module (not an Xtext editor)").toJson(); //$NON-NLS-1$
        }
        
        ISourceViewer sourceViewer = xtextEditor.getInternalSourceViewer();
        if (sourceViewer == null)
        {
            return ToolResult.error("Could not get source viewer").toJson(); //$NON-NLS-1$
        }
        
        IDocument document = sourceViewer.getDocument();
        if (document == null)
        {
            return ToolResult.error("Could not get document").toJson(); //$NON-NLS-1$
        }
        
        return openAtLine(file, request, xtextEditor, sourceViewer, document, outcome);
    }

    private String openAtLine(IFile file, ContentAssistRequest request, XtextEditor xtextEditor,
        ISourceViewer sourceViewer, IDocument document, Outcome outcome) throws Exception
    {
        // Calculate offset from line and column (1-based to 0-based)
        int offset;
        try
        {
            int lineOffset = document.getLineOffset(request.line - 1);
            offset = lineOffset + request.column - 1;

            // Validate offset is within document
            if (offset < 0 || offset > document.getLength())
            {
                return ToolResult.error("Position is outside document bounds").toJson(); //$NON-NLS-1$
            }
        }
        catch (BadLocationException e)
        {
            return ToolResult.error("Invalid line number: " + request.line).toJson(); //$NON-NLS-1$
        }

        // Set cursor position
        xtextEditor.selectAndReveal(offset, 0);

        // Get content assist processor from the source viewer configuration
        // The XtextSourceViewer has content assist configured
        if (!(sourceViewer instanceof XtextSourceViewer))
        {
            return ToolResult.error("Source viewer is not XtextSourceViewer").toJson(); //$NON-NLS-1$
        }

        XtextSourceViewer xtextSourceViewer = (XtextSourceViewer) sourceViewer;

        // DEFENSIVE readiness guard: on a rapid/cold call the editor's Xtext resource may not yet be
        // parsed/linked (the reconciler runs asynchronously), and content assist would then return an
        // empty proposal list. Wait briefly (bounded) for the resource to load+parse before computing.
        // If it never becomes ready, return an error so the caller retries instead of getting an empty
        // success that looks like "no proposals".
        if (!waitForResourceReadiness(xtextSourceViewer))
        {
            return ToolResult.error(
                "Xtext editor not ready for content assist (resource still loading). Please retry.").toJson(); //$NON-NLS-1$
        }

        linkAgainAfterLostIndex(xtextSourceViewer.getXtextDocument());

        // Get content assist processor
        // We need to get it from the content assistant that's configured in the viewer
        ContentAssistant contentAssistant = (ContentAssistant) xtextSourceViewer.getContentAssistant();
        if (contentAssistant == null)
        {
            return ToolResult.error("Content assistant not available").toJson(); //$NON-NLS-1$
        }

        // Get content type at offset
        String contentType;
        try
        {
            contentType = document.getContentType(offset);
        }
        catch (Exception e)
        {
            contentType = IDocument.DEFAULT_CONTENT_TYPE;
        }

        // Get completion proposals
        IContentAssistProcessor processor = contentAssistant.getContentAssistProcessor(contentType);
        if (processor == null)
        {
            return ToolResult.error("No content assist processor for content type: " + contentType).toJson(); //$NON-NLS-1$
        }

        ICompletionProposal[] proposals = computeStableProposals(processor, sourceViewer, offset, outcome);

        // Format results
        return formatProposals(proposals, request.maxProposals, request.proposalOffset,
                               request.containsFilter, request.extendedDocumentation,
                               request.line, request.column, ModuleAddressAnswer.ofFile(file));
    }

    /** Links the open module again, as EDT does when it opens an editor, but only when its scopes lost their index. */
    static void linkAgainAfterLostIndex(IXtextDocument document)
    {
        if (document instanceof IHandlyXtextDocument open && Boolean.TRUE.equals(
            open.tryReadOnly(BslScopeCaches::isLinkedWithoutIndex, () -> Boolean.FALSE)))
        {
            Log.info("An open BSL module was linked without an index; linking it again"); //$NON-NLS-1$
            open.reconcile(true, new NullProgressMonitor());
        }
    }

    /**
     * Computes the content-assist proposals, stabilizing the set against the global-scope/index
     * warm-up race. Even after the resource has parsed, the Xtext processor can return an empty or
     * partial proposal list on the first compute(s) while the BSL scope is still warming, which made
     * {@code totalProposals}/{@code skipped} non-deterministic across calls (a position with
     * proposals would intermittently report 0). We re-compute (pumping the UI loop between tries),
     * keep the LARGEST set seen, and stop once the count is non-empty and no longer growing, bounded
     * by {@link #PROPOSAL_STABILIZE_TIMEOUT_MS}. A genuinely empty position keeps returning empty and
     * is accepted when the bound elapses.
     *
     * @param processor the content-assist processor for the content type at the offset
     * @param viewer the source viewer
     * @param offset the document offset to complete at
     * @param outcome receives how the computation ended
     * @return the stabilized proposal array (never null)
     */
    private ICompletionProposal[] computeStableProposals(IContentAssistProcessor processor,
        ISourceViewer viewer, int offset, Outcome outcome)
    {
        long deadline = System.currentTimeMillis() + PROPOSAL_STABILIZE_TIMEOUT_MS;
        return settle(() -> processor.computeCompletionProposals(viewer, offset), () -> {
            pumpUi(viewer);
            sleepQuietly(PROPOSAL_STABILIZE_POLL_MS);
        }, () -> System.currentTimeMillis() < deadline, outcome);
    }

    /** The loop of {@link #computeStableProposals} with the engine, the pause and the clock injected. */
    static ICompletionProposal[] settle(Supplier<ICompletionProposal[]> engine, Runnable pause,
        BooleanSupplier timeLeft, Outcome outcome)
    {
        ICompletionProposal[] best = safeCompute(engine, outcome);
        while (timeLeft.getAsBoolean()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            int bestCount = best.length;
            pause.run();
            ICompletionProposal[] next = safeCompute(engine, outcome);
            if (next.length > bestCount)
            {
                best = next; // still warming - more proposals appeared; keep the larger set and retry
                continue;
            }
            if (bestCount > 0)
            {
                break; // non-empty and no longer growing -> warmed and stable
            }
            // still empty -> keep polling until the bound
        }
        outcome.empty = best.length == 0;
        return best;
    }

    /**
     * Computes proposals once, never returning null and never throwing - a null result or an
     * exception becomes an empty array so the stabilization loop treats it as "not ready yet".
     * The outcome keeps the failure of the last computation only.
     */
    private static ICompletionProposal[] safeCompute(Supplier<ICompletionProposal[]> engine, Outcome outcome)
    {
        try
        {
            ICompletionProposal[] proposals = engine.get();
            outcome.lastFailure = null;
            return proposals != null ? proposals : EMPTY_PROPOSALS;
        }
        catch (Exception e)
        {
            Log.error("Error computing content-assist proposals", e); //$NON-NLS-1$
            outcome.lastFailure = e;
            return EMPTY_PROPOSALS;
        }
    }

    /** Drains queued UI events so the asynchronous Xtext scope/index build can make progress. */
    private static void pumpUi(ISourceViewer viewer)
    {
        Display display = viewer.getTextWidget() != null ? viewer.getTextWidget().getDisplay()
            : Display.getCurrent();
        if (display != null)
        {
            while (display.readAndDispatch())
            {
                // drain queued events
            }
        }
    }

    /** Sleeps without propagating interruption as a checked exception (restores the interrupt flag). */
    private static void sleepQuietly(long millis)
    {
        try
        {
            Thread.sleep(millis);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    /** Display-string accessor for {@link #PROPOSAL_ORDER}; may be null (the comparator sorts those last). */
    private static String displayStringOf(ICompletionProposal proposal)
    {
        return proposal == null ? null : proposal.getDisplayString();
    }

    /**
     * Bounded, best-effort wait for the editor's Xtext resource to be loaded and parsed so content
     * assist can produce proposals. Runs on the UI thread (the caller is inside Display.syncExec):
     * polls readiness, pumping the UI event loop between polls so the asynchronous reconciler can
     * make progress. Never blocks forever - capped by {@link #READINESS_TIMEOUT_MS}.
     *
     * @param viewer the Xtext source viewer of the open editor
     * @return true if the resource became ready within the timeout, false otherwise
     */
    private boolean waitForResourceReadiness(XtextSourceViewer viewer)
    {
        IXtextDocument document = viewer.getXtextDocument();
        if (document == null)
        {
            // No Xtext document available; let the caller proceed and surface any downstream error.
            return true;
        }

        Display display = viewer.getTextWidget() != null ? viewer.getTextWidget().getDisplay() : Display.getCurrent();
        long deadline = System.currentTimeMillis() + READINESS_TIMEOUT_MS;

        while (true)
        {
            if (isResourceReady(document))
            {
                return true;
            }

            if (System.currentTimeMillis() >= deadline)
            {
                return false;
            }

            // Pump pending UI events so the reconciler/loader can advance, then sleep briefly.
            if (display != null)
            {
                while (display.readAndDispatch())
                {
                    // drain queued events
                }
            }

            try
            {
                Thread.sleep(READINESS_POLL_DELAY_MS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                // Stop waiting; let the readiness check decide the final answer.
                return isResourceReady(document);
            }
        }
    }

    /**
     * Checks whether the Xtext resource backing the document is loaded and has parsed content.
     * Uses a non-blocking read access: if the resource is not yet available (state null or read
     * lock not grantable) the default {@code false} is returned, which is treated as "not ready".
     *
     * @param document the Xtext document of the open editor
     * @return true if the resource is loaded and has at least one root element
     */
    private boolean isResourceReady(IXtextDocument document)
    {
        try
        {
            Boolean ready = document.tryReadOnly((XtextResource resource) -> {
                if (resource == null || !resource.isLoaded())
                {
                    return Boolean.FALSE;
                }
                return Boolean.valueOf(!resource.getContents().isEmpty());
            }, () -> Boolean.FALSE);
            return Boolean.TRUE.equals(ready);
        }
        catch (Exception e)
        {
            // Treat any read failure as "not ready yet" so we keep polling within the bound.
            return false;
        }
    }

    /**
     * Formats completion proposals as JSON.
     * 
     * @param proposals all proposals from content assist
     * @param maxProposals maximum proposals to return
     * @param proposalOffset number of proposals to skip
     * @param containsFilter comma-separated substrings to filter by (case-insensitive)
     * @param extendedDocumentation whether to include full documentation
     * @param line original line number
     * @param column original column number
     * @param module the module the proposals are for, answered as its address
     * @return JSON string
     */
    static String formatProposals(ICompletionProposal[] proposals, int maxProposals, int proposalOffset, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                                   String containsFilter, boolean extendedDocumentation,
                                   int line, int column, ModuleAddressAnswer module)
    {
        // Deterministic page order (see PROPOSAL_ORDER): sort BEFORE applying offset/limit so a
        // caller paginating with offset sees the same items per call, independent of the engine's
        // warm-up-dependent return order. totalProposals (= proposals.length) is unaffected.
        if (proposals != null)
        {
            Arrays.sort(proposals, PROPOSAL_ORDER);
        }

        // Parse contains filter into lowercase parts
        String[] filterParts = parseContainsFilter(containsFilter);

        List<Map<String, Object>> proposalList = new ArrayList<>();
        int count = 0;
        int skipped = 0;
        int filteredOut = 0;

        if (proposals != null)
        {
            for (ICompletionProposal proposal : proposals) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                String displayString = proposal.getDisplayString();

                // Apply contains filter
                if (filterParts != null && !matchesFilter(displayString, filterParts))
                {
                    filteredOut++;
                    continue;
                }

                // Apply offset (skip first N matching proposals)
                if (skipped < proposalOffset)
                {
                    skipped++;
                    continue;
                }

                // Check limit
                if (count >= maxProposals)
                {
                    break;
                }

                proposalList.add(buildProposalObject(proposal, displayString, extendedDocumentation));
                count++;
            }
        }

        int totalProposals = proposals != null ? proposals.length : 0;
        ToolResult result = ToolResult.success();
        module.toMap().forEach(result::put);
        return result
            .put("line", line) //$NON-NLS-1$
            .put(KEY_COLUMN, column)
            .put("totalProposals", totalProposals) //$NON-NLS-1$
            .put("filteredOut", filteredOut) //$NON-NLS-1$
            .put("skipped", skipped) //$NON-NLS-1$
            .put("returnedProposals", count) //$NON-NLS-1$
            .put("proposals", proposalList) //$NON-NLS-1$
            .toJson();
    }

    /**
     * Parses the comma-separated {@code contains} filter into trimmed, lowercased parts.
     * Returns {@code null} when no filter is supplied (caller treats null as "no filter"),
     * preserving the original behavior where an empty/absent filter keeps all proposals.
     *
     * @param containsFilter the raw comma-separated filter, possibly null/empty
     * @return the lowercased trimmed parts, or null when no filter was supplied
     */
    private static String[] parseContainsFilter(String containsFilter)
    {
        if (containsFilter == null || containsFilter.isEmpty())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }
        String[] filterParts = containsFilter.toLowerCase(Locale.ROOT).split(","); //$NON-NLS-1$
        for (int i = 0; i < filterParts.length; i++)
        {
            filterParts[i] = filterParts[i].trim();
        }
        return filterParts;
    }

    /**
     * Returns true when the display string contains any non-empty filter part
     * (case-insensitive), matching the original inline filter loop.
     *
     * @param displayString the proposal display string
     * @param filterParts the lowercased trimmed filter parts (non-null)
     * @return true if at least one non-empty part is a substring of the display string
     */
    private static boolean matchesFilter(String displayString, String[] filterParts)
    {
        String displayLower = displayString.toLowerCase(Locale.ROOT);
        for (String part : filterParts)
        {
            if (!part.isEmpty() && displayLower.contains(part))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds the per-proposal map ({@code displayString} plus, when requested and
     * available, cleaned {@code documentation}). Uses a LinkedHashMap to keep a stable,
     * readable field order, exactly as the original inline block did.
     *
     * @param proposal the completion proposal
     * @param displayString the proposal's already-read display string
     * @param extendedDocumentation whether to include documentation
     * @return the proposal object map
     */
    private static Map<String, Object> buildProposalObject(ICompletionProposal proposal,
        String displayString, boolean extendedDocumentation)
    {
        // LinkedHashMap to keep a stable, readable field order per proposal.
        Map<String, Object> proposalObj = new LinkedHashMap<>();
        proposalObj.put("displayString", displayString); //$NON-NLS-1$

        // Only get documentation if extendedDocumentation is true
        if (extendedDocumentation)
        {
            String additionalInfo = extractAdditionalInfo(proposal);
            if (additionalInfo != null && !additionalInfo.isEmpty())
            {
                // Strip HTML tags and CSS styles for cleaner output
                String cleanInfo = cleanHtmlContent(additionalInfo);
                if (!cleanInfo.isEmpty())
                {
                    proposalObj.put("documentation", cleanInfo); //$NON-NLS-1$
                }
            }
        }
        return proposalObj;
    }

    /**
     * Reads a proposal's additional info (documentation), using
     * {@link ICompletionProposalExtension5} with a {@link NullProgressMonitor} for
     * async-capable proposals and the plain accessor otherwise. May return null.
     *
     * @param proposal the completion proposal
     * @return the additional-info string, or null when none is available
     */
    private static String extractAdditionalInfo(ICompletionProposal proposal)
    {
        // Get additional info (documentation)
        // Use ICompletionProposalExtension5 for async-capable proposals
        if (proposal instanceof ICompletionProposalExtension5)
        {
            // Get documentation using progress monitor
            Object info = ((ICompletionProposalExtension5) proposal)
                .getAdditionalProposalInfo(new NullProgressMonitor());
            return info != null ? info.toString() : null;
        }
        return proposal.getAdditionalProposalInfo();
    }

    /**
     * Converts HTML content to Markdown format using CopyDown library.
     * 
     * @param html the HTML content
     * @return cleaned text in Markdown format
     */
    private static String cleanHtmlContent(String html)
    {
        if (html == null || html.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        
        try
        {
            // Remove <style> blocks before conversion (CopyDown doesn't handle CSS well)
            String cleaned = html.replaceAll("(?s)<style[^>]*>.*?</style>", ""); //$NON-NLS-1$ //$NON-NLS-2$
            
            // Convert HTML to Markdown using CopyDown library
            CopyDown converter = new CopyDown();
            String markdown = converter.convert(cleaned);
            
            // Normalize excessive line breaks
            markdown = markdown.replaceAll("\n{3,}", "\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            
            return markdown.trim();
        }
        catch (Exception e)
        {
            Log.error("Error converting HTML to Markdown", e); //$NON-NLS-1$
            // Fallback: just strip tags
            return html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
    }
}
