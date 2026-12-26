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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.AdoptedReferenceTargetsTest;
import com.ditrix.edt.mcp.server.utils.HeadlessReadFixture;
import com.ditrix.edt.mcp.server.utils.MetadataScope;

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
            var project = mock(IProject.class);
            when(project.getName()).thenReturn("Extra");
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
            var context = new MetadataDetailsRead.RenderContext(fixture.project(), MetadataScope.ofConfiguration(base),
                fixture.model, "en", false, false, false, 0);
            context.dependencies = AdoptedReferenceTargetsTest.readySnapshot(project);
            var addresses = List.of("Catalog.Goods", "Справочник.Заказы", "CommonModule.Код");
            clearInvocations(copy);
            String result = MetadataDetailsRead.readAll(fixture.name(), addresses, context);
            verify(copy).getExtendedConfigurationObject();
            verify(manager).getModel(project);
            verify(model).executeReadonlyTask(any());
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
}
