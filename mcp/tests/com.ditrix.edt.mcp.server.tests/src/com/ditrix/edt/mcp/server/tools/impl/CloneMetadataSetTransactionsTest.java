// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.AdditionalAnswers.delegatesTo;

import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetCapture;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetProjects;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataCloneFilesFixture;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Roots can reload between preview and apply; only plain values may outlive a transaction. */
public class CloneMetadataSetTransactionsTest
{
    @Test
    public void previewChecksFinalFieldNamesEvenWithoutAPrefixMatch() throws Exception
    {
        var files = new MetadataCloneFilesFixture();
        files.config.setCompatibilityMode(CompatibilityMode.VERSION8_32);
        var section = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        section.setName("Rows");
        files.source.getTabularSections().add(section);
        var field = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
        field.setName("Ref");
        section.getAttributes().add(field);
        var destination = MdClassFactory.eINSTANCE.createConfiguration();
        destination.setScriptVariant(ScriptVariant.ENGLISH);
        destination.setCompatibilityMode(CompatibilityMode.VERSION8_32);
        // Real metadata objects are not BM-attached in this local fixture; the transaction supplies the roots.
        IBmObject sourceRoot = mock(IBmObject.class, withSettings().extraInterfaces(Configuration.class)
            .defaultAnswer(delegatesTo(files.config)));
        IBmObject targetRoot = mock(IBmObject.class, withSettings().extraInterfaces(Configuration.class)
            .defaultAnswer(delegatesTo(destination)));
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getObjectByUri(BmUriUtil.createTopBmObjectUri("source", "Configuration"))).thenReturn(sourceRoot);
        when(tx.getObjectByUri(BmUriUtil.createTopBmObjectUri("target", "Configuration"))).thenReturn(targetRoot);
        IProject target = mock(IProject.class);
        when(target.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(mock(IFolder.class));
        var setup = new CloneSetPlan.Setup(files.project, target, files.model, files.model,
            "source", "target", false, null, null, null, files.fs, null, null);
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenReturn(true);
        VendorSupportGuard.setServiceForTests(() -> support);
        try
        {
            for (ScriptVariant script : ScriptVariant.VALUES)
                for (String name : List.of("Ref", "Ссылка"))
                    for (PrefixRename rename : List.of(PrefixRename.NONE, new PrefixRename("Old_", "New_")))
                    {
                        destination.setScriptVariant(script);
                        field.setName(name);
                        var request = new CloneSetPlan.Request(List.of("Catalog.Source"), rename, false, null);
                        CloneSetCapture.preview(tx, setup, "Source", "Target", request);
                        destination.setCompatibilityMode(CompatibilityMode.VERSION8_33);
                        var failure = assertThrows(MetadataClonePlan.Refusal.class,
                            () -> CloneSetCapture.preview(tx, setup, "Source", "Target", request));
                        assertTrue(failure.getMessage(), failure.getMessage().contains(name));
                        destination.setCompatibilityMode(CompatibilityMode.VERSION8_32);
                    }
            destination.setCompatibilityMode(CompatibilityMode.VERSION8_33);
            field.setName("Ref");
            var renamed = new CloneSetPlan.Request(List.of("Catalog.Source"),
                new PrefixRename("Ref", "New_"), false, null);
            CloneSetCapture.preview(tx, setup, "Source", "Target", renamed);
            field.setName("Column");
            var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
            files.source.getAttributes().add(attribute);
            for (ScriptVariant script : ScriptVariant.VALUES)
            {
                destination.setScriptVariant(script);
                files.config.setScriptVariant(script == ScriptVariant.RUSSIAN ? ScriptVariant.ENGLISH
                    : ScriptVariant.RUSSIAN);
                for (PrefixRename rename : List.of(PrefixRename.NONE, new PrefixRename("Old_", "New_")))
                {
                    var request = new CloneSetPlan.Request(List.of("Catalog.Source"), rename, false, null);
                    attribute.setName("LinkB");
                    CloneSetCapture.preview(tx, setup, "Source", "Target", request);
                    for (String reserved : List.of("Ref", "Ссылка", "rEf", "сСыЛкА"))
                    {
                        attribute.setName(reserved);
                        var failure = assertThrows(MetadataClonePlan.Refusal.class,
                            () -> CloneSetCapture.preview(tx, setup, "Source", "Target", request));
                        assertTrue(failure.getMessage(), failure.getMessage().contains(reserved));
                    }
                }
            }
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    private static Configuration guarded(Configuration data, AtomicBoolean active)
    {
        return mock(Configuration.class, withSettings().extraInterfaces(IBmObject.class).defaultAnswer(call -> {
            assertTrue("Live root read outside the target transaction: " + call.getMethod(), active.get());
            return delegatesTo(data).answer(call);
        }));
    }

    @Test
    public void rootsAreResolvedTogetherAndPreviewSurvivesTheirInvalidation() throws Exception
    {
        var files = new MetadataCloneFilesFixture();
        var destination = MdClassFactory.eINSTANCE.createConfiguration();
        var base = MdClassFactory.eINSTANCE.createConfiguration();
        AtomicBoolean active = new AtomicBoolean();
        Map<URI, IBmObject> roots = Map.of(
            BmUriUtil.createTopBmObjectUri("source", "Configuration"), (IBmObject)guarded(files.config, active),
            BmUriUtil.createTopBmObjectUri("target", "Configuration"), (IBmObject)guarded(destination, active),
            BmUriUtil.createTopBmObjectUri("base", "Configuration"), (IBmObject)guarded(base, active));
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getObjectByUri(any())).thenAnswer(call -> {
            assertTrue(active.get());
            return roots.get(call.getArgument(0));
        });
        IBmModel model = mock(IBmModel.class);
        when(model.executeReadonlyTask(any())).thenAnswer(call -> {
            active.set(true);
            try { return ((IBmTask<?>)call.getArgument(0)).execute(tx, null); }
            finally { active.set(false); }
        });
        IProject target = mock(IProject.class);
        IFolder absent = mock(IFolder.class);
        when(target.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(absent);
        var setup = new CloneSetPlan.Setup(files.project, target, files.model, model, "source", "target",
            true, "Base", "base", null, files.fs, null, null);
        var request = new CloneSetPlan.Request(List.of("Catalog.Source"), PrefixRename.NONE, false, null);
        IModelEditingSupport support = mock(IModelEditingSupport.class);
        when(support.canEdit(any(), any())).thenReturn(true);
        VendorSupportGuard.setServiceForTests(() -> support);
        try
        {
            var preview = BmTransactions.read(model, "preview", (t, pm) ->
                CloneSetCapture.preview(t, setup, "Source", "Target", request));
            assertFalse(active.get());
            assertEquals(List.of("Catalog.Source"), preview.sourceFqns());
            assertTrue(preview.result(), preview.result().contains("Catalog.Source"));
            assertTrue(preview.applyWarning().contains("Target"));
            for (URI root : roots.keySet()) verify(tx).getObjectByUri(root);
            // A later model version is read afresh and changes the preview; the old preview stays detached.
            files.source.setUuid(UUID.randomUUID());
            var newer = BmTransactions.read(model, "recapture", (t, pm) ->
                CloneSetCapture.preview(t, setup, "Source", "Target", request));
            assertNotEquals(preview.fingerprint(), newer.fingerprint());
            assertNotEquals(preview.result(), newer.result());
            var collision = MdClassFactory.eINSTANCE.createCatalog();
            collision.setName("Source");
            base.getCatalogs().add(collision);
            assertThrows(MetadataClonePlan.Refusal.class, () -> BmTransactions.read(model, "recapture base",
                (t, pm) -> CloneSetCapture.preview(t, setup, "Source", "Target", request)));
            assertFalse(active.get());
            assertEquals(List.of("Catalog.Source"), preview.sourceFqns());
            assertThrows(UnsupportedOperationException.class, () -> preview.sourceFqns().add("Role.Unsafe"));
            // Pin the boundary's type contract as well as its behavior: no hidden EObject or resolver fields.
            for (var component : CloneSetPlan.Preview.class.getRecordComponents())
                assertTrue(component.toString(), component.getType() == String.class || component.getType() == List.class);
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    @Test
    public void projectClassificationUsesWorkspaceMetadataWithoutLoadingARoot()
    {
        IProject project = mock(IProject.class);
        when(project.exists()).thenReturn(true);
        when(project.isOpen()).thenReturn(true);
        assertNull(CloneSetProjects.projectError(project, "Target"));
        when(project.isOpen()).thenReturn(false);
        assertTrue(CloneSetProjects.projectError(project, "Target").contains("closed"));
        when(project.exists()).thenReturn(false);
        assertTrue(CloneSetProjects.projectError(project, "Target").contains("not found"));
    }
}
