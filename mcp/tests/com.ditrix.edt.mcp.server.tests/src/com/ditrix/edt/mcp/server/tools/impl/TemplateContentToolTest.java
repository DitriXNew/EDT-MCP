/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.CommonTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class TemplateContentToolTest
{
    private final TemplateContentTool tool = new TemplateContentTool();

    @Test
    public void wireValueRefusalsNameThePathAllowedShapeAndRecovery()
    {
        for (var bad : List.of(Map.<String, Object>of("containsValue", "yes"), //$NON-NLS-1$ //$NON-NLS-2$
            Map.<String, Object>of("protection", 1))) //$NON-NLS-1$
        {
            var cell = new java.util.LinkedHashMap<String, Object>(bad);
            cell.put("row", 0); //$NON-NLS-1$
            cell.put("col", 1); //$NON-NLS-1$
            var cells = List.of(Map.of("row", 0, "col", 0), cell); //$NON-NLS-1$ //$NON-NLS-2$
            var args = Map.<String, Object>of("template", Map.of("cells", cells)); //$NON-NLS-1$ //$NON-NLS-2$
            String error = ToolArgumentValidator.validate(tool.getName(), tool.getInputSchema(), args);
            assertNotNull(error);
            assertTrue(error, error.contains("cells[1]." + bad.keySet().iterator().next())); //$NON-NLS-1$
            assertTrue(error, error.contains("inputSchema")); //$NON-NLS-1$
            assertTrue(error, error.contains("true or false")); //$NON-NLS-1$
        }
    }

    @Test
    public void testContract()
    {
        assertEquals("template_content", tool.getName());
        assertEquals(ResponseType.JSON, tool.getResponseType());
        assertTrue(tool.getDescription().contains("get_tool_guide('template_content')"));
        JsonObject schema = json(tool.getInputSchema());
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals(Set.of("method", "fqn", "projectName", "template", "areaName", "offset", "limit"), properties.keySet());
        assertEquals(1, schema.getAsJsonArray("required").size());
        assertEquals("method", schema.getAsJsonArray("required").get(0).getAsString());
        assertEquals(Integer.MAX_VALUE, properties.getAsJsonObject("offset").get("maximum").getAsInt());
        JsonObject payload = properties.getAsJsonObject("template");
        assertEquals(Set.of("text", "mode", "oldText", "expectedHash", "expectedSource", "overwrite",
            "cells", "merges", "areas", "columnWidths", "rowHeights", "unmerges", "removeAreas", "renameAreas"),
            payload.getAsJsonObject("properties").keySet());
        var cellProperties = payload.getAsJsonObject("properties").getAsJsonObject("cells") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("items").getAsJsonObject("properties"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(cellProperties.keySet().containsAll(Set.of("containsValue", "valueType", "format", "protection"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(properties.getAsJsonObject("fqn").get("description").getAsString().contains("Attribute")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String description = payload.get("description").getAsString();
        assertTrue(description, description.contains("widthWeightFactor? (only with autoWidthCalculation:true)"));
        assertTrue(description, description.contains("Non-empty text clears parameter and vice versa"));
        assertTrue(description, description.contains("but wrap:false restores inherited placement"));
        assertTrue(description, description.contains("Omitted or null cell keys keep their values"));
        assertTrue(json(tool.getOutputSchema()).getAsJsonObject("properties").keySet().containsAll(
            Set.of("success", "method", "action", "help", "fqn", "template", "persisted", "writtenProjects")));
    }

    @Test
    public void testHelpHasNoProjectOrMutationPayload()
    {
        // The pure help branch runs without resolving an EDT project.
        JsonObject result = json(tool.executeOnUiThread(Map.of("method", "help")));
        assertTrue(result.get("success").getAsBoolean());
        assertEquals("help", result.get("method").getAsString());
        assertFalse(result.get("help").getAsString().isBlank());
        assertFalse(result.has("writtenProjects"));
        assertTrue(tool.execute(Map.of("method", "help", "template", "{}")).contains("takes no other parameters"));
    }

    @Test
    public void testInvalidMethodsAndModifyArgumentsRefusedBeforeProjectAccess()
    {
        assertTrue(tool.execute(Map.of()).contains("method='help', method='read' or method='modify'"));
        assertTrue(tool.execute(Map.of("method", "edit")).contains("method='help', method='read' or method='modify'"));
        assertTrue(tool.execute(Map.of("method", "modify")).contains("projectName"));
        for (String value : new String[] {"[]", "{broken", "null", "\"a\""})
        {
            String refusal = tool.execute(Map.of("method", "modify", "projectName", "NoProject",
                "fqn", "CommonTemplate.Print", "template", value));
            assertTrue(refusal, refusal.contains("'template' must be a JSON object"));
        }
        String mixed = tool.execute(Map.of("method", "modify", "projectName", "NoProject",
            "fqn", "CommonTemplate.Print", "template", "{}", "properties", "[]"));
        assertTrue(mixed, mixed.contains("Unknown template_content argument 'properties'"));
    }

    @Test
    public void testReadAndModifyArgumentsCannotBeMixed()
    {
        assertTrue(tool.execute(Map.of("method", "read")).contains("projectName"));
        var args = new java.util.HashMap<>(Map.of("method", "read", "projectName", "NoProject",
            "fqn", "CommonTemplate.Print"));
        for (var invalid : Map.of("offset", "-1", "limit", "201", "areaName", " ", "template", "{}").entrySet())
        {
            args.put(invalid.getKey(), invalid.getValue());
            assertTrue(tool.execute(args).contains(invalid.getKey()));
            args.remove(invalid.getKey());
        }
        args.put("offset", "1e0");
        args.put("limit", "1.0");
        assertNull(tool.validateRequest(args));
        args.put("limit", "1.5");
        assertTrue(tool.validateRequest(args).contains("limit"));
        assertTrue(tool.execute(Map.of("method", "modify", "projectName", "NoProject",
            "fqn", "CommonTemplate.Print", "template", "{}", "areaName", "Header")).contains("areaName"));
    }

    @Test
    public void testUnknownReadArgumentListsReadKeysAndInvalidOffsetNamesValue()
    {
        var args = new java.util.HashMap<>(Map.of("method", "read", "projectName", "NoProject",
            "fqn", "CommonTemplate.Print", "area", "Header"));
        String failure = tool.validateRequest(args);
        assertTrue(failure, failure.contains("'area'"));
        assertTrue(failure, failure.contains("areaName, offset, limit"));
        assertFalse(failure, failure.contains("method='modify'"));
        args.remove("area");
        args.put("offset", "2147483648");
        failure = tool.validateRequest(args);
        assertTrue(failure, failure.contains("offset '2147483648'"));
        assertTrue(failure, failure.contains("between 0 and 2147483647"));
    }

    @Test
    public void testNonTemplateIdentityNamesTheAcceptedFqnsInBothDialects()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Products");
        config.getCatalogs().add(catalog);
        var scope = MetadataScope.ofConfiguration(config);
        for (String fqn : Set.of("Catalog.Products", "Справочник.Products"))
        {
            var target = TemplateContentTool.resolveTemplateReadTarget(scope, "Fixture", null,
                MetadataTypeUtils.normalizeFqn(fqn));
            assertTrue(target.error(), target.error().contains("Products"));
            assertTrue(target.error(), target.error().contains("did not resolve to a template"));
            assertTrue(target.error(), target.error().contains("CommonTemplate.<Name>"));
            assertEquals(IBmObject.BM_NULL_ID, target.id());
        }
    }

    @Test
    public void testReadRejectsTextTemplateWithoutMaterializingItsContent()
    {
        IBmModel model = mock(IBmModel.class);
        IBmTransaction tx = mock(IBmTransaction.class);
        CommonTemplate template = mock(CommonTemplate.class, withSettings().extraInterfaces(IBmObject.class));
        when(tx.getObjectById(17L)).thenReturn((IBmObject)template);
        when(template.getTemplateType()).thenReturn(TemplateType.TEXT_DOCUMENT);
        when(model.executeAndRollback(any())).thenAnswer(inv -> ((IBmTask<?>)inv.getArgument(0)).execute(tx, null));

        JsonObject response = json(TemplateContentTool.readTemplateContent(model, 17L,
            "CommonTemplate.Terms", Map.of()));
        assertFalse(response.get("success").getAsBoolean());
        String error = response.get("error").getAsString();
        assertTrue(error, error.contains("CommonTemplate.Terms") && error.contains("TextDocument")
            && error.contains("get_metadata_details"));
        verify(template, never()).getTemplate();
        verify(model, never()).execute(any());
    }

    @Test
    public void testLazySpreadsheetContentIsProjectedInsideRollback()
    {
        var doc = MoxelFactory.eINSTANCE.createSpreadsheetDocument();
        assertFalse(SpreadsheetTemplateWriter.apply(doc, json("""
            {"cells":[{"row":0,"col":1,"parameter":"FullName"}],
             "areas":[{"name":"Header","fromRow":0,"fromCol":0,"toRow":0,"toCol":1}]}
            """)).hasError());
        IBmModel model = mock(IBmModel.class);
        IBmTransaction tx = mock(IBmTransaction.class);
        CommonTemplate template = mock(CommonTemplate.class, withSettings().extraInterfaces(IBmObject.class));
        when(tx.getObjectById(17L)).thenReturn((IBmObject)template);
        when(template.getTemplateType()).thenReturn(TemplateType.SPREADSHEET_DOCUMENT);
        boolean[] active = {false};
        when(template.getTemplate()).thenAnswer(inv -> {
            assertTrue("lazy content needs the rollback transaction", active[0]);
            return doc;
        });
        when(model.executeAndRollback(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            active[0] = true;
            try { return task.execute(tx, null); }
            finally { active[0] = false; }
        });

        JsonObject response = json(TemplateContentTool.readTemplateContent(model, 17L,
            "CommonTemplate.Print", Map.of("areaName", "header", "limit", "1", "offset", "1"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        assertTrue(response.get("success").getAsBoolean());
        JsonObject page = response.getAsJsonObject("template");
        assertEquals("Header", page.get("areaName").getAsString());
        assertEquals("FullName", page.getAsJsonArray("cells").get(0).getAsJsonObject().get("parameter").getAsString());
        assertFalse(response.has("persisted"));
        assertFalse(response.has("writtenProjects"));
        verify(tx).getObjectById(17L);
        verify(model).executeAndRollback(any());
        verify(model, never()).executeReadonlyTask(any());
        verify(model, never()).execute(any());
    }

    @Test
    public void testWrongTemplateKindRefusalNamesFqnAndKind()
    {
        var template = MdClassFactory.eINSTANCE.createCommonTemplate();
        for (TemplateType type : TemplateType.values())
        {
            template.setTemplateType(type);
            String refusal = TemplateContentTool.nonSpreadsheetTemplateError(template, "CommonTemplate.Print");
            if (type == TemplateType.SPREADSHEET_DOCUMENT)
            {
                assertNull(refusal);
            }
            else
            {
                assertNotNull(refusal);
                assertTrue(refusal, refusal.contains("CommonTemplate.Print"));
                assertTrue(refusal, refusal.contains(type.getName()));
            }
        }
    }

    @Test
    public void formSpreadsheetReadLoadsLazyResourceOnlyInsideRollback()
    {
        var content = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        var attribute = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createFormAttribute();
        attribute.setName("Sheet"); //$NON-NLS-1$
        var type = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createType();
        type.setName("SpreadsheetDocument"); //$NON-NLS-1$
        var description = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().add(type);
        attribute.setValueType(description);
        var info = mock(com._1c.g5.v8.dt.form.model.SpreadsheetDocumentExtInfo.class,
            withSettings().extraInterfaces(org.eclipse.emf.ecore.InternalEObject.class));
        attribute.setExtInfo(info);
        content.getAttributes().add(attribute);
        var document = MoxelFactory.eINSTANCE.createSpreadsheetDocument();
        assertFalse(SpreadsheetTemplateWriter.apply(document,
            json("{\"cells\":[{\"row\":0,\"col\":0,\"containsValue\":true,\"protection\":false}]}")).hasError()); //$NON-NLS-1$
        var md = mock(com._1c.g5.v8.dt.metadata.mdclass.CommonForm.class,
            withSettings().extraInterfaces(IBmObject.class));
        var model = mock(IBmModel.class);
        var tx = mock(IBmTransaction.class);
        when(tx.getObjectById(17L)).thenReturn((IBmObject)md);
        boolean[] active = {false};
        when(md.getForm()).thenAnswer(inv -> {
            assertTrue(active[0]);
            return content;
        });
        when(info.getSpreadsheetData()).thenAnswer(inv -> {
            assertTrue(active[0]);
            return document;
        });
        when(model.executeAndRollback(any())).thenAnswer(inv -> {
            active[0] = true;
            try { return ((IBmTask<?>)inv.getArgument(0)).execute(tx, null); }
            finally { active[0] = false; }
        });
        var target = new com.ditrix.edt.mcp.server.utils.SpreadsheetContentTarget.Identity(17L,
            com.ditrix.edt.mcp.server.utils.FormElementWriter.parse("CommonForm.F.Attribute.Sheet"), //$NON-NLS-1$
            "CommonForm.F.Attribute.Sheet"); //$NON-NLS-1$
        var result = json(TemplateContentTool.readFormSpreadsheetContent(model, target, Map.of(), null, null));
        assertTrue(result.get("success").getAsBoolean()); //$NON-NLS-1$
        var cell = result.getAsJsonObject("template").getAsJsonArray("cells").get(0).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(cell.get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertFalse(cell.get("protection").getAsBoolean()); //$NON-NLS-1$
        assertFalse(result.has("writtenProjects")); //$NON-NLS-1$
        verify(model, never()).execute(any());
        verify(tx, never()).attachTopObject(any(), any());
        verify(info, never()).setSpreadsheetData(any());
    }

    private static JsonObject json(String text)
    {
        return JsonParser.parseString(text).getAsJsonObject();
    }
}
