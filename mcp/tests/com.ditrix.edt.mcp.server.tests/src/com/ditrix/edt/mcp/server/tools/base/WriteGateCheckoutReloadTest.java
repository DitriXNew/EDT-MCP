/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * #922 (Codex P1 on #928): the writers on the STRICT gate ({@code delete_metadata}, {@code apply_quick_fix}) are
 * refused after this server's branch switch exactly like the writers on the model gate.
 */
public class WriteGateCheckoutReloadTest
{
    private static final String RELOAD = "reload"; //$NON-NLS-1$

    @Test
    public void aStrictWriterAsksTheCheckoutReloadFirst()
    {
        assertEquals(RELOAD, AbstractMetadataWriteTool.writeGateError(true, () -> RELOAD, () -> null, () -> "model")); //$NON-NLS-1$
    }

    @Test
    public void aStrictWriterWithoutAReloadUsesTheStrictGate()
    {
        assertEquals("strict", AbstractMetadataWriteTool.writeGateError(true, () -> null, () -> "strict", //$NON-NLS-1$ //$NON-NLS-2$
            () -> "model")); //$NON-NLS-1$
        assertNull(AbstractMetadataWriteTool.writeGateError(true, () -> null, () -> null, () -> "model")); //$NON-NLS-1$
    }

    /** The model gate carries the reload check itself; it is not asked twice. */
    @Test
    public void aModelGateWriterUsesTheModelGateOnly()
    {
        assertEquals("model", AbstractMetadataWriteTool.writeGateError(false, () -> { //$NON-NLS-1$
            throw new AssertionError("asked twice"); //$NON-NLS-1$
        }, () -> "strict", () -> "model")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Codex round 5 on #928: the reload is asked again on the UI thread, right before the write - a branch change
     * that registered while the call waited for the UI thread refuses the write instead of being written into.
     */
    @Test
    public void aReloadRegisteredWhileWaitingForTheUiThreadRefusesTheWrite() throws Exception
    {
        String refused = AbstractMetadataWriteTool.recheckedOnUiThread(() -> RELOAD, () -> {
            throw new AssertionError("written into a reloading model"); //$NON-NLS-1$
        });
        assertTrue(refused, refused.contains(RELOAD) && refused.contains("\"success\":false")); //$NON-NLS-1$

        assertEquals("written", AbstractMetadataWriteTool.recheckedOnUiThread(() -> null, () -> "written")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The write tools' shared execute path makes that UI-thread re-check, for the project the call names. */
    @Test
    public void theUiThreadWorkReChecksTheReload() throws Exception
    {
        java.io.File dir = new java.io.File(System.getProperty("user.dir")); //$NON-NLS-1$
        java.io.File source = null;
        for (int i = 0; i < 12 && dir != null && source == null; i++)
        {
            java.io.File candidate = new java.io.File(dir, "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/" //$NON-NLS-1$
                + "mcp/server/tools/base/AbstractMetadataWriteTool.java"); //$NON-NLS-1$
            source = candidate.isFile() ? candidate : null;
            dir = dir.getParentFile();
        }
        assertTrue("AbstractMetadataWriteTool.java not found", source != null); //$NON-NLS-1$
        String text = java.nio.file.Files.readString(source.toPath(), java.nio.charset.StandardCharsets.UTF_8);
        String flat = text.replaceAll("\\s+", " "); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(flat.contains("recheckedOnUiThread(() -> uiThreadRefusalOrNull(registeredBefore), " //$NON-NLS-1$
            + "() -> invocation.execute(params, call))")); //$NON-NLS-1$
    }

    /** A write tool whose gates are seams; the full lifecycle snapshot must never be asked by the UI re-check. */
    private static final class Gates extends com.ditrix.edt.mcp.server.tools.impl.CreateMetadataTool
    {
        String reload;
        String cheap;
        int cheapCalls;
        boolean lastRegisteredBefore;

        @Override
        protected String lifecycleRefusalOrNull(String projectName)
        {
            throw new AssertionError("the full lifecycle snapshot was read on the UI thread"); //$NON-NLS-1$
        }

        @Override
        protected String checkoutReloadOnUiThreadOrNull(String projectName)
        {
            return reload;
        }

        @Override
        protected String uiThreadLifecycleRefusalOrNull(String projectName, boolean registeredBefore)
        {
            cheapCalls++;
            lastRegisteredBefore = registeredBefore;
            assertEquals("TestConfiguration", projectName); //$NON-NLS-1$
            return cheap;
        }
    }

    /**
     * #1106 review: EDT's restart jobs need the UI thread, so the UI-thread re-check asks only the cheap lifecycle
     * read (own restart-queue entry, isStarted) - after the reload, and never the full snapshot.
     */
    @Test
    public void theUiThreadReCheckAsksOnlyTheCheapLifecycleRead()
    {
        Gates gates = new Gates();
        assertEquals(null, ((AbstractMetadataWriteTool) gates).uiThreadRefusalOrNull("TestConfiguration", true)); //$NON-NLS-1$
        assertEquals(1, gates.cheapCalls);
        assertTrue("the off-UI registration fact reaches the cheap re-check", gates.lastRegisteredBefore); //$NON-NLS-1$

        gates.cheap = "restarting"; //$NON-NLS-1$
        assertEquals("restarting", ((AbstractMetadataWriteTool) gates).uiThreadRefusalOrNull("TestConfiguration", //$NON-NLS-1$ //$NON-NLS-2$
            false));

        gates.reload = RELOAD;
        assertEquals(RELOAD, ((AbstractMetadataWriteTool) gates).uiThreadRefusalOrNull("TestConfiguration", false)); //$NON-NLS-1$
        assertEquals("not asked after a reload refusal", 2, gates.cheapCalls); //$NON-NLS-1$
    }

    /**
     * #1106: the lifecycle is asked again on the UI thread, after the reload: a restart that began during the
     * pre-flight refuses the write instead of running into a restarting project.
     */
    @Test
    public void aRestartThatBeganDuringThePreflightRefusesTheWriteOnTheUiThread() throws Exception
    {
        String refused = AbstractMetadataWriteTool.recheckedOnUiThread(
            () -> AbstractMetadataWriteTool.firstRefusal(null, () -> "restarting"), () -> { //$NON-NLS-1$
                throw new AssertionError("written into a restarting project"); //$NON-NLS-1$
            });
        assertTrue(refused, refused.contains("restarting") && refused.contains("\"success\":false")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(RELOAD, AbstractMetadataWriteTool.firstRefusal(RELOAD, () -> {
            throw new AssertionError("asked after a reload refusal"); //$NON-NLS-1$
        }));
        assertEquals(null, AbstractMetadataWriteTool.firstRefusal(null, () -> null));
    }

    /**
     * #1154: the UI-thread re-check runs for every gated project in order - a cross-project clone's destination
     * with its own registration fact - and stops at the first refusal.
     */
    @Test
    public void theUiThreadReCheckCoversEveryGatedProject()
    {
        java.util.List<String> asked = new java.util.ArrayList<>();
        java.util.Map<String, Boolean> facts = new java.util.HashMap<>();
        com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool clone =
            new com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool()
            {
                @Override
                protected String checkoutReloadOnUiThreadOrNull(String projectName)
                {
                    return null;
                }

                @Override
                protected String uiThreadLifecycleRefusalOrNull(String projectName, boolean registeredBefore)
                {
                    asked.add(projectName);
                    facts.put(projectName, registeredBefore);
                    return "Dest".equals(projectName) ? "dest-restarting" : null; //$NON-NLS-1$ //$NON-NLS-2$
                }
            };
        java.util.Map<String, Boolean> registered = new java.util.LinkedHashMap<>();
        registered.put("Src", Boolean.TRUE); //$NON-NLS-1$
        registered.put("Dest", Boolean.FALSE); //$NON-NLS-1$
        assertEquals("dest-restarting", ((AbstractMetadataWriteTool) clone).uiThreadRefusalOrNull(registered)); //$NON-NLS-1$
        assertEquals(java.util.List.of("Src", "Dest"), asked); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.FALSE, facts.get("Dest")); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, facts.get("Src")); //$NON-NLS-1$
    }

    /** #1154: which projects the shared gate covers. */
    @Test
    public void theGatedProjectsAreTheSourceAndACrossProjectDestination()
    {
        java.util.Map<String, String> params = new java.util.HashMap<>();
        params.put("projectName", "Src"); //$NON-NLS-1$ //$NON-NLS-2$
        com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool clone =
            new com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool();
        assertEquals(java.util.List.of("Src"), clone.lifecycleGatedProjects(params)); //$NON-NLS-1$
        params.put("targetProjectName", " "); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src"), clone.lifecycleGatedProjects(params)); //$NON-NLS-1$
        params.put("targetProjectName", "Src"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src"), clone.lifecycleGatedProjects(params)); //$NON-NLS-1$
        params.put("targetProjectName", "Dest"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src", "Dest"), clone.lifecycleGatedProjects(params)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(java.util.List.of("Src", "Dest"), //$NON-NLS-1$ //$NON-NLS-2$
            new com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool().lifecycleGatedProjects(params));
        assertEquals(java.util.List.of("Src"), new Gates().lifecycleGatedProjects(params)); //$NON-NLS-1$
    }
}
