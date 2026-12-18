// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.xtext.resource.ExternalContentSupport;
import org.eclipse.xtext.resource.IExternalContentSupport.IExternalContentProvider;
import org.junit.Test;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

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
}
