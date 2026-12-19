/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashSet;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Status;
import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The cleanup of a rolled-back native copy and its answer. */
public class CloneRollbackTest
{
    private static final String FORM = "Reports/\u041a\u043e\u043f\u0438\u044f/Forms/F"; //$NON-NLS-1$
    private static final String SHEET = FORM + "/Attributes/A/ExtInfo/SpreadsheetData.mxlx"; //$NON-NLS-1$
    private static final String FAILED = "Reports/\u041a\u043e\u043f\u0438\u044f/Templates/T/Ext/Template.mxlx"; //$NON-NLS-1$

    @Test
    public void removesWhatTheCopyCreatedDeepestFolderFirstAndNothingElse() throws CoreException
    {
        IProject project = mock(IProject.class);
        IFile sheet = file(project, SHEET, true);
        IFile failed = file(project, FAILED, true);
        doThrow(new CoreException(Status.error("locked"))).when(failed).delete(anyBoolean(), any()); //$NON-NLS-1$
        IFile gone = file(project, "Reports/Gone.mdo", false); //$NON-NLS-1$
        IFolder attributes = folder(project, FORM + "/Attributes", true); //$NON-NLS-1$
        IFolder extInfo = folder(project, FORM + "/Attributes/A/ExtInfo", true); //$NON-NLS-1$
        IFolder busy = folder(project, FORM + "/Attributes/A", true, mock(IResource.class)); //$NON-NLS-1$

        CloneRollback.Outcome outcome = CloneRollback.remove(project,
            List.of(SHEET, FAILED, "Reports/Gone.mdo"), //$NON-NLS-1$
            new LinkedHashSet<>(List.of(FORM + "/Attributes", FORM + "/Attributes/A", //$NON-NLS-1$ //$NON-NLS-2$
                FORM + "/Attributes/A/ExtInfo"))); //$NON-NLS-1$

        verify(sheet).delete(false, null);
        verify(gone, never()).delete(anyBoolean(), any());
        verify(extInfo).delete(false, null);
        verify(busy, never()).delete(anyBoolean(), any());
        verify(attributes).delete(false, null);
        assertEquals(List.of(SHEET, FORM + "/Attributes/A/ExtInfo/", FORM + "/Attributes/"), //$NON-NLS-1$ //$NON-NLS-2$
            outcome.removed());
        assertEquals(List.of(FAILED, FORM + "/Attributes/A/"), outcome.remaining()); //$NON-NLS-1$
    }

    @Test
    public void onlyARolledBackBodyRemovesFiles()
    {
        IProject project = mock(IProject.class);
        CloneRollback success = new CloneRollback();
        assertEquals("ok", success.write(project, () -> success.body(() -> "ok"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(success.outcome());

        CloneRollback outside = new CloneRollback();
        assertThrows(IllegalStateException.class, () -> outside.write(project, () -> {
            throw new IllegalStateException("export"); //$NON-NLS-1$
        }));
        assertNull("a failure after the body is not a rollback", outside.outcome()); //$NON-NLS-1$

        CloneRollback rolledBack = new CloneRollback();
        assertThrows(IllegalStateException.class, () -> rolledBack.write(project, () -> rolledBack.body(() -> {
            throw new IllegalStateException("verification"); //$NON-NLS-1$
        })));
        assertNotNull(rolledBack.outcome());
        assertTrue(rolledBack.outcome().removed().isEmpty());
    }

    @Test
    public void aCleanRollbackIsNotAnUnknownOutcome()
    {
        JsonObject answer = json(CloneProblems.rolledBack("Clone reference still targets the source.", //$NON-NLS-1$
            "Retry advice", new CloneRollback.Outcome(List.of(SHEET), List.of()))); //$NON-NLS-1$
        assertTrue(answer.get("rolledBack").getAsBoolean()); //$NON-NLS-1$
        assertFalse(answer.has("mutationOutcomeUnknown")); //$NON-NLS-1$
        assertFalse(answer.has("warning")); //$NON-NLS-1$
        assertEquals(SHEET, answer.getAsJsonArray("removedFiles").get(0).getAsString()); //$NON-NLS-1$
        assertTrue(answer.getAsJsonArray("remainingFiles").isEmpty()); //$NON-NLS-1$
        assertTrue(answer.get("error").getAsString().contains("Nothing of this call is left")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRollbackThatLeftFilesNamesThemAndStaysUnknown()
    {
        JsonObject answer = json(CloneProblems.rolledBack("failed", "Retry advice", //$NON-NLS-1$ //$NON-NLS-2$
            new CloneRollback.Outcome(List.of(), List.of(FAILED))));
        assertTrue(answer.get("mutationOutcomeUnknown").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Retry advice", answer.get("warning").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answer.get("error").getAsString().contains(FAILED)); //$NON-NLS-1$
    }

    private static JsonObject json(com.ditrix.edt.mcp.server.protocol.ToolResult result)
    {
        return JsonParser.parseString(result.toJson()).getAsJsonObject();
    }

    private static IFile file(IProject project, String path, boolean exists)
    {
        IFile file = mock(IFile.class);
        when(file.exists()).thenReturn(exists);
        when(project.getFile(path)).thenReturn(file);
        return file;
    }

    private static IFolder folder(IProject project, String path, boolean exists, IResource... members)
        throws CoreException
    {
        IFolder folder = mock(IFolder.class);
        when(folder.exists()).thenReturn(exists);
        when(folder.members()).thenReturn(members);
        when(project.getFolder(path)).thenReturn(folder);
        return folder;
    }
}
