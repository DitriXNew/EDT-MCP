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
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Edit;
import com.ditrix.edt.mcp.server.tools.move.MoveOperation.Request;
import com.ditrix.edt.mcp.server.tools.move.MoveWrites.Change;
import com.ditrix.edt.mcp.server.tools.move.MoveWrites.Saved;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;

/** One request's detached edit plan. No EDT AST, document or source text survives in the preview registry. */
final class MovePlan
{
    static final int MAX_ROWS = 50_000;
    private static final long MAX_SAVED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_MODULES = 300;
    private static final int MAX_BLOCKERS = 50;
    private final Request request;
    final MoveScope scope;
    final MoveInventory inventory;
    private final List<Part> parts = new ArrayList<>();
    private final List<Map<String, Object>> calls = new ArrayList<>();
    private final List<Map<String, Object>> text = new ArrayList<>();
    private final List<String> blockers = new ArrayList<>();
    private long retained;
    private boolean complete = true;
    private int blocked;
    private List<Change> checked;

    record Part(Saved before, int first, List<Edit> edits) { }
    record Revision(String hash, Map<String, String> modules) { }

    MovePlan(Request request, MoveScope scope, MoveInventory inventory)
    {
        this.request = request;
        this.scope = scope;
        this.inventory = inventory;
        scope.blockers().forEach(this::block);
    }

    static MovePlan scan(Request request, MoveScope scope, BooleanSupplier expired)
    {
        MoveInventory inventory = MoveInventory.capture(scope.projects(), expired);
        MovePlan plan = new MovePlan(request, scope, inventory);
        MoveCalls analyzer = new MoveCalls(scope, request.methods(), request.callersOnly());
        for (IFile file : inventory.candidates(scope, request.methods(), expired, plan::withoutSource))
        {
            if (expired.getAsBoolean())
            {
                plan.incomplete("Search is incomplete at " + MoveInventory.label(file) + ". Retry the preview.");
                break;
            }
            boolean source = file.equals(scope.source());
            boolean target = file.equals(scope.target());
            try
            {
                Saved before = source || target ? MoveWrites.readTarget(file) : MoveWrites.read(file);
                plan.include(before, analyzer.analyze(file, before.text(), source, target, expired), source || target);
            }
            catch (Exception failure)
            {
                String reason = Refusals.messageOf(failure);
                plan.incomplete(MoveInventory.label(file) + " - " + (reason == null
                    ? "Unable to verify the saved module. Refresh it and retry." : reason));
                break;
            }
        }
        if (plan.complete)
        {
            plan.checkEdits();
        }
        return plan;
    }

    void withoutSource(IFile file)
    {
        Map<String, Object> row = address(file);
        row.put("reason", "This module is supplied without source text. Its calls cannot be read or changed.");
        text.add(row);
    }

    void include(Saved before, MoveCalls.Result analysis, boolean endpoint)
    {
        IFile file = before.file();
        complete &= analysis.complete();
        if (calls.size() + text.size() + scope.metadata().size()
            + analysis.edits().size() + analysis.notes().size() > MAX_ROWS)
        {
            throw Refusals.state("More than " + MAX_ROWS + " preview rows. Split methodNames into smaller batches.");
        }
        if (endpoint || !analysis.edits().isEmpty())
        {
            retained += before.size();
            if (retained > MAX_SAVED_BYTES || parts.size() >= MAX_MODULES)
            {
                throw Refusals.state("A move can retain up to 64 MiB in " + MAX_MODULES
                    + " modules. Split methodNames into smaller batches.");
            }
            parts.add(new Part(before, calls.size(), analysis.edits()));
        }
        for (Edit edit : analysis.edits())
        {
            Map<String, Object> row = address(file);
            row.put("index", calls.size());
            row.put("line", edit.line());
            row.put("method", edit.method());
            row.put("oldText", edit.oldText());
            row.put("newText", edit.newText());
            row.put("skippable", !edit.mandatory());
            calls.add(row);
        }
        for (var note : analysis.notes())
        {
            if (note.blocking())
            {
                block(MoveInventory.label(file) + " line " + note.line() + " " + note.method() + " - " + note.reason());
            }
            else
            {
                Map<String, Object> row = address(file);
                row.put("line", note.line());
                row.put("method", note.method());
                row.put("reason", note.reason());
                text.add(row);
            }
        }
    }

    private static Map<String, Object> address(IFile file)
    {
        var address = ModuleAddressAnswer.ofFile(file).toMap();
        address.put(McpKeys.PROJECT_NAME, file.getProject().getName());
        return address;
    }

    void incomplete(String reason)
    {
        complete = false;
        block(reason);
    }

    private void block(String reason)
    {
        blocked++;
        if (blockers.size() < MAX_BLOCKERS) blockers.add(reason);
    }

    boolean canConfirm()
    {
        return complete && blockers.isEmpty();
    }

    String refusal()
    {
        return blockers.isEmpty() ? "The call search was incomplete. Refresh and retry." : String.join("\n", blockers);
    }

    void checkEdits()
    {
        try
        {
            List<Change> proposed = changes(Set.of());
            checkEditors(proposed);
            int receiptSize = GsonProvider.toJson(List.of(projects(), scope.skippedProjects())).length();
            for (Change change : proposed)
            {
                IFile file = change.before().file();
                String reason = MoveWrites.refusal(change);
                if (reason != null) block(MoveInventory.label(file) + " - " + reason);
                receiptSize += GsonProvider.toJson(address(file)).length() + 145;
            }
            if (receiptSize > OutputSizeGuard.MAX_CONTENT_CHARS * 2 / 3)
            {
                block("The write report would exceed one response. Split the method list.");
            }
            if (canConfirm()) checked = proposed;
        }
        catch (RuntimeException refusal)
        {
            if (!(refusal instanceof Refusals.Marker)) throw refusal;
            block(refusal.getMessage());
        }
    }

    /** The editors {@link MoveWrites#refusal} misses. Waits for the UI thread, so it is asked before any rule is taken. */
    private void checkEditors(List<Change> proposed)
    {
        try
        {
            for (IFile file : SavedModuleSource.changedInWorkbench(proposed.stream().map(change -> change.before().file())
                .filter(file -> !SavedModuleSource.dirtyForWrite(file)).toList()))
            {
                block(MoveInventory.label(file) + " - " + MoveWriteAccess.UNSAVED);
            }
        }
        catch (RuntimeException | LinkageError failure)
        {
            block(SavedModuleSource.EDITORS_UNVERIFIED + ", and preview again.");
        }
    }

    /** Indices refer to the unfiltered preview. Rewrite before extracting so moved dependencies travel too. */
    List<Change> changes(Set<Integer> disabled)
    {
        if (checked != null && disabled.isEmpty()) return checked;
        if (disabled.size() > 1000)
        {
            throw Refusals.argument("disableIndices accepts at most 1000 entries. Split the move into batches.");
        }
        for (int index : disabled)
        {
            if (index < 0 || index >= calls.size())
            {
                throw Refusals.argument("Unknown disableIndices entry " + index + ". Review all preview pages.");
            }
        }
        List<Change> changes = new ArrayList<>();
        for (Part part : parts)
        {
            changes.add(new Change(part.before(),
                MoveTransfer.rewrite(part.before().text(), part.edits(), part.first(), disabled)));
        }
        Change source = changes.get(0);
        Change target = changes.get(1);
        var pair = MoveTransfer.transfer(source.after(), target.after(), request.methods(), request.callersOnly());
        changes.set(0, new Change(source.before(), pair.source()));
        changes.set(1, new Change(target.before(), pair.target()));
        return List.copyOf(changes);
    }

    List<String> projects()
    {
        return scope.projects().stream().map(IProject::getName).toList();
    }

    /** Bind exact file bytes, model identity, the selected projects, intent, order and all edit coordinates.
     * Page controls and the optional call exclusions must not renumber the preview. */
    Revision revision()
    {
        Map<String, String> files = new LinkedHashMap<>();
        List<Object> edits = new ArrayList<>();
        for (Part part : parts)
        {
            String name = MoveInventory.label(part.before().file());
            String digest = part.before().byteHash();
            files.put(name, digest);
            edits.add(List.of(part.before().file().getFullPath().toString(), digest, part.edits()));
        }
        String hash = ContentHash.of(GsonProvider.toJson(List.of(scope.identity(), projects(), scope.skippedProjects(),
            scope.fromName(), scope.toName(), request.methods(), request.callersOnly(), request.extensions(),
            edits, text, scope.metadata(), complete, blockers)));
        return new Revision(hash, Map.copyOf(files));
    }

    String preview(Revision revision)
    {
        int total = calls.size() + text.size() + scope.metadata().size();
        int start = Math.min(request.offset(), total);
        int limit = Math.min(request.limit(), total - start);
        // Keep the entire wire response valid JSON, including long project and module names.
        while (true)
        {
            int end = start + limit;
            ToolResult preview = ToolResult.success().put("status", "preview").put("complete", complete)
                .put("canConfirm", canConfirm()).put("methodNames", request.methods())
                .put("projects", projects()).put("skippedProjects", scope.skippedProjects())
                .put("blockers", blockers).put("totalBlockers", blocked)
                .put("total", total).put("totalCalls", calls.size()).put("totalText", text.size())
                .put("totalMetadata", scope.metadata().size())
                .put("calls", slice(calls, start, end))
                .put("textOnly", slice(text, start - calls.size(), end - calls.size()))
                .put("metadata", slice(scope.metadata(), start - calls.size() - text.size(),
                    end - calls.size() - text.size()));
            if (canConfirm()) preview.put("contentHash", revision.hash());
            if (end < total) preview.put("nextOffset", end);
            String json = preview.toJson();
            if (json.length() <= OutputSizeGuard.MAX_CONTENT_CHARS - 2048) return json;
            if (limit <= 1) throw Refusals.state("The preview is too large. Split methodNames into smaller batches.");
            limit /= 2;
        }
    }

    private static <T> List<T> slice(List<T> rows, int start, int end)
    {
        return start >= rows.size() || end <= 0 ? List.of()
            : rows.subList(Math.max(0, start), Math.min(rows.size(), end));
    }

    String receipt(MoveWrites.Result result)
    {
        List<Map<String, Object>> modules = new ArrayList<>();
        for (var report : result.modules())
        {
            var row = address(report.file());
            row.put("status", report.status());
            row.put("contentHash", report.contentHash());
            row.put("detail", report.detail());
            modules.add(row);
        }
        ToolResult answer = result.error() == null ? ToolResult.success().put("status", "applied")
            : result.mutationCommitted() ? ToolResult.errorAfterMutation(result.error())
            : result.mutationOutcomeUnknown() ? ToolResult.errorWithUnknownMutationOutcome(result.error())
            : ToolResult.error(result.error());
        return answer.put("modules", modules).put("projects", projects()).put("skippedProjects", scope.skippedProjects())
            .put("disabledIndices", request.disabled().stream().sorted().toList()).put("totalText", text.size())
            .put("totalMetadata", scope.metadata().size()).put("totalCalls", calls.size())
            .put(McpKeys.MESSAGE, result.error() == null
                ? "Check get_project_errors and the manual review locations in the preview."
                : "Inspect the module report and saved files before retrying.").toJson();
    }
}
