/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneVerification;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems;
import com.ditrix.edt.mcp.server.tools.metadata.clone.ClonePreview;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneResources;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneValidation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;
import org.eclipse.core.resources.IFile;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.MetadataCloneFilesFixture;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneBinaryFixture;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDiskVerifier;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CloneMetadataObjectToolTest
{
    @Test
    public void previewReferenceScanSkipsLargeCommonPictureAndStillScansText() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        var picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Source");
        picture.setUuid(UUID.randomUUID());
        fixture.config.getCommonPictures().add(picture);
        when(fixture.fs.getFile(picture)).thenReturn(fixture.sourceFile);
        byte[] bytes = MetadataCloneBinaryFixture.largeBytes();
        IFile blob = MetadataCloneFilesFixture.file("Source/Picture.zip", true, "unused");
        when(blob.getContents(true)).thenAnswer(call -> MetadataCloneBinaryFixture.streamingOnly(bytes));
        for (String extension : List.of("gif", "bmp", "png", "jpg", "jpeg", "zip", "svg"))
        {
            IFile candidate = "zip".equals(extension) ? blob : mock(IFile.class);
            when(fixture.sourceFile.getParent().getFile(
                new org.eclipse.core.runtime.Path("Picture." + extension))).thenReturn(candidate);
        }
        MetadataClonePlan preview = MetadataClonePlan.capture(new MetadataClonePlan.Origin(fixture.project,
            fixture.model, fixture.config, picture, fixture.fs), "Copy", List.of(), false);
        assertEquals(MetadataCloneContent.BINARY, preview.files.get("Picture.zip").content());
        assertEquals(MetadataClonePlan.bytesHash(bytes), preview.files.get("Picture.zip").hash());
        assertThrows(UnsupportedOperationException.class, () -> preview.files.clear());
        // Inventory and revision recheck streamed it; the actual preview text scan must never open it.
        verify(blob, times(2)).getContents(true);
        assertTrue(ClonePreview.sourceTextReferences(fixture.project, preview).isEmpty());
        verify(blob, times(2)).getContents(true);
        verify(fixture.project, never()).getFile(preview.folder + "/Picture.zip");

        when(fixture.managerModule.exists()).thenReturn(true);
        when(fixture.managerModule.getContents(true)).thenAnswer(call ->
            new ByteArrayInputStream("// Catalog.Source".getBytes(StandardCharsets.UTF_8)));
        MetadataClonePlan textPreview = fixture.preview();
        when(fixture.project.getFile(textPreview.folder + "/ManagerModule.bsl")).thenReturn(fixture.managerModule);
        assertFalse(ClonePreview.sourceTextReferences(fixture.project, textPreview).isEmpty());
        when(fixture.managerModule.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(new byte[] {1}));
        assertThrows(IllegalStateException.class,
            () -> ClonePreview.sourceTextReferences(fixture.project, textPreview));
    }

    @Test
    public void largeBinaryResourceWithNoReferenceScanIsVerifiedWithoutDecoding() throws Exception
    {
        byte[] binary = new byte[8 * 1024 * 1024];
        binary[0] = 'P';
        binary[1] = 'K';
        IFile file = MetadataCloneFilesFixture.file("Copy/Picture.zip", true, "unused");
        when(file.getContents(true)).thenAnswer(call -> MetadataCloneBinaryFixture.streamingOnly(binary));
        IBmModel model = mock(IBmModel.class);
        when(model.executeReadonlyTask(any())).thenAnswer(call ->
            ((IBmTask<?>)call.getArgument(0)).execute(null, null));
        CloneVerification.Verification verification = new CloneVerification.Verification()
        {
            @Override public IBmModel model() { return model; }
            @Override public IFile file(String path) { return file; }
            @Override public MetadataRegistration.State registration(String path, String fqn)
            { throw new AssertionError("There are no clone registrations in this byte-verification fixture"); }
            @Override public String decode(byte[] bytes) { throw new AssertionError("Binary resource decoded"); }
        };
        for (boolean picture : List.of(false, true))
        {
            JsonObject resource = new JsonObject();
            resource.addProperty("file", picture ? "Copy/Picture.bsl" : "Copy/Picture.zip");
            if (picture) MetadataCloneContent.BINARY.put(resource);
            resource.addProperty("modeled", false);
            resource.addProperty("copied", true);
            resource.addProperty("pictureContent", picture);
            resource.addProperty("sourceHash", MetadataClonePlan.bytesHash(binary));
            JsonArray resources = new JsonArray();
            resources.add(resource);
            JsonObject response = new JsonObject();
            response.add("resources", resources);
            assertNull(CloneVerification.verifyCommittedClone(response, Map.of(), null, null, null,
                reason -> { throw new AssertionError(reason); }, verification));
            assertTrue(resource.get("verified").getAsBoolean());
            // Binary formats also skip decoding when the caller does request references.
            assertNull(CloneVerification.verifyCommittedClone(response, Map.of(), null, null, new JsonArray(),
                reason -> { throw new AssertionError(reason); }, verification));
            resource.addProperty("expectedRoot", true);
            String refusal = CloneVerification.verifyCommittedClone(response, Map.of(), null, null,
                new JsonArray(), reason -> reason, verification);
            assertTrue(refusal, refusal.contains("root was planned as binary"));
            resource.remove("expectedRoot");
        }
    }

    @Test
    public void textDecodingIsLimitedToConsumedCopiedTextAndRlsBranches() throws Exception
    {
        JsonObject resource = JsonParser.parseString(
            "{\"file\":\"Module.bsl\",\"copied\":true}").getAsJsonObject();
        byte[] bytes = "// Catalog.Source".getBytes(StandardCharsets.UTF_8);
        java.util.concurrent.atomic.AtomicInteger decodes = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Function<byte[], String> decode = content -> {
            decodes.incrementAndGet();
            return new String(content, StandardCharsets.UTF_8);
        };
        JsonArray references = new JsonArray();
        CloneVerification.scanResourceReferences(resource, bytes, "Catalog.Source", null, decode);
        assertEquals(0, decodes.get());
        resource.addProperty("pictureContent", true);
        CloneVerification.scanResourceReferences(resource, bytes, "Catalog.Source", references, decode);
        assertEquals(0, decodes.get());
        resource.remove("pictureContent");
        resource.addProperty("expectedRoot", true);
        CloneVerification.scanResourceReferences(resource, bytes, "Catalog.Source", references, decode);
        assertEquals(0, decodes.get());
        resource.remove("expectedRoot");
        resource.addProperty("copied", false);
        CloneVerification.scanResourceReferences(resource, bytes, "Catalog.Source", references, decode);
        assertEquals(0, decodes.get());
        resource.addProperty("copied", true);
        CloneVerification.scanResourceReferences(resource, bytes, "Catalog.Source", references, decode);
        assertEquals(1, decodes.get());
        assertFalse(references.isEmpty());
        resource.addProperty("copied", false);
        resource.addProperty("file", "Role.rights");
        resource.addProperty("rlsObject", "Catalog.Copy");
        byte[] rights = "<Rights><object><name>Catalog.Copy</name></object></Rights>".getBytes(StandardCharsets.UTF_8);
        CloneVerification.scanResourceReferences(resource, rights, "Catalog.Source", references, decode);
        assertEquals(2, decodes.get());
        assertFalse(resource.has("rlsObject"));
    }

    @Test
    public void confirmManifestAcceptsMetadataOnlySource() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        MetadataClonePlan preview = fixture.preview();
        assertEquals(preview.hash(), fixture.preview().hash());
        JsonArray manifest = CloneResources.resourceManifest(preview, fixture.source, fixture.clone, fixture.fs);
        assertEquals(1, manifest.size());
        JsonObject root = manifest.get(0).getAsJsonObject();
        assertEquals("src/Catalogs/Copy/Copy.mdo", root.get("file").getAsString());
        assertTrue(root.get("modeled").getAsBoolean());
        assertEquals(fixture.clone.getUuid().toString(), root.get("uuid").getAsString());
    }

    @Test
    public void previewAndManifestKeepThePlannedBinaryPolicyWithATextExtension() throws Exception
    {
        var fixture = new MetadataCloneFilesFixture();
        when(fixture.managerModule.exists()).thenReturn(true);
        var preview = fixture.preview();
        var files = new java.util.TreeMap<>(preview.files);
        files.put("ManagerModule.bsl", new MetadataClonePlan.Resource(
            files.get("ManagerModule.bsl").hash(), MetadataCloneContent.BINARY));
        var opaque = MetadataCloneFilesFixture.withFiles(preview, files);
        assertTrue(ClonePreview.sourceTextReferences(fixture.project, opaque).isEmpty());
        verify(fixture.project, never()).getFile(preview.folder + "/ManagerModule.bsl");
        var resources = CloneResources.resourceManifest(opaque, fixture.source, fixture.clone, fixture.fs);
        assertEquals(2, resources.size());
        for (var element : resources)
        {
            var resource = element.getAsJsonObject();
            assertEquals(resource.get("file").getAsString().endsWith(".bsl")
                ? MetadataCloneContent.BINARY : MetadataCloneContent.TEXT, MetadataCloneContent.of(resource));
        }
    }

    @Test
    public void confirmManifestRequiresEveryPresentModule() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        when(fixture.objectModule.exists()).thenReturn(true);
        when(fixture.managerModule.exists()).thenReturn(true);
        MetadataClonePlan preview = fixture.preview();
        when(fixture.copiedObjectModule.exists()).thenReturn(true);
        when(fixture.copiedManagerModule.exists()).thenReturn(true);
        JsonArray manifest = CloneResources.resourceManifest(preview, fixture.source, fixture.clone, fixture.fs);
        assertEquals(3, manifest.size());
        assertTrue(manifest.toString().contains("src/Catalogs/Copy/ObjectModule.bsl"));
        assertTrue(manifest.toString().contains("src/Catalogs/Copy/ManagerModule.bsl"));
        when(fixture.copiedManagerModule.exists()).thenReturn(false);
        JsonArray pending = CloneResources.resourceManifest(preview, fixture.source, fixture.clone, fixture.fs);
        assertEquals("Destination paths must be planned even while files await export", 3, pending.size());
        try
        {
            MetadataCloneDiskVerifier.verifyCopiedFile(fixture.copiedManagerModule,
                preview.files.get("ManagerModule.bsl").hash());
            fail("A file still missing after export must not pass verification");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage().contains("after export"));
            assertTrue(expected.getMessage().contains("ManagerModule.bsl"));
        }
    }

    @Test
    public void pendingExternalFormIsPlannedBeforeExportAndVerifiedAfterwards() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        var sourceForm = com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createCatalogForm();
        sourceForm.setName("ItemForm");
        fixture.source.getForms().add(sourceForm);
        var content = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        content.setMdForm(sourceForm);
        sourceForm.setForm(content);
        content.getAttributes().add(com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createFormAttribute());
        var sourceFile = MetadataCloneFilesFixture.file("Source/Forms/ItemForm/Form.form", true, "<Form/>");
        when(fixture.fs.getFile(content)).thenReturn(sourceFile);
        when(fixture.fs.getFile(sourceForm,
            com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.BASIC_FORM__FORM)).thenReturn(sourceFile);
        MetadataClonePlan preview = fixture.preview();

        var holder = com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createCatalog();
        var copiedForm = com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createCatalogForm();
        copiedForm.setName("ItemForm");
        holder.getForms().add(copiedForm);
        when(fixture.clone.eGet(com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.CATALOG__FORMS))
            .thenReturn(holder.getForms());
        var copiedContent = mock(com._1c.g5.v8.dt.form.model.Form.class,
            withSettings().extraInterfaces(com._1c.g5.v8.bm.core.IBmObject.class));
        copiedForm.setForm(copiedContent);
        when(copiedContent.eClass()).thenReturn(com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM);
        when(copiedContent.eIsSet(any(org.eclipse.emf.ecore.EStructuralFeature.class))).thenReturn(true);
        var top = (com._1c.g5.v8.bm.core.IBmObject)copiedContent;
        when(top.bmIsTop()).thenReturn(true);
        when(top.bmGetFqn()).thenReturn("Catalog.Copy.Form.ItemForm.Form");
        var destination = MetadataCloneFilesFixture.file("Copy/Forms/ItemForm/Form.form", false, "<Form/>");
        when(fixture.fs.getFile(copiedContent)).thenReturn(destination);
        when(fixture.fs.getFile(copiedForm,
            com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.BASIC_FORM__FORM)).thenReturn(destination);

        JsonArray manifest = CloneResources.resourceManifest(preview, fixture.source, fixture.clone, fixture.fs);
        JsonObject form = java.util.stream.StreamSupport.stream(manifest.spliterator(), false)
            .map(value -> value.getAsJsonObject()).filter(row -> row.get("file").getAsString().endsWith("Form.form"))
            .findFirst().orElseThrow();
        assertTrue(form.get("modeled").getAsBoolean());
        assertEquals("Catalog.Copy.Form.ItemForm.Form", form.get("modelFqn").getAsString());
        verify(destination, never()).getContents(true);
        try
        {
            MetadataCloneDiskVerifier.verifyCopiedFile(destination, null);
            fail("The export barrier cannot excuse a missing form file");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage().contains("after export"));
            assertFalse(expected.getMessage().contains("source"));
        }
        when(destination.exists()).thenReturn(true);
        assertArrayEquals("<Form/>".getBytes(java.nio.charset.StandardCharsets.UTF_8),
            MetadataCloneDiskVerifier.verifyCopiedFile(destination, null));
    }

    @Test
    public void partialApplyUsesCloneRecoveryWordingWithoutDoublePeriod()
    {
        String response = CloneProblems.partial("Catalog.Copy", "Missing clone file 'Form.form' after export.");
        assertTrue(response.contains("Clone apply"));
        assertTrue(response.contains("Catalog.Copy"));
        assertTrue(response.contains("resync_to_disk"));
        assertFalse(response.contains(".."));
        assertFalse(response.contains("previewing again"));
        assertFalse(response.contains("refresh the source"));
    }

    @Test
    public void declaresPreviewProtocolAndNestedTransferSchema()
    {
        CloneMetadataObjectTool tool = new CloneMetadataObjectTool();
        assertEquals("clone_metadata_object", tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().contains("without confirm"));
        assertTrue(tool.getDescription().contains("get_tool_guide('clone_metadata_object')"));
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        assertEquals(2, schema.getAsJsonArray("required").size());
        assertEquals(7, schema.getAsJsonObject("properties").size());
        assertEquals("string", schema.getAsJsonObject("properties").getAsJsonObject("targetProjectName")
            .get("type").getAsString());
        JsonObject item = schema.getAsJsonObject("properties").getAsJsonObject("transfer").getAsJsonObject("items");
        assertEquals(2, item.getAsJsonArray("required").size());
        assertFalse(item.get("additionalProperties").getAsBoolean());
        assertTrue(tool.getOutputSchema().contains("codeReferences"));
        assertTrue(tool.getOutputSchema().contains("writtenProjects"));
    }

    @Test
    public void missingArgumentsRefusedWithoutWorkbench()
    {
        String result = new CloneMetadataObjectTool().execute(Map.of());
        assertTrue(ToolResult.isErrorPayload(result));
        assertTrue(result.contains("projectName"));
    }

    @Test
    public void confirmRequiresHashBeforeProjectAccess()
    {
        String result = new CloneMetadataObjectTool().execute(Map.of("projectName", "NoProject",
            "fqn", "Catalog.Source", "confirm", "true"));
        assertTrue(ToolResult.isErrorPayload(result));
        assertTrue(result.contains("expectedHash"));
        assertTrue(result.contains("without confirm"));
    }

    @Test
    public void rejectsUnsupportedSourceBeforeWorkbench()
    {
        for (String fqn : new String[] {"AccumulationRegister.Source", "Configuration", "Catalog.Source.Attribute.X"})
        {
            String result = new CloneMetadataObjectTool().execute(Map.of("projectName", "NoProject", "fqn", fqn));
            assertTrue(result, ToolResult.isErrorPayload(result));
            assertTrue(result, result.contains("Catalog.Name"));
            assertFalse(result, result.contains("clone_metadata_set"));
        }
        // "Документ.Заказ.Макет.Печать": an owned template, Russian tokens.
        for (String fqn : new String[] {"Report.R.Template.T",
            "\u0414\u043e\u043a\u0443\u043c\u0435\u043d\u0442.Order.\u041c\u0430\u043a\u0435\u0442.Print"})
        {
            String result = new CloneMetadataObjectTool().execute(Map.of("projectName", "NoProject", "fqn", fqn));
            assertTrue(result, ToolResult.isErrorPayload(result));
            assertTrue(result, result.contains("An owned template is cloned into another project with "
                + "clone_metadata_set"));
        }
    }

    @Test
    public void duplicateIdentityIsNotSuccessful()
    {
        MdObject source = mock(MdObject.class);
        MdObject clone = mock(MdObject.class);
        UUID uuid = UUID.randomUUID();
        when(source.getUuid()).thenReturn(uuid);
        when(clone.getUuid()).thenReturn(uuid);
        try
        {
            CloneValidation.validateClone(source, clone, null);
            fail("A shared UUID must fail the postcondition");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage().contains("new identity"));
        }
    }

    @Test
    public void exchangePlanRequiresAFreshThisNode()
    {
        var source = MdClassFactory.eINSTANCE.createExchangePlan();
        source.setUuid(UUID.randomUUID());
        source.setThisNode(UUID.randomUUID());
        var clone = MdClassFactory.eINSTANCE.createExchangePlan();
        clone.setUuid(UUID.randomUUID());
        clone.setName("Copy");
        for (UUID invalid : new UUID[] {null, source.getThisNode()})
        {
            clone.setThisNode(invalid);
            var error = assertThrows(IllegalStateException.class,
                () -> CloneValidation.validateClone(source, clone, "Copy"));
            assertTrue(error.getMessage(), error.getMessage().contains("has no fresh thisNode UUID"));
        }
        clone.setThisNode(UUID.randomUUID());
        CloneValidation.validateClone(source, clone, "Copy");
    }

    @Test
    public void autoNameCannotLeakFromNamedClone()
    {
        MdObject source = mock(MdObject.class);
        MdObject clone = mock(MdObject.class);
        when(source.getUuid()).thenReturn(UUID.randomUUID());
        when(clone.getUuid()).thenReturn(UUID.randomUUID());
        when(clone.getName()).thenReturn("Source1");
        try
        {
            CloneValidation.validateClone(source, clone, "Requested");
            fail("An auto-name must fail the named-copy postcondition");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage().contains("requested name"));
        }
    }
}
