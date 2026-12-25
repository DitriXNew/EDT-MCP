/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Edit;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Note;
import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Result;
import com.ditrix.edt.mcp.server.tools.move.MoveOperation.Request;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.SearchFixtureProject;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class MovePlanTest
{
    private static final String METHOD = "Procedure SendOrder() Export\nOld.SendOrder();\nEndProcedure\n";
    private static final String REMAINING = "Procedure Stay()\nSendOrder();\nEndProcedure\n";
    private static final String TARGET = "Procedure Run()\nOld.SendOrder();\nEndProcedure\n";
    private static final String CALLER = "Old.SendOrder();";
    private static final List<String> METHODS = List.of("SendOrder");
    private SearchFixtureProject fixture;
    private MoveScope scope;
    private IFile caller;

    @Before
    public void setUp() throws Exception
    {
        fixture = SearchFixtureProject.create();
        var source = fixture.file("src/CommonModules/Old/Module.bsl", METHOD + REMAINING);
        var target = fixture.file("src/CommonModules/Next/Module.bsl", TARGET);
        caller = fixture.file("src/Documents/Orders/ManagerModule.bsl", CALLER.repeat(101) + "\n// Old.SendOrder");
        scope = new MoveScope(source, target, "Old", "Next", List.of(fixture.project()), List.of("Extra"),
            List.of("ScheduledJob.Send.methodName"), List.of(), "identity");
    }

    @After
    public void close() throws Exception
    {
        if (fixture != null) fixture.close();
    }

    private Request request(int offset, String hash)
    {
        return new Request(fixture.name(), "CommonModule.Old", "CommonModule.Next", METHODS,
            false, false, hash != null, hash, Set.of(), offset, 50);
    }

    private static Edit rename(int at, int line, boolean mandatory)
    {
        return new Edit(at, at + 3, "Next", "SendOrder", line, "Old.SendOrder", "Next.SendOrder", mandatory);
    }

    private MovePlan plan(Request request) throws Exception
    {
        MovePlan plan = new MovePlan(request, scope, MoveInventory.capture(scope.projects(), () -> false));
        plan.include(MoveWrites.read(scope.source()), new Result(List.of(rename(METHOD.indexOf("Old."), 2, true),
            new Edit(METHOD.length() + REMAINING.indexOf("SendOrder"), METHOD.length() + REMAINING.indexOf("SendOrder"),
                "Next.", "SendOrder", 5, "SendOrder", "Next.SendOrder", false)), List.of(), true), true);
        plan.include(MoveWrites.read(scope.target()), new Result(List.of(rename(TARGET.indexOf("Old."), 2, false)),
            List.of(), true), true);
        List<Edit> edits = new ArrayList<>();
        for (int i = 0; i < 101; i++) edits.add(rename(i * CALLER.length(), 1, false));
        plan.include(MoveWrites.read(caller), new Result(edits,
            List.of(new Note(2, "SendOrder", "Comment", false)), true), false);
        return plan;
    }

    private static JsonObject page(MovePlan plan)
    {
        return JsonParser.parseString(plan.preview(plan.revision())).getAsJsonObject();
    }

    @Test
    public void allPagesShareOneRevisionAndAddressEveryCallAndManualLocationExactlyOnce() throws Exception
    {
        String hash = null;
        int offset = 0;
        int index = 0;
        while (true)
        {
            var page = page(plan(request(offset, null)));
            assertTrue(page.get("complete").getAsBoolean());
            assertEquals(106, page.get("total").getAsInt());
            assertEquals(104, page.get("totalCalls").getAsInt());
            if (hash == null) hash = page.get("contentHash").getAsString();
            assertEquals(hash, page.get("contentHash").getAsString());
            for (var call : page.getAsJsonArray("calls"))
            {
                var row = call.getAsJsonObject();
                assertEquals(index++, row.get("index").getAsInt());
                if (index >= 4) assertEquals("Document.Orders", row.get("fqn").getAsString());
                assertEquals("Next.SendOrder", row.get("newText").getAsString());
            }
            if (!page.has("nextOffset"))
            {
                assertEquals("ScheduledJob.Send.methodName", page.getAsJsonArray("metadata").get(0).getAsString());
                assertEquals(2, page.getAsJsonArray("textOnly").get(0).getAsJsonObject().get("line").getAsInt());
                break;
            }
            assertEquals(offset + 50, page.get("nextOffset").getAsInt());
            offset += 50;
        }
        assertEquals(104, index);
    }

    @Test
    public void movingRewritesTheCopyAndTheOldAndNewOwnersInOneCoordinateSystem() throws Exception
    {
        var plan = plan(request(0, null));
        var changes = plan.changes(Set.of(3));
        assertEquals(REMAINING.replace("SendOrder();", "Next.SendOrder();"), changes.get(0).after());
        assertEquals((METHOD + "\n" + TARGET).replace("Old.", "Next."), changes.get(1).after());
        assertEquals(CALLER + "Next.SendOrder();".repeat(100) + "\n// Old.SendOrder", changes.get(2).after());
        assertThrows(IllegalArgumentException.class, () -> plan.changes(Set.of(0)));
        assertThrows(IllegalArgumentException.class, () -> plan.changes(Set.of(104)));
    }

    @Test
    public void staleAndCancelledConfirmCannotAskOrWriteAndConsentDenialCannotWrite() throws Exception
    {
        MoveOperation operation = new MoveOperation();
        var preview = plan(request(0, null));
        var old = preview.revision();
        operation.remember(old);
        Request confirm = request(0, old.hash());
        var gate = WriteStartGate.of(() -> false, () -> { fail("unexpected write"); return false; }, 1);
        String denied = operation.finish(confirm, plan(confirm), gate, consent -> {
            assertEquals(3, consent.getTotalCount());
            assertFalse(consent.areNamesLoggable());
            return ConsentDecision.REJECT;
        }, ignored -> { throw new AssertionError(); });
        assertFalse(JsonParser.parseString(denied).getAsJsonObject().get("success").getAsBoolean());
        var stopped = WriteStartGate.of(() -> true, () -> true, 1);
        String cancelled = operation.finish(confirm, plan(confirm), stopped, ignored -> { throw new AssertionError(); },
            ignored -> { throw new AssertionError(); });
        assertTrue(cancelled.contains("expired"));
        // BOM change alone invalidates the plan despite an identical read_module_source token.
        byte[] replacement = ("\uFEFF" + MoveWrites.read(caller).text()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        caller.setContents(new java.io.ByteArrayInputStream(replacement), false, false, null);
        var fresh = plan(confirm);
        assertNotEquals(old.hash(), fresh.revision().hash());
        String stale = operation.finish(confirm, fresh, gate, ignored -> { throw new AssertionError(); },
            ignored -> { throw new AssertionError(); });
        var result = JsonParser.parseString(stale).getAsJsonObject();
        assertEquals(1, result.getAsJsonArray("changedModules").size());
        assertTrue(result.get("error").getAsString().contains("Document.Orders"));
        assertEquals(METHOD + REMAINING, MoveWrites.read(scope.source()).text());
        assertEquals(TARGET, MoveWrites.read(scope.target()).text());
    }

    @Test
    public void prefilterSelectsWholeIdentifiersAndFinalInventorySeesNewCallers() throws Exception
    {
        fixture.file("src/Documents/Other/ObjectModule.bsl", "Old.SendOrderExtra();");
        var inventory = MoveInventory.capture(scope.projects(), () -> false);
        assertEquals(List.of(scope.source(), scope.target(), caller),
            inventory.candidates(scope, List.of("SENDORDER"), () -> false));
        fixture.file("src/Documents/More/ObjectModule.bsl", "OLD.SENDORDER();");
        assertTrue(inventory.recheck(() -> false).contains("Document.More"));
        assertThrows(IllegalStateException.class, () -> MoveInventory.capture(scope.projects(), () -> true));
    }

    @Test
    public void unverifiedPlanNeverOffersAConfirmationToken() throws Exception
    {
        var plan = plan(request(0, null));
        plan.incomplete("Incomplete test traversal");
        var preview = page(plan);
        assertFalse(preview.get("canConfirm").getAsBoolean());
        assertFalse(preview.get("complete").getAsBoolean());
        assertFalse(preview.has("contentHash"));
        assertEquals("Incomplete test traversal", preview.getAsJsonArray("blockers").get(0).getAsString());
    }
}
