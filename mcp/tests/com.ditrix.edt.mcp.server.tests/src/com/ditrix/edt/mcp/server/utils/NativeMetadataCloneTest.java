/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.md.copy.ModelObjectCopier.CopyContext;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.google.inject.Injector;

public class NativeMetadataCloneTest
{
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void observesEveryNativeTopAttachmentIncludingSeparateForms()
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        var generator = mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);
        when(services.getInstance(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class)).thenReturn(generator);
        when(generator.generateStandaloneObjectFqn(any(), any())).thenReturn("Catalog.Copy");
        IBmTransaction tx = mock(IBmTransaction.class);
        NativeMetadataClone copier = new NativeMetadataClone(services, tx, mock(IBmModel.class), null,
            MdClassFactory.eINSTANCE.createCatalog(), "Copy");
        var root = mock(com._1c.g5.v8.bm.core.IBmObject.class, withSettings().extraInterfaces(MdObject.class));
        when(root.eClass()).thenReturn(MdClassPackage.Literals.CATALOG);
        when(root.bmIsTop()).thenReturn(true);
        when(root.bmGetFqn()).thenReturn("Catalog.Copy");
        when(((MdObject)root).getName()).thenReturn("Copy");
        copier.attachModelObject(root, true);
        for (String name : java.util.List.of("ItemForm", "ListForm"))
        {
            var owner = MdClassFactory.eINSTANCE.createCatalogForm();
            owner.setName(name);
            var form = mock(com._1c.g5.v8.bm.core.IBmObject.class);
            String fqn = "Catalog.Copy.Form." + name + ".Form";
            when(form.bmIsTop()).thenReturn(true);
            when(form.bmGetFqn()).thenReturn(fqn);
            when(generator.generateExternalPropertyFqn(owner, MdClassPackage.Literals.BASIC_FORM__FORM)).thenReturn(fqn);
            copier.attachExternalProperty(form, owner, MdClassPackage.Literals.BASIC_FORM__FORM);
            verify(tx).attachTopObject(form, fqn);
        }
        var indexes = mock(com._1c.g5.v8.bm.core.IBmObject.class);
        when(indexes.bmIsTop()).thenReturn(true);
        when(indexes.bmGetFqn()).thenReturn("Catalog.Copy.AdditionalIndexes");
        var owner = MdClassFactory.eINSTANCE.createCatalog();
        var reference = (org.eclipse.emf.ecore.EReference)owner.eClass().getEStructuralFeature("additionalIndexes");
        when(generator.generateExternalPropertyFqn(owner, reference)).thenReturn("Catalog.Copy.AdditionalIndexes");
        copier.attachExternalProperty(indexes, owner, reference);
        assertEquals(java.util.Set.of("Catalog.Copy", "Catalog.Copy.Form.ItemForm.Form",
            "Catalog.Copy.Form.ListForm.Form", "Catalog.Copy.AdditionalIndexes"), copier.attachedTopFqns());
        verify(tx).attachTopObject(root, "Catalog.Copy");
        verify(tx).attachTopObject(indexes, "Catalog.Copy.AdditionalIndexes");
        var contained = mock(com._1c.g5.v8.bm.core.IBmObject.class);
        when(contained.bmIsTop()).thenReturn(true);
        copier.attachModelObject(contained, false);
        verify(contained, never()).bmGetFqn();
        assertEquals("Unattached containment must not be added to the export roots", 4, copier.attachedTopFqns().size());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void exchangePlanCopyPreservesTheInitializedThisNode()
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        var source = MdClassFactory.eINSTANCE.createExchangePlan();
        UUID sourceNode = UUID.randomUUID();
        source.setThisNode(sourceNode);
        var target = MdClassFactory.eINSTANCE.createExchangePlan();
        UUID initializedNode = UUID.randomUUID();
        target.setThisNode(initializedNode);
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        var copier = new NativeMetadataClone(services, mock(IBmTransaction.class), mock(IBmModel.class),
            config, source, "Copy");
        var thisNode = MdClassPackage.Literals.EXCHANGE_PLAN__THIS_NODE;
        copier.copyAttribute(source, thisNode, target, thisNode, config,
            MdClassPackage.Literals.CONFIGURATION__EXCHANGE_PLANS, new CopyContext());
        assertEquals(initializedNode, target.getThisNode());
        assertEquals(sourceNode, source.getThisNode());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void rootNameIsChosenBeforeAttachmentForEverySupportedType()
    {
        for (String type : MetadataClonePlan.SUPPORTED)
        {
            MdObject source = (MdObject)MdClassFactory.eINSTANCE.create(
                (org.eclipse.emf.ecore.EClass)MdClassPackage.eINSTANCE.getEClassifier(type));
            MdObject target = (MdObject)MdClassFactory.eINSTANCE.create(source.eClass());
            Injector services = mock(Injector.class);
            when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
            NativeMetadataClone copier = new NativeMetadataClone(services, mock(IBmTransaction.class),
                mock(IBmModel.class), null, source, "Requested");
            assertEquals(type, "Requested", copier.generateMdCopyName(source, target,
                MdClassFactory.eINSTANCE.createConfiguration(), null, new CopyContext()));
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static NativeMetadataClone setCopier(MdObject source, String newName, PrefixRename rename)
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        return new NativeMetadataClone(services, mock(IBmTransaction.class), mock(IBmModel.class), null, source,
            newName, rename);
    }

    /** #1057 part 2: EDT names every nested MdObject through generateMdCopyName, so a member follows the rename. */
    @Test
    public void aMemberNameFollowsThePrefixSwapBeforeAttachment()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("set_Root");
        var copier = setCopier(source, "tests_Root", new PrefixRename("set_", "tests_"));
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        assertEquals("The root keeps the requested name", "tests_Root", copier.generateMdCopyName(source,
            MdClassFactory.eINSTANCE.createCatalog(), config, null, new CopyContext()));
        for (String type : List.of("CatalogAttribute", "CatalogForm", "CatalogTabularSection", "CatalogCommand"))
        {
            MdObject member = (MdObject)MdClassFactory.eINSTANCE.create(
                (org.eclipse.emf.ecore.EClass)MdClassPackage.eINSTANCE.getEClassifier(type));
            member.setName("set_Part");
            MdObject target = (MdObject)MdClassFactory.eINSTANCE.create(member.eClass());
            CopyContext context = new CopyContext();
            assertEquals(type, "tests_Part", copier.generateMdCopyName(member, target, source, null, context));
        }
    }

    @Test
    public void stringAttributesFollowThePrefixSwapButNamesAndMapEntriesDoNot()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        var copier = setCopier(source, "Copy", new PrefixRename("set_", "tests_"));
        EAttribute comment = MdClassPackage.Literals.MD_OBJECT__COMMENT;
        assertTrue(NativeMetadataClone.renamesStrings(comment));
        assertFalse("The name has its own hook", NativeMetadataClone.renamesStrings(MdClassPackage.Literals.MD_OBJECT__NAME));
        assertFalse("A synonym or title is a map entry",
            NativeMetadataClone.renamesStrings(EcorePackage.Literals.ESTRING_TO_STRING_MAP_ENTRY__VALUE));
        assertFalse("Not a string", NativeMetadataClone.renamesStrings(MdClassPackage.Literals.MD_OBJECT__UUID));

        EStructuralFeature.Setting setting = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, comment, "call set_Method() and set_Other", setting);
        verify(setting).set("call tests_Method() and tests_Other");

        EStructuralFeature.Setting entry = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, EcorePackage.Literals.ESTRING_TO_STRING_MAP_ENTRY__VALUE, "set_Label", entry);
        verify(entry).set("set_Label");

        EStructuralFeature.Setting list = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, comment, List.of("set_A", "b"), list);
        verify(list).set(List.of("tests_A", "b"));
    }

    @Test
    public void withoutARenameEveryValueIsCopiedAsIs()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        var copier = setCopier(source, "Copy", PrefixRename.NONE);
        EStructuralFeature.Setting setting = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, MdClassPackage.Literals.MD_OBJECT__COMMENT, "set_Method", setting);
        verify(setting).set("set_Method");
        assertTrue(copier.rewrittenHashes().isEmpty());
        assertTrue(copier.writtenFiles().isEmpty());
    }

    @Test
    public void aBslFileIsRewrittenWithItsBomAndItsHashIsRecorded() throws Exception
    {
        byte[] bom = {(byte)0xEF, (byte)0xBB, (byte)0xBF};
        byte[] body = "// set_Note\r\nset_Module.Run();\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] original = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, original, 0, bom.length);
        System.arraycopy(body, 0, original, bom.length, body.length);
        IFile source = mock(IFile.class);
        when(source.exists()).thenReturn(true);
        when(source.getProjectRelativePath()).thenReturn(new Path("Module.bsl"));
        when(source.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(original));
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(false);
        when(target.getFileExtension()).thenReturn("bsl");
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_Module/Module.bsl"));
        IFolder parent = mock(IFolder.class);
        when(parent.exists()).thenReturn(true);
        when(target.getParent()).thenReturn(parent);

        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_Module",
            new PrefixRename("set_", "tests_"));
        copier.copyResource(source, target);

        ArgumentCaptor<InputStream> written = ArgumentCaptor.forClass(InputStream.class);
        verify(target).create(written.capture(), eq(true), any());
        byte[] result = written.getValue().readAllBytes();
        assertArrayEquals(bom, java.util.Arrays.copyOf(result, 3));
        assertEquals("// tests_Note\r\ntests_Module.Run();\r\n",
            new String(result, 3, result.length - 3, StandardCharsets.UTF_8));
        String path = "src/CommonModules/tests_Module/Module.bsl";
        assertEquals(java.util.Map.of(path, MetadataClonePlan.bytesHash(result)), copier.rewrittenHashes());
        assertEquals(List.of(path), copier.writtenFiles());
    }

    @Test
    public void aBslFileThatIsNotUtf8StopsTheCloneInsteadOfBeingLogged() throws Exception
    {
        IFile source = mock(IFile.class);
        when(source.exists()).thenReturn(true);
        when(source.getProjectRelativePath()).thenReturn(new Path("Module.bsl"));
        when(source.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(new byte[] {'a', (byte)0xFF}));
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(false);
        when(target.getFileExtension()).thenReturn("bsl");
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_M/Module.bsl"));
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M",
            new PrefixRename("set_", "tests_"));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> copier.copyResource(source, target));
        assertTrue(failure.getMessage(), failure.getMessage().contains("Module.bsl"));
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());
        assertTrue(copier.rewrittenHashes().isEmpty());
    }

    @Test
    public void anExistingTargetStillRefusesTheCloneWithARename()
    {
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(true);
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_M/Module.bsl"));
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M",
            new PrefixRename("set_", "tests_"));
        assertThrows(IllegalStateException.class, () -> copier.copyResource(mock(IFile.class), target));
        assertTrue(copier.writtenFiles().isEmpty());
    }

    /** Review 1 point 2: one CopyContext serves every owner of a copy, and its registry is scoped by EClass. */
    @Test
    public void everyMemberGetsItsPlannedNameSoTheSharedRegistryNeverAddsASuffix()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Old_Root");
        var copier = setCopier(source, "New_Root", new PrefixRename("Old_", "New_"));
        CopyContext shared = new CopyContext();
        var firstSection = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        var secondSection = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        String[][] pairs = {{"Old_Amount", "New_Amount"}, {"New_Amount", "New_Amount"}, {"Plain", "Plain"},
            {"Old_Amount", "New_Amount"}};
        for (String[] pair : pairs)
        {
            var member = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
            member.setName(pair[0]);
            var target = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
            var owner = pair == pairs[1] ? secondSection : firstSection;
            assertEquals(pair[0], pair[1], copier.generateMdCopyName(member, target, owner, null, shared));
        }
    }

    @Test
    public void synonymsOfTheSourceReplaceWhatTheNativeCopyDerivedFromTheNewName()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Old_Items");
        source.getSynonym().put("ru", "Old Items");
        source.getSynonym().put("en", "Old_Items");
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Old_Value");
        attribute.getSynonym().put("ru", "Old Value");
        source.getAttributes().add(attribute);
        var copy = MdClassFactory.eINSTANCE.createCatalog();
        copy.setName("New_Items");
        copy.getSynonym().put("ru", "New Items");
        copy.getSynonym().put("de", "extra");
        var copiedAttribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        copiedAttribute.setName("New_Value");
        copiedAttribute.getSynonym().put("ru", "New Value");
        copy.getAttributes().add(copiedAttribute);

        assertEquals(2, NativeMetadataClone.restoreSynonyms(source, copy));
        assertEquals(new java.util.LinkedHashMap<>(source.getSynonym().map()),
            new java.util.LinkedHashMap<>(copy.getSynonym().map()));
        assertEquals(new java.util.LinkedHashMap<>(attribute.getSynonym().map()),
            new java.util.LinkedHashMap<>(copiedAttribute.getSynonym().map()));
        assertEquals("A second run has nothing to restore", 0, NativeMetadataClone.restoreSynonyms(source, copy));
    }

    private static IFile bslSource(byte[] bytes, String path) throws Exception
    {
        IFile source = mock(IFile.class);
        when(source.exists()).thenReturn(true);
        when(source.getProjectRelativePath()).thenReturn(new Path(path));
        when(source.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(bytes));
        return source;
    }

    private static IFile bslTarget()
    {
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(false);
        when(target.getFileExtension()).thenReturn("bsl");
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_M/Module.bsl"));
        IFolder parent = mock(IFolder.class);
        when(parent.exists()).thenReturn(true);
        when(target.getParent()).thenReturn(parent);
        return target;
    }

    @Test
    public void aPictureMarkedAsBinaryIsNeverReadOrRewrittenEvenWithABslExtension() throws Exception
    {
        IFile source = bslSource(new byte[] {(byte)0xff}, "src/Picture.bsl");
        when(source.getContents(true)).thenThrow(new AssertionError("Binary picture read for BSL rewrite"));
        IFile target = bslTarget();
        var resource = new MetadataClonePlan.Resource("raw hash", MetadataCloneContent.BINARY);
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M",
            new PrefixRename("set_", "tests_")).withFilePlans(java.util.Map.of("src/Picture.bsl",
                new NativeMetadataClone.FilePlan(resource, resource.hash())));
        copier.copyResource(source, target);
        verify(source, never()).getContents(true);
        verify(source).copy(target.getFullPath(), true, null);
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());
        assertTrue(copier.rewrittenHashes().isEmpty());
    }

    /** Review 1 point 7: the copier writes what the preview approved and records the approved hash. */
    @Test
    public void aModuleThatChangedAfterThePreviewIsNotWritten() throws Exception
    {
        PrefixRename rename = new PrefixRename("set_", "tests_");
        byte[] previewed = "set_A();".getBytes(StandardCharsets.UTF_8);
        byte[] changed = "set_B();".getBytes(StandardCharsets.UTF_8);
        String key = "src/CommonModules/set_M/Module.bsl";
        var plan = java.util.Map.of(key, new NativeMetadataClone.FilePlan(
            new MetadataClonePlan.Resource(MetadataClonePlan.bytesHash(previewed), MetadataCloneContent.TEXT),
            MetadataClonePlan.bytesHash(rename.rewriteUtf8(previewed))));
        IFile target = bslTarget();
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M", rename).withFilePlans(plan);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> copier.copyResource(bslSource(changed, key), target));
        assertTrue(failure.getMessage(), failure.getMessage().contains("changed after the preview"));
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());
        assertTrue(copier.rewrittenHashes().isEmpty());

        var unplanned = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M", rename)
            .withFilePlans(java.util.Map.of());
        assertThrows(IllegalStateException.class, () -> unplanned.copyResource(bslSource(previewed, key), target));
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());

        var approved = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M", rename).withFilePlans(plan);
        approved.copyResource(bslSource(previewed, key), target);
        verify(target).create(any(InputStream.class), eq(true), any());
        assertEquals(plan.get(key).outputHash(),
            approved.rewrittenHashes().get("src/CommonModules/tests_M/Module.bsl"));
    }
}
