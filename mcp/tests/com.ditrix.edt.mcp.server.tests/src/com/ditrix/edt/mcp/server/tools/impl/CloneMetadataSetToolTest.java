/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;

import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetRewrites;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetProblems;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetValidation;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneTemplateSet;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneVerification;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneProblems;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.Form;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneFilesFixture;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.PrefixRename;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class CloneMetadataSetToolTest
{
    private static Map<String, String> params(String... keyValues)
    {
        Map<String, String> result = new HashMap<>();
        result.put("projectName", "Source");
        result.put("targetProjectName", "Target");
        result.put("fqns", "[\"Catalog.Old_Items\",\"CommonModule.Old_Utils\"]");
        for (int i = 0; i < keyValues.length; i += 2)
        {
            result.put(keyValues[i], keyValues[i + 1]);
        }
        return result;
    }

    private static String refusal(Map<String, String> params)
    {
        String result = new CloneMetadataSetTool().execute(params);
        assertTrue(result, ToolResult.isErrorPayload(result));
        return result;
    }

    @Test
    public void rewritePreviewConsultsTheCapturedContentPolicyAndKeepsItForApply() throws Exception
    {
        var fixture = new MetadataCloneFilesFixture();
        org.mockito.Mockito.when(fixture.managerModule.exists()).thenReturn(true);
        org.mockito.Mockito.when(fixture.project.getFile("src/Catalogs/Source/ManagerModule.bsl"))
            .thenReturn(fixture.managerModule);
        var captured = new CloneSetPlan.Captured();
        var files = new java.util.LinkedHashMap<String, NativeMetadataClone.FilePlan>();
        var plan = fixture.preview();
        var rename = new PrefixRename("set_", "tests_");
        CloneSetRewrites.planFileRewrites(captured, plan, files, fixture.project, java.util.Set.of(), rename);
        assertEquals(MetadataCloneContent.TEXT,
            files.get("src/Catalogs/Source/ManagerModule.bsl").resource().content());
        assertEquals("No token still has an approved rewrite hash", 2, files.size());
        assertSame(plan.files.get("ManagerModule.bsl"),
            files.get("src/Catalogs/Source/ManagerModule.bsl").resource());
        org.mockito.Mockito.verify(fixture.project, org.mockito.Mockito.never())
            .getFile("src/Catalogs/Source/Source.mdo");
    }

    @Test
    public void binaryResourceWithAModuleExtensionIsNeverOpenedByRewritePreview() throws Exception
    {
        var fixture = new MetadataCloneFilesFixture();
        var captured = new CloneSetPlan.Captured();
        var files = new java.util.LinkedHashMap<String, NativeMetadataClone.FilePlan>();
        var binary = new MetadataClonePlan.Resource("binary hash", MetadataCloneContent.BINARY);
        var plan = MetadataCloneFilesFixture.withFiles(fixture.preview(), Map.of("Picture.bsl", binary));
        CloneSetRewrites.planFileRewrites(captured, plan, files, fixture.project, java.util.Set.of(),
            new PrefixRename("set_", "tests_"));
        org.mockito.Mockito.verify(fixture.project, org.mockito.Mockito.never()).getFile(plan.folder + "/Picture.bsl");
        assertSame(binary, files.get(plan.folder + "/Picture.bsl").resource());
        assertEquals(binary.hash(), files.get(plan.folder + "/Picture.bsl").outputHash());
        assertEquals(0, captured.moduleFiles());
        assertTrue(captured.moduleRewrites().isEmpty());
    }

    @Test
    public void declaresContract()
    {
        CloneMetadataSetTool tool = new CloneMetadataSetTool();
        assertEquals("clone_metadata_set", tool.getName());
        assertEquals(CloneMetadataSetTool.NAME, tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().contains("without confirm"));
        assertTrue(tool.getDescription().contains("get_tool_guide('clone_metadata_set')"));
        JsonObject schema = JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
        List<String> required = new ArrayList<>();
        schema.getAsJsonArray("required").forEach(element -> required.add(element.getAsString()));
        assertEquals(List.of("projectName", "targetProjectName", "fqns"), required);
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals(7, properties.size());
        assertEquals("array", properties.getAsJsonObject("fqns").get("type").getAsString());
        for (String name : List.of("fromPrefix", "toPrefix", "confirm", "expectedHash"))
        {
            assertTrue(name, properties.has(name));
        }
        String output = tool.getOutputSchema();
        for (String member : List.of("unmatchedPrefixedNames", "moduleRewrites", "renames", "addToSet",
            "missingReferences", "contentHash", "persisted"))
        {
            assertTrue(member, output.contains(member));
        }
    }

    @Test
    public void missingArgumentsRefusedWithoutWorkbench()
    {
        String result = new CloneMetadataSetTool().execute(Map.of());
        assertTrue(ToolResult.isErrorPayload(result));
        assertTrue(result.contains("projectName"));
        Map<String, String> noFqns = params();
        noFqns.remove("fqns");
        assertTrue(refusal(noFqns).contains("fqns"));
        Map<String, String> noTarget = params();
        noTarget.remove("targetProjectName");
        assertTrue(refusal(noTarget).contains("targetProjectName"));
    }

    @Test
    public void refusesSameProjectAndBlankTarget()
    {
        assertTrue(refusal(params("targetProjectName", "Source")).contains("clone_metadata_object"));
        assertTrue(refusal(params("targetProjectName", " ")).contains("targetProjectName"));
    }

    @Test
    public void refusesBadObjectLists()
    {
        assertTrue(refusal(params("fqns", "[]")).contains("fqns"));
        assertTrue(refusal(params("fqns", "[\"AccumulationRegister.X\"]")).contains("Catalog.Name"));
        assertTrue(refusal(params("fqns", "[\"Catalog.A\",\"Справочник.a\"]"))
            .contains("more than once"));
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i <= CloneMetadataSetTool.MAX_OBJECTS; i++)
        {
            many.append(i == 0 ? "" : ",").append("\"Catalog.C").append(i).append('"');
        }
        String result = refusal(params("fqns", many.append(']').toString()));
        assertTrue(result, result.contains(String.valueOf(CloneMetadataSetTool.MAX_OBJECTS)));
    }

    @Test
    public void refusesBadPrefixes()
    {
        assertTrue(refusal(params("fromPrefix", "Old_")).contains("together"));
        assertTrue(refusal(params("toPrefix", "New_")).contains("together"));
        assertTrue(refusal(params("fromPrefix", "Old_", "toPrefix", "OLD_")).contains("same"));
        assertTrue(refusal(params("fromPrefix", "Old_", "toPrefix", "1New")).contains("Invalid prefix"));
        assertTrue(refusal(params("fromPrefix", "", "toPrefix", "New_")).contains("Invalid prefix"));
        assertTrue(refusal(params("fromPrefix", "Old-", "toPrefix", "New_")).contains("Invalid prefix"));
    }

    @Test
    public void confirmRequiresHashBeforeProjectAccess()
    {
        String result = refusal(params("fromPrefix", "Old_", "toPrefix", "New_", "confirm", "true"));
        assertTrue(result.contains("expectedHash"));
    }

    @Test
    public void acceptsCyrillicPrefixesAndRussianTypeTokens()
    {
        assertNull(CloneSetValidation.requestError("Source", "Target",
            List.of("Справочник.Доп_Вид", "CommonModule.X"),
            new CloneSetValidation.RequestedPrefixes(true, "Доп_", true, "ИИ_"), false, null));
        assertNull(CloneSetValidation.requestError("Source", "Target", List.of("Catalog.A"),
            new CloneSetValidation.RequestedPrefixes(false, null, false, null), true, "abc"));
    }

    @Test
    public void ownedTemplatesAreAcceptedInEitherLanguageButOnlyAsTheWholeSetAndWithoutPrefixes()
    {
        assertTrue(CloneTemplateSet.address("Report.R.Template.T"));
        assertTrue(CloneTemplateSet.address("Обработка.Печать.Макет.ПФ_MXL_Счет"));
        assertTrue(CloneTemplateSet.address("Документ.Заказ.Template.Печать"));
        assertFalse(CloneTemplateSet.address("CommonTemplate.T"));
        assertFalse(CloneTemplateSet.address("Report.R.Form.T"));
        assertFalse(CloneTemplateSet.address("Report.R.Template."));
        assertFalse(CloneTemplateSet.address("Report.R.Template.T.Extra"));

        assertNull(CloneSetValidation.requestError("Source", "Target",
            List.of("DataProcessor.P.Template.T", "Обработка.Печать.Макет.ПФ"),
            new CloneSetValidation.RequestedPrefixes(false, null, false, null), false, null));
        String mixed = CloneSetValidation.requestError("Source", "Target",
            List.of("Catalog.A", "DataProcessor.P.Template.T"),
            new CloneSetValidation.RequestedPrefixes(false, null, false, null), false, null);
        assertTrue(mixed, mixed.contains("two calls"));
        String renamed = CloneSetValidation.requestError("Source", "Target", List.of("DataProcessor.P.Template.T"),
            new CloneSetValidation.RequestedPrefixes(true, "Old_", true, "New_"), false, null);
        assertTrue(renamed, renamed.contains("keeps its name"));
        assertTrue(refusal(params("fqns", "[\"Catalog.A.Attribute.T\"]")).contains("Catalog.Name"));
    }

    @Test
    public void partialSetNamesEveryObjectAndTheRecoveryFlag()
    {
        JsonObject committed = JsonParser.parseString(CloneProblems.partialSet(
            List.of("Catalog.New_A", "Role.New_B"), "export failed.", "warn", true).toJson()).getAsJsonObject();
        assertTrue(committed.get("mutationCommitted").getAsBoolean());
        assertFalse(committed.has("mutationOutcomeUnknown"));
        assertEquals(2, committed.getAsJsonArray("fqns").size());
        assertTrue(committed.get("error").getAsString().contains("resync_to_disk"));
        assertFalse(committed.get("error").getAsString().contains(".."));
        JsonObject unknown = JsonParser.parseString(CloneProblems.partialSet(
            List.of(), "boom", null, false).toJson()).getAsJsonObject();
        assertTrue(unknown.get("mutationOutcomeUnknown").getAsBoolean());
        assertTrue(unknown.get("error").getAsString().contains("Do not repeat confirm"));
    }

    private static final PrefixRename OLD_TO_NEW = new PrefixRename("Old_", "New_");

    private static com._1c.g5.v8.dt.form.model.FormAttribute attribute(String name)
    {
        var result = FormFactory.eINSTANCE.createFormAttribute();
        result.setName(name);
        return result;
    }

    private static com._1c.g5.v8.dt.form.model.FormField field(String name)
    {
        var result = FormFactory.eINSTANCE.createFormField();
        result.setName(name);
        return result;
    }

    private static MetadataClonePlan.Refusal refused(Form form)
    {
        return assertThrows(MetadataClonePlan.Refusal.class,
            () -> CloneSetRewrites.checkElementNames("CommonForm.Old_F", form, OLD_TO_NEW));
    }

    /** Review 1 point 3: renamed elements that are not metadata objects have their own uniqueness scopes. */
    @Test
    public void formAttributesThatBecomeOneNameAreRefusedCaseInsensitively()
    {
        Form form = FormFactory.eINSTANCE.createForm();
        form.getAttributes().add(attribute("Old_Value"));
        form.getAttributes().add(attribute("NEW_value"));
        assertTrue(refused(form).getMessage().contains("Old_Value"));
    }

    @Test
    public void formCommandsThatBecomeOneNameAreRefused()
    {
        Form form = FormFactory.eINSTANCE.createForm();
        var first = FormFactory.eINSTANCE.createFormCommand();
        first.setName("Old_Run");
        var second = FormFactory.eINSTANCE.createFormCommand();
        second.setName("New_Run");
        form.getFormCommands().add(first);
        form.getFormCommands().add(second);
        refused(form);
    }

    @Test
    public void itemsOfAFormShareOneScopeWhateverTheirNesting()
    {
        Form form = FormFactory.eINSTANCE.createForm();
        var group = FormFactory.eINSTANCE.createFormGroup();
        group.setName("Group");
        group.getItems().add(field("Old_Field"));
        form.getItems().add(group);
        form.getItems().add(field("New_Field"));
        assertTrue(refused(form).getMessage().contains("New_Field"));
    }

    @Test
    public void anAttributeAndAnItemMayShareARenamedNameAndUnrelatedNamesPass()
    {
        Form form = FormFactory.eINSTANCE.createForm();
        form.getAttributes().add(attribute("Old_Value"));
        form.getItems().add(field("New_Value"));
        form.getAttributes().add(attribute("Other"));
        CloneSetRewrites.checkElementNames("CommonForm.Old_F", form, OLD_TO_NEW);
        CloneSetRewrites.checkElementNames("CommonForm.Old_F", form, PrefixRename.NONE);
    }

    /** Review 1 point 6: a module that is not UTF-8 is refused by the preview whether or not it has a token. */
    @Test
    public void aModuleThatIsNotUtf8IsRefusedEvenWithoutAPrefixedToken()
    {
        byte[] invalid = {'a', (byte)0xFF, 'b'};
        MetadataClonePlan.Refusal refusal = assertThrows(MetadataClonePlan.Refusal.class,
            () -> CloneSetRewrites.rewriteStrictly("CommonModule.Old_M", "src/Module.bsl", invalid, OLD_TO_NEW));
        assertTrue(refusal.getMessage(), refusal.getMessage().contains("src/Module.bsl"));
        byte[] valid = "Old_Run();".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertArrayEquals("New_Run();".getBytes(java.nio.charset.StandardCharsets.UTF_8),
            CloneSetRewrites.rewriteStrictly("CommonModule.Old_M", "src/Module.bsl", valid, OLD_TO_NEW));
    }

    /** A shared clone refusal advises a newName; this tool has none, so its refusals name toPrefix and fqns. */
    @Test
    public void aSharedNameRefusalAdvisesThisToolsParametersNotNewName()
    {
        String taken = CloneSetProblems.setAdvice("Catalog.New_A already exists in project 'T' (case-insensitive). "
            + "Choose another newName.");
        assertTrue(taken, taken.contains("toPrefix") && taken.contains("fqns") && !taken.contains("newName"));
        String generated = CloneSetProblems.setAdvice("x. Pass a newName that is unused there.");
        assertFalse(generated, generated.contains("newName"));
        assertNull(CloneSetProblems.setAdvice(null));
    }

    /**
     * An adopted template's owner model is not hash-pinned, so success needs the exported owner to hold the template
     * and, for an owner the clone adopted, Configuration.mdo to register it: either missing is a committed partial
     * that names the file and the FQN, never persisted:true.
     */
    @Test
    public void anAdoptedTemplateIsPersistedOnlyWhenItsOwnerAndConfigurationRegisterItOnDisk()
    {
        String template = "Catalog.Catalog.Template.Invoice";
        String ownerFile = "src/Catalogs/Catalog/Catalog.mdo";
        String configurationFile = "src/Configuration/Configuration.mdo";
        for (String absent : java.util.Arrays.asList(null, ownerFile, configurationFile))
        {
            JsonObject response = new JsonObject();
            response.addProperty("success", true);
            response.addProperty("action", "cloned");
            response.addProperty("targetProjectName", "ExtB");
            JsonObject object = new JsonObject();
            object.addProperty("fqn", template);
            com.google.gson.JsonArray objects = new com.google.gson.JsonArray();
            objects.add(object);
            response.add("objects", objects);
            response.add("resources", new com.google.gson.JsonArray());
            com.google.gson.JsonArray owners = new com.google.gson.JsonArray();
            owners.add("Catalog.Catalog");
            response.add(CloneTemplateSet.TEMPLATE_OWNERS, owners);
            com.google.gson.JsonArray registrations = new com.google.gson.JsonArray();
            registrations.add(CloneVerification.registration(ownerFile, "Catalog.Catalog", template));
            registrations.add(CloneVerification.registration(configurationFile, "Configuration", "Catalog.Catalog"));
            response.add(CloneVerification.REGISTRATIONS, registrations);
            List<List<String>> asked = new ArrayList<>();
            CloneMetadataSetTool tool = new CloneMetadataSetTool()
            {
                @Override
                protected CloneVerification.Verification cloneVerification(String projectName)
                {
                    assertEquals("ExtB", projectName);
                    return new CloneVerification.Verification()
                    {
                        @Override public com._1c.g5.v8.bm.integration.IBmModel model()
                        { return org.mockito.Mockito.mock(com._1c.g5.v8.bm.integration.IBmModel.class); }
                        @Override public org.eclipse.core.resources.IFile file(String path) { return null; }
                        @Override public MetadataRegistration.State registration(String file, String fqn)
                        { throw new AssertionError("only the container-aware check is used"); }
                        @Override public MetadataRegistration.State registration(String file, String container,
                            String fqn)
                        {
                            asked.add(List.of(file, container, fqn));
                            return file.equals(absent) ? MetadataRegistration.State.ABSENT
                                : MetadataRegistration.State.PRESENT;
                        }
                    };
                }
            };
            JsonObject answer = JsonParser.parseString(tool.refreshAfterExportAwait(params(),
                response.toString(), true)).getAsJsonObject();
            if (absent == null)
            {
                assertEquals(List.of(List.of(ownerFile, "Catalog.Catalog", template),
                    List.of(configurationFile, "Configuration", "Catalog.Catalog")), asked);
                assertTrue(answer.toString(), answer.get("persisted").getAsBoolean());
                assertFalse(answer.has(CloneVerification.REGISTRATIONS));
                assertFalse(answer.has(CloneTemplateSet.TEMPLATE_OWNERS));
                continue;
            }
            assertFalse(answer.toString(), answer.get("success").getAsBoolean());
            assertFalse(answer.has("persisted"));
            assertTrue(answer.toString(), answer.get("mutationCommitted").getAsBoolean());
            String error = answer.get("error").getAsString();
            String fqn = absent.equals(ownerFile) ? template : "Catalog.Catalog";
            assertTrue(error, error.contains("the exported " + absent + " does not register " + fqn + ".")
                && error.contains("The model change is committed"));
        }
    }

    @Test
    public void formItemsAttributesAndCommandsMatchPrefixedTokensInModulesAndModelStrings()
    {
        var source = com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory.eINSTANCE.createCommonForm();
        source.setName("Old_Form");
        Form form = FormFactory.eINSTANCE.createForm();
        source.setForm(form);
        form.getAttributes().add(attribute("Old_Value"));
        var command = FormFactory.eINSTANCE.createFormCommand();
        command.setName("Old_Run");
        form.getFormCommands().add(command);
        var group = FormFactory.eINSTANCE.createFormGroup();
        group.setName("Old_Group");
        group.getItems().add(field("Old_Field"));
        form.getItems().add(group);
        source.getSynonym().put("en", "Old_Title");
        var known = com.ditrix.edt.mcp.server.utils.MetadataCloneNames.renamedNames(source, OLD_TO_NEW);
        assertEquals(5, known.size());
        var capture = new CloneSetPlan.Captured();
        var tokens = OLD_TO_NEW.scan("old_value Old_Run Old_Field Old_Group Old_Form Old_Outside Old_Title");
        CloneSetRewrites.addUnmatched(capture, tokens, known, "Form/Module.bsl", 1);
        CloneSetRewrites.addUnmatched(capture, tokens, known, "CommonForm.Old_Form handler", 0);
        assertEquals(4, capture.unmatched().size());
        for (var entry : capture.unmatched())
        {
            String name = entry.getAsJsonObject().get("name").getAsString();
            assertTrue(name, name.equals("Old_Outside") || name.equals("Old_Title"));
        }
        assertTrue(com.ditrix.edt.mcp.server.utils.MetadataCloneNames.renamedNames(source, PrefixRename.NONE).isEmpty());
    }
}
