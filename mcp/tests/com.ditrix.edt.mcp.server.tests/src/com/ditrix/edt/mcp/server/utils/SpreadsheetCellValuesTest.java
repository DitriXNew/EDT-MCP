/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Regression tests for value properties on shared formats, independent of EDT UI/OSGi. */
public class SpreadsheetCellValuesTest
{
    private static final MoxelFactory F = MoxelFactory.eINSTANCE;

    private static JsonObject json(String raw) { return JsonParser.parseString(raw).getAsJsonObject(); }

    private static MetadataTypeBuilder.Result build(com.google.gson.JsonElement raw)
    {
        return build(raw, MetadataTypeBuilder.TypeTarget.SPREADSHEET_CELL);
    }

    private static MetadataTypeBuilder.Result build(com.google.gson.JsonElement raw,
        MetadataTypeBuilder.TypeTarget target)
    {
        IEObjectProvider provider = mock(IEObjectProvider.class);
        for (String name : List.of("Number", "String", "Date", "Boolean")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            var type = McoreFactory.eINSTANCE.createType();
            type.setName(name);
            doReturn(type).when(provider).createProxy(name);
        }
        return MetadataTypeBuilder.buildWithProvider(raw, provider, null, null, false,
            target);
    }

    private static SpreadsheetTemplateWriter.Result apply(SpreadsheetDocument doc, String raw)
    {
        return SpreadsheetTemplateWriter.apply(doc, json(raw), null, value -> null, List.of("en", "de"), //$NON-NLS-1$ //$NON-NLS-2$
            SpreadsheetCellValuesTest::build);
    }

    private static Format format(SpreadsheetDocument doc, int col)
    {
        var cell = doc.getRows().get(Integer.valueOf(0)).getCells().get(Integer.valueOf(col));
        return doc.getFormats().get(cell.getFormatIndex());
    }

    private static JsonObject cell(SpreadsheetDocument doc, int col)
    {
        var cells = SpreadsheetTemplateReader.read(doc, null, 0, 20).getAsJsonArray("cells"); //$NON-NLS-1$
        for (var entry : cells)
            if (entry.getAsJsonObject().get("col").getAsInt() == col) return entry.getAsJsonObject(); //$NON-NLS-1$
        throw new AssertionError("Missing value cell " + col); //$NON-NLS-1$
    }

    @Test
    public void sharedFormatIsCopiedIncludingTypeAndOtherTranslations()
    {
        var doc = F.createSpreadsheetDocument();
        String initial = "{\"containsValue\":true,\"protection\":true,\"valueType\":{\"types\":[" //$NON-NLS-1$
            + "{\"kind\":\"Number\",\"precision\":15,\"scale\":0,\"nonNegative\":true}]}," //$NON-NLS-1$
            + "\"format\":{\"en\":\"N=0\",\"de\":\"N=alt\"},\"bold\":true,\"parameter\":\"Total\"}"; //$NON-NLS-1$
        assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0," + initial.substring(1) //$NON-NLS-1$
            + ",{\"row\":0,\"col\":1," + initial.substring(1) + "]}").error); //$NON-NLS-1$ //$NON-NLS-2$
        // A designer-authored sheet may share this complete format, including the value type.
        var row = doc.getRows().get(Integer.valueOf(0));
        row.getCells().get(Integer.valueOf(1)).setFormatIndex(row.getCells().get(Integer.valueOf(0)).getFormatIndex());
        Format shared = format(doc, 0);
        assertSame(shared, format(doc, 1));
        var before = EcoreUtil.copy(shared);
        assertNull(apply(doc, """
            {"cells":[{"row":0,"col":0,"containsValue":false,"protection":false,"format":"N=2",
              "valueType":{"types":[{"kind":"Число","precision":15,"scale":2,"nonNegative":false}]}}]}
            """).error);
        assertTrue(EcoreUtil.equals(before, shared));
        assertSame(shared, format(doc, 1));
        assertNotSame(shared, format(doc, 0));
        assertNotSame(shared.getValueType(), format(doc, 0).getValueType());
        assertNotSame(shared.getDataFormat(), format(doc, 0).getDataFormat());
        assertEquals("N=alt", format(doc, 0).getDataFormat().getContent().get("de")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("N=2", format(doc, 0).getDataFormat().getContent().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(format(doc, 0).isSetFont());
        var value = cell(doc, 0);
        assertFalse(value.get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertFalse(value.get("protection").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Total", value.get("parameter").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        var number = value.getAsJsonObject("valueType").getAsJsonArray("types").get(0).getAsJsonObject(); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Number", number.get("kind").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(15, number.get("precision").getAsInt()); //$NON-NLS-1$
        assertEquals(2, number.get("scale").getAsInt()); //$NON-NLS-1$
        assertFalse(number.get("nonNegative").getAsBoolean()); //$NON-NLS-1$
        assertEquals(0, cell(doc, 1).getAsJsonObject("valueType").getAsJsonArray("types") //$NON-NLS-1$ //$NON-NLS-2$
            .get(0).getAsJsonObject().get("scale").getAsInt()); //$NON-NLS-1$
    }

    @Test
    public void nullKeepsAndEmptyStringOverridesWhileReplaceResets()
    {
        var doc = F.createSpreadsheetDocument();
        assertNull(apply(doc, """
            {"cells":[{"row":0,"col":0,"containsValue":true,"protection":true,"format":"N=2",
              "valueType":{"types":[{"kind":"Number","precision":15,"scale":0,"nonNegative":false}]}}]}
            """).error);
        var before = EcoreUtil.copy(format(doc, 0));
        assertNull(apply(doc, """
            {"cells":[{"row":0,"col":0,"bold":true,"containsValue":null,"protection":null,
              "valueType":null,"format":null}]}
            """).error);
        assertTrue(format(doc, 0).isContainsValue());
        assertTrue(MetadataTypeComparison.describesSameType(before.getValueType(), format(doc, 0).getValueType()));
        assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"format\":\"\"}]}").error); //$NON-NLS-1$
        assertEquals("", format(doc, 0).getDataFormat().getContent().get("en")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"replace\":true}]}").error); //$NON-NLS-1$
        assertFalse(format(doc, 0).isSetContainsValue());
        assertFalse(format(doc, 0).isSetProtection());
        assertFalse(format(doc, 0).isSetValueType());
        assertNull(format(doc, 0).getDataFormat());
    }

    @Test
    public void primitiveKindsAndQualifiersRoundTripInBothLanguages()
    {
        for (String[] pair : new String[][] {{"String", "Строка"}, {"Number", "Число"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"Date", "Дата"}, {"Boolean", "Булево"}}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            for (String name : pair)
            {
                String qualifiers = pair[0].equals("String") ? ",\"length\":80,\"fixed\":false" //$NON-NLS-1$ //$NON-NLS-2$
                    : pair[0].equals("Number") ? ",\"precision\":15,\"scale\":0,\"nonNegative\":false" //$NON-NLS-1$ //$NON-NLS-2$
                    : pair[0].equals("Date") ? ",\"fractions\":\"Time\"" : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                var doc = F.createSpreadsheetDocument();
                assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"valueType\":{\"types\":[{\"kind\":\"" //$NON-NLS-1$
                    + name + "\"" + qualifiers + "}]}}]}").error); //$NON-NLS-1$ //$NON-NLS-2$
                var type = cell(doc, 0).getAsJsonObject("valueType").getAsJsonArray("types").get(0); //$NON-NLS-1$ //$NON-NLS-2$
                assertEquals(json("{\"kind\":\"" + pair[0] + "\"" + qualifiers + "}"), type); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertFalse(format(doc, 0).isSetContainsValue());
            }
        }
    }

    private static List<JsonObject> duplicatePrimitiveSpecs()
    {
        var specs = new ArrayList<JsonObject>();
        for (String[] pair : new String[][] {{"String", "Строка"}, {"Number", "Число"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"Date", "Дата"}, {"Boolean", "Булево"}}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            var aliases = new ArrayList<>(List.of(pair[0], pair[1], pair[0].toLowerCase(Locale.ROOT),
                " " + pair[1].toUpperCase(Locale.ROOT) + " ")); //$NON-NLS-1$ //$NON-NLS-2$
            if ("Boolean".equals(pair[0])) aliases.add("bool"); //$NON-NLS-1$ //$NON-NLS-2$
            for (String first : aliases)
            {
                for (String second : aliases)
                {
                    var spec = json("{\"types\":[{\"kind\":\"" + first //$NON-NLS-1$
                        + "\"},{\"kind\":\"" + second + "\"}]}"); //$NON-NLS-1$ //$NON-NLS-2$
                    var items = spec.getAsJsonArray("types"); //$NON-NLS-1$
                    if ("Number".equals(pair[0])) //$NON-NLS-1$
                    {
                        items.get(0).getAsJsonObject().addProperty("precision", 10); //$NON-NLS-1$
                        items.get(1).getAsJsonObject().addProperty("precision", 15); //$NON-NLS-1$
                    }
                    if ("String".equals(pair[0])) //$NON-NLS-1$
                    {
                        items.get(0).getAsJsonObject().addProperty("length", 10); //$NON-NLS-1$
                        items.get(1).getAsJsonObject().addProperty("length", 80); //$NON-NLS-1$
                    }
                    if ("Date".equals(pair[0])) //$NON-NLS-1$
                    {
                        items.get(0).getAsJsonObject().addProperty("fractions", "Date"); //$NON-NLS-1$ //$NON-NLS-2$
                        items.get(1).getAsJsonObject().addProperty("fractions", "Time"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    specs.add(spec);
                }
            }
        }
        return specs;
    }

    @Test
    public void duplicatePrimitiveAliasesAreRejectedBeforeProviderLookup()
    {
        for (var spec : duplicatePrimitiveSpecs())
        {
            var built = MetadataTypeBuilder.buildWithProvider(spec, null, null, null, false,
                MetadataTypeBuilder.TypeTarget.SPREADSHEET_CELL);
            assertNull(built.typeDescription);
            assertFalse(spec.toString(), built.platformFailure);
            assertNotNull(built.error);
            assertTrue(built.error, built.error.contains("Duplicate cell valueType kind")); //$NON-NLS-1$
            assertTrue(built.error, built.error.contains("type.types[1]")); //$NON-NLS-1$
            assertTrue(built.error, built.error.contains(spec.getAsJsonArray("types").get(1) //$NON-NLS-1$
                .getAsJsonObject().get("kind").getAsString())); //$NON-NLS-1$
            assertTrue(built.error, built.error.contains("use each primitive kind only once")); //$NON-NLS-1$
        }
    }

    @Test
    public void duplicatePrimitiveAliasesRejectTheWholeCellPlanBeforeReplacingOrWriting()
    {
        for (var spec : duplicatePrimitiveSpecs())
        {
            for (boolean existing : new boolean[] {false, true})
            {
                var doc = F.createSpreadsheetDocument();
                if (existing)
                    assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"text\":\"keep\"}]}").error); //$NON-NLS-1$
                var before = EcoreUtil.copy(doc);
                String error = apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"replace\":true,\"text\":\"bad\"}," //$NON-NLS-1$
                    + "{\"row\":0,\"col\":1,\"valueType\":" + spec + "}]}").error; //$NON-NLS-1$ //$NON-NLS-2$
                assertNotNull(spec.toString(), error);
                assertTrue(error, error.contains("cells[1].valueType")); //$NON-NLS-1$
                assertTrue(error, error.contains("Duplicate")); //$NON-NLS-1$
                assertTrue(spec.toString(), EcoreUtil.equals(before, doc));
            }
        }
    }

    @Test
    public void duplicatePolicyLeavesMetadataAndFormAttributeTypePathsUnchanged()
    {
        for (var spec : duplicatePrimitiveSpecs())
        {
            for (var target : List.of(MetadataTypeBuilder.TypeTarget.METADATA,
                MetadataTypeBuilder.TypeTarget.FORM_ATTRIBUTE))
            {
                assertNull(spec.toString(), MetadataTypeBuilder.validateShape(spec));
                var built = build(spec, target);
                assertNull(spec + " " + target, built.error); //$NON-NLS-1$
                assertNotNull(built.typeDescription);
            }
        }
    }

    @Test
    public void fourDistinctPrimitiveKindsRemainAllowedTogether()
    {
        var built = build(json("""
            {"types":[{"kind":"Число","precision":15,"scale":2},{"kind":"String","length":42},
              {"kind":"Дата","fractions":"Time"},{"kind":"bool"}]}
            """));
        assertNull(built.error);
        assertEquals(4, built.typeDescription.getTypes().size());
        assertEquals(15, built.typeDescription.getNumberQualifiers().getPrecision());
        assertEquals(2, built.typeDescription.getNumberQualifiers().getScale());
        assertEquals(42, built.typeDescription.getStringQualifiers().getLength());
    }

    @Test
    public void invalidPropertiesLeaveTheWholeDocumentUntouched()
    {
        for (String bad : List.of("\"containsValue\":\"yes\"", "\"protection\":1", "\"format\":true", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "\"format\":{\"xx\":\"bad\"}", "\"valueType\":{\"types\":[{\"kind\":\"ValueTable\"}]}", //$NON-NLS-1$ //$NON-NLS-2$
            "\"valueType\":{\"types\":[{\"kind\":\"Number\",\"precision\":15,\"scale\":16}]}", //$NON-NLS-1$
            "\"valueType\":{\"types\":[{\"kind\":\"String\",\"scale\":2}]}", //$NON-NLS-1$
            "\"valueType\":{\"types\":[{\"kind\":\"Date\",\"fractions\":\"wrong\"}]}", //$NON-NLS-1$
            "\"valueType\":{\"types\":[]}", "\"valueType\":{}", "\"unknownValue\":true")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            var doc = F.createSpreadsheetDocument();
            var before = EcoreUtil.copy(doc);
            String error = apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"text\":\"must rollback\"}," //$NON-NLS-1$
                + "{\"row\":0,\"col\":1," + bad + "}]}").error; //$NON-NLS-1$ //$NON-NLS-2$
            assertNotNull(bad, error);
            assertTrue(error, error.contains("cells[1]")); //$NON-NLS-1$
            assertTrue(bad, EcoreUtil.equals(before, doc));
        }
    }

    @Test
    public void effectiveValuesFollowColumnRowCellPrecedenceAndKeepOverrides()
    {
        var doc = F.createSpreadsheetDocument();
        assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"text\":\"x\"}]}").error); //$NON-NLS-1$
        Format defaults = F.createFormat();
        defaults.setContainsValue(true);
        defaults.setProtection(true);
        doc.getFormats().add(defaults);
        doc.setDefaultFormatIndex(doc.getFormats().size() - 1);
        var column = F.createColumn();
        var columnFormat = F.createFormat();
        columnFormat.setContainsValue(false);
        doc.getFormats().add(columnFormat);
        column.setFormatIndex(doc.getFormats().size() - 1);
        doc.getColumns().getColumns().put(0, column);
        assertFalse(cell(doc, 0).get("containsValue").getAsBoolean()); //$NON-NLS-1$
        var rowFormat = F.createFormat();
        rowFormat.setContainsValue(true);
        doc.getFormats().add(rowFormat);
        doc.getRows().get(Integer.valueOf(0)).setFormatIndex(doc.getFormats().size() - 1);
        assertTrue(cell(doc, 0).get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertTrue(cell(doc, 0).get("protection").getAsBoolean()); //$NON-NLS-1$
        assertFalse(cell(doc, 0).getAsJsonObject("valueOverrides").get("containsValue").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"containsValue\":false}]}").error); //$NON-NLS-1$
        assertFalse(cell(doc, 0).get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertTrue(cell(doc, 0).getAsJsonObject("valueOverrides").get("containsValue").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void emptyRectangleIsPagedWithoutMaterializingAndMergeUsesAnchor()
    {
        var doc = F.createSpreadsheetDocument();
        assertNull(apply(doc, """
            {"cells":[{"row":0,"col":0,"containsValue":true}],
             "merges":[{"fromRow":0,"fromCol":0,"toRow":0,"toCol":1}],
             "areas":[{"name":"Empty","fromRow":0,"fromCol":0,"toRow":999,"toCol":999}]}
            """).error);
        var before = EcoreUtil.copy(doc);
        var first = SpreadsheetTemplateReader.read(doc, "empty", 0, 2); //$NON-NLS-1$
        var merged = first.getAsJsonArray("cells").get(1).getAsJsonObject(); //$NON-NLS-1$
        assertTrue(merged.get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertEquals(json("{\"row\":0,\"col\":0}"), merged.get("valueAnchor")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, first.get("nextOffset").getAsInt()); //$NON-NLS-1$
        var last = SpreadsheetTemplateReader.read(doc, "Empty", 999999, 2); //$NON-NLS-1$
        assertEquals(1, last.getAsJsonArray("cells").size()); //$NON-NLS-1$
        assertFalse(last.has("nextOffset")); //$NON-NLS-1$
        assertTrue(EcoreUtil.equals(before, doc));
    }

    @Test
    public void largeValuePayloadStillAdvancesCursor()
    {
        var doc = F.createSpreadsheetDocument();
        var seed = new JsonObject();
        var cells = new com.google.gson.JsonArray();
        for (int i = 0; i < 60; i++)
        {
            var cell = json("{\"row\":0,\"col\":" + i + ",\"containsValue\":true}"); //$NON-NLS-1$ //$NON-NLS-2$
            cell.addProperty("format", "\"\\".repeat(1000)); //$NON-NLS-1$ //$NON-NLS-2$
            cells.add(cell);
        }
        seed.add("cells", cells); //$NON-NLS-1$
        assertNull(apply(doc, seed.toString()).error);
        int offset = 0;
        int seen = 0;
        do
        {
            var page = SpreadsheetTemplateReader.read(doc, null, offset, 60);
            seen += page.getAsJsonArray("cells").size(); //$NON-NLS-1$
            if (!page.has("nextOffset")) break; //$NON-NLS-1$
            int next = page.get("nextOffset").getAsInt(); //$NON-NLS-1$
            assertTrue(next > offset);
            offset = next;
        } while (seen < 100);
        assertEquals(60, seen);
    }

    private static Format inheritedValues(SpreadsheetDocument doc, String source)
    {
        Format inherited = F.createFormat();
        inherited.setContainsValue(true);
        inherited.setProtection(true);
        inherited.setValueType(build(json("{\"types\":[{\"kind\":\"Number\",\"precision\":15,\"scale\":2}]}")) //$NON-NLS-1$
            .typeDescription);
        var text = com._1c.g5.v8.dt.moxel.content.ContentFactory.eINSTANCE.createLocalString();
        text.getContent().put("en", "N=old"); //$NON-NLS-1$ //$NON-NLS-2$
        text.getContent().put("de", "N=other"); //$NON-NLS-1$ //$NON-NLS-2$
        inherited.setDataFormat(text);
        doc.getFormats().add(inherited);
        int index = doc.getFormats().size() - 1;
        switch (source)
        {
            case "document" -> doc.setDefaultFormatIndex(index); //$NON-NLS-1$
            case "row" -> doc.getRows().get(Integer.valueOf(0)).setFormatIndex(index); //$NON-NLS-1$
            case "column", "rowColumn" -> { //$NON-NLS-1$ //$NON-NLS-2$
                var columns = doc.getColumns();
                if (source.equals("rowColumn")) //$NON-NLS-1$
                {
                    columns = F.createColumns();
                    doc.getRows().get(Integer.valueOf(0)).setColumns(columns);
                }
                var column = F.createColumn();
                column.setFormatIndex(index);
                columns.getColumns().put(0, column);
            }
            default -> throw new AssertionError(source);
        }
        return inherited;
    }

    @Test
    public void formatPatchesPreserveInheritedTranslationsWithoutMaterializingOtherValueOverrides()
    {
        for (String source : List.of("document", "column", "row", "rowColumn")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            for (String patch : List.of("{\"en\":\"N=new\"}", "\"N=new\"", "{\"en\":\"\"}", "{}")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                var doc = F.createSpreadsheetDocument();
                assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"text\":\"x\"}]}").error); //$NON-NLS-1$
                Format inherited = inheritedValues(doc, source);
                var before = EcoreUtil.copy(inherited);
                assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"format\":" + patch + "}]}").error); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(source, EcoreUtil.equals(before, inherited));
                assertNotSame(inherited.getDataFormat(), format(doc, 0).getDataFormat());
                var value = cell(doc, 0);
                var expected = json("{\"en\":\"N=old\",\"de\":\"N=other\"}"); //$NON-NLS-1$
                expected.addProperty("en", patch.equals("{}") ? "N=old" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    : patch.contains("N=new") ? "N=new" : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                assertEquals(expected, value.get("format")); //$NON-NLS-1$
                assertTrue(value.get("containsValue").getAsBoolean()); //$NON-NLS-1$
                assertTrue(value.get("protection").getAsBoolean()); //$NON-NLS-1$
                assertEquals(2, value.getAsJsonObject("valueType").getAsJsonArray("types") //$NON-NLS-1$ //$NON-NLS-2$
                    .get(0).getAsJsonObject().get("scale").getAsInt()); //$NON-NLS-1$
                assertEquals(json("{\"containsValue\":false,\"protection\":false,\"valueType\":false,\"format\":true}"), //$NON-NLS-1$
                    value.get("valueOverrides")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void replaceDoesNotSeedInheritedTranslationsAndOmittedValuesResumeInheritance()
    {
        for (String source : List.of("document", "column", "row", "rowColumn")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            var doc = F.createSpreadsheetDocument();
            assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"text\":\"x\"}]}").error); //$NON-NLS-1$
            Format inherited = inheritedValues(doc, source);
            var before = EcoreUtil.copy(inherited);
            assertNull(apply(doc, """
                {"cells":[{"row":0,"col":0,"replace":true,"format":{"en":"N=new"}}]}
                """).error);
            assertEquals(json("{\"en\":\"N=new\"}"), cell(doc, 0).get("format")); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"format\":\"N=next\"}]}").error); //$NON-NLS-1$
            assertEquals(json("{\"en\":\"N=next\"}"), cell(doc, 0).get("format")); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(apply(doc, "{\"cells\":[{\"row\":0,\"col\":0,\"replace\":true}]}").error); //$NON-NLS-1$
            var value = cell(doc, 0);
            assertEquals(json("{\"en\":\"N=old\",\"de\":\"N=other\"}"), value.get("format")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(value.get("containsValue").getAsBoolean()); //$NON-NLS-1$
            assertTrue(value.get("protection").getAsBoolean()); //$NON-NLS-1$
            assertEquals(1, value.getAsJsonObject("valueType").getAsJsonArray("types").size()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(json("{\"containsValue\":false,\"protection\":false,\"valueType\":false,\"format\":false}"), //$NON-NLS-1$
                value.get("valueOverrides")); //$NON-NLS-1$
            assertTrue(EcoreUtil.equals(before, inherited));
        }
    }

    private static final String MERGE =
        "{\"fromRow\":0,\"fromCol\":0,\"toRow\":1,\"toCol\":1}"; //$NON-NLS-1$

    private static final String VALUE_SEED = """
        {"cells":[{"row":0,"col":0,"containsValue":true,"protection":true,"format":{"en":"N=old","de":"N=other"},
          "valueType":{"types":[{"kind":"Number","precision":15,"scale":2}]}},
          {"row":0,"col":1,"bold":true}]}
        """;

    @Test
    public void coveredValueKeysAndReplaceAreRefusedAtomicallyForExistingAndProposedMerges()
    {
        for (String patch : List.of("\"containsValue\":false", "\"protection\":false", "\"format\":\"N=new\"", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "\"valueType\":{\"types\":[{\"kind\":\"Boolean\"}]}", "\"replace\":true")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            for (boolean existing : new boolean[] {true, false})
            {
                var doc = F.createSpreadsheetDocument();
                assertNull(apply(doc, VALUE_SEED).error);
                if (existing) assertNull(apply(doc, "{\"merges\":[" + MERGE + "]}").error); //$NON-NLS-1$ //$NON-NLS-2$
                var before = EcoreUtil.copy(doc);
                String raw = "{\"cells\":[{\"row\":2,\"col\":2,\"text\":\"must rollback\"}," //$NON-NLS-1$
                    + "{\"row\":1,\"col\":1," + patch + "}]" //$NON-NLS-1$ //$NON-NLS-2$
                    + (existing ? "}" : ",\"merges\":[" + MERGE + "]}"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                String error = apply(doc, raw).error;
                assertNotNull(raw, error);
                assertTrue(error, error.contains("cells[1] at row 1, col 1")); //$NON-NLS-1$
                assertTrue(error, error.contains("use its anchor at row 0, col 0")); //$NON-NLS-1$
                assertTrue(EcoreUtil.equals(before, doc));
            }
        }
    }

    @Test
    public void anchorPatchesRoundTripAllValueKeysAndCoveredTextAndStylesKeepTheirCoordinates()
    {
        var doc = F.createSpreadsheetDocument();
        assertNull(apply(doc, VALUE_SEED).error);
        assertNull(apply(doc, "{\"merges\":[" + MERGE + "]}").error); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(apply(doc, """
            {"cells":[{"row":0,"col":0,"containsValue":false,"protection":false,
              "valueType":{"types":[{"kind":"Boolean"}]},"format":{"en":"N=new"}},
              {"row":0,"col":1,"text":"covered","bold":false}]}
            """).error);
        var anchor = cell(doc, 0);
        var covered = cell(doc, 1);
        for (String key : List.of("containsValue", "protection", "valueType", "format", "valueOverrides")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            assertEquals(key, anchor.get(key), covered.get(key));
        assertFalse(anchor.get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertFalse(anchor.get("protection").getAsBoolean()); //$NON-NLS-1$
        assertEquals(json("{\"types\":[{\"kind\":\"Boolean\"}]}"), anchor.get("valueType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(json("{\"en\":\"N=new\",\"de\":\"N=other\"}"), anchor.get("format")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("covered", covered.get("text").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(anchor.has("text")); //$NON-NLS-1$
        assertTrue(format(doc, 1).isSetFont());
        assertFalse(format(doc, 0).isSetFont());
        assertFalse(SpreadsheetCellValues.hasValues(format(doc, 1)));
    }

    @Test
    public void sparseReaderFiltersByTheSameValueAnchorItProjects()
    {
        var doc = F.createSpreadsheetDocument();
        assertNull(apply(doc, VALUE_SEED).error);
        assertNull(apply(doc, "{\"merges\":[" + MERGE + "]}").error); //$NON-NLS-1$ //$NON-NLS-2$
        var before = EcoreUtil.copy(doc);
        assertEquals(2, SpreadsheetTemplateReader.read(doc, null, 0, 20).getAsJsonArray("cells").size()); //$NON-NLS-1$
        assertEquals(cell(doc, 0).get("valueType"), cell(doc, 1).get("valueType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(EcoreUtil.equals(before, doc));
        // A hidden covered override must not make an otherwise empty merged value appear.
        doc.getRows().get(Integer.valueOf(0)).getCells().get(Integer.valueOf(1)).setFormatIndex(
            doc.getRows().get(Integer.valueOf(0)).getCells().get(Integer.valueOf(0)).getFormatIndex());
        doc.getRows().get(Integer.valueOf(0)).getCells().get(Integer.valueOf(0)).setFormatIndex(0);
        before = EcoreUtil.copy(doc);
        assertEquals(0, SpreadsheetTemplateReader.read(doc, null, 0, 20).getAsJsonArray("cells").size()); //$NON-NLS-1$
        assertTrue(EcoreUtil.equals(before, doc));
    }

    @Test
    public void unmergeThenPatchUsesFreedCoordinateButRemergeRefusesHiddenValueWrite()
    {
        var doc = F.createSpreadsheetDocument();
        assertNull(apply(doc, VALUE_SEED).error);
        assertNull(apply(doc, "{\"merges\":[" + MERGE + "]}").error); //$NON-NLS-1$ //$NON-NLS-2$
        var before = EcoreUtil.copy(doc);
        String patch = "\"cells\":[{\"row\":0,\"col\":1,\"containsValue\":false,\"protection\":false," //$NON-NLS-1$
            + "\"valueType\":{\"types\":[{\"kind\":\"Boolean\"}]},\"format\":{\"en\":\"N=new\"}}]"; //$NON-NLS-1$
        assertNotNull(apply(doc, "{\"unmerges\":[" + MERGE + "],\"merges\":[" + MERGE + "]," + patch + "}").error); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(EcoreUtil.equals(before, doc));
        assertNull(apply(doc, "{\"unmerges\":[" + MERGE + "]," + patch + "}").error); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(cell(doc, 1).has("valueAnchor")); //$NON-NLS-1$
        assertFalse(cell(doc, 1).get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertFalse(cell(doc, 1).get("protection").getAsBoolean()); //$NON-NLS-1$
        assertEquals(json("{\"types\":[{\"kind\":\"Boolean\"}]}"), cell(doc, 1).get("valueType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(json("{\"en\":\"N=new\",\"de\":\"N=other\"}"), cell(doc, 1).get("format")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(cell(doc, 0).get("containsValue").getAsBoolean()); //$NON-NLS-1$
        assertTrue(cell(doc, 0).get("protection").getAsBoolean()); //$NON-NLS-1$
    }
}
