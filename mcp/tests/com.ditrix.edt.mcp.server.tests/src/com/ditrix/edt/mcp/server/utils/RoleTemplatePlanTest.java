// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.BmBasicTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.event.IEventBroker;
import com._1c.g5.v8.dt.core.model.IModelObjectCollectionRuntimeOrderSorter;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.rights.IRightInfosService;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.impl.ModifyMetadataTool;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** #1038: detached cross-project snapshots, exact text, and preflight before any rights write. */
public class RoleTemplatePlanTest
{
    private static final String TEXT = "  #Если &Параметр\r\nГДЕ Имя = \"A|B\"\n\t // tail  \r\n";

    @Test
    public void defaultsAndOverridesSelectTheSourceAndKeepTheTextExactly()
    {
        List<RoleTemplatePlan.Source> sources = new ArrayList<>();
        var resolved = RoleTemplatePlan.resolve("Extension", List.of(
            json("{name:'ДляОбъекта(Поле)',fromRole:'Роль.Источник'}"),
            json("{op:'edit',name:'Renamed',fromRole:'Role.Source',fromProject:'Base',fromName:'Original'}")),
            source -> { sources.add(source); return TEXT; });
        assertEquals(new RoleTemplatePlan.Source("Extension", "Роль.Источник", "ДляОбъекта(Поле)"), sources.get(0));
        assertEquals(new RoleTemplatePlan.Source("Base", "Role.Source", "Original"), sources.get(1));
        assertEquals(TEXT, resolved.get(0).condition());
        assertEquals(TEXT, resolved.get(1).condition());
        assertEquals("Renamed", resolved.get(1).name());
        assertEquals("edit", resolved.get(1).op());
    }

    @Test
    public void inlineAndDeleteNeverReadASource()
    {
        var entries = RoleTemplatePlan.resolve("P", List.of(json("{name:'T',condition:'C'}"),
            json("{op:'delete',name:'Old'}")), source -> { throw new AssertionError(source); });
        assertEquals("C", entries.get(0).condition());
        assertNull(entries.get(1).condition());
    }

    @Test
    public void englishAndRussianTypeTokensResolveProgrammaticNamesButNeverSynonyms()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Источник");
        role.getSynonym().put("en", "Source synonym");
        role.setRights(description("ДляОбъекта(Поле)", TEXT));
        config.getRoles().add(role);
        MetadataScope scope = MetadataScope.ofConfiguration(config);
        for (String fqn : List.of("Role.Источник", "Роль.Источник"))
        {
            assertEquals(TEXT, RoleTemplatePlan.readSource(scope,
                new RoleTemplatePlan.Source("Base", fqn, "ДляОбъекта(Поле)")));
        }
        refuses(() -> RoleTemplatePlan.readSource(scope,
            new RoleTemplatePlan.Source("Base", "Role.Source synonym", "ДляОбъекта(Поле)")),
            "Source synonym", "get_metadata_objects");
    }

    @Test
    public void sourceMustBeARoleAndTemplateMustExist()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Empty");
        config.getRoles().add(role);
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("WrongKind");
        config.getCatalogs().add(catalog);
        MetadataScope scope = MetadataScope.ofConfiguration(config);
        refuses(() -> RoleTemplatePlan.readSource(scope,
            new RoleTemplatePlan.Source("Base", "Catalog.WrongKind", "T")),
            "Catalog.WrongKind", "get_metadata_objects");
        refuses(() -> RoleTemplatePlan.readSource(scope,
            new RoleTemplatePlan.Source("Base", "Role.Empty", "Missing")), "Missing", "get_metadata_details");
        role.setRights(description("T", TEXT));
        refuses(() -> RoleTemplatePlan.readSource(scope,
            new RoleTemplatePlan.Source("Base", "Role.Empty", "Missing")), "Missing", "get_metadata_details");
    }

    @Test
    public void sourceNamesFollowExistingCaseInsensitiveTemplateLookup()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Source");
        role.setRights(description("ByObject", TEXT));
        config.getRoles().add(role);
        assertEquals(TEXT, RoleTemplatePlan.readSource(MetadataScope.ofConfiguration(config),
            new RoleTemplatePlan.Source("P", "Role.Source", "byobject")));
    }

    @Test
    public void validationCoversXorSourceDependenciesDeleteAndInvalidTypes()
    {
        Map<String, String> invalid = Map.ofEntries(
            Map.entry("{name:'T',fromRole:'Role.S',condition:'C'}", "mutually exclusive"),
            Map.entry("{name:'T'}", "condition"),
            Map.entry("{name:'T',condition:'C',fromName:'N'}", "requires 'fromRole'"),
            Map.entry("{name:'T',condition:'C',fromProject:'P'}", "requires 'fromRole'"),
            Map.entry("{name:'T',op:'delete',fromRole:'Role.S'}", "delete"),
            Map.entry("{name:'T',fromRole:7}", "fromRole"),
            Map.entry("{name:'T',fromRole:'Role.S',fromName:null}", "fromName"),
            Map.entry("{name:'T',fromRole:'Role.S',fromProject:' '}", "fromProject"),
            Map.entry("{name:'T',condition:{}}", "condition"),
            Map.entry("{name:' ',condition:'C'}", "name"));
        invalid.forEach((payload, needle) -> {
            String error = RoleRightsWriter.validateTemplateEntry(json(payload));
            assertNotNull(payload, error);
            assertTrue(error, error.contains(needle));
        });
        assertNull(RoleRightsWriter.validateTemplateEntry(json("{name:'T',fromRole:'Роль.Источник'}")));
        assertNull(RoleRightsWriter.validateTemplateEntry(json("{name:'T',op:'delete'}")));
    }

    @Test
    public void addSameTextIsCountedWithoutAnyNativeTaskOrBootstrap()
    {
        Probe probe = new Probe(description("T", TEXT));
        var result = probe.apply(List.of(json("{name:'t',fromRole:'Role.Source'}")), source -> TEXT);
        assertFalse(result.error, result.hasError());
        assertEquals(1, result.templates);
        assertFalse(result.rightsModelWritten);
        assertEquals(0, probe.nativeTasks.get());
        verify(probe.model, never()).execute(any());
        verify(probe.generator, never()).generateExternalPropertyFqn(any(), any());
    }

    @Test
    public void differentTextIsRefusedBeforeBootstrapOrRightsAndRequiresExplicitEdit()
    {
        Probe probe = new Probe(description("T", TEXT));
        var result = probe.apply(List.of(json("{name:'T',fromRole:'Role.Source'}")), source -> TEXT + " ");
        assertTrue(result.hasError());
        assertTrue(result.error, result.error.contains("op 'edit'"));
        assertFalse(result.rightsModelWritten);
        assertEquals(0, probe.nativeTasks.get());
        verify(probe.model, never()).execute(any());
    }

    @Test
    public void missingLaterSourceRefusesBeforeEarlierTemplateOrRightsOrBootstrap()
    {
        Probe probe = new Probe(null);
        List<JsonObject> entries = List.of(json("{name:'First',condition:'C'}"),
            json("{name:'T',fromRole:'Role.Missing'}"));
        var result = probe.apply(entries, source -> {
            throw new RoleRightsWriter.RoleWriteException(ToolResult.error(
                "Role.Missing not found; use get_metadata_objects").toJson());
        });
        assertTrue(result.hasError());
        assertEquals(0, result.templates);
        assertEquals(0, result.rights);
        assertFalse(result.rightsModelWritten);
        assertNull(probe.role.getRights());
        verify(probe.model, never()).execute(any());
    }

    @Test
    public void copiedAddAndEditReachTheNativeTaskPath()
    {
        Probe probe = new Probe(description("Old", "before"));
        var result = probe.apply(List.of(json("{name:'New',fromRole:'Role.Source'}"),
            json("{op:'edit',name:'Old',fromRole:'Role.Source'}")), source -> TEXT);
        assertFalse(result.error, result.hasError());
        assertTrue(result.rightsModelWritten);
        assertEquals(2, result.templates);
        assertEquals(2, probe.nativeTasks.get());
    }

    @Test
    public void planSimulatesRepeatedAddEditDeleteWithoutMutatingTheSnapshot()
    {
        Map<String, String> before = Map.of("Old", "original");
        var entries = RoleTemplatePlan.resolve("P", List.of(
            json("{name:'New',condition:'A'}"), json("{name:'new',condition:'A'}"),
            json("{op:'edit',name:'New',condition:'B'}"), json("{name:'NEW',condition:'B'}"),
            json("{op:'delete',name:'New'}"), json("{name:'New',condition:'C'}")), source -> TEXT);
        var plan = RoleTemplatePlan.plan(before, entries);
        assertEquals(List.of(false, true, false, true, false, false),
            plan.stream().map(RoleTemplatePlan.Entry::unchanged).toList());
        assertEquals(Map.of("Old", "original"), before);
        refuses(() -> RoleTemplatePlan.plan(before, RoleTemplatePlan.resolve("P", List.of(
            json("{name:'X',condition:'A'}"), json("{name:'x',condition:'B'}")), source -> TEXT)), "x", "edit");
    }

    @Test
    public void editOrDeleteMissingTemplateRefusesDuringPreflight()
    {
        for (String payload : List.of("{op:'edit',name:'Absent',condition:'C'}", "{op:'delete',name:'Absent'}"))
        {
            Probe probe = new Probe(null);
            var result = probe.apply(List.of(json(payload)), source -> TEXT);
            assertTrue(result.hasError());
            assertTrue(result.error, result.error.contains("Absent"));
            assertFalse(result.rightsModelWritten);
            assertNull(probe.role.getRights());
            verify(probe.model, never()).execute(any());
        }
    }

    @Test
    public void schemaDeclaresAllCopyFieldsAndItsDefaultsAndXor()
    {
        JsonObject templates = JsonParser.parseString(new ModifyMetadataTool().getInputSchema())
            .getAsJsonObject().getAsJsonObject("properties").getAsJsonObject("templates");
        JsonObject members = templates.getAsJsonObject("items").getAsJsonObject("properties");
        for (String key : List.of("condition", "fromRole", "fromProject", "fromName"))
        {
            assertEquals(key, "string", members.getAsJsonObject(key).get("type").getAsString());
        }
        String prose = templates.get("description").getAsString();
        assertTrue(prose, prose.contains("exactly one"));
        assertTrue(prose, prose.contains("fromProject defaults to projectName"));
        assertTrue(prose, prose.contains("fromName to name"));
    }

    private static JsonObject json(String text)
    {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static RoleDescription description(String name, String condition)
    {
        RoleDescription description = RightsFactory.eINSTANCE.createRoleDescription();
        var template = RightsFactory.eINSTANCE.createRestrictionTemplate();
        template.setName(name);
        template.setCondition(condition);
        description.getTemplates().add(template);
        return description;
    }

    private static void refuses(Runnable operation, String... needles)
    {
        try
        {
            operation.run();
            fail("expected a template preflight refusal");
        }
        catch (RoleRightsWriter.RoleWriteException error)
        {
            for (String needle : needles)
            {
                assertTrue(error.getErrorJson(), error.getErrorJson().contains(needle));
            }
        }
    }

    private static final class Probe
    {
        final Role role = mock(Role.class, withSettings().extraInterfaces(IBmObject.class));
        final IBmModel model = mock(IBmModel.class);
        final ITopObjectFqnGenerator generator = mock(ITopObjectFqnGenerator.class);
        final AtomicInteger nativeTasks = new AtomicInteger();
        final RoleRightsWriter.Context context;

        Probe(RoleDescription description)
        {
            when(role.getName()).thenReturn("Target");
            if (description != null)
            {
                RoleDescription registered = mock(RoleDescription.class, withSettings().extraInterfaces(IBmObject.class));
                when(registered.getTemplates()).thenReturn(description.getTemplates());
                when(((IBmObject)registered).bmIsTransient()).thenReturn(false);
                when(((IBmObject)registered).bmIsTop()).thenReturn(true);
                when(role.getRights()).thenReturn(registered);
            }
            IBmTransaction tx = mock(IBmTransaction.class);
            when(tx.getObjectById(42L)).thenReturn((IBmObject)role);
            when(model.executeReadonlyTask(any())).thenAnswer(inv ->
                ((IBmTask<?>)inv.getArgument(0)).execute(tx, new NullProgressMonitor()));
            when(model.execute(any())).thenAnswer(inv -> {
                IBmTask<?> task = inv.getArgument(0);
                if (task instanceof BmBasicTask)
                {
                    nativeTasks.incrementAndGet();
                    return null;
                }
                return task.execute(tx, new NullProgressMonitor());
            });
            when(generator.generateExternalPropertyFqn(any(), any())).thenReturn("Role.Target.Rights");
            IProject project = mock(IProject.class);
            when(project.getName()).thenReturn("P");
            context = new RoleRightsWriter.Context(project, MdClassFactory.eINSTANCE.createConfiguration(),
                model, role, 42L, mock(IRightInfosService.class), mock(IEventBroker.class),
                mock(IModelObjectCollectionRuntimeOrderSorter.class));
        }

        RoleRightsWriter.Result apply(List<JsonObject> templates, RoleTemplatePlan.SourceReader reader)
        {
            return RoleRightsWriter.applyResolved(context, generator, List.of(), templates, null, reader);
        }
    }
}
