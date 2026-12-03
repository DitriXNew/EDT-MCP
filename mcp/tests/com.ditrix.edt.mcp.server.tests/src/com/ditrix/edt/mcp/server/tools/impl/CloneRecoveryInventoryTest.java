/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.MetadataCloneFilesFixture;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDiskVerifier;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Every post-commit exit of both clone tools must leave a complete recovery inventory. */
public class CloneRecoveryInventoryTest
{
    private static final Map<String, String> PARAMS = Map.of("projectName", "Source", "targetProjectName", "Target");

    private static String applied(boolean set)
    {
        return "{\"success\":true,\"action\":\"cloned\",\"targetProjectName\":\"Target\","
            + (set ? "\"cloneModelHashes\":{\"Catalog.Copy\":\"h\",\"Role.Copy\":\"h\"},"
                : "\"fqn\":\"Catalog.Copy\",\"cloneModelHash\":\"h\",")
            + "\"resources\":[{\"file\":\"Copy/Module.bsl\",\"modeled\":false,\"sourceHash\":\"expected\"},"
            + "{\"file\":\"Configuration.mdo\",\"modeled\":true}],\"warning\":\"inspect before retry\"}";
    }

    private static String await(boolean set, String result, DiskExportState state, boolean broken)
    {
        WriteScope scope = new WriteScope();
        scope.wrote("Target");
        class ObjectTool extends CloneMetadataObjectTool
        {
            @Override
            protected IExportEnvironment exportEnvironment()
            {
                return (project, timeout) -> {
                    if (broken) throw new IllegalStateException("barrier broke");
                    return state;
                };
            }

            String call() { return awaitDiskExport(PARAMS, result, scope); }
        }
        class SetTool extends CloneMetadataSetTool
        {
            @Override
            protected IExportEnvironment exportEnvironment()
            {
                return (project, timeout) -> {
                    if (broken) throw new IllegalStateException("barrier broke");
                    return state;
                };
            }

            String call() { return awaitDiskExport(PARAMS, result, scope); }
        }
        return set ? new SetTool().call() : new ObjectTool().call();
    }

    private static void inventory(boolean set, String result, String reason)
    {
        JsonObject error = JsonParser.parseString(result).getAsJsonObject();
        JsonObject committed = JsonParser.parseString(applied(set)).getAsJsonObject();
        assertFalse(result, error.get("success").getAsBoolean());
        assertTrue(result, error.get("mutationCommitted").getAsBoolean());
        assertFalse(result, error.has("mutationOutcomeUnknown"));
        if (set) assertEquals(List.of("Catalog.Copy", "Role.Copy").toString(),
            error.getAsJsonArray("fqns").asList().stream().map(e -> e.getAsString()).toList().toString());
        else assertEquals("Catalog.Copy", error.get("fqn").getAsString());
        assertEquals(committed.get("resources"), error.get("resources"));
        assertEquals(committed.get("warning"), error.get("warning"));
        assertTrue(result, error.get("error").getAsString().contains(reason));
    }

    @Test
    public void refusedExportSubmissionKeepsInventoryThroughTheBarrier()
    {
        for (boolean set : List.of(false, true))
        {
            String partial = set ? CloneMetadataObjectTool.partialSet(List.of("Catalog.Copy"), "submission refused",
                null, true).toJson() : CloneMetadataObjectTool.partial("Catalog.Copy", "submission refused");
            String enriched = CloneMetadataObjectTool.committedFailure(applied(set), partial);
            inventory(set, await(set, enriched, DiskExportState.PENDING, false), "submission refused");
        }
    }

    @Test
    public void pendingExportTimeoutKeepsInventory()
    {
        for (boolean set : List.of(false, true))
            inventory(set, await(set, applied(set), DiskExportState.PENDING, false), "not confirmed");
    }

    @Test
    public void unobservableExportKeepsInventoryEvenWithFqnsAlreadyPresent()
    {
        for (boolean set : List.of(false, true))
            inventory(set, await(set, applied(set), DiskExportState.UNOBSERVABLE, false), "unobservable");
    }

    @Test
    public void barrierExceptionKeepsInventory()
    {
        for (boolean set : List.of(false, true))
            inventory(set, await(set, applied(set), DiskExportState.DRAINED, true), "barrier broke");
    }

    @Test
    public void exportSubmissionExceptionIsKnownCommitted()
    {
        for (boolean set : List.of(false, true))
        {
            String partial = set ? CloneMetadataObjectTool.partialSet(List.of(), "submission threw", null, false)
                .toJson() : CloneMetadataObjectTool.partial("Catalog.Copy", "submission threw");
            inventory(set, CloneMetadataObjectTool.committedFailure(applied(set), partial), "submission threw");
        }
    }

    @Test
    public void missingFileVerificationKeepsInventory() throws Exception
    {
        verifyFile(false);
    }

    @Test
    public void corruptFileVerificationKeepsInventory() throws Exception
    {
        verifyFile(true);
    }

    private static void verifyFile(boolean exists) throws Exception
    {
        var file = MetadataCloneFilesFixture.file("Copy/Module.bsl", exists, "corrupt bytes");
        for (boolean set : List.of(false, true))
        {
            String result = CloneMetadataObjectTool.keepInventory(applied(set), new WriteScope(), (p, r, s) -> {
                IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> MetadataCloneDiskVerifier.verifyCopiedFile(file, "expected"));
                return set ? CloneMetadataObjectTool.partialSet(List.of("Catalog.Copy", "Role.Copy"),
                    failure.getMessage(), null, true).toJson()
                    : CloneMetadataObjectTool.partial("Catalog.Copy", failure.getMessage());
            }, PARAMS);
            inventory(set, result, exists ? "Copied bytes differ" : "Missing clone file");
        }
    }
}
