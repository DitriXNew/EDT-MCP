/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.FormAddress.Shape;
import com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import com.ditrix.edt.mcp.server.utils.FormElementWriter.FormObjectRef;

/** The form-address grammar (#1149): every shape, the tricky Names, and a top-level regression table. */
public class FormAddressTest
{
    private static final String RU_FORM = "Форма"; //$NON-NLS-1$
    private static final String RU_FORMS = "Формы"; //$NON-NLS-1$

    private static void assertShape(String fqn, Shape shape, String ownerFqn, String formName, String formPath)
    {
        FormAddress a = FormAddress.ofFqn(fqn);
        assertNotNull(fqn, a);
        assertEquals(fqn, shape, a.shape);
        assertEquals(fqn, ownerFqn, a.ownerFqn());
        assertEquals(fqn, formName, a.formName);
        assertEquals(fqn, formPath, a.formPath());
        FormAddress back = FormAddress.ofPath(a.formPath());
        assertNotNull("round trip " + fqn, back); //$NON-NLS-1$
        assertEquals(a.formPath(), back.formPath());
        assertEquals(a.shape, back.shape);
        assertEquals(a.isNested(), shape == Shape.EDS_NESTED);
        assertEquals(a.isOwned(), shape != Shape.COMMON);
    }

    @Test
    public void everyShapeParses()
    {
        assertShape("Catalog.X.Form.F", Shape.OWNED, "Catalog.X", "F", "Catalog.X.forms.F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertShape("CommonForm.F", Shape.COMMON, null, "F", "CommonForm.F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertShape(TABLE + ".Form.F", Shape.EDS_NESTED, TABLE, "F", TABLE + ".forms.F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertShape(CUBE + ".Form.F", Shape.EDS_NESTED, CUBE, "F", CUBE + ".forms.F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertShape(DIMENSION_TABLE + ".Form.F", Shape.EDS_NESTED, DIMENSION_TABLE, "F", //$NON-NLS-1$ //$NON-NLS-2$
            DIMENSION_TABLE + ".forms.F"); //$NON-NLS-1$
        assertShape(TABLE + ".Forms.F", Shape.EDS_NESTED, TABLE, "F", TABLE + ".forms.F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertShape(TABLE.toLowerCase() + ".fOrM.F", Shape.EDS_NESTED, TABLE.toLowerCase(), "F", //$NON-NLS-1$ //$NON-NLS-2$
            TABLE.toLowerCase() + ".forms.F"); //$NON-NLS-1$
    }

    @Test
    public void russianTokensAfterNormalization()
    {
        String table = MetadataTypeUtils.normalizeFqn(RU_EDS + ".Eds." + RU_TABLE + ".T." + RU_FORM + ".F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        FormAddress a = FormAddress.ofFqn(table);
        assertNotNull(a);
        assertTrue(a.isNested());
        assertEquals("T", a.ownerParts.get(3)); //$NON-NLS-1$
        assertEquals("F", a.formName); //$NON-NLS-1$
        String dim = MetadataTypeUtils.normalizeFqn(RU_EDS + ".Eds." + RU_CUBE + ".C." + RU_DIMENSION_TABLE //$NON-NLS-1$ //$NON-NLS-2$
            + ".DT." + RU_FORMS + ".F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        FormAddress d = FormAddress.ofFqn(dim);
        assertNotNull(d);
        assertEquals(6, d.ownerParts.size());
        assertEquals("DT", d.ownerParts.get(5)); //$NON-NLS-1$
        // The echo form of a Russian nested path is the canonical English one.
        assertEquals(TABLE + ".Form.F", MetadataTypeUtils.toCanonicalEnglishFqn(table)); //$NON-NLS-1$
        assertEquals(DIMENSION_TABLE + ".Form.F", MetadataTypeUtils.toCanonicalEnglishFqn(dim)); //$NON-NLS-1$
    }

    @Test
    public void trickyNamesNeverShiftTheOwnerPrefix()
    {
        // A cube form named DimensionTable: Form sits at [4], so the owner is the cube.
        FormAddress a = FormAddress.ofFqn(CUBE + ".Form.DimensionTable"); //$NON-NLS-1$
        assertEquals(CUBE, a.ownerFqn());
        assertEquals("DimensionTable", a.formName); //$NON-NLS-1$
        // A dimension table named Form.
        a = FormAddress.ofFqn(CUBE + ".DimensionTable.Form.Form.F"); //$NON-NLS-1$
        assertEquals(CUBE + ".DimensionTable.Form", a.ownerFqn()); //$NON-NLS-1$
        assertEquals("F", a.formName); //$NON-NLS-1$
        // A table named Table, a form named Form.
        a = FormAddress.ofFqn(EDS + ".Table.Table.Form.Form"); //$NON-NLS-1$
        assertEquals(EDS + ".Table.Table", a.ownerFqn()); //$NON-NLS-1$
        assertEquals("Form", a.formName); //$NON-NLS-1$
        // A cube named Cube and a dimension table named DimensionTable.
        a = FormAddress.ofFqn(EDS + ".Cube.Cube.DimensionTable.DimensionTable.Form.F"); //$NON-NLS-1$
        assertEquals(6, a.ownerParts.size());
        // A top-level object named Table: still the 2-part owner.
        a = FormAddress.ofFqn("Catalog.Table.Form.F"); //$NON-NLS-1$
        assertEquals("Catalog.Table", a.ownerFqn()); //$NON-NLS-1$
    }

    @Test
    public void nonFormsAreNull()
    {
        assertNull(FormAddress.ofFqn(null));
        assertNull(FormAddress.ofFqn(TABLE));
        assertNull(FormAddress.ofFqn(TABLE + ".Field.X")); //$NON-NLS-1$
        assertNull(FormAddress.ofFqn(TABLE + ".Form")); //$NON-NLS-1$
        assertNull(FormAddress.ofFqn(DIMENSION_TABLE));
        assertNull(FormAddress.ofFqn(DIMENSION_TABLE + ".Field.X")); //$NON-NLS-1$
        assertNull(FormAddress.ofFqn(TABLE + ".Form.F.Extra")); //$NON-NLS-1$
        assertNull(FormAddress.ofFqn("Catalog.X.Table.T.Form.F")); //$NON-NLS-1$
        assertNull(FormAddress.ofFqn("Catalog.X")); //$NON-NLS-1$
        assertNull(FormAddress.ofFqn("CommonForm")); //$NON-NLS-1$
        assertNull(FormAddress.ofPath(TABLE + ".Form.F")); //$NON-NLS-1$
        assertNull(FormAddress.ofPath(null));
    }

    @Test
    public void edsItselfStaysAnOwnedFourPartAddress()
    {
        assertShape(EDS + ".Form.F", Shape.OWNED, EDS, "F", EDS + ".forms.F"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void memberParsingWorksUnderEveryNestedOwner()
    {
        String[][] tails = {{"Attribute.A", "Attribute", "A"}, {"Command.C", "Command", "C"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            {"Group.G", "Group", "G"}, {"Handler.OnOpen", "Handler", "OnOpen"}}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        for (String owner : new String[] {TABLE, CUBE, DIMENSION_TABLE})
        {
            for (String[] t : tails)
            {
                FormMemberRef ref = FormElementWriter.parse(owner + ".Form.F." + t[0]); //$NON-NLS-1$
                assertNotNull(owner + t[0], ref);
                assertEquals(owner + ".forms.F", ref.formPath); //$NON-NLS-1$
                assertEquals(t[1], ref.kindToken);
                assertEquals(t[2], ref.name);
                assertEquals(2, ref.tailSegments);
            }
            FormMemberRef item = FormElementWriter.parse(owner + ".Form.F.Button.B.Handler.Click"); //$NON-NLS-1$
            assertNotNull(item);
            assertEquals(owner + ".forms.F", item.formPath); //$NON-NLS-1$
            assertEquals("Handler", item.kindToken); //$NON-NLS-1$
            assertEquals("Click", item.name); //$NON-NLS-1$
            assertEquals("B", item.itemName); //$NON-NLS-1$
            assertEquals(4, item.tailSegments);
            FormMemberRef column = FormElementWriter.parse(owner + ".Form.F.Attribute.A.Column.C"); //$NON-NLS-1$
            assertNotNull(column);
            assertEquals("A", column.ownerAttributeName); //$NON-NLS-1$
            assertEquals("C", column.name); //$NON-NLS-1$
            FormMemberRef extra = FormElementWriter.parse(owner + ".Form.F.Attribute.A.Column.T.C"); //$NON-NLS-1$
            assertNotNull(extra);
            assertEquals("C", extra.name); //$NON-NLS-1$
            assertEquals(5, extra.tailSegments);
            // The form itself, a field of the table and an unknown tail are not members.
            assertNull(FormElementWriter.parse(owner + ".Form.F")); //$NON-NLS-1$
            assertNull(FormElementWriter.parse(owner + ".Field.X.Y")); //$NON-NLS-1$
        }
    }

    @Test
    public void formApisAgreeOnNestedAddresses()
    {
        assertEquals(TABLE + ".forms.F", FormElementWriter.parseFormPath(TABLE + ".Form.F")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(DIMENSION_TABLE + ".forms.F", FormElementWriter.parseFormPath(DIMENSION_TABLE + ".Forms.F")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.parseFormObjectCreate(TABLE + ".Form.F")); //$NON-NLS-1$
        FormObjectRef owned = FormElementWriter.parseOwnedFormObject(CUBE + ".Form.F"); //$NON-NLS-1$
        assertNotNull(owned);
        assertTrue(owned.isNested());
        assertEquals(CUBE, owned.ownerFqn());
        assertEquals(CUBE + ".forms.F", owned.formPath()); //$NON-NLS-1$
        FormObjectRef top = FormElementWriter.parseOwnedFormObject("Catalog.X.Form.F"); //$NON-NLS-1$
        assertFalse(top.isNested());
        assertEquals("Catalog.X.forms.F", top.formPath()); //$NON-NLS-1$
        assertNull(FormElementWriter.parseOwnedFormObject("CommonForm.F")); //$NON-NLS-1$
        assertNull(FormElementWriter.parseOwnedFormObject(TABLE + ".Form.F.Attribute.A")); //$NON-NLS-1$
        assertNotNull(FormElementWriter.parseNestedFormObjectCreate(TABLE + ".Form.F")); //$NON-NLS-1$
    }

    // ---- regression: the top-level shapes parse exactly as before #1149 ----

    /** The pre-#1149 {@code parseFormPath}, verbatim. */
    private static String oldParseFormPath(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if (p.length == 4 && FormElementWriter.isFormToken(p[2]))
        {
            return FormElementWriter.formPathOf(p[0], p[1], p[3]);
        }
        if (p.length == 2 && "CommonForm".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0]))) //$NON-NLS-1$
        {
            return p[0] + "." + p[1]; //$NON-NLS-1$
        }
        return null;
    }

    /** The pre-#1149 form-path / tail-start decision of {@code parse}, verbatim; {@code null} when none. */
    private static Object[] oldPrefix(String normFqn)
    {
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if (p.length >= 6 && FormElementWriter.isFormToken(p[2]))
        {
            return new Object[] {FormElementWriter.formPathOf(p[0], p[1], p[3]), 4};
        }
        if (p.length >= 4 && "CommonForm".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0]))) //$NON-NLS-1$
        {
            return new Object[] {p[0] + "." + p[1], 2}; //$NON-NLS-1$
        }
        return null;
    }

    @Test
    public void topLevelShapesParseExactlyAsBefore()
    {
        String[] types = {"Catalog", "CommonForm", RU_FORM, "ExternalDataSource", "Table", "Cube"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        String[] seg = {"X", "Form", "Forms", "forms", "Table", "Cube", "DimensionTable", "Attribute", "Handler", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
            "Column", "Field"}; //$NON-NLS-1$ //$NON-NLS-2$
        int checked = 0;
        for (String t : types)
        {
            for (int len = 1; len <= 4; len++)
            {
                checked += walk(t, len);
            }
        }
        for (String a : seg)
        {
            for (String b : seg)
            {
                for (String c : seg)
                {
                    for (String t : new String[] {"Catalog", "CommonForm", "Document"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    {
                        for (String fqn : new String[] {t + "." + a, t + "." + a + "." + b, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            t + "." + a + "." + b + "." + c, //$NON-NLS-1$ //$NON-NLS-2$
                            t + "." + a + "." + b + "." + c + "." + a + "." + b, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                            t + "." + a + "." + b + "." + c + "." + a + "." + b + "." + c, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                            t + "." + a + "." + b + "." + c + "." + a + "." + b + "." + c + "." + a}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                        {
                            assertSame(fqn);
                            checked++;
                        }
                    }
                }
            }
        }
        assertTrue(checked > 1000);
    }

    private int walk(String type, int len)
    {
        String[] seg = {"X", "Form", "forms", "Attribute"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        int n = 0;
        int total = (int)Math.pow(seg.length, len);
        for (int i = 0; i < total; i++)
        {
            StringBuilder sb = new StringBuilder(type);
            int v = i;
            for (int k = 0; k < len; k++)
            {
                sb.append('.').append(seg[v % seg.length]);
                v /= seg.length;
            }
            assertSame(sb.toString());
            n++;
        }
        return n;
    }

    /**
     * For every address that is NOT a nested EDS shape the new parsers equal the old ones. (Addresses
     * with an {@code ExternalDataSource} owner and a Table / Cube token at position 2 are the new
     * feature and are excluded.)
     */
    private static void assertSame(String fqn)
    {
        String[] p = fqn.split("\\."); //$NON-NLS-1$
        boolean nestedShape = p.length >= 4 && "ExternalDataSource".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0])) //$NON-NLS-1$
            && ("Table".equalsIgnoreCase(p[2]) || "Cube".equalsIgnoreCase(p[2])); //$NON-NLS-1$ //$NON-NLS-2$
        if (nestedShape)
        {
            return;
        }
        assertEquals(fqn, oldParseFormPath(fqn), FormElementWriter.parseFormPath(fqn));
        Object[] old = oldPrefix(fqn);
        FormAddress address = FormAddress.ofPrefix(fqn, 2);
        if (old == null)
        {
            assertNull(fqn, address);
        }
        else
        {
            assertNotNull(fqn, address);
            assertEquals(fqn, old[0], address.formPath());
            assertEquals(fqn, old[1], address.partCount);
        }
        // The exact 4-part create API is untouched.
        FormObjectRef create = FormElementWriter.parseFormObjectCreate(fqn);
        assertEquals(fqn, p.length == 4 && FormElementWriter.isFormToken(p[2]), create != null);
    }
}
