/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Consumer;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.model.IBreakpoint;

import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BreakpointUtils;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.ExecutingToolCall;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Sets a 1C BSL line breakpoint via the Eclipse breakpoint framework.
 *
 * <p>Accepts a module path relative to the project's {@code src} folder
 * ({@code "CommonModules/MyModule/Module.bsl"}). The tool delegates to {@link BreakpointUtils}, which
 * tries the EDT BSL breakpoint class first and falls back to a marker-based
 * implementation if the class is not available on the runtime classpath.
 */
public class SetBreakpointTool implements IMcpTool
{
    private static final String CONDITION_APPLIED = "conditionApplied"; //$NON-NLS-1$
    private static final String HIT_COUNT_APPLIED = "hitCountApplied"; //$NON-NLS-1$

    public static final String NAME = "set_breakpoint"; //$NON-NLS-1$

    private static final long PROJECT_READY_TIMEOUT_SECONDS = 45;
    private static final long PROJECT_READY_POLL_MS = 250;

    /** Input/output key: legacy alias of the module identifier. */
    private static final String KEY_MODULE = "module"; //$NON-NLS-1$

    /** Input/output key: 1-based line number. */
    private static final String KEY_LINE_NUMBER = "lineNumber"; //$NON-NLS-1$

    private static final String KEY_CONDITION = "condition"; //$NON-NLS-1$
    private static final String KEY_HIT_COUNT = "hitCount"; //$NON-NLS-1$
    private static final String KEY_HIT_CONDITION = "hitCondition"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Pause BSL execution at a selected source line during debugging, optionally only " //$NON-NLS-1$
            + "while a condition holds or after a number of hits. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('set_breakpoint')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", "EDT project name", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MODULE_PATH,
                "Module path from src/, e.g. CommonModules/Foo/Module.bsl (required)") //$NON-NLS-1$
            .stringProperty(KEY_MODULE, "Deprecated alias of modulePath; pass modulePath instead") //$NON-NLS-1$
            .integerProperty(KEY_LINE_NUMBER, "1-based line number (required)", true) //$NON-NLS-1$
            .stringProperty(KEY_CONDITION,
                "BSL boolean expression evaluated at the line; omit or pass an empty string to clear it") //$NON-NLS-1$
            .integerProperty(KEY_HIT_COUNT,
                "Positive hit count; omit or pass 0 to clear it. EDT transmits hit counts only to " //$NON-NLS-1$
                    + "1C:Enterprise 8.3.24 or newer") //$NON-NLS-1$
            .enumProperty(KEY_HIT_CONDITION,
                "Hit-count comparison; requires a positive hitCount and defaults to EQUALS", //$NON-NLS-1$
                BreakpointUtils.getValidHitConditions())
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("breakpointId", "Eclipse marker id of the created breakpoint (-1 if none)") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.MODULE_PATH, "Module path as supplied") //$NON-NLS-1$
            .stringProperty(KEY_MODULE, "Legacy alias echo of the module identifier") //$NON-NLS-1$
            .stringProperty("resolvedFile", "Workspace-relative path of the resolved .bsl file") //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty(KEY_LINE_NUMBER, "1-based line number where the breakpoint was set") //$NON-NLS-1$
            .stringProperty("action", "Whether the breakpoint was created or updated") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(KEY_CONDITION, "Configured BSL condition; omitted when unset") //$NON-NLS-1$
            .integerProperty(KEY_HIT_COUNT, "Configured positive hit count; omitted when unset") //$NON-NLS-1$
            .stringProperty(KEY_HIT_CONDITION, "Configured hit-count comparison; omitted when hitCount is unset") //$NON-NLS-1$
            .booleanProperty(CONDITION_APPLIED, "Whether a requested condition was applied") //$NON-NLS-1$
            .booleanProperty(HIT_COUNT_APPLIED, "Whether a requested hit count was applied") //$NON-NLS-1$
            .stringProperty("configurationFallback", //$NON-NLS-1$
                "Marker attributes written because native EDT setter methods were absent") //$NON-NLS-1$
            .integerArrayProperty("breakpointIds", //$NON-NLS-1$
                "Marker ids of every breakpoint reconciled at this line; more than one means breakpointId alone is not all of them") //$NON-NLS-1$
            .integerProperty("reconciledBreakpoints", //$NON-NLS-1$
                "Present only when this line carried more than one registered BSL breakpoint; the " //$NON-NLS-1$
                    + "same settings were requested for every one of them, and a marker-only member " //$NON-NLS-1$
                    + "takes none of them") //$NON-NLS-1$
            .booleanProperty("degraded", //$NON-NLS-1$
                "True when ANY breakpoint at this line is marker-only - one created as the fallback, " //$NON-NLS-1$
                    + "or one already registered there, which an update does not turn native") //$NON-NLS-1$
            .stringProperty("warning", //$NON-NLS-1$
                "Present when degraded; it says whether the marker-only breakpoint was created here " //$NON-NLS-1$
                    + "or already registered, and how many of the reconciled ones are native") //$NON-NLS-1$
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
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        // modulePath is the canonical parameter; "module" is a legacy alias kept for
        // one release. Both resolve through the same BreakpointUtils resolver.
        String modulePath = JsonUtils.extractStringArgument(params, McpKeys.MODULE_PATH);
        String module = (modulePath != null && !modulePath.isEmpty())
            ? modulePath
            : JsonUtils.extractStringArgument(params, KEY_MODULE);
        int lineNumber = JsonUtils.extractIntArgument(params, KEY_LINE_NUMBER, -1);
        String condition = JsonUtils.extractStringArgument(params, KEY_CONDITION);
        int hitCount = JsonUtils.extractIntArgument(params, KEY_HIT_COUNT, 0);
        String hitCondition = JsonUtils.extractStringArgument(params, KEY_HIT_CONDITION);
        boolean conditionProvided = params.containsKey(KEY_CONDITION);
        boolean hitCountProvided = params.containsKey(KEY_HIT_COUNT);
        String effectiveCondition = condition == null || condition.isBlank() ? "" : condition; //$NON-NLS-1$

        // A value the parser could not read comes back as the DEFAULT, which here would mean
        // "clear the hit count" - so 'abc' or 1.5 would silently reconfigure an existing
        // breakpoint and be reported as success. MCP dispatch does not validate arguments against
        // the advertised schema, so the refusal has to happen here. The sentinel is outside the
        // range this parameter accepts, so it cannot collide with a real value.
        // A BLANK value is refused too, unlike the sibling 'condition': that one is a STRING whose
        // empty value legitimately means "no condition", while hitCount is an INTEGER, for which a
        // blank is not a value at all - and letting it through would clear a configured hit count
        // and answer success, the very behaviour this guard exists to stop. A JSON null stays
        // exempt: that is a field the caller left unset, not a value it got wrong.
        String rawHitCount = JsonUtils.extractStringArgument(params, KEY_HIT_COUNT);
        if (hitCountProvided && rawHitCount != null
            && JsonUtils.extractIntArgument(params, KEY_HIT_COUNT, Integer.MIN_VALUE)
                == Integer.MIN_VALUE)
        {
            return ToolResult.error("Invalid hitCount '" + rawHitCount //$NON-NLS-1$
                + "': it must be a whole number. Use a positive integer, or 0/omit hitCount " //$NON-NLS-1$
                + "to clear it.").toJson(); //$NON-NLS-1$
        }
        if (hitCount < 0)
        {
            return ToolResult.error("Invalid hitCount " + hitCount //$NON-NLS-1$
                + ": use a positive integer, or 0/omit hitCount to clear it.").toJson(); //$NON-NLS-1$
        }
        if (hitCondition != null && hitCount <= 0)
        {
            return ToolResult.error("hitCondition '" + hitCondition //$NON-NLS-1$
                + "' requires a positive hitCount; set hitCount above 0 or omit hitCondition.").toJson(); //$NON-NLS-1$
        }
        if (hitCondition != null && !BreakpointUtils.isValidHitCondition(hitCondition))
        {
            return ToolResult.error("Unknown hitCondition '" + hitCondition //$NON-NLS-1$
                + "'. Valid values are: " + String.join(", ", BreakpointUtils.getValidHitConditions()) //$NON-NLS-1$ //$NON-NLS-2$
                + ".").toJson(); //$NON-NLS-1$
        }
        String effectiveHitCondition = hitCondition == null ? "EQUALS" : hitCondition; //$NON-NLS-1$

        ResolvedTarget target = validateAndResolve(projectName, module, lineNumber);
        if (target.error != null)
        {
            return target.error;
        }

        // Filled as the loop below walks the duplicates, and read by the failure handler: an
        // UPDATE that dies halfway leaves the members it already reached carrying the new
        // settings, and nothing withdraws them. Their ids are the only handle the caller has.
        List<Long> alreadyChanged = new ArrayList<>();
        // Every reconciled marker id, read once while the loop holds them and used to render
        // the answer - so the response never depends on a marker read after the mutation.
        List<Long> reconciledIds = new ArrayList<>();
        try
        {
            IProject project = target.file.getProject();
            BooleanSupplier responseDelivered = ExecutingToolCall.capture();
            awaitBreakpointProject(project, responseDelivered);
            // ALL of them, not the first: an upgraded workspace can hold duplicates at one line,
            // because an earlier build created a new marker on every call. Configuring one and
            // leaving its twin unconditional would defeat the very condition just requested.
            List<IBreakpoint> existing = BreakpointUtils.findLineBreakpoints(target.file, lineNumber);
            requireActiveCall(project, responseDelivered);
            boolean created = existing.isEmpty();
            String action = created ? "created" : "updated"; //$NON-NLS-1$ //$NON-NLS-2$
            if (created)
            {
                Creation creation = createAtExecutableLine(target.file, lineNumber, responseDelivered,
                    line -> BreakpointUtils.editorBreakpointLine(target.file, line),
                    BreakpointUtils::createLineBreakpoint);
                if (creation.refusal() != null)
                {
                    return ToolResult.error(creation.refusal()).toJson();
                }
                existing = Collections.singletonList(creation.breakpoint());
            }
            IBreakpoint bp = existing.get(0);
            // Read once, before anything is configured: the withdrawal below needs this id
            // exactly when the marker has gone bad, so asking the marker for it at that moment
            // would leave the created breakpoint registered and half-configured.
            IMarker createdMarker = created ? bp.getMarker() : null;
            long createdId = createdMarker == null ? -1L : createdMarker.getId();
            // Captured while the loop walks, and rendered from afterwards: reading the markers
            // again to build the response happens AFTER every setter has succeeded, so a marker
            // that goes stale in between would report the whole call as failed for a change
            // that took effect - and invite a retry that mutates it a second time.
            long representativeId = -1L;
            try // NOSONAR configuring the duplicates needs over a dozen of this call's locals; a helper would exceed 7 parameters
            {
                // AGGREGATED across the duplicates, not "whichever came last": with a native
                // breakpoint beside a marker-only one, keeping the final result would report
                // the condition as applied - or as degraded - depending on registration order.
                // Applied only when EVERY duplicate applied it; the fallbacks are unioned.
                boolean appliedEverywhere = true;
                List<String> fallbacks = new ArrayList<>();
                for (IBreakpoint each : existing)
                {
                    // Recorded BEFORE the mutation, not after: a member that throws halfway
                    // through may already carry the new condition, and a list of "fully done"
                    // ids would hide exactly the one the caller must look at. Only on the
                    // update path - a breakpoint this call created is withdrawn on failure.
                    IMarker marker = created ? createdMarker : each.getMarker();
                    if (marker != null)
                    {
                        Long id = Long.valueOf(created ? createdId : marker.getId());
                        if (each == bp)
                        {
                            representativeId = id.longValue();
                        }
                        reconciledIds.add(id);
                        if (!created)
                        {
                            alreadyChanged.add(id);
                        }
                    }
                    // The marker READ ABOVE is handed over, not looked up again: a second lookup
                    // can throw before any setter runs, and this id is already recorded as one
                    // this call began changing - so the failure would name a breakpoint whose
                    // state was never touched.
                    BreakpointUtils.LineBreakpointConfiguration one =
                        BreakpointUtils.configureLineBreakpoint(each, marker, effectiveCondition,
                            hitCount, effectiveHitCondition);
                    appliedEverywhere = appliedEverywhere && one.isApplied();
                    for (String fallback : one.getMarkerFallbacks())
                    {
                        if (!fallbacks.contains(fallback))
                        {
                            fallbacks.add(fallback);
                        }
                    }
                    // A breakpoint reused at this line may have been switched OFF in EDT. Asking for
                    // a breakpoint means "stop here", so leaving it disabled would report success for
                    // one that never fires - and this tool has no 'enabled' parameter to fix that.
                    each.setEnabled(true);
                }
                BreakpointUtils.LineBreakpointConfiguration configuration =
                    aggregate(appliedEverywhere, fallbacks);
                return buildSuccessResult(existing, target.file, module, lineNumber, action,
                    effectiveCondition, hitCount, effectiveHitCondition, conditionProvided,
                    hitCountProvided, configuration,
                    created ? createdId : representativeId, reconciledIds);
            }
            catch (Exception configurationFailure)
            {
                // A breakpoint THIS call created and could not configure must not survive the
                // failure: it is already registered, so the next attempt would find it and report
                // 'updated' on the half-configured leftover of a call that said it failed.
                if (created)
                {
                    removeQuietly(bp, configurationFailure);
                }
                throw configurationFailure;
            }
        }
        catch (BreakpointProjectNotReady e)
        {
            return projectNotReadyResponse(e, Log::info);
        }
        catch (BreakpointRequestInterrupted e)
        {
            // Keep the interrupt that ended the wait; a request stopped because its response already went out
            // was never interrupted, so there is nothing to keep.
            if (e.interrupted)
            {
                Thread.currentThread().interrupt();
            }
            return ToolResult.error(e.getMessage()).toJson();
        }
        catch (Exception e)
        {
            Log.error("Failed to set breakpoint", e); //$NON-NLS-1$
            return ToolResult.error(failureMessage(e, alreadyChanged)).toJson();
        }
    }

    /**
     * Builds the failure message, naming the breakpoints this call had already begun changing.
     * <p>
     * A creation that fails is withdrawn, so there is nothing to name - unless the withdrawal
     * failed too, which arrives here as a SUPPRESSED throwable and is spelled out, because the
     * leftover is registered and invisible otherwise. An UPDATE cannot be undone that way at
     * all: every duplicate the loop reached before the failure keeps the new condition, hit
     * count and enabled state. Saying only "failed" would leave those invisible, and
     * coordinate-based inspection answers with one breakpoint of several.
     * </p>
     *
     * @param cause the underlying failure
     * @param alreadyChanged marker ids this call had begun changing; empty when nothing survived
     * @return the error message
     */
    static String failureMessage(Throwable cause, List<Long> alreadyChanged)
    {
        // The class name when there is no message: a raw NullPointerException would otherwise be
        // serialized as the literal "null", and ToolResult.error cannot substitute anything of
        // its own because the composed string is not null - the caller would be told nothing.
        StringBuilder message = new StringBuilder("Failed to set breakpoint: ") //$NON-NLS-1$
            .append(cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage())
            .append('.');
        if (!alreadyChanged.isEmpty())
        {
            // "Begun changing", not "changed": the failure can land before the first setter wrote
            // anything, or between the condition and the hit count. Naming a state this call did
            // not establish would be the same dishonesty as saying nothing.
            message.append(" This call had already begun changing breakpoint id(s) "); //$NON-NLS-1$
            for (int i = 0; i < alreadyChanged.size(); i++)
            {
                message.append(i == 0 ? "" : ", ").append(alreadyChanged.get(i)); //$NON-NLS-1$ //$NON-NLS-2$
            }
            message.append(" - each may carry part of the new settings and none of them was " //$NON-NLS-1$
                + "rolled back, so inspect them."); //$NON-NLS-1$
        }
        for (Throwable cleanupFailure : cause.getSuppressed())
        {
            // ONLY our own withdrawal failure, by type. A setter's exception can arrive carrying
            // suppressed throwables of its own - from its resource cleanup, say - and reading any
            // of them as a failed withdrawal would tell the caller a half-configured NEW
            // breakpoint may be registered after an update that created nothing at all.
            if (!(cleanupFailure instanceof WithdrawalFailed))
            {
                continue;
            }
            // The withdrawal is what makes "a creation that fails leaves nothing" true. When it
            // fails too, a half-configured breakpoint stays registered and the next call would
            // find it and answer 'updated' - so the caller has to be told, not just the log.
            message.append(" Withdrawing the breakpoint this call created ALSO failed (") //$NON-NLS-1$
                .append(cleanupFailure.getMessage() == null
                    ? cleanupFailure.getClass().getSimpleName()
                    : cleanupFailure.getMessage())
                .append("), so a half-configured breakpoint may still be registered at that line.");  //$NON-NLS-1$
        }
        return message.append(" Verify the breakpoint in EDT's Breakpoints view, then retry.") //$NON-NLS-1$
            .toString();
    }

    /**
     * Builds the degraded warning from what actually happened.
     * <p>
     * Worded by case rather than from the fallback that usually causes it: on the {@code updated}
     * path this call looked up no class and created nothing, and a line can carry a marker-only
     * breakpoint beside a fully native one. Announcing a failed creation there would be a false
     * diagnosis of a set that partly works.
     * </p>
     *
     * @param created whether this call created the breakpoint
     * @param markerOnly how many of the reconciled breakpoints are marker-only
     * @param total how many breakpoints were reconciled at this line
     * @param conditionProvided whether the caller asked for a condition
     * @param hitCountProvided whether the caller asked for a hit count
     * @return the warning text
     */
    static String degradedWarning(boolean created, int markerOnly, int total,
        boolean conditionProvided, boolean hitCountProvided)
    {
        boolean everyOne = markerOnly >= total;
        StringBuilder warning = new StringBuilder();
        if (created)
        {
            warning.append("EDT BSL breakpoint class not available \u2014 created a marker-only ") //$NON-NLS-1$
                .append("breakpoint that may NOT trigger debug suspend events. "); //$NON-NLS-1$
        }
        else if (everyOne)
        {
            warning.append("Every breakpoint already registered at this line is marker-only (no ") //$NON-NLS-1$
                .append("EDT BSL breakpoint class behind it) and may NOT trigger debug suspend ") //$NON-NLS-1$
                .append("events. "); //$NON-NLS-1$
        }
        else
        {
            warning.append(markerOnly).append(" of ").append(total) //$NON-NLS-1$
                .append(" breakpoints already registered at this line are marker-only and may ") //$NON-NLS-1$
                .append("NOT trigger debug suspend events; the rest are native. "); //$NON-NLS-1$
        }
        if (conditionProvided || hitCountProvided)
        {
            warning.append(notAppliedSentence(conditionProvided, hitCountProvided));
            // The aggregate flag is false for the mixed set too, so the prose has to say WHERE:
            // the native twin did take the condition, and "not applied" alone reads as nowhere.
            warning.append(everyOne ? ". " : " to the marker-only breakpoints. "); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return warning.append("Verify in EDT that the breakpoint appears in the Breakpoints view.") //$NON-NLS-1$
            .toString();
    }

    /** Which of the supplied settings were not applied: the condition, the hit count, or both. */
    private static String notAppliedSentence(boolean conditionProvided, boolean hitCountProvided)
    {
        if (conditionProvided && hitCountProvided)
        {
            return "The condition and hit count were NOT applied"; //$NON-NLS-1$
        }
        return conditionProvided
            ? "The condition was NOT applied" //$NON-NLS-1$
            : "The hit count was NOT applied"; //$NON-NLS-1$
    }

    /**
     * The aggregate configuration of a set of duplicates.
     * <p>
     * The union of marker fallbacks travels with BOTH answers. A mixed set - a marker-only
     * breakpoint beside a native one - aggregates to "not applied", and rebuilding that answer
     * with an empty list threw away what the native member had already written to marker
     * attributes: the caller was told the condition did not apply, and not told where it went.
     * </p>
     *
     * @param appliedEverywhere whether every duplicate took the settings natively
     * @param markerFallbacks the union of setters that fell back to marker attributes
     * @return the aggregate
     */
    static BreakpointUtils.LineBreakpointConfiguration aggregate(boolean appliedEverywhere,
        List<String> markerFallbacks)
    {
        return appliedEverywhere
            ? BreakpointUtils.LineBreakpointConfiguration.appliedWith(markerFallbacks)
            : BreakpointUtils.LineBreakpointConfiguration.notAppliedWith(markerFallbacks);
    }

    /**
     * Removes a breakpoint this call created after its configuration failed, without letting the
     * cleanup replace the failure that caused it.
     * <p>
     * The OBJECT, not its id: removing by id walks the whole breakpoint manager asking every
     * entry for its marker, and one unreadable entry - the very kind this branch exists for -
     * ended that walk before reaching the breakpoint to withdraw. The one to remove is already
     * in hand.
     * </p>
     *
     * @param created the breakpoint this call registered, or {@code null} when it registered none
     * @param failure the configuration failure being reported; cleanup trouble is attached to it
     */
    private static void removeQuietly(IBreakpoint created, Exception failure)
    {
        if (created == null)
        {
            return;
        }
        try
        {
            BreakpointUtils.removeBreakpoint(created);
        }
        catch (Exception cleanupFailure)
        {
            failure.addSuppressed(new WithdrawalFailed(cleanupFailure));
        }
    }

    /**
     * A withdrawal that failed, carried by TYPE rather than inferred from being suppressed.
     * <p>
     * The suppressed list is not ours: an EDT setter can attach throwables of its own, and
     * reading one of those as a failed withdrawal announced a leftover breakpoint that a
     * creation-free update never made.
     * </p>
     */
    static final class WithdrawalFailed extends Exception
    {
        private static final long serialVersionUID = 1L;

        WithdrawalFailed(Throwable cause)
        {
            super(cause.getMessage(), cause);
        }
    }

    /**
     * Validates the input arguments and resolves the target {@code .bsl} file —
     * the side-effect-free pre-flight extracted from {@link #execute}. Returns a
     * holder carrying either the resolved {@link IFile} or the exact error JSON the
     * inline guards produced (same value, same case); the caller re-checks
     * {@code error} and returns it unchanged, leaving the mutating
     * {@code createLineBreakpoint} call inline.
     *
     * @param projectName the EDT project (required for module-relative paths)
     * @param module the module identifier (already collapsed from modulePath/alias)
     * @param lineNumber the requested 1-based line
     * @return a {@link ResolvedTarget} with a non-null {@code file} on success,
     *         or a non-null {@code error} otherwise
     */
    private static ResolvedTarget validateAndResolve(String projectName, String module, int lineNumber)
    {
        if (module == null || module.isEmpty())
        {
            return ResolvedTarget.failed(ToolResult.error("modulePath is required").toJson()); //$NON-NLS-1$
        }
        if (lineNumber < 1)
        {
            return ResolvedTarget.failed(ToolResult.error("lineNumber must be >= 1").toJson()); //$NON-NLS-1$
        }

        String problem = BslModuleFiles.modulePathProblem(module, "modulePath"); //$NON-NLS-1$
        if (problem != null)
        {
            return ResolvedTarget.failed(ToolResult.error(problem).toJson());
        }
        if (projectName == null || projectName.isEmpty())
        {
            return ResolvedTarget.failed(ToolResult.error(
                "projectName is required: modulePath is relative to the project's src folder").toJson()); //$NON-NLS-1$
        }

        return resolveBreakpointFile(projectName, module);
    }

    private static ResolvedTarget resolveBreakpointFile(String projectName, String module)
    {
        IFile file;
        try
        {
            file = BreakpointUtils.resolveModuleFile(projectName, module);
        }
        catch (RuntimeException e)
        {
            Refusals.log("Failed to resolve breakpoint module", e); //$NON-NLS-1$
            return ResolvedTarget.failed(ToolResult.error(e.getMessage()).toJson());
        }
        if (file == null || !file.exists())
        {
            return ResolvedTarget.failed(ToolResult.error("Module file not found: " + module //$NON-NLS-1$
                + " in project " + projectName + ". Use list_modules to select a module.").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return ResolvedTarget.of(file);
    }

    /**
     * EDT resolves a line marker through the BM model of the module's own project.
     * The resource may already be visible while that project's context is still starting.
     * Wait before mutating the workspace so EDT can finish registering the model.
     */
    private static void awaitBreakpointProject(IProject project, BooleanSupplier responseDelivered)
        throws InterruptedException
    {
        awaitBreakpointProject(project, () -> {
            IWorkspaceOrchestrator workspace = EdtAccess.projects().getWorkspaceOrchestrator();
            return workspace != null && workspace.isStarted(project)
                && BmModelResolver.resolve(project).isAvailable();
        }, responseDelivered, TimeUnit.SECONDS.toNanos(PROJECT_READY_TIMEOUT_SECONDS));
    }

    static void awaitBreakpointProject(IProject project, BooleanSupplier ready,
        BooleanSupplier responseDelivered, long timeoutNanos)
        throws InterruptedException
    {
        long deadline = System.nanoTime() + timeoutNanos;
        boolean waiting = false;
        RuntimeException lastProbeFailure = null;
        while (project.isAccessible())
        {
            requireActiveCall(project, responseDelivered);
            boolean modelReady = false;
            try
            {
                modelReady = ready.getAsBoolean();
                lastProbeFailure = null;
            }
            catch (RuntimeException e)
            {
                // EDT can throw while the context is being initialized. Retry on the next poll.
                lastProbeFailure = e;
            }
            if (modelReady)
            {
                requireActiveCall(project, responseDelivered);
                return;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0)
            {
                break;
            }
            if (!waiting)
            {
                Log.info("Waiting for EDT breakpoint project: " + project.getName()); //$NON-NLS-1$
                waiting = true;
            }
            try
            {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(PROJECT_READY_POLL_MS)));
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new BreakpointRequestInterrupted(project.getName(), true);
            }
        }
        requireActiveCall(project, responseDelivered);
        throw new BreakpointProjectNotReady(project.getName(), lastProbeFailure);
    }

    static final class BreakpointProjectNotReady extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;

        BreakpointProjectNotReady(String projectName, Throwable cause)
        {
            super("EDT breakpoint project is not ready: " + projectName //$NON-NLS-1$
                + ". No breakpoint changed. Check list_projects and retry when the project is ready.", cause); //$NON-NLS-1$
        }
    }

    static String projectNotReadyResponse(BreakpointProjectNotReady refusal, Consumer<String> infoLog)
    {
        infoLog.accept(refusal.getMessage());
        return ToolResult.error(refusal.getMessage()).toJson();
    }

    private static final class BreakpointRequestInterrupted extends InterruptedException
    {
        private static final long serialVersionUID = 1L;

        /** Whether the thread was interrupted, as opposed to the call's response having already gone out. */
        final boolean interrupted;

        BreakpointRequestInterrupted(String projectName, boolean interrupted)
        {
            super("Breakpoint request interrupted for project " + projectName //$NON-NLS-1$
                + ". No breakpoint changed."); //$NON-NLS-1$
            this.interrupted = interrupted;
        }
    }

    /** A new breakpoint, or the refusal of its line; exactly one is set. */
    record Creation(IBreakpoint breakpoint, String refusal)
    {
    }

    /** Creates a line breakpoint; {@link BreakpointUtils#createLineBreakpoint} in production. */
    interface LineBreakpointFactory
    {
        IBreakpoint create(IFile file, int line) throws CoreException;
    }

    /**
     * Checks the line the way EDT's editor does, then - the check reads the model and may outlast the call -
     * confirms the call is still active before the marker is created.
     */
    static Creation createAtExecutableLine(IFile file, int line, BooleanSupplier responseDelivered,
        IntUnaryOperator placedLine, LineBreakpointFactory factory) throws Exception
    {
        String unreachable = BreakpointUtils.nonExecutableLineRefusal(line, placedLine.applyAsInt(line));
        if (unreachable != null)
        {
            return new Creation(null, unreachable);
        }
        requireActiveCall(file.getProject(), responseDelivered);
        return new Creation(factory.create(file, line), null);
    }

    private static void requireActiveCall(IProject project, BooleanSupplier responseDelivered)
        throws InterruptedException
    {
        boolean interrupted = Thread.currentThread().isInterrupted();
        if (interrupted || responseDelivered.getAsBoolean())
        {
            throw new BreakpointRequestInterrupted(project.getName(), interrupted);
        }
    }

    /**
     * Holder threading the validation/resolution early-return out of
     * {@link #validateAndResolve}: exactly one of {@code file} / {@code error} is
     * non-null. {@code error} carries the same error JSON (same case) the inline
     * guards returned.
     */
    private static final class ResolvedTarget
    {
        final IFile file;
        final String error;

        private ResolvedTarget(IFile file, String error)
        {
            this.file = file;
            this.error = error;
        }

        static ResolvedTarget of(IFile file)
        {
            return new ResolvedTarget(file, null);
        }

        static ResolvedTarget failed(String error)
        {
            return new ResolvedTarget(null, error);
        }
    }

    /**
     * Builds the success JSON for a created breakpoint, logging the outcome and
     * flagging the degraded (marker-only) case. Pure with respect to caller
     * state — reads only the supplied breakpoint/file/coordinates.
     *
     * @param bp the created breakpoint
     * @param file the resolved module file
     * @param module the module path/alias echoed back to the caller
     * @param lineNumber the breakpoint line
     * @return the success result JSON
     */
    private static String buildSuccessResult(List<IBreakpoint> reconciled, IFile file, String module,
        int lineNumber, String action, String condition, int hitCount, String hitCondition,
        boolean conditionProvided, boolean hitCountProvided,
        BreakpointUtils.LineBreakpointConfiguration configuration, long markerId,
        List<Long> reconciledIds)
    {
        // ANY of the reconciled breakpoints being marker-only degrades the answer: taking the
        // flag from the first one made the warning depend on registration order, so a native
        // breakpoint listed before a marker-only twin hid the degradation entirely.
        int markerOnly = 0;
        for (IBreakpoint each : reconciled)
        {
            markerOnly += each instanceof BreakpointUtils.MarkerOnlyBreakpoint ? 1 : 0;
        }
        boolean degraded = markerOnly > 0;
        Log.info("Breakpoint set: " + file.getFullPath() + ":" + lineNumber //$NON-NLS-1$ //$NON-NLS-2$
            + (degraded ? " (degraded — marker-only)" : "")); //$NON-NLS-1$ //$NON-NLS-2$
        ToolResult res = ToolResult.success()
            .put("breakpointId", markerId) //$NON-NLS-1$
            .put(McpKeys.MODULE_PATH, module)
            .put(KEY_MODULE, module)
            .put("resolvedFile", file.getFullPath().toString()) //$NON-NLS-1$
            .put(KEY_LINE_NUMBER, lineNumber)
            .put("action", action); //$NON-NLS-1$
        if (reconciled.size() > 1)
        {
            // Said out loud, because the caller could not have known: this line carried more than
            // one registered BSL breakpoint (an upgraded workspace from a build that created a new
            // one per call), and all of them were configured the same way.
            res.put("reconciledBreakpoints", reconciled.size()); //$NON-NLS-1$
            // Every reconciled marker, not just the first: an upgraded workspace can hold
            // legacy duplicates at one line, and removing the returned breakpointId alone
            // would leave the others live - coordinate-based removal takes one too. Taken from
            // what the mutation loop captured, so nothing here reads a marker again.
            res.put("breakpointIds", reconciledIds); //$NON-NLS-1$
        }
        if (configuration.isApplied())
        {
            if (conditionProvided)
            {
                if (!condition.isEmpty())
                {
                    res.put(KEY_CONDITION, condition);
                }
                res.put(CONDITION_APPLIED, true);
            }
            if (hitCountProvided)
            {
                if (hitCount > 0)
                {
                    res.put(KEY_HIT_COUNT, hitCount)
                        .put(KEY_HIT_CONDITION, hitCondition);
                }
                res.put(HIT_COUNT_APPLIED, true);
            }
        }
        // OUTSIDE the applied branch: a mixed set aggregates to "not applied", and the native
        // member may still have written marker attributes on the way. Reporting the fallback
        // only when everything applied hid what was actually done to the workspace.
        if (!configuration.getMarkerFallbacks().isEmpty())
        {
            res.put("configurationFallback", //$NON-NLS-1$
                "Native EDT breakpoint setter methods were absent; wrote marker attributes for: " //$NON-NLS-1$
                    + String.join(", ", configuration.getMarkerFallbacks())); //$NON-NLS-1$
        }
        if (degraded)
        {
            res.put("degraded", true); //$NON-NLS-1$
            if (conditionProvided)
            {
                res.put(CONDITION_APPLIED, false);
            }
            if (hitCountProvided)
            {
                res.put(HIT_COUNT_APPLIED, false);
            }
            res.put("warning", degradedWarning("created".equals(action), markerOnly, //$NON-NLS-1$ //$NON-NLS-2$
                reconciled.size(), conditionProvided, hitCountProvided));
        }
        return res.toJson();
    }
}
