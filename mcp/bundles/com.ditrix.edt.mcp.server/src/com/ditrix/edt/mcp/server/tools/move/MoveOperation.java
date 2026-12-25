/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.move.MovePlan.Revision;
import com.ditrix.edt.mcp.server.tools.move.MoveWrites.Change;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.BackgroundJobAdmission.ProjectUse;
import com.ditrix.edt.mcp.server.utils.BslIndexBuild;
import com.ditrix.edt.mcp.server.utils.ConsentOperationBudget;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectLifecycle;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SkippedChecks;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/** The same bounded job builds the plan for both phases. Only a confirmed, verified job can commit. */
public final class MoveOperation
{
    private static final String TOOL = "move_methods";
    private static final long SEARCH_MS = OperationJob.DEFAULT_BUDGET_MS;
    private static final long WRITE_MS = 90_000L;
    private static final long MARGIN_MS = 10_000L;
    private static final int MAX_PREVIEWS = 32;
    private final Map<String, Revision> previews = new LinkedHashMap<>();

    public record Request(String project, String from, String to, List<String> methods, boolean callersOnly,
        boolean extensions, boolean confirm, String expected, Set<Integer> disabled, int offset, int limit)
    {
        public Request
        {
            methods = List.copyOf(methods);
            disabled = Set.copyOf(disabled);
        }

        MoveScope resolve()
        {
            return MoveScope.resolve(project, from, to, methods, extensions);
        }
    }

    public String start(Request request, int waitSeconds)
    {
        long budget = MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS + SEARCH_MS + MARGIN_MS
            + ConsentOperationBudget.maximumWaitAfterPreflightMs(request.confirm() ? WRITE_MS : 0,
                request.confirm(), HostKind.current());
        var call = new OperationJob.Call(TOOL, request.confirm() ? "the method move" : "the method move preview",
            request.confirm() ? "Read the affected modules and check get_project_errors." : null, budget,
            OperationJob.Hold.project(request.confirm() ? ProjectUse.REWRITE : ProjectUse.EXCLUSIVE, request.project()),
            Map.of(McpKeys.PROJECT_NAME, request.project()));
        return OperationJob.run(BackgroundJobs.shared(), call, waitSeconds, steps -> {
            WriteStartGate gate = WriteStartGate.of(() -> steps.cancelled() || steps.remainingMillis() <= MARGIN_MS,
                () -> steps.commit("Writing the verified module plan"), budget - MARGIN_MS);
            try
            {
                return execute(request, steps, gate);
            }
            catch (RuntimeException failure)
            {
                if (gate.entered() || !(failure instanceof Refusals.Marker)) throw failure;
                return ToolResult.error(failure.getMessage()).put("complete", false).put("canConfirm", false).toJson();
            }
        });
    }

    private String execute(Request request, OperationJob.Steps progress, WriteStartGate gate)
    {
        if (!ProjectContext.of(request.project()).exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(request.project())).toJson();
        }
        String refusal = ProjectLifecycle.writeRefusalOrNull(request.project(), TOOL);
        if (refusal != null) return ToolResult.error(refusal).toJson();
        var cascade = BslIndexBuild.cascadeCall();
        try
        {
            String settle = BslIndexBuild.beforeCascade(MetadataCascadeBudget.SETTLE_WAIT_MS,
                BslIndexBuild::bringUpToDate, left -> ProjectStateChecker.settleBeforeCascadeOrError(
                    request.project(), left, TOOL, "Nothing was written."), "the method move", "Nothing was written.");
            if (settle != null) return incomplete(request, settle);
            MoveScope scope;
            try
            {
                scope = request.resolve();
            }
            catch (IllegalStateException unavailable)
            {
                if (!(unavailable instanceof Refusals.Marker)) throw unavailable;
                return incomplete(request, unavailable.getMessage());
            }
            SkippedChecks checks = SkippedChecks.in(scope.projects());
            if (checks.any()) return incomplete(request, checks.referencesNote());
            progress.reached("Checking saved BSL and resolving calls");
            long reserve = MARGIN_MS + ConsentOperationBudget.maximumWaitAfterPreflightMs(
                request.confirm() ? WRITE_MS : 0, request.confirm(), HostKind.current());
            BooleanSupplier expired = () -> progress.cancelled() || progress.remainingMillis() <= reserve;
            MovePlan plan = MovePlan.scan(request, scope, expired);
            if (expired.getAsBoolean())
            {
                plan.incomplete("Search budget exhausted. Split methodNames and preview again.");
            }
            else if (plan.canConfirm())
            {
                String stale = plan.inventory.recheck(expired);
                if (stale != null) plan.incomplete(stale);
            }
            return finish(request, plan, gate, preview -> DestructiveConsentGate.getInstance()
                .requireConsent(TOOL, preview), Request::resolve);
        }
        finally
        {
            cascade.creatorHold().run();
        }
    }

    private static String incomplete(Request request, String reason)
    {
        if (request.confirm()) return ToolResult.error(reason).put("complete", false).put("canConfirm", false).toJson();
        return ToolResult.success().put("status", "preview").put("complete", false).put("canConfirm", false)
            .put("blockers", List.of(reason)).put("methodNames", request.methods()).toJson();
    }

    String finish(Request request, MovePlan plan, WriteStartGate gate,
        Function<ConsentPreview, ConsentDecision> consent, Function<Request, MoveScope> resolve)
    {
        Revision current = plan.revision();
        if (request.expected() != null && !request.expected().equals(current.hash()))
        {
            return stale(request.expected(), current, plan.canConfirm() ? null : plan.refusal());
        }
        if (!request.confirm())
        {
            String page = plan.preview(current);
            if (plan.canConfirm()) remember(current);
            return page;
        }
        if (!plan.canConfirm() || request.expected() == null)
        {
            return ToolResult.error(plan.refusal()).put("canConfirm", false).toJson();
        }
        List<Change> changes = plan.changes(request.disabled());
        var monitor = gate.monitor();
        if (monitor.isCanceled()) return incomplete(request, "The move expired. Preview again.");
        List<String> names = changes.stream().filter(Change::changed)
            .map(change -> MoveInventory.label(change.before().file())).toList();
        if (!names.isEmpty())
        {
            String title = request.callersOnly() ? "Rewrite BSL callers" : "Move methods and rewrite BSL callers";
            String summary = plan.scope.fromName() + " to " + plan.scope.toName() + " in "
                + String.join(", ", plan.projects()) + ". Methods: " + String.join(", ", request.methods())
                + ". Skipped calls: " + request.disabled().size() + ".";
            ConsentDecision decision = consent.apply(ConsentPreview.withUnloggableNames(title, summary, names.size(),
                names.stream().limit(10).toList()));
            if (decision != ConsentDecision.ALLOW)
            {
                return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, TOOL)).toJson();
            }
        }
        if (monitor.isCanceled())
        {
            return incomplete(request, "The move expired before saving. Preview again.");
        }
        // The disk walk takes seconds on a large configuration: do it before the rule stops every other writer.
        String changed = plan.inventory.recheck(monitor::isCanceled);
        if (changed != null)
        {
            return plan.receipt(new MoveWrites.Result(changed + " Nothing was written.", false, List.of()));
        }
        long checkedAt = System.nanoTime();
        var result = MoveWrites.apply(changes, gate, plan.scope, () -> resolve.apply(request),
            () -> plan.inventory.recheckUnderRule(checkedAt, monitor::isCanceled));
        return plan.receipt(result);
    }

    // Only digests and addresses, used exclusively to name stale files. A cache hit never authorizes a write.
    synchronized void remember(Revision revision)
    {
        previews.remove(revision.hash());
        previews.put(revision.hash(), revision);
        if (previews.size() > MAX_PREVIEWS) previews.remove(previews.keySet().iterator().next());
    }

    private synchronized String stale(String expected, Revision current, String refusal)
    {
        Revision old = previews.get(expected);
        List<String> changed = new ArrayList<>();
        if (old != null)
        {
            Set<String> names = new TreeSet<>(old.modules().keySet());
            names.addAll(current.modules().keySet());
            for (String name : names)
            {
                if (!Objects.equals(old.modules().get(name), current.modules().get(name))) changed.add(name);
            }
        }
        String detail = changed.isEmpty() ? "The plan or its scope changed."
            : "Changed modules: " + String.join(", ", changed.stream().limit(10).toList())
                + (changed.size() > 10 ? " and " + (changed.size() - 10) + " more." : ".");
        if (refusal != null) detail += " " + refusal;
        return ToolResult.error("Stale expectedHash. " + detail + " Nothing was written. Preview move_methods again.")
            .put("changedModules", changed).toJson();
    }
}
