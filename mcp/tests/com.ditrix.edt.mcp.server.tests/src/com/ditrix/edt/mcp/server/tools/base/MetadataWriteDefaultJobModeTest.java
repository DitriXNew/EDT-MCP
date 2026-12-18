// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.WriteJobStage;
import com.ditrix.edt.mcp.server.tools.impl.AdoptMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.ModifyMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.RenameMetadataObjectTool;
import com.ditrix.edt.mcp.server.utils.WriteReadinessWait;

/**
 * #1080 runs a confirmed delete_metadata as a background job by default. The writers that share its base keep their
 * behaviour: a call without waitForReadySeconds stays synchronous, and their unfinished job keeps the shared answer.
 */
public class MetadataWriteDefaultJobModeTest
{
    private static Map<String, String> confirmed(String readyWait)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        if (readyWait != null)
        {
            params.put(WriteReadinessWait.KEY, readyWait);
        }
        return params;
    }

    private static List<AbstractMetadataWriteTool> siblings()
    {
        return List.of(new CreateMetadataTool(), new ModifyMetadataTool(), new AdoptMetadataObjectTool(),
            new CloneMetadataObjectTool());
    }

    @Test
    public void siblingsStaySynchronousWithoutAReadinessWait()
    {
        for (AbstractMetadataWriteTool tool : siblings())
        {
            assertFalse(tool.getName(), tool.jobModeRequested(confirmed(null)));
            assertFalse(tool.getName(), tool.jobModeRequested(confirmed("0"))); //$NON-NLS-1$
        }
    }

    @Test
    public void siblingsKeepTheSharedPendingAnswerAndNotes()
    {
        for (AbstractMetadataWriteTool tool : siblings())
        {
            for (WriteJobStage stage : WriteJobStage.values())
            {
                assertNull(tool.getName(), tool.jobPendingAnswer(confirmed("5"), "j", "running", stage)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertNull(tool.getName(), tool.jobStageNote(stage));
            }
        }
    }

    @Test
    public void onlyAConfirmedDeleteRunsAsAJobByDefault()
    {
        AbstractMetadataWriteTool delete = new DeleteMetadataTool();
        assertTrue(delete.jobModeRequested(confirmed(null)));
        Map<String, String> preview = confirmed(null);
        preview.remove("confirm"); //$NON-NLS-1$
        assertFalse("a preview stays inline", delete.jobModeRequested(preview)); //$NON-NLS-1$
        assertTrue("a readiness wait still makes a preview a job", delete.jobModeRequested(confirmedPreview("5"))); //$NON-NLS-1$
    }

    @Test
    public void renameDoesNotShareThisBase()
    {
        assertFalse("rename_metadata_object has its own confirm path, untouched here", //$NON-NLS-1$
            AbstractMetadataWriteTool.class.isAssignableFrom(RenameMetadataObjectTool.class));
    }

    private static Map<String, String> confirmedPreview(String readyWait)
    {
        Map<String, String> params = confirmed(readyWait);
        params.put("confirm", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        return params;
    }
}
