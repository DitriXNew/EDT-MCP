// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.xtext.resource.ExternalContentSupport;
import org.eclipse.xtext.resource.IExternalContentSupport.IExternalContentProvider;
import org.eclipse.xtext.ui.editor.DirtyStateManager;
import org.eclipse.xtext.ui.editor.IDirtyResource;
import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.git.ModuleEditors;

/** The saved file is what the read tools parse when an editor holds unsaved changes (#1225, option A). */
public class SavedModuleSourceTest
{
    private static final String SAVED = "Procedure Saved()\nEndProcedure\n"; //$NON-NLS-1$
    private static final String UNSAVED = "Procedure Unsaved()\nEndProcedure\n"; //$NON-NLS-1$
    private static final String[] MODULES = { "EnglishName", "\u0412\u044b\u0447\u0438\u0441\u043b\u0435\u043d\u0438\u0435" }; //$NON-NLS-1$ //$NON-NLS-2$

    /** Stands for EDT's dirty-state manager: an editor holds {@link #UNSAVED} for one module. */
    private static final class EditorBuffer
        implements IExternalContentProvider
    {
        private final URI dirty;

        EditorBuffer(URI dirty)
        {
            this.dirty = dirty;
        }

        @Override public String getContent(URI uri) { return hasContent(uri) ? UNSAVED : null; }
        @Override public boolean hasContent(URI uri) { return dirty.equals(uri); }
        @Override public IExternalContentProvider getActualContentProvider() { return this; }
    }

    /** A resource set wired the way EDT's provider wires one: editor buffers win over the disk. */
    private static ResourceSet editorAwareSet(EditorBuffer editor)
    {
        ResourceSet set = new ResourceSetImpl();
        new ExternalContentSupport().configureResourceSet(set, editor);
        return set;
    }

    private static String read(ResourceSet set, URI uri) throws Exception
    {
        try (InputStream in = set.getURIConverter().createInputStream(uri))
        {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void aDirtyModuleIsParsedFromTheSavedFileAndTheAnswerSaysSo() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            for (String name : MODULES)
            {
                var file = project.file("src/CommonModules/" + name + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                URI uri = URI.createPlatformResourceURI(file.getFullPath().toString(), true);
                var editor = new EditorBuffer(uri);
                assertEquals("the substitute editor buffer must win without option A", UNSAVED, //$NON-NLS-1$
                    read(editorAwareSet(editor), uri));
                String[] parsed = new String[1];
                String answer = SavedModuleSource.noteUnsavedEditors(() -> {
                    ResourceSet set = editorAwareSet(editor);
                    SavedModuleSource.readSavedText(set);
                    try { parsed[0] = read(set, uri); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                    return "## Module Structure"; //$NON-NLS-1$
                }, editor::hasContent);
                assertEquals(SAVED, parsed[0]);
                assertTrue(answer, answer.startsWith("## Module Structure\n\n> **Unsaved editor changes:** ")); //$NON-NLS-1$
                assertTrue(answer, answer.contains(file.getFullPath().toString()));
                assertTrue(answer, answer.contains("this answer shows the saved file")); //$NON-NLS-1$
            }
        }
    }

    @Test public void aDirtyModuleInAJsonAnswerKeepsTheNoteInsideTheDeliveredStructuredContent() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            for (String name : MODULES)
            {
                var file = project.file("src/CommonModules/" + name + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                URI uri = URI.createPlatformResourceURI(file.getFullPath().toString(), true);
                var editor = new EditorBuffer(uri);
                String answer = SavedModuleSource.noteUnsavedEditors(() -> {
                    ResourceSet set = editorAwareSet(editor);
                    SavedModuleSource.readSavedText(set);
                    try { assertEquals(SAVED, read(set, uri)); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                    return ToolResult.success().put("structures", new com.google.gson.JsonArray()) //$NON-NLS-1$
                        .put("structureCount", 0).put("truncated", false).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
                }, editor::hasContent);
                String response = com.ditrix.edt.mcp.server.dispatch.ToolDelivery.deliver(
                    new com.ditrix.edt.mcp.server.tools.impl.GetOutgoingStructuresTool(), answer);
                var result = com.google.gson.JsonParser.parseString(response).getAsJsonObject()
                    .getAsJsonObject("result"); //$NON-NLS-1$
                assertFalse(response, result.has("isError") && result.get("isError").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
                var structured = result.getAsJsonObject("structuredContent"); //$NON-NLS-1$
                assertTrue(response, structured.get("success").getAsBoolean()); //$NON-NLS-1$
                assertEquals(0, structured.get("structureCount").getAsInt()); //$NON-NLS-1$
                assertEquals("An open editor has unsaved changes in " + file.getFullPath() //$NON-NLS-1$
                    + "; this answer shows the saved file. Save the editor to read its text.", //$NON-NLS-1$
                    structured.get(ToolResult.KEY_NOTE).getAsString());
                assertFalse(response, response.contains("Unsaved editor changes:")); //$NON-NLS-1$
            }
        }
    }

    @Test(timeout = 60_000) public void anOutOfSyncModuleIsReadFromDiskWhileAnotherThreadHoldsTheWorkspaceRule() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            var file = project.file("src/CommonModules/" + MODULES[1] + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
            String onDisk = "Procedure OnDisk()\nEndProcedure\n"; //$NON-NLS-1$
            java.io.File local = file.getLocation().toFile();
            java.nio.file.Files.writeString(local.toPath(), onDisk);
            assertTrue(local.setLastModified(local.lastModified() + 10_000));
            assertFalse(file.isSynchronized(org.eclipse.core.resources.IResource.DEPTH_ZERO));
            URI uri = URI.createPlatformResourceURI(file.getFullPath().toString(), true);
            var editor = new EditorBuffer(uri);
            var root = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot();
            var jobs = org.eclipse.core.runtime.jobs.Job.getJobManager();
            var held = new java.util.concurrent.CountDownLatch(1);
            var done = new java.util.concurrent.CountDownLatch(1);
            // Stands for a metadata writer: it holds the workspace root rule and waits for the BM read to end.
            Thread writer = new Thread(() -> {
                jobs.beginRule(root, null);
                try
                {
                    held.countDown();
                    done.await(30, java.util.concurrent.TimeUnit.SECONDS);
                }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                finally { jobs.endRule(root); }
            });
            writer.start();
            held.await();
            try
            {
                var task = new java.util.concurrent.FutureTask<String>(() -> {
                    String[] parsed = new String[1];
                    SavedModuleSource.noteUnsavedEditors(() -> {
                        ResourceSet set = editorAwareSet(editor);
                        SavedModuleSource.readSavedText(set);
                        try { parsed[0] = read(set, uri); }
                        catch (Exception e) { throw new IllegalStateException(e); }
                        return "answer"; //$NON-NLS-1$
                    }, editor::hasContent);
                    return parsed[0];
                });
                new Thread(task).start();
                assertEquals("the read must not wait for the workspace rule", onDisk, //$NON-NLS-1$
                    task.get(10, java.util.concurrent.TimeUnit.SECONDS));
            }
            finally
            {
                done.countDown();
                writer.join();
            }
        }
    }

    @Test public void aNoteJoinsAnEarlierNoteOfAJsonAnswer()
    {
        String answer = ToolResult.success().put(ToolResult.KEY_NOTE, "First.").toJson(); //$NON-NLS-1$
        String noted = SavedModuleSource.withNote(answer, new java.util.TreeSet<>(java.util.List.of("/P/src/A.bsl"))); //$NON-NLS-1$
        assertEquals("First. An open editor has unsaved changes in /P/src/A.bsl; this answer shows the saved file. " //$NON-NLS-1$
            + "Save the editor to read its text.", //$NON-NLS-1$
            com.google.gson.JsonParser.parseString(noted).getAsJsonObject().get(ToolResult.KEY_NOTE).getAsString());
    }

    @Test public void aCleanModuleKeepsTheAnswerAsItIs() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            var file = project.file("src/CommonModules/" + MODULES[1] + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
            URI uri = URI.createPlatformResourceURI(file.getFullPath().toString(), true);
            var editor = new EditorBuffer(URI.createPlatformResourceURI("/Other/src/X.bsl", true)); //$NON-NLS-1$
            String[] parsed = new String[1];
            String answer = SavedModuleSource.noteUnsavedEditors(() -> {
                ResourceSet set = editorAwareSet(editor);
                SavedModuleSource.readSavedText(set);
                try { parsed[0] = read(set, uri); }
                catch (Exception e) { throw new IllegalStateException(e); }
                return "answer"; //$NON-NLS-1$
            }, editor::hasContent);
            assertEquals(SAVED, parsed[0]);
            assertEquals("answer", answer); //$NON-NLS-1$
        }
    }

    @Test public void anErrorAnswerCarriesTheNoteInItsMessageAndANullAnswerPassesThrough()
    {
        var unsaved = new java.util.TreeSet<>(java.util.List.of("/P/src/CommonModules/A/Module.bsl")); //$NON-NLS-1$
        String error = SavedModuleSource.withNote(ToolResult.error("Method 'X' not found").toJson(), unsaved); //$NON-NLS-1$
        assertTrue(error, ToolResult.isErrorPayload(error));
        String message = com.google.gson.JsonParser.parseString(error).getAsJsonObject().get("error").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.startsWith("Method 'X' not found An open editor has unsaved changes in /P/src/")); //$NON-NLS-1$
        assertNull(SavedModuleSource.withNote(null, unsaved));
    }

    @Test public void outsideAReadScopeAndInTheHeadlessHostTheSetIsLeftAlone() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            var file = project.file("src/CommonModules/" + MODULES[0] + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
            URI uri = URI.createPlatformResourceURI(file.getFullPath().toString(), true);
            var editor = new EditorBuffer(uri);
            ResourceSet outside = editorAwareSet(editor);
            SavedModuleSource.readSavedText(outside);
            assertEquals(UNSAVED, read(outside, uri));

            String saved = System.getProperty("eclipse.application"); //$NON-NLS-1$
            try
            {
                System.setProperty("eclipse.application", HostKind.APPLICATION_ID); //$NON-NLS-1$
                String[] parsed = new String[1];
                SavedModuleSource.noteUnsavedEditors(() -> {
                    ResourceSet set = editorAwareSet(editor);
                    SavedModuleSource.readSavedText(set);
                    try { parsed[0] = read(set, uri); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                    return "answer"; //$NON-NLS-1$
                });
                assertEquals(UNSAVED, parsed[0]);
            }
            finally
            {
                if (saved == null) { System.clearProperty("eclipse.application"); } //$NON-NLS-1$
                else { System.setProperty("eclipse.application", saved); } //$NON-NLS-1$
            }
        }
    }

    @Test public void aNestedReadJoinsTheOuterOneAndTheNoteIsAddedOnce() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            var file = project.file("src/CommonModules/" + MODULES[1] + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
            URI uri = URI.createPlatformResourceURI(file.getFullPath().toString(), true);
            var editor = new EditorBuffer(uri);
            String answer = SavedModuleSource.noteUnsavedEditors(() -> SavedModuleSource.noteUnsavedEditors(() -> {
                ResourceSet set = editorAwareSet(editor);
                SavedModuleSource.readSavedText(set);
                SavedModuleSource.readSavedText(set);
                assertTrue(set.getURIConverter().getURIHandlers().get(0) instanceof SavedModuleSource.SavedTextHandler);
                assertFalse(set.getURIConverter().getURIHandlers().get(1) instanceof SavedModuleSource.SavedTextHandler);
                try { assertEquals(SAVED, read(set, uri)); }
                catch (Exception e) { throw new IllegalStateException(e); }
                return "inner"; //$NON-NLS-1$
            }, editor::hasContent), editor::hasContent);
            assertEquals(1, answer.split("Unsaved editor changes", -1).length - 1); //$NON-NLS-1$
        }
    }

    @Test public void directSavedReadReportsTheEditorWithoutLoadingAnEmfModule() throws Exception
    {
        try (var project = SearchFixtureProject.create())
        {
            var file = project.file("src/CommonModules/Цены/Module.bsl", SAVED);
            String answer = SavedModuleSource.noteUnsavedEditors(() -> {
                SavedModuleSource.readingSavedFile(file);
                return ToolResult.success().put("foundCount", 1).toJson();
            }, BslModuleModels.moduleUri(file)::equals);
            assertEquals("An open editor has unsaved changes in " + file.getFullPath()
                + "; this answer shows the saved file. Save the editor to read its text.",
                com.google.gson.JsonParser.parseString(answer).getAsJsonObject().get("note").getAsString());
        }
    }

    /** Content assist lists an editor as dirty without changing its text (#1658 review). */
    @Test public void anEditorWhoseTextEqualsTheSavedFileIsNotListedAsUnsaved() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            String plain = "/" + project.name() + "/src/CommonModules/Plain/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            String marked = "/" + project.name() + "/src/CommonModules/Marked/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            String missing = "/" + project.name() + "/src/CommonModules/Missing/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            project.file("src/CommonModules/Plain/Module.bsl", SAVED); //$NON-NLS-1$
            project.file("src/CommonModules/Marked/Module.bsl", "\uFEFF" + SAVED); //$NON-NLS-1$ //$NON-NLS-2$
            editors.unsaved(plain, marked, missing);
            editors.text(plain, SAVED);
            editors.text(marked, SAVED);
            editors.text(missing, SAVED);
            assertEquals(List.of(URI.createPlatformResourceURI(missing, true)), SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
            editors.text(plain, "\uFEFF" + SAVED); //$NON-NLS-1$
            editors.text(marked, UNSAVED);
            assertEquals(List.of(URI.createPlatformResourceURI(marked, true), URI.createPlatformResourceURI(missing, true)),
                SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
            editors.text(plain, SAVED + " "); //$NON-NLS-1$
            editors.unsaved(plain);
            assertEquals(List.of(URI.createPlatformResourceURI(plain, true)), SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
        }
    }

    /**
     * Xtext's own dirty-state manager: its {@code getContent} is the copy taken at the last state update, so text typed
     * in a method body since then is only in the editor's document.
     */
    @Test public void theComparisonReadsTheEditorDocumentNotTheDirtyStateCopy() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            project.file("src/CommonModules/Typed/Module.bsl", SAVED); //$NON-NLS-1$
            project.file("src/CommonModules/Saved/Module.bsl", SAVED); //$NON-NLS-1$
            URI typed = URI.createPlatformResourceURI(
                "/" + project.name() + "/src/CommonModules/Typed/Module.bsl", true); //$NON-NLS-1$ //$NON-NLS-2$
            URI saved = URI.createPlatformResourceURI(
                "/" + project.name() + "/src/CommonModules/Saved/Module.bsl", true); //$NON-NLS-1$ //$NON-NLS-2$
            var manager = new DirtyStateManager();
            // Typed after the copy was taken, not saved.
            manager.manageDirtyState(editor(typed, SAVED, SAVED + "// typed\n")); //$NON-NLS-1$
            // Saved after the copy was taken, then listed again by content assist.
            manager.manageDirtyState(editor(saved, UNSAVED, SAVED));
            editors.bind(manager);
            assertEquals(List.of(typed), SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
        }
    }

    /** A slow or unreadable editor in a project the command does not touch may not spend or fail its check. */
    @Test public void editorsOfOtherProjectsAreNeitherReadNorListed() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            project.file("src/CommonModules/Typed/Module.bsl", SAVED); //$NON-NLS-1$
            URI typed = URI.createPlatformResourceURI(
                "/" + project.name() + "/src/CommonModules/Typed/Module.bsl", true); //$NON-NLS-1$ //$NON-NLS-2$
            URI other = URI.createPlatformResourceURI("/Other/src/CommonModules/Elsewhere/Module.bsl", true); //$NON-NLS-1$
            var manager = new DirtyStateManager();
            manager.manageDirtyState(editor(typed, SAVED, UNSAVED));
            IDirtyResource elsewhere = editor(other, SAVED, UNSAVED);
            manager.manageDirtyState(elsewhere);
            editors.bind(manager);
            assertEquals(List.of(typed), SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
            verify((IDirtyResource.InitializationAware)elsewhere, never()).getActualContentsIfInitialized();
            verify(elsewhere, never()).getActualContents();
        }
    }

    /**
     * Xtext forgets a module when the editor it listed closes, while a clone on the same document still holds the text;
     * the workbench still marks that clone as changed.
     */
    @Test public void aChangedEditorTheDirtyStateManagerDoesNotListIsTakenFromTheWorkbench() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            String clone = "/" + project.name() + "/src/CommonModules/Clone/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            String erased = "/" + project.name() + "/src/CommonModules/Erased/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            String both = "/" + project.name() + "/src/CommonModules/Both/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            project.file("src/CommonModules/Clone/Module.bsl", SAVED); //$NON-NLS-1$
            project.file("src/CommonModules/Erased/Module.bsl", SAVED); //$NON-NLS-1$
            project.file("src/CommonModules/Both/Module.bsl", SAVED); //$NON-NLS-1$
            editors.unsaved(both);
            editors.text(both, UNSAVED);
            editors.changedInWorkbench(both, UNSAVED);
            editors.changedInWorkbench(clone, UNSAVED);
            // Typed and erased: marked as changed, yet the text equals the saved file.
            editors.changedInWorkbench(erased, SAVED);
            editors.changedInWorkbench("/Other/src/CommonModules/Elsewhere/Module.bsl", UNSAVED); //$NON-NLS-1$
            assertEquals(List.of(URI.createPlatformResourceURI(both, true), URI.createPlatformResourceURI(clone, true)),
                SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
            // An editor without a document cannot be compared, so it is kept.
            editors.changedInWorkbench(erased, null);
            assertEquals(List.of(URI.createPlatformResourceURI(both, true), URI.createPlatformResourceURI(clone, true),
                URI.createPlatformResourceURI(erased, true)), SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
        }
    }

    /** The same clone (#1684): a write is refused for it, and only for the module it holds. */
    @Test public void aWriteFindsTheCloneTheDirtyStateManagerForgot() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            for (String name : MODULES)
            {
                var clone = project.file("src/CommonModules/" + name + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                var erased = project.file("src/CommonModules/" + name + "Erased/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                var closed = project.file("src/CommonModules/" + name + "Closed/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                editors.changedInWorkbench(clone.getFullPath().toString(), UNSAVED);
                editors.changedInWorkbench(erased.getFullPath().toString(), SAVED);
                assertFalse(SavedModuleSource.dirtyForWrite(clone));
                assertEquals(Set.of(clone), SavedModuleSource.changedInWorkbench(List.of(erased, clone, closed)));
                assertEquals(Set.of(), SavedModuleSource.changedInWorkbench(List.of(erased, closed)));
            }
        }
    }

    @Test public void aWorkbenchThatDoesNotAnswerIsNotTakenForCleanByAWriteAndCostsAReadOnlyItsNote() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            var file = project.file("src/CommonModules/Clone/Module.bsl", SAVED); //$NON-NLS-1$
            editors.workbenchFails(new IllegalStateException("TIMED_OUT")); //$NON-NLS-1$
            assertThrows(IllegalStateException.class, () -> SavedModuleSource.changedInWorkbench(List.of(file)));
            assertEquals(Set.of(), SavedModuleSource.changedInWorkbench(List.of()));
            assertEquals("answer", SavedModuleSource.noteUnsavedEditors(() -> { //$NON-NLS-1$
                SavedModuleSource.readingSavedFile(file);
                return "answer"; //$NON-NLS-1$
            }));
        }
    }

    /** The UI thread may be waiting for the BM transaction a read is in, so it is asked when the read is over. */
    @Test public void aReadIsNotedForTheCloneAndAsksTheWorkbenchOnceAfterItIsOver() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            var asked = new java.util.concurrent.atomic.AtomicInteger();
            for (String name : MODULES)
            {
                var clone = project.file("src/CommonModules/" + name + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                var other = project.file("src/CommonModules/" + name + "Other/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                WorkbenchModuleEditors.replaceForTest(projects -> {
                    asked.incrementAndGet();
                    assertEquals(Set.of(project.name()), projects);
                    return List.of(new WorkbenchModuleEditors.Buffer(BslModuleModels.moduleUri(clone), UNSAVED));
                });
                asked.set(0);
                String answer = SavedModuleSource.noteUnsavedEditors(() -> {
                    SavedModuleSource.readingSavedFile(other);
                    SavedModuleSource.readingSavedFile(clone);
                    assertEquals(0, asked.get());
                    return "answer"; //$NON-NLS-1$
                });
                assertEquals(1, asked.get());
                assertEquals("answer\n\n> **Unsaved editor changes:** An open editor has unsaved changes in " //$NON-NLS-1$
                    + clone.getFullPath() + "; this answer shows the saved file. Save the editor to read its text.\n", //$NON-NLS-1$
                    answer);
                // The clone holds a module this read did not touch.
                assertEquals("answer", SavedModuleSource.noteUnsavedEditors(() -> { //$NON-NLS-1$
                    SavedModuleSource.readingSavedFile(other);
                    return "answer"; //$NON-NLS-1$
                }));
            }
        }
    }

    /** Two editors of one module: the module is unsaved when either buffer differs from the saved file or has none. */
    @Test public void everyBufferOfAModuleIsComparedNotOnlyTheFirst() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            String[][] cases = { { "SavedFirst", SAVED, UNSAVED }, { "UnsavedFirst", UNSAVED, SAVED }, //$NON-NLS-1$ //$NON-NLS-2$
                { "NoneFirst", null, SAVED }, { "NoneLast", SAVED, null }, { "BothSaved", SAVED, SAVED } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (String[] buffers : cases)
            {
                project.file("src/CommonModules/" + buffers[0] + "/Module.bsl", SAVED); //$NON-NLS-1$ //$NON-NLS-2$
                String path = "/" + project.name() + "/src/CommonModules/" + buffers[0] + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                editors.changedInWorkbench(path, buffers[1]);
                editors.changedInWorkbench(path, buffers[2]);
            }
            assertEquals(List.of("SavedFirst", "UnsavedFirst", "NoneFirst", "NoneLast"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                SavedModuleSource.dirtyModuleUris(Set.of(project.name())).stream().map(uri -> uri.segment(4)).toList());
        }
    }

    private static IDirtyResource editor(URI uri, String copy, String document)
    {
        var editor = mock(IDirtyResource.class, withSettings().extraInterfaces(IDirtyResource.InitializationAware.class));
        when(editor.getURI()).thenReturn(uri);
        when(((IDirtyResource.InitializationAware)editor).getContentsIfInitialized()).thenReturn(copy);
        when(((IDirtyResource.InitializationAware)editor).getActualContentsIfInitialized()).thenReturn(document);
        return editor;
    }

    @Test public void aSavedFileThatCannotBeReadStrictlyKeepsItsEditorListed() throws Exception
    {
        try (var project = SearchFixtureProject.create(); var editors = ModuleEditors.install())
        {
            String broken = "/" + project.name() + "/src/CommonModules/Broken/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            String gone = "/" + project.name() + "/src/CommonModules/Gone/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            // A byte that is not UTF-8: a lenient decode reads it as U+FFFD and would match this editor text.
            var file = project.file("src/CommonModules/Broken/Module.bsl", SAVED); //$NON-NLS-1$
            file.setCharset(StandardCharsets.UTF_8.name(), null);
            byte[] text = SAVED.getBytes(StandardCharsets.UTF_8);
            byte[] malformed = java.util.Arrays.copyOf(text, text.length + 1);
            malformed[text.length] = (byte)0xFF;
            file.setContents(new ByteArrayInputStream(malformed), true, false, null);
            // Listed in the workspace but gone from the disk, so the saved text cannot be read.
            project.file("src/CommonModules/Gone/Module.bsl", SAVED); //$NON-NLS-1$
            project.deleteOnDiskOnly("src/CommonModules/Gone/Module.bsl"); //$NON-NLS-1$
            editors.unsaved(broken, gone);
            editors.text(broken, SAVED + "\uFFFD"); //$NON-NLS-1$
            editors.text(gone, SAVED);
            assertEquals(List.of(URI.createPlatformResourceURI(broken, true), URI.createPlatformResourceURI(gone, true)),
                SavedModuleSource.dirtyModuleUris(Set.of(project.name())));
        }
    }

    public static String withDirtyEditor(org.eclipse.core.resources.IFile file, java.util.function.Supplier<String> read)
    {
        return SavedModuleSource.noteUnsavedEditors(read, BslModuleModels.moduleUri(file)::equals);
    }
}
