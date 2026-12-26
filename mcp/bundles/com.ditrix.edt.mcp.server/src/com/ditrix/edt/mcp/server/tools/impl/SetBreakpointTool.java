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
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.ExecutingToolCall;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.ModuleAddressArguments;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Sets a 1C BSL line breakpoint via the Eclipse breakpoint framework.
 *
 * <p>The module is addressed by {@code fqn} + {@code moduleType} in {@code projectName}. The tool delegates to
 * {@link BreakpointUtils}, which tries the EDT BSL breakpoint class first and falls back to a marker-based
 * implementation if the class is not available on the runtime classpath.
 */
public class SetBreakpointTool implements IMcpTool
{
    private static final String CONDITION_APPLIED = "conditionApplied"; //$NON-NLS-1$
    private static final String HIT_COUNT_APPLIED = "hitCountApplied"; //$NON-NLS-1$

    public static final String NAME = "set_breakpoint"; //$NON-NLS-1$

    private static final long PROJECT_READY_TIMEOUT_SECONDS = 45;
    private static final long PROJECT_READY_POLL_MS = 250;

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
        return ModuleAddressSchema.addModule(JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name", true), true) //$NON-NLS-1$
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
        return ModuleAddressSchema.addAnswerFields(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded", true) //$NON-NLS-1$ //$NON-NLS-2$
            .integerProperty("breakpointId", "Eclipse marker id of the created breakpoint (-1 if none)")) //$NON-NLS-1$ //$NON-NLS-2$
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
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        int lineNumber = JsonUtils.extractIntArgument(params, KEY_LINE_NUMBER, -1);
        String condition = JsonUtils.extractStringArgument(params, KEY_CONDITION);
        int hitCount = JsonUtils.extractIntArgument(params, KEY_HIT_COUNT, 0);
        String hitCondition = JsonUtils.extractStringArgument(params, KEY_HIT_CONDITION);
        boolean conditionProvided = params.containsKey(KEY_CONDITION);
        boolean hitCountProvided = params.containsKey(KEY_HIT_COUNT);
        String effectiveCondition = effectiveCondition(condition);

        String hitCountError = hitCountError(params, hitCount, hitCondition);
        if (hitCountError != null)
        {
            return hitCountError;
        }
        String effectiveHitCondition = hitCondition == null ? "EQUALS" : hitCondition; //$NON-NLS-1$

        String invalid = validate(params, projectName, lineNumber);
        if (invalid != null)
        {
            return invalid;
        }
        return setBreakpoint(params, projectName, lineNumber, new Settings(effectiveCondition, hitCount,
            effectiveHitCondition, conditionProvided, hitCountProvided));
    }

    /**
     * Creates or reconciles the breakpoints at the validated line and answers the outcome.
     *
     * @param params the call's arguments, for the module address
     * @param projectName the project
     * @param lineNumber the requested line
     * @param settings the validated settings to configure
     * @return the JSON answer
     */
    private static String setBreakpoint(Map<String, String> params, String projectName, int lineNumber,
        Settings settings)
    {
        // Filled as the loop below walks the duplicates, and read by the failure handler: an
        // UPDATE that dies halfway leaves the members it already reached carrying the new
        // settings, and nothing withdraws them. Their ids are the only handle the caller has.
        List<Long> alreadyChanged = new ArrayList<>();
        // Every reconciled marker id, read once while the loop holds them and used to render
        // the answer - so the response never depends on a marker read after the mutation.
        List<Long> reconciledIds = new ArrayList<>();
        try
        {
            IProject project = ProjectContext.of(projectName).project();
            BooleanSupplier responseDelivered = ExecutingToolCall.capture();
            awaitBreakpointProject(project, responseDelivered);
            // Resolved once the project's model is up: the address is read from it.
            ResolvedTarget target = resolveBreakpointModule(params, projectName);
            if (target.error != null)
            {
                return target.error;
            }
            String outside = lineRangeError(target.file, lineNumber);
            if (outside != null) return outside;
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
            Reconciliation reconciliation = new Reconciliation(created, bp, reconciledIds, alreadyChanged);
            try // NOSONAR configuring the duplicates needs over a dozen of this call's locals; a helper would exceed 7 parameters
            {
                for (IBreakpoint each : existing)
                {
                    // Recorded BEFORE the mutation, not after: a member that throws halfway
                    // through may already carry the new condition, and a list of "fully done"
                    // ids would hide exactly the one the caller must look at. Only on the
                    // update path - a breakpoint this call created is withdrawn on failure.
                    IMarker marker = reconciliation.markerOf(each);
                    reconciliation.record(marker, each == bp);
                    // The marker READ ABOVE is handed over, not looked up again: a second lookup
                    // can throw before any setter runs, and this id is already recorded as one
                    // this call began changing - so the failure would name a breakpoint whose
                    // state was never touched.
                    reconciliation.add(BreakpointUtils.configureLineBreakpoint(each, marker, settings.condition(),
                        settings.hitCount(), settings.hitCondition()));
                    // A breakpoint reused at this line may have been switched OFF in EDT. Asking for
                    // a breakpoint means "stop here", so leaving it disabled would report success for
                    // one that never fires - and this tool has no 'enabled' parameter to fix that.
                    each.setEnabled(true);
                }
                return buildSuccessResult(existing, target, lineNumber, action, settings, reconciliation);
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
            return interruptedResponse(e);
        }
        catch (Exception e)
        {
            Log.error("Failed to set breakpoint", e); //$NON-NLS-1$
            return ToolResult.error(failureMessage(e, alreadyChanged)).toJson();
        }
    }

    /** The answer of a request that stopped waiting. */
    private static String interruptedResponse(BreakpointRequestInterrupted e)
    {
        // Keep the interrupt that ended the wait; a request stopped because its response already went out
        // was never interrupted, so there is nothing to keep.
        if (e.interrupted)
        {
            Thread.currentThread().interrupt();
        }
        return ToolResult.error(e.getMessage()).toJson();
    }

    /** The condition to configure: the caller's one, or empty when it is absent or blank. */
    private static String effectiveCondition(String condition)
    {
        return condition == null || condition.isBlank() ? "" : condition; //$NON-NLS-1$
    }

    /** The refusal of a hitCount or hitCondition argument, or {@code null} when both are usable. */
    private static String hitCountError(Map<String, String> params, int hitCount, String hitCondition)
    {
        boolean hitCountProvided = params.containsKey(KEY_HIT_COUNT);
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
        return null;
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
     * The checks made before waiting for the project's model: the line, the address's shape and kind (read off the
     * static metamodel), and the project the module is resolved in.
     *
     * @param params the tool's arguments
     * @param projectName the EDT project
     * @param lineNumber the requested 1-based line
     * @return the error JSON, or {@code null} when the call may go on to resolve the module
     */
    static String validate(Map<String, String> params, String projectName, int lineNumber)
    {
        if (lineNumber < 1)
        {
            return ToolResult.error("lineNumber must be >= 1").toJson(); //$NON-NLS-1$
        }
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required: the module is resolved in that project.").toJson(); //$NON-NLS-1$
        }
        try
        {
            BslModuleAddress.parse(JsonUtils.extractStringArgument(params, McpKeys.FQN),
                JsonUtils.extractStringArgument(params, McpKeys.MODULE_TYPE));
        }
        catch (IllegalArgumentException e)
        {
            String refusal = Refusals.messageOf(e);
            if (refusal == null)
            {
                throw e;
            }
            return ToolResult.error(refusal).toJson();
        }
        ProjectContext context = ProjectContext.of(projectName);
        return context.exists() ? null : ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
    }

    /** The module of {@code fqn} + {@code moduleType}; its file must exist and lie inside the project. */
    private static ResolvedTarget resolveBreakpointModule(Map<String, String> params, String projectName)
    {
        ModuleAddressArguments.Outcome outcome;
        try
        {
            outcome = ModuleAddressArguments.read(params, ProjectContext.of(projectName),
                ModuleAddressArguments.Need.EXISTING_FILE);
        }
        catch (RuntimeException e)
        {
            Refusals.log("Failed to resolve breakpoint module", e); //$NON-NLS-1$
            return ResolvedTarget.failed(ToolResult.error("Failed to resolve the module: " + e.getMessage()).toJson()); //$NON-NLS-1$
        }
        if (!outcome.ok())
        {
            return ResolvedTarget.failed(outcome.errorJson());
        }
        ModuleAddressArguments.Module module = outcome.module();
        return ResolvedTarget.of(module.file(), ModuleAddressAnswer.of(module.address()));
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

    /** The resolved module file and its answer, or the error JSON; exactly one side is set. */
    private static final class ResolvedTarget
    {
        final IFile file;
        final ModuleAddressAnswer answer;
        final String error;

        private ResolvedTarget(IFile file, ModuleAddressAnswer answer, String error)
        {
            this.file = file;
            this.answer = answer;
            this.error = error;
        }

        static ResolvedTarget of(IFile file, ModuleAddressAnswer answer)
        {
            return new ResolvedTarget(file, answer, null);
        }

        static ResolvedTarget failed(String error)
        {
            return new ResolvedTarget(null, null, error);
        }
    }

    /**
     * Builds the success JSON for a created breakpoint, logging the outcome and
     * flagging the degraded (marker-only) case. Pure with respect to caller
     * state — reads only the supplied breakpoint/file/coordinates.
     *
     * @param bp the created breakpoint
     * @param target the resolved module file and its address, answered as {@code fqn} + {@code moduleType}
     * @param lineNumber the breakpoint line
     * @param reconciliation what configuring the reconciled breakpoints captured
     * @return the success result JSON
     */
    private static String buildSuccessResult(List<IBreakpoint> reconciled, ResolvedTarget target, int lineNumber,
        String action, Settings settings, Reconciliation reconciliation)
    {
        BreakpointUtils.LineBreakpointConfiguration configuration = reconciliation.configuration();
        long markerId = reconciliation.markerId();
        IFile file = target.file;
        ModuleAddressAnswer module = target.answer;
        // ANY of the reconciled breakpoints being marker-only degrades the answer: taking the
        // flag from the first one made the warning depend on registration order, so a native
        // breakpoint listed before a marker-only twin hid the degradation entirely.
        int markerOnly = countMarkerOnly(reconciled);
        boolean degraded = markerOnly > 0;
        Log.info("Breakpoint set: " + file.getFullPath() + ":" + lineNumber //$NON-NLS-1$ //$NON-NLS-2$
            + (degraded ? " (degraded — marker-only)" : "")); //$NON-NLS-1$ //$NON-NLS-2$
        ToolResult res = ToolResult.success()
            .put("breakpointId", markerId); //$NON-NLS-1$
        module.toMap().forEach(res::put);
        res.put(KEY_LINE_NUMBER, lineNumber)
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
            res.put("breakpointIds", reconciliation.reconciledIds); //$NON-NLS-1$
        }
        if (configuration.isApplied())
        {
            putAppliedSettings(res, settings);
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
            putDegraded(res, settings, "created".equals(action), markerOnly, reconciled.size()); //$NON-NLS-1$
        }
        return res.toJson();
    }

    /** How many of the reconciled breakpoints are marker-only. */
    private static int countMarkerOnly(List<IBreakpoint> reconciled)
    {
        int markerOnly = 0;
        for (IBreakpoint each : reconciled)
        {
            markerOnly += each instanceof BreakpointUtils.MarkerOnlyBreakpoint ? 1 : 0;
        }
        return markerOnly;
    }

    /** Puts the requested settings that every reconciled breakpoint applied. */
    private static void putAppliedSettings(ToolResult res, Settings settings)
    {
        if (settings.conditionProvided())
        {
            if (!settings.condition().isEmpty())
            {
                res.put(KEY_CONDITION, settings.condition());
            }
            res.put(CONDITION_APPLIED, true);
        }
        if (settings.hitCountProvided())
        {
            if (settings.hitCount() > 0)
            {
                res.put(KEY_HIT_COUNT, settings.hitCount())
                    .put(KEY_HIT_CONDITION, settings.hitCondition());
            }
            res.put(HIT_COUNT_APPLIED, true);
        }
    }

    /** Marks the answer degraded: the requested settings as not applied, and the warning. */
    private static void putDegraded(ToolResult res, Settings settings, boolean created, int markerOnly, int total)
    {
        res.put("degraded", true); //$NON-NLS-1$
        if (settings.conditionProvided())
        {
            res.put(CONDITION_APPLIED, false);
        }
        if (settings.hitCountProvided())
        {
            res.put(HIT_COUNT_APPLIED, false);
        }
        res.put("warning", degradedWarning(created, markerOnly, //$NON-NLS-1$
            total, settings.conditionProvided(), settings.hitCountProvided()));
    }

    /** The validated settings a call configures. */
    private record Settings(String condition, int hitCount, String hitCondition, boolean conditionProvided,
        boolean hitCountProvided)
    {
    }

    /**
     * What the configuration loop records per reconciled breakpoint: the marker ids and the
     * aggregated configuration outcome.
     */
    private static final class Reconciliation
    {
        private final boolean created;
        private final IMarker createdMarker;
        private final long createdId;
        private final List<Long> reconciledIds;
        private final List<Long> alreadyChanged;
        // Captured while the loop walks, and rendered from afterwards: reading the markers
        // again to build the response happens AFTER every setter has succeeded, so a marker
        // that goes stale in between would report the whole call as failed for a change
        // that took effect - and invite a retry that mutates it a second time.
        private long representativeId = -1L;
        // AGGREGATED across the duplicates, not "whichever came last": with a native
        // breakpoint beside a marker-only one, keeping the final result would report
        // the condition as applied - or as degraded - depending on registration order.
        // Applied only when EVERY duplicate applied it; the fallbacks are unioned.
        private boolean appliedEverywhere = true;
        private final List<String> fallbacks = new ArrayList<>();

        Reconciliation(boolean created, IBreakpoint bp, List<Long> reconciledIds, List<Long> alreadyChanged)
        {
            this.created = created;
            this.createdMarker = created ? bp.getMarker() : null;
            this.createdId = createdMarker == null ? -1L : createdMarker.getId();
            this.reconciledIds = reconciledIds;
            this.alreadyChanged = alreadyChanged;
        }

        /** The marker of a reconciled breakpoint: the one read at creation, or its own. */
        IMarker markerOf(IBreakpoint each)
        {
            return created ? createdMarker : each.getMarker();
        }

        /** Records a marker's id as reconciled and, on the update path, as one this call began changing. */
        void record(IMarker marker, boolean representative)
        {
            if (marker != null)
            {
                Long id = Long.valueOf(created ? createdId : marker.getId());
                if (representative)
                {
                    representativeId = id.longValue();
                }
                reconciledIds.add(id);
                if (!created)
                {
                    alreadyChanged.add(id);
                }
            }
        }

        /** Aggregates one breakpoint's configuration outcome. */
        void add(BreakpointUtils.LineBreakpointConfiguration one)
        {
            appliedEverywhere = appliedEverywhere && one.isApplied();
            for (String fallback : one.getMarkerFallbacks())
            {
                if (!fallbacks.contains(fallback))
                {
                    fallbacks.add(fallback);
                }
            }
        }

        /** The configuration aggregated across every reconciled breakpoint. */
        BreakpointUtils.LineBreakpointConfiguration configuration()
        {
            return aggregate(appliedEverywhere, fallbacks);
        }

        /** The id the answer reports: the created breakpoint's, or the representative one's. */
        long markerId()
        {
            return created ? createdId : representativeId;
        }
    }

    /** Check the saved source before creating a marker or updating an obsolete one. */
    static String lineRangeError(IFile file, int line)
    {
        int count;
        try
        {
            count = BslModuleText.readFileLines(file).size();
        }
        catch (Exception e)
        {
            return ToolResult.error("Cannot check lineNumber " + line + " in " + ModuleAddressAnswer.ofFile(file).label()
                + ". Refresh the module and check read_module_source before retrying.").toJson();
        }
        if (line <= count) return null;
        return ToolResult.error("lineNumber " + line + " is past the end of " + ModuleAddressAnswer.ofFile(file).label()
            + " (totalLines: " + count + "). Choose an executable line with read_module_source. No breakpoint changed.")
            .toJson();
    }
}
