/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.impl.DeleteInfobaseTool;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseDeletionReport.IbIdentity;
import com.ditrix.edt.mcp.server.tools.infobase.DatabaseFileOutcome.DbFileOutcome;
import com._1c.g5.v8.dt.platform.services.model.FileConnectionString;
import com._1c.g5.v8.dt.platform.services.model.IConnectionString;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.StandaloneServerSupport;
import com.ditrix.edt.mcp.server.utils.LaunchConfigUtils;
import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.applications.IApplicationType;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for {@link DeleteInfobaseTool}.
 * <p>
 * Covers tool metadata, schema, the confirm-preview gate, and the argument-validation
 * guards that execute BEFORE any workspace or platform-services access. The real
 * dissociate/deregister path needs a live EDT workspace and is covered by the e2e suite.
 */
public class DeleteInfobaseToolTest
{
    @Test
    public void applicationDeletionClearsSharedFileBindingsLeftByEdt() throws Exception
    {
        assertApplicationDeletionClearsSharedFileBindings(false);
    }

    @Test
    public void applicationDeletionExcludesSharedFileBindingsClearedByEdt() throws Exception
    {
        assertApplicationDeletionClearsSharedFileBindings(true);
    }

    private void assertApplicationDeletionClearsSharedFileBindings(boolean reset) throws Exception
    {
        var target = new com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State();
        var other = new com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State();
        var factory = com._1c.g5.v8.dt.platform.services.model.ModelFactory.eINSTANCE;
        var connection = factory.createFileConnectionString();
        connection.setFile("C:/bases/shared");
        var ref = factory.createInfobaseReference();
        ref.setUuid(java.util.UUID.randomUUID());
        ref.setName("shared");
        ref.setConnectionString(connection);
        when(((IInfobaseApplication)target.prior).getInfobase()).thenReturn(ref);
        when(target.prior.getName()).thenReturn("shared");
        when(((IInfobaseApplication)other.prior).getInfobase()).thenReturn(ref);
        when(other.project.getName()).thenReturn("other");
        when(other.configuration.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, (String)null)).thenReturn("other");
        when(other.copy.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, (String)null)).thenReturn("other");
        when(target.manager.getApplication(other.project, "prior")).thenReturn(Optional.of(other.prior));
        org.mockito.Mockito.doAnswer(call -> {
            IApplication application = call.getArgument(1);
            other.defaultId.set(application == null ? null : application.getId());
            return null;
        }).when(target.manager).setDefaultApplication(org.mockito.ArgumentMatchers.eq(other.project),
            org.mockito.ArgumentMatchers.any());
        var associations = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        var infobases = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager.class);
        var context = com.ditrix.edt.mcp.server.utils.BranchContexts.toContext("feat/bindings");
        var tool = new InfobaseRemoval() {
            @Override String checkDestructiveConsent(String name, String subtitle) { return null; }

            @Override com.ditrix.edt.mcp.server.utils.InfobaseBindings captureBindings(IApplicationManager manager)
            {
                return com.ditrix.edt.mcp.server.utils.InfobaseBindings.capture(manager,
                    new IProject[] {target.project, other.project},
                    new org.eclipse.debug.core.ILaunchConfiguration[] {target.configuration, other.configuration},
                    project -> project == target.project ? target.defaultId.get() : other.defaultId.get());
            }

            @Override String deregisterFileInfobase(
                    com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager manager,
                    InfobaseReference captured, IbIdentity id, DbFileOutcome db, boolean remove, Runnable guard)
            {
                assertTrue(remove);
                assertEquals(ref.getUuid(), captured.getUuid());
                when(target.manager.getApplication(target.project, "prior")).thenReturn(Optional.empty());
                when(target.manager.getApplication(other.project, "prior")).thenReturn(Optional.empty());
                if (reset) { target.reset(); other.reset(); }
                return null; // Simulate confirmed launcher removal through the existing service seam.
            }
        };
        var result = parse(tool.deleteInfobase(
            InfobaseDeletionTarget.DeleteContext.of(target.project, target.manager, associations, infobases),
            new InfobaseRemoval.DeleteRequest("project", "prior", null, null, true, false, true), () -> context));
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertEquals(ref.getUuid().toString(), result.get("registrationId").getAsString());
        assertNull(result.toString(), target.defaultId.get());
        assertNull(result.toString(), target.launchId.get());
        assertNull(result.toString(), other.defaultId.get());
        assertNull(result.toString(), other.launchId.get());
        assertEquals(4, result.getAsJsonArray("removedBindings").size());
        assertEquals(0, result.getAsJsonArray("restoredBindings").size());
        assertEquals(0, result.getAsJsonArray("unrestoredBindings").size());
        org.mockito.Mockito.verify(associations).dissociate(target.project, ref, context);
    }

    @Test
    public void partialDeregistrationPreservesOtherProjectsSharingTheUuid() throws Exception
    {
        for (boolean resetOther : new boolean[] {false, true})
        {
            var target = new com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State();
            var other = new com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State();
            var ref = new com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget("host", "base").reference("base");
            when(((IInfobaseApplication)target.prior).getInfobase()).thenReturn(ref);
            when(((IInfobaseApplication)other.prior).getInfobase()).thenReturn(ref);
            when(other.project.getName()).thenReturn("other");
            when(other.configuration.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, (String)null)).thenReturn("other");
            when(other.copy.getAttribute(LaunchConfigUtils.ATTR_PROJECT_NAME, (String)null)).thenReturn("other");
            when(target.manager.getApplication(other.project, "prior")).thenReturn(Optional.of(other.prior));
            org.mockito.Mockito.doAnswer(call -> {
                IApplication application = call.getArgument(1);
                other.defaultId.set(application == null ? null : application.getId());
                return null;
            }).when(target.manager).setDefaultApplication(org.mockito.ArgumentMatchers.eq(other.project),
                org.mockito.ArgumentMatchers.any());
            var infobases = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager.class);
            when(infobases.getLoadStatus()).thenReturn(org.eclipse.core.runtime.Status.OK_STATUS);
            when(infobases.findInfobaseByUuid(ref.getUuid())).thenReturn(Optional.of(ref));
            var tool = new InfobaseRemoval() {
                @Override protected void clearRegistrationCredentials(InfobaseReference reference,
                        com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport.CredentialWriteGuard guard) throws Exception
                {
                    guard.run(current -> { throw new IllegalStateException("secure storage unavailable"); });
                }
            };
            var snapshot = com.ditrix.edt.mcp.server.utils.InfobaseBindings.capture(target.manager,
                new IProject[] {target.project, other.project},
                new org.eclipse.debug.core.ILaunchConfiguration[] {target.configuration, other.configuration},
                project -> project == target.project ? target.defaultId.get() : other.defaultId.get());
            var result = parse(snapshot.run(() -> {
                target.reset();
                if (resetOther) { other.reset(); }
                return tool.deregisterFileInfobase(infobases, ref,
                    new InfobaseDeletionReport.IbIdentity("project", "prior", "base"),
                    new DatabaseFileOutcome.DbFileOutcome(false, null, false,
                        SharedDatabaseCheck.SharedDatabase.NOT_SHARED), true, () -> { });
            }, "project", false, true));
            assertTrue(result.toString(), result.get("success").getAsBoolean());
            assertFalse(result.get("deleteRegistration").getAsBoolean());
            assertEquals(ref.getUuid().toString(), result.get("registrationId").getAsString());
            assertNull(target.defaultId.get());
            assertNull(target.launchId.get());
            assertEquals("prior", other.defaultId.get());
            assertEquals("prior", other.launchId.get());
            assertEquals(2, result.getAsJsonArray("removedBindings").size());
            assertEquals(resetOther ? 2 : 0, result.getAsJsonArray("restoredBindings").size());
            org.mockito.Mockito.verify(infobases, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.any());
        }
    }

    @Test
    public void registrationDeletionResultExcludesTheCapturedBoundApplication() throws Exception
    {
        var state = new com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State();
        var reference = new com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget("host", "base").reference("base");
        when(((IInfobaseApplication)state.prior).getInfobase()).thenReturn(reference);
        var result = JsonParser.parseString(state.snapshot().run(() -> {
            when(state.manager.getApplication(state.project, "prior")).thenReturn(Optional.empty());
            return InfobaseDeletionReport.registrationResult("project", "base", reference.getUuid(), true).toJson();
        }, "project", false, true)).getAsJsonObject();
        assertTrue(result.toString(), result.get("success").getAsBoolean());
        assertFalse("registration cleanup keeps its existing response identity", result.has("applicationId"));
        assertEquals(2, result.getAsJsonArray("removedBindings").size());
        assertEquals(0, result.getAsJsonArray("unrestoredBindings").size());
        assertNull(state.defaultId.get());
        assertNull(state.launchId.get());
        org.mockito.Mockito.verify(state.manager).setDefaultApplication(state.project, null);
        org.mockito.Mockito.verify(state.copy).doSave();
    }

    @Test
    public void deletingNonDefaultInfobasePreservesOtherBindingsOrReportsFailure() throws Exception
    {
        for (boolean failRestore : new boolean[] {false, true})
        {
            var state = new com.ditrix.edt.mcp.server.utils.InfobaseBindingsTest.State();
            state.failDefault = failRestore;
            var app = mock(IInfobaseApplication.class);
            var ref = new com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget("host", "base").reference("temporary");
            when(app.getInfobase()).thenReturn(ref);
            when(app.getId()).thenReturn("non-default");
            when(app.getName()).thenReturn("temporary");
            when(state.manager.getApplication(state.project, "non-default")).thenReturn(Optional.of(app));
            var associations = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
            var context = com.ditrix.edt.mcp.server.utils.BranchContexts.toContext("feat/bindings");
            org.mockito.Mockito.doAnswer(call -> { state.reset(); return null; })
                .when(associations).dissociate(state.project, ref, context);
            var tool = new InfobaseRemoval()
            {
                @Override
                String checkDestructiveConsent(String targetName, String subtitle)
                {
                    return null;
                }

                @Override
                com.ditrix.edt.mcp.server.utils.InfobaseBindings captureBindings(IApplicationManager manager)
                {
                    return state.snapshot();
                }
            };
            var result = JsonParser.parseString(tool.deleteInfobase(
                InfobaseDeletionTarget.DeleteContext.of(state.project, state.manager, associations, null),
                new InfobaseRemoval.DeleteRequest("project", "non-default", null, null, false, false, true),
                () -> context)).getAsJsonObject();
            assertEquals(result.toString(), !failRestore, result.get("success").getAsBoolean());
            assertEquals(failRestore ? null : "prior", state.defaultId.get());
            assertEquals("prior", state.launchId.get());
            assertEquals(failRestore ? 1 : 0, result.getAsJsonArray("unrestoredBindings").size());
            assertEquals("non-default", result.get("applicationId").getAsString());
            org.mockito.Mockito.verify(associations).dissociate(state.project, ref, context);
        }
    }

    @Test
    public void unavailableAssociationContextDoesNotBlockStandaloneDispatch() throws Exception
    {
        for (boolean standalone : new boolean[] {false, true})
        {
            for (boolean confirm : new boolean[] {false, true})
            {
                var project = mock(IProject.class);
                var manager = mock(IApplicationManager.class);
                var associations = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
                var infobases = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager.class);
                var app = mock(IApplication.class);
                var type = mock(IApplicationType.class);
                when(type.getId()).thenReturn(standalone ? StandaloneServerSupport.WST_SERVER_APP_TYPE
                    : "com.e1c.g5.dt.applications.type.infobase"); //$NON-NLS-1$
                when(app.getType()).thenReturn(type);
                var captureAttempts = new java.util.concurrent.atomic.AtomicInteger();
                when(manager.getApplication(project, "target")).thenAnswer(call -> { //$NON-NLS-1$
                    assertEquals("context capture must remain before file/application lookup", 1, captureAttempts.get()); //$NON-NLS-1$
                    return Optional.of(app);
                });
                var dispatched = new java.util.concurrent.atomic.AtomicBoolean();
                var tool = new InfobaseRemoval()
                {
                    @Override
                    String deleteStandaloneServer(String name, IProject target,
                            IApplicationManager applications, IApplication resolved,
                            boolean deleteRegistration, boolean deleteFiles, boolean accepted)
                    {
                        assertTrue(standalone);
                        assertEquals(confirm, accepted);
                        assertSame(app, resolved);
                        dispatched.set(true);
                        return com.ditrix.edt.mcp.server.protocol.ToolResult.success().put("standaloneDispatched", true).toJson(); //$NON-NLS-1$
                    }
                };
                var context = InfobaseDeletionTarget.DeleteContext.of(project, manager, associations, infobases);
                var response = JsonParser.parseString(tool.deleteInfobase(context,
                    new InfobaseRemoval.DeleteRequest("project", "target", null, null, true, false, confirm), //$NON-NLS-1$ //$NON-NLS-2$
                    () -> {
                        captureAttempts.incrementAndGet();
                        throw new IllegalStateException("provider temporarily unavailable"); //$NON-NLS-1$
                    })).getAsJsonObject();
                assertEquals(standalone, response.get("success").getAsBoolean()); //$NON-NLS-1$
                assertEquals(standalone, dispatched.get());
                if (!standalone)
                {
                    assertTrue(response.get("error").getAsString().contains("current infobase context")); //$NON-NLS-1$ //$NON-NLS-2$
                }
                org.mockito.Mockito.verifyZeroInteractions(associations, infobases);
            }
        }
    }

    @Test
    public void explicitUuidCleanupStillRequiresCapturedContextBeforeAnyLookup()
    {
        var project = mock(IProject.class);
        var manager = mock(IApplicationManager.class);
        var associations = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager.class);
        var infobases = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager.class);
        var result = JsonParser.parseString(new InfobaseRemoval().deleteInfobase(
            InfobaseDeletionTarget.DeleteContext.of(project, manager, associations, infobases),
            new InfobaseRemoval.DeleteRequest("project", null, "exact-name", java.util.UUID.randomUUID().toString(), //$NON-NLS-1$ //$NON-NLS-2$
                true, false, true),
            () -> null)).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("error").getAsString().contains("current infobase context")); //$NON-NLS-1$ //$NON-NLS-2$
        org.mockito.Mockito.verifyZeroInteractions(manager, associations, infobases);
    }

    @Test
    public void normalApplicationDeregistrationClearsCredentialsAndRetainsRetryHandleOnFailure() throws Exception
    {
        for (boolean failClear : new boolean[] {false, true})
        {
            var manager = mock(com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager.class);
            when(manager.getLoadStatus()).thenReturn(org.eclipse.core.runtime.Status.OK_STATUS);
            var ref = new com.ditrix.edt.mcp.server.utils.ServerInfobaseTarget("host", "base").reference("launcher-name"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            var record = new java.util.concurrent.atomic.AtomicReference<>(ref);
            when(manager.findInfobaseByUuid(ref.getUuid())).thenAnswer(call -> Optional.ofNullable(record.get()));
            var cleared = new java.util.concurrent.atomic.AtomicBoolean();
            org.mockito.Mockito.doAnswer(call -> {
                assertTrue("native removal must follow credential clearing", cleared.get()); //$NON-NLS-1$
                assertFalse(Thread.holdsLock(manager));
                record.set(null);
                return null;
            }).when(manager).delete(org.mockito.ArgumentMatchers.any());
            InfobaseRemoval tool = new InfobaseRemoval() {
                @Override
                protected void clearRegistrationCredentials(InfobaseReference reference,
                        com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport.CredentialWriteGuard guard) throws Exception
                {
                    guard.run(current -> {
                        assertEquals(ref.getUuid(), current.getUuid());
                        if (failClear)
                        {
                            throw new IllegalStateException("password-do-not-echo"); //$NON-NLS-1$
                        }
                        cleared.set(true);
                    });
                }
            };
            String result = tool.deregisterFileInfobase(manager, ref, ibId(),
                new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                    SharedDatabaseCheck.SharedDatabase.NOT_SHARED), true, () -> { });
            if (failClear)
            {
                JsonObject data = parse(result);
                assertFalse(data.get("deleteRegistration").getAsBoolean()); //$NON-NLS-1$
                assertFalse(data.get("databaseFilesDeleted").getAsBoolean()); //$NON-NLS-1$
                assertEquals(ref.getUuid().toString(), data.get("registrationId").getAsString()); //$NON-NLS-1$
                assertEquals(ref.getName(), data.get("infobaseName").getAsString()); //$NON-NLS-1$
                assertFalse(result.contains("password-do-not-echo")); //$NON-NLS-1$
                assertNotNull(record.get());
                org.mockito.Mockito.verify(manager, org.mockito.Mockito.never()).delete(org.mockito.ArgumentMatchers.any());
            }
            else
            {
                assertNull(result);
                assertNull(record.get());
                assertTrue(cleared.get());
            }
        }
    }

    @Test
    public void testName()
    {
        assertEquals("delete_infobase", new DeleteInfobaseTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(DeleteInfobaseTool.NAME, new DeleteInfobaseTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new DeleteInfobaseTool().getResponseType());
    }

    @Test
    public void testConnectsToInfobaseIsTrue()
    {
        // #270: stopping a standalone server / dissociating an infobase reaches the
        // application/infobase connection layer — it must arm the auth-dialog
        // suppressor's activity window.
        assertTrue(new DeleteInfobaseTool().connectsToInfobase());
    }

    @Test
    public void testDescriptionNotEmptyAndMentionsConfirmPreview()
    {
        String desc = new DeleteInfobaseTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
        assertTrue("description must advertise the confirm-preview gate", //$NON-NLS-1$
            desc.toLowerCase().contains("confirm")); //$NON-NLS-1$
        assertTrue("description must steer to the on-demand guide", //$NON-NLS-1$
            desc.contains("get_tool_guide('delete_infobase')")); //$NON-NLS-1$
    }

    @Test
    public void testInputSchemaDeclaresAllParameters()
    {
        String schema = new DeleteInfobaseTool().getInputSchema();
        assertNotNull(schema);
        assertTrue("schema must declare projectName", schema.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare applicationId", schema.contains("\"applicationId\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare infobaseName", schema.contains("\"infobaseName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("schema must declare deleteRegistration", //$NON-NLS-1$
            schema.contains("\"deleteRegistration\"")); //$NON-NLS-1$
        assertTrue("schema must declare deleteDatabaseFiles", //$NON-NLS-1$
            schema.contains("\"deleteDatabaseFiles\"")); //$NON-NLS-1$
        assertTrue("schema must declare the confirm gate", schema.contains("\"confirm\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRequiredParametersInSchema()
    {
        String schema = new DeleteInfobaseTool().getInputSchema();
        int requiredIdx = schema.indexOf("\"required\""); //$NON-NLS-1$
        assertTrue("schema must declare a required array", requiredIdx >= 0); //$NON-NLS-1$
        String tail = schema.substring(requiredIdx);
        assertTrue("projectName must be required", tail.contains("\"projectName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        // Optional parameters must NOT be in the required array.
        int open = schema.indexOf('[', requiredIdx);
        int close = schema.indexOf(']', open);
        if (open >= 0 && close > open)
        {
            String requiredBlock = schema.substring(open, close + 1);
            assertTrue("applicationId must NOT be required", //$NON-NLS-1$
                !requiredBlock.contains("\"applicationId\"")); //$NON-NLS-1$
            assertTrue("infobaseName must NOT be required", //$NON-NLS-1$
                !requiredBlock.contains("\"infobaseName\"")); //$NON-NLS-1$
            assertTrue("deleteRegistration must NOT be required", //$NON-NLS-1$
                !requiredBlock.contains("\"deleteRegistration\"")); //$NON-NLS-1$
            assertTrue("deleteDatabaseFiles must NOT be required", //$NON-NLS-1$
                !requiredBlock.contains("\"deleteDatabaseFiles\"")); //$NON-NLS-1$
            assertTrue("confirm must NOT be required", //$NON-NLS-1$
                !requiredBlock.contains("\"confirm\"")); //$NON-NLS-1$
        }
    }

    @Test
    public void testOutputSchemaDeclaresConfirmPreviewFields()
    {
        String schema = new DeleteInfobaseTool().getOutputSchema();
        assertNotNull(schema);
        assertTrue("outputSchema must declare action", schema.contains("\"action\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare confirmationRequired", //$NON-NLS-1$
            schema.contains("\"confirmationRequired\"")); //$NON-NLS-1$
        assertTrue("outputSchema must declare applicationId", schema.contains("\"applicationId\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare infobaseName", schema.contains("\"infobaseName\"")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("outputSchema must declare deleteRegistration", //$NON-NLS-1$
            schema.contains("\"deleteRegistration\"")); //$NON-NLS-1$
        assertTrue("outputSchema must declare databaseFilesDeleted", //$NON-NLS-1$
            schema.contains("\"databaseFilesDeleted\"")); //$NON-NLS-1$
        assertTrue("outputSchema must declare applicationKind (standalone-server removals)", //$NON-NLS-1$
            schema.contains("\"applicationKind\"")); //$NON-NLS-1$
    }

    @Test
    public void testOutputSchemaDeclaresEveryKeepReasonTheCodeCanProduce()
    {
        // databaseFilesDeleted=false is six different answers, and until now only the prose told
        // them apart - so a client could not separate a MEASURED co-owner from a shared check that
        // never concluded. The declared vocabulary must cover exactly the reasons the code emits:
        // no invented value, and no omitted one (deregistrationFailed is a real branch).
        String schema = new DeleteInfobaseTool().getOutputSchema();
        assertTrue("outputSchema must declare databaseFilesKept", //$NON-NLS-1$
            schema.contains("\"databaseFilesKept\"")); //$NON-NLS-1$
        assertTrue("it must be a closed enum, not a free string", schema.contains("\"enum\"")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String value : new String[] { InfobaseDeletion.KEPT_NOT_REQUESTED,
            InfobaseDeletion.KEPT_NO_DIRECTORY, InfobaseDeletion.KEPT_SHARED,
            InfobaseDeletion.KEPT_UNKNOWN, InfobaseDeletion.KEPT_DELETE_FAILED,
            InfobaseDeletion.KEPT_DEREGISTRATION_FAILED })
        {
            assertTrue("outputSchema must declare the keep reason " + value, //$NON-NLS-1$
                schema.contains("\"" + value + "\"")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // The values themselves are the wire vocabulary; pin the spelling.
        assertEquals("notRequested", InfobaseDeletion.KEPT_NOT_REQUESTED); //$NON-NLS-1$
        assertEquals("noDirectory", InfobaseDeletion.KEPT_NO_DIRECTORY); //$NON-NLS-1$
        assertEquals("shared", InfobaseDeletion.KEPT_SHARED); //$NON-NLS-1$
        assertEquals("unknown", InfobaseDeletion.KEPT_UNKNOWN); //$NON-NLS-1$
        assertEquals("deleteFailed", InfobaseDeletion.KEPT_DELETE_FAILED); //$NON-NLS-1$
        assertEquals("deregistrationFailed", InfobaseDeletion.KEPT_DEREGISTRATION_FAILED); //$NON-NLS-1$
    }

    @Test
    public void testApplicationKindIsOutputOnlyNotAnInputParam()
    {
        // The application kind is AUTO-DETECTED from the resolved application — it must NOT be an input
        // parameter (a future edit must not add an input the tool ignores). It IS an output field.
        DeleteInfobaseTool tool = new DeleteInfobaseTool();
        assertTrue("applicationKind must NOT be an input parameter", //$NON-NLS-1$
            !tool.getInputSchema().contains("\"applicationKind\"")); //$NON-NLS-1$
        assertTrue("applicationKind must be declared in the output schema", //$NON-NLS-1$
            tool.getOutputSchema().contains("\"applicationKind\"")); //$NON-NLS-1$
    }

    @Test
    public void testOutputApplicationKindNamesBothKinds()
    {
        // Pin the wire vocabulary agents key off: the output applicationKind must name both kinds.
        String schema = new DeleteInfobaseTool().getOutputSchema();
        assertTrue("output applicationKind must mention 'infobase'", schema.contains("infobase")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("output applicationKind must mention 'standaloneServer'", //$NON-NLS-1$
            schema.contains("standaloneServer")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionAndGuideCoverStandaloneServer()
    {
        // delete_infobase is the inverse of create_infobase for BOTH kinds; it must advertise the
        // standalone-server deletion path in its description and guide.
        DeleteInfobaseTool tool = new DeleteInfobaseTool();
        String desc = tool.getDescription();
        assertTrue("description must mention the standalone server path", //$NON-NLS-1$
            desc.toLowerCase().contains("standalone")); //$NON-NLS-1$
        String guide = tool.getGuide();
        assertTrue("guide must document the standalone-server deletion", //$NON-NLS-1$
            guide.toLowerCase().contains("standalone")); //$NON-NLS-1$
        assertTrue("guide must note the served database is removed for a server", //$NON-NLS-1$
            guide.toLowerCase().contains("database")); //$NON-NLS-1$
    }

    @Test
    public void testGuideDocumentsConfirmPreviewAndDeletion()
    {
        String guide = new DeleteInfobaseTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        assertTrue("guide must document the preview phase", //$NON-NLS-1$
            guide.toLowerCase().contains("preview")); //$NON-NLS-1$
        assertTrue("guide must document the confirm parameter", guide.contains("confirm")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("guide must document deleteRegistration", guide.contains("deleteRegistration")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== Argument validation (returns before any workspace access) ====================

    @Test
    public void testMissingProjectNameIsError()
    {
        Map<String, String> params = new HashMap<>();
        params.put("applicationId", "someApp"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = new DeleteInfobaseTool().execute(params);
        assertTrue("missing projectName must produce an error containing 'projectName is required'", //$NON-NLS-1$
            result.contains("projectName is required")); //$NON-NLS-1$
    }

    @Test
    public void testMissingBothApplicationIdAndInfobaseNameIsError()
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", "TestProject"); //$NON-NLS-1$ //$NON-NLS-2$
        // Neither applicationId nor infobaseName provided.
        String result = new DeleteInfobaseTool().execute(params);
        assertTrue("missing both applicationId and infobaseName must produce an error", //$NON-NLS-1$
            result.contains("applicationId") && result.contains("infobaseName")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== #622: a wedged lookup refuses before anything is deleted ==============

    @Test
    public void testAWedgedApplicationLookupRefusesWithoutDeletingAnything() throws Exception
    {
        // This resolution names what a DESTRUCTIVE call is about to delete, so a lookup that
        // never concluded must refuse in its own words - "Application not found" would be a
        // claim about the project that nothing measured.
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        when(mgr.getApplication(project, "Infobase.Doomed")).thenAnswer(invocation -> { //$NON-NLS-1$
            try
            {
                release.await(30, TimeUnit.SECONDS);
                return Optional.empty();
            }
            finally
            {
                finished.countDown();
            }
        });

        try
        {
            InfobaseDeletionTarget.TargetApplication target = InfobaseDeletionTarget
                .resolveTargetApplication(mgr, project, "Proj", "Infobase.Doomed", null, 250L); //$NON-NLS-1$ //$NON-NLS-2$

            assertNull("a wedged lookup must not resolve a deletion target", target.app); //$NON-NLS-1$
            assertNotNull("a wedged lookup must be refused", target.error); //$NON-NLS-1$
            assertTrue("the refusal must carry the deadline diagnosis", //$NON-NLS-1$
                target.error.contains(
                    "the EDT application lookup for application 'Infobase.Doomed'")); //$NON-NLS-1$
            assertTrue("the refusal must state that nothing was deleted", //$NON-NLS-1$
                target.error.contains("Nothing was deleted")); //$NON-NLS-1$
            assertFalse("an unread lookup must not be reported as a measured not-found", //$NON-NLS-1$
                target.error.contains("Application not found")); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testAConcludedEmptyLookupIsStillAMeasuredNotFound() throws Exception
    {
        // The other edge: bounding the read must not have turned a real not-found into a
        // deadline-flavoured refusal.
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplication(project, "Infobase.Missing")).thenReturn(Optional.empty()); //$NON-NLS-1$

        InfobaseDeletionTarget.TargetApplication target = InfobaseDeletionTarget
            .resolveTargetApplication(mgr, project, "Proj", "Infobase.Missing", null, 60_000L); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(target.error);
        assertTrue("a measured absence must keep the not-found wording", //$NON-NLS-1$
            target.error.contains("Application not found")); //$NON-NLS-1$
        assertFalse("a measured absence must not be dressed up as a deadline", //$NON-NLS-1$
            target.error.contains("did not finish within")); //$NON-NLS-1$
    }

    // ============ #622: an unreadable read-back is "unknown", not a confirmed deletion ==========

    @Test
    public void testAnUnreadableReadBackIsNotAConfirmedRemoval() throws Exception
    {
        // The read-back used to map "could not read" straight onto "removed". #622 gave that read
        // a 30 s deadline on exactly the wedge this work exists for, so on a DESTRUCTIVE tool the
        // likeliest new outcome was a claim nobody measured.
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project))
            .thenThrow(new ApplicationException("delegates are not up")); //$NON-NLS-1$

        ApplicationRemovalCheck.ReadBack outcome =
            ApplicationRemovalCheck.confirmApplicationRemoved(mgr, project, "app-doomed", 1); //$NON-NLS-1$

        assertEquals("an unreadable read-back establishes nothing", //$NON-NLS-1$
            ApplicationRemovalCheck.ReadBack.UNREADABLE, outcome);
    }

    @Test
    public void testAnUnknownBeforeCountDoesNotTurnASuccessfulTwinDeletionIntoAFailure()
        throws Exception
    {
        // The twin case (2 -> 1) is recognised by `now < beforeCount`. With beforeCount unknown
        // (-1) that comparison can never hold, so a successful deletion was reported unconfirmed.
        // With no baseline the honest answer is UNKNOWN, not "still listed".
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        // Built BEFORE the outer stubbing: app() stubs its own mock, and a nested when(...)
        // inside thenReturn(...) is an UnfinishedStubbingException.
        List<IApplication> twin = Collections.singletonList(app("app-twin")); //$NON-NLS-1$
        when(mgr.getApplications(project)).thenReturn(twin);

        ApplicationRemovalCheck.ReadBack outcome = ApplicationRemovalCheck.confirmApplicationRemoved(mgr,
            project, "app-twin", ApplicationRemovalCheck.COUNT_UNKNOWN); //$NON-NLS-1$

        assertEquals("with no baseline a surviving twin is unknown, not a failure", //$NON-NLS-1$
            ApplicationRemovalCheck.ReadBack.UNREADABLE, outcome);
    }

    @Test
    public void testAMeasuredCountDropStillConfirms() throws Exception
    {
        // The other edge: the tri-state must not have cost the ordinary confirmations.
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        List<IApplication> twin = Collections.singletonList(app("app-twin")); //$NON-NLS-1$
        when(mgr.getApplications(project)).thenReturn(twin);

        assertEquals("2 -> 1 is a confirmed twin deletion", //$NON-NLS-1$
            ApplicationRemovalCheck.ReadBack.CONFIRMED,
            ApplicationRemovalCheck.confirmApplicationRemoved(mgr, project, "app-twin", 2)); //$NON-NLS-1$

        IApplicationManager empty = mock(IApplicationManager.class);
        when(empty.getApplications(project)).thenReturn(Collections.emptyList());
        assertEquals("a measured zero confirms even with no baseline", //$NON-NLS-1$
            ApplicationRemovalCheck.ReadBack.CONFIRMED,
            ApplicationRemovalCheck.confirmApplicationRemoved(empty, project, "app-gone", //$NON-NLS-1$
                ApplicationRemovalCheck.COUNT_UNKNOWN));
    }

    @Test
    public void testACountThatNeverDropsIsStillListed() throws Exception
    {
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        List<IApplication> stuck = Collections.singletonList(app("app-stuck")); //$NON-NLS-1$
        when(mgr.getApplications(project)).thenReturn(stuck);

        assertEquals("a count read every time that never dropped is still listed", //$NON-NLS-1$
            ApplicationRemovalCheck.ReadBack.STILL_LISTED,
            ApplicationRemovalCheck.confirmApplicationRemoved(mgr, project, "app-stuck", 1)); //$NON-NLS-1$
    }

    @Test
    public void testEachReadBackStateGetsItsOwnNote()
    {
        assertEquals("a confirmed removal adds nothing", //$NON-NLS-1$
            "", StandaloneDeletionReport.readBackNote(ApplicationRemovalCheck.ReadBack.CONFIRMED)); //$NON-NLS-1$
        assertTrue("a surviving entry keeps the 'briefly' note", //$NON-NLS-1$
            StandaloneDeletionReport.readBackNote(ApplicationRemovalCheck.ReadBack.STILL_LISTED)
                .contains("may still appear in get_applications briefly")); //$NON-NLS-1$
        String unreadable = StandaloneDeletionReport.readBackNote(ApplicationRemovalCheck.ReadBack.UNREADABLE);
        assertTrue("an unreadable read-back must say the removal is unconfirmed", //$NON-NLS-1$
            unreadable.contains("could not be CONFIRMED")); //$NON-NLS-1$
        // The wrong answers: silence (which reads as a confirmation) and the "briefly" note (which
        // claims the entry was SEEN, and nothing was).
        assertFalse("an unreadable read-back must not pass silently", unreadable.isEmpty()); //$NON-NLS-1$
        assertFalse("an unreadable read-back must not claim the entry was seen", //$NON-NLS-1$
            unreadable.contains("may still appear in get_applications briefly")); //$NON-NLS-1$
    }

    // ========== #622/D: an expired shared-infobase check is not measured co-ownership ==========

    @Test
    public void testAnUnconcludedSharedCheckIsUnknownNotShared() throws Exception
    {
        // The enumeration cannot finish inside the deadline, so nothing about co-ownership was
        // established. The conservative KEEP is right; calling it SHARED is the claim that is not.
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        try
        {
            SharedDatabaseCheck.SharedDatabase shared = SharedDatabaseCheck.sharedCheckBounded(250L,
                () -> {
                    try
                    {
                        release.await(30, TimeUnit.SECONDS);
                        return SharedDatabaseCheck.SharedDatabase.NOT_SHARED;
                    }
                    catch (InterruptedException e)
                    {
                        Thread.currentThread().interrupt();
                        return SharedDatabaseCheck.SharedDatabase.NOT_SHARED;
                    }
                    finally
                    {
                        finished.countDown();
                    }
                });

            assertEquals(SharedDatabaseCheck.SharedDatabase.UNKNOWN, shared);
            assertTrue("an unconcluded check must still keep the files", shared.keepsFiles()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            assertTrue(finished.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    public void testAConcludedSharedCheckKeepsBothMeasuredAnswers()
    {
        assertEquals("a concluded 'yes' is SHARED", SharedDatabaseCheck.SharedDatabase.SHARED, //$NON-NLS-1$
            SharedDatabaseCheck.sharedCheckBounded(30_000L, () -> SharedDatabaseCheck.SharedDatabase.SHARED));
        assertEquals("a concluded 'no' is NOT_SHARED", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
            SharedDatabaseCheck.sharedCheckBounded(30_000L, () -> SharedDatabaseCheck.SharedDatabase.NOT_SHARED));
        assertFalse("only a measured 'no' may delete the files", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.NOT_SHARED.keepsFiles());
        assertTrue(SharedDatabaseCheck.SharedDatabase.SHARED.keepsFiles());
    }

    @Test
    public void testARaisedSharedCheckIsUnknownNotShared()
    {
        // A raised enumeration established nothing: the files stay, but no co-owner is claimed.
        SharedDatabaseCheck.SharedDatabase shared = SharedDatabaseCheck.sharedCheckBounded(30_000L, () -> {
            throw new IllegalStateException("workspace enumeration failed"); //$NON-NLS-1$
        });
        assertEquals(SharedDatabaseCheck.SharedDatabase.UNKNOWN, shared);
        assertTrue(shared.keepsFiles());
    }

    @Test
    public void testAnApplicationWhosePathCannotBeReadIsUnknownNotNotShared()
    {
        Path target = Paths.get("C:/ib/Shared").toAbsolutePath().normalize(); //$NON-NLS-1$
        IProject other = mock(IProject.class);
        when(other.getName()).thenReturn("Other"); //$NON-NLS-1$

        assertEquals("an unreadable application may be the co-owner", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.UNKNOWN,
            SharedDatabaseCheck.applicationsServeDir(List.of(unreadableFileApp()), target, other, target));
        // A readable match after it still wins: the scan goes on past the unreadable one.
        assertEquals(SharedDatabaseCheck.SharedDatabase.SHARED,
            SharedDatabaseCheck.applicationsServeDir(List.of(unreadableFileApp(), fileApp(target.toString())),
                target, other, target));
        assertEquals("a readable application elsewhere is a measured no", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
            SharedDatabaseCheck.applicationsServeDir(List.of(fileApp("C:/ib/Elsewhere")), target, other, target)); //$NON-NLS-1$

        // A FILE application that names no directory, or has no infobase, is unreadable too.
        IInfobaseApplication noInfobase = mock(IInfobaseApplication.class);
        for (IInfobaseApplication app : List.of(fileApp(null), fileApp("  "), noInfobase)) //$NON-NLS-1$
        {
            assertEquals(SharedDatabaseCheck.SharedDatabase.UNKNOWN,
                SharedDatabaseCheck.applicationsServeDir(List.of(app), target, other, target));
        }
        // The other edge: a SERVER infobase really has no local directory, so it is a measured no.
        InfobaseReference serverRef = mock(InfobaseReference.class);
        when(serverRef.getConnectionString()).thenReturn(mock(IConnectionString.class));
        IInfobaseApplication serverApp = mock(IInfobaseApplication.class);
        when(serverApp.getInfobase()).thenReturn(serverRef);
        assertEquals(SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
            SharedDatabaseCheck.applicationsServeDir(List.of(serverApp), target, other, target));
    }

    @Test
    public void testAnInfobaseTypedApplicationWithoutTheInterfaceIsUnknown()
    {
        // The kind is known, so its missing infobase is unreadable, not "no local directory".
        Path target = Paths.get("C:/ib/Shared").toAbsolutePath().normalize(); //$NON-NLS-1$
        IProject other = mock(IProject.class);
        IApplicationType type = mock(IApplicationType.class);
        when(type.getId()).thenReturn("com.e1c.g5.dt.applications.type.infobase"); //$NON-NLS-1$
        IApplication app = mock(IApplication.class);
        when(app.getType()).thenReturn(type);
        assertEquals(SharedDatabaseCheck.SharedDatabase.UNKNOWN,
            SharedDatabaseCheck.applicationsServeDir(List.of(app), target, other, target));
        // The other edge: an application of an unrelated kind really has no directory.
        IApplicationType otherType = mock(IApplicationType.class);
        when(otherType.getId()).thenReturn("some.other.type"); //$NON-NLS-1$
        IApplication unrelated = mock(IApplication.class);
        when(unrelated.getType()).thenReturn(otherType);
        assertEquals(SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
            SharedDatabaseCheck.applicationsServeDir(List.of(unrelated), target, other, target));
    }

    @Test
    public void testASiblingInTheSameProjectIsACoOwnerButTheTargetIsNot() throws Exception
    {
        Path target = Paths.get("C:/ib/Shared").toAbsolutePath().normalize(); //$NON-NLS-1$
        IProject project = mock(IProject.class);
        IInfobaseApplication doomed = fileApp(target.toString());
        when(doomed.getId()).thenReturn("doomed"); //$NON-NLS-1$
        IInfobaseApplication sibling = fileApp(target.toString());
        when(sibling.getId()).thenReturn("sibling"); //$NON-NLS-1$
        IApplicationManager mgr = mock(IApplicationManager.class);

        when(mgr.getApplications(project)).thenReturn(List.of(doomed, sibling));
        assertEquals("a sibling serving the same directory keeps the files", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.SHARED,
            SharedDatabaseCheck.projectShares(mgr, project, doomed, target, target));
        when(mgr.getApplications(project)).thenReturn(List.of(doomed));
        assertEquals("the deletion target alone is not its own co-owner", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
            SharedDatabaseCheck.projectShares(mgr, project, doomed, target, target));

        // A same-named twin shares the target's id but is a different application.
        IInfobaseApplication twin = fileApp(target.toString());
        when(twin.getId()).thenReturn("doomed"); //$NON-NLS-1$
        when(mgr.getApplications(project)).thenReturn(List.of(doomed, twin));
        assertEquals("a twin with the same id is still a co-owner", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.SHARED,
            SharedDatabaseCheck.projectShares(mgr, project, doomed, target, target));
        // The target gone from a later snapshot: the twin alone must not be taken for it.
        when(mgr.getApplications(project)).thenReturn(List.of(twin));
        assertEquals("a twin left alone is still a co-owner", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.SHARED,
            SharedDatabaseCheck.projectShares(mgr, project, doomed, target, target));
    }

    @Test
    public void testOnlyOneEqualApplicationIsExcluded()
    {
        // Value equality, as EDT's applications have: two associations of one infobase are equal.
        assertEquals(List.of("b", "a"), SharedDatabaseCheck.withoutOneEqual(List.of("a", "b", "a"), "a")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals("a target absent from the snapshot removes nothing", //$NON-NLS-1$
            List.of("b"), SharedDatabaseCheck.withoutOneEqual(List.of("b"), "a")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("a"), SharedDatabaseCheck.withoutOneEqual(List.of("a"), null)); //$NON-NLS-1$
    }

    @Test
    public void testANullApplicationListIsUnreadNotEmpty() throws Exception
    {
        Path target = Paths.get("C:/ib/Shared").toAbsolutePath().normalize(); //$NON-NLS-1$
        IProject project = mock(IProject.class);
        IApplicationManager mgr = mock(IApplicationManager.class);
        when(mgr.getApplications(project)).thenReturn(null);
        assertEquals(SharedDatabaseCheck.SharedDatabase.UNKNOWN,
            SharedDatabaseCheck.projectShares(mgr, project, null, target, target));
        assertEquals("a null read-back must not confirm the removal", //$NON-NLS-1$
            ApplicationRemovalCheck.COUNT_UNKNOWN, ApplicationRemovalCheck.countAppsWithId(mgr, project, "doomed")); //$NON-NLS-1$
        when(mgr.getApplications(project)).thenReturn(Collections.emptyList());
        assertEquals("an empty list is a measured zero", //$NON-NLS-1$
            0, ApplicationRemovalCheck.countAppsWithId(mgr, project, "doomed")); //$NON-NLS-1$
    }

    private static IInfobaseApplication unreadableFileApp()
    {
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getConnectionString()).thenThrow(new IllegalStateException("unresolvable")); //$NON-NLS-1$
        IInfobaseApplication app = mock(IInfobaseApplication.class);
        when(app.getInfobase()).thenReturn(ref);
        return app;
    }

    private static IInfobaseApplication fileApp(String dir)
    {
        FileConnectionString connection = mock(FileConnectionString.class);
        when(connection.getFile()).thenReturn(dir);
        InfobaseReference ref = mock(InfobaseReference.class);
        when(ref.getConnectionString()).thenReturn(connection);
        IInfobaseApplication app = mock(IInfobaseApplication.class);
        when(app.getInfobase()).thenReturn(ref);
        return app;
    }

    @Test
    public void testAnUnreadableProjectDoesNotStopTheScanForARealCoOwner()
    {
        // The unreadable project comes first; the co-owner behind it must still be found.
        assertEquals(SharedDatabaseCheck.SharedDatabase.SHARED,
            SharedDatabaseCheck.combineProjectAnswers(List.of(
                () -> SharedDatabaseCheck.SharedDatabase.UNKNOWN,
                () -> SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
                () -> SharedDatabaseCheck.SharedDatabase.SHARED)));
    }

    @Test
    public void testAnUnreadableProjectWithNoCoOwnerIsUnknownNotShared()
    {
        assertEquals(SharedDatabaseCheck.SharedDatabase.UNKNOWN,
            SharedDatabaseCheck.combineProjectAnswers(List.of(
                () -> SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
                () -> SharedDatabaseCheck.SharedDatabase.UNKNOWN,
                () -> SharedDatabaseCheck.SharedDatabase.NOT_SHARED)));
    }

    @Test
    public void testCombiningProjectAnswersIsMeasuredOnlyWhenEveryProjectAnswered()
    {
        assertEquals("every project read, none serves the directory", //$NON-NLS-1$
            SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
            SharedDatabaseCheck.combineProjectAnswers(List.of(
                () -> SharedDatabaseCheck.SharedDatabase.NOT_SHARED,
                () -> SharedDatabaseCheck.SharedDatabase.NOT_SHARED)));
        assertEquals("no other project at all", SharedDatabaseCheck.SharedDatabase.NOT_SHARED, //$NON-NLS-1$
            SharedDatabaseCheck.combineProjectAnswers(List.of()));
        // A found co-owner ends the scan: projects after it are never read.
        java.util.concurrent.atomic.AtomicInteger readsAfter = new java.util.concurrent.atomic.AtomicInteger();
        SharedDatabaseCheck.combineProjectAnswers(List.of(
            () -> SharedDatabaseCheck.SharedDatabase.SHARED,
            () -> {
                readsAfter.incrementAndGet();
                return SharedDatabaseCheck.SharedDatabase.NOT_SHARED;
            }));
        assertEquals(0, readsAfter.get());
    }

    @Test
    public void testAnUnknownSharedCheckIsNotReportedAsCoOwnership()
    {
        Path dbDir = Paths.get("C:", "bases", "Demo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String unknown = DatabaseFileOutcome.databaseResultNote(new DatabaseFileOutcome.DbFileOutcome(
            true, dbDir, false, SharedDatabaseCheck.SharedDatabase.UNKNOWN));
        String shared = DatabaseFileOutcome.databaseResultNote(new DatabaseFileOutcome.DbFileOutcome(
            true, dbDir, false, SharedDatabaseCheck.SharedDatabase.SHARED));

        assertTrue("it must say the files were kept", unknown.contains("were KEPT")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("it must say the check could not be completed", //$NON-NLS-1$
            unknown.contains("could not be completed")); //$NON-NLS-1$
        assertTrue("it must say the sharing itself is unknown", //$NON-NLS-1$
            unknown.contains("is shared is UNKNOWN")); //$NON-NLS-1$
        // The sentence this replaced, which stated an unmeasured fact as a measured one.
        assertFalse("an unconcluded check must not claim another project uses the database", //$NON-NLS-1$
            unknown.contains("still used by other project(s)")); //$NON-NLS-1$
        // And the genuinely-shared case must keep saying exactly that.
        assertTrue("a measured co-owner must still be named as one", //$NON-NLS-1$
            shared.contains("still used by other project(s)")); //$NON-NLS-1$
        assertFalse(shared.contains("UNKNOWN")); //$NON-NLS-1$
    }

    @Test
    public void testAnUnknownPreviewSaysTheConfirmReRunsTheCheck()
    {
        Path dbDir = Paths.get("C:", "bases", "Demo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String unknown = DatabaseFileOutcome.databasePreviewNote(true, dbDir,
            SharedDatabaseCheck.SharedDatabase.UNKNOWN);
        String shared = DatabaseFileOutcome.databasePreviewNote(true, dbDir,
            SharedDatabaseCheck.SharedDatabase.SHARED);

        // Preview and confirm are separate calls, each running its OWN bounded enumeration, so a
        // deadline that flips between them makes the preview non-binding. The preview has to say so.
        assertTrue("the preview must say the files would be kept", unknown.contains("KEPT")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the preview must say the check did not complete", //$NON-NLS-1$
            unknown.contains("did not complete")); //$NON-NLS-1$
        assertTrue("the preview must say confirm=true re-runs the check", //$NON-NLS-1$
            unknown.contains("confirm=true re-runs that check")); //$NON-NLS-1$
        assertTrue("the preview must admit the files may be deleted after all", //$NON-NLS-1$
            unknown.contains("may be DELETED after all")); //$NON-NLS-1$
        assertFalse("an unconcluded preview must not claim other projects use it", //$NON-NLS-1$
            unknown.contains("still used by other projects")); //$NON-NLS-1$
        assertTrue("the measured-shared preview keeps its own wording", //$NON-NLS-1$
            shared.contains("still used by other projects")); //$NON-NLS-1$
    }

    // ===== #622: the keep reason is DECLARED on the payload, not only spelled out in the prose =====

    /** The identity every payload test reuses; the names are irrelevant to the discriminator. */
    private static InfobaseDeletionReport.IbIdentity ibId()
    {
        return new InfobaseDeletionReport.IbIdentity("Proj", "app-1", "Demo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testADatabaseDirectoryOutsideEveryRootIsNotPrinted()
    {
        Path outside = Paths.get(java.io.File.listRoots()[0].getPath(), "edt-mcp-no-root-" //$NON-NLS-1$
            + java.util.UUID.randomUUID(), "Demo"); //$NON-NLS-1$
        org.junit.Assume.assumeTrue(com.ditrix.edt.mcp.server.utils.AllowedRoots.display(outside) == null);
        List<String> notes = List.of(
            DatabaseFileOutcome.databasePreviewNote(true, outside, SharedDatabaseCheck.SharedDatabase.NOT_SHARED),
            DatabaseFileOutcome.databaseResultNote(new DbFileOutcome(true, outside, true,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED)),
            DatabaseFileOutcome.databaseResultNote(new DbFileOutcome(true, outside, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED)),
            DatabaseFileOutcome.databaseResultNote(new DbFileOutcome(true, outside, false,
                SharedDatabaseCheck.SharedDatabase.UNKNOWN)));
        for (String note : notes)
        {
            assertFalse(note, note.contains("edt-mcp-no-root-")); //$NON-NLS-1$
        }
        assertTrue(notes.get(0), notes.get(0).contains("AND DELETE its database files from disk (IRREVERSIBLE)")); //$NON-NLS-1$
        assertTrue(notes.get(1), notes.get(1).contains("The database files were deleted from disk.")); //$NON-NLS-1$
        assertTrue(notes.get(2), notes.get(2).contains("The database files were NOT deleted")); //$NON-NLS-1$
        assertTrue(notes.get(3), notes.get(3).contains("The database files were KEPT because")); //$NON-NLS-1$
    }

    @Test
    public void testADatabaseDirectoryInsideARootIsPrintedByItsRootAddress()
    {
        List<com.ditrix.edt.mcp.server.utils.AllowedRoots.Root> roots =
            com.ditrix.edt.mcp.server.utils.AllowedRoots.current().roots();
        org.junit.Assume.assumeFalse(roots.isEmpty());
        com.ditrix.edt.mcp.server.utils.AllowedRoots.Root root = roots.get(0);
        Path inside = root.location().resolve("bases").resolve("Demo"); //$NON-NLS-1$ //$NON-NLS-2$
        String shown = com.ditrix.edt.mcp.server.utils.AllowedRoots.display(inside);
        org.junit.Assume.assumeTrue(shown != null);
        String note = DatabaseFileOutcome.databaseResultNote(new DbFileOutcome(true, inside, true,
            SharedDatabaseCheck.SharedDatabase.NOT_SHARED));
        assertTrue(note, note.contains("The database files at '" + shown + "' were deleted from disk.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(note, note.contains(inside.toString()));
    }

    private static final Path DB_DIR = Paths.get("C:", "bases", "Demo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static JsonObject parse(String json)
    {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static String keptOf(JsonObject payload)
    {
        return payload.has("databaseFilesKept") //$NON-NLS-1$
            ? payload.get("databaseFilesKept").getAsString() : null; //$NON-NLS-1$
    }

    @Test
    public void testEveryKeepReasonThatCanReachADeletionPayloadIsNamedOnIt()
    {
        // One assertion per branch databaseResultNote can take - the serialized payload, because
        // that is what a client reads. A record or a sentence proves nothing about the wire.
        JsonObject notRequested = parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
            new DatabaseFileOutcome.DbFileOutcome(false, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED)));
        JsonObject noDirectory = parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
            new DatabaseFileOutcome.DbFileOutcome(true, null, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED)));
        JsonObject shared = parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.SHARED)));
        JsonObject unknown = parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.UNKNOWN)));
        JsonObject deleteFailed = parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED)));

        assertEquals("notRequested", keptOf(notRequested)); //$NON-NLS-1$
        assertEquals("noDirectory", keptOf(noDirectory)); //$NON-NLS-1$
        assertEquals("shared", keptOf(shared)); //$NON-NLS-1$
        assertEquals("unknown", keptOf(unknown)); //$NON-NLS-1$
        assertEquals("deleteFailed", keptOf(deleteFailed)); //$NON-NLS-1$

        // The distinction the whole change exists for: a measured co-owner and an unconcluded
        // check keep the files for OPPOSITE reasons and must never serialize to the same value.
        assertFalse("an unconcluded check must not serialize as measured co-ownership", //$NON-NLS-1$
            "shared".equals(keptOf(unknown))); //$NON-NLS-1$
    }

    @Test
    public void testADeletionThatWentThroughCarriesNoKeepReason()
    {
        // The over-correction guard for the delete side: a reason always attached would make
        // "kept" meaningless, and would contradict databaseFilesDeleted=true in the same payload.
        JsonObject deleted = parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, true,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED)));

        assertTrue("the files went", deleted.get("databaseFilesDeleted").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("a completed deletion has no keep reason", keptOf(deleted)); //$NON-NLS-1$
    }

    @Test
    public void testKeptAndDeletedAreTwoHalvesOfOneAnswer()
    {
        // The invariant the shared writer exists to guarantee: databaseFilesDeleted=false is never
        // reported without naming why, and deleted=true never carries a keep reason. Both keys are
        // written in ONE place so a future builder cannot emit half the answer.
        for (boolean requested : new boolean[] { true, false })
        {
            for (Path dir : new Path[] { DB_DIR, null })
            {
                for (SharedDatabaseCheck.SharedDatabase state : SharedDatabaseCheck.SharedDatabase
                    .values())
                {
                    for (boolean deleted : new boolean[] { true, false })
                    {
                        JsonObject payload =
                            parse(InfobaseDeletionReport.buildDeleteSuccessResult(ibId(), true, null,
                                new DatabaseFileOutcome.DbFileOutcome(requested, dir, deleted,
                                    state)));
                        boolean reportedDeleted =
                            payload.get("databaseFilesDeleted").getAsBoolean(); //$NON-NLS-1$
                        assertEquals("deleted=" + reportedDeleted + " must decide whether a keep " //$NON-NLS-1$ //$NON-NLS-2$
                            + "reason is present", reportedDeleted, keptOf(payload) == null); //$NON-NLS-1$
                    }
                }
            }
        }
    }

    @Test
    public void testAFailedDeregistrationNamesItselfOnlyWhenNothingElseAlreadyExplainedTheKeep()
    {
        // The deregistration failure is the LAST reason, not the overriding one: it may name
        // itself only where the files would otherwise have been deleted.
        JsonObject wouldHaveDeleted = parse(InfobaseDeletionReport.buildDeregisterFailedResult(ibId(),
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED),
            new IllegalStateException("registry locked"))); //$NON-NLS-1$
        JsonObject notRequested = parse(InfobaseDeletionReport.buildDeregisterFailedResult(ibId(),
            new DatabaseFileOutcome.DbFileOutcome(false, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED),
            new IllegalStateException("registry locked"))); //$NON-NLS-1$

        assertFalse("the files were not deleted", //$NON-NLS-1$
            wouldHaveDeleted.get("databaseFilesDeleted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("deregistrationFailed", keptOf(wouldHaveDeleted)); //$NON-NLS-1$
        assertEquals("notRequested", keptOf(notRequested)); //$NON-NLS-1$
    }

    @Test
    public void testAFailedDeregistrationDoesNotOverwriteAMeasuredCoOwnershipAnswer()
    {
        // The shared-database check has ALREADY run when this branch is reached, and its answer is
        // about the same unchanged fact the preview reported. Answering 'deregistrationFailed'
        // over it lost the 'shared' signal from the machine-readable field and told the user to
        // remove a directory that belongs to another project - while the preview of the identical
        // input said 'shared'.
        IllegalStateException registryLocked = new IllegalStateException("registry locked"); //$NON-NLS-1$
        JsonObject shared = parse(InfobaseDeletionReport.buildDeregisterFailedResult(ibId(),
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.SHARED), registryLocked));
        JsonObject unknown = parse(InfobaseDeletionReport.buildDeregisterFailedResult(ibId(),
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.UNKNOWN), registryLocked));
        JsonObject noDirectory = parse(InfobaseDeletionReport.buildDeregisterFailedResult(ibId(),
            new DatabaseFileOutcome.DbFileOutcome(true, null, false,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED), registryLocked));

        assertEquals("a MEASURED co-owner must survive the deregistration failure", //$NON-NLS-1$
            "shared", keptOf(shared)); //$NON-NLS-1$
        assertEquals("an unconcluded check must stay 'unknown', not become a different reason", //$NON-NLS-1$
            "unknown", keptOf(unknown)); //$NON-NLS-1$
        assertEquals("noDirectory", keptOf(noDirectory)); //$NON-NLS-1$

        // And the prose must not contradict the field it ships beside.
        String sharedMessage = shared.get("message").getAsString(); //$NON-NLS-1$
        assertTrue("a shared database must be named as such in the message: " + sharedMessage, //$NON-NLS-1$
            sharedMessage.contains("still used by other project")); //$NON-NLS-1$
        assertFalse("it must not tell the user to delete a co-owned directory: " + sharedMessage, //$NON-NLS-1$
            sharedMessage.contains("remove the directory manually if intended")); //$NON-NLS-1$
        assertFalse("nor claim a directory exists when none was resolved: " //$NON-NLS-1$
            + noDirectory.get("message").getAsString(), //$NON-NLS-1$
            noDirectory.get("message").getAsString() //$NON-NLS-1$
                .contains("remove the directory manually if intended")); //$NON-NLS-1$
    }

    @Test
    public void testAFailedDeregistrationAndThePreviewAgreeOnTheSameUnchangedFact()
    {
        // preview -> confirm on one input must not flip the answer about co-ownership: only the
        // deletion changes, and this branch never reaches it.
        for (SharedDatabaseCheck.SharedDatabase shared : SharedDatabaseCheck.SharedDatabase.values())
        {
            for (Path dir : new Path[] {DB_DIR, null})
            {
                JsonObject preview =
                    parse(InfobaseDeletionReport.buildPreviewResult(ibId(), true, true, dir, shared));
                JsonObject confirmed = parse(InfobaseDeletionReport.buildDeregisterFailedResult(ibId(),
                    new DatabaseFileOutcome.DbFileOutcome(true, dir, false, shared),
                    new IllegalStateException("registry locked"))); //$NON-NLS-1$
                String previewKept = keptOf(preview);
                if (previewKept != null)
                {
                    assertEquals("preview and a deregister-failed confirm must agree for " //$NON-NLS-1$
                        + shared + "/" + dir, previewKept, keptOf(confirmed)); //$NON-NLS-1$
                }
                else
                {
                    assertEquals("only where the preview would have DELETED may the " //$NON-NLS-1$
                        + "deregistration name itself", "deregistrationFailed", //$NON-NLS-1$ //$NON-NLS-2$
                        keptOf(confirmed));
                }
            }
        }
    }

    @Test
    public void testAPreviewDeclaresTheReasonItWouldKeepTheFiles()
    {
        // The preview is where the agent decides whether to call confirm=true, so the shared /
        // unknown distinction matters MOST here - and it was prose-only.
        JsonObject shared = parse(InfobaseDeletionReport.buildPreviewResult(ibId(), true, true, DB_DIR,
            SharedDatabaseCheck.SharedDatabase.SHARED));
        JsonObject unknown = parse(InfobaseDeletionReport.buildPreviewResult(ibId(), true, true, DB_DIR,
            SharedDatabaseCheck.SharedDatabase.UNKNOWN));
        JsonObject wouldDelete = parse(InfobaseDeletionReport.buildPreviewResult(ibId(), true, true,
            DB_DIR, SharedDatabaseCheck.SharedDatabase.NOT_SHARED));
        JsonObject serverUnknown = parse(StandaloneDeletionReport.buildStandaloneServerPreview(false,
            ibId(), true, true, DB_DIR, SharedDatabaseCheck.SharedDatabase.UNKNOWN));

        assertEquals("shared", keptOf(shared)); //$NON-NLS-1$
        assertEquals("unknown", keptOf(unknown)); //$NON-NLS-1$
        assertNull("a preview that would delete names no keep reason", keptOf(wouldDelete)); //$NON-NLS-1$
        assertEquals("the standalone-server preview answers the same way", //$NON-NLS-1$
            "unknown", keptOf(serverUnknown)); //$NON-NLS-1$
        // A preview changes nothing, so it must not claim an outcome.
        assertFalse("a preview must not report databaseFilesDeleted", //$NON-NLS-1$
            unknown.has("databaseFilesDeleted")); //$NON-NLS-1$
    }

    @Test
    public void testTheStandaloneServerDeletionDeclaresTheSameReasons()
    {
        // The second deletion path had its own result-builder; both must answer identically or the
        // field means something different depending on the application kind.
        JsonObject unknown = parse(StandaloneDeletionReport.buildDeletedResult(ibId(), true,
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, false,
                SharedDatabaseCheck.SharedDatabase.UNKNOWN),
            StandaloneServerSupport.RegistryCleanup.REMOVED, ApplicationRemovalCheck.ReadBack.CONFIRMED));
        JsonObject deleted = parse(StandaloneDeletionReport.buildDeletedResult(ibId(), true,
            new DatabaseFileOutcome.DbFileOutcome(true, DB_DIR, true,
                SharedDatabaseCheck.SharedDatabase.NOT_SHARED),
            StandaloneServerSupport.RegistryCleanup.REMOVED, ApplicationRemovalCheck.ReadBack.CONFIRMED));

        assertEquals("unknown", keptOf(unknown)); //$NON-NLS-1$
        assertNull("a completed deletion has no keep reason", keptOf(deleted)); //$NON-NLS-1$
    }

    @Test
    public void testOnlyConclusiveNameAbsenceAllowsLauncherCleanup() throws Exception
    {
        IApplicationManager manager = mock(IApplicationManager.class);
        IProject project = mock(IProject.class);
        when(manager.getApplications(project)).thenReturn(java.util.Collections.emptyList());
        assertTrue(InfobaseDeletionTarget.resolveTargetApplication(manager, project,
            "Project", null, "orphan", 1000L).nameAbsent); //$NON-NLS-1$ //$NON-NLS-2$
        when(manager.getApplications(project)).thenReturn(null);
        assertFalse(InfobaseDeletionTarget.resolveTargetApplication(manager, project,
            "Project", null, "orphan", 1000L).nameAbsent); //$NON-NLS-1$ //$NON-NLS-2$
        when(manager.getApplications(project)).thenThrow(new com.e1c.g5.dt.applications.ApplicationException("unreadable")); //$NON-NLS-1$
        assertFalse(InfobaseDeletionTarget.resolveTargetApplication(manager, project,
            "Project", null, "orphan", 1000L).nameAbsent); //$NON-NLS-1$ //$NON-NLS-2$
        when(manager.getApplication(project, "  ")).thenReturn(java.util.Optional.empty()); //$NON-NLS-1$
        assertFalse(InfobaseDeletionTarget.resolveTargetApplication(manager, project,
            "Project", "  ", "orphan", 1000L).nameAbsent); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testRegistrationCleanupRequiresExactUuidNameAndSafeFlags()
    {
        String id = java.util.UUID.randomUUID().toString();
        assertNull(InfobaseDeletion.registrationArgumentError(id, null, "probe", true, false)); //$NON-NLS-1$
        for (Map<String, String> invalid : List.of(
            Map.of("registrationId", "1-1-1-1-1", "infobaseName", "probe"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            Map.of("registrationId", "not-a-uuid", "infobaseName", "probe"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            Map.of("registrationId", id), //$NON-NLS-1$
            Map.of("registrationId", id, "infobaseName", "probe", "applicationId", "old"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            Map.of("registrationId", id, "infobaseName", "probe", "deleteRegistration", "false"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            Map.of("registrationId", id, "infobaseName", "probe", "deleteDatabaseFiles", "true"))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            var params = new HashMap<>(invalid);
            params.put("projectName", "MissingProject"); //$NON-NLS-1$ //$NON-NLS-2$
            JsonObject result = JsonParser.parseString(new DeleteInfobaseTool().execute(params)).getAsJsonObject();
            assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
            assertTrue(result.toString(), result.get("error").getAsString().contains("registrationId")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testRegistrationPreviewAndDeletionReturnTheSameRegistrationIdNotAnApplicationId()
    {
        var id = java.util.UUID.randomUUID();
        for (boolean deleted : List.of(false, true))
        {
            var result = JsonParser.parseString(InfobaseDeletionReport.registrationResult(
                "project", "probe", id, deleted).toJson()).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(id.toString(), result.get("registrationId").getAsString()); //$NON-NLS-1$
            assertFalse(result.has("applicationId")); //$NON-NLS-1$
            assertEquals(deleted ? "deleted" : "preview", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertFalse(result.get("databaseFilesDeleted").getAsBoolean()); //$NON-NLS-1$
        }
    }

    @Test
    public void testContextSwitchWhileConsentWaitsPreventsEveryMutation()
    {
        var expected = com.ditrix.edt.mcp.server.utils.BranchContexts.toContext("feat/original"); //$NON-NLS-1$
        var current = new java.util.concurrent.atomic.AtomicReference<>(expected);
        var mutation = mock(Runnable.class);
        String result = InfobaseDeletionGuard.afterConsent(expected, current::get, () -> {
            current.set(com.ditrix.edt.mcp.server.utils.BranchContexts.toContext("feat/other")); //$NON-NLS-1$
            return null;
        }, () -> { mutation.run(); return "unexpected deletion"; }); //$NON-NLS-1$
        var json = JsonParser.parseString(result).getAsJsonObject();
        assertFalse(json.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result, result.contains("context changed")); //$NON-NLS-1$
        org.mockito.Mockito.verify(mutation, org.mockito.Mockito.never()).run();
    }

    @Test
    public void testStableContextAllowsMutationAndDeclinedConsentDoesNot()
    {
        var context = com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseAssociationContext.empty();
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Supplier<String> mutation = () -> { writes.incrementAndGet(); return "done"; }; //$NON-NLS-1$
        assertEquals("done", InfobaseDeletionGuard.afterConsent(context, () -> context, () -> null, mutation)); //$NON-NLS-1$
        assertEquals("declined", InfobaseDeletionGuard.afterConsent(context, () -> context, () -> "declined", mutation)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, writes.get());
        String result = InfobaseDeletionGuard.afterConsent(context,
            () -> { throw new IllegalStateException("provider unavailable"); }, () -> null, mutation); //$NON-NLS-1$
        assertFalse(JsonParser.parseString(result).getAsJsonObject().get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(1, writes.get());
    }

    private static IApplication app(String id)
    {
        IApplication application = mock(IApplication.class);
        when(application.getId()).thenReturn(id);
        return application;
    }
}
