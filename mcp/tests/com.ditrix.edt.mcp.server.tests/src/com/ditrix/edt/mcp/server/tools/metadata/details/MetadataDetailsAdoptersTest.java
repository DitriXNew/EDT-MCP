// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.details;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.SourceTree;
import com.ditrix.edt.mcp.server.utils.AdoptedReferenceTargets;
import com.ditrix.edt.mcp.server.utils.AdoptedReferenceTargetsTest;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class MetadataDetailsAdoptersTest
{
    @Test
    public void oneExtensionReadPerRequestWithoutHoldingTheBaseRead() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var factory = MdClassFactory.eINSTANCE;
            var base = fixture.config;
            var extension = factory.createConfiguration();
            var copy = spy(factory.createCatalog());
            copy.setName("LocalName");
            copy.setObjectBelonging(ObjectBelonging.ADOPTED);
            extension.getCatalogs().add(copy);
            for (String name : List.of("Goods", "Заказы"))
            {
                var catalog = factory.createCatalog();
                catalog.setName(name);
                catalog.setUuid(UUID.randomUUID());
                base.getCatalogs().add(catalog);
            }
            copy.setExtendedConfigurationObject(base.getCatalogs().get(1).getUuid());
            // A UUID match in another collection must not mark the common module as adopted.
            base.getCommonModules().get(1).setUuid(copy.getExtendedConfigurationObject());
            var manager = Activator.getDefault().getBmModelManager();
            var installed = installExtension(fixture, extension);
            var context = installed.context();
            var project = installed.project();
            var addresses = List.of("Catalog.Goods", "Справочник.Заказы", "CommonModule.Код");
            clearInvocations(copy);
            String result = MetadataDetailsRead.readAll(fixture.name(), addresses, context);
            verify(copy).getExtendedConfigurationObject();
            verify(manager).getModel(project);
            verify(installed.model()).executeReadonlyTask(any());
            verify(fixture.configurations).getConfiguration(project);
            String note = "**Adopted copies:** Read this object separately in Extra.";
            assertTrue(result, result.contains("## Catalog: Goods"));
            assertTrue(result, result.contains("## Catalog: Заказы"));
            assertTrue(result, result.contains("## CommonModule: Код"));
            assertTrue(result, result.indexOf(note) > result.indexOf("## Catalog: Заказы"));
            assertTrue(result, result.indexOf(note) < result.indexOf("## CommonModule: Код"));
            assertEquals(result, result.indexOf(note), result.lastIndexOf(note));
            assertFalse(result, result.contains("Extension coverage incomplete"));

            var unavailable = mock(IProject.class);
            when(unavailable.getName()).thenReturn("Unavailable");
            context.dependencies = AdoptedReferenceTargetsTest.readySnapshot(unavailable, project);
            String partial = MetadataDetailsRead.readAll(fixture.name(), addresses, context);
            assertTrue(partial, partial.contains(note));
            assertTrue(partial, partial.contains("**Extension coverage incomplete:** "
                + "BM model is unavailable for extension 'Unavailable'."));
            verify(manager).getModel(unavailable);

            context.dependencies = AdoptedReferenceTargetsTest.readySnapshot(project);
            extension.getCatalogs().clear();
            String next = MetadataDetailsRead.readAll(fixture.name(), addresses, context);
            assertFalse(next, next.contains(note));
            assertFalse(next, next.contains("Extension coverage incomplete"));
        }
    }

    private record Installed(IProject project, IBmModel model, MetadataDetailsRead.RenderContext context) { }

    private static Installed installExtension(HeadlessReadFixture fixture, Configuration extension)
    {
        return installExtension(fixture, extension, "Extra");
    }

    private static Installed installExtension(HeadlessReadFixture fixture, Configuration extension, String name)
    {
        var project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        var manager = Activator.getDefault().getBmModelManager();
        var model = mock(IBmModel.class);
        when(manager.getModel(project)).thenReturn(model);
        var reading = new AtomicBoolean();
        when(model.executeReadonlyTask(any())).thenAnswer(invocation -> {
            assertEquals("extension lookup inside a base transaction", 0, fixture.depth);
            reading.set(true);
            try
            {
                IBmTask<?> task = invocation.getArgument(0);
                return task.execute(null, null);
            }
            finally
            {
                reading.set(false);
            }
        });
        when(fixture.configurations.getConfiguration(project)).thenAnswer(invocation -> {
            assertTrue("extension configuration outside its transaction", reading.get());
            return extension;
        });
        var context = new MetadataDetailsRead.RenderContext(fixture.project(), MetadataScope.ofConfiguration(fixture.config),
            fixture.model, "en", false, false, false, 0);
        context.dependencies = AdoptedReferenceTargetsTest.readySnapshot(project);
        return new Installed(project, model, context);
    }

    private static Subsystem subsystem(Configuration config, Subsystem parent, String name)
    {
        Subsystem item = MdClassFactory.eINSTANCE.createSubsystem();
        item.setUuid(UUID.randomUUID());
        item.setName(name);
        if (parent == null)
        {
            config.getSubsystems().add(item);
        }
        else
        {
            parent.getSubsystems().add(item);
            item.setParentSubsystem(parent);
        }
        return item;
    }

    @Test
    public void nestedSubsystemAdoptionFollowsUuidLinksAcrossAllLevels() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var base = fixture.config;
            var root = subsystem(base, null, "Parent");
            var branch = subsystem(base, root, "Branch");
            var leaf = subsystem(base, branch, "Заказы");
            subsystem(base, branch, "Other");
            var extension = MdClassFactory.eINSTANCE.createConfiguration();
            var copyRoot = subsystem(extension, null, "Parent");
            var copyBranch = subsystem(extension, copyRoot, "Branch");
            var copyLeaf = subsystem(extension, copyBranch, "Other");
            copyRoot.setObjectBelonging(ObjectBelonging.ADOPTED);
            copyRoot.setExtendedConfigurationObject(root.getUuid());
            copyBranch.setObjectBelonging(ObjectBelonging.ADOPTED);
            copyBranch.setExtendedConfigurationObject(branch.getUuid());
            copyLeaf.setObjectBelonging(ObjectBelonging.ADOPTED);
            copyLeaf.setExtendedConfigurationObject(leaf.getUuid());
            var resource = new ResourceImpl(URI.createURI("bm:/nestedCopy"));
            resource.getContents().add(copyLeaf);

            var installed = installExtension(fixture, extension);
            var context = installed.context();
            String prefix = "Subsystem.Parent.Subsystem.Branch.Subsystem.";
            String text = MetadataDetailsRead.readAll(fixture.name(), List.of(prefix + "Заказы",
                "Подсистема.Parent.Подсистема.Branch.Подсистема.Заказы", prefix + "Other"), context);
            verify(installed.model()).executeReadonlyTask(any());
            String note = "**Adopted copies:** Read this object separately in Extra.";
            assertFalse(text, text.contains("## Errors"));
            assertFalse(text, text.contains("Extension coverage incomplete"));
            String[] cards = text.split("## Subsystem: ");
            assertEquals(text, 4, cards.length);
            for (int i = 1; i <= 2; i++)
            {
                assertTrue(text, cards[i].startsWith("Заказы\n"));
                assertTrue(text, cards[i].contains(note));
            }
            assertTrue(text, cards[3].startsWith("Other\n"));
            assertFalse(text, cards[3].contains(note));

            var target = AdoptedReferenceTargets.resolve((IBmObject)leaf, context.dependencies);
            assertTrue(target.getFailureReason(), target.isComplete());
            assertEquals(List.of("Extra"), target.getAdopters());
            assertEquals(List.of(EcoreUtil.getURI(copyLeaf)), target.getTargetURIs());
        }
    }

    @Test
    public void unresolvedChildMarksCoverageIncompleteWithoutHidingOtherLinks() throws Exception
    {
        try (var fixture = new HeadlessReadFixture())
        {
            var base = subsystem(fixture.config, null, "Root");
            var extension = MdClassFactory.eINSTANCE.createConfiguration();
            var root = subsystem(extension, null, "Root");
            root.setObjectBelonging(ObjectBelonging.ADOPTED);
            root.setExtendedConfigurationObject(base.getUuid());
            var child = subsystem(extension, root, "Child");
            child.getSubsystems().add(root);
            var missing = MdClassFactory.eINSTANCE.createSubsystem();
            ((InternalEObject)missing).eSetProxyURI(URI.createURI("unresolved:/Subsystem.Missing"));
            child.getSubsystems().add(missing);

            var installed = installExtension(fixture, extension);
            var context = installed.context();
            String text = MetadataDetailsRead.readAll(fixture.name(), List.of("Subsystem.Root"), context);
            verify(installed.model()).executeReadonlyTask(any());
            assertTrue(text, text.contains("**Adopted copies:** Read this object separately in Extra."));
            assertTrue(text, text.contains("**Extension coverage incomplete:** extension 'Extra': "
                + "unresolved object in the Subsystem collection."));
        }
    }

    private static CommonModule serverModule(String name, String synonym)
    {
        var module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setName(name);
        module.setUuid(UUID.randomUUID());
        module.getSynonym().put("en", synonym);
        module.setServer(true);
        return module;
    }

    private static JsonObject hostCases() throws Exception
    {
        var path = SourceTree.root().resolve("tests/e2e/resources/stdio-read-windowed.json");
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject().getAsJsonObject("cases");
    }

    @Test
    public void commonModuleCardsMatchBothStdioHostsExactly() throws Exception
    {
        var cases = hostCases();
        try (var fixture = new HeadlessReadFixture())
        {
            var calc = serverModule("Calc", "Calc");
            fixture.config.getCommonModules().add(calc);
            fixture.config.getCommonModules().add(serverModule("Вычисление", "Calculation"));
            var extension = MdClassFactory.eINSTANCE.createConfiguration();
            var copy = MdClassFactory.eINSTANCE.createCommonModule();
            copy.setName("Calc");
            copy.setObjectBelonging(ObjectBelonging.ADOPTED);
            copy.setExtendedConfigurationObject(calc.getUuid());
            extension.getCommonModules().add(copy);
            var context = installExtension(fixture, extension, "TestConfiguration.tests").context();
            for (String type : List.of("CommonModule", "ОбщийМодуль"))
            {
                for (String name : List.of("Calc", "Вычисление"))
                {
                    String label = "details-" + type + "-" + name;
                    var contract = cases.getAsJsonObject(label);
                    var args = contract.getAsJsonObject("arguments");
                    assertEquals(label, "get_metadata_details", contract.get("tool").getAsString());
                    assertEquals(label, "en", args.get("language").getAsString());
                    String fqn = args.getAsJsonArray("objectFqns").get(0).getAsString();
                    assertEquals(label, type + "." + name, fqn);
                    String text = MetadataDetailsRead.readAll(args.get("projectName").getAsString(),
                        List.of(fqn), context);
                    assertEquals(label, contract.getAsJsonObject("response").get("text").getAsString(), text);
                }
            }
        }
    }

    @Test
    public void catalogReferenceRowsMatchTheStdioHostContracts() throws Exception
    {
        var cases = hostCases();
        try (var fixture = new HeadlessReadFixture())
        {
            var catalog = MdClassFactory.eINSTANCE.createCatalog();
            catalog.setName("Catalog");
            fixture.config.getCatalogs().add(catalog);
            var form = MdClassFactory.eINSTANCE.createCatalogForm();
            form.setName("ItemForm");
            catalog.getForms().add(form);
            catalog.setDefaultObjectForm(form);
            for (boolean full : List.of(true, false))
            {
                String label = full ? "details-full" : "details-assignable";
                var context = new MetadataDetailsRead.RenderContext(fixture.project(),
                    MetadataScope.ofConfiguration(fixture.config), fixture.model, "en", full, !full, false, 0);
                String text = MetadataDetailsRead.readAll("TestConfiguration", List.of("Catalog.Catalog"), context);
                String expected = cases.getAsJsonObject(label).getAsJsonObject("response").get("text").getAsString();
                var rows = catalogReferenceRows(text);
                assertEquals(text, 3, rows.size());
                assertEquals(label, catalogReferenceRows(expected), rows);
            }
        }
    }

    private static List<String> catalogReferenceRows(String text)
    {
        return text.lines().filter(line -> line.startsWith("| basedOn |") || line.startsWith("| owners |")
            || line.startsWith("| defaultObjectForm |")).toList();
    }
}
