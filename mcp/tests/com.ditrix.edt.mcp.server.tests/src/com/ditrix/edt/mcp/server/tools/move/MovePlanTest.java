/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.FileInfoMatcherDescription;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceFilterDescription;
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
import com.ditrix.edt.mcp.server.utils.git.ModuleEditors;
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

    /** A clone Xtext's dirty-state manager forgot blocks the move like any other unsaved editor (#1684). */
    @Test
    public void anUnsavedCloneOrASilentWorkbenchBlocksTheMove() throws Exception
    {
        try (var editors = ModuleEditors.install())
        {
            editors.changedInWorkbench(caller.getFullPath().toString(), "// unsaved\n");
            var held = plan(request(0, null));
            held.checkEdits();
            assertFalse(held.canConfirm());
            assertTrue(held.refusal(), held.refusal().contains(MoveInventory.label(caller)
                + " - The module has unsaved editor changes. Save it and preview again."));
            editors.workbenchFails(new IllegalStateException("TIMED_OUT"));
            var unknown = plan(request(0, null));
            unknown.checkEdits();
            assertFalse(unknown.canConfirm());
            assertTrue(unknown.refusal(), unknown.refusal().contains("EDT did not answer in time whether an open editor "
                + "has unsaved changes. Retry once its window responds, and preview again."));
        }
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
            inventory.candidates(scope, List.of("SENDORDER"), () -> false, file -> fail("unexpected " + file)));
        fixture.file("src/Documents/More/ObjectModule.bsl", "OLD.SENDORDER();");
        assertTrue(inventory.recheck(() -> false).contains("Document.More"));
        assertThrows(IllegalStateException.class, () -> MoveInventory.capture(scope.projects(), () -> true));
    }

    private static void write(IFile file, String text) throws Exception
    {
        file.setContents(new java.io.ByteArrayInputStream(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            false, false, null);
    }

    /** The later timestamp keeps the check independent of the clock's resolution. */
    private static void editOutsideEdt(IFile file)
    {
        var path = file.getLocation().toFile().toPath();
        try
        {
            java.nio.file.Files.writeString(path, "Old.SendOrder(); // edited");
            java.nio.file.Files.setLastModifiedTime(path,
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 10_000));
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** One edit per case: the two checks must agree on everything EDT itself changed. */
    @Test
    public void underTheRuleTheResourceTreeAloneShowsEveryEditMadeInEdt() throws Exception
    {
        IFile unrelated = fixture.file("src/Documents/Other/ObjectModule.bsl", "Run();");
        IFile form = fixture.file("src/Documents/Other/Forms/Item/Form.form", "<form/>");
        IFile owner = fixture.file("src/Documents/Other/Other.mdo", "<mdo/>");
        IFile template = fixture.file("src/Documents/Other/Templates/Print/Template.txt", "text");
        assertNoProblem(inventory());

        var before = inventory();
        write(template, "changed");
        assertNoProblem(before);

        before = inventory();
        write(unrelated, "Old.SendOrder();");
        assertProblem(before, "Document.Other");

        before = inventory();
        fixture.file("src/Documents/More/ObjectModule.bsl", "Old.SendOrder();");
        assertProblem(before, "New module");

        before = inventory();
        unrelated.delete(true, null);
        assertProblem(before, "Document.Other");

        for (IFile metadata : List.of(form, owner))
        {
            before = inventory();
            write(metadata, "<changed/>");
            assertProblem(before, "form or metadata object changed");
            before = inventory();
            metadata.delete(true, null);
            assertProblem(before, "form or metadata object changed");
        }
        before = inventory();
        fixture.file("src/Documents/More/More.mdo", "<mdo/>");
        assertProblem(before, "form or metadata object changed");
    }

    private MoveInventory inventory()
    {
        return MoveInventory.capture(scope.projects(), () -> false);
    }

    private static void assertNoProblem(MoveInventory before)
    {
        assertNull(before.recheck(() -> false));
        assertNull(before.recheckUnderRule(System.nanoTime(), () -> false));
    }

    private static void assertProblem(MoveInventory before, String reason)
    {
        for (String problem : List.of(before.recheck(() -> false),
            before.recheckUnderRule(System.nanoTime(), () -> false)))
        {
            assertTrue(problem, problem.contains(reason));
        }
    }

    @Test
    public void aDiskCheckThatIsNoLongerFreshIsRepeatedUnderTheRule() throws Exception
    {
        var before = inventory();
        editOutsideEdt(caller);
        assertTrue(before.recheck(() -> false).contains("src/Documents/Orders "));
        long stale = System.nanoTime() - MoveInventory.FRESH_NANOS - 1;
        assertTrue(before.recheckUnderRule(stale, () -> false).contains("src/Documents/Orders "));
        assertTrue(before.recheckUnderRule(System.nanoTime(), () -> true).contains("interrupted"));
    }

    @Test
    public void anEditMadeOutsideEdtDuringConsentStopsTheWriteBeforeTheRule() throws Exception
    {
        IFile unrelated = fixture.file("src/Documents/Other/ObjectModule.bsl", "Run();");
        MoveOperation operation = new MoveOperation();
        Request confirm = request(0, plan(request(0, null)).revision().hash());
        var gate = WriteStartGate.of(() -> false, () -> { fail("unexpected write"); return false; }, 1);
        String answer = operation.finish(confirm, plan(confirm), gate, consent -> {
            editOutsideEdt(unrelated);
            return ConsentDecision.ALLOW;
        }, ignored -> { throw new AssertionError("the rule was taken"); });
        var error = JsonParser.parseString(answer).getAsJsonObject().get("error").getAsString();
        assertTrue(error, error.contains("src/Documents/Other ") && error.contains("Nothing was written"));
        assertEquals(METHOD + REMAINING, MoveWrites.read(scope.source()).text());
    }

    private java.nio.file.Path createOutsideEdt(String path)
    {
        try
        {
            var file = fixture.project().getLocation().toFile().toPath().resolve(path);
            java.nio.file.Files.createDirectories(file.getParent());
            return java.nio.file.Files.writeString(file, "Old.SendOrder();");
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static void deleteOutsideEdt(java.nio.file.Path path)
    {
        try
        {
            java.nio.file.Files.delete(path);
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * EDT has no resource for these files yet, so only a listing of the disk can find them. The rule is held as in the
     * write, which also keeps Eclipse from refreshing the project in the background between two assertions.
     */
    @Test(timeout = 60_000)
    public void aFileCreatedOutsideEdtIsFoundByEveryDiskCheckIncludingThePreview() throws Exception
    {
        var workspace = fixture.project().getWorkspace();
        workspace.run(monitor -> checkFilesCreatedOutsideEdt(), workspace.getRoot(), 0, null);
    }

    private void checkFilesCreatedOutsideEdt() throws org.eclipse.core.runtime.CoreException
    {
        fixture.file("src/Documents/Orders/Forms/Item/Form.form", "<form/>");
        var before = inventory();
        assertNoProblem(before);
        for (String path : List.of("src/Documents/Orders/ObjectModule.bsl", "src/Documents/Orders/Orders.mdo",
            "src/Documents/Orders/Forms/Item/Other.form", "src/Documents/Orders/Forms/Item/MODULE.BSL",
            "src/Documents/Fresh/ObjectModule.bsl", "src/CommonModules/Fresh/Ext/Module.bsl",
            "src/Documents/Orders/Notes.txt"))
        {
            var file = createOutsideEdt(path);
            long stale = System.nanoTime() - MoveInventory.FRESH_NANOS - 1;
            for (String problem : java.util.Arrays.asList(before.recheck(() -> false),
                before.recheckUnderRule(stale, () -> false)))
            {
                assertTrue(path + ": " + problem, problem != null && problem.contains("not in EDT yet"));
            }
            var refusal = assertThrows(path, IllegalStateException.class, this::inventory);
            assertTrue(refusal.getMessage(), refusal.getMessage().contains("not in EDT yet"));
            deleteOutsideEdt(file);
            if (path.contains("Fresh"))
            {
                // An empty folder is refused as well: what it will hold is not known.
                assertTrue(before.recheck(() -> false).contains("not in EDT yet"));
                for (var folder = file.getParent(); folder.toString().contains("Fresh"); folder = folder.getParent())
                {
                    deleteOutsideEdt(folder);
                }
            }
            assertNoProblem(before);
        }
    }

    /** The tree still shows a file there, so no walk of the tree would ever enter the folder. */
    @Test(timeout = 60_000)
    public void aKnownFileReplacedByAFolderOutsideEdtIsFound() throws Exception
    {
        for (String path : List.of("src/Payload", "src/Documents/Payload", "src/Documents/Orders/Payload"))
        {
            fixture.file(path, "text");
        }
        var workspace = fixture.project().getWorkspace();
        workspace.run(monitor -> {
            var before = inventory();
            var root = fixture.project().getLocation().toFile().toPath();
            for (String path : List.of("src/Payload", "src/Documents/Payload", "src/Documents/Orders/Payload"))
            {
                assertNoProblem(before);
                deleteOutsideEdt(root.resolve(path));
                var module = createOutsideEdt(path + "/Module.bsl");
                String problem = before.recheck(() -> false);
                assertTrue(path + ": " + problem, problem != null && problem.contains("not in EDT yet"));
                assertThrows(path, IllegalStateException.class, this::inventory);
                deleteOutsideEdt(module);
                deleteOutsideEdt(module.getParent());
                fixture.project().getFile(path).delete(true, null);
            }
        }, workspace.getRoot(), 0, null);
    }

    /** Refreshing never brings a filtered file into EDT, so naming it would send the caller in circles. */
    @Test(timeout = 60_000)
    public void aFileTheProjectFiltersOutIsNeverReportedAsUnread() throws Exception
    {
        var project = fixture.project();
        project.createFilter(IResourceFilterDescription.EXCLUDE_ALL | IResourceFilterDescription.FILES
            | IResourceFilterDescription.INHERITABLE, new FileInfoMatcherDescription(
                "org.eclipse.core.resources.regexFilterMatcher", "Filtered\\.bsl"), 0, null);
        createOutsideEdt("src/Documents/Orders/Filtered.bsl");
        project.refreshLocal(IResource.DEPTH_INFINITE, null);
        assertFalse(project.getFile("src/Documents/Orders/Filtered.bsl").exists());
        project.getWorkspace().run(monitor -> {
            var before = inventory();
            assertNoProblem(before);
            createOutsideEdt("src/Documents/Orders/Notes.txt");
            String problem = before.recheck(() -> false);
            assertTrue(problem, problem.contains("not in EDT yet") && !problem.contains("Filtered"));
            project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
            assertNoProblem(before);
        }, project.getWorkspace().getRoot(), 0, null);
    }

    @Test
    public void aCallerCreatedOutsideEdtDuringConsentStopsTheWriteBeforeTheRule() throws Exception
    {
        MoveOperation operation = new MoveOperation();
        Request confirm = request(0, plan(request(0, null)).revision().hash());
        var gate = WriteStartGate.of(() -> false, () -> { fail("unexpected write"); return false; }, 1);
        String answer = operation.finish(confirm, plan(confirm), gate, consent -> {
            createOutsideEdt("src/Documents/Fresh/ObjectModule.bsl");
            return ConsentDecision.ALLOW;
        }, ignored -> { throw new AssertionError("no check saw the new caller"); });
        var error = JsonParser.parseString(answer).getAsJsonObject().get("error").getAsString();
        assertTrue(error, error.contains("src/Documents ") && error.contains("Nothing was written"));
        assertEquals(METHOD + REMAINING, MoveWrites.read(scope.source()).text());
    }

    /** One such module must not stop every move in the configuration, and must not go unmentioned either. */
    @Test
    public void aModuleSuppliedWithoutSourceTextIsListedAndOtherUnreadableBytesStopTheScan() throws Exception
    {
        IFile closed = fixture.file("src/CommonModules/Closed/Module.bsl", "");
        closed.setContents(new java.io.ByteArrayInputStream(new byte[] { -1, -1, -1, 0x7F, 0, 2 }), false, false, null);
        List<IFile> listed = new ArrayList<>();
        assertEquals(List.of(scope.source(), scope.target(), caller),
            inventory().candidates(scope, METHODS, () -> false, listed::add));
        assertEquals(List.of(closed), listed);
        var plan = plan(request(0, null));
        plan.withoutSource(closed);
        var page = page(plan);
        assertTrue(page.get("canConfirm").getAsBoolean());
        assertEquals(2, page.get("totalText").getAsInt());

        closed.setContents(new java.io.ByteArrayInputStream(new byte[] { -1, -1, -1, 0x20 }), false, false, null);
        var refusal = assertThrows(IllegalStateException.class,
            () -> inventory().candidates(scope, METHODS, () -> false, listed::add));
        assertTrue(refusal.getMessage(), refusal.getMessage().contains("CommonModule.Closed"));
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
