// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneVerification;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.CommittedCloneInventory;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataCloneFilesFixture;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Every row uses the actual invocation completion, export barrier, refresh and verifier. */
public class CloneRecoveryInventoryTest
{
    private static final Map<String, String> PARAMS = Map.of("projectName", "Source", "targetProjectName", "Target");

    enum Exit
    {
        VERIFIED, EXPORT_REFUSED, EXPORT_SUBMISSION_THREW, WORKSPACE_RELEASE_THREW, DD_CLEANUP_THREW,
        EXPORT_PENDING, EXPORT_UNOBSERVABLE, BARRIER_THREW, MODEL_UNAVAILABLE, CLONE_HASH_CHANGED,
        RESOURCE_MODEL_MISSING, RESOURCE_MODEL_CHANGED, FILE_MISSING, FILE_HASH_CHANGED, FILE_READ_FAILED,
        ROOT_UUID_CHANGED, ROOT_NAME_CHANGED, ROOT_XML_INVALID, REGISTRATION_ABSENT, REGISTRATION_UNVERIFIABLE,
        VERIFICATION_THREW, CALLBACK_THREW, WRAPPER_THREW, IDENTITY_AND_MANIFEST_REPLACED, NULL_RESULT, INVALID_RESULT,
        COMMITTED_ERROR_PENDING, COMMITTED_ERROR_UNOBSERVABLE, COMMITTED_ERROR_BARRIER_THREW
    }

    /** Only platform edges are mocked; all verification decisions run in production code. */
    private static final class Fixture implements CloneVerification.Verification
    {
        final Exit exit;
        final boolean set;
        final IBmModel model = mock(IBmModel.class);
        final Map<String, IFile> files = new LinkedHashMap<>();
        final JsonObject applied = new JsonObject();
        final WriteScope scope = new WriteScope();
        final String committed;
        boolean publishCommit = true;

        Fixture(boolean set, Exit exit) throws Exception
        {
            this.exit = exit;
            this.set = set;
            Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
            var clone = MdClassFactory.eINSTANCE.createCatalog();
            clone.setName("Copy");
            clone.setUuid(UUID.randomUUID());
            config.getCatalogs().add(clone);
            Role role = MdClassFactory.eINSTANCE.createRole();
            role.setName("Copy");
            role.setUuid(UUID.randomUUID());
            config.getRoles().add(role);
            IBmObject configRoot = mock(IBmObject.class, withSettings().extraInterfaces(Configuration.class)
                .defaultAnswer(delegatesTo(config)));
            IBmObject roleRoot = mock(IBmObject.class, withSettings().extraInterfaces(Role.class)
                .defaultAnswer(delegatesTo(role)));
            IBmTransaction tx = mock(IBmTransaction.class);
            when(tx.getTopObjectByFqn("Configuration")).thenReturn(configRoot);
            when(tx.getTopObjectByFqn("Role.Copy")).thenReturn(exit == Exit.RESOURCE_MODEL_MISSING ? null : roleRoot);
            when(model.executeReadonlyTask(any())).thenAnswer(call ->
                ((IBmTask<?>)call.getArgument(0)).execute(tx, null));
            applied.addProperty("success", true);
            applied.addProperty("action", "cloned");
            applied.addProperty("targetProjectName", "Target");
            applied.addProperty("sourceFqn", "Catalog.Source");
            JsonObject hashes = new JsonObject();
            hashes.addProperty("Catalog.Copy", exit == Exit.CLONE_HASH_CHANGED ? "stale hash"
                : ContentHash.of(MetadataClonePlan.postconditionFingerprint(clone)));
            hashes.addProperty("Role.Copy", ContentHash.of(MetadataClonePlan.postconditionFingerprint(role)));
            if (set)
            {
                applied.add("cloneModelHashes", hashes);
                JsonArray objects = new JsonArray();
                for (String fqn : hashes.keySet())
                {
                    JsonObject object = new JsonObject();
                    object.addProperty("fqn", fqn);
                    objects.add(object);
                }
                applied.add("objects", objects);
            }
            else
            {
                applied.addProperty("fqn", "Catalog.Copy");
                applied.addProperty("cloneModelHash", hashes.get("Catalog.Copy").getAsString());
            }
            applied.addProperty("configurationFile", "Configuration.mdo");
            applied.addProperty("warning", "inspect before retry");
            applied.addProperty("persisted", false);
            JsonArray resources = new JsonArray();
            String xml = exit == Exit.ROOT_XML_INVALID ? "" : "<Catalog uuid=\""
                + (exit == Exit.ROOT_UUID_CHANGED ? "wrong" : clone.getUuid()) + "\"><name>"
                + (exit == Exit.ROOT_NAME_CHANGED ? "Wrong" : "Copy") + "</name></Catalog>";
            JsonObject root = resource(resources, "Copy.mdo", xml, false);
            root.addProperty("expectedRoot", true);
            root.addProperty("uuid", clone.getUuid().toString());
            root.addProperty("name", "Copy");
            JsonObject module = resource(resources, "Module.bsl", "// Catalog.Source\n", false);
            if (exit == Exit.FILE_MISSING) when(files.get("Module.bsl").exists()).thenReturn(false);
            if (exit == Exit.FILE_HASH_CHANGED) module.addProperty("sourceHash", "wrong hash");
            if (exit == Exit.FILE_READ_FAILED) when(files.get("Module.bsl").getContents(true)).thenThrow(
                new CoreException(new Status(IStatus.ERROR, "test", "file read failed")));
            JsonObject modelResource = resource(resources, "Role.mdo", "<Role/>", true);
            modelResource.addProperty("modelFqn", "Role.Copy");
            modelResource.addProperty("modelHash", exit == Exit.RESOURCE_MODEL_CHANGED ? "stale hash"
                : ContentHash.of(MetadataClonePlan.postconditionFingerprint(roleRoot)));
            resource(resources, "Picture.zip", "PK\u0003\u0004binary", false).addProperty("pictureContent", true);
            resource(resources, "Configuration.mdo", "<Configuration/>", false);
            applied.add("resources", resources);
            committed = GsonProvider.toJson(applied);
        }

        private JsonObject resource(JsonArray resources, String path, String text, boolean modeled) throws Exception
        {
            files.put(path, MetadataCloneFilesFixture.file(path, true, text));
            JsonObject resource = new JsonObject();
            resource.addProperty("file", path);
            resource.addProperty("modeled", modeled);
            resource.addProperty("copied", true);
            resource.addProperty("sourceHash", MetadataClonePlan.bytesHash(text.getBytes(StandardCharsets.UTF_8)));
            resources.add(resource);
            return resource;
        }

        String execute(CloneCallEvidence evidence)
        {
            if (!publishCommit) return ToolResult.error("pre-commit refusal").toJson();
            evidence.write(() -> {
                evidence.enterTransaction();
                if (set) evidence.plan(List.of("Catalog.Copy", "Role.Copy"));
                else evidence.plan("Catalog.Copy");
                return committed;
            });
            scope.wrote("Target");
            return switch (exit)
            {
                case WORKSPACE_RELEASE_THREW, DD_CLEANUP_THREW -> throw new IllegalStateException(exit.name());
                case EXPORT_REFUSED, EXPORT_SUBMISSION_THREW, COMMITTED_ERROR_PENDING,
                    COMMITTED_ERROR_UNOBSERVABLE, COMMITTED_ERROR_BARRIER_THREW -> set
                    ? CloneProblems.partialSet(List.of(), exit.name(), null, false).toJson()
                    : CloneProblems.partial(null, exit.name());
                case IDENTITY_AND_MANIFEST_REPLACED -> ToolResult.error(exit.name())
                    .put("fqns", List.of("Wrong.Fqn")).put("resources", List.of()).toJson();
                case NULL_RESULT -> null;
                case INVALID_RESULT -> "invalid result";
                default -> committed;
            };
        }

        DiskExportState export()
        {
            return switch (exit)
            {
                case BARRIER_THREW, COMMITTED_ERROR_BARRIER_THREW -> throw new IllegalStateException(exit.name());
                case EXPORT_PENDING, EXPORT_REFUSED, COMMITTED_ERROR_PENDING -> DiskExportState.PENDING;
                case EXPORT_UNOBSERVABLE, COMMITTED_ERROR_UNOBSERVABLE -> DiskExportState.UNOBSERVABLE;
                default -> DiskExportState.DRAINED;
            };
        }

        @Override public IBmModel model()
        {
            if (exit == Exit.VERIFICATION_THREW) throw new IllegalStateException(exit.name());
            return exit == Exit.MODEL_UNAVAILABLE ? null : model;
        }
        @Override public IFile file(String path) { return files.get(path); }
        @Override public MetadataRegistration.State registration(String file, String fqn)
        {
            return switch (exit)
            {
                case REGISTRATION_ABSENT -> MetadataRegistration.State.ABSENT;
                case REGISTRATION_UNVERIFIABLE -> MetadataRegistration.State.UNVERIFIABLE;
                default -> MetadataRegistration.State.PRESENT;
            };
        }
    }

    private static String drive(Callable<String> invoke, Function<String, String> afterExport, Exit exit)
    {
        String result;
        try { result = invoke.call(); }
        catch (Exception e) { result = ToolResult.error(e.getMessage()).toJson(); }
        result = afterExport.apply(result);
        if (exit == Exit.WRAPPER_THREW) throw new IllegalStateException(exit.name());
        return result;
    }

    private static String run(Fixture fixture)
    {
        class ObjectTool extends CloneMetadataObjectTool
        {
            @Override protected String executeClone(Map<String, String> params, CloneCallEvidence evidence)
            { return fixture.execute(evidence); }
            @Override protected IExportEnvironment exportEnvironment()
            { return (project, timeout) -> fixture.export(); }
            @Override protected CloneVerification.Verification cloneVerification(String name)
            {
                if (fixture.exit == Exit.CALLBACK_THREW) throw new IllegalStateException(fixture.exit.name());
                return fixture;
            }
            String call()
            {
                var invocation = invocation();
                return invocation.complete(fixture.scope, () -> drive(
                    () -> invocation.execute(PARAMS, invocation.callEvidence()),
                    result -> invocation.afterExport(PARAMS, awaitDiskExport(PARAMS, result, fixture.scope)), fixture.exit));
            }
        }
        class SetTool extends CloneMetadataSetTool
        {
            @Override protected String executeClone(Map<String, String> params, CloneCallEvidence evidence)
            { return fixture.execute(evidence); }
            @Override protected IExportEnvironment exportEnvironment()
            { return (project, timeout) -> fixture.export(); }
            @Override protected CloneVerification.Verification cloneVerification(String name)
            {
                if (fixture.exit == Exit.CALLBACK_THREW) throw new IllegalStateException(fixture.exit.name());
                return fixture;
            }
            String call()
            {
                var invocation = invocation();
                return invocation.complete(fixture.scope, () -> drive(
                    () -> invocation.execute(PARAMS, invocation.callEvidence()),
                    result -> invocation.afterExport(PARAMS, awaitDiskExport(PARAMS, result, fixture.scope)), fixture.exit));
            }
        }
        return fixture.set ? new SetTool().call() : new ObjectTool().call();
    }

    private static void everyExit(boolean set) throws Exception
    {
        for (Exit exit : Exit.values())
        {
            Fixture fixture = new Fixture(set, exit);
            String result = run(fixture);
            JsonObject response = JsonParser.parseString(result).getAsJsonObject();
            String label = (set ? "set " : "object ") + exit + ": " + result;
            if (exit == Exit.VERIFIED)
            {
                assertTrue(label, response.get("success").getAsBoolean());
                assertTrue(label, response.get("persisted").getAsBoolean());
                assertEquals(label, 5, response.getAsJsonArray("resources").size());
                for (var resource : response.getAsJsonArray("resources"))
                    assertTrue(label, resource.getAsJsonObject().get("verified").getAsBoolean());
            }
            else
            {
                assertFalse(label, response.get("success").getAsBoolean());
                assertTrue(label, response.get("mutationCommitted").getAsBoolean());
                assertFalse(label, response.has("mutationOutcomeUnknown"));
                assertFalse(label, response.get("persisted").getAsBoolean());
                assertEquals(label, fixture.applied.get("resources"), response.get("resources"));
                assertEquals(label, fixture.applied.get("warning"), response.get("warning"));
                assertTrue(label, response.get("error").getAsString().contains("Do not repeat confirm"));
                String reason = switch (exit)
                {
                    case EXPORT_PENDING -> "not confirmed";
                    case EXPORT_UNOBSERVABLE -> "unobservable";
                    case MODEL_UNAVAILABLE -> "model became unavailable";
                    case CLONE_HASH_CHANGED -> "clone model changed";
                    case RESOURCE_MODEL_MISSING, RESOURCE_MODEL_CHANGED -> "A written model changed";
                    case FILE_MISSING -> "Missing clone file";
                    case FILE_HASH_CHANGED -> "Copied bytes differ";
                    case FILE_READ_FAILED -> "file read failed";
                    case ROOT_UUID_CHANGED, ROOT_NAME_CHANGED -> "exported root identity/name differ";
                    case ROOT_XML_INVALID -> "Premature end of file";
                    case REGISTRATION_ABSENT, REGISTRATION_UNVERIFIABLE -> "Configuration.mdo does not register";
                    case NULL_RESULT, INVALID_RESULT -> "result is unreadable";
                    default -> exit.name();
                };
                assertTrue(label, response.get("error").getAsString().contains(reason));
                if (set) assertEquals(label, List.of("Catalog.Copy", "Role.Copy"),
                    response.getAsJsonArray("fqns").asList().stream().map(e -> e.getAsString()).toList());
            }
            if (!set) assertEquals(label, "Catalog.Copy", response.get("fqn").getAsString());
        }
    }

    @Test public void objectPostCommitExitMatrix() throws Exception { everyExit(false); }
    @Test public void setPostCommitExitMatrix() throws Exception { everyExit(true); }

    @Test
    public void preCommitRefusalsAcquireNoInventoryOrMutationMarker() throws Exception
    {
        for (boolean set : List.of(false, true))
        {
            Fixture fixture = new Fixture(set, Exit.VERIFIED);
            fixture.publishCommit = false;
            assertEquals(ToolResult.error("pre-commit refusal").toJson(), run(fixture));
        }
    }

    @Test
    public void aSuccessWrapperCannotDropTheCommittedObjectsOrExpectedFiles() throws Exception
    {
        for (boolean set : List.of(false, true))
        {
            Fixture fixture = new Fixture(set, Exit.VERIFIED);
            CommittedCloneInventory inventory = CommittedCloneInventory.capture(fixture.committed);
            JsonObject response = JsonParser.parseString(inventory.result(ToolResult.success().toJson()))
                .getAsJsonObject();
            assertEquals(fixture.applied.get("resources"), response.get("resources"));
            if (set) assertEquals(fixture.applied.get("objects"), response.get("objects"));
            else assertEquals(fixture.applied.get("fqn"), response.get("fqn"));
        }
    }

    @Test
    public void committedInventoryIsImmutableAcrossResponseMutationAndRepeatedFinalization() throws Exception
    {
        Fixture fixture = new Fixture(true, Exit.VERIFIED);
        CommittedCloneInventory inventory = CommittedCloneInventory.capture(fixture.committed);
        fixture.applied.getAsJsonArray("resources").asList().clear();
        JsonObject first = JsonParser.parseString(inventory.result(ToolResult.error("first").toJson())).getAsJsonObject();
        first.getAsJsonArray("resources").asList().clear();
        JsonObject second = JsonParser.parseString(inventory.result(ToolResult.error("second").toJson())).getAsJsonObject();
        assertEquals(5, second.getAsJsonArray("resources").size());
        assertEquals(2, second.getAsJsonArray("fqns").size());
    }
}
