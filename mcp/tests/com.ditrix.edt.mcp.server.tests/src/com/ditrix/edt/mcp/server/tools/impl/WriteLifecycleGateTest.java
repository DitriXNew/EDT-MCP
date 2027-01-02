// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ditrix.edt.mcp.server.tools.rename.HostedRename;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreflight;
import com.ditrix.edt.mcp.server.tools.rename.RenamePreviewJobs;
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
            String startOrAttachJob(RenamePreviewJobs.PreviewRequest request, int waitSeconds,
                HostedRename.IRenameAction action)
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
        RenamePreflight.CascadeSettler settler = RenamePreflight.lifecycleFirst(
            projectName -> REFUSAL, (projectName, timeoutMs) -> {
                settles.incrementAndGet();
                return null;
            });
        assertEquals(REFUSAL, settler.settle("TestConfiguration", 60_000L)); //$NON-NLS-1$
        assertEquals(0, settles.get());

        RenamePreflight.CascadeSettler healthy = RenamePreflight.lifecycleFirst(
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

            @Override
            String unknownProjectOrNull(String projectName)
            {
                return null;
            }
        };
        assertRefusedBeforeRename(tool.execute(renameParams("true"))); //$NON-NLS-1$
        assertEquals("early read and re-check", 2, reads.get()); //$NON-NLS-1$
        assertEquals("the settle ran between them", 1, settles.get()); //$NON-NLS-1$
    }

    /**
     * #1106 review (P1): the confirm's rename is dispatched to the UI thread, where a restart may have begun while it
     * was queued. The cheap UI-thread re-check runs INSIDE the dispatched body, right before the rename: a refusal
     * there answers with the refusal, the rename never runs and no mutation is reported.
     */
    @Test
    public void aRenameConfirmIsReCheckedInsideTheUiThreadBodyRightBeforeTheRename() throws Exception
    {
        java.util.List<String> order = new java.util.ArrayList<>();
        HostedRename.IRenameAction refused = HostedRename.hostedAction("Catalog.Products", //$NON-NLS-1$
            "Goods", true, body -> { //$NON-NLS-1$
                order.add("dispatched"); //$NON-NLS-1$
                body.run();
            }, HostedRename.recheckedWork(() -> {
                order.add("re-checked"); //$NON-NLS-1$
                return REFUSAL;
            }, (progress, monitor) -> {
                throw new AssertionError("renamed a restarting project"); //$NON-NLS-1$
            }));
        assertRefusedBeforeRename(refused.rename(new com.ditrix.edt.mcp.server.tools.rename.RenameProgress(),
            new org.eclipse.core.runtime.NullProgressMonitor()));
        assertEquals(java.util.List.of("dispatched", "re-checked"), order); //$NON-NLS-1$ //$NON-NLS-2$

        HostedRename.IRenameAction healthy = HostedRename.hostedAction("Catalog.Products", //$NON-NLS-1$
            "Goods", true, Runnable::run, //$NON-NLS-1$
            HostedRename.recheckedWork(() -> null, (progress, monitor) -> "renamed")); //$NON-NLS-1$
        assertEquals("renamed", healthy.rename(new com.ditrix.edt.mcp.server.tools.rename.RenameProgress(), //$NON-NLS-1$
            new org.eclipse.core.runtime.NullProgressMonitor()));
    }

    /** The production confirm wires that re-check, with the registration read off the UI thread before it. */
    @Test
    public void theProductionRenameConfirmWiresTheUiThreadReCheck() throws Exception
    {
        String flat = source("tools/rename/RenameOperation.java"); //$NON-NLS-1$
        assertTrue(flat.contains("hostedAction(objectFqn, newName, confirm, ReadToolExecution::dispatch, !confirm " //$NON-NLS-1$
            + "? rename : HostedRename.recheckedWork(() -> lifecycle.uiRefusal().apply(projectName, " //$NON-NLS-1$
            + "registeredAtLateCheck.get()), rename))")); //$NON-NLS-1$
        assertTrue(flat.contains("registeredAtLateCheck.set(Boolean.TRUE.equals(" //$NON-NLS-1$
            + "lifecycle.registered().apply(projectName))); String late = lifecycle.refusal().apply(projectName);")); //$NON-NLS-1$
    }

    /** The shared writers read the registration off the UI thread before their late full re-check, too. */
    @Test
    public void theSharedWritersReadTheRegistrationBeforeTheLateReCheck() throws Exception
    {
        String flat = source("tools/base/AbstractMetadataWriteTool.java"); //$NON-NLS-1$
        assertTrue(flat.contains("Map<String, Boolean> registeredBefore = registeredBeforeHandOff(gated); " //$NON-NLS-1$
            + "String lateLifecycle = lifecycleRefusalOrNull(gated);")); //$NON-NLS-1$
        assertTrue(flat.contains("registered.put(name, Boolean.TRUE.equals(registeredBeforeHandOffOrNull(name)));")); //$NON-NLS-1$
    }

    private static final String DEST_REFUSAL = "EDT is restarting project 'Dest': ... Nothing ran. " //$NON-NLS-1$
        + "clone_metadata_object was refused before any change. Please wait and retry."; //$NON-NLS-1$

    /** A clone tool whose gates are seams: records the projects asked, refuses for {@code refused} from read n on. */
    private class CloneGates extends CloneMetadataObjectTool
    {
        final java.util.List<String> asked = new java.util.ArrayList<>();
        final java.util.List<String> registrationsRead = new java.util.ArrayList<>();
        final String refused;
        final int refuseFromRead;
        int preflights;

        CloneGates(String refused, int refuseFromRead)
        {
            this.refused = refused;
            this.refuseFromRead = refuseFromRead;
        }

        @Override
        protected String validateRequest(Map<String, String> params)
        {
            return null;
        }

        @Override
        protected String lifecycleRefusalOrNull(String projectName)
        {
            asked.add(projectName);
            long reads = asked.stream().filter(name -> java.util.Objects.equals(name, refused)).count();
            return java.util.Objects.equals(projectName, refused) && reads >= refuseFromRead ? DEST_REFUSAL : null;
        }

        @Override
        protected Boolean registeredBeforeHandOffOrNull(String projectName)
        {
            registrationsRead.add(projectName);
            return Boolean.TRUE;
        }

        @Override
        protected String beforeUiThreadOrError(Map<String, String> params)
        {
            preflights++;
            return null;
        }

        @Override
        protected String executeClone(Map<String, String> params,
            com.ditrix.edt.mcp.server.utils.CloneCallEvidence evidence)
        {
            uiWork.incrementAndGet();
            throw new AssertionError("clone work started"); //$NON-NLS-1$
        }
    }

    private static Map<String, String> cloneParams(String source, String target)
    {
        Map<String, String> params = new LinkedHashMap<>();
        if (source != null)
        {
            params.put("projectName", source); //$NON-NLS-1$
        }
        params.put("fqn", "Catalog.Products"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("newName", "Products2"); //$NON-NLS-1$ //$NON-NLS-2$
        params.put("confirm", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        if (target != null)
        {
            params.put("targetProjectName", target); //$NON-NLS-1$
        }
        return params;
    }

    private void assertCloneRefused(String result)
    {
        JsonObject json = json(result);
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(DEST_REFUSAL, json.get("error").getAsString()); //$NON-NLS-1$
        assertFalse("a refusal before the clone is not a mutation", json.has("mutationCommitted")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(json.has("possibleApplied")); //$NON-NLS-1$
        assertEquals("no clone work", 0, uiWork.get()); //$NON-NLS-1$
    }

    /**
     * #1154: a cross-project clone whose DESTINATION is restarting (or registered and not started) is refused by
     * the pre-gate - after the source passed, before the clone's pre-flight (exports, model gate) and any UI work.
     */
    @Test
    public void aCrossProjectCloneToARestartingDestinationIsRefusedBeforeItsPreflight()
    {
        CloneGates clone = new CloneGates("Dest", 1); //$NON-NLS-1$
        assertCloneRefused(clone.execute(cloneParams("Src", "Dest"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src", "Dest"), clone.asked); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("no pre-flight", 0, clone.preflights); //$NON-NLS-1$
    }

    /**
     * #1154: the destination is read again OFF the UI thread right before the hand-off - its registration first,
     * like the source's - and a restart that began during the pre-flight is refused there, before any clone work.
     */
    @Test
    public void aCrossProjectCloneWhoseDestinationStartsRestartingAfterThePreflightIsRefusedBeforeTheHandOff()
    {
        CloneGates clone = new CloneGates("Dest", 2); //$NON-NLS-1$
        // No source name: the static model/build gates between the two reads admit a call that names no project,
        // so the call reaches the late re-check in a plain JVM (see the create_metadata test above).
        assertCloneRefused(clone.execute(cloneParams(null, "Dest"))); //$NON-NLS-1$
        assertEquals(1, clone.preflights);
        java.util.List<String> both = java.util.Arrays.asList(null, "Dest"); //$NON-NLS-1$
        assertEquals(both, clone.registrationsRead);
        assertEquals(java.util.Arrays.asList(null, "Dest", null, "Dest"), clone.asked); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** #1154: a clone inside one project (no or the same targetProjectName) keeps the single source gate. */
    @Test
    public void aSourceOnlyCloneGatesOnlyTheSource()
    {
        CloneGates same = new CloneGates("Src", 1); //$NON-NLS-1$
        same.execute(cloneParams("Src", "Src")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src"), same.asked); //$NON-NLS-1$
        CloneGates none = new CloneGates("Src", 1); //$NON-NLS-1$
        none.execute(cloneParams("Src", null)); //$NON-NLS-1$
        assertEquals(java.util.List.of("Src"), none.asked); //$NON-NLS-1$
    }

    /** #1154: a healthy destination passes the gate - the clone's own pre-flight runs. */
    @Test
    public void aCrossProjectCloneToAHealthyDestinationPassesTheGate()
    {
        CloneGates clone = new CloneGates(null, Integer.MAX_VALUE)
        {
            @Override
            protected String beforeUiThreadOrError(Map<String, String> params)
            {
                preflights++;
                return "preflight-reached"; //$NON-NLS-1$
            }
        };
        String result = clone.execute(cloneParams("Src", "Dest")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("preflight-reached", json(result).get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, clone.preflights);
        assertEquals(java.util.List.of("Src", "Dest"), clone.asked); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** #1154: clone_metadata_set always writes another project; its destination is gated with its source. */
    @Test
    public void aCloneSetGatesItsDestinationToo()
    {
        AtomicInteger setPreflights = new AtomicInteger();
        java.util.List<String> asked = new java.util.ArrayList<>();
        CloneMetadataSetTool set = new CloneMetadataSetTool()
        {
            @Override
            protected String validateRequest(Map<String, String> params)
            {
                return null;
            }

            @Override
            protected String lifecycleRefusalOrNull(String projectName)
            {
                asked.add(projectName);
                return "Dest".equals(projectName) ? DEST_REFUSAL : null; //$NON-NLS-1$
            }

            @Override
            protected String beforeUiThreadOrError(Map<String, String> params)
            {
                setPreflights.incrementAndGet();
                return null;
            }
        };
        assertCloneRefused(set.execute(cloneParams("Src", "Dest"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src", "Dest"), asked); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, setPreflights.get());
    }

    private static String source(String relative) throws java.io.IOException
    {
        java.io.File dir = new java.io.File(System.getProperty("user.dir")); //$NON-NLS-1$
        java.io.File source = null;
        for (int i = 0; i < 12 && dir != null && source == null; i++)
        {
            java.io.File candidate = new java.io.File(dir,
                "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/" + relative); //$NON-NLS-1$
            source = candidate.isFile() ? candidate : null;
            dir = dir.getParentFile();
        }
        assertTrue(relative + " not found", source != null); //$NON-NLS-1$
        return java.nio.file.Files.readString(source.toPath(), java.nio.charset.StandardCharsets.UTF_8)
            .replaceAll("\\s+", " "); //$NON-NLS-1$ //$NON-NLS-2$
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
