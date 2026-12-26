/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Assume;
import org.junit.Test;
import org.mockito.Mockito;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.v8.dt.mcore.BinaryQualifiers;
import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.DateQualifiers;
import com._1c.g5.v8.dt.mcore.NumberQualifiers;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCodeType;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypesPredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.HierarchyType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Tests {@link PredefinedWriter} entirely in-memory (bare {@link MdClassFactory}-created
 * {@link Catalog} / {@link ChartOfCharacteristicTypes} objects, NO BM model / no live workbench):
 * FQN grammar parsing, the owner-type support gate, the {@code properties} parser's guard rules,
 * recursive find, create (top-level / into a folder / duplicate / parent errors), the {@code code}
 * value building (String vs Number {@code codeType}, strict JSON types, {@code codeLength}
 * rejection), modify (guards) and delete (leaf / folder-with-children, preview + confirm). The BM
 * write-transaction boundary and force-export around these pure operations are exercised by the
 * e2e suite against a live Catalog / ChartOfCharacteristicTypes.
 */
public class PredefinedWriterTest
{
    // ---- test fixtures ---------------------------------------------------------------------------

    private static Catalog newCatalog(String name)
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName(name);
        return catalog;
    }

    private static Catalog newStringCodeCatalog(String name, int codeLength)
    {
        Catalog catalog = newCatalog(name);
        catalog.setCodeType(CatalogCodeType.STRING);
        catalog.setCodeLength(codeLength);
        return catalog;
    }

    private static Catalog newNumberCodeCatalog(String name, int codeLength)
    {
        Catalog catalog = newCatalog(name);
        catalog.setCodeType(CatalogCodeType.NUMBER);
        catalog.setCodeLength(codeLength);
        return catalog;
    }

    private static ChartOfCharacteristicTypes newCharacteristicTypes(String name, int codeLength)
    {
        ChartOfCharacteristicTypes types = MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes();
        types.setName(name);
        types.setCodeLength(codeLength);
        return types;
    }

    private static JsonObject prop(String name, com.google.gson.JsonElement value)
    {
        JsonObject o = new JsonObject();
        o.addProperty("name", name); //$NON-NLS-1$
        if (value != null)
        {
            o.add("value", value); //$NON-NLS-1$
        }
        return o;
    }

    private static JsonObject stringProp(String name, String value)
    {
        return prop(name, new JsonPrimitive(value));
    }

    private static JsonObject boolProp(String name, boolean value)
    {
        return prop(name, new JsonPrimitive(value));
    }

    private static JsonObject numberProp(String name, Number value)
    {
        return prop(name, new JsonPrimitive(value));
    }

    private static PredefinedWriter.ItemProps parse(List<JsonObject> properties, boolean isModify)
    {
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(properties, isModify, props);
        assertNull("parseProperties must succeed: " + err, err); //$NON-NLS-1$
        return props;
    }

    private static String fromCp(int... cps)
    {
        return new String(cps, 0, cps.length);
    }

    /** A minimal {@code {types:[{kind}]}} value-type spec, the shape {@code valueType}/{@code type} takes. */
    private static JsonObject typeSpec(String kind)
    {
        JsonObject item = new JsonObject();
        item.addProperty("kind", kind); //$NON-NLS-1$
        JsonArray types = new JsonArray();
        types.add(item);
        JsonObject spec = new JsonObject();
        spec.add("types", types); //$NON-NLS-1$
        return spec;
    }

    // ==================== parseRef (FQN grammar) ====================

    @Test
    public void testParseRefRecognizesCatalog()
    {
        PredefinedWriter.PredefinedRef ref = PredefinedWriter.parseRef("Catalog.Products.Predefined.Blue"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("Catalog", ref.ownerType); //$NON-NLS-1$
        assertEquals("Products", ref.ownerName); //$NON-NLS-1$
        assertEquals("Blue", ref.itemName); //$NON-NLS-1$
        assertEquals("Catalog.Products", ref.ownerFqn()); //$NON-NLS-1$
    }

    @Test
    public void testParseRefRecognizesChartOfCharacteristicTypes()
    {
        PredefinedWriter.PredefinedRef ref =
            PredefinedWriter.parseRef("ChartOfCharacteristicTypes.Properties.Predefined.Weight"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("ChartOfCharacteristicTypes", ref.ownerType); //$NON-NLS-1$
        assertEquals("Properties", ref.ownerName); //$NON-NLS-1$
        assertEquals("Weight", ref.itemName); //$NON-NLS-1$
    }

    @Test
    public void testParseRefAcceptsRussianPredefinedToken()
    {
        // "Предопределенные" - the yo-normalized ('е') spelling of the predefined-items node.
        String ruPredefined = fromCp(0x041f, 0x0440, 0x0435, 0x0434, 0x043e, 0x043f, 0x0440, 0x0435, 0x0434,
            0x0435, 0x043b, 0x0435, 0x043d, 0x043d, 0x044b, 0x0435);
        PredefinedWriter.PredefinedRef ref =
            PredefinedWriter.parseRef("Catalog.Products." + ruPredefined + ".Blue"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("the Russian Predefined token must be recognized", ref); //$NON-NLS-1$
        assertEquals("Blue", ref.itemName); //$NON-NLS-1$
    }

    @Test
    public void testParseRefAcceptsYoSpelledRussianPredefinedToken()
    {
        // "Предопределённые" - the NATURAL 'ё' spelling a Russian caller types (index 11 is 'ё',
        // U+0451, where the normalized constant carries 'е'). It must be recognized too - otherwise
        // parseRef returns null and the predefined branch is silently skipped.
        String ruPredefinedYo = fromCp(0x041f, 0x0440, 0x0435, 0x0434, 0x043e, 0x043f, 0x0440, 0x0435,
            0x0434, 0x0435, 0x043b, 0x0451, 0x043d, 0x043d, 0x044b, 0x0435);
        PredefinedWriter.PredefinedRef ref =
            PredefinedWriter.parseRef("Catalog.Products." + ruPredefinedYo + ".Blue"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("the 'yo'-spelled Russian Predefined token must be recognized", ref); //$NON-NLS-1$
        assertEquals("Blue", ref.itemName); //$NON-NLS-1$
    }

    @Test
    public void testParseRefRejectsMisplacedYoInRussianToken()
    {
        // "Прёдопределенные" - a MISSPELLING with 'ё' at index 2 (not the valid index 11). Only the two
        // real spellings are accepted; a blanket yo-normalization would wrongly classify this as the
        // predefined kind token and route the FQN into the predefined dispatch branch.
        String misplaced = fromCp(0x041f, 0x0440, 0x0451, 0x0434, 0x043e, 0x043f, 0x0440, 0x0435, 0x0434,
            0x0435, 0x043b, 0x0435, 0x043d, 0x043d, 0x044b, 0x0435);
        assertNull("a 'ё' misplaced onto a different 'е' position must NOT be recognized", //$NON-NLS-1$
            PredefinedWriter.parseRef("Catalog.Products." + misplaced + ".Blue")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testParseRefIsCaseInsensitive()
    {
        assertNotNull(PredefinedWriter.parseRef("Catalog.Products.PREDEFINED.Blue")); //$NON-NLS-1$
        assertNotNull(PredefinedWriter.parseRef("Catalog.Products.predefined.Blue")); //$NON-NLS-1$
    }

    @Test
    public void testParseRefRejectsWrongArity()
    {
        assertNull(PredefinedWriter.parseRef("Catalog.Products")); //$NON-NLS-1$
        assertNull(PredefinedWriter.parseRef("Catalog.Products.Predefined.Blue.Extra")); //$NON-NLS-1$
        assertNull(PredefinedWriter.parseRef(null));
        assertNull(PredefinedWriter.parseRef("")); //$NON-NLS-1$
    }

    @Test
    public void testParseRefRejectsNonPredefinedKindToken()
    {
        // A normal mdclass member FQN (Attribute at position 2) must NOT be misread as a predefined item.
        assertNull(PredefinedWriter.parseRef("Catalog.Products.Attribute.Weight")); //$NON-NLS-1$
    }

    // ==================== owner-type support gate ====================

    @Test
    public void testUnsupportedOwnerTypeErrorNullForSupportedOwners()
    {
        assertNull(PredefinedWriter.unsupportedOwnerTypeError("Catalog")); //$NON-NLS-1$
        assertNull(PredefinedWriter.unsupportedOwnerTypeError("ChartOfCharacteristicTypes")); //$NON-NLS-1$
        // Bilingual: the Russian Catalog token resolves the same way (only the TYPE token is bilingual).
        String ruCatalog = fromCp(0x0421, 0x043f, 0x0440, 0x0430, 0x0432, 0x043e, 0x0447, 0x043d, 0x0438, 0x043a);
        assertNull(PredefinedWriter.unsupportedOwnerTypeError(ruCatalog));
    }

    @Test
    public void testUnsupportedOwnerTypeErrorNullForChartOfAccounts()
    {
        // Issue #296 phase 3: a ChartOfAccounts owner IS now supported (predefined accounts with
        // accountType / offBalance / order / accountingFlags / extDimensionTypes / childItems), so the
        // owner-type gate no longer defers - it returns null (supported), in lockstep with the create /
        // modify / get_metadata_details / delete callers admitting the owner. See
        // PredefinedWriterChartOfAccountsTest for the per-property guards and parsers.
        assertNull(PredefinedWriter.unsupportedOwnerTypeError("ChartOfAccounts")); //$NON-NLS-1$
    }

    @Test
    public void testUnsupportedOwnerTypeErrorNullForChartOfCalculationTypes()
    {
        // Issue #296 phase 2: a ChartOfCalculationTypes owner IS now supported (flat predefined calc
        // types with base / displaced / leading references and actionPeriodIsBase), so the gate returns
        // null instead of the old "not yet supported" deferral. See
        // PredefinedWriterChartOfCalculationTypesTest for the per-property guards and parsers.
        assertNull(PredefinedWriter.unsupportedOwnerTypeError("ChartOfCalculationTypes")); //$NON-NLS-1$
    }

    @Test
    public void testUnsupportedOwnerTypeErrorRejectsOtherKnownType()
    {
        // 'Document.X.Predefined.Y' - a recognized metadata type that simply has no predefined items.
        String err = PredefinedWriter.unsupportedOwnerTypeError("Document"); //$NON-NLS-1$
        assertNotNull(err);
        assertTrue("must say it does not have predefined items", //$NON-NLS-1$
            err.contains("does not have predefined items")); //$NON-NLS-1$
    }

    @Test
    public void testUnsupportedOwnerTypeErrorRejectsUnknownType()
    {
        String err = PredefinedWriter.unsupportedOwnerTypeError("NotAType"); //$NON-NLS-1$
        assertNotNull(err);
        assertTrue("must echo the bad token", err.contains("NotAType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(err.contains("Unknown metadata type")); //$NON-NLS-1$
    }

    // ==================== properties parsing ====================

    @Test
    public void testParsePropertiesDescription()
    {
        PredefinedWriter.ItemProps props = parse(List.of(stringProp("description", "Blue color")), false); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(props.descriptionSet);
        assertEquals("Blue color", props.description); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesDescriptionRejectsNonString()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(List.of(numberProp("description", 5)), false, out); //$NON-NLS-1$
        assertNotNull(err);
        assertTrue(err.contains("must be a JSON string")); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesCodeCapturesRawElement()
    {
        PredefinedWriter.ItemProps props = parse(List.of(stringProp("code", "00007")), false); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(props.codeSet);
        assertEquals("00007", props.code.getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesIsFolderStrictBoolean()
    {
        PredefinedWriter.ItemProps props = parse(List.of(boolProp("isFolder", true)), false); //$NON-NLS-1$
        assertTrue(props.isFolderSet);
        assertEquals(Boolean.TRUE, props.isFolder);

        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(List.of(stringProp("isFolder", "true")), false, out); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a JSON string 'true' must be rejected for isFolder (strict boolean)", err); //$NON-NLS-1$
        assertTrue(err.contains("JSON boolean")); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesParentIsANestingOnCreateAndAMoveOnModify()
    {
        PredefinedWriter.ItemProps createProps = parse(List.of(stringProp("parent", "Colors")), false); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Colors", createProps.parentName); //$NON-NLS-1$
        assertFalse(createProps.parentSet);

        PredefinedWriter.ItemProps moveProps = parse(List.of(stringProp("parent", " Colors ")), true); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(moveProps.parentSet);
        assertEquals("Colors", moveProps.parentName); //$NON-NLS-1$

        for (JsonObject toTop : List.of(prop("parent", null), prop("parent", JsonNull.INSTANCE), //$NON-NLS-1$ //$NON-NLS-2$
            stringProp("parent", ""))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            PredefinedWriter.ItemProps top = parse(List.of(toTop), true);
            assertTrue(top.parentSet);
            assertNull("an empty parent moves the item to the top level", top.parentName); //$NON-NLS-1$
        }

        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(List.of(numberProp("parent", 1)), true, out); //$NON-NLS-1$
        assertNotNull("a non-string parent must be refused", err); //$NON-NLS-1$
        assertTrue(err.contains("'parent' must be a JSON string")); //$NON-NLS-1$
        assertFalse(out.parentSet);
    }

    @Test
    public void testParsePropertiesNameAlwaysRefused()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String errCreate = PredefinedProperties.parseProperties(List.of(stringProp("name", "NewName")), false, //$NON-NLS-1$ //$NON-NLS-2$
            out);
        assertNotNull(errCreate);
        assertTrue(errCreate.contains("Rename it with rename_metadata_object")); //$NON-NLS-1$

        String errModify = PredefinedProperties.parseProperties(List.of(stringProp("name", "NewName")), true, //$NON-NLS-1$ //$NON-NLS-2$
            out);
        assertNotNull(errModify);
        assertTrue(errModify.contains("Rename it with rename_metadata_object")); //$NON-NLS-1$
        assertTrue(errModify.contains("keeps the item's UUID")); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesIdIsAStructuredRefusal()
    {
        String err = PredefinedProperties.parseProperties(List.of(stringProp("id", "x")), false, //$NON-NLS-1$ //$NON-NLS-2$
            new PredefinedWriter.ItemProps());
        assertTrue(err, com.ditrix.edt.mcp.server.protocol.ToolResult.isErrorPayload(err));
        assertTrue(err, err.contains("read-only predefined item identifier")); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesUnknownPropertyRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(List.of(stringProp("bogus", "x")), false, out); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(err);
        assertTrue(err.contains("'bogus'")); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesEmptyNameRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        JsonObject entry = new JsonObject();
        entry.add("value", new JsonPrimitive("x")); //$NON-NLS-1$ //$NON-NLS-2$
        String err = PredefinedProperties.parseProperties(List.of(entry), false, out);
        assertNotNull(err);
        assertTrue(err.contains("non-empty 'name'")); //$NON-NLS-1$
    }

    // ==================== create: top-level, into a folder, duplicates, parent errors ====================

    @Test
    public void testCreateTopLevelSetsIdAndDefaultsDescriptionToName()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$

        assertFalse(result.isError());
        assertNotNull("id must be assigned (MANDATORY)", result.item.getId()); //$NON-NLS-1$
        assertEquals("Blue", result.item.getName()); //$NON-NLS-1$
        assertEquals("description defaults to the name when omitted", "Blue", result.item.getDescription()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("code omitted -> left UNSET, never invented", PredefinedDisplay.displayCode(result.item)); //$NON-NLS-1$

        PredefinedItem found = PredefinedLookup.findByName(catalog, "blue"); //$NON-NLS-1$
        assertNotNull("find is case-insensitive", found); //$NON-NLS-1$
        assertEquals(result.item, found);
    }

    @Test
    public void testCreateWithExplicitDescriptionAndIsFolder()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.description = "All colors"; //$NON-NLS-1$
        props.descriptionSet = true;
        props.isFolder = true;
        props.isFolderSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Group", props, false); //$NON-NLS-1$
        assertFalse(result.isError());
        assertEquals("All colors", result.item.getDescription()); //$NON-NLS-1$
        assertTrue(PredefinedContainers.isFolder(result.item));
    }

    @Test
    public void testCreateIntoFolderAppendsToFolderContent()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps childProps = new PredefinedWriter.ItemProps();
        childProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.WriteResult child = PredefinedWriter.create(catalog, "Red", childProps, false); //$NON-NLS-1$

        assertFalse(child.isError());
        PredefinedLookup.ItemLookup lookup = PredefinedLookup.lookup(catalog, "Red"); //$NON-NLS-1$
        assertNotNull(lookup);
        assertEquals("Warm", lookup.parentName); //$NON-NLS-1$
        // Recursive find reaches the nested child directly by name, without needing its parent path.
        assertNotNull(PredefinedLookup.findByName(catalog, "Red")); //$NON-NLS-1$
    }

    @Test
    public void testCreateDuplicateExactIsRejected()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        // Lower-case 'blue' must be caught too (the check is case-insensitive).
        PredefinedWriter.WriteResult dup =
            PredefinedWriter.create(catalog, "blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        assertTrue(dup.isError());
        assertTrue(dup.error.contains("already exists")); //$NON-NLS-1$
    }

    @Test
    public void testCreateDuplicateWithExpectedNotExistsReportsStaleSnapshot()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.WriteResult dup =
            PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), true); //$NON-NLS-1$
        assertTrue(dup.isError());
        assertTrue(dup.error.contains("Precondition failed")); //$NON-NLS-1$
        assertTrue(dup.error.contains("stale")); //$NON-NLS-1$
    }

    @Test
    public void testCreateYoVariantIsNotADuplicate()
    {
        // "Мёд" (yo) vs "Мед" (ye) - the duplicate check is EXACT (no yo-fallback, #291 lesson): these
        // are different strings, so creating the second must NOT be rejected as a duplicate of the first.
        Catalog catalog = newCatalog("Foods"); //$NON-NLS-1$
        String yo = fromCp(0x041c, 0x0451, 0x0434); // Мёд
        String ye = fromCp(0x041c, 0x0435, 0x0434); // Мед
        PredefinedWriter.WriteResult first = PredefinedWriter.create(catalog, yo, new PredefinedWriter.ItemProps(),
            false);
        PredefinedWriter.WriteResult second = PredefinedWriter.create(catalog, ye,
            new PredefinedWriter.ItemProps(), false);

        assertFalse(first.isError());
        assertFalse("a yo/ye spelling variant must NOT be treated as a duplicate", second.isError()); //$NON-NLS-1$
        assertNotNull(PredefinedLookup.findByName(catalog, yo));
        assertNotNull(PredefinedLookup.findByName(catalog, ye));
    }

    @Test
    public void testFindByNameExactDoesNotFallBackToTheOtherYoSpelling()
    {
        // The lenient findByName exists so a read can reach the object whichever way it is spelled.
        // findByNameExact is the primitive for a caller that enumerates spellings ITSELF: it must
        // answer only for the literal name, or that caller stops on the wrong item.
        Catalog catalog = newCatalog("Foods"); //$NON-NLS-1$
        String yo = fromCp(0x041c, 0x0451, 0x0434); // Мёд
        String ye = fromCp(0x041c, 0x0435, 0x0434); // Мед
        PredefinedWriter.create(catalog, ye, new PredefinedWriter.ItemProps(), false);

        assertNotNull("the lenient lookup still reaches the stored item", //$NON-NLS-1$
            PredefinedLookup.findByName(catalog, yo));
        assertNull("the exact lookup must not answer for the other yo spelling", //$NON-NLS-1$
            PredefinedLookup.findByNameExact(catalog, yo));
        assertNotNull("the exact lookup still finds the name as stored", //$NON-NLS-1$
            PredefinedLookup.findByNameExact(catalog, ye));
    }

    @Test
    public void testCreateParentNotFoundIsRejected()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.parentName = "NoSuchFolder"; //$NON-NLS-1$
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("Parent predefined item (folder) not found")); //$NON-NLS-1$
    }

    @Test
    public void testCreateParentNotAFolderIsRejected()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        // "Blue" is a plain (non-folder) item.
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.parentName = "Blue"; //$NON-NLS-1$
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Navy", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("is not a folder")); //$NON-NLS-1$
    }

    @Test
    public void testCreateOnUnsupportedOwnerObjectIsRejected()
    {
        Document doc = MdClassFactory.eINSTANCE.createDocument();
        doc.setName("Order"); //$NON-NLS-1$
        PredefinedWriter.WriteResult result =
            PredefinedWriter.create(doc, "X", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("does not support predefined items")); //$NON-NLS-1$
    }

    // ==================== code value building ====================

    @Test
    public void testCatalogStringCodeBuildsStringValue()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 9); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("00001"); //$NON-NLS-1$
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertFalse(result.isError());
        assertEquals("00001", PredefinedDisplay.displayCode(result.item)); //$NON-NLS-1$
    }

    @Test
    public void testCatalogStringCodeTooLongIsRejected()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 3); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("TooLong"); //$NON-NLS-1$
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("codeLength")); //$NON-NLS-1$
    }

    @Test
    public void testCatalogStringCodeRejectsJsonNumber()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 9); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(42);
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("must be a JSON string")); //$NON-NLS-1$
    }

    @Test
    public void testCatalogNumberCodeBuildsNumberValue()
    {
        Catalog catalog = newNumberCodeCatalog("Colors", 4); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(42);
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertFalse(result.isError());
        assertEquals("42", PredefinedDisplay.displayCode(result.item)); //$NON-NLS-1$
    }

    @Test
    public void testCatalogNumberCodeTooManyDigitsIsRejected()
    {
        Catalog catalog = newNumberCodeCatalog("Colors", 2); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(123);
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("codeLength")); //$NON-NLS-1$
    }

    @Test
    public void testCatalogNumberCodeRejectsJsonString()
    {
        Catalog catalog = newNumberCodeCatalog("Colors", 4); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("42"); //$NON-NLS-1$
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("must be a JSON number")); //$NON-NLS-1$
    }

    @Test
    public void testCharacteristicTypesCodeIsPlainString()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("W001"); //$NON-NLS-1$
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$
        assertFalse(result.isError());
        assertEquals("W001", PredefinedDisplay.displayCode(result.item)); //$NON-NLS-1$
    }

    @Test
    public void testCharacteristicTypesCodeRejectsJsonNumber()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(1);
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("must be a JSON string")); //$NON-NLS-1$
    }

    @Test
    public void testCharacteristicTypesCodeTooLongIsRejected()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 2); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive("TooLong"); //$NON-NLS-1$
        props.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("codeLength")); //$NON-NLS-1$
    }

    // ==================== modify ====================

    @Test
    public void testModifyDescriptionAndCode()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 9); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.description = "Sky blue"; //$NON-NLS-1$
        mod.descriptionSet = true;
        mod.code = new JsonPrimitive("00099"); //$NON-NLS-1$
        mod.codeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "Blue", mod); //$NON-NLS-1$
        assertFalse(result.isError());
        assertEquals("Sky blue", result.item.getDescription()); //$NON-NLS-1$
        assertEquals("00099", PredefinedDisplay.displayCode(result.item)); //$NON-NLS-1$
    }

    @Test
    public void testModifyCodeToJsonNullClearsIt()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 9); //$NON-NLS-1$
        PredefinedWriter.ItemProps createProps = new PredefinedWriter.ItemProps();
        createProps.code = new JsonPrimitive("00001"); //$NON-NLS-1$
        createProps.codeSet = true;
        PredefinedWriter.create(catalog, "Blue", createProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.code = JsonNull.INSTANCE;
        mod.codeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "Blue", mod); //$NON-NLS-1$
        assertFalse(result.isError());
        assertNull(PredefinedDisplay.displayCode(result.item));
    }

    @Test
    public void testModifyFolderToItemRejectedWhenChildrenExist()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps childProps = new PredefinedWriter.ItemProps();
        childProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Red", childProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.isFolder = false;
        mod.isFolderSet = true;
        mod.descriptionSet = true;
        mod.description = "Changed"; //$NON-NLS-1$
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "Warm", mod); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("child item(s)")); //$NON-NLS-1$
        assertEquals("Warm", PredefinedLookup.findByName(catalog, "Warm").getDescription()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(PredefinedContainers.isFolder(PredefinedLookup.findByName(catalog, "Warm"))); //$NON-NLS-1$
    }

    @Test
    public void testModifyFolderToItemAllowedWhenEmpty()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Empty", folderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.isFolder = false;
        mod.isFolderSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "Empty", mod); //$NON-NLS-1$
        assertFalse(result.isError());
        assertFalse(PredefinedContainers.isFolder(result.item));
    }

    @Test
    public void testModifyNotFoundReturnsError()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.descriptionSet = true;
        mod.description = "x"; //$NON-NLS-1$
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "NoSuchItem", mod); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("not found")); //$NON-NLS-1$
    }

    // ==================== delete: preview + confirm, leaf + folder cascade ====================

    @Test
    public void testDeletePreviewLeafItem()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.DeletePreview preview = PredefinedWriter.preview(catalog, "Blue"); //$NON-NLS-1$
        assertTrue(preview.found);
        assertFalse(preview.isFolder);
        assertEquals(0, preview.descendantCount);
    }

    @Test
    public void testDeletePreviewFolderCountsAllDescendants()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps nestedFolderProps = new PredefinedWriter.ItemProps();
        nestedFolderProps.isFolder = true;
        nestedFolderProps.isFolderSet = true;
        nestedFolderProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Reds", nestedFolderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps leafProps = new PredefinedWriter.ItemProps();
        leafProps.parentName = "Reds"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Crimson", leafProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps directChildProps = new PredefinedWriter.ItemProps();
        directChildProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Orange", directChildProps, false); //$NON-NLS-1$

        // Warm -> Reds -> Crimson, and Warm -> Orange: 3 descendants total.
        PredefinedWriter.DeletePreview preview = PredefinedWriter.preview(catalog, "Warm"); //$NON-NLS-1$
        assertTrue(preview.found);
        assertTrue(preview.isFolder);
        assertEquals(3, preview.descendantCount);
    }

    @Test
    public void testDeletePreviewNotFound()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.DeletePreview preview = PredefinedWriter.preview(catalog, "NoSuchItem"); //$NON-NLS-1$
        assertFalse(preview.found);
    }

    @Test
    public void testDeleteLeafRemovesFromContainerList()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Red", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.WriteResult result = PredefinedWriter.delete(catalog, "Blue"); //$NON-NLS-1$
        assertFalse(result.isError());
        assertNull(PredefinedLookup.findByName(catalog, "Blue")); //$NON-NLS-1$
        assertNotNull("the sibling must survive", PredefinedLookup.findByName(catalog, "Red")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testDeleteFolderCascadesChildren()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps childProps = new PredefinedWriter.ItemProps();
        childProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Red", childProps, false); //$NON-NLS-1$

        PredefinedWriter.WriteResult result = PredefinedWriter.delete(catalog, "Warm"); //$NON-NLS-1$
        assertFalse(result.isError());
        assertNull(PredefinedLookup.findByName(catalog, "Warm")); //$NON-NLS-1$
        assertNull("a folder delete must cascade its children", //$NON-NLS-1$
            PredefinedLookup.findByName(catalog, "Red")); //$NON-NLS-1$
    }

    @Test
    public void testDeleteNotFoundReturnsError()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.WriteResult result = PredefinedWriter.delete(catalog, "NoSuchItem"); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("not found")); //$NON-NLS-1$
    }

    // ==================== listAll (get_metadata_details owner-level rendering) ====================

    @Test
    public void testListAllFlattensItemsAndContentInDocumentOrder()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps childProps = new PredefinedWriter.ItemProps();
        childProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Red", childProps, false); //$NON-NLS-1$

        List<PredefinedTree.ItemRow> rows = PredefinedTree.listAll(catalog);
        assertEquals(3, rows.size());
        assertEquals("Blue", rows.get(0).name); //$NON-NLS-1$
        assertEquals(0, rows.get(0).depth);
        assertNull(rows.get(0).parentName);
        assertEquals("Warm", rows.get(1).name); //$NON-NLS-1$
        assertTrue(rows.get(1).isFolder);
        assertEquals("Red", rows.get(2).name); //$NON-NLS-1$
        assertEquals(1, rows.get(2).depth);
        assertEquals("Warm", rows.get(2).parentName); //$NON-NLS-1$
    }

    @Test
    public void testListAllEmptyWhenNoPredefinedContent()
    {
        Catalog catalog = newCatalog("Empty"); //$NON-NLS-1$
        assertTrue(PredefinedTree.listAll(catalog).isEmpty());
    }

    // ---- a helper regression: countDescendants on a leaf item is 0, on a folder tallies the subtree ----

    @Test
    public void testCountDescendantsOfLeafIsZero()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.WriteResult leaf =
            PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        assertEquals(0, PredefinedTree.countDescendants(leaf.item));
    }

    // ==================== strict-value hardening (codex round 1) ====================

    /** On CREATE, a 'code' entry with NO 'value' key is malformed - there is nothing to clear (a
     *  missing/null value on MODIFY instead clears; see testModifyCodeMissingValueClearsIt). */
    @Test
    public void testParsePropertiesCodeWithoutValueRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(List.of(prop("code", null)), false, out); //$NON-NLS-1$
        assertNotNull("a 'code' entry with no 'value' must be rejected, not treated as a clear", err); //$NON-NLS-1$
        assertTrue(err.contains("needs a 'value'")); //$NON-NLS-1$
        assertFalse(out.codeSet);
    }

    /** A 'description' with a missing or JSON-null value is a type error, never an implicit default. */
    @Test
    public void testParsePropertiesDescriptionMissingOrNullValueRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String errMissing = PredefinedProperties.parseProperties(List.of(prop("description", null)), false, out); //$NON-NLS-1$
        assertNotNull(errMissing);
        assertTrue(errMissing.contains("must be a JSON string")); //$NON-NLS-1$

        String errNull =
            PredefinedProperties.parseProperties(List.of(prop("description", JsonNull.INSTANCE)), false, out); //$NON-NLS-1$
        assertNotNull(errNull);
        assertTrue(errNull.contains("must be a JSON string")); //$NON-NLS-1$
    }

    /** 'parent' must be a non-empty JSON string - a number/null/empty value is a type error. */
    @Test
    public void testParsePropertiesParentStrictString()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String errNumber = PredefinedProperties.parseProperties(List.of(numberProp("parent", 5)), false, out); //$NON-NLS-1$
        assertNotNull("a numeric 'parent' must be rejected, not string-coerced", errNumber); //$NON-NLS-1$
        assertTrue(errNumber.contains("non-empty JSON string")); //$NON-NLS-1$

        String errNull =
            PredefinedProperties.parseProperties(List.of(prop("parent", JsonNull.INSTANCE)), false, out); //$NON-NLS-1$
        assertNotNull("a JSON-null 'parent' must be rejected, not silently top-level", errNull); //$NON-NLS-1$

        String errEmpty = PredefinedProperties.parseProperties(List.of(stringProp("parent", " ")), false, out); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a blank 'parent' must be rejected (omit it for a top-level item)", errEmpty); //$NON-NLS-1$
    }

    /** An explicitly supplied EMPTY description is honored, on create and on modify - only an
     *  OMITTED description defaults to the Name. */
    @Test
    public void testExplicitEmptyDescriptionHonored()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 9); //$NON-NLS-1$
        PredefinedWriter.ItemProps createProps = new PredefinedWriter.ItemProps();
        createProps.description = ""; //$NON-NLS-1$
        createProps.descriptionSet = true;
        PredefinedWriter.WriteResult created =
            PredefinedWriter.create(catalog, "Blue", createProps, false); //$NON-NLS-1$
        assertFalse(created.isError());
        assertEquals("", created.item.getDescription()); //$NON-NLS-1$

        PredefinedWriter.ItemProps modBack = new PredefinedWriter.ItemProps();
        modBack.description = "Sky"; //$NON-NLS-1$
        modBack.descriptionSet = true;
        PredefinedWriter.modify(catalog, "Blue", modBack); //$NON-NLS-1$

        PredefinedWriter.ItemProps modEmpty = new PredefinedWriter.ItemProps();
        modEmpty.description = ""; //$NON-NLS-1$
        modEmpty.descriptionSet = true;
        PredefinedWriter.WriteResult modified = PredefinedWriter.modify(catalog, "Blue", modEmpty); //$NON-NLS-1$
        assertFalse(modified.isError());
        assertEquals("", modified.item.getDescription()); //$NON-NLS-1$
    }

    // ==================== numeric-code hardening: no materialization, integer-only ====================

    /** An absurd exponent (1e100000000) is rejected via digit-count MATH - the value is never
     *  expanded (toBigInteger/toPlainString would turn this tiny request into a gigabyte). Completes
     *  instantly on both a bounded and an unlimited (codeLength=0) catalog. */
    @Test
    public void testNumericCodeHugeExponentRejectedWithoutMaterializing()
    {
        JsonPrimitive huge = new JsonPrimitive(new BigDecimal("1E+100000000")); //$NON-NLS-1$
        for (int codeLength : new int[] { 5, 0 })
        {
            Catalog catalog = newNumberCodeCatalog("Codes" + codeLength, codeLength); //$NON-NLS-1$
            PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
            props.code = huge;
            props.codeSet = true;
            PredefinedWriter.WriteResult result =
                PredefinedWriter.create(catalog, "Big" + codeLength, props, false); //$NON-NLS-1$
            assertTrue("codeLength=" + codeLength + " must reject the huge exponent", result.isError()); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result.error.contains("digit(s)")); //$NON-NLS-1$
        }
    }

    /** An exponent past BigDecimal's int scale is valid JSON, so it is the caller's refusal, not a crash. */
    @Test
    public void testNumericCodeExponentOutOfBigDecimalRangeIsARefusal()
    {
        Catalog catalog = newNumberCodeCatalog("Codes", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = com.google.gson.JsonParser.parseString("1e2147483648"); //$NON-NLS-1$
        props.codeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Overflow", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error, result.error.contains("out of range")); //$NON-NLS-1$
    }

    /** A fractional numeric code is rejected - a catalog code is an integer. */
    @Test
    public void testNumericCodeFractionalRejected()
    {
        Catalog catalog = newNumberCodeCatalog("Codes", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(new BigDecimal("1.5")); //$NON-NLS-1$
        props.codeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Half", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("fractional")); //$NON-NLS-1$
    }

    /** A negative numeric code is rejected. */
    @Test
    public void testNumericCodeNegativeRejected()
    {
        Catalog catalog = newNumberCodeCatalog("Codes", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(new BigDecimal("-7")); //$NON-NLS-1$
        props.codeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Neg", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("negative")); //$NON-NLS-1$
    }

    // ==================== iterative walks: deep nesting must not overflow the stack ====================

    /** A 10000-deep hand-built chain is walked ITERATIVELY by find/list/count - no recursion, no
     *  {@link StackOverflowError} (a recursive walk overflows at roughly this depth). */
    @Test
    public void testDeepNestingWalksIteratively()
    {
        Catalog catalog = newFolderCatalog("Deep"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.WriteResult root = PredefinedWriter.create(catalog, "N0", folderProps, false); //$NON-NLS-1$
        CatalogPredefinedItem cursor = (CatalogPredefinedItem)root.item;
        for (int i = 1; i <= 10_000; i++)
        {
            CatalogPredefinedItem next = MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
            next.setName("N" + i); //$NON-NLS-1$
            next.setIsFolder(true);
            cursor.getContent().add(next);
            cursor = next;
        }

        assertNotNull(PredefinedLookup.findByName(catalog, "N10000")); //$NON-NLS-1$
        assertEquals(10_001, PredefinedTree.listAll(catalog).size());
        assertEquals(10_000, PredefinedTree.countDescendants(root.item));
        assertEquals(10_000, PredefinedWriter.preview(catalog, "N0").descendantCount); //$NON-NLS-1$
    }

    /** The delete preview lists EVERY cascaded descendant as a {name, kind} row, in DOCUMENT
     *  (depth-first, pre-order) order. The fixture BRANCHES - a nested grandchild followed by a
     *  second direct child - so a breadth-first walk (Reds, Blue, Crimson) or sibling reordering
     *  would fail the exact sequence asserted here; a single chain could not tell them apart. */
    @Test
    public void testPreviewListsCascadedDescendantsDepthFirst()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps subFolderProps = new PredefinedWriter.ItemProps();
        subFolderProps.isFolder = true;
        subFolderProps.isFolderSet = true;
        subFolderProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Reds", subFolderProps, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps leafProps = new PredefinedWriter.ItemProps();
        leafProps.parentName = "Reds"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Crimson", leafProps, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps secondChildProps = new PredefinedWriter.ItemProps();
        secondChildProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", secondChildProps, false); //$NON-NLS-1$

        PredefinedWriter.DeletePreview preview = PredefinedWriter.preview(catalog, "Warm"); //$NON-NLS-1$
        assertEquals(3, preview.descendants.size());
        assertEquals("Reds", preview.descendants.get(0)[0]); //$NON-NLS-1$
        assertEquals("CatalogPredefinedItem", preview.descendants.get(0)[1]); //$NON-NLS-1$
        assertEquals("Crimson", preview.descendants.get(1)[0]); //$NON-NLS-1$
        assertEquals("Blue", preview.descendants.get(2)[0]); //$NON-NLS-1$
    }

    /** A JSON-null 'code' at CREATE is refused - there is nothing to clear (null-clearing is a
     *  modify_metadata concept); omitting the property is the way to leave the code unset. */
    @Test
    public void testCreateCodeJsonNullRejected()
    {
        Catalog catalog = newStringCodeCatalog("Colors", 9); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = JsonNull.INSTANCE;
        props.codeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("cannot be JSON null at create")); //$NON-NLS-1$
        assertNull("the refused create must not leave a half-attached item", //$NON-NLS-1$
            PredefinedLookup.findByName(catalog, "Blue")); //$NON-NLS-1$
    }

    /** A ZERO code with a pathological positive scale (0e-1000000000) is stored NORMALIZED - the
     *  display code renders "0", never a billion-character plain-string expansion. */
    @Test
    public void testNumericCodeZeroWithHugeScaleStoredNormalized()
    {
        Catalog catalog = newNumberCodeCatalog("Codes", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.code = new JsonPrimitive(new BigDecimal("0e-1000000000")); //$NON-NLS-1$
        props.codeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Zero", props, false); //$NON-NLS-1$
        assertFalse("an integer-valued zero must be accepted: " + result.error, result.isError()); //$NON-NLS-1$
        assertEquals("0", PredefinedDisplay.displayCode(result.item)); //$NON-NLS-1$
    }

    // ==================== yo-fallback lookup (codex round on #296) ====================
    // create_metadata normalizes a new item's Name 'ё'->'е'; the writer's READ/MODIFY/DELETE lookups
    // must then find the stored (normalized) item when a caller re-types the original 'ё' spelling.
    // Fixtures store the NORMALIZED ('е') Name (as the tool would) and look it up with the 'ё' spelling.

    /** findByName / lookup resolve a stored 'е'-name item when queried with the original 'ё' spelling. */
    @Test
    public void testLookupYoFallbackFindsNormalizedItem()
    {
        Catalog catalog = newStringCodeCatalog("Foods", 9); //$NON-NLS-1$
        String ye = fromCp(0x041c, 0x0435, 0x0434); // "Мед" - the stored, normalized Name
        String yo = fromCp(0x041c, 0x0451, 0x0434); // "Мёд" - the caller's original spelling
        PredefinedWriter.create(catalog, ye, new PredefinedWriter.ItemProps(), false);

        assertNotNull("exact spelling must resolve", PredefinedLookup.findByName(catalog, ye)); //$NON-NLS-1$
        assertNotNull("the original 'yo' spelling must resolve via the fallback", //$NON-NLS-1$
            PredefinedLookup.findByName(catalog, yo));
        assertNotNull("lookup() must apply the same fallback", PredefinedLookup.lookup(catalog, yo)); //$NON-NLS-1$
    }

    /** modify addressed by the original 'ё' spelling mutates the stored 'е'-name item. */
    @Test
    public void testModifyYoFallbackHitsNormalizedItem()
    {
        Catalog catalog = newStringCodeCatalog("Foods", 9); //$NON-NLS-1$
        String ye = fromCp(0x041c, 0x0435, 0x0434); // "Мед"
        String yo = fromCp(0x041c, 0x0451, 0x0434); // "Мёд"
        PredefinedWriter.create(catalog, ye, new PredefinedWriter.ItemProps(), false);

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.description = "honey"; //$NON-NLS-1$
        mod.descriptionSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, yo, mod);
        assertFalse("modify via the 'yo' spelling must hit the stored item, not fail not-found", //$NON-NLS-1$
            result.isError());
        assertEquals("honey", result.item.getDescription()); //$NON-NLS-1$
        assertEquals("the item's Name is unchanged (identity)", ye, result.item.getName()); //$NON-NLS-1$
    }

    /** preview + delete addressed by the original 'ё' spelling target the stored 'е'-name item. */
    @Test
    public void testDeleteYoFallbackHitsNormalizedItem()
    {
        Catalog catalog = newStringCodeCatalog("Foods", 9); //$NON-NLS-1$
        String ye = fromCp(0x041c, 0x0435, 0x0434); // "Мед"
        String yo = fromCp(0x041c, 0x0451, 0x0434); // "Мёд"
        PredefinedWriter.create(catalog, ye, new PredefinedWriter.ItemProps(), false);

        assertTrue("preview via the 'yo' spelling must find the item", //$NON-NLS-1$
            PredefinedWriter.preview(catalog, yo).found);
        PredefinedWriter.WriteResult result = PredefinedWriter.delete(catalog, yo);
        assertFalse("delete via the 'yo' spelling must remove the stored item", result.isError()); //$NON-NLS-1$
        assertNull("the item is gone", PredefinedLookup.findByName(catalog, ye)); //$NON-NLS-1$
    }

    /** A create-time 'parent' given in the original 'ё' spelling resolves a stored 'е'-name folder. */
    @Test
    public void testCreateParentYoFallbackResolvesNormalizedFolder()
    {
        Catalog catalog = newFolderCatalog("Foods"); //$NON-NLS-1$
        String yeFolder = fromCp(0x041c, 0x0435, 0x0434); // "Мед" - the stored, normalized folder Name
        String yoFolder = fromCp(0x041c, 0x0451, 0x0434); // "Мёд" - the caller's original spelling
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.create(catalog, yeFolder, folderProps, false);

        PredefinedWriter.ItemProps child = new PredefinedWriter.ItemProps();
        child.parentName = yoFolder; // the 'yo' spelling of the parent
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Honey", child, false); //$NON-NLS-1$
        assertFalse("parent given in the 'yo' spelling must resolve the normalized folder", //$NON-NLS-1$
            result.isError());
        PredefinedLookup.ItemLookup lookup = PredefinedLookup.lookup(catalog, "Honey"); //$NON-NLS-1$
        assertEquals("the child nests under the resolved folder", yeFolder, lookup.parentName); //$NON-NLS-1$
    }

    /** The create-time DUPLICATE check stays EXACT: the writer does NOT yo-fold it (the tool normalizes
     *  the incoming Name first, so 'ё'/'е' collision is decided BEFORE the writer; with normalizeYo=false
     *  a caller may author distinct yo-variant names - the #291 lesson). */
    @Test
    public void testCreateDuplicateCheckStaysExactAcrossYo()
    {
        Catalog catalog = newStringCodeCatalog("Foods", 9); //$NON-NLS-1$
        String ye = fromCp(0x041c, 0x0435, 0x0434); // "Мед"
        String yo = fromCp(0x041c, 0x0451, 0x0434); // "Мёд"
        PredefinedWriter.create(catalog, ye, new PredefinedWriter.ItemProps(), false);
        // Writer-level create with the 'yo' spelling is NOT rejected as a duplicate of the stored 'ye'
        // item (exact check) - the tool's normalization, not the writer, is what makes them collide.
        PredefinedWriter.WriteResult second =
            PredefinedWriter.create(catalog, yo, new PredefinedWriter.ItemProps(), false);
        assertFalse("the writer's duplicate check is exact - a yo-variant is not a duplicate", //$NON-NLS-1$
            second.isError());
    }

    // ==================== descendants() (issue #296 P1: delete_metadata's reference cascade) ==========

    @Test
    public void testDescendantsOfLeafIsEmpty()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.WriteResult leaf =
            PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        assertTrue(PredefinedTree.descendants(leaf.item).isEmpty());
    }

    @Test
    public void testDescendantsOfFolderIncludesWholeSubtree()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = true;
        folderProps.isFolderSet = true;
        PredefinedWriter.WriteResult folder = PredefinedWriter.create(catalog, "Warm", folderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps nestedFolderProps = new PredefinedWriter.ItemProps();
        nestedFolderProps.isFolder = true;
        nestedFolderProps.isFolderSet = true;
        nestedFolderProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Reds", nestedFolderProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps leafProps = new PredefinedWriter.ItemProps();
        leafProps.parentName = "Reds"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Crimson", leafProps, false); //$NON-NLS-1$

        PredefinedWriter.ItemProps directChildProps = new PredefinedWriter.ItemProps();
        directChildProps.parentName = "Warm"; //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Orange", directChildProps, false); //$NON-NLS-1$

        // Warm -> Reds -> Crimson, and Warm -> Orange: 3 descendant OBJECTS (mirrors
        // testDeletePreviewFolderCountsAllDescendants's cascade shape, but returning the items
        // themselves - what delete_metadata's reference scan needs - not just a count).
        List<PredefinedItem> descendants = PredefinedTree.descendants(folder.item);
        assertEquals(3, descendants.size());
        boolean hasReds = false;
        boolean hasCrimson = false;
        boolean hasOrange = false;
        for (PredefinedItem d : descendants)
        {
            hasReds |= "Reds".equals(d.getName()); //$NON-NLS-1$
            hasCrimson |= "Crimson".equals(d.getName()); //$NON-NLS-1$
            hasOrange |= "Orange".equals(d.getName()); //$NON-NLS-1$
        }
        assertTrue("every nested descendant must be present", hasReds && hasCrimson && hasOrange); //$NON-NLS-1$
    }

    // ==================== valueType (issue #296 P2: CCT predefined items) ==============================
    //
    // The SUCCESSFUL build (a real TypeDescription resolved via the platform type provider) needs a
    // live EDT platform and is E2E-covered (mirrors MetadataTypeBuilderTest's own documented split:
    // "the build() happy path needs the platform type provider"). What IS unit-testable here: the
    // owner-type gate (CCT only), the create-time-null / missing-context guards (all pure, before
    // MetadataTypeBuilder is ever touched), the null-CLEARS-on-modify path (also pure - it short-circuits
    // before touching Configuration/Version), and the render path (formatValueType/displayValueType)
    // once a TypeDescription IS set (built directly here with McoreFactory, bypassing the platform
    // resolver entirely - proving the getType()/setType() plumbing and the renderer, independent of how
    // the TypeDescription was produced).

    @Test
    public void testParsePropertiesAcceptsValueTypeName()
    {
        PredefinedWriter.ItemProps out = parse(List.of(prop("valueType", typeSpec("String"))), false); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(out.valueTypeSet);
        assertNotNull(out.valueType);
    }

    @Test
    public void testParsePropertiesAcceptsTypeAlias()
    {
        PredefinedWriter.ItemProps out = parse(List.of(prop("type", typeSpec("String"))), false); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the 'type' alias must be accepted the same as 'valueType'", out.valueTypeSet); //$NON-NLS-1$
    }

    @Test
    public void testParsePropertiesValueTypeWithoutValueRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(List.of(prop("valueType", null)), false, out); //$NON-NLS-1$
        assertNotNull("a 'valueType' entry with no 'value' must be rejected", err); //$NON-NLS-1$
        assertTrue(err.contains("needs a 'value'")); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeRejectedForCatalogOwnerOnCreate()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.valueType = typeSpec("String"); //$NON-NLS-1$
        props.valueTypeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue("a Catalog item must reject valueType with an actionable error", //$NON-NLS-1$
            result.error.contains("ChartOfCharacteristicTypes")); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeRejectedForCatalogOwnerOnModify()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.valueType = typeSpec("String"); //$NON-NLS-1$
        mod.valueTypeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "Blue", mod); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("ChartOfCharacteristicTypes")); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeNullAtCreateRejected()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.valueType = JsonNull.INSTANCE;
        props.valueTypeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("cannot be JSON null at create")); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeMissingVersionIsRaisedUnmarked()
    {
        // A missing platform version is a SERVER failure, not caller input: it must be RAISED
        // unmarked (so it keeps its ERROR and stack), never returned as a refusal string that the
        // calling tool would mark and demote. Still actionable, and still not an NPE.
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.valueType = typeSpec("String"); //$NON-NLS-1$
        props.valueTypeSet = true;

        IllegalStateException raised = raisedBy(() -> PredefinedWriter.create(types, "Weight", props, false)); //$NON-NLS-1$
        assertTrue(raised.getMessage(), raised.getMessage().contains("platform version")); //$NON-NLS-1$
        assertFalse("a platform failure must not be marked as a refusal", raised instanceof Refusals.Marker); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeMissingConfigurationIsRaisedUnmarked()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.valueType = typeSpec("String"); //$NON-NLS-1$
        props.valueTypeSet = true;
        props.version = Version.LATEST;

        IllegalStateException raised = raisedBy(() -> PredefinedWriter.create(types, "Weight", props, false)); //$NON-NLS-1$
        assertTrue(raised.getMessage(), raised.getMessage().contains("configuration context")); //$NON-NLS-1$
        assertFalse(raised instanceof Refusals.Marker);
    }

    @Test
    public void testValueTypeUnavailableTypeProviderIsRaisedUnmarked()
    {
        // Headlessly the platform type provider is not registered, which is exactly the platform
        // failure under test. Skip, never fake-pass, on a runtime that does register one.
        Assume.assumeTrue("the platform type provider is registered in this runtime", //$NON-NLS-1$
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, Version.LATEST) == null);
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.valueType = typeSpec("String"); //$NON-NLS-1$
        props.valueTypeSet = true;
        props.version = Version.LATEST;
        props.config = MdClassFactory.eINSTANCE.createConfiguration();

        IllegalStateException raised = raisedBy(() -> PredefinedWriter.create(types, "Weight", props, false)); //$NON-NLS-1$
        assertTrue(raised.getMessage(), raised.getMessage().contains("type provider")); //$NON-NLS-1$
        assertFalse(raised instanceof Refusals.Marker);
    }

    @Test
    public void testValueTypeBadSpecIsStillAReturnedRefusal()
    {
        // The other edge: a malformed spec IS the caller's mistake and must stay a returned refusal.
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        JsonObject badSpec = new JsonObject();
        badSpec.addProperty("types", "not-an-array"); //$NON-NLS-1$ //$NON-NLS-2$
        props.valueType = badSpec;
        props.valueTypeSet = true;
        props.version = Version.LATEST;
        props.config = MdClassFactory.eINSTANCE.createConfiguration();

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error, result.error.startsWith("Invalid 'valueType': ")); //$NON-NLS-1$
    }

    private static IllegalStateException raisedBy(Runnable call)
    {
        try
        {
            call.run();
        }
        catch (IllegalStateException e)
        {
            return e;
        }
        throw new AssertionError("expected an IllegalStateException"); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeModifyNullClearsExistingType()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.WriteResult created =
            PredefinedWriter.create(types, "Weight", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        ChartOfCharacteristicTypesPredefinedItem item =
            (ChartOfCharacteristicTypesPredefinedItem)created.item;
        // Set directly (bypassing the platform-resolving writer path) - this test targets the CLEAR,
        // which never touches MetadataTypeBuilder either way.
        item.setType(McoreFactory.eINSTANCE.createTypeDescription());
        assertNotNull("precondition: a value type is set before the clear", item.getType()); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.valueType = JsonNull.INSTANCE;
        mod.valueTypeSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(types, "Weight", mod); //$NON-NLS-1$
        assertFalse(result.isError());
        assertNull("an explicit JSON null must clear the value type", item.getType()); //$NON-NLS-1$
    }

    @Test
    public void testFormatValueTypeNullForNullOrEmptyDescription()
    {
        assertNull(PredefinedDisplay.formatValueType(null));
        TypeDescription empty = McoreFactory.eINSTANCE.createTypeDescription();
        assertNull("no types in the list -> no rendered text", PredefinedDisplay.formatValueType(empty)); //$NON-NLS-1$
    }

    @Test
    public void testDisplayValueTypeNullForCatalogItem()
    {
        // A Catalog item has NO value-type concept at all - dash-worthy null, not an error.
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.WriteResult result =
            PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        assertNull(PredefinedDisplay.displayValueType(result.item));
    }

    @Test
    public void testDisplayValueTypeRendersOnceSet()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.WriteResult result =
            PredefinedWriter.create(types, "Weight", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        ChartOfCharacteristicTypesPredefinedItem item = (ChartOfCharacteristicTypesPredefinedItem)result.item;
        assertNull("no value type until set", PredefinedDisplay.displayValueType(item)); //$NON-NLS-1$

        // A BARE (unstubbed) mock proves NOTHING here: formatValueType's fallback chain is
        // McoreUtil.getTypeName -> McoreUtil.getTypeNameRu -> typeItem.getClass().getSimpleName(), and
        // an unstubbed mock makes the first two return null - so the assertion would pass via the
        // LAST-RESORT fallback (a Mockito-generated class name like "TypeItem$MockitoMock$..." is
        // always non-null) regardless of whether the real renderer chain ever ran.
        //
        // A REAL, platform-RESOLVED TypeItem (the kind MetadataTypeBuilder builds via
        // provider.createProxy(name)) needs the live platform type provider, not available in a bare
        // unit test (see the class doc above) - so instead this stubs the mock's OWN dual-name
        // accessors (getName()/getNameRu(), inherited from DuallyNamedElement/NamedElement - a REAL
        // part of the TypeItem contract, not an artifact of mocking) with a sentinel that could only
        // reach the output if McoreUtil.getTypeName/getTypeNameRu actually read it off the item. This
        // makes the assertion depend on the renderer chain actually being invoked, not on the
        // class-name fallback: the fallback branch would render the mock's proxy class name, which
        // never contains the sentinel.
        String sentinel = "ZZZ_SENTINEL_TYPE_NAME_296"; //$NON-NLS-1$
        TypeItem stubbedTypeItem = Mockito.mock(TypeItem.class);
        Mockito.when(stubbedTypeItem.getName()).thenReturn(sentinel);
        Mockito.when(stubbedTypeItem.getNameRu()).thenReturn(sentinel);
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        td.getTypes().add(stubbedTypeItem);
        item.setType(td);

        assertNotNull("getType() is now set", item.getType()); //$NON-NLS-1$
        String rendered = PredefinedDisplay.displayValueType(item);
        assertNotNull("a set value type must render as non-null text", rendered); //$NON-NLS-1$
        assertTrue("rendered text must CONTAIN the stubbed type name, proving the renderer chain " //$NON-NLS-1$
            + "actually ran (a bare unstubbed mock would satisfy a mere non-null check via its " //$NON-NLS-1$
            + "class-name fallback, proving nothing) - got: " + rendered, //$NON-NLS-1$
            rendered.contains(sentinel));
    }

    // ==================== descriptionLength (issue #296 addendum) ======================================

    @Test
    public void testDescriptionExactlyAtLimitAccepted()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        catalog.setDescriptionLength(5);
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.description = "Hello"; // 5 chars, exactly at the limit //$NON-NLS-1$
        props.descriptionSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertFalse("exactly-at-limit must be accepted, not rejected", result.isError()); //$NON-NLS-1$
        assertEquals("Hello", result.item.getDescription()); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionOverLimitRejectedOnCreate()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        catalog.setDescriptionLength(4);
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.description = "Hello"; // 5 chars > 4 //$NON-NLS-1$
        props.descriptionSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertTrue("an over-long description must be REJECTED, never silently truncated", //$NON-NLS-1$
            result.isError());
        assertTrue(result.error.contains("descriptionLength")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionOmittedDefaultsToNameAlsoValidated()
    {
        // An OMITTED description defaults to the item's Name (existing behaviour) - the length check
        // must cover that default too, not just an explicitly supplied description.
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        catalog.setDescriptionLength(3);

        PredefinedWriter.WriteResult result =
            PredefinedWriter.create(catalog, "VeryLongName", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("descriptionLength")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionUnlimitedWhenLengthZeroAccepted()
    {
        // descriptionLength defaults to 0 on a bare MdClassFactory fixture - the SAME "0 = unlimited"
        // convention codeLength already uses.
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.description = "A description far longer than any typical designer-authored limit, just " //$NON-NLS-1$
            + "to be sure zero really means unlimited and nothing rejects it."; //$NON-NLS-1$
        props.descriptionSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Blue", props, false); //$NON-NLS-1$
        assertFalse(result.isError());
    }

    @Test
    public void testDescriptionOverLimitRejectedOnModify()
    {
        Catalog catalog = newCatalog("Colors"); //$NON-NLS-1$
        catalog.setDescriptionLength(4);
        PredefinedWriter.create(catalog, "Blue", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        PredefinedWriter.ItemProps mod = new PredefinedWriter.ItemProps();
        mod.description = "TooLong"; //$NON-NLS-1$
        mod.descriptionSet = true;
        PredefinedWriter.WriteResult result = PredefinedWriter.modify(catalog, "Blue", mod); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("descriptionLength")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionOverLimitRejectedForCharacteristicTypesOwner()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        types.setDescriptionLength(4);
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.description = "Hello"; // 5 chars > 4 //$NON-NLS-1$
        props.descriptionSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$
        assertTrue(result.isError());
        assertTrue(result.error.contains("descriptionLength")); //$NON-NLS-1$
    }

    // ==================== wire-robust clear (code / valueType) ====================
    // The MCP wire drops a null-valued key on the way in, so an explicit `null` reaches the tool as a
    // MISSING value. On MODIFY, a missing/null code or valueType therefore CLEARS it; on CREATE it is
    // still malformed (nothing to clear).

    /** modify: a `code` entry with a MISSING value clears the code (wire-stripped null). */
    @Test
    public void testModifyCodeMissingValueClearsIt()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(java.util.List.of(prop("code", null)), true, out); //$NON-NLS-1$
        assertNull("a missing code value on modify must clear, not error: " + err, err); //$NON-NLS-1$
        assertTrue(out.codeSet);
        assertTrue("the cleared code is carried as JSON null", out.code != null && out.code.isJsonNull()); //$NON-NLS-1$
    }

    /** create: a `code` entry with a MISSING value is still rejected (nothing to clear). */
    @Test
    public void testCreateCodeMissingValueRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(java.util.List.of(prop("code", null)), false, out); //$NON-NLS-1$
        assertNotNull("a missing code value on create must be rejected", err); //$NON-NLS-1$
        assertTrue(err.contains("needs a 'value'")); //$NON-NLS-1$
    }

    /** modify: a `valueType` entry with a MISSING value clears it (wire-stripped null). */
    @Test
    public void testModifyValueTypeMissingValueClearsIt()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(java.util.List.of(prop("valueType", null)), true, out); //$NON-NLS-1$
        assertNull("a missing valueType value on modify must clear, not error: " + err, err); //$NON-NLS-1$
        assertTrue(out.valueTypeSet);
        assertTrue("the cleared value type is carried as JSON null", //$NON-NLS-1$
            out.valueType != null && out.valueType.isJsonNull());
    }

    /** create: a `valueType` entry with a MISSING value is still rejected. */
    @Test
    public void testCreateValueTypeMissingValueRejected()
    {
        PredefinedWriter.ItemProps out = new PredefinedWriter.ItemProps();
        String err = PredefinedProperties.parseProperties(java.util.List.of(prop("valueType", null)), false, out); //$NON-NLS-1$
        assertNotNull("a missing valueType value on create must be rejected", err); //$NON-NLS-1$
        assertTrue(err.contains("needs a 'value'")); //$NON-NLS-1$
    }

    // ==================== a CCT item's default value type (issue #700) ================================
    //
    // A ChartOfCharacteristicTypes item left without a value type crashes EDT's own validator
    // (ChartOfCharacteristicTypesValidator.checkPredefinedCharacteristic). EDT's "New predefined
    // characteristic" wizard gives the item a copy of the chart's own type; create does the same when
    // no valueType is supplied, and an explicit one still wins. EDT's "New predefined folder" wizard
    // leaves a folder untyped (the validator never checks a folder's type), and so does create.

    /** The four type items of the composite chart type {@link #newTypedCharacteristicTypes} builds. */
    private static final class ChartTypeItems
    {
        final TypeItem string = McoreFactory.eINSTANCE.createType();
        final TypeItem number = McoreFactory.eINSTANCE.createType();
        final TypeItem date = McoreFactory.eINSTANCE.createType();
        final TypeItem binary = McoreFactory.eINSTANCE.createType();

        List<TypeItem> all()
        {
            return List.of(string, number, date, binary);
        }
    }

    /**
     * A chart whose own value type is the composite String(25, fixed) + Number(15,2, non-negative) +
     * Date(Date) + BinaryData(64, fixed) over {@code items}: all four qualifier blocks a type
     * description can carry, each with non-default values, so a copy that drops or moves any block shows.
     */
    private static ChartOfCharacteristicTypes newTypedCharacteristicTypes(String name, ChartTypeItems items)
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes(name, 5);
        TypeDescription chartType = McoreFactory.eINSTANCE.createTypeDescription();
        chartType.getTypes().addAll(items.all());
        StringQualifiers string = McoreFactory.eINSTANCE.createStringQualifiers();
        string.setLength(25);
        string.setFixed(true);
        chartType.setStringQualifiers(string);
        NumberQualifiers number = McoreFactory.eINSTANCE.createNumberQualifiers();
        number.setPrecision(15);
        number.setScale(2);
        number.setNonNegative(true);
        chartType.setNumberQualifiers(number);
        DateQualifiers date = McoreFactory.eINSTANCE.createDateQualifiers();
        date.setDateFractions(DateFractions.DATE);
        chartType.setDateQualifiers(date);
        BinaryQualifiers binary = McoreFactory.eINSTANCE.createBinaryQualifiers();
        binary.setLength(64);
        binary.setFixed(true);
        chartType.setBinaryQualifiers(binary);
        types.setType(chartType);
        return types;
    }

    /**
     * The item's {@code copy} of one qualifier block equals the chart's {@code original} by value and is
     * a separate object, and {@code chartNow} - the chart's block read AFTER the create - is still the
     * original: a block MOVED to the item would leave the chart without it.
     */
    private static void assertCopiedBlock(String block, EObject original, EObject copy, EObject chartNow)
    {
        assertNotNull("the chart's " + block + " must come along", copy); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotSame("the " + block + " must be copied, not moved", original, copy); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the copied " + block + " must equal the chart's", EcoreUtil.equals(original, copy)); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame("the chart keeps its own " + block, original, chartNow); //$NON-NLS-1$
    }

    @Test
    public void testCharacteristicTypesItemWithoutValueTypeGetsACopyOfTheChartType()
    {
        ChartTypeItems items = new ChartTypeItems();
        ChartOfCharacteristicTypes types = newTypedCharacteristicTypes("Properties", items); //$NON-NLS-1$
        TypeDescription chartType = types.getType();
        StringQualifiers chartString = chartType.getStringQualifiers();
        NumberQualifiers chartNumber = chartType.getNumberQualifiers();
        DateQualifiers chartDate = chartType.getDateQualifiers();
        BinaryQualifiers chartBinary = chartType.getBinaryQualifiers();

        PredefinedWriter.WriteResult result =
            PredefinedWriter.create(types, "Weight", new PredefinedWriter.ItemProps(), false); //$NON-NLS-1$

        assertFalse(result.error, result.isError());
        TypeDescription itemType = ((ChartOfCharacteristicTypesPredefinedItem)result.item).getType();
        assertNotNull("an item created without valueType must get the chart's type", itemType); //$NON-NLS-1$
        assertNotSame("the item must not share the chart's type object", chartType, itemType); //$NON-NLS-1$
        assertEquals("the same type items, in the chart's order", items.all(), itemType.getTypes()); //$NON-NLS-1$
        assertCopiedBlock("string qualifiers", chartString, itemType.getStringQualifiers(), //$NON-NLS-1$
            chartType.getStringQualifiers());
        assertCopiedBlock("number qualifiers", chartNumber, itemType.getNumberQualifiers(), //$NON-NLS-1$
            chartType.getNumberQualifiers());
        assertCopiedBlock("date qualifiers", chartDate, itemType.getDateQualifiers(), //$NON-NLS-1$
            chartType.getDateQualifiers());
        assertCopiedBlock("binary qualifiers", chartBinary, itemType.getBinaryQualifiers(), //$NON-NLS-1$
            chartType.getBinaryQualifiers());
        // The values themselves, so the by-value equality above is not taken on trust.
        assertEquals(25, itemType.getStringQualifiers().getLength());
        assertTrue(itemType.getStringQualifiers().isFixed());
        assertEquals(15, itemType.getNumberQualifiers().getPrecision());
        assertEquals(2, itemType.getNumberQualifiers().getScale());
        assertTrue(itemType.getNumberQualifiers().isNonNegative());
        assertEquals(DateFractions.DATE, itemType.getDateQualifiers().getDateFractions());
        assertEquals(64, itemType.getBinaryQualifiers().getLength());
        assertTrue(itemType.getBinaryQualifiers().isFixed());
        // The chart's own (contained) type is untouched.
        assertSame("the chart keeps its own type", chartType, types.getType()); //$NON-NLS-1$
        assertSame(types, chartType.eContainer());
        assertEquals(items.all(), chartType.getTypes());
    }

    @Test
    public void testACharacteristicTypesFolderStaysUntypedButACharacteristicInsideItIsTyped()
    {
        // EDT's "New predefined folder" wizard sets only the id and isFolder, and the validator never
        // checks a folder's type: a folder created without valueType stays untyped. A characteristic
        // created INSIDE the folder is still a characteristic and takes the chart's type.
        ChartTypeItems items = new ChartTypeItems();
        ChartOfCharacteristicTypes types = newTypedCharacteristicTypes("Properties", items); //$NON-NLS-1$
        types.setHierarchical(true);
        PredefinedWriter.ItemProps folderProps = new PredefinedWriter.ItemProps();
        folderProps.isFolder = Boolean.TRUE;
        folderProps.isFolderSet = true;

        PredefinedWriter.WriteResult folder = PredefinedWriter.create(types, "Sizes", folderProps, false); //$NON-NLS-1$

        assertFalse(folder.error, folder.isError());
        assertTrue(PredefinedContainers.isFolder(folder.item));
        assertNull("a folder takes no value type, as EDT's folder wizard leaves it", //$NON-NLS-1$
            ((ChartOfCharacteristicTypesPredefinedItem)folder.item).getType());

        PredefinedWriter.ItemProps nestedProps = new PredefinedWriter.ItemProps();
        nestedProps.parentName = "Sizes"; //$NON-NLS-1$
        PredefinedWriter.WriteResult nested = PredefinedWriter.create(types, "Weight", nestedProps, false); //$NON-NLS-1$

        assertFalse(nested.error, nested.isError());
        assertFalse(PredefinedContainers.isFolder(nested.item));
        TypeDescription nestedType = ((ChartOfCharacteristicTypesPredefinedItem)nested.item).getType();
        assertNotNull("a characteristic inside a folder still takes the chart's type", nestedType); //$NON-NLS-1$
        assertEquals(items.all(), nestedType.getTypes());
        assertNull("creating the nested characteristic leaves its folder untyped", //$NON-NLS-1$
            ((ChartOfCharacteristicTypesPredefinedItem)folder.item).getType());
    }

    @Test
    public void testTheChartTypeIsReadThroughItsExtensionAwareAccessor()
    {
        // EDT's wizard reads chart.getTypeDescription(), not getType(). The two differ for a chart
        // ADOPTED into an extension whose own type is empty: the platform's
        // TypeDescriptionProviderUtil.getTypeDescription then answers with the extension object's type
        // (bytecode, EDT 2026.2.1). The mock stands for exactly that: no own type, an extension-aware
        // type that is there.
        ChartTypeItems items = new ChartTypeItems();
        ChartOfCharacteristicTypes extensionOwner = newTypedCharacteristicTypes("Source", items); //$NON-NLS-1$
        TypeDescription extensionType = extensionOwner.getType();
        ChartOfCharacteristicTypes adopted = Mockito.mock(ChartOfCharacteristicTypes.class);
        Mockito.doReturn(extensionType).when(adopted).getTypeDescription();
        ChartOfCharacteristicTypesPredefinedItem item =
            MdClassFactory.eINSTANCE.createChartOfCharacteristicTypesPredefinedItem();
        assertNull("precondition: the adopted chart has no own type", adopted.getType()); //$NON-NLS-1$

        PredefinedCharacteristicType.inheritChartValueType(adopted, item);

        assertNotNull("the item takes the type the extension gives the adopted chart", item.getType()); //$NON-NLS-1$
        assertNotSame(extensionType, item.getType());
        assertEquals(items.all(), item.getType().getTypes());
        assertSame("the extension keeps its own type", extensionType, extensionOwner.getType()); //$NON-NLS-1$
    }

    @Test
    public void testTheNullValueTypeRefusalNamesTheChartTypeDefault()
    {
        // The refusal tells the caller what omitting the property does - which is no longer "unset".
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Properties", 5); //$NON-NLS-1$
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.valueType = JsonNull.INSTANCE;
        props.valueTypeSet = true;

        PredefinedWriter.WriteResult result = PredefinedWriter.create(types, "Weight", props, false); //$NON-NLS-1$

        assertTrue(result.isError());
        assertTrue(result.error, result.error.contains("omit the property instead: on a " //$NON-NLS-1$
            + "ChartOfCharacteristicTypes a characteristic then gets a copy of the chart's own value type, " //$NON-NLS-1$
            + "and a folder stays untyped")); //$NON-NLS-1$
        assertFalse(result.error, result.error.contains("leave the value type unset")); //$NON-NLS-1$
    }

    @Test
    public void testInheritingTheChartTypeKeepsAnExplicitValueType()
    {
        // create() applies an explicit valueType first; the chart's type only fills a MISSING one.
        ChartOfCharacteristicTypes types = newTypedCharacteristicTypes("Properties", new ChartTypeItems()); //$NON-NLS-1$
        ChartOfCharacteristicTypesPredefinedItem item =
            MdClassFactory.eINSTANCE.createChartOfCharacteristicTypesPredefinedItem();
        TypeDescription explicit = McoreFactory.eINSTANCE.createTypeDescription();
        explicit.getTypes().add(McoreFactory.eINSTANCE.createType());
        item.setType(explicit);

        PredefinedCharacteristicType.inheritChartValueType(types, item);

        assertSame("an explicit valueType must win over the chart's type", explicit, item.getType()); //$NON-NLS-1$
    }

    // ---- move (modify 'parent', issue #983) ------------------------------------------------------

    private static Catalog newFolderCatalog(String name)
    {
        Catalog catalog = newCatalog(name);
        catalog.setHierarchical(true);
        catalog.setHierarchyType(HierarchyType.HIERARCHY_FOLDERS_AND_ITEMS);
        return catalog;
    }

    private static PredefinedItem add(EObject owner, String name, String parent, boolean folder)
    {
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.parentName = parent;
        if (folder)
        {
            props.isFolder = Boolean.TRUE;
            props.isFolderSet = true;
        }
        PredefinedWriter.WriteResult result = PredefinedWriter.create(owner, name, props, false);
        assertFalse(result.error, result.isError());
        return result.item;
    }

    private static PredefinedWriter.ItemProps moveTo(String parent)
    {
        PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
        props.parentSet = true;
        props.parentName = parent;
        return props;
    }

    private static void assertFolderRefused(EObject owner, String reason)
    {
        PredefinedWriter.ItemProps folder = parse(List.of(boolProp("isFolder", true)), false); //$NON-NLS-1$
        PredefinedWriter.WriteResult create = PredefinedWriter.create(owner, "Group", folder, false); //$NON-NLS-1$
        assertTrue(create.error, create.isError() && create.error.contains(reason));
        assertNull(PredefinedContainers.getPredefinedContainer(owner));

        PredefinedItem plain = add(owner, "Plain", null, false); //$NON-NLS-1$
        PredefinedWriter.ItemProps change = parse(List.of(stringProp("description", "Changed"), //$NON-NLS-1$ //$NON-NLS-2$
            boolProp("isFolder", true)), true); //$NON-NLS-1$
        PredefinedWriter.WriteResult modify = PredefinedWriter.modify(owner, "Plain", change); //$NON-NLS-1$
        assertTrue(modify.error, modify.isError() && modify.error.contains(reason));
        assertFalse(PredefinedContainers.isFolder(plain));
        assertEquals("Plain", plain.getDescription()); //$NON-NLS-1$
    }

    @Test
    public void testFlatOwnersRefuseFoldersAndNestingEvenUnderALegacyFolder()
    {
        ChartOfCharacteristicTypes types = newCharacteristicTypes("Props", 9); //$NON-NLS-1$
        types.setHierarchical(false);
        for (EObject owner : List.<EObject>of(newCatalog("Flat"), types)) //$NON-NLS-1$
        {
            assertFolderRefused(owner, "is not hierarchical"); //$NON-NLS-1$
            PredefinedItem legacy = PredefinedLookup.findByName(owner, "Plain"); //$NON-NLS-1$
            PredefinedContainers.setFolder(legacy, true);
            PredefinedWriter.ItemProps nested = parse(List.of(stringProp("parent", "Plain")), false); //$NON-NLS-1$ //$NON-NLS-2$
            PredefinedWriter.WriteResult child = PredefinedWriter.create(owner, "Child", nested, false); //$NON-NLS-1$
            assertTrue(child.error, child.isError() && child.error.contains("is not hierarchical")); //$NON-NLS-1$
            assertTrue(PredefinedContainers.childrenOf(legacy).isEmpty());

            PredefinedWriter.ItemProps edit = parse(List.of(boolProp("isFolder", true), //$NON-NLS-1$
                stringProp("description", "Edited")), true); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(PredefinedWriter.modify(owner, "Plain", edit).isError()); //$NON-NLS-1$
            assertEquals("Edited", legacy.getDescription()); //$NON-NLS-1$
            assertTrue(PredefinedContainers.isFolder(legacy));
            PredefinedWriter.ItemProps repair = parse(List.of(boolProp("isFolder", false)), true); //$NON-NLS-1$
            assertFalse(PredefinedWriter.modify(owner, "Plain", repair).isError()); //$NON-NLS-1$
            assertFalse(PredefinedContainers.isFolder(legacy));
        }
    }

    @Test
    public void testAdoptedOwnersExplainMissingHierarchyOnCreateConversionAndMove()
    {
        for (MdObject owner : List.<MdObject>of(newCatalog("Goods"), newCharacteristicTypes("Props", 9))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            owner.setObjectBelonging(ObjectBelonging.ADOPTED);
            String reason = "The extension's adopted copy of " + PredefinedOwnerRules.ownerLabel(owner) //$NON-NLS-1$
                + " does not carry the hierarchy settings"; //$NON-NLS-1$
            assertFolderRefused(owner, reason);

            PredefinedItem folder = add(owner, "Existing", null, false); //$NON-NLS-1$
            PredefinedContainers.setFolder(folder, true);
            PredefinedWriter.ItemProps nested = parse(List.of(stringProp("parent", "Existing")), false); //$NON-NLS-1$ //$NON-NLS-2$
            PredefinedWriter.WriteResult create = PredefinedWriter.create(owner, "Child", nested, false); //$NON-NLS-1$
            assertTrue(create.error, create.isError() && create.error.contains(reason));
            assertNull(PredefinedLookup.findByName(owner, "Child")); //$NON-NLS-1$
            PredefinedWriter.WriteResult move = PredefinedWriter.modify(owner, "Plain", moveTo("Existing")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(move.error, move.isError() && move.error.contains(reason));
            assertSame(PredefinedContainers.getPredefinedContainer(owner),
                PredefinedLookup.findByName(owner, "Plain").eContainer()); //$NON-NLS-1$
            assertTrue(PredefinedContainers.childrenOf(folder).isEmpty());
        }
    }

    @Test
    public void testNestedItemsCanBeRepairedAfterNestingIsDisabled()
    {
        PredefinedWriter.ItemProps clear = parse(List.of(boolProp("isFolder", false)), true); //$NON-NLS-1$
        PredefinedWriter.ItemProps flatten = parse(List.of(prop("parent", JsonNull.INSTANCE), //$NON-NLS-1$
            boolProp("isFolder", false)), true); //$NON-NLS-1$
        for (boolean subordinate : new boolean[] { false, true })
        {
            Catalog catalog = newFolderCatalog("Contracts"); //$NON-NLS-1$
            PredefinedItem group = add(catalog, "Group", null, true); //$NON-NLS-1$
            PredefinedItem nested = add(catalog, "Nested", "Group", true); //$NON-NLS-1$ //$NON-NLS-2$
            PredefinedItem leaf = add(catalog, "Leaf", "Nested", true); //$NON-NLS-1$ //$NON-NLS-2$
            catalog.setHierarchyType(HierarchyType.HIERARCHY_OF_ITEMS);
            if (subordinate)
            {
                catalog.getOwners().add(newCatalog("Partners")); //$NON-NLS-1$
            }
            else
            {
                catalog.setHierarchical(false);
            }

            assertTrue(PredefinedWriter.modify(catalog, "Group", flatten).isError()); //$NON-NLS-1$
            assertTrue(PredefinedContainers.isFolder(group));
            assertTrue(PredefinedWriter.modify(catalog, "Nested", clear).isError()); //$NON-NLS-1$
            assertTrue(PredefinedWriter.modify(catalog, "Nested", flatten).isError()); //$NON-NLS-1$
            assertTrue(PredefinedContainers.isFolder(nested));
            assertSame(group, nested.eContainer());
            assertTrue(PredefinedWriter.modify(catalog, "Leaf", moveTo(null)).isError()); //$NON-NLS-1$
            assertTrue(PredefinedContainers.isFolder(leaf));
            assertSame(nested, leaf.eContainer());
            assertFalse(PredefinedWriter.modify(catalog, "Leaf", clear).isError()); //$NON-NLS-1$
            assertFalse(PredefinedContainers.isFolder(leaf));
            assertSame(nested, leaf.eContainer());
            assertFalse(PredefinedWriter.modify(catalog, "Leaf", moveTo(null)).isError()); //$NON-NLS-1$
            assertSame(catalog.getPredefined(), leaf.eContainer());
            assertFalse(PredefinedWriter.modify(catalog, "Nested", flatten).isError()); //$NON-NLS-1$
            assertSame(catalog.getPredefined(), nested.eContainer());
            assertFalse(PredefinedContainers.isFolder(nested));
            assertFalse(PredefinedWriter.modify(catalog, "Group", flatten).isError()); //$NON-NLS-1$
            assertSame(catalog.getPredefined(), group.eContainer());
            assertFalse(PredefinedContainers.isFolder(group));
        }
    }

    @Test
    public void testClearingFolderInPlaceCanRepairAnItemPastTheLevelLimit()
    {
        Catalog catalog = newFolderCatalog("Goods"); //$NON-NLS-1$
        catalog.setLimitLevelCount(false);
        add(catalog, "A", null, true); //$NON-NLS-1$
        add(catalog, "B", "A", true); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedItem parent = add(catalog, "C", "B", true); //$NON-NLS-1$ //$NON-NLS-2$
        add(catalog, "Other", "B", true); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedItem leaf = add(catalog, "D", "C", true); //$NON-NLS-1$ //$NON-NLS-2$
        catalog.setLimitLevelCount(true);
        catalog.setLevelCount(2);

        PredefinedWriter.ItemProps move = parse(List.of(stringProp("parent", "Other"), //$NON-NLS-1$ //$NON-NLS-2$
            boolProp("isFolder", false)), true); //$NON-NLS-1$
        PredefinedWriter.WriteResult deep = PredefinedWriter.modify(catalog, "D", move); //$NON-NLS-1$
        assertTrue(deep.error, deep.isError() && deep.error.contains("item 'D' at level 4")); //$NON-NLS-1$
        assertTrue(PredefinedContainers.isFolder(leaf));
        PredefinedWriter.ItemProps clear = parse(List.of(boolProp("isFolder", false)), true); //$NON-NLS-1$
        assertFalse(PredefinedWriter.modify(catalog, "D", clear).isError()); //$NON-NLS-1$
        assertFalse(PredefinedContainers.isFolder(leaf));
        assertSame(parent, leaf.eContainer());
    }

    @Test
    public void testSubordinateCatalogRefusesNewFoldersAndNestedItems()
    {
        Catalog catalog = newFolderCatalog("Contracts"); //$NON-NLS-1$
        catalog.getOwners().add(newCatalog("Partners")); //$NON-NLS-1$
        assertFolderRefused(catalog, "subordinate catalog"); //$NON-NLS-1$
        PredefinedContainers.setFolder(PredefinedLookup.findByName(catalog, "Plain"), true); //$NON-NLS-1$
        PredefinedWriter.ItemProps nested = parse(List.of(stringProp("parent", "Plain")), false); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedWriter.WriteResult result = PredefinedWriter.create(catalog, "Child", nested, false); //$NON-NLS-1$
        assertTrue(result.error, result.isError() && result.error.contains("subordinate catalog")); //$NON-NLS-1$
        assertNull(PredefinedLookup.findByName(catalog, "Child")); //$NON-NLS-1$
        catalog.setHierarchical(false);
        PredefinedWriter.WriteResult flat = PredefinedWriter.create(catalog, "Child", nested, false); //$NON-NLS-1$
        assertTrue(flat.error, flat.isError()
            && flat.error.contains("subordinate catalog. Use a plain item at the top level")); //$NON-NLS-1$
    }

    @Test
    public void testChartHierarchyRules()
    {
        ChartOfAccounts accounts = MdClassFactory.eINSTANCE.createChartOfAccounts();
        accounts.setName("Accounts"); //$NON-NLS-1$
        assertFolderRefused(accounts, "no folder concept"); //$NON-NLS-1$
        PredefinedItem child = add(accounts, "Child", "Plain", false); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame(PredefinedLookup.findByName(accounts, "Plain"), child.eContainer()); //$NON-NLS-1$
        ChartOfCalculationTypes calc = MdClassFactory.eINSTANCE.createChartOfCalculationTypes();
        calc.setName("Accruals"); //$NON-NLS-1$
        assertFolderRefused(calc, "no folder concept"); //$NON-NLS-1$

        ChartOfCharacteristicTypes types = newCharacteristicTypes("Props", 9); //$NON-NLS-1$
        types.setHierarchical(false);
        assertFolderRefused(types, "is not hierarchical"); //$NON-NLS-1$
        PredefinedItem plain = PredefinedLookup.findByName(types, "Plain"); //$NON-NLS-1$
        types.setHierarchical(true);
        PredefinedWriter.ItemProps nested = parse(List.of(stringProp("parent", "Plain")), false); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedWriter.WriteResult refused = PredefinedWriter.create(types, "Size", nested, false); //$NON-NLS-1$
        assertTrue(refused.error, refused.isError() && refused.error.contains("is not a folder")); //$NON-NLS-1$
        assertTrue(PredefinedContainers.childrenOf(plain).isEmpty());
        PredefinedWriter.ItemProps promote = parse(List.of(boolProp("isFolder", true)), true); //$NON-NLS-1$
        assertFalse(PredefinedWriter.modify(types, "Plain", promote).isError()); //$NON-NLS-1$
        assertSame(plain, add(types, "Size", "Plain", false).eContainer()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testHierarchyOfItemsAllowsPlainParentsUpToTheItemLimit()
    {
        Catalog catalog = newFolderCatalog("Units"); //$NON-NLS-1$
        catalog.setHierarchyType(HierarchyType.HIERARCHY_OF_ITEMS);
        catalog.setLimitLevelCount(true);
        catalog.setLevelCount(2);
        assertFolderRefused(catalog, "hierarchy of items"); //$NON-NLS-1$
        String node = fromCp(0x0423, 0x0437, 0x0435, 0x043b);
        PredefinedItem second = add(catalog, node, "Plain", false); //$NON-NLS-1$
        PredefinedItem third = add(catalog, "Leaf", node, false); //$NON-NLS-1$
        PredefinedContainers.setFolder(second, true);
        PredefinedWriter.ItemProps clear = parse(List.of(boolProp("isFolder", false)), true); //$NON-NLS-1$
        assertFalse(PredefinedWriter.modify(catalog, node, clear).isError());
        assertFalse(PredefinedContainers.isFolder(second));
        assertSame(second, third.eContainer());
        PredefinedWriter.ItemProps nested = parse(List.of(stringProp("parent", "Leaf")), false); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedWriter.WriteResult fourth = PredefinedWriter.create(catalog, "Extra", nested, false); //$NON-NLS-1$
        assertTrue(fourth.error, fourth.isError() && fourth.error.contains("item 'Extra' at level 4, past the limit of 3")); //$NON-NLS-1$
        assertTrue(PredefinedContainers.childrenOf(third).isEmpty());
        catalog.setLimitLevelCount(false);
        assertSame(third, add(catalog, "Extra", "Leaf", false).eContainer()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFolderLimitOnCreateConversionAndCombinedMove()
    {
        for (int limit : new int[] { 0, 2 })
        {
            Catalog catalog = newFolderCatalog("Goods"); //$NON-NLS-1$
            catalog.setLimitLevelCount(true);
            catalog.setLevelCount(limit);
            PredefinedItem root = add(catalog, "Root", null, true); //$NON-NLS-1$
            PredefinedItem second = add(catalog, "Second", "Root", true); //$NON-NLS-1$ //$NON-NLS-2$
            PredefinedWriter.ItemProps nested = parse(List.of(stringProp("parent", "Second"), //$NON-NLS-1$ //$NON-NLS-2$
                boolProp("isFolder", true)), false); //$NON-NLS-1$
            PredefinedWriter.WriteResult refused = PredefinedWriter.create(catalog, "Extra", nested, false); //$NON-NLS-1$
            assertTrue(refused.error, refused.isError() && refused.error.contains("folder 'Extra' at level 3")); //$NON-NLS-1$
            assertTrue(PredefinedContainers.childrenOf(second).isEmpty());

            PredefinedItem leaf = add(catalog, "Leaf", "Second", false); //$NON-NLS-1$ //$NON-NLS-2$
            PredefinedWriter.ItemProps promote = parse(List.of(stringProp("description", "Changed"), //$NON-NLS-1$ //$NON-NLS-2$
                boolProp("isFolder", true)), true); //$NON-NLS-1$
            PredefinedWriter.WriteResult deep = PredefinedWriter.modify(catalog, "Leaf", promote); //$NON-NLS-1$
            assertTrue(deep.error, deep.isError() && deep.error.contains("folder 'Leaf' at level 3")); //$NON-NLS-1$
            assertEquals("Leaf", leaf.getDescription()); //$NON-NLS-1$
            assertFalse(PredefinedContainers.isFolder(leaf));
            assertSame(second, leaf.eContainer());

            PredefinedWriter.ItemProps moveUp = parse(List.of(boolProp("isFolder", true), //$NON-NLS-1$
                stringProp("parent", "Root"), stringProp("description", "Changed")), true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertFalse(PredefinedWriter.modify(catalog, "Leaf", moveUp).isError()); //$NON-NLS-1$
            assertTrue(PredefinedContainers.isFolder(leaf));
            assertSame(root, leaf.eContainer());
            assertEquals("Changed", leaf.getDescription()); //$NON-NLS-1$
            PredefinedWriter.ItemProps demote = parse(List.of(stringProp("parent", "Second"), //$NON-NLS-1$ //$NON-NLS-2$
                boolProp("isFolder", false)), true); //$NON-NLS-1$
            assertFalse(PredefinedWriter.modify(catalog, "Leaf", demote).isError()); //$NON-NLS-1$
            assertFalse(PredefinedContainers.isFolder(leaf));
            assertSame(second, leaf.eContainer());
        }
    }

    @Test
    public void testConversionChecksTheFinalParentAndLevelBeforeAnyWrite()
    {
        Catalog catalog = newFolderCatalog("Goods"); //$NON-NLS-1$
        catalog.setLimitLevelCount(true);
        catalog.setLevelCount(2);
        PredefinedItem root = add(catalog, "Root", null, true); //$NON-NLS-1$
        add(catalog, "Second", "Root", true); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedItem leaf = add(catalog, "Leaf", "Root", false); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedWriter.ItemProps moveDown = parse(List.of(boolProp("isFolder", true), //$NON-NLS-1$
            stringProp("parent", "Second"), stringProp("description", "Changed")), true); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        PredefinedWriter.WriteResult deep = PredefinedWriter.modify(catalog, "Leaf", moveDown); //$NON-NLS-1$
        assertTrue(deep.error, deep.isError() && deep.error.contains("folder 'Leaf' at level 3")); //$NON-NLS-1$
        assertEquals("Leaf", leaf.getDescription()); //$NON-NLS-1$
        assertFalse(PredefinedContainers.isFolder(leaf));
        assertSame(root, leaf.eContainer());

        PredefinedWriter.ItemProps promote = parse(List.of(boolProp("isFolder", true)), true); //$NON-NLS-1$
        assertFalse(PredefinedWriter.modify(catalog, "Leaf", promote).isError()); //$NON-NLS-1$
        assertTrue(PredefinedContainers.isFolder(leaf));
        catalog.setHierarchyType(HierarchyType.HIERARCHY_OF_ITEMS);
        PredefinedWriter.WriteResult invalid = PredefinedWriter.modify(catalog, "Second", moveTo(null)); //$NON-NLS-1$
        assertTrue(invalid.error, invalid.isError() && invalid.error.contains("hierarchy of items")); //$NON-NLS-1$
        assertSame(root, PredefinedLookup.findByName(catalog, "Second").eContainer()); //$NON-NLS-1$
    }

    @Test
    public void testMoveReContainsTheSameItemAndKeepsItsUuid()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedItem warm = add(catalog, "Warm", null, true); //$NON-NLS-1$
        PredefinedItem cold = add(catalog, "Cold", null, true); //$NON-NLS-1$
        PredefinedItem red = add(catalog, "Red", "Warm", true); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedItem dark = add(catalog, "DarkRed", "Red", false); //$NON-NLS-1$ //$NON-NLS-2$
        java.util.UUID id = red.getId();

        PredefinedWriter.WriteResult moved = PredefinedWriter.modify(catalog, "Red", moveTo("Cold")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(moved.error, moved.isError());
        assertSame("the same object is moved, not a copy", red, moved.item); //$NON-NLS-1$
        assertEquals(id, red.getId());
        assertSame(cold, red.eContainer());
        assertSame("the subtree moves with it", red, dark.eContainer()); //$NON-NLS-1$
        assertTrue(((CatalogPredefinedItem)warm).getContent().isEmpty());
        assertEquals("under 'Cold'", PredefinedLookup.locationOf(red)); //$NON-NLS-1$

        PredefinedWriter.WriteResult top = PredefinedWriter.modify(catalog, "Red", moveTo(null)); //$NON-NLS-1$
        assertFalse(top.error, top.isError());
        assertSame(catalog.getPredefined(), red.eContainer());
        assertEquals(id, red.getId());
        assertEquals("top level", PredefinedLookup.locationOf(red)); //$NON-NLS-1$
    }

    @Test
    public void testMoveUnderTheCurrentParentKeepsTheOrder()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        add(catalog, "Warm", null, true); //$NON-NLS-1$
        PredefinedItem red = add(catalog, "Red", "Warm", false); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedItem yellow = add(catalog, "Yellow", "Warm", false); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(PredefinedWriter.modify(catalog, "Red", moveTo("Warm")).isError()); //$NON-NLS-1$ //$NON-NLS-2$

        CatalogPredefinedItem warm = (CatalogPredefinedItem)red.eContainer();
        assertEquals(List.of(red, yellow), List.copyOf(warm.getContent()));
    }

    @Test
    public void testMoveRefusesAnInvalidTargetBeforeChangingAnything()
    {
        Catalog catalog = newFolderCatalog("Colors"); //$NON-NLS-1$
        PredefinedItem warm = add(catalog, "Warm", null, true); //$NON-NLS-1$
        PredefinedItem red = add(catalog, "Red", "Warm", true); //$NON-NLS-1$ //$NON-NLS-2$
        add(catalog, "DarkRed", "Red", true); //$NON-NLS-1$ //$NON-NLS-2$
        add(catalog, "Plain", null, false); //$NON-NLS-1$
        red.setDescription("Red"); //$NON-NLS-1$

        PredefinedWriter.ItemProps props = moveTo("Plain"); //$NON-NLS-1$
        props.description = "Changed"; //$NON-NLS-1$
        props.descriptionSet = true;
        PredefinedWriter.WriteResult notFolder = PredefinedWriter.modify(catalog, "Red", props); //$NON-NLS-1$
        assertTrue(notFolder.isError());
        assertTrue(notFolder.error, notFolder.error.contains("is not a folder")); //$NON-NLS-1$
        assertEquals("a refused move changes no other property", "Red", red.getDescription()); //$NON-NLS-1$ //$NON-NLS-2$

        for (String self : List.of("Red", "DarkRed")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            PredefinedWriter.WriteResult cycle = PredefinedWriter.modify(catalog, "Red", moveTo(self)); //$NON-NLS-1$
            assertTrue(cycle.isError());
            assertTrue(cycle.error, cycle.error.contains("the item itself or one of its own descendants")); //$NON-NLS-1$
        }

        PredefinedWriter.WriteResult missing = PredefinedWriter.modify(catalog, "Red", moveTo("Nope")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(missing.isError());
        assertTrue(missing.error, missing.error.contains("Parent predefined item not found: 'Nope'")); //$NON-NLS-1$
        assertSame(warm, red.eContainer());
    }

    @Test
    public void testMoveUnderAPlainItemIsAllowedInAHierarchyOfItems()
    {
        Catalog catalog = newCatalog("Units"); //$NON-NLS-1$
        catalog.setHierarchical(true);
        catalog.setHierarchyType(HierarchyType.HIERARCHY_OF_ITEMS);
        PredefinedItem base = add(catalog, "Base", null, false); //$NON-NLS-1$
        PredefinedItem piece = add(catalog, "Piece", null, false); //$NON-NLS-1$

        PredefinedWriter.WriteResult moved = PredefinedWriter.modify(catalog, "Piece", moveTo("Base")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse(moved.error, moved.isError());
        assertSame(base, piece.eContainer());
    }

    @Test
    public void testMoveRefusesOwnersEdtDoesNotMoveIn()
    {
        Catalog flat = newCatalog("Flat"); //$NON-NLS-1$
        add(flat, "A", null, false); //$NON-NLS-1$
        PredefinedWriter.WriteResult notHierarchical = PredefinedWriter.modify(flat, "A", moveTo(null)); //$NON-NLS-1$
        assertTrue(notHierarchical.isError());
        assertTrue(notHierarchical.error, notHierarchical.error.contains("is not hierarchical")); //$NON-NLS-1$

        Catalog subordinate = newFolderCatalog("Contracts"); //$NON-NLS-1$
        add(subordinate, "Folder", null, true); //$NON-NLS-1$
        add(subordinate, "Main", null, false); //$NON-NLS-1$
        subordinate.getOwners().add(newCatalog("Partners")); //$NON-NLS-1$
        PredefinedWriter.WriteResult owned = PredefinedWriter.modify(subordinate, "Main", moveTo("Folder")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(owned.isError());
        assertTrue(owned.error, owned.error.contains("subordinate catalog")); //$NON-NLS-1$

        ChartOfCalculationTypes calc = MdClassFactory.eINSTANCE.createChartOfCalculationTypes();
        calc.setName("Accruals"); //$NON-NLS-1$
        add(calc, "Salary", null, false); //$NON-NLS-1$
        PredefinedWriter.WriteResult flatList = PredefinedWriter.modify(calc, "Salary", moveTo(null)); //$NON-NLS-1$
        assertTrue(flatList.isError());
        assertTrue(flatList.error, flatList.error.contains("calculation types are a flat list")); //$NON-NLS-1$
    }

    @Test
    public void testMoveKeepsTheWholeSubtreeWithinTheLevelLimit()
    {
        Catalog catalog = newFolderCatalog("Goods"); //$NON-NLS-1$
        catalog.setLimitLevelCount(true);
        catalog.setLevelCount(2);
        add(catalog, "A", null, true); //$NON-NLS-1$
        add(catalog, "B", "A", true); //$NON-NLS-1$ //$NON-NLS-2$
        PredefinedItem c = add(catalog, "C", null, true); //$NON-NLS-1$
        add(catalog, "D", "C", true); //$NON-NLS-1$ //$NON-NLS-2$
        add(catalog, "Item", null, false); //$NON-NLS-1$

        PredefinedWriter.WriteResult tooDeep = PredefinedWriter.modify(catalog, "C", moveTo("A")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("folder D would land at level 3 of 2", tooDeep.isError()); //$NON-NLS-1$
        assertTrue(tooDeep.error, tooDeep.error.contains("folder 'D' at level 3, past the limit of 2")); //$NON-NLS-1$
        assertSame(catalog.getPredefined(), c.eContainer());

        PredefinedWriter.WriteResult itemFits = PredefinedWriter.modify(catalog, "Item", moveTo("B")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("an item may sit one level below the deepest folder", itemFits.isError()); //$NON-NLS-1$
    }
}
