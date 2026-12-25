// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.move;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.core.model.EditingMode;
import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.tools.move.MoveWrites.Change;
import com.ditrix.edt.mcp.server.tools.move.MoveWrites.Report;
import com.ditrix.edt.mcp.server.tools.move.MoveWrites.Saved;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.PublicationAdmission;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.SearchFixtureProject;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WriteStartGate;

/** Real workspace files and rules, with the project-specific metadata check and write failure injected. */
public class MoveWritesTest
{
    @Rule public final TemporaryFolder outside = new TemporaryFolder();

    private static final String ORIGINAL = "\uFEFF// untouched\r\nСтарый.Метод();\n// last";
    private static final String AFTER = "// untouched\r\nНовый.Метод();\n// last";
    private SearchFixtureProject fixture;
    private IFile first;
    private IFile second;
    private IFile empty;
    private WriteStartGate gate;

    @Before
    public void open() throws Exception
    {
        fixture = SearchFixtureProject.create();
        first = fixture.file("src/CommonModules/Старый/Module.bsl", ORIGINAL);
        second = fixture.file("src/Catalogs/Goods/ManagerModule.bsl", "Old.Call();\n");
        fixture.file("src/CommonModules/New/New.mdo", "");
        empty = fixture.project().getFile("src/CommonModules/New/Module.bsl");
        gate = WriteStartGate.of(() -> false, () -> true, 1);
    }

    @After
    public void close() throws CoreException
    {
        if (fixture != null)
        {
            fixture.close();
        }
    }

    private static byte[] raw(IFile file) throws Exception
    {
        return Files.readAllBytes(file.getLocation().toFile().toPath());
    }

    private static void replace(IFile file, String text) throws CoreException
    {
        file.setContents(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), IResource.KEEP_HISTORY, null);
    }

    private static Change edit(IFile file, String text) throws Exception
    {
        return new Change(MoveWrites.readTarget(file), text);
    }

    private MoveScope scope(String identity)
    {
        return new MoveScope(first, empty, "Старый", "New", List.of(fixture.project()), List.of(),
            List.of(), List.of(), identity);
    }

    @Test
    public void baseSwitchAndMoveExcludeEachOtherAndFreshMetadataIsRequiredUnderTheRule() throws Exception
    {
        var admission = PublicationAdmission.shared();
        var projects = List.of(fixture.name());
        var expected = scope("preview");
        try (var changing = admission.reserve(projects, "test switch"))
        {
            assertTrue(changing.acquired());
            var blocked = MoveWrites.apply(List.of(edit(first, AFTER)), gate, expected, () -> expected, () -> null);
            assertTrue(blocked.error(), blocked.error().contains("test switch"));
            assertFalse(gate.entered());
        }
        Saved before = MoveWrites.read(first);
        var unchanged = List.of(new Change(before, before.text()));
        var stale = MoveWrites.apply(unchanged, gate, expected, () -> {
            assertTrue(Job.getJobManager().currentRule().contains(first.getWorkspace().getRoot()));
            try (var attempted = admission.reserve(projects, "another switch"))
            {
                assertFalse(attempted.acquired());
                assertEquals("move_methods", attempted.publishing());
            }
            return scope("changed compilation contexts");
        }, () -> null);
        assertEquals("The project scope or metadata changed. Nothing was written. Preview again.", stale.error());
        assertNull(admission.publishingFor(projects));
        assertFalse(gate.entered());
        assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), raw(first));
        var control = MoveWrites.apply(unchanged, gate, expected, () -> expected, () -> null);
        assertNull(control.error());
        assertEquals(List.of(new Report(first, "unchanged", before.hash(), null)), control.modules());
        assertNull(admission.publishingFor(projects));
    }

    @Test
    public void theWorkspaceRuleCannotAuthorizeAnUnselectedProject() throws Exception
    {
        try (var foreign = SearchFixtureProject.create())
        {
            var file = foreign.file("src/CommonModules/Other/Module.bsl", "other project");
            var expected = scope("preview");
            var result = MoveWrites.apply(List.of(edit(first, AFTER), edit(file, "replacement")),
                gate, expected, () -> expected, () -> null);
            assertEquals("A module is outside the previewed projects. Preview again.", result.error());
            assertFalse(gate.entered());
            assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), raw(first));
            assertArrayEquals("other project".getBytes(StandardCharsets.UTF_8), raw(file));
        }
    }

    @Test
    public void preflightAndWritesShareOneRuleAndVerifyRawBytesAndReadTokens() throws Exception
    {
        Saved before = MoveWrites.read(first);
        assertEquals(1, before.skipped());
        assertEquals(ORIGINAL.substring(1), before.text());
        assertEquals(raw(first).length, before.size());
        var changes = List.of(new Change(before, AFTER), edit(second, "Old.Call();\n"), edit(empty, "Пример();"));
        List<String> journal = new ArrayList<>();
        var result = MoveWrites.apply(changes, gate, () -> {
            assertTrue(Job.getJobManager().currentRule().contains(first.getWorkspace().getRoot()));
            assertFalse(gate.entered());
            journal.add("stamp");
            return null;
        }, change -> {
            assertFalse(gate.entered());
            journal.add("check");
            return null;
        }, (saved, bytes) -> {
            assertTrue(gate.entered());
            assertTrue(Job.getJobManager().currentRule().contains(first.getWorkspace().getRoot()));
            journal.add("write");
            MoveWrites.write(saved, bytes);
        });
        assertNull(result.error());
        assertTrue(result.mutationCommitted());
        assertEquals(List.of("check", "check", "check", "stamp", "write", "write"), journal);
        assertArrayEquals(("\uFEFF" + AFTER).getBytes(StandardCharsets.UTF_8), raw(first));
        assertArrayEquals("Old.Call();\n".getBytes(StandardCharsets.UTF_8), raw(second));
        assertArrayEquals("\uFEFFПример();".getBytes(StandardCharsets.UTF_8), raw(empty));
        assertEquals(List.of(new Report(first, "changed", ContentHash.of(AFTER), null),
            new Report(second, "unchanged", ContentHash.of("Old.Call();\n"), null),
            new Report(empty, "changed", ContentHash.of("Пример();"), null)), result.modules());
    }

    @Test
    public void everyStaleCallerIsNamedEvenWhenOnlyBomAndLineEndingsDiffer() throws Exception
    {
        var changes = List.of(edit(empty, "planned"), edit(first, AFTER), edit(second, "New.Call();\n"));
        replace(first, ORIGINAL.substring(1));
        replace(second, "Old.Call();\r\n");
        // Both normal read tokens still match. Neither raw snapshot can be overwritten.
        for (Change change : changes.subList(1, 3))
        {
            var current = MoveWrites.read(change.before().file());
            assertEquals(change.before().hash(), current.hash());
            assertFalse(change.before().byteHash().equals(current.byteHash()));
        }
        var result = MoveWrites.apply(changes, gate, () -> null, item -> null, MoveWrites::write);
        assertFalse(result.mutationCommitted());
        assertFalse(gate.entered());
        assertTrue(result.error(), result.error().contains("CommonModule.Старый"));
        assertTrue(result.error(), result.error().contains("Catalog.Goods"));
        assertEquals(List.of("unchanged", "failed", "failed"), result.modules().stream().map(Report::status).toList());
        assertFalse(empty.exists());
        assertArrayEquals(ORIGINAL.substring(1).getBytes(StandardCharsets.UTF_8), raw(first));
        assertArrayEquals("Old.Call();\r\n".getBytes(StandardCharsets.UTF_8), raw(second));
    }

    @Test
    public void aVendorLockOnTheLastModuleStopsEarlierEditsAndTheUnlockedControlCanWrite() throws Exception
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName("Test");
        var owner = MdClassFactory.eINSTANCE.createCommonModule();
        owner.setName("New");
        config.getCommonModules().add(owner);
        var scope = MetadataScope.ofConfiguration(config);
        var support = mock(IModelEditingSupport.class);
        var changes = List.of(edit(first, AFTER), edit(empty, "Procedure P()\nEndProcedure\n"));
        VendorSupportGuard.setServiceForTests(() -> support);
        try
        {
            for (boolean allowed : List.of(false, true))
            {
                when(support.canEdit(owner, EditingMode.DIRECT)).thenReturn(allowed);
                var result = MoveWrites.apply(changes, gate, () -> null,
                    change -> empty.equals(change.before().file()) ? MoveWriteAccess.inRead(empty, scope) : null,
                    MoveWrites::write);
                assertEquals(allowed, gate.entered());
                assertEquals(allowed, result.mutationCommitted());
                assertEquals(allowed, empty.exists());
                if (allowed)
                {
                    assertNull(result.error());
                    assertEquals(AFTER, MoveWrites.read(first).text());
                }
                else
                {
                    assertTrue(result.error(), result.error().contains("CommonModule.New"));
                    assertTrue(result.modules().get(1).detail().contains("under vendor support"));
                    assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), raw(first));
                }
            }
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    @Test
    public void aNewCallerOrARejectedCommitHandshakeCannotStartAWrite() throws Exception
    {
        var changes = List.of(edit(first, AFTER));
        var stale = MoveWrites.apply(changes, gate, () -> "another caller", edit -> null, MoveWrites::write);
        assertEquals("another caller", stale.error());
        assertFalse(gate.entered());
        var calls = new AtomicInteger();
        var closed = WriteStartGate.of(() -> false, () -> { calls.incrementAndGet(); return false; }, 1);
        var result = MoveWrites.apply(changes, closed, () -> null, edit -> null, MoveWrites::write);
        assertEquals(1, calls.get());
        assertFalse(result.mutationCommitted());
        assertFalse(closed.entered());
        assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), raw(first));
    }

    @Test
    public void evenAFailureAfterSavingCompensatesEveryWriteAndRemovesTheNewTarget() throws Exception
    {
        var changes = List.of(edit(first, AFTER), edit(empty, "created"), edit(second, "New.Call();\n"));
        byte[] oldFirst = raw(first);
        byte[] oldSecond = raw(second);
        var calls = new AtomicInteger();
        var result = MoveWrites.apply(changes, gate, () -> null, change -> null, (saved, bytes) -> {
            MoveWrites.write(saved, bytes);
            if (calls.incrementAndGet() == 3)
            {
                throw new IllegalStateException("private file content");
            }
        });
        assertEquals(3, calls.get());
        assertTrue(result.error(), result.error().contains("No edits remain"));
        assertFalse(result.toString().contains("private file content"));
        assertFalse(result.mutationCommitted());
        assertFalse(result.mutationOutcomeUnknown());
        assertArrayEquals(oldFirst, raw(first));
        assertArrayEquals(oldSecond, raw(second));
        assertFalse(empty.exists());
        assertTrue(Files.notExists(empty.getLocation().toFile().toPath()));
        assertEquals(List.of("unchanged", "unchanged", "failed"),
            result.modules().stream().map(Report::status).toList());
        assertEquals(changes.get(0).before().hash(), result.modules().get(0).contentHash());
        assertNull(result.modules().get(1).contentHash());
        assertEquals(changes.get(2).before().hash(), result.modules().get(2).contentHash());
    }

    @Test
    public void finalReadbackDetectsAnEarlierForeignSaveAndRollbackLeavesItAlone() throws Exception
    {
        var changes = List.of(edit(first, AFTER), edit(second, "New.Call();\n"));
        byte[] oldSecond = raw(second);
        var result = MoveWrites.apply(changes, gate, () -> null, change -> null, (saved, bytes) -> {
            MoveWrites.write(saved, bytes);
            if (saved.file().equals(second))
            {
                replace(first, "foreign save");
            }
        });
        assertFalse(result.mutationCommitted());
        assertTrue(result.mutationOutcomeUnknown());
        assertTrue(result.error(), result.error().contains("could not be restored"));
        assertEquals("failed", result.modules().get(0).status());
        assertEquals(ContentHash.of("foreign save"), result.modules().get(0).contentHash());
        assertEquals("unchanged", result.modules().get(1).status());
        assertArrayEquals("foreign save".getBytes(StandardCharsets.UTF_8), raw(first));
        assertArrayEquals(oldSecond, raw(second));
    }

    @Test
    public void aFailedCreateDoesNotDeleteSomebodyElsesIdenticalFile() throws Exception
    {
        var result = MoveWrites.apply(List.of(edit(first, AFTER), edit(empty, "new")), gate, () -> null,
            change -> null, (saved, bytes) -> {
                if (!saved.exists())
                {
                    empty.create(new ByteArrayInputStream(bytes), false, null);
                }
                MoveWrites.write(saved, bytes);
            });
        assertTrue(result.error(), result.error().contains("CommonModule.New"));
        assertTrue(result.mutationOutcomeUnknown());
        assertEquals("failed", result.modules().get(1).status());
        assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), raw(first));
        assertArrayEquals("\uFEFFnew".getBytes(StandardCharsets.UTF_8), raw(empty));
    }

    @Test
    public void aLinkedFolderIsRefusedEvenForANewTarget() throws Exception
    {
        var foreign = outside.newFile("Module.bsl").toPath();
        Files.writeString(foreign, "private text");
        var link = fixture.project().getFolder("src/CommonModules/Linked");
        link.createLink(foreign.getParent().toUri(), IResource.NONE, new NullProgressMonitor());
        for (String file : List.of("Module.bsl", "Missing.bsl"))
        {
            try
            {
                MoveWrites.readTarget(fixture.project().getFile("src/CommonModules/Linked/" + file));
                fail("A linked module must be refused");
            }
            catch (IllegalStateException refusal)
            {
                assertEquals("The module must be a local file inside its project.", Refusals.messageOf(refusal));
            }
        }
        assertEquals("private text", Files.readString(foreign));
    }

    @Test
    public void malformedBytesAndLossyEditsAreNotRewritten() throws Exception
    {
        second.setContents(new ByteArrayInputStream(new byte[] { (byte)0xFF, 0x11 }), IResource.KEEP_HISTORY, null);
        try
        {
            MoveWrites.read(second);
            fail("Invalid UTF-8 cannot participate in a move");
        }
        catch (java.nio.charset.CharacterCodingException expected)
        {
            assertArrayEquals(new byte[] { (byte)0xFF, 0x11 }, raw(second));
        }
        var result = MoveWrites.apply(List.of(edit(first, AFTER), edit(empty, "unpaired \uD800")), gate,
            () -> null, edit -> null, MoveWrites::write);
        assertFalse(result.mutationCommitted());
        assertFalse(gate.entered());
        assertFalse(empty.exists());
        assertArrayEquals(ORIGINAL.getBytes(StandardCharsets.UTF_8), raw(first));
        assertEquals("failed", result.modules().get(1).status());
    }
}
