// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.move;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBase;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils.DeclaredBaseProject;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Separate, in-memory EDT configurations exercise both sides of the extension boundary. */
public class MoveScopeTest
{
    private static final MdClassFactory MD = MdClassFactory.eINSTANCE;
    private static final String FROM = "ОбщийМодуль.СТАРЫЙ";
    private static final String TO = "CommonModule.newlibrary";
    private static final UUID OLD_ID = new UUID(0, 1);
    private static final UUID NEW_ID = new UUID(0, 2);

    private final Configuration base = MD.createConfiguration();
    private final MetadataScope scope = MetadataScope.ofConfiguration(base);
    private final CommonModule from = add(base, "Старый", OLD_ID);
    private final CommonModule to = add(base, "NewLibrary", NEW_ID);
    private final List<String> blockers = new ArrayList<>();

    private static CommonModule add(Configuration config, String name, UUID uuid)
    {
        CommonModule module = MD.createCommonModule();
        module.setName(name);
        module.setUuid(uuid);
        module.setServer(true);
        module.setServerCall(false);
        module.setGlobal(false);
        module.setClientManagedApplication(false);
        module.setClientOrdinaryApplication(false);
        module.setExternalConnection(false);
        module.setPrivileged(false);
        module.setReturnValuesReuse(ReturnValuesReuse.DONT_USE);
        config.getCommonModules().add(module);
        return module;
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    @Test
    public void addressesResolveOnlyToDistinctOwnedModuleNames()
    {
        from.getSynonym().put("en", "Caption");
        var pair = MoveScope.endpoints(scope, FROM, TO, blockers);
        assertEquals("Старый", pair.from().name());
        assertEquals("NewLibrary", pair.to().name());
        assertEquals(pair, MoveScope.endpoints(scope, "CommonModule.старый", "ОбщийМодуль.NewLibrary", blockers));
        assertEquals(List.of(), blockers);
        for (String invalid : List.of("CommonModule.Caption", "Catalog.Старый", "CommonModule.Старый.",
            "CommonModule.Старый.Module", "CommonModule.../Старый", "CommonModule.Missing"))
        {
            IllegalArgumentException problem = assertThrows(IllegalArgumentException.class,
                () -> MoveScope.endpoints(scope, invalid, TO, blockers));
            assertTrue(problem.getMessage(), Refusals.messageOf(problem).contains("fromFqn"));
        }
        assertThrows(IllegalArgumentException.class,
            () -> MoveScope.endpoints(scope, FROM, "CommonModule.Старый", blockers));
        to.setObjectBelonging(ObjectBelonging.ADOPTED);
        assertThrows(IllegalArgumentException.class, () -> MoveScope.endpoints(scope, FROM, TO, blockers));
        add(base, "стаРый", new UUID(0, 3));
        var duplicate = assertThrows(IllegalArgumentException.class,
            () -> MoveScope.endpoints(scope, FROM, TO, blockers));
        assertTrue(Refusals.messageOf(duplicate).contains("Ambiguous common module"));
    }

    @Test
    public void previewNamesEveryChangedExecutionPropertyIncludingPrivilegeEscalation()
    {
        to.setServer(false);
        to.setServerCall(true);
        to.setClientManagedApplication(true);
        to.setClientOrdinaryApplication(true);
        to.setExternalConnection(true);
        to.setPrivileged(true);
        to.setReturnValuesReuse(ReturnValuesReuse.DURING_SESSION);
        from.setGlobal(true);
        MoveScope.endpoints(scope, FROM, TO, blockers);
        assertEquals(blockers.toString(), 8, blockers.size());
        assertTrue(blockers.get(0).contains("non-global"));
        for (String fact : List.of("server=false", "serverCall=true", "clientManagedApplication=true",
            "clientOrdinaryApplication=true", "externalConnection=true", "privileged=true",
            "returnValuesReuse=" + ReturnValuesReuse.DURING_SESSION))
        {
            assertTrue(fact, blockers.stream().anyMatch(reason -> reason.contains("CommonModule.NewLibrary has " + fact)));
        }
    }

    @Test
    public void identityCoversSimultaneousContextChangesAndRecreatedModulesEvenWithoutBlockers()
    {
        String original = MoveScope.identity(MoveScope.endpoints(scope, FROM, TO, blockers), List.of());
        from.setPrivileged(true);
        to.setPrivileged(true);
        assertNotEquals(original, MoveScope.identity(MoveScope.endpoints(scope, FROM, TO, blockers), List.of()));
        from.setPrivileged(false);
        to.setPrivileged(false);
        assertEquals(original, MoveScope.identity(MoveScope.endpoints(scope, FROM, TO, blockers), List.of()));
        to.setUuid(new UUID(0, 3));
        assertNotEquals(original, MoveScope.identity(MoveScope.endpoints(scope, FROM, TO, blockers), List.of()));
        assertEquals(List.of(), blockers);
    }

    @Test
    public void onlyReadyExtensionsInScopeAreSelectedAndExternalObjectsStayOut()
    {
        IProject main = project("Main");
        IProject a = project("AddonA");
        IProject b = project("AddonB");
        IProject external = project("External");
        var projects = List.of(main, external, b, a);
        var extensions = List.of(b, a);
        var ready = Map.of("Main", ProjectState.READY, "AddonA", ProjectState.READY, "AddonB", ProjectState.READY,
            "External", ProjectState.NOT_AVAILABLE);
        var selected = MoveScope.select(main, projects, extensions, ready, true);
        assertEquals(List.of(main, a, b), selected.projects());
        assertEquals(List.of("External"), selected.skipped());
        var busy = Map.of("Main", ProjectState.READY, "AddonA", ProjectState.BUILDING, "AddonB", ProjectState.READY);
        var projectOnly = MoveScope.select(main, projects, extensions, busy, false);
        assertEquals(List.of(main), projectOnly.projects());
        assertEquals(List.of("AddonA", "AddonB", "External"), projectOnly.skipped());
        var refusal = assertThrows(IllegalStateException.class,
            () -> MoveScope.select(main, projects, extensions, busy, true));
        assertTrue(Refusals.messageOf(refusal).contains("AddonA"));
        assertThrows(IllegalStateException.class, () -> MoveScope.select(main, projects, extensions, Map.of(), false));
    }

    @Test
    public void anExtensionChangingBaseCannotAuthorizeCrossProjectEdits()
    {
        MoveScope.requireBase("Main", "Addon", new DeclaredBase(DeclaredBaseProject.DECLARED, "Main"));
        for (DeclaredBase invalid : List.of(new DeclaredBase(DeclaredBaseProject.DECLARED, "Other"),
            new DeclaredBase(DeclaredBaseProject.UNREADABLE, null), new DeclaredBase(DeclaredBaseProject.NONE, null)))
        {
            var problem = assertThrows(IllegalStateException.class, () -> MoveScope.requireBase("Main", "Addon", invalid));
            assertTrue(Refusals.messageOf(problem).contains("Addon"));
        }
    }

    @Test
    public void anExtensionCannotCaptureEitherModuleOrAliasItsBaseUuid()
    {
        base.setUuid(new UUID(0, 10));
        var pair = MoveScope.endpoints(scope, FROM, TO, blockers);
        Configuration extension = MD.createConfiguration();
        extension.setExtendedConfigurationObject(base.getUuid());
        MetadataScope extensionScope = MetadataScope.ofConfiguration(extension);
        CommonModule local = add(extension, "СТАРЫЙ", new UUID(0, 3));
        local.setObjectBelonging(ObjectBelonging.ADOPTED);
        local.setExtendedConfigurationObject(OLD_ID);
        var valid = MoveScope.overlay(extensionScope, "Addon", pair, blockers);
        assertEquals(List.of(new MoveScope.Adoption("СТАРЫЙ", local.getUuid(), OLD_ID)), valid.modules());
        assertEquals(List.of(), blockers);
        local.setExtendedConfigurationObject(NEW_ID);
        add(extension, "newlibrary", new UUID(0, 4));
        extension.setExtendedConfigurationObject(new UUID(0, 20));
        var conflict = MoveScope.overlay(extensionScope, "Addon", pair, blockers);
        assertNotEquals(MoveScope.identity(pair, List.of(valid)), MoveScope.identity(pair, List.of(conflict)));
        assertEquals(blockers.toString(), 4, blockers.size());
        assertTrue(blockers.stream().anyMatch(message -> message.contains("conflicting CommonModule.Старый")));
        assertTrue(blockers.stream().anyMatch(message -> message.contains("conflicting CommonModule.NewLibrary")));
        assertTrue(blockers.stream().anyMatch(message -> message.contains("another module name")));
        assertTrue(blockers.stream().anyMatch(message -> message.contains("configuration UUID")));
    }

    @Test
    public void subscriptionsAndJobsAreReportedPerProjectWithoutTouchingStoredProperties()
    {
        var pair = MoveScope.endpoints(scope, FROM, TO, blockers);
        var event = MD.createEventSubscription();
        event.setName("OnWrite");
        event.setHandler("ОбщийМодуль.старый.ЗАПИСЬ");
        base.getEventSubscriptions().add(event);
        var extension = MD.createConfiguration();
        var job = MD.createScheduledJob();
        job.setName("Nightly");
        job.setMethodName("CommonModule.СТАРЫЙ.Run");
        extension.getScheduledJobs().add(job);
        var ignored = MD.createScheduledJob();
        ignored.setName("NotMoved");
        ignored.setMethodName("Старый.RunLater");
        extension.getScheduledJobs().add(ignored);
        var unrelated = MD.createScheduledJob();
        unrelated.setName("Unrelated");
        unrelated.setMethodName("Other.Run");
        extension.getScheduledJobs().add(unrelated);
        var names = List.of("Запись", "run");
        List<String> rows = new ArrayList<>();
        MoveScope.bindings(base, "Main", pair, names, rows);
        MoveScope.bindings(extension, "Addon", pair, names, rows);
        assertEquals(List.of("Main EventSubscription.OnWrite.handler - update manually from CommonModule.Старый.ЗАПИСЬ"
            + " to CommonModule.NewLibrary.ЗАПИСЬ", "Addon ScheduledJob.Nightly.methodName - update manually from "
            + "CommonModule.Старый.Run to CommonModule.NewLibrary.Run"), rows);
        assertEquals("ОбщийМодуль.старый.ЗАПИСЬ", event.getHandler());
        assertEquals("CommonModule.СТАРЫЙ.Run", job.getMethodName());
    }

    @Test
    public void unresolvedBindingOwnersCannotPassAsAnEmptyScan()
    {
        var pair = MoveScope.endpoints(scope, FROM, TO, blockers);
        var missing = MD.createScheduledJob();
        ((InternalEObject)missing).eSetProxyURI(URI.createURI("bm:/missing"));
        base.getScheduledJobs().add(missing);
        var problem = assertThrows(IllegalStateException.class,
            () -> MoveScope.bindings(base, "Main", pair, List.of("Run"), new ArrayList<>()));
        assertNotNull(Refusals.messageOf(problem));
    }

    @Test
    public void exhaustingTheMetadataBudgetRefusesThePlanInsteadOfSilentlyDroppingTheLastJob()
    {
        var pair = MoveScope.endpoints(scope, FROM, TO, blockers);
        var job = MD.createScheduledJob();
        job.setName("Queued");
        job.setMethodName("Старый.Run");
        base.getScheduledJobs().add(job);
        var rows = new ArrayList<>(Collections.nCopies(MovePlan.MAX_ROWS, "previous"));
        var problem = assertThrows(IllegalStateException.class,
            () -> MoveScope.bindings(base, "Main", pair, List.of("Run"), rows));
        assertTrue(Refusals.messageOf(problem).contains("metadata bindings"));
        assertEquals(MovePlan.MAX_ROWS, rows.size());
    }
}
