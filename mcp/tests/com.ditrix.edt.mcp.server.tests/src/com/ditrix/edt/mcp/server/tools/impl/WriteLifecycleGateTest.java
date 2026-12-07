// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * #1106 item 5: a writer on a project EDT is known to be restarting or starting refuses at once - before the
 * per-tool pre-flight (delete's cascade settle waits up to a minute), consent, SWT work or a BM transaction -
 * and the refusal carries no mutation marker. A project the gate lets through keeps the existing settle.
 */
public class WriteLifecycleGateTest
{
    private static final String REFUSAL = "EDT is restarting project 'TestConfiguration': ... Nothing ran. " //$NON-NLS-1$
        + "delete_metadata was refused before any change. Please wait and retry."; //$NON-NLS-1$

    private final AtomicInteger settles = new AtomicInteger();
    private final AtomicInteger consents = new AtomicInteger();
    private final AtomicInteger uiWork = new AtomicInteger();
    private final AtomicInteger gateCalls = new AtomicInteger();

    private DeleteMetadataTool delete(String lifecycleRefusal)
    {
        return new DeleteMetadataTool((tool, preview) -> {
            consents.incrementAndGet();
            throw new AssertionError("consent requested"); //$NON-NLS-1$
        }, (projectName, timeoutMs) -> {
            settles.incrementAndGet();
            return "settled-refusal"; //$NON-NLS-1$
        })
        {
            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                gateCalls.incrementAndGet();
                assertEquals("TestConfiguration", projectName); //$NON-NLS-1$
                return lifecycleRefusal;
            }

            @Override
            protected String executeOnUiThread(Map<String, String> params)
            {
                uiWork.incrementAndGet();
                throw new AssertionError("UI work started"); //$NON-NLS-1$
            }
        };
    }

    private static Map<String, String> params(String fqn, String confirm)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("fqn", fqn); //$NON-NLS-1$
        if (confirm != null)
        {
            params.put("confirm", confirm); //$NON-NLS-1$
        }
        return params;
    }

    private static JsonObject json(String result)
    {
        return JsonParser.parseString(result).getAsJsonObject();
    }

    private void assertRefusedBeforeAnything(String result)
    {
        JsonObject json = json(result);
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(REFUSAL, json.get("error").getAsString()); //$NON-NLS-1$
        assertFalse("a pre-flight refusal is not a mutation", json.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("possibleApplied")); //$NON-NLS-1$
        assertEquals("no cascade settle", 0, settles.get()); //$NON-NLS-1$
        assertEquals("no consent", 0, consents.get()); //$NON-NLS-1$
        assertEquals("no UI work", 0, uiWork.get()); //$NON-NLS-1$
    }

    @Test
    public void aDeletePreviewOnARestartingProjectIsRefusedBeforeTheCascadeSettle()
    {
        assertRefusedBeforeAnything(delete(REFUSAL).execute(params("CommonModule.Calc", "false"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aConfirmedDeleteOnARestartingProjectIsRefusedBeforeTheCascadeSettle()
    {
        assertRefusedBeforeAnything(delete(REFUSAL).execute(params("CommonModule.Calc", "true"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A form-member delete skips the cascade settle; the gate still covers it. */
    @Test
    public void aFormMemberDeleteOnARestartingProjectIsRefusedToo()
    {
        assertRefusedBeforeAnything(delete(REFUSAL).execute(
            params("Catalog.Products.Form.ItemForm.Attribute.Extra", "true"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The healthy path: the gate lets it through and the bounded settle still runs (and here refuses). */
    @Test
    public void aProjectTheGateLetsThroughKeepsTheBoundedSettle()
    {
        String result = delete(null).execute(params("CommonModule.Calc", "false")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, gateCalls.get());
        assertEquals(1, settles.get());
        assertEquals("settled-refusal", json(result).get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, uiWork.get());
    }

    /** Input validation still comes first: a malformed request is answered without reading the lifecycle. */
    @Test
    public void aMalformedRequestIsRefusedBeforeTheGate()
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = delete(REFUSAL).execute(params);
        assertTrue(result, json(result).get("error").getAsString().startsWith("fqn or operations is required")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, gateCalls.get());
    }

    @Test
    public void createAndModifyOnARestartingProjectAreRefusedBeforeUiWork()
    {
        CreateMetadataTool create = new CreateMetadataTool()
        {
            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                return REFUSAL;
            }

            @Override
            protected String executeOnUiThread(Map<String, String> params)
            {
                uiWork.incrementAndGet();
                throw new AssertionError("UI work started"); //$NON-NLS-1$
            }
        };
        ModifyMetadataTool modify = new ModifyMetadataTool()
        {
            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                return REFUSAL;
            }

            @Override
            protected String beforeUiThreadOrError(Map<String, String> params)
            {
                settles.incrementAndGet();
                throw new AssertionError("pre-flight ran"); //$NON-NLS-1$
            }

            @Override
            protected String executeOnUiThread(Map<String, String> params)
            {
                uiWork.incrementAndGet();
                throw new AssertionError("UI work started"); //$NON-NLS-1$
            }
        };
        Map<String, String> createParams = params("Catalog.Products", null); //$NON-NLS-1$
        assertRefusedBeforeAnything(create.execute(createParams));
        Map<String, String> modifyParams = params("Catalog.Products", null); //$NON-NLS-1$
        modifyParams.put("properties", "{\"comment\":\"x\"}"); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusedBeforeAnything(modify.execute(modifyParams));
    }

    private RenameMetadataObjectTool rename(String lifecycleRefusal)
    {
        return new RenameMetadataObjectTool((projectName, timeoutMs) -> {
            settles.incrementAndGet();
            return "settled-refusal"; //$NON-NLS-1$
        })
        {
            @Override
            String lifecycleRefusalOrNull(String projectName)
            {
                gateCalls.incrementAndGet();
                assertEquals("TestConfiguration", projectName); //$NON-NLS-1$
                return lifecycleRefusal;
            }

            @Override
            String startOrAttachJob(String projectName, String objectFqn, String newName, boolean excludeText,
                int maxResults, int waitSeconds, long timeoutMs, IRenameAction action)
            {
                uiWork.incrementAndGet();
                return "job started"; //$NON-NLS-1$
            }
        };
    }

    private static Map<String, String> renameParams(String confirm)
    {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("projectName", "TestConfiguration"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("objectFqn", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("newName", "Goods"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("confirm", confirm); //$NON-NLS-1$
        return params;
    }

    /**
     * #1106 review: a rename preview of a restarting project is refused at once - no preview job is started (it
     * would first answer "accepted" and refuse only inside the job), no settle.
     */
    @Test
    public void aRenamePreviewOnARestartingProjectIsRefusedBeforeAJobStarts()
    {
        assertRefusedBeforeAnything(rename(REFUSAL).execute(renameParams("false"))); //$NON-NLS-1$
        assertEquals(1, gateCalls.get());
    }

    @Test
    public void aRenameConfirmOnARestartingProjectIsRefusedBeforeItsSettle()
    {
        assertRefusedBeforeAnything(rename(REFUSAL).execute(renameParams("true"))); //$NON-NLS-1$
    }

    /** A healthy preview still starts its job (where the settle runs). */
    @Test
    public void aRenamePreviewTheGateLetsThroughStartsItsJob()
    {
        assertEquals("job started", rename(null).execute(renameParams("false"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, gateCalls.get());
    }

    /** rename_metadata_object: the gate sits in front of the build wait and the cascade settle. */
    @Test
    public void aRenameOnARestartingProjectIsRefusedBeforeItsSettle()
    {
        RenameMetadataObjectTool.CascadeSettler settler = RenameMetadataObjectTool.lifecycleFirst(
            projectName -> REFUSAL, (projectName, timeoutMs) -> {
                settles.incrementAndGet();
                return null;
            });
        assertEquals(REFUSAL, settler.settle("TestConfiguration", 60_000L)); //$NON-NLS-1$
        assertEquals(0, settles.get());

        RenameMetadataObjectTool.CascadeSettler healthy = RenameMetadataObjectTool.lifecycleFirst(
            projectName -> null, (projectName, timeoutMs) -> {
                settles.incrementAndGet();
                return null;
            });
        assertEquals(null, healthy.settle("TestConfiguration", 60_000L)); //$NON-NLS-1$
        assertEquals(1, settles.get());
    }

    /**
     * #1106 review: the full lifecycle snapshot is read again OFF the UI thread right before the hand-off. The
     * first read lets the call through, a restart that began meanwhile is refused by the second: no UI work, no
     * mutation marker.
     */
    @Test
    public void aWriterWhoseProjectStartsRestartingAfterThePreflightIsRefusedBeforeTheHandOff()
    {
        AtomicInteger reads = new AtomicInteger();
        CreateMetadataTool create = new CreateMetadataTool()
        {
            @Override
            protected String validateRequest(Map<String, String> params)
            {
                return null;
            }

            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                return reads.incrementAndGet() == 1 ? null : REFUSAL;
            }

            @Override
            protected String executeOnUiThread(Map<String, String> params)
            {
                uiWork.incrementAndGet();
                throw new AssertionError("UI work started"); //$NON-NLS-1$
            }
        };
        // No project name: the static model/build gates between the two reads resolve a workspace project, which a
        // plain JVM has not; with no name they admit, so the call reaches the late re-check in any runtime.
        Map<String, String> noProject = new LinkedHashMap<>();
        noProject.put("fqn", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        assertRefusedBeforeAnything(create.execute(noProject));
        assertEquals("early read and late re-check", 2, reads.get()); //$NON-NLS-1$
    }

    /**
     * rename_metadata_object confirm: the gate reads null up front, the re-check right before the rename (after
     * the settle) refuses - the answer is the refusal and no mutation is reported.
     */
    @Test
    public void aRenameConfirmWhoseProjectStartsRestartingAfterTheSettleIsRefusedBeforeTheRename()
    {
        // The confirm path asks the SWT thread state and the pre-flight a workspace; a plain JVM has neither.
        try
        {
            org.eclipse.core.resources.ResourcesPlugin.getWorkspace();
        }
        catch (IllegalStateException e)
        {
            org.junit.Assume.assumeNoException("needs the OSGi workspace", e); //$NON-NLS-1$
        }
        AtomicInteger reads = new AtomicInteger();
        RenameMetadataObjectTool tool = new RenameMetadataObjectTool((projectName, timeoutMs) -> {
            settles.incrementAndGet();
            return null;
        })
        {
            @Override
            String lifecycleRefusalOrNull(String projectName)
            {
                return reads.incrementAndGet() == 1 ? null : REFUSAL;
            }
        };
        assertRefusedBeforeRename(tool.execute(renameParams("true"))); //$NON-NLS-1$
        assertEquals("early read and re-check", 2, reads.get()); //$NON-NLS-1$
        assertEquals("the settle ran between them", 1, settles.get()); //$NON-NLS-1$
    }

    private static void assertRefusedBeforeRename(String result)
    {
        JsonObject json = json(result);
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(REFUSAL, json.get("error").getAsString()); //$NON-NLS-1$
        assertFalse("a refusal before the rename is not a mutation", json.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("possibleApplied")); //$NON-NLS-1$
    }
}
