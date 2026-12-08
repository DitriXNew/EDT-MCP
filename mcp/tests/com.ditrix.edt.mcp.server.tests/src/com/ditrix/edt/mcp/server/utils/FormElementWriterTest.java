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
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.impl.DynamicEObjectImpl;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.util.EcoreEList;
import org.junit.Test;

import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import com.ditrix.edt.mcp.server.utils.FormElementWriter.FormObjectRef;
import com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;

/**
 * Tests the pure, model-independent logic of {@link FormElementWriter}: the bilingual kind-token map,
 * the form-member FQN parser, and the reflective EMF write path (button/command creation, the
 * AutoCommandBar parent, the command Action handler) against a dynamic EMF model shaped like a managed
 * form. The behaviour on the real {@code com._1c.g5.v8.dt.form.model} package is covered by the e2e
 * suite against a live form.
 *
 * <p>Russian tokens are built from code points (independently of the writer's own construction) so
 * the assertion verifies the real Cyrillic mapping, not a round-trip of the same literal.</p>
 */
public class FormElementWriterTest
{
    private static String fromCp(int... cps)
    {
        return new String(cps, 0, cps.length);
    }

    @Test
    public void testKindForEnglishTokens()
    {
        assertEquals(Kind.ATTRIBUTE, FormElementWriter.kindForToken("Attribute")); //$NON-NLS-1$
        assertEquals(Kind.ATTRIBUTE, FormElementWriter.kindForToken("attributes")); //$NON-NLS-1$
        assertEquals(Kind.COMMAND, FormElementWriter.kindForToken("Command")); //$NON-NLS-1$
        assertEquals(Kind.GROUP, FormElementWriter.kindForToken("group")); //$NON-NLS-1$
        assertEquals(Kind.DECORATION, FormElementWriter.kindForToken("Decoration")); //$NON-NLS-1$
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken("Field")); //$NON-NLS-1$
        assertEquals(Kind.BUTTON, FormElementWriter.kindForToken("Button")); //$NON-NLS-1$
        assertEquals(Kind.TABLE, FormElementWriter.kindForToken("Table")); //$NON-NLS-1$
        // The form PARAMETER - singular and plural, like every other kind (issue #396).
        assertEquals(Kind.PARAMETER, FormElementWriter.kindForToken("Parameter")); //$NON-NLS-1$
        assertEquals(Kind.PARAMETER, FormElementWriter.kindForToken("parameters")); //$NON-NLS-1$
    }

    /**
     * The parameter kind must be addressable in BOTH languages and BOTH numbers, and must not
     * collide with any other kind. A form address is the only way to reach a parameter, so a
     * missing spelling is a member that cannot be named at all (issue #396).
     */
    @Test
    public void testParameterKindIsAddressableInBothLanguages()
    {
        String ruSingular = fromCp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440);
        String ruPlural = fromCp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440, 0x044b);
        assertEquals(Kind.PARAMETER, FormElementWriter.kindForToken(ruSingular));
        assertEquals(Kind.PARAMETER, FormElementWriter.kindForToken(ruPlural));
        // Case-insensitively, as every other kind token resolves.
        assertEquals(Kind.PARAMETER, FormElementWriter.kindForToken("PARAMETER")); //$NON-NLS-1$
        assertEquals(Kind.PARAMETER,
            FormElementWriter.kindForToken(ruSingular.toUpperCase(java.util.Locale.ROOT)));

        // All four spellings are EXPORTED too, so the marker-location filter and the shared
        // nested-kind catalogue see the same set the resolver accepts.
        List<String> tokens = FormElementWriter.tokensForKind(Kind.PARAMETER);
        assertTrue(tokens.toString(), tokens.contains("parameter")); //$NON-NLS-1$
        assertTrue(tokens.toString(), tokens.contains("parameters")); //$NON-NLS-1$
        assertTrue(tokens.toString(), tokens.contains(ruSingular));
        assertTrue(tokens.toString(), tokens.contains(ruPlural));

        // A parameter is NOT an attribute: the two nearest data kinds must stay distinct.
        assertNotSame(Kind.ATTRIBUTE, FormElementWriter.kindForToken("parameter")); //$NON-NLS-1$
    }

    @Test
    public void testKindForRussianTokens()
    {
        // rekvizit -> ATTRIBUTE
        assertEquals(Kind.ATTRIBUTE, FormElementWriter.kindForToken(
            fromCp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442)));
        // komanda -> COMMAND
        assertEquals(Kind.COMMAND, FormElementWriter.kindForToken(
            fromCp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430)));
        // gruppa -> GROUP
        assertEquals(Kind.GROUP, FormElementWriter.kindForToken(
            fromCp(0x0433, 0x0440, 0x0443, 0x043f, 0x043f, 0x0430)));
        // dekoraciya -> DECORATION
        assertEquals(Kind.DECORATION, FormElementWriter.kindForToken(
            fromCp(0x0434, 0x0435, 0x043a, 0x043e, 0x0440, 0x0430, 0x0446, 0x0438, 0x044f)));
        // pole -> FIELD
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken(fromCp(0x043f, 0x043e, 0x043b, 0x0435)));
        // knopka -> BUTTON
        assertEquals(Kind.BUTTON, FormElementWriter.kindForToken(
            fromCp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0430)));
        // tablica -> TABLE
        assertEquals(Kind.TABLE, FormElementWriter.kindForToken(
            fromCp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430)));
    }

    @Test
    public void testMatchesRequestedKindRejectsAWrongKindTokenOnAnExistingName()
    {
        // resolveFormMember finds an ITEM by NAME alone, so every kind token resolves to the same
        // element. A consumer that only asks "is it non-null" therefore accepts 'Button.Price' for
        // the FIELD Price - and then filters markers by a kind segment no location carries.
        EObject form = newFormWithPriceAttribute();
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "Price", null, //$NON-NLS-1$
            "PriceAttr", null, null, false, new String[1])); //$NON-NLS-1$
        EObject field = FormElementWriter.findFormItem(form, "Price"); //$NON-NLS-1$
        assertNotNull(field);
        assertEquals("FormField", field.eClass().getName()); //$NON-NLS-1$

        assertTrue("the requested kind IS the element's kind", //$NON-NLS-1$
            FormElementWriter.matchesRequestedKind(field, ref("Field", "Price"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a FIELD must not answer to a Button address", //$NON-NLS-1$
            FormElementWriter.matchesRequestedKind(field, ref("Button", "Price"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("nor to a Group / Decoration / Table address", //$NON-NLS-1$
            FormElementWriter.matchesRequestedKind(field, ref("Group", "Price")) //$NON-NLS-1$
                || FormElementWriter.matchesRequestedKind(field, ref("Decoration", "Price")) //$NON-NLS-1$ //$NON-NLS-2$
                || FormElementWriter.matchesRequestedKind(field, ref("Table", "Price"))); //$NON-NLS-1$
        // pole / knopka - the same verdicts through the Russian tokens.
        assertTrue(FormElementWriter.matchesRequestedKind(field,
            ref(fromCp(0x043f, 0x043e, 0x043b, 0x0435), "Price"))); //$NON-NLS-1$
        assertFalse(FormElementWriter.matchesRequestedKind(field,
            ref(fromCp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0430), "Price"))); //$NON-NLS-1$
    }

    @Test
    public void testMatchesRequestedKindRejectsAnUnrecognizedKindToken()
    {
        // 'Fielld' denotes no kind at all, and resolveFormMember falls back to the by-name search
        // for ANY token - so without this check a misspelt token resolves to the real element.
        EObject form = newFormWithPriceAttribute();
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "Price", null, //$NON-NLS-1$
            "PriceAttr", null, null, false, new String[1])); //$NON-NLS-1$
        EObject field = FormElementWriter.findFormItem(form, "Price"); //$NON-NLS-1$
        assertFalse("an unrecognized kind token can be the kind of nothing", //$NON-NLS-1$
            FormElementWriter.matchesRequestedKind(field, ref("Fielld", "Price"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a missing element never matches", //$NON-NLS-1$
            FormElementWriter.matchesRequestedKind(null, ref("Field", "Price"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMatchesRequestedKindAcceptsEveryOwnKindAndTheTokenlessElements()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "PrintButton", null, //$NON-NLS-1$
            "Print", null, null, false, new String[1])); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Main", null, null, //$NON-NLS-1$
            null, null, false, new String[1]));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "Hint", null, null, //$NON-NLS-1$
            null, null, false, new String[1]));
        assertNull(FormElementWriter.createMember(form, Kind.TABLE, "Lines", null, //$NON-NLS-1$
            "Object.Lines", null, null, false, new String[1])); //$NON-NLS-1$

        assertTrue(FormElementWriter.matchesRequestedKind(
            FormElementWriter.findFormItem(form, "PrintButton"), ref("Button", "PrintButton"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(FormElementWriter.matchesRequestedKind(
            FormElementWriter.findFormItem(form, "Main"), ref("Group", "Main"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(FormElementWriter.matchesRequestedKind(
            FormElementWriter.findFormItem(form, "Hint"), ref("Decoration", "Hint"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(FormElementWriter.matchesRequestedKind(
            FormElementWriter.findFormItem(form, "Lines"), ref("Table", "Lines"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // An ATTRIBUTE / COMMAND is resolved from its OWN containment, so its kind is already
        // guaranteed by the lookup and must not be second-guessed here.
        assertTrue(FormElementWriter.matchesRequestedKind(
            FormElementWriter.findFormCommand(form, "Print"), ref("Command", "Print"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // The auto command bar is an element NO kind token denotes: it stays addressable by name,
        // exactly as before, so the check must not narrow the supported addresses.
        EObject bar = FormElementWriter.findFormItem(form, "FormCommandBar"); //$NON-NLS-1$
        assertNotNull(bar);
        assertTrue("an element no kind token denotes must stay addressable", //$NON-NLS-1$
            FormElementWriter.matchesRequestedKind(bar, ref("Group", "FormCommandBar"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A form carrying one form attribute, so a bound FIELD can be created on it. */
    private static EObject newFormWithPriceAttribute()
    {
        EObject form = newForm();
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "PriceAttr"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        return form;
    }

    /** A form-member ref for the fixture form, addressed with the given kind token / leaf name. */
    private static FormMemberRef ref(String kindToken, String name)
    {
        FormMemberRef parsed =
            FormElementWriter.parse("Catalog.Products.Form.ItemForm." + kindToken + "." + name); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("the probe FQN must parse as a form member", parsed); //$NON-NLS-1$
        return parsed;
    }

    @Test
    public void testCreateTableWithColumns()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createTable(form, "Goods", null, "Object.Goods", //$NON-NLS-1$ //$NON-NLS-2$
            java.util.Arrays.asList("Product", "Quantity"), null, null, false, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
        EObject table = FormElementWriter.findFormItem(form, "Goods"); //$NON-NLS-1$
        assertNotNull(table);
        assertEquals("Table", table.eClass().getName()); //$NON-NLS-1$
        // The table carries its OWN command bar (a normal item, not the form-root -1 sentinel).
        EObject bar = (EObject)table.eGet(feature(table, "autoCommandBar")); //$NON-NLS-1$
        assertNotNull(bar);
        assertEquals("GoodsCommandBar", bar.eGet(feature(bar, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        // Columns: the standard LineNumber label column FIRST, then one input column per attribute.
        List<?> columns = (List<?>)table.eGet(feature(table, "items")); //$NON-NLS-1$
        assertEquals(3, columns.size());
        EObject lineNo = (EObject)columns.get(0);
        assertEquals("GoodsLineNumber", lineNo.eGet(feature(lineNo, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("InputField", literalOf(lineNo, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject productCol = FormElementWriter.findFormItem(form, "GoodsProduct"); //$NON-NLS-1$
        assertNotNull(productCol);
        assertEquals("InputField", literalOf(productCol, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(FormElementWriter.findFormItem(form, "GoodsQuantity")); //$NON-NLS-1$
        // Each column carries the designer auto-children with an allocated (nonzero) id.
        EObject menu = (EObject)productCol.eGet(feature(productCol, "contextMenu")); //$NON-NLS-1$
        assertNotNull(menu);
        assertTrue(((Integer)menu.eGet(feature(menu, "id"))).intValue() > 0); //$NON-NLS-1$
    }

    @Test
    public void testCreateTableAdditionsAreEnabled()
    {
        // The table's search-string / view-status / search-control additions are Visible items whose
        // 'enabled' model default is FALSE (see testCreateButtonAtRootIsEnabledUsualButton). If they are
        // left un-enabled the open form editor renders them grey/read-only - the exact symptom that a
        // designer-created table never shows. They must be created enabled, like the table and its columns.
        EObject form = newForm();
        assertNull(FormElementWriter.createTable(form, "Goods", null, "Object.Goods", //$NON-NLS-1$ //$NON-NLS-2$
            java.util.Arrays.asList("Product", "Quantity"), null, null, false, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
        EObject table = FormElementWriter.findFormItem(form, "Goods"); //$NON-NLS-1$
        assertNotNull(table);
        for (String additionFeature : new String[] {"searchStringAddition", "viewStatusAddition", //$NON-NLS-1$ //$NON-NLS-2$
            "searchControlAddition"}) //$NON-NLS-1$
        {
            EObject addition = (EObject)table.eGet(feature(table, additionFeature));
            assertNotNull(additionFeature + " was not created", addition); //$NON-NLS-1$
            // The fix: additions must be created enabled, else the open editor renders them grey.
            assertEquals(additionFeature + " must be enabled", //$NON-NLS-1$
                Boolean.TRUE, addition.eGet(feature(addition, "enabled"))); //$NON-NLS-1$
            // ...but ONLY enabled - the designer keeps additions at visible=false; setting it (e.g. via
            // applyVisibleDefaults) would diverge from a designer-built table.
            assertEquals(additionFeature + " must stay visible=false", //$NON-NLS-1$
                Boolean.FALSE, addition.eGet(feature(addition, "visible"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testCreateTableAdditionsRussianAutoNames()
    {
        // In a Russian script variant the three table additions must get LOCALIZED name suffixes, just
        // like the command bar (КоманднаяПанель) and LineNumber (НомерСтроки). Verified against EDT's
        // ru report_variant.form template: СтрокаПоиска / СостояниеПросмотра / УправлениеПоиском. An
        // English suffix here (e.g. "TSearchString") would break byte-identity with the designer.
        EObject form = newForm();
        assertNull(FormElementWriter.createTable(form, "T", null, "Object.Goods", //$NON-NLS-1$ //$NON-NLS-2$
            java.util.Collections.emptyList(), null, null, true, new String[1]));
        EObject table = FormElementWriter.findFormItem(form, "T"); //$NON-NLS-1$
        assertNotNull(table);
        // СтрокаПоиска / СостояниеПросмотра / УправлениеПоиском, built independently from code points.
        String searchString = fromCp(0x0421, 0x0442, 0x0440, 0x043e, 0x043a, 0x0430, 0x041f, 0x043e,
            0x0438, 0x0441, 0x043a, 0x0430);
        String viewStatus = fromCp(0x0421, 0x043e, 0x0441, 0x0442, 0x043e, 0x044f, 0x043d, 0x0438, 0x0435,
            0x041f, 0x0440, 0x043e, 0x0441, 0x043c, 0x043e, 0x0442, 0x0440, 0x0430);
        String searchControl = fromCp(0x0423, 0x043f, 0x0440, 0x0430, 0x0432, 0x043b, 0x0435, 0x043d,
            0x0438, 0x0435, 0x041f, 0x043e, 0x0438, 0x0441, 0x043a, 0x043e, 0x043c);
        assertAdditionName(table, "searchStringAddition", "T" + searchString); //$NON-NLS-1$ //$NON-NLS-2$
        assertAdditionName(table, "viewStatusAddition", "T" + viewStatus); //$NON-NLS-1$ //$NON-NLS-2$
        assertAdditionName(table, "searchControlAddition", "T" + searchControl); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void assertAdditionName(EObject table, String additionFeature, String expectedName)
    {
        EObject addition = (EObject)table.eGet(feature(table, additionFeature));
        assertNotNull(additionFeature + " was not created", addition); //$NON-NLS-1$
        assertEquals(additionFeature + " must use the localized suffix", //$NON-NLS-1$
            expectedName, addition.eGet(feature(addition, "name"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateTableRequiresDataPath()
    {
        EObject form = newForm();
        String err = FormElementWriter.createTable(form, "T", null, null, //$NON-NLS-1$
            java.util.Collections.emptyList(), null, null, false, new String[1]);
        assertNotNull(err);
        assertTrue(err.contains("dataPath")); //$NON-NLS-1$
    }

    @Test
    public void testCreateTableViaCreateMemberIsColumnLess()
    {
        // Through createMember (no metadata) a table gets only the standard LineNumber column.
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.TABLE, "Lines", null, //$NON-NLS-1$
            "Object.Lines", null, null, false, new String[1])); //$NON-NLS-1$
        EObject table = FormElementWriter.findFormItem(form, "Lines"); //$NON-NLS-1$
        assertNotNull(table);
        assertEquals(1, ((List<?>)table.eGet(feature(table, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testKindForUnknownAndNull()
    {
        assertNull(FormElementWriter.kindForToken("Nonsense")); //$NON-NLS-1$
        assertNull(FormElementWriter.kindForToken(null));
    }

    @Test
    public void testParseManagedFormMember()
    {
        FormMemberRef ref = FormElementWriter.parse("Catalog.Products.Form.ItemForm.Command.Refresh"); //$NON-NLS-1$
        assertNotNull(ref);
        // The form path is normalized to the 'forms' shape resolveMdForm expects.
        assertEquals("Catalog.Products.forms.ItemForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Command", ref.kindToken); //$NON-NLS-1$
        assertEquals("Refresh", ref.name); //$NON-NLS-1$
    }

    @Test
    public void testParseManagedFormMemberRussianToken()
    {
        // "Форма" (forma) as the form token is accepted and normalized to 'forms'.
        String fqn = "Catalog.Products." + fromCp(0x0444, 0x043e, 0x0440, 0x043c, 0x0430) //$NON-NLS-1$
            + ".ItemForm.Attribute.A"; //$NON-NLS-1$
        FormMemberRef ref = FormElementWriter.parse(fqn);
        assertNotNull(ref);
        assertEquals("Catalog.Products.forms.ItemForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Attribute", ref.kindToken); //$NON-NLS-1$
        assertEquals("A", ref.name); //$NON-NLS-1$
    }

    @Test
    public void testIsHandlerToken()
    {
        assertEquals(Boolean.TRUE, Boolean.valueOf(FormElementWriter.isHandlerToken("Handler"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, Boolean.valueOf(FormElementWriter.isHandlerToken("handler"))); //$NON-NLS-1$
        // obrabotchik -> handler
        assertEquals(Boolean.TRUE, Boolean.valueOf(FormElementWriter.isHandlerToken(
            fromCp(0x043e, 0x0431, 0x0440, 0x0430, 0x0431, 0x043e, 0x0442, 0x0447, 0x0438, 0x043a))));
        assertEquals(Boolean.FALSE, Boolean.valueOf(FormElementWriter.isHandlerToken("Command"))); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, Boolean.valueOf(FormElementWriter.isHandlerToken(null)));
        // a Handler token is NOT a member Kind (it routes to the handler path, not createMember)
        assertNull(FormElementWriter.kindForToken("Handler")); //$NON-NLS-1$
    }

    @Test
    public void testParseHandlerFqnRoutesAsHandler()
    {
        // Form-level handler: leaf is the event name; the token routes to the handler path.
        FormMemberRef ref = FormElementWriter.parse("Catalog.Products.Form.ItemForm.Handler.OnOpen"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("Catalog.Products.forms.ItemForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Handler", ref.kindToken); //$NON-NLS-1$
        assertEquals("OnOpen", ref.name); //$NON-NLS-1$
        // A form-level handler is NOT item-level.
        assertNull(ref.itemName);
        assertEquals(Boolean.FALSE, Boolean.valueOf(ref.isItemLevel()));
    }

    @Test
    public void testParseItemLevelHandlerManagedForm()
    {
        // Item-level handler: ItemKind.ItemName.Handler.Event (the leaf is the event, the item carries
        // the owning element name).
        FormMemberRef ref =
            FormElementWriter.parse("Catalog.Products.Form.ItemForm.Field.Price.Handler.OnChange"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("Catalog.Products.forms.ItemForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Handler", ref.kindToken); //$NON-NLS-1$
        assertEquals("OnChange", ref.name); //$NON-NLS-1$
        assertEquals("Field", ref.itemKindToken); //$NON-NLS-1$
        assertEquals("Price", ref.itemName); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, Boolean.valueOf(ref.isItemLevel()));
    }

    @Test
    public void testParseItemLevelHandlerCommonForm()
    {
        FormMemberRef ref =
            FormElementWriter.parse("CommonForm.MyForm.Field.Price.Handler.OnChange"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("CommonForm.MyForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Handler", ref.kindToken); //$NON-NLS-1$
        assertEquals("OnChange", ref.name); //$NON-NLS-1$
        assertEquals("Field", ref.itemKindToken); //$NON-NLS-1$
        assertEquals("Price", ref.itemName); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, Boolean.valueOf(ref.isItemLevel()));
    }

    @Test
    public void testParseItemLevelNonHandlerReturnsNull()
    {
        // A 4-token remainder whose third token is NOT a handler token is not a recognized form member.
        assertNull(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Field.Price.Command.X")); //$NON-NLS-1$
        // A 3-token remainder (odd length) is not a recognized form member either.
        assertNull(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Field.Price.Handler")); //$NON-NLS-1$
    }

    @Test
    public void testParseCommonFormMember()
    {
        FormMemberRef ref = FormElementWriter.parse("CommonForm.MyForm.Attribute.Field1"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("CommonForm.MyForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Attribute", ref.kindToken); //$NON-NLS-1$
        assertEquals("Field1", ref.name); //$NON-NLS-1$
    }

    @Test
    public void testParseFormPathManagedAndCommon()
    {
        // A managed-form FQN (Type.Object.Form.FormName) normalizes to the 'forms' shape resolveMdForm
        // expects; the form token is bilingual.
        assertEquals("Catalog.Products.forms.ItemForm", //$NON-NLS-1$
            FormElementWriter.parseFormPath("Catalog.Products.Form.ItemForm")); //$NON-NLS-1$
        assertEquals("Catalog.Products.forms.ItemForm", //$NON-NLS-1$
            FormElementWriter.parseFormPath("Catalog.Products.Forms.ItemForm")); //$NON-NLS-1$
        // Russian "Форма" (forma) form token.
        String ru = "Catalog.Products." + fromCp(0x0444, 0x043e, 0x0440, 0x043c, 0x0430) + ".ItemForm"; //$NON-NLS-1$
        assertEquals("Catalog.Products.forms.ItemForm", FormElementWriter.parseFormPath(ru)); //$NON-NLS-1$
        // A CommonForm (2 parts) IS a form.
        assertEquals("CommonForm.MyForm", FormElementWriter.parseFormPath("CommonForm.MyForm")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testParseFormPathRejectsNonForm()
    {
        // A plain top object is NOT a form FQN (must fall through to the normal object path).
        assertNull(FormElementWriter.parseFormPath("Catalog.Products")); //$NON-NLS-1$
        // A 4-part mdclass member (no form token at position 2) is not a form FQN.
        assertNull(FormElementWriter.parseFormPath("Catalog.Products.Attribute.Weight")); //$NON-NLS-1$
        // A nested member FQN is not a form FQN.
        assertNull(FormElementWriter.parseFormPath("Catalog.Products.TabularSection.Lines.Attribute.Qty")); //$NON-NLS-1$
        assertNull(FormElementWriter.parseFormPath(null));
    }

    @Test
    public void testParseNonFormFqnReturnsNull()
    {
        // A plain mdclass member (no form token at position 2) is NOT a form member.
        assertNull(FormElementWriter.parse("Catalog.Products.Attribute.Weight")); //$NON-NLS-1$
        assertNull(FormElementWriter.parse("Catalog.Products.TabularSection.Lines.Attribute.Qty")); //$NON-NLS-1$
        // A top object / too-short FQN is not a form member.
        assertNull(FormElementWriter.parse("Catalog.Products")); //$NON-NLS-1$
        assertNull(FormElementWriter.parse(null));
    }

    // ---- form-OBJECT create FQN parse ------------------------------------------------------------

    @Test
    public void testParseFormObjectCreateManaged()
    {
        // A 4-part form FQN addresses the FORM OBJECT to create (owner type/name + form name).
        FormObjectRef ref = FormElementWriter.parseFormObjectCreate("Catalog.Products.Form.ItemForm"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("Catalog", ref.ownerType); //$NON-NLS-1$
        assertEquals("Products", ref.ownerName); //$NON-NLS-1$
        assertEquals("ItemForm", ref.formName); //$NON-NLS-1$
        assertEquals("Catalog.Products", ref.ownerFqn()); //$NON-NLS-1$
    }

    @Test
    public void testParseFormObjectCreateBilingualFormToken()
    {
        // The form token is bilingual: "Форма" (forma) and "Forms" are both accepted.
        String ru = "Catalog.Products." + fromCp(0x0444, 0x043e, 0x0440, 0x043c, 0x0430) + ".F"; //$NON-NLS-1$
        FormObjectRef ref = FormElementWriter.parseFormObjectCreate(ru);
        assertNotNull(ref);
        assertEquals("F", ref.formName); //$NON-NLS-1$
        assertNotNull(FormElementWriter.parseFormObjectCreate("Document.Inv.Forms.MainForm")); //$NON-NLS-1$
    }

    @Test
    public void testParseFormObjectCreateRejectsNonFormObject()
    {
        // A form MEMBER FQN (6 parts) is NOT a form-object create (it routes to parse()).
        assertNull(FormElementWriter.parseFormObjectCreate("Catalog.Products.Form.ItemForm.Attribute.A")); //$NON-NLS-1$
        // A 4-part mdclass member (no form token at position 2) is not a form-object create.
        assertNull(FormElementWriter.parseFormObjectCreate("Catalog.Products.Attribute.Weight")); //$NON-NLS-1$
        // A CommonForm (2 parts) IS a top object - created via the normal top-level path, not here.
        assertNull(FormElementWriter.parseFormObjectCreate("CommonForm.MyForm")); //$NON-NLS-1$
        // A plain top object / null is not a form-object create.
        assertNull(FormElementWriter.parseFormObjectCreate("Catalog.Products")); //$NON-NLS-1$
        assertNull(FormElementWriter.parseFormObjectCreate(null));
    }

    // ---- form-token predicate (shared with MetadataPathResolver) ---------------------------------

    @Test
    public void testIsFormTokenAcceptsEnglishAndRussianSingularPlural()
    {
        assertTrue(FormElementWriter.isFormToken("Form")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isFormToken("forms")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isFormToken("FORMS")); //$NON-NLS-1$
        // Forma (capital F-cyrillic, the predicate lowercases) -> accepted.
        assertTrue(FormElementWriter.isFormToken(fromCp(0x0424, 0x043e, 0x0440, 0x043c, 0x0430)));
        // Formy (plural) -> accepted.
        assertTrue(FormElementWriter.isFormToken(fromCp(0x0424, 0x043e, 0x0440, 0x043c, 0x044b)));
    }

    @Test
    public void testIsFormTokenRejectsOthers()
    {
        assertFalse(FormElementWriter.isFormToken("Template")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isFormToken("CommonForm")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isFormToken("")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isFormToken(null));
    }

    // ---- move / reorder position resolution ------------------------------------------------------

    private static final List<String> SIBLINGS = Arrays.asList("A", "B", "C"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @Test
    public void testPositionLastAndDefault()
    {
        // null / blank / "last" -> the end (the dest list already EXCLUDES the moved item).
        assertEquals(3, FormElementWriter.resolveMovePosition(null, SIBLINGS, "X")); //$NON-NLS-1$
        assertEquals(3, FormElementWriter.resolveMovePosition("", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, FormElementWriter.resolveMovePosition("last", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, FormElementWriter.resolveMovePosition("LAST", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPositionFirst()
    {
        assertEquals(0, FormElementWriter.resolveMovePosition("first", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, FormElementWriter.resolveMovePosition("First", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPositionBeforeAndAfter()
    {
        // before:<name> = the sibling's own index; after:<name> = its index + 1 (case-insensitive).
        assertEquals(0, FormElementWriter.resolveMovePosition("before:A", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, FormElementWriter.resolveMovePosition("before:B", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, FormElementWriter.resolveMovePosition("after:A", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, FormElementWriter.resolveMovePosition("after:C", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, FormElementWriter.resolveMovePosition("BEFORE:c", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPositionInteger()
    {
        // A plain integer is the desired FINAL 0-based index as-is (no off-by-one compensation).
        assertEquals(0, FormElementWriter.resolveMovePosition("0", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(2, FormElementWriter.resolveMovePosition(" 2 ", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        // An index beyond the list end is returned verbatim; moveItem() then clamps it to the end.
        assertEquals(9, FormElementWriter.resolveMovePosition("9", SIBLINGS, "X")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPositionMalformedRejected()
    {
        assertMoveError("nonsense", SIBLINGS, "X", "Invalid position"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertMoveError("-1", SIBLINGS, "X", "zero or positive"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testPositionUnknownSiblingRejected()
    {
        assertMoveError("before:Z", SIBLINGS, "X", "not found"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertMoveError("after:", SIBLINGS, "X", "missing a sibling name"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testPositionCannotReferenceMovedItem()
    {
        // A before:/after: must not name the moved item itself (it is absent from the dest list anyway).
        assertMoveError("before:B", SIBLINGS, "B", "the moved item itself"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertMoveError("after:b", SIBLINGS, "B", "the moved item itself"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testPositionFirstLastOnEmptyDest()
    {
        // Into an empty group both first and last resolve to index 0.
        List<String> empty = Collections.emptyList();
        assertEquals(0, FormElementWriter.resolveMovePosition("first", empty, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, FormElementWriter.resolveMovePosition("last", empty, "X")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(0, FormElementWriter.resolveMovePosition(null, empty, "X")); //$NON-NLS-1$
    }

    private static void assertMoveError(String position, List<String> dest, String moved, String fragment)
    {
        try
        {
            FormElementWriter.resolveMovePosition(position, dest, moved);
            fail("expected a RuntimeException for position '" + position + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (RuntimeException e)
        {
            assertNotNull(e.getMessage());
            assertTrue("message should mention '" + fragment + "' but was: " + e.getMessage(), //$NON-NLS-1$ //$NON-NLS-2$
                e.getMessage().contains(fragment));
            // A malformed 'position' is the CALLER's input being rejected, so it must be MARKED:
            // unmarked, an ordinary bad argument keeps logging ERROR with a stack (issue #593).
            assertEquals("a position refusal must be marked, or it logs as a server error", //$NON-NLS-1$
                e.getMessage(), Refusals.messageOf(e));
        }
    }

    // ==================== reflective write path (dynamic form-like EMF model) ====================

    @Test
    public void testCreateCommandSetsUseAndCurrentRowUse()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject command = FormElementWriter.findFormCommand(form, "Print"); //$NON-NLS-1$
        assertNotNull(command);
        // The platform factory's defaults: use=AdjustableBoolean(common=true), currentRowUse=Auto.
        EObject use = (EObject)command.eGet(feature(command, "use")); //$NON-NLS-1$
        assertNotNull("a created command must carry its 'use' AdjustableBoolean", use); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, use.eGet(feature(use, "common"))); //$NON-NLS-1$
        assertEquals("Auto", literalOf(command, "currentRowUse")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateButtonAtRootIsEnabledUsualButton()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        String[] createdKind = new String[1];
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "PrintButton", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, createdKind));
        assertEquals("Button", createdKind[0]); //$NON-NLS-1$
        EObject button = FormElementWriter.findFormItem(form, "PrintButton"); //$NON-NLS-1$
        assertNotNull(button);
        // Issue #138 bug 3: the model default of 'enabled' is FALSE - a created button must be
        // explicitly enabled (and visible), like a designer-created one.
        assertEquals(Boolean.TRUE, button.eGet(feature(button, "enabled"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, button.eGet(feature(button, "visible"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, button.eGet(feature(button, "commandUniqueness"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, button.eGet(feature(button, "autoMaxWidth"))); //$NON-NLS-1$
        assertEquals("UsualButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("UserCmds", literalOf(button, "placementArea")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject userVisible = (EObject)button.eGet(feature(button, "userVisible")); //$NON-NLS-1$
        assertNotNull(userVisible);
        assertEquals(Boolean.TRUE, userVisible.eGet(feature(userVisible, "common"))); //$NON-NLS-1$
    }

    @Test
    public void testButtonBindsToRootStandardCommandByEnglishAndRussianName()
    {
        EObject form = newForm();
        EObject standard = newStandardCommand("SaveValues", "СохранитьЗначения"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "commands", standard); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "SaveEn", null, //$NON-NLS-1$
            "SaveValues", null, null, false, null)); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "SaveRu", null, //$NON-NLS-1$
            "СохранитьЗначения", null, null, false, null)); //$NON-NLS-1$

        assertSame(standard, buttonCommand(FormElementWriter.findFormItem(form, "SaveEn"))); //$NON-NLS-1$
        assertSame(standard, buttonCommand(FormElementWriter.findFormItem(form, "SaveRu"))); //$NON-NLS-1$
    }

    @Test
    public void testButtonBindsToQualifiedRootAndOwningItemStandardCommands()
    {
        EObject form = newForm();
        EObject save = newStandardCommand("SaveValues", "СохранитьЗначения"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "commands", save); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "QualifiedRoot", null, //$NON-NLS-1$
            "StandardCommand.SaveValues", null, null, false, null)); //$NON-NLS-1$
        assertSame(save, buttonCommand(FormElementWriter.findFormItem(form, "QualifiedRoot"))); //$NON-NLS-1$

        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "ListTable"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "id"), Integer.valueOf(10)); //$NON-NLS-1$
        EObject bar = newObject(MODEL.autoCommandBar);
        bar.eSet(feature(bar, "name"), "ListTableCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        bar.eSet(feature(bar, "id"), Integer.valueOf(11)); //$NON-NLS-1$
        table.eSet(feature(table, "autoCommandBar"), bar); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        EObject filter = newStandardCommand("AddFilterItem", "ДобавитьЭлементОтбора"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(table, "commands", filter); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "QualifiedItemLong", //$NON-NLS-1$
            "ListTable.AutoCommandBar", "Item.ListTable.StandardCommand.AddFilterItem", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "QualifiedItemShort", //$NON-NLS-1$
            "ListTable.AutoCommandBar", "ListTable.StandardCommand.ДобавитьЭлементОтбора", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        assertSame(filter,
            buttonCommand(FormElementWriter.findFormItem(form, "QualifiedItemLong"))); //$NON-NLS-1$
        assertSame(filter,
            buttonCommand(FormElementWriter.findFormItem(form, "QualifiedItemShort"))); //$NON-NLS-1$

        // Naming the source explicitly is what the qualified spelling is FOR: this button sits at
        // the form ROOT, not inside the table, and still binds the table's command - the shape the
        // designer produces when a filter button lives beside its list rather than in its own bar.
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "QualifiedFromOutside", //$NON-NLS-1$
            null, "Item.ListTable.StandardCommand.AddFilterItem", null, null, false, null)); //$NON-NLS-1$
        assertSame(filter,
            buttonCommand(FormElementWriter.findFormItem(form, "QualifiedFromOutside"))); //$NON-NLS-1$
    }

    @Test
    public void testMissingButtonCommandListsAvailableRootAndItemStandardCommands()
    {
        EObject form = newForm();
        addTo(form, "commands", newStandardCommand("SaveValues", "СохранитьЗначения")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "ListTable"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject bar = newObject(MODEL.autoCommandBar);
        table.eSet(feature(table, "autoCommandBar"), bar); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        addTo(table, "commands", //$NON-NLS-1$
            newStandardCommand("AddFilterItem", "ДобавитьЭлементОтбора")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject button = newObject(modelClass("Button")); //$NON-NLS-1$
        button.eSet(feature(button, "name"), "Probe"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(bar, "items", button); //$NON-NLS-1$

        String error = FormElementWriter.rebindButtonCommand(form, button, "NoSuchCommand"); //$NON-NLS-1$

        assertNotNull(error);
        assertTrue(error, error.contains("NoSuchCommand")); //$NON-NLS-1$
        assertTrue(error, error.contains("Available standard commands")); //$NON-NLS-1$
        assertTrue(error, error.contains("Item.ListTable.StandardCommand.AddFilterItem")); //$NON-NLS-1$
        assertTrue(error, error.contains("StandardCommand.SaveValues")); //$NON-NLS-1$
        assertTrue(error, error.contains("create_metadata")); //$NON-NLS-1$
    }

    // ---- issue #1139: Form.Command.<Name>, same-form FQN and the Form. prefix of standard commands ----

    private static final String RU_CATALOG =
        fromCp(0x0421, 0x043f, 0x0440, 0x0430, 0x0432, 0x043e, 0x0447, 0x043d, 0x0438, 0x043a);
    private static final String RU_COMMON_FORM =
        fromCp(0x041e, 0x0431, 0x0449, 0x0430, 0x044f, 0x0424, 0x043e, 0x0440, 0x043c, 0x0430);
    private static final String RU_FORM_TOKEN = fromCp(0x0424, 0x043e, 0x0440, 0x043c, 0x0430);

    /** A form linked to a real Catalog.Products / ItemForm MD form. */
    private static EObject newOwnedForm()
    {
        EObject form = newForm();
        com._1c.g5.v8.dt.metadata.mdclass.Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Products"); //$NON-NLS-1$
        com._1c.g5.v8.dt.metadata.mdclass.CatalogForm mdForm = MdClassFactory.eINSTANCE.createCatalogForm();
        mdForm.setName("ItemForm"); //$NON-NLS-1$
        catalog.getForms().add(mdForm);
        form.eSet(feature(form, "mdForm"), mdForm); //$NON-NLS-1$
        return form;
    }

    private static EObject addCustomCommand(EObject form, String name)
    {
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, name, null, null, null, null,
            false, null));
        return FormElementWriter.findFormCommand(form, name);
    }

    private static void assertButtonBinds(EObject form, String buttonName, String command, EObject expected)
    {
        assertNull(command, FormElementWriter.createMember(form, Kind.BUTTON, buttonName, null, command,
            null, null, false, null));
        assertSame(command, expected, buttonCommand(FormElementWriter.findFormItem(form, buttonName)));
    }

    @Test
    public void testButtonCommandFormCommandPrefixAndSameFormFqnBindLikeBareName()
    {
        EObject form = newOwnedForm();
        EObject command = addCustomCommand(form, "Refresh"); //$NON-NLS-1$

        assertButtonBinds(form, "Bare", "Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "Prefixed", "Form.Command.Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "FqnEn", "Catalog.Products.Form.ItemForm.Command.Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "FqnRu", //$NON-NLS-1$
            RU_CATALOG + ".Products." + RU_FORM_TOKEN + ".ItemForm." + RU_COMMAND + ".Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testButtonCommandFqnOfAnotherFormIsRefusedNotBoundToLocalCommand()
    {
        EObject form = newOwnedForm();
        addCustomCommand(form, "Refresh"); //$NON-NLS-1$
        for (String foreign : new String[] {"Catalog.Products.Form.OtherForm.Command.Refresh", //$NON-NLS-1$
            "Catalog.Other.Form.ItemForm.Command.Refresh", //$NON-NLS-1$
            "Document.Products.Form.ItemForm.Command.Refresh", //$NON-NLS-1$
            "CommonForm.ItemForm.Command.Refresh", //$NON-NLS-1$
            "ExternalDataSource.Products.Table.X.Form.ItemForm.Command.Refresh", //$NON-NLS-1$
            "Catalog.Other.Form.ItemForm.Command."}) //$NON-NLS-1$
        {
            String error = FormElementWriter.createMember(form, Kind.BUTTON, "Foreign", null, foreign, //$NON-NLS-1$
                null, null, false, null);
            assertNotNull(foreign, error);
            assertTrue(error, error.contains("not the form being edited")); //$NON-NLS-1$
            assertTrue(error, error.contains("Form commands: Refresh")); //$NON-NLS-1$
            assertNull(foreign, FormElementWriter.findFormItem(form, "Foreign")); //$NON-NLS-1$
        }
    }

    @Test
    public void testButtonCommandFqnWithoutVerifiableOwnFormIsRefused()
    {
        EObject form = newForm();
        addCustomCommand(form, "Refresh"); //$NON-NLS-1$
        String error = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, //$NON-NLS-1$
            "Catalog.Products.Form.ItemForm.Command.Refresh", null, null, false, null); //$NON-NLS-1$
        assertNotNull(error);
        assertTrue(error, error.contains("could not be determined")); //$NON-NLS-1$
        assertBareNameStillWorks(form);
    }

    @Test
    public void testButtonCommandFqnOfNestedFormDetachedFromItsSourceIsRefused()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        com._1c.g5.v8.dt.metadata.mdclass.TableForm mdForm = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createTableForm(), "TF"); //$NON-NLS-1$
        f.table.getForms().add(mdForm);
        f.table.eSet(f.table.eClass().getEStructuralFeature("parentDataSource"), null); //$NON-NLS-1$
        EObject form = newFormOf(mdForm);
        addCustomCommand(form, "Refresh"); //$NON-NLS-1$
        String error = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, //$NON-NLS-1$
            "ExternalDataSource.Eds.Table.T.Form.TF.Command.Refresh", null, null, false, null); //$NON-NLS-1$
        assertNotNull(error);
        assertTrue(error, error.contains("could not be determined")); //$NON-NLS-1$
        assertNull(FormElementWriter.findFormItem(form, "B")); //$NON-NLS-1$
    }

    private static void assertBareNameStillWorks(EObject form)
    {
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "Bare", null, "Refresh", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, false, null));
    }

    @Test
    public void testButtonCommandFormPrefixOnStandardCommands()
    {
        EObject form = newOwnedForm();
        EObject save = newStandardCommand("SaveValues", "SaveValuesRu"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "commands", save); //$NON-NLS-1$
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "ListTable"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "id"), Integer.valueOf(10)); //$NON-NLS-1$
        EObject bar = newObject(MODEL.autoCommandBar);
        bar.eSet(feature(bar, "name"), "ListTableCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        bar.eSet(feature(bar, "id"), Integer.valueOf(11)); //$NON-NLS-1$
        table.eSet(feature(table, "autoCommandBar"), bar); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        EObject filter = newStandardCommand("AddFilterItem", "AddFilterItemRu"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(table, "commands", filter); //$NON-NLS-1$

        assertButtonBinds(form, "RootPrefixed", "Form.StandardCommand.SaveValues", save); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "ItemPrefixed", //$NON-NLS-1$
            "Form.Item.ListTable.StandardCommand.AddFilterItem", filter); //$NON-NLS-1$
        assertButtonBinds(form, "ItemUnprefixed", "Item.ListTable.StandardCommand.AddFilterItem", filter); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "RootUnprefixed", "StandardCommand.SaveValues", save); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testButtonCommandUnknownListsFormCommandsAndSuggestsCreateOnlyWhenAbsent()
    {
        EObject form = newOwnedForm();
        addCustomCommand(form, "Refresh"); //$NON-NLS-1$
        addCustomCommand(form, "Print"); //$NON-NLS-1$

        String missing = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, "Form.Command.Nope", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null);
        assertNotNull(missing);
        assertTrue(missing, missing.contains("Form commands: Refresh, Print")); //$NON-NLS-1$
        assertTrue(missing, missing.contains("Accepted formats")); //$NON-NLS-1$
        assertTrue(missing, missing.contains("create it first with create_metadata")); //$NON-NLS-1$

        // A bare-looking dotted value whose leaf names an existing command must not say "create first".
        String existing = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, "Wrong.Refresh", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null);
        assertNotNull(existing);
        assertTrue(existing, existing.contains("A form command named 'Refresh' exists")); //$NON-NLS-1$
        assertFalse(existing, existing.contains("create it first")); //$NON-NLS-1$
    }

    @Test
    public void testButtonCommandFormCommandListIsBounded()
    {
        EObject form = newOwnedForm();
        for (int i = 0; i < 25; i++)
        {
            addCustomCommand(form, "Cmd" + i); //$NON-NLS-1$
        }
        String error = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, "Missing", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, false, null);
        assertTrue(error, error.contains("(+5 more)")); //$NON-NLS-1$
        assertFalse(error, error.contains("Cmd24")); //$NON-NLS-1$
    }

    @Test
    public void testButtonCommandFormCommandPrefixRebindsExistingButton()
    {
        EObject form = newOwnedForm();
        EObject command = addCustomCommand(form, "Refresh"); //$NON-NLS-1$
        EObject other = addCustomCommand(form, "Print"); //$NON-NLS-1$
        assertButtonBinds(form, "B", "Print", other); //$NON-NLS-1$ //$NON-NLS-2$
        EObject button = FormElementWriter.findFormItem(form, "B"); //$NON-NLS-1$
        assertNull(FormElementWriter.rebindButtonCommand(form, button, "Form.Command.Refresh")); //$NON-NLS-1$
        assertSame(command, buttonCommand(button));
        assertNull(FormElementWriter.rebindButtonCommand(form, button,
            "Catalog.Products.Form.ItemForm.Command.Print")); //$NON-NLS-1$
        assertSame(other, buttonCommand(button));
        String foreign = FormElementWriter.rebindButtonCommand(form, button,
            "Catalog.Products.Form.OtherForm.Command.Refresh"); //$NON-NLS-1$
        assertNotNull(foreign);
        assertSame(other, buttonCommand(button));
    }

    @Test
    public void testButtonCommandUnresolvedStandardAddressDoesNotSteerToSameNamedCustomCommand()
    {
        EObject form = newOwnedForm();
        addCustomCommand(form, "Delete"); //$NON-NLS-1$

        String typo = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, //$NON-NLS-1$ //$NON-NLS-2$
            "Item.ListTabl.StandardCommand.Delete", null, null, false, null); //$NON-NLS-1$
        assertNotNull(typo);
        assertTrue(typo, typo.contains("Form commands: Delete")); //$NON-NLS-1$
        assertFalse(typo, typo.contains("A form command named")); //$NON-NLS-1$
        assertTrue(typo, typo.contains("this form's full Command FQN")); //$NON-NLS-1$
    }

    @Test
    public void testButtonCommandCommonFormAcceptsItsOwnFqn()
    {
        EObject form = newForm();
        CommonForm common = MdClassFactory.eINSTANCE.createCommonForm();
        common.setName("F"); //$NON-NLS-1$
        // A real CommonForm is a top-level resource root: the EMF model has no containment of it
        // (Configuration.commonForms is a plain reference), so eContainer() is null, as here.
        form.eSet(feature(form, "mdForm"), common); //$NON-NLS-1$
        EObject command = addCustomCommand(form, "X"); //$NON-NLS-1$

        assertButtonBinds(form, "En", "CommonForm.F.Command.X", command); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "Ru", //$NON-NLS-1$
            RU_COMMON_FORM + ".F." + RU_COMMAND + ".X", command); //$NON-NLS-1$ //$NON-NLS-2$
        String other = FormElementWriter.createMember(form, Kind.BUTTON, "Other", null, //$NON-NLS-1$ //$NON-NLS-2$
            "CommonForm.G.Command.X", null, null, false, null); //$NON-NLS-1$
        assertNotNull(other);
    }

    /** A form linked to {@code mdForm}, which the caller has already added to an owner. */
    private static EObject newFormOf(MdObject mdForm)
    {
        EObject form = newForm();
        form.eSet(feature(form, "mdForm"), mdForm); //$NON-NLS-1$
        return form;
    }

    private static void assertNestedOwnFqnBindsAndForeignIsRefused(EObject form, String ownFqn,
        String ruOwnFqn, String[] foreign)
    {
        EObject command = addCustomCommand(form, "Refresh"); //$NON-NLS-1$
        assertButtonBinds(form, "Bare", "Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "FqnEn", ownFqn + ".Command.Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "FqnRu", ruOwnFqn + "." + RU_COMMAND + ".Refresh", command); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertButtonBinds(form, "FqnCase", ownFqn.toLowerCase() + ".command.refresh", command); //$NON-NLS-1$ //$NON-NLS-2$
        // A rebind goes through the same resolver and stores the command, not the typed spelling.
        EObject button = FormElementWriter.findFormItem(form, "Bare"); //$NON-NLS-1$
        assertNull(FormElementWriter.rebindButtonCommand(form, button, ownFqn + ".Command.Refresh")); //$NON-NLS-1$
        assertSame(command, buttonCommand(button));
        for (String other : foreign)
        {
            String error = FormElementWriter.createMember(form, Kind.BUTTON, "Foreign", null, other, //$NON-NLS-1$
                null, null, false, null);
            assertNotNull(other, error);
            assertTrue(error, error.contains("not the form being edited")); //$NON-NLS-1$
            assertTrue(error, error.contains(ownFqn + ".Command.<Name>")); //$NON-NLS-1$
            assertNull(other, FormElementWriter.findFormItem(form, "Foreign")); //$NON-NLS-1$
            assertNotNull(other, FormElementWriter.rebindButtonCommand(form, button, other));
            assertSame(command, buttonCommand(button));
        }
    }

    @Test
    public void testButtonCommandNestedTableFormAcceptsItsOwnFqn()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        com._1c.g5.v8.dt.metadata.mdclass.TableForm mdForm = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createTableForm(), "TF"); //$NON-NLS-1$
        f.table.getForms().add(mdForm);
        com._1c.g5.v8.dt.metadata.mdclass.TableForm sibling = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createTableForm(), "Sibling"); //$NON-NLS-1$
        f.table.getForms().add(sibling);
        com._1c.g5.v8.dt.metadata.mdclass.Table otherTable = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createTable(), "T2"); //$NON-NLS-1$
        f.eds.getTables().add(otherTable);
        String ru = ExternalDataSourceFixtures.RU_EDS + ".Eds." + ExternalDataSourceFixtures.RU_TABLE + ".T." + RU_FORM_TOKEN + ".TF"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertNestedOwnFqnBindsAndForeignIsRefused(newFormOf(mdForm), "ExternalDataSource.Eds.Table.T.Form.TF", //$NON-NLS-1$
            ru, new String[] {"ExternalDataSource.Eds.Table.T.Form.Sibling.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Table.T2.Form.TF.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Other.Table.T.Form.TF.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Cube.T.Form.TF.Command.Refresh", //$NON-NLS-1$
                "Catalog.T.Form.TF.Command.Refresh", //$NON-NLS-1$
                "CommonForm.TF.Command.Refresh"}); //$NON-NLS-1$
    }

    @Test
    public void testButtonCommandNestedCubeFormAcceptsItsOwnFqn()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        com._1c.g5.v8.dt.metadata.mdclass.CubeForm mdForm = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createCubeForm(), "CF"); //$NON-NLS-1$
        f.cube.getForms().add(mdForm);
        String ru = ExternalDataSourceFixtures.RU_EDS + ".Eds." + ExternalDataSourceFixtures.RU_CUBE + ".C." + RU_FORM_TOKEN + ".CF"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertNestedOwnFqnBindsAndForeignIsRefused(newFormOf(mdForm), "ExternalDataSource.Eds.Cube.C.Form.CF", //$NON-NLS-1$
            ru, new String[] {"ExternalDataSource.Eds.Cube.C.Form.Other.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Cube.C.DimensionTable.DT.Form.CF.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Table.C.Form.CF.Command.Refresh"}); //$NON-NLS-1$
    }

    @Test
    public void testButtonCommandNestedDimensionTableFormAcceptsItsOwnFqn()
    {
        ExternalDataSourceFixtures f = new ExternalDataSourceFixtures();
        com._1c.g5.v8.dt.metadata.mdclass.DimensionTableForm mdForm = ExternalDataSourceFixtures.named(
            MdClassFactory.eINSTANCE.createDimensionTableForm(), "DF"); //$NON-NLS-1$
        f.dimensionTable.getForms().add(mdForm);
        String ru = ExternalDataSourceFixtures.RU_EDS + ".Eds." + ExternalDataSourceFixtures.RU_CUBE + ".C." + ExternalDataSourceFixtures.RU_DIMENSION_TABLE + ".DT." + RU_FORM_TOKEN + ".DF"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertNestedOwnFqnBindsAndForeignIsRefused(newFormOf(mdForm),
            "ExternalDataSource.Eds.Cube.C.DimensionTable.DT.Form.DF", ru, //$NON-NLS-1$
            new String[] {"ExternalDataSource.Eds.Cube.C.DimensionTable.DT.Form.Other.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Cube.C.DimensionTable.DT2.Form.DF.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Cube.C2.DimensionTable.DT.Form.DF.Command.Refresh", //$NON-NLS-1$
                "ExternalDataSource.Eds.Cube.C.Form.DF.Command.Refresh"}); //$NON-NLS-1$
    }

    /** A form with an item named Form (a table) exposing standard command X, optionally also on the root. */
    private static EObject[] newFormWithItemNamedForm(boolean rootHasX)
    {
        EObject form = newOwnedForm();
        EObject root = rootHasX ? newStandardCommand("X", "XRu") : null; //$NON-NLS-1$ //$NON-NLS-2$
        if (root != null)
        {
            addTo(form, "commands", root); //$NON-NLS-1$
        }
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "Form"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "id"), Integer.valueOf(10));
        EObject bar = newObject(MODEL.autoCommandBar);
        bar.eSet(feature(bar, "name"), "FormCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        bar.eSet(feature(bar, "id"), Integer.valueOf(11));
        table.eSet(feature(table, "autoCommandBar"), bar); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        EObject itemCommand = newStandardCommand("X", "XRu"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(table, "commands", itemCommand); //$NON-NLS-1$
        return new EObject[] {form, root, itemCommand};
    }

    @Test
    public void testButtonCommandFormPrefixAmbiguousWithItemNamedFormIsRefused()
    {
        EObject[] fixture = newFormWithItemNamedForm(true);
        EObject form = fixture[0];
        String error = FormElementWriter.createMember(form, Kind.BUTTON, "B", null, //$NON-NLS-1$
            "Form.StandardCommand.X", null, null, false, null); //$NON-NLS-1$
        assertNotNull(error);
        assertTrue(error, error.contains("ambiguous")); //$NON-NLS-1$
        assertTrue(error, error.contains("'StandardCommand.X'")); //$NON-NLS-1$
        assertTrue(error, error.contains("'Item.Form.StandardCommand.X'")); //$NON-NLS-1$
        assertNull(FormElementWriter.findFormItem(form, "B")); //$NON-NLS-1$
        // The unambiguous spellings bind each reading.
        assertButtonBinds(form, "Root", "StandardCommand.X", fixture[1]); //$NON-NLS-1$ //$NON-NLS-2$
        assertButtonBinds(form, "Item", "Item.Form.StandardCommand.X", fixture[2]); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testButtonCommandFormPrefixWithoutItemNamedFormBindsRootCommand()
    {
        EObject form = newOwnedForm();
        EObject root = newStandardCommand("X", "XRu"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "commands", root); //$NON-NLS-1$
        assertButtonBinds(form, "B", "Form.StandardCommand.X", root); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testButtonCommandFormPrefixFallsBackToItemNamedFormWhenRootLacksCommand()
    {
        EObject[] fixture = newFormWithItemNamedForm(false);
        assertButtonBinds(fixture[0], "B", "Form.StandardCommand.X", fixture[2]); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCustomFormCommandBindingStillWinsAndWorksUnchanged()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Refresh", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject custom = FormElementWriter.findFormCommand(form, "Refresh"); //$NON-NLS-1$
        addTo(form, "commands", newStandardCommand("Refresh", "Обновить")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "RefreshButton", null, //$NON-NLS-1$
            "Refresh", null, null, false, null)); //$NON-NLS-1$

        assertSame(custom,
            buttonCommand(FormElementWriter.findFormItem(form, "RefreshButton"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateButtonInAutoCommandBar()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        // Issue #138 bug 2: 'AutoCommandBar' addresses the form's command bar (a containment OUTSIDE
        // the items tree).
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "PrintButton", //$NON-NLS-1$
            "AutoCommandBar", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        List<?> barItems = (List<?>)bar.eGet(feature(bar, "items")); //$NON-NLS-1$
        assertEquals(1, barItems.size());
        EObject button = (EObject)barItems.get(0);
        assertEquals("PrintButton", button.eGet(feature(button, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        // Inside a command bar the platform allows only command-bar buttons.
        assertEquals("CommandBarButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, button.eGet(feature(button, "enabled"))); //$NON-NLS-1$
        // The bar's subtree is part of the form-wide item namespace: the button is findable and a
        // duplicate name is rejected.
        assertNotNull(FormElementWriter.findFormItem(form, "PrintButton")); //$NON-NLS-1$
        String dup = FormElementWriter.createMember(form, Kind.BUTTON, "PrintButton", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null);
        assertNotNull(dup);
        assertTrue(dup.contains("already exists")); //$NON-NLS-1$
    }

    @Test
    public void testEnforceAutoCommandBarIdSentinelRestoresMinusOne()
    {
        EObject form = newForm();
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        // Simulate the BM integration (attachTopObject + fillDefaultReferences) resetting the
        // predefined bar's id back to the model default (0) - the regression behind issue #189.
        bar.eSet(feature(bar, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        FormElementWriter.enforceAutoCommandBarIdSentinel(form);
        // The bar carries the -1 sentinel again, matching a designer-built form (<id>-1</id>), which
        // serializes as <id>-1</id> instead of being dropped (a dropped id resolves to 0 -> invalid).
        assertEquals(Integer.valueOf(-1), bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testEnforceAutoCommandBarIdSentinelToleratesMissingBar()
    {
        // A form with no command bar (an ordinary/legacy form) must not fail.
        EObject form = newObject(MODEL.form);
        FormElementWriter.enforceAutoCommandBarIdSentinel(form);
        assertNull(form.eGet(feature(form, "autoCommandBar"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateButtonParentToleratesDottedPathAndChildItems()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        // The reported parent shapes: 'Form.X.AutoCommandBar' and '...AutoCommandBar.ChildItems'.
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "B1", //$NON-NLS-1$
            "Form.MyForm.AutoCommandBar", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "B2", //$NON-NLS-1$
            "Form.MyForm.AutoCommandBar.ChildItems", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(2, ((List<?>)bar.eGet(feature(bar, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testFormPathPrefixAlwaysResolvesTheFormBar()
    {
        // 'Form.X.AutoCommandBar' must resolve the FORM's bar even when an ITEM named X exists
        // (here a table with its OWN bar): the segment before the bar in a form path is the form
        // name, which legitimately may coincide with an item name.
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject tableBar = newObject(MODEL.autoCommandBar);
        tableBar.eSet(feature(tableBar, "name"), "MyFormCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "autoCommandBar"), tableBar); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "B1", //$NON-NLS-1$
            "Form.MyForm.AutoCommandBar", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject formBar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(1, ((List<?>)formBar.eGet(feature(formBar, "items"))).size()); //$NON-NLS-1$
        assertEquals(0, ((List<?>)tableBar.eGet(feature(tableBar, "items"))).size()); //$NON-NLS-1$
        // Without the form token the owner probe targets the named item's OWN bar.
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "B2", //$NON-NLS-1$
            "MyForm.AutoCommandBar", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, ((List<?>)tableBar.eGet(feature(tableBar, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testOwnerWithoutBarFallsBackToTheFormBar()
    {
        // 'SomeGroup.AutoCommandBar' where the group has no bar of its own resolves the form's bar
        // rather than failing.
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "SomeGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", group); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "B1", //$NON-NLS-1$
            "SomeGroup.AutoCommandBar", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject formBar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(1, ((List<?>)formBar.eGet(feature(formBar, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testCreateButtonInPopupGroupIsCommandBarButton()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        // A group typed Popup hosts command-bar buttons (the platform's isCommandBarButtonSupport).
        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Menu"); //$NON-NLS-1$ //$NON-NLS-2$
        setLiteral(group, "type", "Popup"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", group); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "MenuButton", "Menu", "Print", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null, null, false, null));
        EObject button = FormElementWriter.findFormItem(form, "MenuButton"); //$NON-NLS-1$
        assertEquals("CommandBarButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateButtonUnknownParentError()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        String err = FormElementWriter.createMember(form, Kind.BUTTON, "B", "NoSuchParent", "Print", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null, null, false, null);
        assertNotNull(err);
        assertTrue(err.contains("NoSuchParent")); //$NON-NLS-1$
        assertTrue(err.contains("AutoCommandBar")); // the error advertises the bar token //$NON-NLS-1$
    }

    @Test
    public void testCreateCommandActionHandler()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject command = FormElementWriter.findFormCommand(form, "Print"); //$NON-NLS-1$
        // Issue #138 bug 1: ...Command.Print.Handler.Action binds the command's action; the BSL
        // procedure name defaults to the COMMAND name (the EDT UI suggestion).
        String[] createdKind = new String[1];
        assertNull(FormElementWriter.createHandler(command, "Action", null, null, "en", createdKind)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("CommandHandler", createdKind[0]); //$NON-NLS-1$
        EObject action = (EObject)command.eGet(feature(command, "action")); //$NON-NLS-1$
        assertNotNull(action);
        EObject handler = (EObject)action.eGet(feature(action, "handler")); //$NON-NLS-1$
        assertNotNull(handler);
        assertEquals("Print", handler.eGet(feature(handler, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        // The bound handler resolves for delete_metadata (the action containment is the target).
        assertEquals(action, FormElementWriter.findFormHandler(command, "Action")); //$NON-NLS-1$
        // A second Action on the same command is rejected.
        String dup = FormElementWriter.createHandler(command, "Action", null, null, "en", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(dup);
        assertTrue(dup.contains("already exists")); //$NON-NLS-1$
    }

    @Test
    public void testCreateCommandActionExplicitProcedureAndRussianToken()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject command = FormElementWriter.findFormCommand(form, "Print"); //$NON-NLS-1$
        // Russian leaf 'Действие' (Dejstvie) + an explicit 'procedure' property value.
        String ruAction = fromCp(0x0414, 0x0435, 0x0439, 0x0441, 0x0442, 0x0432, 0x0438, 0x0435);
        assertNull(FormElementWriter.createHandler(command, ruAction, "PrintHandler", null, "ru", null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject action = (EObject)command.eGet(feature(command, "action")); //$NON-NLS-1$
        EObject handler = (EObject)action.eGet(feature(action, "handler")); //$NON-NLS-1$
        assertEquals("PrintHandler", handler.eGet(feature(handler, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateCommandActionWrongEventListsAction()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject command = FormElementWriter.findFormCommand(form, "Print"); //$NON-NLS-1$
        String err = FormElementWriter.createHandler(command, "OnChange", null, null, "en", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(err);
        // The advisory lists the single available command "event".
        assertTrue(err.contains("Available events: Action")); //$NON-NLS-1$
    }

    @Test
    public void testCallTypeRejectedOnCommandAction()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject command = FormElementWriter.findFormCommand(form, "Print"); //$NON-NLS-1$
        // callType is form-EVENT interception only (a form:EventHandlerExtension on a form item); a
        // form command action has no call type, so the new 7-arg overload rejects it.
        String err = FormElementWriter.createHandler(command, "Action", null, null, "en", "After", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new String[1]);
        assertNotNull(err);
        assertTrue(err.contains("command action")); //$NON-NLS-1$
    }

    // ---- a duplicate binding names what is bound and the route that changes it (issue #628) -------

    /** The address a caller sends to bind (and, per the refusal, to rebind) the Print command's action. */
    private static final String PRINT_ACTION_FQN = "Catalog.C.Form.F.Command.Print.Handler.Action"; //$NON-NLS-1$

    /** A form holding the command {@code Print}; returns the command. */
    private static EObject newPrintCommand()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        return FormElementWriter.findFormCommand(form, "Print"); //$NON-NLS-1$
    }

    /** The procedure name the command's single action handler is bound to. */
    private static Object actionProcedureOf(EObject command)
    {
        EObject action = (EObject)command.eGet(feature(command, "action")); //$NON-NLS-1$
        EObject handler = (EObject)action.eGet(feature(action, "handler")); //$NON-NLS-1$
        return handler.eGet(feature(handler, "name")); //$NON-NLS-1$
    }

    /**
     * Gives {@code command} an extension's interception action: a
     * {@code FormExtensionCommandHandlerContainer} whose {@code handlers} list holds one
     * {@code CommandHandlerExtension} per name - the shape EDT writes when an extension intercepts an
     * adopted command.
     */
    private static EObject interceptAction(EObject command, String... procedures)
    {
        EObject container = newObject(modelClass("FormExtensionCommandHandlerContainer")); //$NON-NLS-1$
        for (String procedure : procedures)
        {
            EObject handler = newObject(modelClass("CommandHandlerExtension")); //$NON-NLS-1$
            handler.eSet(feature(handler, "name"), procedure); //$NON-NLS-1$
            addTo(container, "handlers", handler); //$NON-NLS-1$
        }
        command.eSet(feature(command, "action"), container); //$NON-NLS-1$
        return container;
    }

    /**
     * A second create of a command's action names the command, the procedure the action is bound to
     * (the get_metadata_details "Action handler" text) and the route that changes it, on the very
     * address the caller sent - the reporter could not tell what was bound, nor how to change it, from
     * a bare "already exists". The binding itself is left alone.
     */
    @Test
    public void testASecondActionNamesTheBoundProcedureAndTheRebindRoute()
    {
        EObject command = newPrintCommand();
        assertNull(FormElementWriter.createHandler(command, "Action", "PrintNow", null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new String[1], PRINT_ACTION_FQN));

        String dup = FormElementWriter.createHandler(command, "Action", "PrintLater", null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new String[1], PRINT_ACTION_FQN);

        assertNotNull(dup);
        assertTrue(dup, dup.contains("The action of form command 'Print' already exists")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("it is bound to procedure 'PrintNow'")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("call modify_metadata on '" + PRINT_ACTION_FQN //$NON-NLS-1$
            + "' with a 'procedure' property")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("call delete_metadata on it")); //$NON-NLS-1$
        assertEquals("a refused duplicate leaves the binding alone", "PrintNow", //$NON-NLS-1$ //$NON-NLS-2$
            actionProcedureOf(command));
    }

    /**
     * A caller that does not know the handler FQN (the 7-argument overload) still gets a route that
     * works: the same address it just used.
     */
    @Test
    public void testWithoutAnAddressTheRouteIsTheSameHandlerFqn()
    {
        EObject command = newPrintCommand();
        assertNull(FormElementWriter.createHandler(command, "Action", "PrintNow", null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new String[1]));

        String dup = FormElementWriter.createHandler(command, "Action", null, null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$
            new String[1]);

        assertNotNull(dup);
        assertTrue(dup, dup.contains("it is bound to procedure 'PrintNow'")); //$NON-NLS-1$
        assertTrue(dup, dup.contains(
            "call modify_metadata on this same handler FQN with a 'procedure' property")); //$NON-NLS-1$
        assertFalse(dup, dup.contains("'null'")); //$NON-NLS-1$
    }

    /** A bound action whose handler carries no procedure name is described as exactly that. */
    @Test
    public void testAnActionWithoutAProcedureNameSaysSo()
    {
        EObject command = newPrintCommand();
        assertNull(FormElementWriter.createHandler(command, "Action", null, null, "en", null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject action = (EObject)command.eGet(feature(command, "action")); //$NON-NLS-1$
        EObject handler = (EObject)action.eGet(feature(action, "handler")); //$NON-NLS-1$
        handler.eSet(feature(handler, "name"), ""); //$NON-NLS-1$ //$NON-NLS-2$

        String dup = FormElementWriter.commandActionExistsRefusal(command, PRINT_ACTION_FQN);

        assertTrue(dup, dup.contains("it is bound to a handler with no procedure name")); //$NON-NLS-1$
        assertFalse(dup, dup.contains("procedure ''")); //$NON-NLS-1$
    }

    /**
     * The route the refusal names really rebinds a command's action: modify_metadata on that FQN with
     * a {@code procedure} reaches {@link FormElementWriter#rebindHandler}, which renames the bound
     * procedure - addressed by the English leaf and by the Russian one alike. Green before #628 too: it
     * guards the promise the new text makes, so a refusal can never send a caller down a dead route.
     */
    @Test
    public void testTheRouteTheRefusalNamesRebindsTheCommandAction()
    {
        EObject command = newPrintCommand();
        assertNull(FormElementWriter.createHandler(command, "Action", "PrintNow", null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new String[1], PRINT_ACTION_FQN));

        assertNull(FormElementWriter.rebindHandler(command, "Action", "PrintLater")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("PrintLater", actionProcedureOf(command)); //$NON-NLS-1$

        String ruAction = fromCp(0x0414, 0x0435, 0x0439, 0x0441, 0x0442, 0x0432, 0x0438, 0x0435);
        assertNull(FormElementWriter.rebindHandler(command, ruAction, "PrintAgain")); //$NON-NLS-1$
        assertEquals("PrintAgain", actionProcedureOf(command)); //$NON-NLS-1$
    }

    /** The hint report reads both action shapes: a single handler and an extension's handlers list. */
    @Test
    public void testBoundHandlersReadsBothActionShapes()
    {
        EObject single = newPrintCommand();
        assertNull(FormElementWriter.createHandler(single, "Action", "OnPrint", null, "en", null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<String[]> one = FormElementWriter.boundHandlers(single);
        assertEquals(1, one.size());
        assertEquals("OnPrint", one.get(0)[1]); //$NON-NLS-1$

        EObject extended = newPrintCommand();
        interceptAction(extended, "BeforePrint", "AfterPrint"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String[]> many = FormElementWriter.boundHandlers(extended);
        assertEquals(2, many.size());
        assertEquals("BeforePrint", many.get(0)[1]); //$NON-NLS-1$
        assertEquals("AfterPrint", many.get(1)[1]); //$NON-NLS-1$
        assertEquals(many.get(0)[0], one.get(0)[0]);
    }

    /**
     * An extension's interception action holds a LIST of handlers, which modify_metadata cannot
     * rebind: its duplicate refusal names those handlers and offers only the removal, never the
     * rebind route that would fail on it.
     */
    @Test
    public void testAnInterceptionActionIsNotOfferedARebind()
    {
        EObject command = newPrintCommand();
        EObject action = interceptAction(command, "BeforePrint", "AfterPrint"); //$NON-NLS-1$ //$NON-NLS-2$

        String dup = FormElementWriter.createHandler(command, "Action", null, null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$
            new String[1], PRINT_ACTION_FQN);

        assertNotNull(dup);
        assertTrue(dup, dup.contains("The action of form command 'Print' already exists")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("it holds the extension interception handlers 'BeforePrint, AfterPrint'")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("call delete_metadata on '" + PRINT_ACTION_FQN + "'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(dup, dup.contains("with a 'procedure' property")); //$NON-NLS-1$
        assertSame("the interception action is left alone", action, //$NON-NLS-1$
            command.eGet(feature(command, "action"))); //$NON-NLS-1$
    }

    /**
     * Rebinding an interception action says why it cannot be done and how to get rid of it. It used to
     * answer "No event handler ... Use create_metadata ... to bind it first" - and create_metadata
     * then refused the action as existing: a loop the caller could not leave.
     */
    @Test
    public void testRebindingAnInterceptionActionSaysWhyItCannot()
    {
        EObject command = newPrintCommand();
        EObject action = interceptAction(command, "BeforePrint", "AfterPrint"); //$NON-NLS-1$ //$NON-NLS-2$

        String err = FormElementWriter.rebindHandler(command, "Action", "PrintLater"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(err);
        assertTrue(err, err.contains("holds extension interception handlers ('BeforePrint, AfterPrint')")); //$NON-NLS-1$
        assertTrue(err, err.contains("remove the action with delete_metadata on this FQN")); //$NON-NLS-1$
        assertFalse(err, err.contains("No event handler")); //$NON-NLS-1$
        assertFalse(err, err.contains("create_metadata")); //$NON-NLS-1$
        assertSame(action, command.eGet(feature(command, "action"))); //$NON-NLS-1$
    }

    /**
     * An action that exists but carries no handler at all is not sent STRAIGHT to create_metadata
     * either: that create is refused while the action exists, so the old advice would loop here too.
     * Only a MISSING action keeps the "bind it first" answer; this one is removed first - delete
     * takes an action of any shape - and only then bound afresh.
     */
    @Test
    public void testRebindingAnActionWithoutAHandlerRoutesThroughDelete()
    {
        EObject command = newPrintCommand();
        assertTrue(FormElementWriter.rebindHandler(command, "Action", "PrintLater") //$NON-NLS-1$ //$NON-NLS-2$
            .contains("Use create_metadata on the handler FQN to bind it first")); //$NON-NLS-1$

        command.eSet(feature(command, "action"), //$NON-NLS-1$
            newObject(modelClass("FormCommandHandlerContainer"))); //$NON-NLS-1$
        String err = FormElementWriter.rebindHandler(command, "Action", "PrintLater"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(err);
        assertFalse(err, err.contains("bind it first")); //$NON-NLS-1$
        assertFalse(err, err.contains("No event handler")); //$NON-NLS-1$
        assertTrue(err, err.contains("This command's action exists")); //$NON-NLS-1$
        assertTrue(err, err.contains("remove the action with delete_metadata on this FQN, then bind it " //$NON-NLS-1$
            + "with create_metadata on this FQN")); //$NON-NLS-1$
    }

    /**
     * The same action - existing, holding no handler (the form metamodel's {@code handler} is
     * optional) - met by a second CREATE: there is no procedure to name or rebind, so the refusal
     * names the route that does work on it, on the address the caller sent: delete it, then repeat
     * the create. It used to stop at a bare "already exists".
     */
    @Test
    public void testADuplicateOfAnActionWithoutAHandlerNamesDeleteThenCreate()
    {
        EObject command = newPrintCommand();
        command.eSet(feature(command, "action"), //$NON-NLS-1$
            newObject(modelClass("FormCommandHandlerContainer"))); //$NON-NLS-1$

        String dup = FormElementWriter.createHandler(command, "Action", "PrintNow", null, "en", null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            new String[1], PRINT_ACTION_FQN);

        assertNotNull(dup);
        assertTrue(dup, dup.contains(
            "The action of form command 'Print' already exists but holds no single handler")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("remove it with delete_metadata on '" + PRINT_ACTION_FQN //$NON-NLS-1$
            + "', then repeat this create_metadata call")); //$NON-NLS-1$
        assertFalse(dup, dup.contains("with a 'procedure' property")); //$NON-NLS-1$
    }

    /**
     * The delete route the refusals name works on an action of EVERY shape: delete_metadata resolves
     * the handler FQN through {@link FormElementWriter#findFormHandler}, which hands it the command's
     * action itself, and removes that - after which the create binds a fresh action. Green before
     * #628 too: it guards the promise the texts make, as the rebind guard above does for the rebind.
     */
    @Test
    public void testTheDeleteRouteRemovesAnActionOfEveryShape()
    {
        EObject single = newPrintCommand();
        assertNull(FormElementWriter.createHandler(single, "Action", "PrintNow", null, "en", null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        EObject empty = newPrintCommand();
        empty.eSet(feature(empty, "action"), newObject(modelClass("FormCommandHandlerContainer"))); //$NON-NLS-1$ //$NON-NLS-2$
        EObject intercepted = newPrintCommand();
        interceptAction(intercepted, "BeforePrint"); //$NON-NLS-1$

        for (EObject command : new EObject[] { single, empty, intercepted })
        {
            EObject action = (EObject)command.eGet(feature(command, "action")); //$NON-NLS-1$
            assertSame(action, FormElementWriter.findFormHandler(command, "Action")); //$NON-NLS-1$
            FormElementWriter.removeFormMember(command.eContainer(), action);
            assertNull("the action is gone", command.eGet(feature(command, "action"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(FormElementWriter.createHandler(command, "Action", "PrintAgain", null, "en", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                null, new String[1], PRINT_ACTION_FQN));
            assertEquals("PrintAgain", actionProcedureOf(command)); //$NON-NLS-1$
        }
    }

    /**
     * The sibling duplicate - a second plain binding of an element / form event - names the procedure
     * the event is bound to and the route that changes it, on the address the caller sent; without
     * one it falls back to "this same handler FQN". The route is real: rebindHandler re-points it.
     */
    @Test
    public void testASecondBindingOfAnEventNamesItsProcedureAndTheRoute()
    {
        HandlerModel m = newHandlerModel(false);
        String fqn = "Catalog.C.Form.F.Field.Price.Handler.OnChange"; //$NON-NLS-1$
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "PriceOnChange", null, new String[1], fqn)); //$NON-NLS-1$ //$NON-NLS-2$

        String dup = FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "Other", null, new String[1], fqn); //$NON-NLS-1$ //$NON-NLS-2$

        assertNotNull(dup);
        assertTrue(dup, dup.contains("An event handler for 'OnChange' already exists on this element")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("it is bound to procedure 'PriceOnChange'")); //$NON-NLS-1$
        assertTrue(dup, dup.contains("call modify_metadata on '" + fqn + "' with a 'procedure' property")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(dup, dup.contains("call delete_metadata on it")); //$NON-NLS-1$
        String withoutAddress = FormElementWriter.bindEventHandler(m.container, m.handlersFeat,
            m.event, "OnChange", "Other", null, new String[1]); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(withoutAddress, withoutAddress.contains(
            "call modify_metadata on this same handler FQN with a 'procedure' property")); //$NON-NLS-1$
        List<?> handlers = (List<?>)m.container.eGet(m.handlersFeat);
        assertEquals("nothing is appended by a refused duplicate", 1, handlers.size()); //$NON-NLS-1$

        assertNull(FormElementWriter.rebindHandler(m.container, "OnChange", "PriceChanged")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject handler = (EObject)handlers.get(0);
        assertEquals("PriceChanged", handler.eGet(feature(handler, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * When an extension's interception handler of the same event comes FIRST, the handler FQN reaches
     * that one - rebind and delete both resolve the first binding of the event - so naming the route
     * would steer the caller into changing the wrong handler. The bound procedure is still named.
     */
    @Test
    public void testAnEventFirstBoundByAnInterceptionIsNotOfferedTheRouteThatMissesIt()
    {
        HandlerModel m = newHandlerModel(true);
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "ext_OnChangeAfter", "After", new String[1])); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "BaseOnChange", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
        EObject interception = (EObject)((List<?>)m.container.eGet(m.handlersFeat)).get(0);
        assertSame("the handler FQN resolves to the interception handler", interception, //$NON-NLS-1$
            FormElementWriter.findFormHandler(m.container, "OnChange")); //$NON-NLS-1$

        String dup = FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "Other", null, new String[1], "Catalog.C.Form.F.Field.Price.Handler.OnChange"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertNotNull(dup);
        assertTrue(dup, dup.contains("it is bound to procedure 'BaseOnChange'")); //$NON-NLS-1$
        assertFalse(dup, dup.contains("modify_metadata")); //$NON-NLS-1$
        assertFalse(dup, dup.contains("delete_metadata")); //$NON-NLS-1$
    }

    // ---- general extInfo access (ensureExtInfo / resolveExtInfoEClass, #235) ----------------------

    @Test
    public void testEnsureExtInfoCreatesUsualGroupExtInfoForEmptyGroup()
    {
        // A UsualGroup with an empty <extInfo> slot gets its concrete UsualGroupExtInfo created and
        // linked - the derive-from-type path (generalized groupExtInfoClassifierFor).
        EObject group = newObject(MODEL.formGroup);
        setLiteral(group, "type", "UsualGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject extInfo = FormElementWriter.ensureExtInfo(newForm(), group);
        assertNotNull(extInfo);
        assertEquals("UsualGroupExtInfo", extInfo.eClass().getName()); //$NON-NLS-1$
        // It is actually attached to the group's extInfo reference.
        assertSame(extInfo, group.eGet(feature(group, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testEnsureExtInfoIsIdempotentAndKeepsSetProperties()
    {
        // A 2nd ensureExtInfo returns the SAME instance and does NOT reset properties set on it.
        EObject form = newForm();
        EObject group = newObject(MODEL.formGroup);
        setLiteral(group, "type", "UsualGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject first = FormElementWriter.ensureExtInfo(form, group);
        setLiteral(first, "group", "AlwaysHorizontal"); //$NON-NLS-1$ //$NON-NLS-2$
        first.eSet(feature(first, "united"), Boolean.TRUE); //$NON-NLS-1$
        EObject second = FormElementWriter.ensureExtInfo(form, group);
        assertSame(first, second);
        assertEquals("AlwaysHorizontal", literalOf(second, "group")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, second.eGet(feature(second, "united"))); //$NON-NLS-1$
    }

    @Test
    public void testEnsureExtInfoReusesPresetExtInfoWithoutClobber()
    {
        // A designer-created (already present) extInfo carrying a set 'group' is reused verbatim - never
        // re-created via setExtInfoClassifier (which would clobber the set layout property).
        EObject group = newObject(MODEL.formGroup);
        setLiteral(group, "type", "UsualGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject preset = newObject(MODEL.usualGroupExtInfo);
        setLiteral(preset, "group", "Horizontal"); //$NON-NLS-1$ //$NON-NLS-2$
        group.eSet(feature(group, "extInfo"), preset); //$NON-NLS-1$
        EObject ensured = FormElementWriter.ensureExtInfo(newForm(), group);
        assertSame(preset, ensured);
        assertEquals("Horizontal", literalOf(ensured, "group")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testEnsureExtInfoReplacesStaleExtInfoAfterTypeChange()
    {
        // #235 review: a form group whose `type` was changed via modify_metadata carries a STALE extInfo of
        // the OLD type. The `type` is authoritative: resolveExtInfoEClass must report the NEW type's class,
        // and ensureExtInfo must RECREATE the extInfo for the new type (not reuse the stale one) - so a
        // later layout write lands on the correct holder instead of the wrong-type extInfo.
        EObject form = newForm();
        EObject group = newObject(MODEL.formGroup);
        setLiteral(group, "type", "UsualGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject usual = FormElementWriter.ensureExtInfo(form, group);
        assertEquals("UsualGroupExtInfo", usual.eClass().getName()); //$NON-NLS-1$
        // Change the classifier: the UsualGroupExtInfo is now stale for a Pages group.
        setLiteral(group, "type", "Pages"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the type is authoritative - resolveExtInfoEClass reports the NEW type's class", //$NON-NLS-1$
            "PagesGroupExtInfo", FormElementWriter.resolveExtInfoEClass(group).getName()); //$NON-NLS-1$
        EObject replaced = FormElementWriter.ensureExtInfo(form, group);
        assertEquals("ensureExtInfo recreates the extInfo for the new type", //$NON-NLS-1$
            "PagesGroupExtInfo", replaced.eClass().getName()); //$NON-NLS-1$
        assertNotSame("the stale UsualGroupExtInfo must be replaced, not reused", usual, replaced); //$NON-NLS-1$
        assertSame(replaced, group.eGet(feature(group, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testEnsureExtInfoNoOpWhenElementHasNoExtInfoSlot()
    {
        // A form root (mdclass-like: no extInfo feature) is a no-op - null, nothing set.
        EObject form = newForm();
        assertNull(FormElementWriter.ensureExtInfo(form, form));
        assertNull(FormElementWriter.resolveExtInfoEClass(form));
    }

    @Test
    public void testResolveExtInfoEClassForEmptyGroupDoesNotInstantiate()
    {
        // Read-only listing: the concrete class is derived from the group type WITHOUT creating an
        // instance (the extInfo slot stays empty).
        EObject group = newObject(MODEL.formGroup);
        setLiteral(group, "type", "UsualGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame(MODEL.usualGroupExtInfo, FormElementWriter.resolveExtInfoEClass(group));
        assertNull(group.eGet(feature(group, "extInfo"))); //$NON-NLS-1$
        // A different group type resolves its own concrete extInfo (generalized mapping).
        EObject popup = newObject(MODEL.formGroup);
        setLiteral(popup, "type", "Popup"); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame(modelClass("PopupGroupExtInfo"), FormElementWriter.resolveExtInfoEClass(popup)); //$NON-NLS-1$
    }

    @Test
    public void testResolveExtInfoEClassReusesExistingInstanceForAnyKind()
    {
        // The reuse path is element-agnostic: a field carrying an InputFieldExtInfo reports that concrete
        // class, so the general extInfo path is not group-only.
        EClass inputExtInfo = modelClass("InputFieldExtInfo"); //$NON-NLS-1$
        EObject field = newObject(modelClass("FormField")); //$NON-NLS-1$
        field.eSet(feature(field, "extInfo"), newObject(inputExtInfo)); //$NON-NLS-1$
        assertSame(inputExtInfo, FormElementWriter.resolveExtInfoEClass(field));
    }

    @Test
    public void testUsualGroupExtInfoCarriesLayoutFeatures()
    {
        // The synthetic UsualGroupExtInfo exposes the #235 layout features (so the A/C/D unit tests that
        // read/write them run headlessly).
        for (String featureName : new String[] {"group", "united", "showLeftMargin", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "throughAlign", "currentRowUse", "representation"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertNotNull(featureName + " must exist on UsualGroupExtInfo", //$NON-NLS-1$
                MODEL.usualGroupExtInfo.getEStructuralFeature(featureName));
        }
    }

    /**
     * Builds a synthetic {@code EventHandlerExtension} EClass carrying a {@code callType} EEnum shaped
     * like the form metamodel's {@code ExtendedMethodCallType} (literal == name), so the pure
     * call-type resolver can be exercised headlessly without the real form package.
     */
    private static EClass syntheticEventHandlerExtensionType()
    {
        EEnum callTypeEnum = EcoreFactory.eINSTANCE.createEEnum();
        callTypeEnum.setName("ExtendedMethodCallType"); //$NON-NLS-1$
        addEnumLiteral(callTypeEnum, "Before", 0); //$NON-NLS-1$
        addEnumLiteral(callTypeEnum, "After", 1); //$NON-NLS-1$
        addEnumLiteral(callTypeEnum, "ChangeAndValidate", 2); //$NON-NLS-1$
        addEnumLiteral(callTypeEnum, "Override", 3); //$NON-NLS-1$
        EAttribute callType = EcoreFactory.eINSTANCE.createEAttribute();
        callType.setName("callType"); //$NON-NLS-1$
        callType.setEType(callTypeEnum);
        EClass ehExt = EcoreFactory.eINSTANCE.createEClass();
        ehExt.setName("EventHandlerExtension"); //$NON-NLS-1$
        ehExt.getEStructuralFeatures().add(callType);
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("form"); //$NON-NLS-1$
        pkg.setNsURI("http://g5.1c.ru/v8/dt/form/test"); //$NON-NLS-1$
        pkg.setNsPrefix("form"); //$NON-NLS-1$
        pkg.getEClassifiers().add(callTypeEnum);
        pkg.getEClassifiers().add(ehExt);
        return ehExt;
    }

    private static void addEnumLiteral(EEnum target, String name, int value)
    {
        EEnumLiteral lit = EcoreFactory.eINSTANCE.createEEnumLiteral();
        lit.setName(name);
        lit.setLiteral(name);
        lit.setValue(value);
        // bindEventHandler stores lit.getInstance(); a dynamic literal already returns itself (the impl
        // IS an Enumerator), matching how a generated form-model literal returns its enum constant.
        target.getELiterals().add(lit);
    }

    @Test
    public void testResolveEventCallTypeMapsTokensToLiterals()
    {
        EClass ehExt = syntheticEventHandlerExtensionType();
        // Before / After resolve to their own literals (case-insensitively, tolerating whitespace).
        assertEquals("Before", FormElementWriter.resolveEventCallType(ehExt, "Before").getName()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("After", FormElementWriter.resolveEventCallType(ehExt, "after").getName()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("After", FormElementWriter.resolveEventCallType(ehExt, "  After  ").getName()); //$NON-NLS-1$ //$NON-NLS-2$
        // The 1C UI label "Instead" (Вместо) maps to the EMF enum literal "Override".
        assertEquals("Override", FormElementWriter.resolveEventCallType(ehExt, "Instead").getName()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Override", FormElementWriter.resolveEventCallType(ehExt, "instead").getName()); //$NON-NLS-1$ //$NON-NLS-2$
        // The raw literal "Override" is also accepted.
        assertEquals("Override", FormElementWriter.resolveEventCallType(ehExt, "Override").getName()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testResolveEventCallTypeRejectsMethodOnlyAndUnknown()
    {
        EClass ehExt = syntheticEventHandlerExtensionType();
        // ChangeAndValidate is a METHOD call type, never valid for a form event (both spellings).
        assertNull(FormElementWriter.resolveEventCallType(ehExt, "ChangeAndValidate")); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveEventCallType(ehExt, "CHANGE_AND_VALIDATE")); //$NON-NLS-1$
        // Unknown / empty tokens resolve to null (the caller then errors loudly).
        assertNull(FormElementWriter.resolveEventCallType(ehExt, "Nonsense")); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveEventCallType(ehExt, "")); //$NON-NLS-1$
    }

    @Test
    public void testResolveEventCallTypeRaisesOnAModelWithoutAnEnumCallType()
    {
        // A model without the enum is the platform's shape, never a bad token, so it must not be refused.
        EClass bare = EcoreFactory.eINSTANCE.createEClass();
        bare.setName("EventHandlerExtension"); //$NON-NLS-1$
        try
        {
            FormElementWriter.resolveEventCallType(bare, "Before"); //$NON-NLS-1$
            fail("a model lacking callType must raise, not answer null"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("callType")); //$NON-NLS-1$
        }
    }

    /** A synthetic element class named {@code name}, optionally carrying a many-valued handlers list. */
    private static EObject syntheticElement(String name, boolean withHandlers)
    {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("synthetic"); //$NON-NLS-1$
        pkg.setNsURI("http://synthetic/" + name); //$NON-NLS-1$
        EClass cls = EcoreFactory.eINSTANCE.createEClass();
        cls.setName(name);
        if (withHandlers)
        {
            EReference handlers = EcoreFactory.eINSTANCE.createEReference();
            handlers.setName("handlers"); //$NON-NLS-1$
            handlers.setEType(EcorePackage.Literals.EOBJECT);
            handlers.setContainment(true);
            handlers.setUpperBound(-1);
            cls.getEStructuralFeatures().add(handlers);
        }
        pkg.getEClassifiers().add(cls);
        return pkg.getEFactoryInstance().create(cls);
    }

    @Test
    public void testCreateHandlerOnAnElementPublishingNoEventsIsARefusal()
    {
        // Every mapped type resolved (there is none) and none publishes an event: the caller's choice.
        String err = FormElementWriter.createHandler(syntheticElement("NoEventsItem", true), "OnClick", //$NON-NLS-1$ //$NON-NLS-2$
            "Proc", Version.LATEST, "en", null, null); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(err);
        assertTrue(err, err.contains("publishes no events")); //$NON-NLS-1$
    }

    @Test
    public void testCreateHandlerOnAStaleExtInfoNeverRefusesTheCaller()
    {
        // A Pages group missing its required node publishes an unknown share of its events, so
        // neither "no events" nor "not valid" may be put on the caller.
        for (String ext : new String[] { null, "UsualGroupExtInfo" }) //$NON-NLS-1$
        {
            try
            {
                String err = FormElementWriter.createHandler(typedElement("FormGroup", "Pages", ext, true), //$NON-NLS-1$ //$NON-NLS-2$
                    "NoSuchEvent", "Proc", Version.LATEST, "en", null, null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                fail("a stale ext-info (" + ext + ") must raise, not refuse: " + err); //$NON-NLS-1$ //$NON-NLS-2$
            }
            catch (IllegalStateException expected)
            {
                // the model's state, logged as a failure
            }
        }
    }

    @Test
    public void testCreateHandlerOnAFormRootWithoutAHandlerListRaises()
    {
        // A form ROOT always holds handlers, so a missing list is the model's shape, not a refusal.
        try
        {
            FormElementWriter.createHandler(syntheticElement("Form", false), "OnOpen", "Proc", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                Version.LATEST, "en", null, null); //$NON-NLS-1$
            fail("a form root without handlers must raise"); //$NON-NLS-1$
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Form.handlers")); //$NON-NLS-1$
        }
        // An ITEM without handlers is still the caller's refusal.
        assertTrue(FormElementWriter.createHandler(syntheticElement("SomeDecoration", false), "OnClick", //$NON-NLS-1$ //$NON-NLS-2$
            "Proc", Version.LATEST, "en", null, null).contains("cannot hold event handlers")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---- feature-shape splits (issue #650): a declared class lacking its list raises; a kind the
    // caller chose that has no such list is refused. The refusal side runs on the REAL form model.

    /** The shipped form EPackage, reached the way the writer reaches it (no compile-time import). */
    private static EPackage realFormPackage()
    {
        return FormElementWriter.contentFormEClass().getEPackage();
    }

    /** A fresh instance of the named classifier of the shipped form EPackage, named {@code name}. */
    private static EObject realFormObject(String classifier, String name)
    {
        EClass eClass = (EClass)realFormPackage().getEClassifier(classifier);
        EObject object = realFormPackage().getEFactoryInstance().create(eClass);
        object.eSet(feature(object, "name"), name); //$NON-NLS-1$
        return object;
    }

    /** Asserts {@code e} is an UNMARKED failure (ERROR with its stack), never a refusal. */
    private static void assertRaisedUnmarked(RuntimeException e, String expectedFragment)
    {
        assertTrue(e.getMessage(), e.getMessage().contains(expectedFragment));
        assertNull("a model-shape failure must not be marked as a refusal", Refusals.messageOf(e)); //$NON-NLS-1$
    }

    @Test
    public void testTheShippedFormModelDeclaresWhatTheSplitsAssume()
    {
        // The splits below rest on these facts of Form.xcore (identical in 2026.1.1 and 2026.2.1):
        // FormItemContainer declares 'contains FormItem[] items', EventHandlerContainer declares
        // 'contains EventHandler[] handlers', and Button 'refers Command commandName'.
        EPackage pkg = realFormPackage();
        for (String name : new String[] { "Form", "FormGroup", "Table", "AutoCommandBar", "ContextMenu" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            EClass eClass = (EClass)pkg.getEClassifier(name);
            assertTrue(name, FormElementWriter.isOrInherits(eClass, "FormItemContainer")); //$NON-NLS-1$
            EStructuralFeature items = eClass.getEStructuralFeature("items"); //$NON-NLS-1$
            assertTrue(name, items instanceof EReference && items.isMany());
        }
        for (String name : new String[] { "Form", "FormField", "Table", "UsualGroupExtInfo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "InputFieldExtInfo", "LabelDecorationExtInfo" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            EClass eClass = (EClass)pkg.getEClassifier(name);
            assertTrue(name, FormElementWriter.isOrInherits(eClass, "EventHandlerContainer")); //$NON-NLS-1$
            EStructuralFeature handlers = eClass.getEStructuralFeature("handlers"); //$NON-NLS-1$
            assertTrue(name, handlers instanceof EReference && handlers.isMany());
        }
        EClass button = (EClass)pkg.getEClassifier("Button"); //$NON-NLS-1$
        assertTrue(button.getEStructuralFeature("commandName") instanceof EReference); //$NON-NLS-1$
        for (String leaf : new String[] { "Button", "FormField", "Decoration" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertFalse(leaf, FormElementWriter.isOrInherits((EClass)pkg.getEClassifier(leaf), "FormItemContainer")); //$NON-NLS-1$
        }
        assertFalse(FormElementWriter.isOrInherits(button, "EventHandlerContainer")); //$NON-NLS-1$
    }

    /**
     * A drifted form model: {@code FormItemContainer} is still FormGroup's declared supertype but no
     * longer carries {@code items}; the root keeps its own list and holds group {@code G} and item
     * {@code P}. With {@code rootHasItems} false the ROOT lost its list instead, and G keeps one.
     */
    private static EObject driftedItemsForm(boolean rootHasItems)
    {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("drift"); //$NON-NLS-1$
        pkg.setNsURI("http://ditrix.com/test/drift-items-" + rootHasItems); //$NON-NLS-1$
        EClass formItem = f.createEClass();
        formItem.setName("FormItem"); //$NON-NLS-1$
        formItem.setAbstract(true);
        EAttribute name = f.createEAttribute();
        name.setName("name"); //$NON-NLS-1$
        name.setEType(EcorePackage.Literals.ESTRING);
        formItem.getEStructuralFeatures().add(name);
        EClass containerInterface = f.createEClass();
        containerInterface.setName("FormItemContainer"); //$NON-NLS-1$
        containerInterface.setAbstract(true);
        containerInterface.setInterface(true);
        EClass group = f.createEClass();
        group.setName("FormGroup"); //$NON-NLS-1$
        group.getESuperTypes().add(formItem);
        group.getESuperTypes().add(containerInterface);
        EClass probe = f.createEClass();
        probe.setName("Probe"); //$NON-NLS-1$
        probe.getESuperTypes().add(formItem);
        EClass form = f.createEClass();
        form.setName("Form"); //$NON-NLS-1$
        EClass itemsOwner = rootHasItems ? form : group;
        EReference items = f.createEReference();
        items.setName("items"); //$NON-NLS-1$
        items.setEType(formItem);
        items.setContainment(true);
        items.setUpperBound(-1);
        itemsOwner.getEStructuralFeatures().add(items);
        pkg.getEClassifiers().addAll(Arrays.asList(formItem, containerInterface, group, probe, form));

        EObject formObject = pkg.getEFactoryInstance().create(form);
        EObject groupObject = pkg.getEFactoryInstance().create(group);
        groupObject.eSet(name, "G"); //$NON-NLS-1$
        EObject probeObject = pkg.getEFactoryInstance().create(probe);
        probeObject.eSet(name, "P"); //$NON-NLS-1$
        if (rootHasItems)
        {
            addTo(formObject, "items", groupObject); //$NON-NLS-1$
            addTo(formObject, "items", probeObject); //$NON-NLS-1$
        }
        else
        {
            // The root cannot contain anything without its list, so G sits in a detached tree.
            addTo(groupObject, "items", probeObject); //$NON-NLS-1$
        }
        return rootHasItems ? formObject : groupObject;
    }

    @Test
    public void testMoveIntoADeclaredItemContainerWithoutItsListRaises()
    {
        EObject form = driftedItemsForm(true);
        EObject probe = FormElementWriter.findFormItem(form, "P"); //$NON-NLS-1$
        try
        {
            String err = FormElementWriter.moveItem(form, probe, "G"); //$NON-NLS-1$
            fail("a FormGroup without items is the model's shape and must raise, not refuse: " + err); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertRaisedUnmarked(e, "FormGroup.items"); //$NON-NLS-1$
        }
    }

    @Test
    public void testMoveToAFormRootWithoutItsListRaises()
    {
        // P sits in group G; the ROOT lost its list, and a blank parent targets that root.
        EObject group = driftedItemsForm(false);
        EObject probe = FormElementWriter.findFormItem(group, "P"); //$NON-NLS-1$
        EPackage pkg = group.eClass().getEPackage();
        EObject rootWithoutItems = pkg.getEFactoryInstance().create((EClass)pkg.getEClassifier("Form")); //$NON-NLS-1$
        try
        {
            String err = FormElementWriter.moveItem(rootWithoutItems, probe, null);
            fail("a form root without items must raise, not refuse: " + err); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertRaisedUnmarked(e, "Form.items"); //$NON-NLS-1$
        }
    }

    @Test
    public void testMoveIntoALeafTheCallerChoseStaysARefusalOnTheShippedModel()
    {
        EObject form = FormElementWriter.createContentForm(null, null, null, false);
        EObject field = realFormObject("FormField", "F"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject decoration = realFormObject("Decoration", "D"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", field); //$NON-NLS-1$
        addTo(form, "items", decoration); //$NON-NLS-1$

        assertEquals("The parent 'F' (FormField) cannot hold nested items.", //$NON-NLS-1$
            FormElementWriter.moveItem(form, decoration, "F")); //$NON-NLS-1$
    }

    /** A drifted element: {@code className} declares EventHandlerContainer, which lost {@code handlers}. */
    private static EObject driftedHandlerElement(String className, String extClassName)
    {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("drift"); //$NON-NLS-1$
        pkg.setNsURI("http://ditrix.com/test/drift-handlers-" + className + "-" + extClassName); //$NON-NLS-1$ //$NON-NLS-2$
        EClass handlerContainer = f.createEClass();
        handlerContainer.setName("EventHandlerContainer"); //$NON-NLS-1$
        handlerContainer.setAbstract(true);
        handlerContainer.setInterface(true);
        EClass element = f.createEClass();
        element.setName(className);
        pkg.getEClassifiers().add(handlerContainer);
        pkg.getEClassifiers().add(element);
        EClass ext = null;
        if (extClassName == null)
        {
            element.getESuperTypes().add(handlerContainer);
        }
        else
        {
            ext = f.createEClass();
            ext.setName(extClassName);
            ext.getESuperTypes().add(handlerContainer);
            pkg.getEClassifiers().add(ext);
            EReference extInfo = f.createEReference();
            extInfo.setName("extInfo"); //$NON-NLS-1$
            extInfo.setEType(ext);
            extInfo.setContainment(true);
            element.getEStructuralFeatures().add(extInfo);
        }
        EObject object = pkg.getEFactoryInstance().create(element);
        if (ext != null)
        {
            object.eSet(element.getEStructuralFeature("extInfo"), pkg.getEFactoryInstance().create(ext)); //$NON-NLS-1$
        }
        return object;
    }

    @Test
    public void testHandlersOnADeclaredHandlerContainerWithoutItsListRaise()
    {
        // The element itself (a FormField) or the ext-info that holds its bindings (a group's
        // UsualGroupExtInfo) is declared an EventHandlerContainer: a missing list is drift.
        String[][] cases = { { "FormField", null, "FormField.handlers" }, //$NON-NLS-1$ //$NON-NLS-2$
            { "FormGroup", "UsualGroupExtInfo", "UsualGroupExtInfo.handlers" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] one : cases)
        {
            EObject element = driftedHandlerElement(one[0], one[1]);
            try
            {
                String err = FormElementWriter.createHandler(element, "OnChange", "Proc", //$NON-NLS-1$ //$NON-NLS-2$
                    Version.LATEST, "en", null, null); //$NON-NLS-1$
                fail(one[0] + ": createHandler must raise, not refuse: " + err); //$NON-NLS-1$
            }
            catch (IllegalStateException e)
            {
                assertRaisedUnmarked(e, one[2]);
            }
            try
            {
                String err = FormElementWriter.rebindHandler(element, "OnChange", "Proc"); //$NON-NLS-1$ //$NON-NLS-2$
                fail(one[0] + ": rebindHandler must raise, not refuse: " + err); //$NON-NLS-1$
            }
            catch (IllegalStateException e)
            {
                assertRaisedUnmarked(e, one[2]);
            }
        }
    }

    @Test
    public void testHandlersOnAKindWithoutAnyListStayARefusalOnTheShippedModel()
    {
        // A real Button holds no handlers and has no ext-info: the caller picked the wrong element.
        EObject button = realFormObject("Button", "B"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("The form element 'Button' cannot hold event handlers.", //$NON-NLS-1$
            FormElementWriter.createHandler(button, "OnClick", "Proc", Version.LATEST, "en", null, null)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("The form element 'Button' cannot hold event handlers.", //$NON-NLS-1$
            FormElementWriter.rebindHandler(button, "OnClick", "Proc")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRebindCommandOnAButtonWithoutCommandNameRaises()
    {
        EObject button = syntheticElement("Button", false); //$NON-NLS-1$
        try
        {
            String err = FormElementWriter.rebindButtonCommand(button, button, "Refresh"); //$NON-NLS-1$
            fail("a Button without commandName is the model's shape and must raise: " + err); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertRaisedUnmarked(e, "Button.commandName"); //$NON-NLS-1$
        }
    }

    @Test
    public void testRebindCommandOnANonButtonStaysARefusalOnTheShippedModel()
    {
        EObject form = FormElementWriter.createContentForm(null, null, null, false);
        EObject field = realFormObject("FormField", "F"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", field); //$NON-NLS-1$
        assertEquals("The form item 'FormField' has no 'commandName' reference; only a Button runs a " //$NON-NLS-1$
            + "form command.", FormElementWriter.rebindButtonCommand(form, field, "Refresh")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A self-contained dynamic EMF model shaped like the form metamodel's handler containment: a
     * {@code FormField} container with a {@code handlers} containment list typed to base
     * {@code EventHandler} (which has {@code event} + {@code name}), and (optionally) the
     * {@code EventHandlerExtension} subtype with a {@code callType} EEnum. Lets {@link
     * FormElementWriter#bindEventHandler} be exercised headlessly, without the real form package.
     */
    private static final class HandlerModel
    {
        EObject container;
        EStructuralFeature handlersFeat;
        EObject event;
    }

    private static HandlerModel newHandlerModel(boolean withExtensionType)
    {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("form"); //$NON-NLS-1$
        pkg.setNsURI("http://g5.1c.ru/v8/dt/form/handlertest"); //$NON-NLS-1$
        pkg.setNsPrefix("form"); //$NON-NLS-1$

        EClass eventType = EcoreFactory.eINSTANCE.createEClass();
        eventType.setName("Event"); //$NON-NLS-1$
        // The platform's Event carries its own name, and the duplicate guard keys on it: two
        // resolutions of one event are two EObjects, and only the name says they are the same.
        EAttribute eventName = EcoreFactory.eINSTANCE.createEAttribute();
        eventName.setName("name"); //$NON-NLS-1$
        eventName.setEType(EcorePackage.Literals.ESTRING);
        eventType.getEStructuralFeatures().add(eventName);
        pkg.getEClassifiers().add(eventType);

        EClass eventHandler = EcoreFactory.eINSTANCE.createEClass();
        eventHandler.setName("EventHandler"); //$NON-NLS-1$
        EReference eventRef = EcoreFactory.eINSTANCE.createEReference();
        eventRef.setName("event"); //$NON-NLS-1$
        eventRef.setEType(eventType);
        EAttribute nameAttr = EcoreFactory.eINSTANCE.createEAttribute();
        nameAttr.setName("name"); //$NON-NLS-1$
        nameAttr.setEType(EcorePackage.Literals.ESTRING);
        eventHandler.getEStructuralFeatures().add(eventRef);
        eventHandler.getEStructuralFeatures().add(nameAttr);
        pkg.getEClassifiers().add(eventHandler);

        if (withExtensionType)
        {
            EEnum callTypeEnum = EcoreFactory.eINSTANCE.createEEnum();
            callTypeEnum.setName("ExtendedMethodCallType"); //$NON-NLS-1$
            addEnumLiteral(callTypeEnum, "Before", 0); //$NON-NLS-1$
            addEnumLiteral(callTypeEnum, "After", 1); //$NON-NLS-1$
            addEnumLiteral(callTypeEnum, "ChangeAndValidate", 2); //$NON-NLS-1$
            addEnumLiteral(callTypeEnum, "Override", 3); //$NON-NLS-1$
            pkg.getEClassifiers().add(callTypeEnum);
            EClass ehExt = EcoreFactory.eINSTANCE.createEClass();
            ehExt.setName("EventHandlerExtension"); //$NON-NLS-1$
            ehExt.getESuperTypes().add(eventHandler);
            EAttribute callType = EcoreFactory.eINSTANCE.createEAttribute();
            callType.setName("callType"); //$NON-NLS-1$
            callType.setEType(callTypeEnum);
            ehExt.getEStructuralFeatures().add(callType);
            pkg.getEClassifiers().add(ehExt);
        }

        EClass field = EcoreFactory.eINSTANCE.createEClass();
        field.setName("FormField"); //$NON-NLS-1$
        EReference handlers = EcoreFactory.eINSTANCE.createEReference();
        handlers.setName("handlers"); //$NON-NLS-1$
        handlers.setEType(eventHandler);
        handlers.setContainment(true);
        handlers.setUpperBound(-1);
        field.getEStructuralFeatures().add(handlers);
        pkg.getEClassifiers().add(field);

        HandlerModel m = new HandlerModel();
        m.container = pkg.getEFactoryInstance().create(field);
        m.handlersFeat = field.getEStructuralFeature("handlers"); //$NON-NLS-1$
        m.event = pkg.getEFactoryInstance().create(eventType);
        m.event.eSet(eventType.getEStructuralFeature("name"), "OnChange"); //$NON-NLS-1$ //$NON-NLS-2$
        return m;
    }

    private static String handlerCallTypeName(EObject handler)
    {
        EStructuralFeature ct = handler.eClass().getEStructuralFeature("callType"); //$NON-NLS-1$
        Object v = ct != null ? handler.eGet(ct) : null;
        return v instanceof Enumerator ? ((Enumerator)v).getName() : null;
    }

    @Test
    public void testBindEventHandlerBaseAndExtensionCoexist()
    {
        HandlerModel m = newHandlerModel(true);
        String[] baseKind = new String[1];
        // Base handler (no callType).
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "OnChange", null, baseKind)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("EventHandler", baseKind[0]); //$NON-NLS-1$
        // Extension After handler on the SAME event coexists with the base handler.
        String[] extKind = new String[1];
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "ext_OnChangeAfter", "After", extKind)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("EventHandlerExtension", extKind[0]); //$NON-NLS-1$
        List<?> handlers = (List<?>)m.container.eGet(m.handlersFeat);
        assertEquals("base + extension handler must coexist", 2, handlers.size()); //$NON-NLS-1$
        assertEquals("After", handlerCallTypeName((EObject)handlers.get(1))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Coexistence has to work in BOTH orders. The extension handler intercepts the base one, so an
     * extension found on the event says nothing about whether the BASE handler is already there -
     * and the platform stores the two next to each other whichever was written first.
     */
    @Test
    public void testBindEventHandlerBaseIsAllowedAfterAnExtension()
    {
        HandlerModel m = newHandlerModel(true);
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "ext_OnChangeAfter", "After", new String[1])); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        String[] baseKind = new String[1];
        assertNull("the base handler must not be refused because an extension came first", //$NON-NLS-1$
            FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event, "OnChange", //$NON-NLS-1$
                "OnChange", null, baseKind)); //$NON-NLS-1$
        assertEquals("EventHandler", baseKind[0]); //$NON-NLS-1$
        assertEquals("extension + base handler must coexist", 2, //$NON-NLS-1$
            ((List<?>)m.container.eGet(m.handlersFeat)).size());

        // ... and the base rule itself still holds: a SECOND base handler is a duplicate.
        String dup = FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "another", null, new String[1]); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(dup);
        assertTrue(dup.contains("already exists")); //$NON-NLS-1$
    }

    /**
     * The duplicate guard compares events by NAME, not by object identity. A change of ext-info
     * kind carries the handlers over to the new node, and they keep pointing at the PREVIOUS
     * platform type's event object while a fresh resolution answers with the new type's - two
     * objects, one event. Compared by identity, the existing handler is invisible and a second
     * base handler for the same event lands next to it.
     */
    @Test
    public void testADuplicateIsCaughtEvenWhenTheEventObjectIsADifferentInstance()
    {
        HandlerModel m = newHandlerModel(true);
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "OnChange", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        // The same event, resolved from another type: a different EObject carrying the same name.
        EObject sameEventOtherInstance = m.event.eClass().getEPackage().getEFactoryInstance()
            .create(m.event.eClass());
        sameEventOtherInstance.eSet(m.event.eClass().getEStructuralFeature("name"), "OnChange"); //$NON-NLS-1$ //$NON-NLS-2$

        String dup = FormElementWriter.bindEventHandler(m.container, m.handlersFeat,
            sameEventOtherInstance, "OnChange", "second", null, new String[1]); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a second base handler for the same event must be refused", dup); //$NON-NLS-1$
        assertTrue(dup.contains("already exists")); //$NON-NLS-1$
        assertEquals("and nothing must have been added", 1, //$NON-NLS-1$
            ((List<?>)m.container.eGet(m.handlersFeat)).size());

        // A DIFFERENT event still binds - the name is the key, not a blanket refusal.
        EObject otherEvent = m.event.eClass().getEPackage().getEFactoryInstance()
            .create(m.event.eClass());
        otherEvent.eSet(m.event.eClass().getEStructuralFeature("name"), "OnOpen"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, otherEvent,
            "OnOpen", "OnOpen", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testBindEventHandlerDuplicateCallTypeRejectedOtherwiseCoexists()
    {
        HandlerModel m = newHandlerModel(true);
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "a", "After", new String[1])); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // A second After extension handler on the same event is a duplicate.
        String dup = FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "b", "After", new String[1]); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotNull(dup);
        assertTrue(dup.contains("already exists")); //$NON-NLS-1$
        // A DIFFERENT call type (Before) on the same event is allowed (coexists).
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "c", "Before", new String[1])); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(2, ((List<?>)m.container.eGet(m.handlersFeat)).size());
    }

    @Test
    public void testBindEventHandlerInsteadMapsToOverrideLiteral()
    {
        HandlerModel m = newHandlerModel(true);
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "ext_OnChangeInstead", "Instead", new String[1])); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<?> handlers = (List<?>)m.container.eGet(m.handlersFeat);
        assertEquals(1, handlers.size());
        // The 1C UI "Instead" is written as the EMF enum literal "Override".
        assertEquals("Override", handlerCallTypeName((EObject)handlers.get(0))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testBindEventHandlerWithoutExtensionTypeRaisesAnUnmarkedModelFailure()
    {
        // A form model lacking the EventHandlerExtension type cannot host extension interception.
        // That is one of OUR constants failing to resolve - PLATFORM DRIFT, not caller input - so it
        // is RAISED, not returned: returning it would send it down the same string channel as the
        // caller refusals, where the calling tool marks everything it gets back and the drift would
        // be logged at INFO with no stack. Issue #593; this is the TextSearcher failure class.
        HandlerModel m = newHandlerModel(false);
        try
        {
            FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
                "OnChange", "x", "After", new String[1]); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            fail("a model that cannot represent an extension handler must raise, not answer"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertTrue("the caller's message is unchanged", //$NON-NLS-1$
                e.getMessage().contains("EventHandlerExtension")); //$NON-NLS-1$
            assertNull("a MODEL failure must NOT be marked as a refusal, or it goes quiet", //$NON-NLS-1$
                Refusals.messageOf(e));
            assertEquals("...so it keeps ERROR", //$NON-NLS-1$
                IStatus.ERROR, Refusals.statusFor("ctx", e).getSeverity()); //$NON-NLS-1$
            assertSame("...and its stack", e, Refusals.statusFor("ctx", e).getException()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // The base path still works on the same model.
        assertNull(FormElementWriter.bindEventHandler(m.container, m.handlersFeat, m.event,
            "OnChange", "x", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testResolveHandlerContainerByKind()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "PrintButton", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        // ...Command.Print.Handler.Action resolves the COMMAND (not an items-tree lookup).
        FormMemberRef commandRef =
            FormElementWriter.parse("CommonForm.F.Command.Print.Handler.Action"); //$NON-NLS-1$
        assertEquals(FormElementWriter.findFormCommand(form, "Print"), //$NON-NLS-1$
            FormElementWriter.resolveHandlerContainer(form, commandRef));
        // An item kind still resolves through the items tree.
        FormMemberRef itemRef =
            FormElementWriter.parse("CommonForm.F.Button.PrintButton.Handler.Click"); //$NON-NLS-1$
        assertEquals(FormElementWriter.findFormItem(form, "PrintButton"), //$NON-NLS-1$
            FormElementWriter.resolveHandlerContainer(form, itemRef));
        // A form-level ref resolves to the form root itself.
        FormMemberRef formRef = FormElementWriter.parse("CommonForm.F.Handler.OnOpen"); //$NON-NLS-1$
        assertEquals(form, FormElementWriter.resolveHandlerContainer(form, formRef));
        // A missing owner resolves to null (the caller reports not-found).
        FormMemberRef missingRef =
            FormElementWriter.parse("CommonForm.F.Command.NoSuch.Handler.Action"); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveHandlerContainer(form, missingRef));
    }

    // ---- issue #343: the KIND segment is part of the resolution, not a hint --------------------

    /** The Russian FIELD kind token ("pole"), built from code points like the writer builds its own. */
    private static final String RU_FIELD = fromCp(0x043f, 0x043e, 0x043b, 0x0435);
    /** The Russian BUTTON kind token ("knopka"). */
    private static final String RU_BUTTON = fromCp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0430);
    /** The Russian GROUP kind token ("gruppa"). */
    private static final String RU_GROUP = fromCp(0x0433, 0x0440, 0x0443, 0x043f, 0x043f, 0x0430);
    /** The Russian DECORATION kind token ("dekoraciya"). */
    private static final String RU_DECORATION =
        fromCp(0x0434, 0x0435, 0x043a, 0x043e, 0x0440, 0x0430, 0x0446, 0x0438, 0x044f);
    /** The Russian TABLE kind token ("tablica"). */
    private static final String RU_TABLE = fromCp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430);
    /** The Russian ATTRIBUTE kind token ("rekvizit"). */
    private static final String RU_ATTRIBUTE =
        fromCp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442);
    /** The Russian COMMAND kind token ("komanda"). */
    private static final String RU_COMMAND = fromCp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430);

    /** The union is whole only when the readable ext-info requirement matches the carried node. */
    @Test
    public void testTheEventSetIsWholeOnlyWhenTheRequiredNodeIsTheOneCarried()
    {
        // A typed group carrying exactly its own node: the one state that is provably whole.
        assertTrue("a Pages group carrying PagesGroupExtInfo publishes a known set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet( //$NON-NLS-1$
                typedElement("FormGroup", "Pages", "PagesGroupExtInfo"))); //$NON-NLS-1$ //$NON-NLS-2$

        // STALE: the node is mapped, but it is the previous type's, so the events are the wrong
        // ones. Mapped is not the question - REQUIRED is.
        assertFalse("a Pages group still carrying UsualGroupExtInfo publishes the wrong events", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet( //$NON-NLS-1$
                typedElement("FormGroup", "Pages", "UsualGroupExtInfo"))); //$NON-NLS-1$ //$NON-NLS-2$

        // MISSING though required: base-only union while the element still publishes the rest.
        assertFalse("a Pages group with no node at all is missing the events it calls for", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet( //$NON-NLS-1$
                typedElement("FormGroup", "Pages", null))); //$NON-NLS-1$ //$NON-NLS-2$

        // A tooltip requires its pinned label node even when its type says something else.
        assertFalse("an ExtendedTooltip without LabelDecorationExtInfo is missing events", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(
                formLikeObject("ExtendedTooltip"))); //$NON-NLS-1$

        // An element with no ext-info feature can carry no node, so none is missing.
        assertTrue("a Button has no ext-info feature, so its base-only set is whole", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(bareElement("Button"))); //$NON-NLS-1$

        // A bare Table has no dataPath; an auto table derives that binding elsewhere.
        assertFalse("a Table with an empty dataPath has an unreadable ext-info requirement", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(bareElement("Table"))); //$NON-NLS-1$
    }

    /** The platform creates a Table ext-info if and only if the resolved category is DynamicList. */
    @Test
    public void testATableEventSetFollowsItsDataPathPairing()
    {
        EObject form = newForm();
        EObject list = newDynamicListAttribute(form, "List"); //$NON-NLS-1$
        EObject dynamicListTable = boundTable(form, "List"); //$NON-NLS-1$
        setContainedClassifier(dynamicListTable, "extInfo", //$NON-NLS-1$
            "DynamicListTableExtInfo"); //$NON-NLS-1$
        assertTrue("a dynamic-list table carrying its required node publishes a known set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(dynamicListTable));

        // The handler list lives on the Table, so losing only this node must suppress event judgment.
        dynamicListTable.eUnset(feature(dynamicListTable, "extInfo")); //$NON-NLS-1$
        assertFalse("a dynamic-list table missing its required node has an incomplete set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(dynamicListTable));

        list.eUnset(feature(list, "extInfo")); //$NON-NLS-1$
        FormElementWriter.ExtInfoRequirement declaredDynamicList =
            FormElementWriter.extInfoRequirement(dynamicListTable);
        assertEquals("the declared type still requires the table node when the attribute lost its own", //$NON-NLS-1$
            "DynamicListTableExtInfo", declaredDynamicList.classifier()); //$NON-NLS-1$
        assertFalse("the missing attribute node must not turn the table requirement into NONE", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(dynamicListTable));

        newCollectionAttribute(form, "Rows"); //$NON-NLS-1$
        assertTrue("a ValueTable table requires no node and publishes a known set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(boundTable(form, "Rows"))); //$NON-NLS-1$
        EObject rowTable = boundTable(form, "Rows", "QueryField"); //$NON-NLS-1$ //$NON-NLS-2$
        FormElementWriter.ExtInfoRequirement rowRequirement =
            FormElementWriter.extInfoRequirement(rowTable);
        assertFalse("a dotted path is unreadable because its metadata leaf is unresolved", //$NON-NLS-1$
            rowRequirement.readable());
        assertFalse("an unreadable dotted table cannot publish a provably complete set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(rowTable));

        EObject valueList = formLikeObject("FormAttribute"); //$NON-NLS-1$
        valueList.eSet(feature(valueList, "name"), "Choices"); //$NON-NLS-1$ //$NON-NLS-2$
        setFormLikeValueType(valueList, "ValueList"); //$NON-NLS-1$
        addTo(form, "attributes", valueList); //$NON-NLS-1$
        assertTrue("a ValueList table requires no node and publishes a known set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(
                boundTable(form, "Choices"))); //$NON-NLS-1$

        EObject staleDynamicList = formLikeObject("FormAttribute"); //$NON-NLS-1$
        staleDynamicList.eSet(feature(staleDynamicList, "name"), "StaleList"); //$NON-NLS-1$ //$NON-NLS-2$
        setFormLikeValueType(staleDynamicList, "ValueList"); //$NON-NLS-1$
        setContainedClassifier(staleDynamicList, "extInfo", "DynamicListExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", staleDynamicList); //$NON-NLS-1$
        EObject scalarTable = boundTable(form, "StaleList"); //$NON-NLS-1$
        FormElementWriter.ExtInfoRequirement scalarRequirement =
            FormElementWriter.extInfoRequirement(scalarTable);
        assertTrue("the scalar declaration is readable despite its stale attribute node", //$NON-NLS-1$
            scalarRequirement.readable());
        assertNull("a scalar declaration requires no table ext-info", scalarRequirement.classifier()); //$NON-NLS-1$
        assertTrue("a scalar table carrying no node publishes a known set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(scalarTable));

        EObject multi = formLikeObject("FormAttribute"); //$NON-NLS-1$
        multi.eSet(feature(multi, "name"), "Choice"); //$NON-NLS-1$ //$NON-NLS-2$
        setFormLikeValueTypes(multi, "DynamicList", "String"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", multi); //$NON-NLS-1$
        EObject multiTable = boundTable(form, "Choice"); //$NON-NLS-1$
        FormElementWriter.ExtInfoRequirement multiRequirement =
            FormElementWriter.extInfoRequirement(multiTable);
        assertTrue("the platform gives a multi-typed attribute a readable no-node answer", //$NON-NLS-1$
            multiRequirement.readable());
        assertNull("a multi-typed attribute requires no table ext-info", //$NON-NLS-1$
            multiRequirement.classifier());
        assertTrue("a multi-typed table carrying no node publishes a known set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(multiTable));

        EObject object = form.eClass().getEPackage().getEFactoryInstance()
            .create(MODEL.formAttribute);
        object.eSet(feature(object, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        setFormLikeValueType(object, "DocumentObject.Order"); //$NON-NLS-1$
        addTo(form, "attributes", object); //$NON-NLS-1$
        EObject dottedTable = boundTable(form, "Object.Goods"); //$NON-NLS-1$
        FormElementWriter.ExtInfoRequirement dottedRequirement =
            FormElementWriter.extInfoRequirement(dottedTable);
        assertFalse("a dotted path's metadata leaf cannot be read from the form model", //$NON-NLS-1$
            dottedRequirement.readable());
        assertFalse("an unresolved metadata leaf cannot prove a complete event set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(dottedTable));
        assertFalse("split segments still form an unreadable dotted path", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(
                boundTable(form, "Object", "Goods"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("a table naming no form attribute has an unreadable pairing", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(
                boundTable(form, "NoSuchAttribute"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateTableSynchronizesTheDataPathExtInfoPairing()
    {
        EObject dynamicForm = newForm();
        newDynamicListAttribute(dynamicForm, "List"); //$NON-NLS-1$
        assertNull(FormElementWriter.createTable(dynamicForm, "ListTable", null, "List", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]));
        EObject dynamicTable = FormElementWriter.findFormItem(dynamicForm, "ListTable"); //$NON-NLS-1$
        EObject dynamicExtInfo = FormElementWriter.extInfoInstance(dynamicTable);
        assertNotNull("a DynamicList table must carry its platform-created ext-info", dynamicExtInfo); //$NON-NLS-1$
        assertEquals("DynamicListTableExtInfo", dynamicExtInfo.eClass().getName()); //$NON-NLS-1$
        assertTrue("the written pairing must make the table's event union whole", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(dynamicTable));

        EObject collectionForm = newForm();
        newCollectionAttribute(collectionForm, "Rows"); //$NON-NLS-1$
        assertNull(FormElementWriter.createTable(collectionForm, "RowsTable", null, "Rows", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]));
        EObject collectionTable = FormElementWriter.findFormItem(collectionForm, "RowsTable"); //$NON-NLS-1$
        assertNull("a ValueTable table requires no ext-info node", //$NON-NLS-1$
            FormElementWriter.extInfoInstance(collectionTable));
        assertTrue("the no-node pairing must also make the table's event union whole", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(collectionTable));
    }

    @Test
    public void testAnUnmappedDynamicListFormExtInfoStillPublishesAKnownSet()
        throws ReflectiveOperationException
    {
        FormRootModel model = newFormRootModel("DynamicList.List", true); //$NON-NLS-1$
        model.giveExtInfo("DynamicListFormExtInfo"); //$NON-NLS-1$

        assertFalse("the platform's exact map must still omit this form ext-info", //$NON-NLS-1$
            hasPlatformTypeMapping("DynamicListFormExtInfo")); //$NON-NLS-1$
        assertTrue("the platform map's miss means no events, not an unknown event set", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(model.form));
    }

    @Test
    public void testAnUnmappedExtendedTooltipStillPublishesAKnownSet()
        throws ReflectiveOperationException
    {
        EObject tooltip = formLikeObject("ExtendedTooltip"); //$NON-NLS-1$
        setContainedClassifier(tooltip, "extInfo", "LabelDecorationExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("the platform's exact map must still omit ExtendedTooltip", //$NON-NLS-1$
            hasPlatformTypeMapping("ExtendedTooltip")); //$NON-NLS-1$
        assertTrue("the tooltip carries its required label node, so its union is whole", //$NON-NLS-1$
            FormElementWriter.publishesKnownEventSet(tooltip));
    }

    @Test
    public void testAGroupBindsHandlersThroughItsExtInfo()
    {
        // #651: FormGroup holds no handler list; its GroupExtInfo does, and that is where EDT binds.
        EObject group = groupWithHandlerExtInfo("OnCurrentPageChange", "PagesOnChange"); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("a group whose ext-info holds a handler list binds handlers", //$NON-NLS-1$
            FormElementWriter.bindsHandlers(group));
        EObject found = FormElementWriter.findFormHandler(group, "oncurrentpagechange"); //$NON-NLS-1$
        assertNotNull("a binding inside the ext-info must be addressable from the group", found); //$NON-NLS-1$
        assertEquals("PagesOnChange", found.eGet(found.eClass().getEStructuralFeature("name"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.findFormHandler(group, "OnCollapse")); //$NON-NLS-1$
    }

    @Test
    public void testAnElementWithNoHandlerListAnywhereBindsNone()
    {
        assertFalse("no list on the element and none on its ext-info", //$NON-NLS-1$
            FormElementWriter.bindsHandlers(typedElement("FormGroup", "Pages", "PagesGroupExtInfo"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("no ext-info at all", //$NON-NLS-1$
            FormElementWriter.bindsHandlers(typedElement("FormGroup", "Pages", null))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("an element holding its own list still binds", //$NON-NLS-1$
            FormElementWriter.bindsHandlers(typedElement("FormField", "InputField", null, true))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A {@code FormGroup} with no handler list of its own, whose {@code PagesGroupExtInfo} holds one
     * binding of {@code eventName} to {@code procedure}.
     */
    private static EObject groupWithHandlerExtInfo(String eventName, String procedure)
    {
        EPackage pack = EcoreFactory.eINSTANCE.createEPackage();
        pack.setName("probe"); //$NON-NLS-1$
        EClass event = namedClass(pack, "Event"); //$NON-NLS-1$
        EClass handler = namedClass(pack, "EventHandler"); //$NON-NLS-1$
        EReference eventRef = EcoreFactory.eINSTANCE.createEReference();
        eventRef.setName("event"); //$NON-NLS-1$
        eventRef.setEType(event);
        eventRef.setContainment(true);
        handler.getEStructuralFeatures().add(eventRef);
        EClass ext = EcoreFactory.eINSTANCE.createEClass();
        ext.setName("PagesGroupExtInfo"); //$NON-NLS-1$
        pack.getEClassifiers().add(ext);
        EReference handlers = EcoreFactory.eINSTANCE.createEReference();
        handlers.setName("handlers"); //$NON-NLS-1$
        handlers.setEType(handler);
        handlers.setContainment(true);
        handlers.setUpperBound(-1);
        ext.getEStructuralFeatures().add(handlers);
        EClass groupClass = EcoreFactory.eINSTANCE.createEClass();
        groupClass.setName("FormGroup"); //$NON-NLS-1$
        pack.getEClassifiers().add(groupClass);
        EReference extInfo = EcoreFactory.eINSTANCE.createEReference();
        extInfo.setName("extInfo"); //$NON-NLS-1$
        extInfo.setEType(ext);
        extInfo.setContainment(true);
        groupClass.getEStructuralFeatures().add(extInfo);

        EObject eventObject = pack.getEFactoryInstance().create(event);
        eventObject.eSet(event.getEStructuralFeature("name"), eventName); //$NON-NLS-1$
        EObject handlerObject = pack.getEFactoryInstance().create(handler);
        handlerObject.eSet(handler.getEStructuralFeature("name"), procedure); //$NON-NLS-1$
        handlerObject.eSet(eventRef, eventObject);
        EObject extObject = pack.getEFactoryInstance().create(ext);
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>)extObject.eGet(handlers);
        list.add(handlerObject);
        EObject group = pack.getEFactoryInstance().create(groupClass);
        group.eSet(extInfo, extObject);
        return group;
    }

    /** An EClass in {@code pack} carrying a single String {@code name} attribute. */
    private static EClass namedClass(EPackage pack, String className)
    {
        EClass eClass = EcoreFactory.eINSTANCE.createEClass();
        eClass.setName(className);
        EAttribute name = EcoreFactory.eINSTANCE.createEAttribute();
        name.setName("name"); //$NON-NLS-1$
        name.setEType(EcorePackage.Literals.ESTRING);
        eClass.getEStructuralFeatures().add(name);
        pack.getEClassifiers().add(eClass);
        return eClass;
    }

    /**
     * A dynamic element of {@code eClassName} whose {@code type} reads {@code typeLiteral}, carrying
     * an {@code extInfo} of {@code extClassName} - or none when that is {@code null}. The type
     * matters: the classifier an element REQUIRES is read from it.
     */
    private static EObject typedElement(String eClassName, String typeLiteral, String extClassName)
    {
        return typedElement(eClassName, typeLiteral, extClassName, false);
    }

    private static EObject typedElement(String eClassName, String typeLiteral, String extClassName,
        boolean withHandlers)
    {
        EPackage pack = EcoreFactory.eINSTANCE.createEPackage();
        pack.setName("probe"); //$NON-NLS-1$
        EEnum typeEnum = EcoreFactory.eINSTANCE.createEEnum();
        typeEnum.setName("ManagedFormGroupType"); //$NON-NLS-1$
        EEnumLiteral literal = EcoreFactory.eINSTANCE.createEEnumLiteral();
        literal.setName(typeLiteral);
        literal.setLiteral(typeLiteral);
        typeEnum.getELiterals().add(literal);
        EClass eClass = EcoreFactory.eINSTANCE.createEClass();
        eClass.setName(eClassName);
        EAttribute type = EcoreFactory.eINSTANCE.createEAttribute();
        type.setName("type"); //$NON-NLS-1$
        type.setEType(typeEnum);
        eClass.getEStructuralFeatures().add(type);
        pack.getEClassifiers().add(typeEnum);
        pack.getEClassifiers().add(eClass);
        EClass extClass = null;
        EReference extInfo = null;
        if (extClassName != null)
        {
            extClass = EcoreFactory.eINSTANCE.createEClass();
            extClass.setName(extClassName);
            pack.getEClassifiers().add(extClass);
        }
        extInfo = EcoreFactory.eINSTANCE.createEReference();
        extInfo.setName("extInfo"); //$NON-NLS-1$
        extInfo.setEType(extClass != null ? extClass : EcorePackage.Literals.EOBJECT);
        extInfo.setContainment(true);
        eClass.getEStructuralFeatures().add(extInfo);
        if (withHandlers)
        {
            EReference handlers = EcoreFactory.eINSTANCE.createEReference();
            handlers.setName("handlers"); //$NON-NLS-1$
            handlers.setEType(EcorePackage.Literals.EOBJECT);
            handlers.setContainment(true);
            handlers.setUpperBound(-1);
            eClass.getEStructuralFeatures().add(handlers);
        }
        EObject element = pack.getEFactoryInstance().create(eClass);
        element.eSet(type, literal.getInstance());
        if (extClass != null)
        {
            element.eSet(extInfo, pack.getEFactoryInstance().create(extClass));
        }
        return element;
    }

    /** A dynamic object whose EClass carries only the name the platform-type map is keyed by. */
    private static EObject bareElement(String eClassName)
    {
        EPackage pack = EcoreFactory.eINSTANCE.createEPackage();
        pack.setName("probe"); //$NON-NLS-1$
        EClass eClass = EcoreFactory.eINSTANCE.createEClass();
        eClass.setName(eClassName);
        pack.getEClassifiers().add(eClass);
        return pack.getEFactoryInstance().create(eClass);
    }

    /** Creates one classifier from the package-backed form fixture. */
    private static EObject formLikeObject(String eClassName)
    {
        EClass eClass = modelClass(eClassName);
        return eClass.getEPackage().getEFactoryInstance().create(eClass);
    }

    /** A Table attached to {@code form}, with its path built through the form package factory. */
    @SuppressWarnings("unchecked")
    private static EObject boundTable(EObject form, String... segments)
    {
        EPackage pack = form.eClass().getEPackage();
        EObject table = pack.getEFactoryInstance().create(MODEL.table);
        EClass dataPathClass = (EClass)pack.getEClassifier("DataPath"); //$NON-NLS-1$
        EObject dataPath = pack.getEFactoryInstance().create(dataPathClass);
        ((List<String>)dataPath.eGet(feature(dataPath, "segments"))) //$NON-NLS-1$
            .addAll(Arrays.asList(segments));
        table.eSet(feature(table, "dataPath"), dataPath); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        return table;
    }

    /** Sets a contained classifier through the element's package factory. */
    private static void setContainedClassifier(EObject element, String featureName,
        String classifierName)
    {
        EPackage pack = element.eClass().getEPackage();
        EClass classifier = (EClass)pack.getEClassifier(classifierName);
        element.eSet(feature(element, featureName), pack.getEFactoryInstance().create(classifier));
    }

    /** Sets the synthetic form fixture's value type through its package-backed holder. */
    private static void setFormLikeValueType(EObject attribute, String typeName)
    {
        setFormLikeValueTypes(attribute, typeName);
    }

    /** Sets one or more declared types on the synthetic form attribute. */
    @SuppressWarnings("unchecked")
    private static void setFormLikeValueTypes(EObject attribute, String... typeNames)
    {
        EPackage pack = attribute.eClass().getEPackage();
        EClass typeDescriptionClass = (EClass)pack.getEClassifier("TypeDescription"); //$NON-NLS-1$
        EObject typeDescription = pack.getEFactoryInstance().create(typeDescriptionClass);
        for (String typeName : typeNames)
        {
            Type type = McoreFactory.eINSTANCE.createType();
            type.setName(typeName);
            ((List<EObject>)typeDescription.eGet(feature(typeDescription, "types"))).add(type); //$NON-NLS-1$
        }
        attribute.eSet(feature(attribute, "valueType"), typeDescription); //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked")
    private static boolean hasPlatformTypeMapping(String eClassName)
        throws ReflectiveOperationException
    {
        Field field = FormElementWriter.class.getDeclaredField("PLATFORM_TYPE_BY_ECLASS"); //$NON-NLS-1$
        field.setAccessible(true);
        return ((Map<String, String>)field.get(null)).containsKey(eClassName);
    }

    private static EObject addNamedItem(EObject owner, String eClassName, String name)
    {
        EObject item = newObject(modelClass(eClassName));
        item.eSet(feature(item, "name"), name); //$NON-NLS-1$
        addTo(owner, "items", item); //$NON-NLS-1$
        return item;
    }

    @Test
    public void testResolveFormMemberRejectsForeignAndUnknownKind()
    {
        EObject form = newForm();
        EObject field = addNamedItem(form, "FormField", "KindProbeField"); //$NON-NLS-1$ //$NON-NLS-2$

        // The element's OWN kind resolves it, in either language.
        assertSame(field, FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Field.KindProbeField"))); //$NON-NLS-1$
        assertSame(field, FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F." + RU_FIELD + ".KindProbeField"))); //$NON-NLS-1$ //$NON-NLS-2$

        // Every OTHER kind token - and a MISSPELT one - addresses nothing. Before issue #343 each of
        // these fell through to the by-name item search and handed delete_metadata the FIELD.
        String[] foreign = { "Button", "Decoration", "Group", "Table", "Attribute", "Command", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "Fielld", RU_BUTTON, RU_DECORATION, RU_GROUP, RU_TABLE, RU_ATTRIBUTE, RU_COMMAND }; //$NON-NLS-1$
        for (String token : foreign)
        {
            assertNull("kind '" + token + "' must not address the FormField", //$NON-NLS-1$ //$NON-NLS-2$
                FormElementWriter.resolveFormMember(form,
                    FormElementWriter.parse("CommonForm.F." + token + ".KindProbeField"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testResolveFormMemberKindIsCheckedForEveryAddressableKind()
    {
        EObject form = newForm();
        EObject button = addNamedItem(form, "Button", "ProbeButton"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject group = addNamedItem(form, "FormGroup", "ProbeGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject decoration = addNamedItem(form, "Decoration", "ProbeDecoration"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject table = addNamedItem(form, "Table", "ProbeTable"); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(button, FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Button.ProbeButton"))); //$NON-NLS-1$
        assertSame(group, FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Group.ProbeGroup"))); //$NON-NLS-1$
        assertSame(decoration, FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Decoration.ProbeDecoration"))); //$NON-NLS-1$
        assertSame(table, FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Table.ProbeTable"))); //$NON-NLS-1$

        // Each of them is refused under a NEIGHBOUR's token.
        assertNull(FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Field.ProbeButton"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Table.ProbeGroup"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Button.ProbeDecoration"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveFormMember(form,
            FormElementWriter.parse("CommonForm.F.Group.ProbeTable"))); //$NON-NLS-1$
    }

    /**
     * THE classification table of issue #343, pinned per EClass: every element {@code findFormItem}
     * can return whose class a token DOES denote is addressed by exactly ONE token (its own, or the
     * one denoting the base it inherits from) - and refused under every other one. "No token denotes
     * it" must not silently mean "every token fits": that was the same hole one level down. The one
     * class no token denotes, {@code Addition}, is pinned by
     * {@link #testTableAdditionIsTheOneClassNoKindTokenDenotes} instead.
     */
    @Test
    public void testEveryTokenDenotedFormItemClassResolvesOnlyUnderItsOwnToken()
    {
        EObject form = newForm();
        // FormGroup / ContextMenu / AutoCommandBar / the two actions panels all inherit the abstract
        // Group -> the Group token; ExtendedTooltip inherits Decoration -> the Decoration token.
        EObject bar = FormElementWriter.findFormItem(form, "FormCommandBar"); //$NON-NLS-1$
        assertNotNull(bar);
        EObject field = addNamedItem(form, "FormField", "ClsField"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject menu = addChild(field, "contextMenu", "ContextMenu", "ClsFieldContextMenu"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        EObject tooltip =
            addChild(field, "extendedTooltip", "ExtendedTooltip", "ClsFieldExtendedTooltip"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        EObject group = addNamedItem(form, "FormGroup", "ClsGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject selectedPanel =
            addNamedItem(form, "SelectedItemsActionsPanel", "ClsSelectedPanel"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject rowPanel = addNamedItem(form, "RowActionsPanel", "ClsRowPanel"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject button = addNamedItem(form, "Button", "ClsButton"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject decoration = addNamedItem(form, "Decoration", "ClsDecoration"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject table = addNamedItem(form, "Table", "ClsTable"); //$NON-NLS-1$ //$NON-NLS-2$

        assertAddressedOnlyBy(form, bar, "Group", RU_GROUP); //$NON-NLS-1$
        assertAddressedOnlyBy(form, menu, "Group", RU_GROUP); //$NON-NLS-1$
        assertAddressedOnlyBy(form, group, "Group", RU_GROUP); //$NON-NLS-1$
        assertAddressedOnlyBy(form, selectedPanel, "Group", RU_GROUP); //$NON-NLS-1$
        assertAddressedOnlyBy(form, rowPanel, "Group", RU_GROUP); //$NON-NLS-1$
        assertAddressedOnlyBy(form, tooltip, "Decoration", RU_DECORATION); //$NON-NLS-1$
        assertAddressedOnlyBy(form, decoration, "Decoration", RU_DECORATION); //$NON-NLS-1$
        assertAddressedOnlyBy(form, field, "Field", RU_FIELD); //$NON-NLS-1$
        assertAddressedOnlyBy(form, button, "Button", RU_BUTTON); //$NON-NLS-1$
        assertAddressedOnlyBy(form, table, "Table", RU_TABLE); //$NON-NLS-1$
    }

    @Test
    public void testTableAdditionIsAddressableByNoKindTokenAtAll()
    {
        // A table Addition inherits FormItem directly (the platform gives it its own base type,
        // FormItemAddition), so NO token denotes it - and therefore NO token addresses it. Accepting
        // "any recognized token" to keep it reachable was the same defect one level down: it let
        // '...Button.<addition>' through to the DELETE path, removing an element under a kind it
        // plainly is not.
        EObject form = newForm();
        EObject table = addNamedItem(form, "Table", "AddProbeTable"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject addition =
            addChild(table, "searchStringAddition", "Addition", "AddProbeTableSearchString"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertSame(addition, FormElementWriter.findFormItem(form, "AddProbeTableSearchString")); //$NON-NLS-1$

        String[] tokens = { "Group", "Field", "Button", "Decoration", "Table", "Attribute", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "Command", "Fielld", RU_GROUP, RU_FIELD, RU_BUTTON, RU_DECORATION, RU_TABLE, //$NON-NLS-1$ //$NON-NLS-2$
            RU_ATTRIBUTE, RU_COMMAND };
        for (String token : tokens)
        {
            assertNull("no kind token may address a table addition, '" + token + "' included", //$NON-NLS-1$ //$NON-NLS-2$
                FormElementWriter.resolveFormMember(form, FormElementWriter.parse(
                    "CommonForm.F." + token + ".AddProbeTableSearchString"))); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(token, FormElementWriter.matchesKindToken(addition, token));
            // ... and it cannot own a handler under any of them either.
            assertNull(token, FormElementWriter.resolveHandlerContainer(form, FormElementWriter.parse(
                "CommonForm.F." + token + ".AddProbeTableSearchString.Handler.OnChange"))); //$NON-NLS-1$ //$NON-NLS-2$
        }

        // The refusal must not read as "no such element": it exists, it simply has no address.
        String advice = FormElementWriter.kindMismatchAdvice(form, "Button", //$NON-NLS-1$
            "AddProbeTableSearchString", "CommonForm.F.Button.AddProbeTableSearchString"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(advice, advice.contains("there IS an element with this name")); //$NON-NLS-1$
        assertTrue(advice, advice.contains("no kind token addresses")); //$NON-NLS-1$
    }

    /**
     * The corrected address an advice quotes back must RESOLVE - the invariant, not its wording. A
     * test that only greps the message would keep passing while the suggestion sends the caller to an
     * address that cannot work (a command's handler leaf must be Action, not the event that was
     * mistyped against it).
     */
    @Test
    public void testEveryAddressAnAdviceSuggestsActuallyResolves()
    {
        EObject form = newForm();
        addNamedItem(form, "FormField", "AdvFld"); //$NON-NLS-1$ //$NON-NLS-2$
        addNamedItem(form, "FormGroup", "AdvGrp"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject command = newObject(MODEL.formCommand);
        command.eSet(feature(command, "name"), "AdvCmd"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "formCommands", command); //$NON-NLS-1$

        // Leaf addresses: the suggestion must resolve as a MEMBER.
        String[][] leaves = { { "Button", "AdvFld" }, { "Field", "AdvGrp" }, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            { "Field", "AdvCmd" }, { "Fielld", "AdvFld" } }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        for (String[] probe : leaves)
        {
            String fqn = "CommonForm.F." + probe[0] + "." + probe[1]; //$NON-NLS-1$ //$NON-NLS-2$
            String suggested = quotedAddressOf(
                FormElementWriter.kindMismatchAdvice(form, probe[0], probe[1], fqn));
            assertNotNull("no address quoted for " + fqn, suggested); //$NON-NLS-1$
            assertNotNull("the suggested address must resolve: " + suggested, //$NON-NLS-1$
                FormElementWriter.resolveFormMember(form, FormElementWriter.parse(suggested)));
        }

        // ---- owner addresses: THE family of three, all judged by one question to the model ------
        // The corrected owner is asked whether it takes a handler for the address's leaf, the way
        // createHandler asks it. No branch keys off an event NAME.

        // (1) command owner, item-level event: the leaf is corrected WITH the kind, because the
        // model gives a command one anonymous handler slot and the FQN spells it with the action
        // token. Accepted - and the acceptance comes from the container's structure.
        String cmdFqn = "CommonForm.F.Button.AdvCmd.Handler.OnChange"; //$NON-NLS-1$
        String cmdSuggested = quotedAddressOf(FormElementWriter.handlerOwnerKindMismatchAdvice(form,
            FormElementWriter.parse(cmdFqn), cmdFqn, null));
        assertEquals("CommonForm.F.Command.AdvCmd.Handler.Action", cmdSuggested); //$NON-NLS-1$
        EObject container = FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse(cmdSuggested));
        assertSame(command, container);
        assertNull("the suggested leaf must be one the container really takes", //$NON-NLS-1$
            FormElementWriter.createHandler(container, "Action", "AdvCmdProc", null, null, //$NON-NLS-1$ //$NON-NLS-2$
                null, new String[1]));

        // (2) item owner, command leaf, and (3) item owner, an event this owner does not carry.
        // Both are refused by the SAME question - nothing here enumerates 'Action'. This fixture's
        // FormField has no handlers collection and no action slot, so the model's answer is "takes
        // no handler at all", and neither leaf may be advertised.
        for (String leaf : new String[] { "Action", "OnChange", "Click" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String itemFqn = "CommonForm.F.Button.AdvFld.Handler." + leaf; //$NON-NLS-1$
            String advice = FormElementWriter.handlerOwnerKindMismatchAdvice(form,
                FormElementWriter.parse(itemFqn), itemFqn, null);
            assertTrue(advice, advice.contains("but it is a Field")); //$NON-NLS-1$
            assertFalse("an event the corrected owner does not take must not be advertised: " //$NON-NLS-1$
                + advice, advice.contains("Use '")); //$NON-NLS-1$
            assertTrue(advice, advice.contains("not among the events a Field publishes")); //$NON-NLS-1$
        }

        // An FQN this writer would not parse can never be offered as one to USE, whatever a caller
        // passes - the guarantee lives in the advice, not in the callers' discipline. The advice
        // still names the kind, so it stays actionable.
        String junk = FormElementWriter.kindMismatchAdvice(form, "Button", "AdvFld", //$NON-NLS-1$ //$NON-NLS-2$
            "Nonsense.Prefix.Button.AdvFld"); //$NON-NLS-1$
        assertFalse("a non-parseable address must not be quoted back: " + junk, //$NON-NLS-1$
            junk.contains("Use '")); //$NON-NLS-1$
        assertTrue(junk, junk.contains("Address it with the 'Field' kind")); //$NON-NLS-1$

        // The mirror of the command-owner case, kept as its own probe because it is the one the
        // review found FIRST: correcting only the owner KIND of '...Command.AdvFld.Handler.Action'
        // (AdvFld is a FIELD) yields '...Field.AdvFld.Handler.Action' - which parses and can never
        // work. It is refused by the SAME question as the loop above, with no wording of its own.
        String actionFqn = "CommonForm.F.Command.AdvFld.Handler.Action"; //$NON-NLS-1$
        String actionAdvice = FormElementWriter.handlerOwnerKindMismatchAdvice(form,
            FormElementWriter.parse(actionFqn), actionFqn, null);
        assertTrue(actionAdvice, actionAdvice.contains("but it is a Field")); //$NON-NLS-1$
        assertFalse("an event the corrected owner cannot carry must not be quoted as an address: " //$NON-NLS-1$
            + actionAdvice, actionAdvice.contains("Use '")); //$NON-NLS-1$
        assertTrue(actionAdvice,
            actionAdvice.contains("not among the events a Field publishes")); //$NON-NLS-1$
        // ... and the address that was NOT quoted really is unusable, judged by the binder itself.
        EObject wrongOwner = FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse("CommonForm.F.Field.AdvFld.Handler.Action")); //$NON-NLS-1$
        assertNotNull(wrongOwner);
        assertNull("a FIELD has no Action handler slot", //$NON-NLS-1$
            FormElementWriter.findFormHandler(wrongOwner, "Action")); //$NON-NLS-1$
    }

    /** The FQN an advice quotes between single quotes, or {@code null} when it quotes none. */
    private static String quotedAddressOf(String advice)
    {
        int open = advice.indexOf('\'');
        int close = advice.indexOf('\'', open + 1);
        return open < 0 || close < 0 ? null : advice.substring(open + 1, close);
    }

    /**
     * The two resolvers are NOT symmetric: {@code resolveFormMember} routes Attribute / Command into
     * their own containments before the items tree, but {@code resolveHandlerContainer} routes away
     * only Command - so an Attribute owner token DOES reach the by-name item lookup. This guards the
     * ordinary-item case, which both the old and the new predicate reject (an item's EClass denotes a
     * kind, and that kind is not ATTRIBUTE); the case that DISCRIMINATES the fix is a tokenless class,
     * pinned by {@link #testTableAdditionIsAddressableByNoKindTokenAtAll}.
     */
    @Test
    public void testAttributeOwnerTokenIsRefusedForAnOrdinaryItem()
    {
        EObject form = newForm();
        addNamedItem(form, "FormField", "OwnerProbeFld"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("Attribute names no element kind and must not own a handler", //$NON-NLS-1$
            FormElementWriter.resolveHandlerContainer(form, FormElementWriter.parse(
                "CommonForm.F.Attribute.OwnerProbeFld.Handler.OnChange"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveHandlerContainer(form, FormElementWriter.parse(
            "CommonForm.F." + RU_ATTRIBUTE + ".OwnerProbeFld.Handler.OnChange"))); //$NON-NLS-1$ //$NON-NLS-2$
        // The item's own kind still owns its handler.
        assertNotNull(FormElementWriter.resolveHandlerContainer(form, FormElementWriter.parse(
            "CommonForm.F.Field.OwnerProbeFld.Handler.OnChange"))); //$NON-NLS-1$
    }

    /** A named child attached to a SINGULAR containment (context menu / tooltip / table addition). */
    private static EObject addChild(EObject owner, String featureName, String eClassName, String name)
    {
        EObject child = newObject(modelClass(eClassName));
        child.eSet(feature(child, "name"), name); //$NON-NLS-1$
        owner.eSet(feature(owner, featureName), child);
        return child;
    }

    /**
     * Asserts {@code element} resolves under {@code token} (English) and {@code ruToken} (Russian)
     * and under NO other kind token, nor a misspelt one.
     */
    private static void assertAddressedOnlyBy(EObject form, EObject element, String token,
        String ruToken)
    {
        String name = (String)element.eGet(feature(element, "name")); //$NON-NLS-1$
        String label = element.eClass().getName() + " '" + name + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        for (String accepted : new String[] { token, ruToken })
        {
            assertSame(label + " must resolve under '" + accepted + "'", element, //$NON-NLS-1$ //$NON-NLS-2$
                FormElementWriter.resolveFormMember(form,
                    FormElementWriter.parse("CommonForm.F." + accepted + "." + name))); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String[] all = { "Group", "Field", "Button", "Decoration", "Table", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            RU_GROUP, RU_FIELD, RU_BUTTON, RU_DECORATION, RU_TABLE, "Fielld" }; //$NON-NLS-1$
        for (String other : all)
        {
            if (other.equals(token) || other.equals(ruToken))
            {
                continue;
            }
            assertNull(label + " must NOT resolve under '" + other + "'", //$NON-NLS-1$ //$NON-NLS-2$
                FormElementWriter.resolveFormMember(form,
                    FormElementWriter.parse("CommonForm.F." + other + "." + name))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testResolveHandlerContainerRejectsForeignOwnerKind()
    {
        EObject form = newForm();
        EObject field = addNamedItem(form, "FormField", "KindProbeField"); //$NON-NLS-1$ //$NON-NLS-2$

        // The owner's own kind binds, in either language.
        assertSame(field, FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse("CommonForm.F.Field.KindProbeField.Handler.OnChange"))); //$NON-NLS-1$
        assertSame(field, FormElementWriter.resolveHandlerContainer(form, FormElementWriter.parse(
            "CommonForm.F." + RU_FIELD + ".KindProbeField.Handler.OnChange"))); //$NON-NLS-1$ //$NON-NLS-2$

        // A foreign owner kind and a misspelt one bind nothing - the handler must not land on the
        // element that merely bears the name.
        assertNull(FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse("CommonForm.F.Button.KindProbeField.Handler.OnChange"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveHandlerContainer(form, FormElementWriter.parse(
            "CommonForm.F." + RU_BUTTON + ".KindProbeField.Handler.OnChange"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse("CommonForm.F.Fielld.KindProbeField.Handler.OnChange"))); //$NON-NLS-1$

        // A designer-owned owner keeps its supported address (an AutoCommandBar IS a Group), and is
        // refused under a foreign token exactly like any other element.
        EObject bar = FormElementWriter.findFormItem(form, "FormCommandBar"); //$NON-NLS-1$
        assertSame(bar, FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse("CommonForm.F.Group.FormCommandBar.Handler.OnChange"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveHandlerContainer(form,
            FormElementWriter.parse("CommonForm.F.Field.FormCommandBar.Handler.OnChange"))); //$NON-NLS-1$
    }

    @Test
    public void testKindMismatchAdviceNamesTheActualKind()
    {
        EObject form = newForm();
        addNamedItem(form, "FormField", "KindProbeField"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "ProbeAttr"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        String fqn = "Catalog.Catalog.Form.ItemForm.Button.KindProbeField"; //$NON-NLS-1$

        // A foreign kind: name the kind the element REALLY has and spell the corrected address.
        String advice = FormElementWriter.kindMismatchAdvice(form, "Button", "KindProbeField", fqn); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(advice, advice.contains("it is a Field")); //$NON-NLS-1$
        assertTrue(advice, advice.contains("Catalog.Catalog.Form.ItemForm.Field.KindProbeField")); //$NON-NLS-1$
        // A MISSPELT kind gets the same advice - the element is what matters, not the typo.
        String typo = FormElementWriter.kindMismatchAdvice(form, "Fielld", "KindProbeField", //$NON-NLS-1$ //$NON-NLS-2$
            "Catalog.Catalog.Form.ItemForm.Fielld.KindProbeField"); //$NON-NLS-1$
        assertTrue(typo, typo.contains("it is a Field")); //$NON-NLS-1$
        assertTrue(typo, typo.contains("Catalog.Catalog.Form.ItemForm.Field.KindProbeField")); //$NON-NLS-1$
        // A Russian kind token is judged the same way.
        String ru = FormElementWriter.kindMismatchAdvice(form, RU_BUTTON, "KindProbeField", //$NON-NLS-1$
            "Catalog.Catalog.Form.ItemForm." + RU_BUTTON + ".KindProbeField"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(ru, ru.contains("it is a Field")); //$NON-NLS-1$
        // An ATTRIBUTE is named with the right article.
        String attr = FormElementWriter.kindMismatchAdvice(form, "Field", "ProbeAttr", //$NON-NLS-1$ //$NON-NLS-2$
            "Catalog.Catalog.Form.ItemForm.Field.ProbeAttr"); //$NON-NLS-1$
        assertTrue(attr, attr.contains("it is an Attribute")); //$NON-NLS-1$
        assertTrue(attr, attr.contains("Catalog.Catalog.Form.ItemForm.Attribute.ProbeAttr")); //$NON-NLS-1$

        // Nothing to add when the kind is right, or when no member bears the name at all (never
        // claim an element exists when it does not).
        assertEquals("", FormElementWriter.kindMismatchAdvice(form, "Field", "KindProbeField", fqn)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("", FormElementWriter.kindMismatchAdvice(form, "Field", "NoSuchName_zz", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Catalog.Catalog.Form.ItemForm.Field.NoSuchName_zz")); //$NON-NLS-1$
        // An unrecognized token is still called out even when nothing bears the name.
        String unknown = FormElementWriter.kindMismatchAdvice(form, "Nonsense", "NoSuchName_zz", //$NON-NLS-1$ //$NON-NLS-2$
            "Catalog.Catalog.Form.ItemForm.Nonsense.NoSuchName_zz"); //$NON-NLS-1$
        assertTrue(unknown, unknown.contains("not a form element kind")); //$NON-NLS-1$
        assertTrue(unknown, unknown.contains("Nonsense")); //$NON-NLS-1$
        // No FQN to retarget: name the KIND, never quote a '<Kind>.<Name>' tail as an address -
        // parse() rejects such a string, so "Use 'Field.KindProbeField'" would send the caller
        // somewhere that cannot work.
        String bare = FormElementWriter.kindMismatchAdvice(form, "Button", "KindProbeField", null); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(bare, bare.contains("Address it with the 'Field' kind")); //$NON-NLS-1$
        assertFalse(bare, bare.contains("Use '")); //$NON-NLS-1$
        assertNull(FormElementWriter.parse("Field.KindProbeField")); //$NON-NLS-1$

        // The COMMAND-owner fallback is the discriminating case: with the pre-fix tail fallback the
        // Action rewrite chopped 'Command.Refresh' into 'Command.Action', losing the owner name.
        EObject command = newObject(MODEL.formCommand);
        command.eSet(feature(command, "name"), "BareCmd"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "formCommands", command); //$NON-NLS-1$
        String bareOwner = FormElementWriter.handlerOwnerKindMismatchAdvice(form,
            FormElementWriter.parse("CommonForm.F.Button.BareCmd.Handler.OnChange"), null, null); //$NON-NLS-1$
        assertTrue(bareOwner, bareOwner.contains("Address it with the 'Command' kind")); //$NON-NLS-1$
        assertFalse("the owner name must not be swallowed by the Action rewrite: " + bareOwner, //$NON-NLS-1$
            bareOwner.contains("Command.Action")); //$NON-NLS-1$
    }

    @Test
    public void testResolveUniqueFormMemberIsKindAwareAndStillRejectsAmbiguity()
    {
        // The STRICT resolver serves the structural write paths (a move, a button's command
        // re-point). Before issue #343 those looked the item up by NAME alone, so a 'parent' /
        // 'command' property on '...Button.<a field>' still reached the field after the property and
        // delete paths had been fixed - the invariant has to hold for EVERY path, not most of them.
        EObject form = newForm();
        EObject field = addNamedItem(form, "FormField", "UniqProbeFld"); //$NON-NLS-1$ //$NON-NLS-2$

        assertSame(field, FormElementWriter.resolveUniqueFormMember(form,
            FormElementWriter.parse("CommonForm.F.Field.UniqProbeFld"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveUniqueFormMember(form,
            FormElementWriter.parse("CommonForm.F.Button.UniqProbeFld"))); //$NON-NLS-1$
        assertNull(FormElementWriter.resolveUniqueFormMember(form,
            FormElementWriter.parse("CommonForm.F.Fielld.UniqProbeFld"))); //$NON-NLS-1$

        // The ambiguity rejection it exists for is NOT lost to the kind check: two items of the
        // SAME kind bearing one name still throw rather than silently picking the first.
        EObject group = addNamedItem(form, "FormGroup", "DupHost"); //$NON-NLS-1$ //$NON-NLS-2$
        addNamedItem(form, "FormField", "DupName"); //$NON-NLS-1$ //$NON-NLS-2$
        addNamedItem(group, "FormField", "DupName"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            FormElementWriter.resolveUniqueFormMember(form,
                FormElementWriter.parse("CommonForm.F.Field.DupName")); //$NON-NLS-1$
            fail("an ambiguous name must be rejected, not resolved to the first match"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            assertNotNull(e.getMessage());
        }
    }

    @Test
    public void testHandlerOwnerAdviceNeverPointsAtAnAttribute()
    {
        // A handler attaches to a form ITEM or a form COMMAND. When only an ATTRIBUTE bears the
        // owner's name, advising '...Attribute.<name>.Handler.<event>' would hand back an address
        // that cannot resolve either - say what is true instead.
        EObject form = newForm();
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "OwnerAttr"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        FormMemberRef ref =
            FormElementWriter.parse("CommonForm.F.Button.OwnerAttr.Handler.OnChange"); //$NON-NLS-1$
        String advice = FormElementWriter.handlerOwnerKindMismatchAdvice(form, ref,
            "CommonForm.F.Button.OwnerAttr.Handler.OnChange", null); //$NON-NLS-1$
        assertTrue(advice, advice.contains("there IS a form ATTRIBUTE with this name")); //$NON-NLS-1$
        assertFalse("the advice must NOT hand back an unresolvable attribute handler address: " //$NON-NLS-1$
            + advice, advice.contains("Attribute.OwnerAttr.Handler")); //$NON-NLS-1$

        // A form-LEVEL handler address carries no owner segment at all, so it has no advice.
        assertEquals("", FormElementWriter.handlerOwnerKindMismatchAdvice(form, //$NON-NLS-1$
            FormElementWriter.parse("CommonForm.F.Handler.OnOpen"), "CommonForm.F.Handler.OnOpen", null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAdviceRetargetsTheOwnerSegmentEvenWhenTheLeafRepeatsIt()
    {
        // The corrected address is built from the address SHAPE, not by searching for the pair. THE
        // discriminating case: an item named after an event, addressed with an owner token that
        // equals the handler token. '<kindToken>.<name>' then occurs TWICE and a search from the end
        // rewrites the LEAF, handing back 'CommonForm.F.Handler.OnChange.Field.OnChange' - which does
        // not even parse as a handler address. Only the shape rule picks the owner pair.
        EObject form = newForm();
        EObject named = newObject(MODEL.formCommand);
        named.eSet(feature(named, "name"), "OnChange"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "formCommands", named); //$NON-NLS-1$
        String fqn = "CommonForm.F.Handler.OnChange.Handler.OnChange"; //$NON-NLS-1$
        FormMemberRef ref = FormElementWriter.parse(fqn);
        assertEquals("Handler", ref.itemKindToken); //$NON-NLS-1$
        String advice = FormElementWriter.handlerOwnerKindMismatchAdvice(form, ref, fqn, null);
        assertTrue(advice, advice.contains("'CommonForm.F.Command.OnChange.Handler.Action'")); //$NON-NLS-1$
        assertFalse("the LEAF pair must not be the one rewritten: " + advice, //$NON-NLS-1$
            advice.contains("Handler.OnChange.Command.OnChange")); //$NON-NLS-1$

        // A COMMAND owner is corrected too - kind AND event leaf, because a command's only handler
        // slot is its Action. Suggesting '...Command.Refresh.Handler.OnChange' would be right about
        // the owner and still unusable. (What the suggestion must RESOLVE is pinned separately by
        // testEveryAddressAnAdviceSuggestsActuallyResolves.)
        EObject command = newObject(MODEL.formCommand);
        command.eSet(feature(command, "name"), "Refresh"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "formCommands", command); //$NON-NLS-1$
        String cmdFqn = "CommonForm.F.Button.Refresh.Handler.OnChange"; //$NON-NLS-1$
        String cmdAdvice = FormElementWriter.handlerOwnerKindMismatchAdvice(form,
            FormElementWriter.parse(cmdFqn), cmdFqn, null);
        assertTrue(cmdAdvice, cmdAdvice.contains("'CommonForm.F.Command.Refresh.Handler.Action'")); //$NON-NLS-1$
    }

    @Test
    public void testKindTokensResolveIndependentlyOfTheDefaultLocale()
    {
        // Turkish/Azeri lowercasing turns 'I' into the dotless 'i', so a default-locale toLowerCase
        // would make 'FIELD' match no token. Harmless while an unknown token fell through to the
        // by-name search; since issue #343 made the kind decisive it would REJECT a valid address.
        java.util.Locale previous = java.util.Locale.getDefault();
        try
        {
            java.util.Locale.setDefault(new java.util.Locale("tr", "TR")); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(Kind.FIELD, FormElementWriter.kindForToken("FIELD")); //$NON-NLS-1$
            assertEquals(Kind.DECORATION, FormElementWriter.kindForToken("DECORATION")); //$NON-NLS-1$
            EObject form = newForm();
            EObject field = addNamedItem(form, "FormField", "LocaleFld"); //$NON-NLS-1$ //$NON-NLS-2$
            assertSame(field, FormElementWriter.resolveFormMember(form,
                FormElementWriter.parse("CommonForm.F.FIELD.LocaleFld"))); //$NON-NLS-1$
        }
        finally
        {
            java.util.Locale.setDefault(previous);
        }
    }

    @Test
    public void testMatchesKindTokenClassifiesEveryFormItemKind()
    {
        EObject form = newForm();
        EObject field = addNamedItem(form, "FormField", "MkField"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject button = addNamedItem(form, "Button", "MkButton"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject group = addNamedItem(form, "FormGroup", "MkGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject decoration = addNamedItem(form, "Decoration", "MkDecoration"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject table = addNamedItem(form, "Table", "MkTable"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject bar = FormElementWriter.findFormItem(form, "FormCommandBar"); //$NON-NLS-1$

        assertTrue(FormElementWriter.matchesKindToken(field, "Field")); //$NON-NLS-1$
        assertTrue(FormElementWriter.matchesKindToken(button, RU_BUTTON));
        assertTrue(FormElementWriter.matchesKindToken(group, "Group")); //$NON-NLS-1$
        assertTrue(FormElementWriter.matchesKindToken(decoration, RU_DECORATION));
        assertTrue(FormElementWriter.matchesKindToken(table, "Table")); //$NON-NLS-1$
        assertFalse(FormElementWriter.matchesKindToken(field, "Button")); //$NON-NLS-1$
        assertFalse(FormElementWriter.matchesKindToken(table, RU_GROUP));
        // An unrecognized token is the kind of nothing, and a null element matches nothing.
        assertFalse(FormElementWriter.matchesKindToken(field, "Fielld")); //$NON-NLS-1$
        assertFalse(FormElementWriter.matchesKindToken(null, "Field")); //$NON-NLS-1$
        // An AutoCommandBar has no token of its OWN but IS a Group, so Group - and only Group - fits.
        assertTrue(FormElementWriter.matchesKindToken(bar, "Group")); //$NON-NLS-1$
        assertFalse(FormElementWriter.matchesKindToken(bar, "Field")); //$NON-NLS-1$
        assertFalse(FormElementWriter.matchesKindToken(bar, "Grroup")); //$NON-NLS-1$
    }

    @Test
    public void testCreateFieldDesignerDefaults()
    {
        EObject form = newForm();
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceField", null, "Price", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        EObject field = FormElementWriter.findFormItem(form, "PriceField"); //$NON-NLS-1$
        assertNotNull(field);
        // The designer's new-field defaults (false in the model -> visible divergence when missing).
        assertEquals(Boolean.TRUE, field.eGet(feature(field, "enabled"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, field.eGet(feature(field, "showInHeader"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, field.eGet(feature(field, "showInFooter"))); //$NON-NLS-1$
        assertEquals("Enter", literalOf(field, "editMode")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Left", literalOf(field, "headerHorizontalAlign")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject extInfo = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
        assertNotNull(extInfo);
        assertEquals("InputFieldExtInfo", extInfo.eClass().getName()); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, extInfo.eGet(feature(extInfo, "wrap"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, extInfo.eGet(feature(extInfo, "textEdit"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, extInfo.eGet(feature(extInfo, "chooseType"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, extInfo.eGet(feature(extInfo, "typeDomainEnabled"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, extInfo.eGet(feature(extInfo, "autoMaxWidth"))); //$NON-NLS-1$
        // The designer auto-children: a context menu + an extended tooltip with allocated ids.
        EObject menu = (EObject)field.eGet(feature(field, "contextMenu")); //$NON-NLS-1$
        assertNotNull(menu);
        assertEquals("PriceFieldContextMenu", menu.eGet(feature(menu, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, menu.eGet(feature(menu, "autoFill"))); //$NON-NLS-1$
        assertTrue(((Integer)menu.eGet(feature(menu, "id"))).intValue() > 0); //$NON-NLS-1$
        EObject tooltip = (EObject)field.eGet(feature(field, "extendedTooltip")); //$NON-NLS-1$
        assertNotNull(tooltip);
        assertEquals("PriceFieldExtendedTooltip", tooltip.eGet(feature(tooltip, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Label", literalOf(tooltip, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject tooltipExtInfo = (EObject)tooltip.eGet(feature(tooltip, "extInfo")); //$NON-NLS-1$
        assertNotNull(tooltipExtInfo);
        assertEquals("Left", literalOf(tooltipExtInfo, "horizontalAlign")); //$NON-NLS-1$ //$NON-NLS-2$
        // The auto-children ids are distinct from the field's and from each other.
        assertTrue(!menu.eGet(feature(menu, "id")).equals(tooltip.eGet(feature(tooltip, "id")))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateFieldBindsToMainObjectSubAttribute()
    {
        // Issue #208 round 2 (Part 2): a Field may bind to a sub-attribute of the form's MAIN object
        // attribute via a dotted dataPath (e.g. 'Object.Number'). The head segment names the main
        // attribute (main=true), the tail is the object's sub-attribute. The build must succeed and
        // produce a 2-segment DataPath (Object / Number).
        EObject form = newForm();
        EObject objectAttr = newObject(MODEL.formAttribute);
        objectAttr.eSet(feature(objectAttr, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        objectAttr.eSet(feature(objectAttr, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "attributes", objectAttr); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "NumberField", null, //$NON-NLS-1$
            "Object.Number", null, null, false, null)); //$NON-NLS-1$
        EObject field = FormElementWriter.findFormItem(form, "NumberField"); //$NON-NLS-1$
        assertNotNull(field);
        // The dotted path resolved to a 2-segment DataPath (the validator walks Object -> Number),
        // byte-identical to the designer's bound object field.
        EObject dataPath = (EObject)field.eGet(feature(field, "dataPath")); //$NON-NLS-1$
        assertNotNull("the field must carry a contained DataPath", dataPath); //$NON-NLS-1$
        assertEquals("Object.Number must split into 2 segments", //$NON-NLS-1$
            Arrays.asList("Object", "Number"), //$NON-NLS-1$ //$NON-NLS-2$
            dataPath.eGet(feature(dataPath, "segments"))); //$NON-NLS-1$
        // The field still carries the designer InputField defaults (same path as a plain field).
        assertEquals("InputField", literalOf(field, "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateFieldRejectsDottedPathOnNonMainNonListAttribute()
    {
        // A dotted dataPath whose head attribute is neither the main object attribute nor a dynamic
        // list is still rejected (the only two valid dotted heads). The error names the head and the
        // two legitimate uses so the caller can self-correct.
        EObject form = newForm();
        EObject plainAttr = newObject(MODEL.formAttribute);
        plainAttr.eSet(feature(plainAttr, "name"), "Plain"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", plainAttr); //$NON-NLS-1$

        String err = FormElementWriter.createMember(form, Kind.FIELD, "PlainSubField", null, //$NON-NLS-1$
            "Plain.Sub", null, null, false, null); //$NON-NLS-1$
        assertNotNull("a dotted path on a plain attribute must be rejected", err); //$NON-NLS-1$
        assertTrue("the error must name the offending head attribute", err.contains("Plain")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the error must mention the main object attribute as a valid dotted head", //$NON-NLS-1$
            err.contains("main object attribute")); //$NON-NLS-1$
        // Nothing was created.
        assertNull(FormElementWriter.findFormItem(form, "PlainSubField")); //$NON-NLS-1$
    }

    @Test
    public void testNormalizeFormItemIdsRepairsAutoChildrenAndRootBar()
    {
        EObject form = newForm();
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        bar.eSet(feature(bar, "id"), Integer.valueOf(0)); //$NON-NLS-1$

        for (int i = 0; i < 7; i++)
        {
            String attrName = "Attr" + i; //$NON-NLS-1$
            EObject attribute = newObject(MODEL.formAttribute);
            attribute.eSet(feature(attribute, "name"), attrName); //$NON-NLS-1$
            addTo(form, "attributes", attribute); //$NON-NLS-1$

            String fieldName = "Field" + i; //$NON-NLS-1$
            assertNull(FormElementWriter.createMember(form, Kind.FIELD, fieldName, null, attrName,
                null, null, false, null));
            EObject field = FormElementWriter.findFormItem(form, fieldName);
            EObject menu = (EObject)field.eGet(feature(field, "contextMenu")); //$NON-NLS-1$
            EObject tooltip = (EObject)field.eGet(feature(field, "extendedTooltip")); //$NON-NLS-1$
            menu.eSet(feature(menu, "id"), Integer.valueOf(0)); //$NON-NLS-1$
            tooltip.eSet(feature(tooltip, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        }

        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "PrintButton", //$NON-NLS-1$
            "AutoCommandBar", "Print", null, null, false, null)); //$NON-NLS-1$ //$NON-NLS-2$
        EObject button = FormElementWriter.findFormItem(form, "PrintButton"); //$NON-NLS-1$
        EObject buttonTooltip = (EObject)button.eGet(feature(button, "extendedTooltip")); //$NON-NLS-1$
        buttonTooltip.eSet(feature(buttonTooltip, "id"), Integer.valueOf(0)); //$NON-NLS-1$

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals(Integer.valueOf(-1), bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
        assertUniqueNonZeroFormItemIds(form);
    }

    @Test
    public void testCreateAttributeWritesViewAndEditDefaults()
    {
        // Issue #382: an attribute written without view/edit makes the whole configuration
        // unloadable - the platform's XDTO reader rejects the generated Form.xml. Every GUI-created
        // attribute carries <view><common>true</common></view> and the same for <edit>.
        EObject form = newForm();

        assertNull(FormElementWriter.createMember(form, Kind.ATTRIBUTE, "Flag", null, null, //$NON-NLS-1$
            null, null, false, null));

        EObject attribute = FormElementWriter.findFormAttribute(form, "Flag"); //$NON-NLS-1$
        assertNotNull(attribute);
        assertAdjustableBooleanIsCommon(attribute, "view"); //$NON-NLS-1$
        assertAdjustableBooleanIsCommon(attribute, "edit"); //$NON-NLS-1$
    }

    @Test
    public void testCreateColumnWritesViewAndEditDefaults()
    {
        // view/edit are declared on AbstractFormAttribute, so a COLUMN needs them exactly as much as
        // an attribute does - the same one helper serves both (issue #382).
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows"); //$NON-NLS-1$
        assertNotNull(rows);

        assertNull(FormElementWriter.createMember(form, Kind.COLUMN, "Price", "Rows", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));

        EObject column = findColumn(rows, "Price"); //$NON-NLS-1$
        assertNotNull("the column must exist", column); //$NON-NLS-1$
        assertAdjustableBooleanIsCommon(column, "view"); //$NON-NLS-1$
        assertAdjustableBooleanIsCommon(column, "edit"); //$NON-NLS-1$
    }

    @Test
    public void testSettingAnAdjustableBooleanKeepsItsForOverrides()
    {
        // modify_metadata turns the flag off by rewriting `common` on the EXISTING object. Replacing
        // the object instead would silently discard the sibling `for` list - the per-role overrides
        // the designer stores next to it - turning a flag edit into a quiet loss of data (issue #382).
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.ATTRIBUTE, "Flag", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject attribute = FormElementWriter.findFormAttribute(form, "Flag"); //$NON-NLS-1$
        EObject adjustable = (EObject)attribute.eGet(feature(attribute, "view")); //$NON-NLS-1$
        assertNotNull(adjustable);
        @SuppressWarnings("unchecked")
        List<EObject> overrides = (List<EObject>)adjustable.eGet(feature(adjustable, "for")); //$NON-NLS-1$
        overrides.add(MdClassFactory.eINSTANCE.createForRoleType());
        assertEquals(1, overrides.size());

        assertTrue(FormElementWriter.setAdjustableBooleanFeature(attribute, "view", false)); //$NON-NLS-1$

        EObject after = (EObject)attribute.eGet(feature(attribute, "view")); //$NON-NLS-1$
        assertSame("the contained object must be REUSED, not replaced", adjustable, after); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, after.eGet(feature(after, "common"))); //$NON-NLS-1$
        assertEquals("the per-role overrides must survive the flag edit", 1, //$NON-NLS-1$
            ((List<?>)after.eGet(feature(after, "for"))).size()); //$NON-NLS-1$
    }

    /** Asserts that {@code owner}'s {@code featureName} holds an AdjustableBoolean with common=true. */
    private static void assertAdjustableBooleanIsCommon(EObject owner, String featureName)
    {
        Object value = owner.eGet(feature(owner, featureName));
        assertTrue(featureName + " must be an AdjustableBoolean object, was: " + value, //$NON-NLS-1$
            value instanceof EObject);
        EObject adjustable = (EObject)value;
        assertEquals(featureName + ".common must be true", Boolean.TRUE, //$NON-NLS-1$
            adjustable.eGet(feature(adjustable, "common"))); //$NON-NLS-1$
    }

    /** The named column of a collection attribute, or {@code null}. */
    private static EObject findColumn(EObject attribute, String name)
    {
        for (Object column : (List<?>)attribute.eGet(feature(attribute, "columns"))) //$NON-NLS-1$
        {
            EObject c = (EObject)column;
            if (name.equals(c.eGet(feature(c, "name")))) //$NON-NLS-1$
            {
                return c;
            }
        }
        return null;
    }

    @Test
    public void testCreateAttributeAssignsUniqueIdsInAttributeNamespace()
    {
        EObject form = newForm();

        assertNull(FormElementWriter.createMember(form, Kind.ATTRIBUTE, "Customer", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.ATTRIBUTE, "Total", null, null, //$NON-NLS-1$
            null, null, false, null));

        EObject customer = FormElementWriter.findFormAttribute(form, "Customer"); //$NON-NLS-1$
        EObject total = FormElementWriter.findFormAttribute(form, "Total"); //$NON-NLS-1$
        assertNotNull(customer);
        assertNotNull(total);
        assertEquals(Integer.valueOf(1), customer.eGet(feature(customer, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(2), total.eGet(feature(total, "id"))); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Main", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject group = FormElementWriter.findFormItem(form, "Main"); //$NON-NLS-1$
        assertNotNull(group);
        assertEquals("attribute ids must not advance the form-item namespace", Integer.valueOf(1), //$NON-NLS-1$
            group.eGet(feature(group, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testNormalizeFormAttributeIdsRepairsDuplicatesWithoutChangingItemIds()
    {
        EObject form = newForm();
        EObject first = newObject(MODEL.formAttribute);
        first.eSet(feature(first, "name"), "First"); //$NON-NLS-1$ //$NON-NLS-2$
        first.eSet(feature(first, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "attributes", first); //$NON-NLS-1$
        EObject second = newObject(MODEL.formAttribute);
        second.eSet(feature(second, "name"), "Second"); //$NON-NLS-1$ //$NON-NLS-2$
        second.eSet(feature(second, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "attributes", second); //$NON-NLS-1$

        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Main"); //$NON-NLS-1$ //$NON-NLS-2$
        group.eSet(feature(group, "id"), Integer.valueOf(9)); //$NON-NLS-1$
        addTo(form, "items", group); //$NON-NLS-1$

        FormElementWriter.normalizeFormAttributeIds(form);

        Set<Integer> ids = new HashSet<>();
        assertTrue(((Integer)first.eGet(feature(first, "id"))).intValue() > 0); //$NON-NLS-1$
        assertTrue(ids.add((Integer)first.eGet(feature(first, "id")))); //$NON-NLS-1$
        assertTrue(((Integer)second.eGet(feature(second, "id"))).intValue() > 0); //$NON-NLS-1$
        assertTrue(ids.add((Integer)second.eGet(feature(second, "id")))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(9), group.eGet(feature(group, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testAdditionalColumnIdsMayRepeatBetweenGroups()
    {
        EObject form = newForm();
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        attribute.eSet(feature(attribute, "id"), Integer.valueOf(10)); //$NON-NLS-1$
        addTo(form, "attributes", attribute); //$NON-NLS-1$

        List<EObject> columns = new ArrayList<>();
        for (int groupNumber = 1; groupNumber <= 2; groupNumber++)
        {
            EObject group = newObject(modelClass("FormAttributeAdditionalColumns")); //$NON-NLS-1$
            addTo(attribute, "additionalColumns", group); //$NON-NLS-1$
            for (int id = 1; id <= 3; id++)
            {
                EObject column = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
                column.eSet(feature(column, "name"), //$NON-NLS-1$
                    "Group" + groupNumber + "Column" + id); //$NON-NLS-1$ //$NON-NLS-2$
                column.eSet(feature(column, "id"), Integer.valueOf(id)); //$NON-NLS-1$
                addTo(group, "columns", column); //$NON-NLS-1$
                columns.add(column);
            }
        }

        FormElementWriter.normalizeFormAttributeIds(form);

        for (int index = 0; index < columns.size(); index++)
        {
            assertEquals("each additional-columns group has its own id scope", //$NON-NLS-1$
                Integer.valueOf(index % 3 + 1),
                columns.get(index).eGet(feature(columns.get(index), "id"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testAttributeColumnIdsMayEqualFormAttributeIds()
    {
        EObject form = newForm();
        List<EObject> attributes = new ArrayList<>();
        List<EObject> columns = new ArrayList<>();
        for (int id = 1; id <= 3; id++)
        {
            EObject attribute = newObject(MODEL.formAttribute);
            attribute.eSet(feature(attribute, "name"), "Attribute" + id); //$NON-NLS-1$ //$NON-NLS-2$
            attribute.eSet(feature(attribute, "id"), Integer.valueOf(id)); //$NON-NLS-1$
            addTo(form, "attributes", attribute); //$NON-NLS-1$
            attributes.add(attribute);
        }
        for (int id = 1; id <= 3; id++)
        {
            EObject column = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
            column.eSet(feature(column, "name"), "Column" + id); //$NON-NLS-1$ //$NON-NLS-2$
            column.eSet(feature(column, "id"), Integer.valueOf(id)); //$NON-NLS-1$
            addTo(attributes.get(0), "columns", column); //$NON-NLS-1$
            columns.add(column);
        }

        FormElementWriter.normalizeFormAttributeIds(form);

        for (int index = 0; index < 3; index++)
        {
            Integer expected = Integer.valueOf(index + 1);
            assertEquals(expected, attributes.get(index).eGet(feature(attributes.get(index), "id"))); //$NON-NLS-1$
            assertEquals(expected, columns.get(index).eGet(feature(columns.get(index), "id"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testNormalizeFormAttributeIdsRepairsDuplicatesInsideEachList()
    {
        EObject form = newForm();
        EObject firstAttribute = newObject(MODEL.formAttribute);
        firstAttribute.eSet(feature(firstAttribute, "name"), "First"); //$NON-NLS-1$ //$NON-NLS-2$
        firstAttribute.eSet(feature(firstAttribute, "id"), Integer.valueOf(1)); //$NON-NLS-1$
        addTo(form, "attributes", firstAttribute); //$NON-NLS-1$
        EObject duplicateAttribute = newObject(MODEL.formAttribute);
        duplicateAttribute.eSet(feature(duplicateAttribute, "name"), "Duplicate"); //$NON-NLS-1$ //$NON-NLS-2$
        duplicateAttribute.eSet(feature(duplicateAttribute, "id"), Integer.valueOf(1)); //$NON-NLS-1$
        addTo(form, "attributes", duplicateAttribute); //$NON-NLS-1$

        EObject firstColumn = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
        firstColumn.eSet(feature(firstColumn, "name"), "FirstColumn"); //$NON-NLS-1$ //$NON-NLS-2$
        firstColumn.eSet(feature(firstColumn, "id"), Integer.valueOf(2)); //$NON-NLS-1$
        addTo(firstAttribute, "columns", firstColumn); //$NON-NLS-1$
        EObject duplicateColumn = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
        duplicateColumn.eSet(feature(duplicateColumn, "name"), "DuplicateColumn"); //$NON-NLS-1$ //$NON-NLS-2$
        duplicateColumn.eSet(feature(duplicateColumn, "id"), Integer.valueOf(2)); //$NON-NLS-1$
        addTo(firstAttribute, "columns", duplicateColumn); //$NON-NLS-1$

        EObject group = newObject(modelClass("FormAttributeAdditionalColumns")); //$NON-NLS-1$
        addTo(firstAttribute, "additionalColumns", group); //$NON-NLS-1$
        EObject firstAdditionalColumn = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
        firstAdditionalColumn.eSet(feature(firstAdditionalColumn, "name"), //$NON-NLS-1$
            "FirstAdditional"); //$NON-NLS-1$
        firstAdditionalColumn.eSet(feature(firstAdditionalColumn, "id"), Integer.valueOf(3)); //$NON-NLS-1$
        addTo(group, "columns", firstAdditionalColumn); //$NON-NLS-1$
        EObject duplicateAdditionalColumn = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
        duplicateAdditionalColumn.eSet(feature(duplicateAdditionalColumn, "name"), //$NON-NLS-1$
            "DuplicateAdditional"); //$NON-NLS-1$
        duplicateAdditionalColumn.eSet(feature(duplicateAdditionalColumn, "id"), Integer.valueOf(3)); //$NON-NLS-1$
        addTo(group, "columns", duplicateAdditionalColumn); //$NON-NLS-1$

        FormElementWriter.normalizeFormAttributeIds(form);

        assertEquals(Integer.valueOf(1), firstAttribute.eGet(feature(firstAttribute, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(4), duplicateAttribute.eGet(feature(duplicateAttribute, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(2), firstColumn.eGet(feature(firstColumn, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(5), duplicateColumn.eGet(feature(duplicateColumn, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(3),
            firstAdditionalColumn.eGet(feature(firstAdditionalColumn, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(6),
            duplicateAdditionalColumn.eGet(feature(duplicateAdditionalColumn, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateCommandAssignsUniqueIdsInCommandNamespace()
    {
        EObject form = newForm();

        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Run", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Stop", null, null, //$NON-NLS-1$
            null, null, false, null));

        EObject run = FormElementWriter.findFormCommand(form, "Run"); //$NON-NLS-1$
        EObject stop = FormElementWriter.findFormCommand(form, "Stop"); //$NON-NLS-1$
        assertNotNull(run);
        assertNotNull(stop);
        assertEquals(Integer.valueOf(1), run.eGet(feature(run, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(2), stop.eGet(feature(stop, "id"))); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.ATTRIBUTE, "Customer", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Main", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject customer = FormElementWriter.findFormAttribute(form, "Customer"); //$NON-NLS-1$
        EObject group = FormElementWriter.findFormItem(form, "Main"); //$NON-NLS-1$
        assertNotNull(customer);
        assertNotNull(group);
        assertEquals("command ids must not advance the form-attribute namespace", Integer.valueOf(1), //$NON-NLS-1$
            customer.eGet(feature(customer, "id"))); //$NON-NLS-1$
        assertEquals("command ids must not advance the form-item namespace", Integer.valueOf(1), //$NON-NLS-1$
            group.eGet(feature(group, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testNormalizeFormCommandIdsRepairsDuplicatesWithoutChangingOtherIds()
    {
        EObject form = newForm();
        EObject first = newObject(MODEL.formCommand);
        first.eSet(feature(first, "name"), "First"); //$NON-NLS-1$ //$NON-NLS-2$
        first.eSet(feature(first, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "formCommands", first); //$NON-NLS-1$
        EObject second = newObject(MODEL.formCommand);
        second.eSet(feature(second, "name"), "Second"); //$NON-NLS-1$ //$NON-NLS-2$
        second.eSet(feature(second, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "formCommands", second); //$NON-NLS-1$

        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "Customer"); //$NON-NLS-1$ //$NON-NLS-2$
        attribute.eSet(feature(attribute, "id"), Integer.valueOf(7)); //$NON-NLS-1$
        addTo(form, "attributes", attribute); //$NON-NLS-1$

        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Main"); //$NON-NLS-1$ //$NON-NLS-2$
        group.eSet(feature(group, "id"), Integer.valueOf(9)); //$NON-NLS-1$
        addTo(form, "items", group); //$NON-NLS-1$

        FormElementWriter.normalizeFormCommandIds(form);

        Set<Integer> ids = new HashSet<>();
        assertTrue(((Integer)first.eGet(feature(first, "id"))).intValue() > 0); //$NON-NLS-1$
        assertTrue(ids.add((Integer)first.eGet(feature(first, "id")))); //$NON-NLS-1$
        assertTrue(((Integer)second.eGet(feature(second, "id"))).intValue() > 0); //$NON-NLS-1$
        assertTrue(ids.add((Integer)second.eGet(feature(second, "id")))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(7), attribute.eGet(feature(attribute, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(9), group.eGet(feature(group, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testAdoptedAttributeColumnsKeepIdsSharedWithBaseAttributes()
    {
        EObject form = newForm();
        form.eSet(feature(form, "baseForm"), newForm()); //$NON-NLS-1$
        form.eSet(feature(form, "adopted"), Boolean.TRUE); //$NON-NLS-1$

        List<EObject> baseAttributes = new ArrayList<>();
        for (int id = 1; id <= 3; id++)
        {
            EObject attribute = newObject(MODEL.formAttribute);
            attribute.eSet(feature(attribute, "name"), "Base" + id); //$NON-NLS-1$ //$NON-NLS-2$
            attribute.eSet(feature(attribute, "id"), Integer.valueOf(id)); //$NON-NLS-1$
            attribute.eSet(feature(attribute, "adopted"), Boolean.FALSE); //$NON-NLS-1$
            addTo(form, "attributes", attribute); //$NON-NLS-1$
            baseAttributes.add(attribute);
        }

        EObject adoptedMain = newObject(MODEL.formAttribute);
        adoptedMain.eSet(feature(adoptedMain, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        adoptedMain.eSet(feature(adoptedMain, "id"), Integer.valueOf(10)); //$NON-NLS-1$
        adoptedMain.eSet(feature(adoptedMain, "adopted"), Boolean.TRUE); //$NON-NLS-1$
        adoptedMain.eSet(feature(adoptedMain, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "attributes", adoptedMain); //$NON-NLS-1$

        List<EObject> adoptedColumns = new ArrayList<>();
        for (int id = 1; id <= 3; id++)
        {
            EObject column = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
            column.eSet(feature(column, "name"), "Column" + id); //$NON-NLS-1$ //$NON-NLS-2$
            column.eSet(feature(column, "id"), Integer.valueOf(id)); //$NON-NLS-1$
            addTo(adoptedMain, "columns", column); //$NON-NLS-1$
            adoptedColumns.add(column);
        }

        FormElementWriter.normalizeFormAttributeIds(form);

        for (int index = 0; index < 3; index++)
        {
            Integer expected = Integer.valueOf(index + 1);
            assertEquals(expected, baseAttributes.get(index).eGet(feature(baseAttributes.get(index), "id"))); //$NON-NLS-1$
            assertEquals(expected, adoptedColumns.get(index).eGet(feature(adoptedColumns.get(index), "id"))); //$NON-NLS-1$
        }
    }

    @Test
    public void testOwnAttributeDuplicateIsRepairedAroundAdoptedIds()
    {
        EObject form = newForm();
        form.eSet(feature(form, "baseForm"), newForm()); //$NON-NLS-1$
        form.eSet(feature(form, "adopted"), Boolean.TRUE); //$NON-NLS-1$

        EObject baseAttribute = newObject(MODEL.formAttribute);
        baseAttribute.eSet(feature(baseAttribute, "name"), "Base"); //$NON-NLS-1$ //$NON-NLS-2$
        baseAttribute.eSet(feature(baseAttribute, "id"), Integer.valueOf(1)); //$NON-NLS-1$
        baseAttribute.eSet(feature(baseAttribute, "adopted"), Boolean.FALSE); //$NON-NLS-1$
        addTo(form, "attributes", baseAttribute); //$NON-NLS-1$

        EObject adoptedAttribute = newObject(MODEL.formAttribute);
        adoptedAttribute.eSet(feature(adoptedAttribute, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        adoptedAttribute.eSet(feature(adoptedAttribute, "id"), Integer.valueOf(10)); //$NON-NLS-1$
        adoptedAttribute.eSet(feature(adoptedAttribute, "adopted"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "attributes", adoptedAttribute); //$NON-NLS-1$
        for (int id = 2; id <= 3; id++)
        {
            EObject column = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
            column.eSet(feature(column, "name"), "Column" + id); //$NON-NLS-1$ //$NON-NLS-2$
            column.eSet(feature(column, "id"), Integer.valueOf(id)); //$NON-NLS-1$
            addTo(adoptedAttribute, "columns", column); //$NON-NLS-1$
        }

        EObject ownAttribute = newObject(MODEL.formAttribute);
        ownAttribute.eSet(feature(ownAttribute, "name"), "Own"); //$NON-NLS-1$ //$NON-NLS-2$
        ownAttribute.eSet(feature(ownAttribute, "id"), Integer.valueOf(1)); //$NON-NLS-1$
        addTo(form, "attributes", ownAttribute); //$NON-NLS-1$

        FormElementWriter.normalizeFormAttributeIds(form);

        int repairedId = ((Integer)ownAttribute.eGet(feature(ownAttribute, "id"))).intValue(); //$NON-NLS-1$
        assertTrue(repairedId > 0);
        assertTrue("an own id must avoid every base/adopted id", repairedId != 1 && repairedId != 2 //$NON-NLS-1$
            && repairedId != 3);
        assertEquals(Integer.valueOf(1), baseAttribute.eGet(feature(baseAttribute, "id"))); //$NON-NLS-1$
    }

    /**
     * The order control for the pair above: the OWN attribute is declared BEFORE the adopted one it
     * collides with. Without the up-front reservation of adopted ids the own attribute would claim
     * id 1 on first visit and keep it - the collision the pass exists to remove would survive, and
     * the adopted twin can never be moved out of the way because it must keep the base form's id.
     */
    @Test
    public void testOwnAttributeAvoidsAnAdoptedIdDeclaredAfterIt()
    {
        EObject form = newForm();
        form.eSet(feature(form, "baseForm"), newForm()); //$NON-NLS-1$
        form.eSet(feature(form, "adopted"), Boolean.TRUE); //$NON-NLS-1$

        EObject ownAttribute = newObject(MODEL.formAttribute);
        ownAttribute.eSet(feature(ownAttribute, "name"), "Own"); //$NON-NLS-1$ //$NON-NLS-2$
        ownAttribute.eSet(feature(ownAttribute, "id"), Integer.valueOf(1)); //$NON-NLS-1$
        addTo(form, "attributes", ownAttribute); //$NON-NLS-1$

        EObject baseAttribute = newObject(MODEL.formAttribute);
        baseAttribute.eSet(feature(baseAttribute, "name"), "Base"); //$NON-NLS-1$ //$NON-NLS-2$
        baseAttribute.eSet(feature(baseAttribute, "id"), Integer.valueOf(1)); //$NON-NLS-1$
        baseAttribute.eSet(feature(baseAttribute, "adopted"), Boolean.FALSE); //$NON-NLS-1$
        addTo(form, "attributes", baseAttribute); //$NON-NLS-1$

        FormElementWriter.normalizeFormAttributeIds(form);

        assertEquals("an adopted id must survive whatever the visit order", Integer.valueOf(1), //$NON-NLS-1$
            baseAttribute.eGet(feature(baseAttribute, "id"))); //$NON-NLS-1$
        assertTrue("the own attribute must move off the adopted id", //$NON-NLS-1$
            ((Integer)ownAttribute.eGet(feature(ownAttribute, "id"))).intValue() != 1); //$NON-NLS-1$
    }

    @Test
    public void testAdoptedItemsAndCommandsAreNotRenumberedButOwnDuplicatesAre()
    {
        EObject form = newForm();
        form.eSet(feature(form, "baseForm"), newForm()); //$NON-NLS-1$
        form.eSet(feature(form, "adopted"), Boolean.TRUE); //$NON-NLS-1$

        EObject adoptedCommand = newObject(MODEL.formCommand);
        adoptedCommand.eSet(feature(adoptedCommand, "name"), "BaseCommand"); //$NON-NLS-1$ //$NON-NLS-2$
        adoptedCommand.eSet(feature(adoptedCommand, "id"), Integer.valueOf(4)); //$NON-NLS-1$
        adoptedCommand.eSet(feature(adoptedCommand, "adopted"), Boolean.FALSE); //$NON-NLS-1$
        addTo(form, "formCommands", adoptedCommand); //$NON-NLS-1$
        EObject ownCommand = newObject(MODEL.formCommand);
        ownCommand.eSet(feature(ownCommand, "name"), "OwnCommand"); //$NON-NLS-1$ //$NON-NLS-2$
        ownCommand.eSet(feature(ownCommand, "id"), Integer.valueOf(4)); //$NON-NLS-1$
        addTo(form, "formCommands", ownCommand); //$NON-NLS-1$

        EObject adoptedGroup = newObject(MODEL.formGroup);
        adoptedGroup.eSet(feature(adoptedGroup, "name"), "BaseGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        adoptedGroup.eSet(feature(adoptedGroup, "id"), Integer.valueOf(6)); //$NON-NLS-1$
        adoptedGroup.eSet(feature(adoptedGroup, "adopted"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "items", adoptedGroup); //$NON-NLS-1$
        EObject ownGroup = newObject(MODEL.formGroup);
        ownGroup.eSet(feature(ownGroup, "name"), "OwnGroup"); //$NON-NLS-1$ //$NON-NLS-2$
        ownGroup.eSet(feature(ownGroup, "id"), Integer.valueOf(6)); //$NON-NLS-1$
        addTo(form, "items", ownGroup); //$NON-NLS-1$

        FormElementWriter.normalizeFormCommandIds(form);
        FormElementWriter.normalizeFormItemIds(form);

        assertEquals(Integer.valueOf(4), adoptedCommand.eGet(feature(adoptedCommand, "id"))); //$NON-NLS-1$
        assertTrue(((Integer)ownCommand.eGet(feature(ownCommand, "id"))).intValue() != 4); //$NON-NLS-1$
        assertEquals(Integer.valueOf(6), adoptedGroup.eGet(feature(adoptedGroup, "id"))); //$NON-NLS-1$
        assertTrue(((Integer)ownGroup.eGet(feature(ownGroup, "id"))).intValue() != 6); //$NON-NLS-1$
    }

    @Test
    public void testRootAutoCommandBarSentinelDoesNotEmitAnEqualValueNotification()
    {
        EObject form = newForm();
        form.eSet(feature(form, "baseForm"), newForm()); //$NON-NLS-1$
        form.eSet(feature(form, "adopted"), Boolean.TRUE); //$NON-NLS-1$
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        EStructuralFeature idFeature = feature(bar, "id"); //$NON-NLS-1$
        int[] idNotifications = new int[1];
        form.eAdapters().add(new EContentAdapter()
        {
            @Override
            public void notifyChanged(Notification notification)
            {
                super.notifyChanged(notification);
                if (notification.getNotifier() == bar && notification.getFeature() == idFeature)
                {
                    idNotifications[0]++;
                }
            }
        });

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals(Integer.valueOf(-1), bar.eGet(idFeature));
        assertEquals("setting the existing sentinel must be a true no-op", 0, idNotifications[0]); //$NON-NLS-1$
    }

    // ==== the id space: WIDE ceiling, NARROW renumbering targets (issue #373) ====
    //
    // The platform splits these two jobs and so do we. FormIdentifierService.getMaxId scans
    // EcoreUtil.getAllContents(form, true) - the whole live model - to decide which ids are taken,
    // while its validation and repair paths (the form-invalid-item-id diagnostic and the merge-time
    // checkUniqueItemIds) judge and rewrite only what FormItemIterator yields, and that follows
    // persisted children only.

    /**
     * The ceiling must keep counting the layouter's items. They are {@code FormItem}s carrying real
     * ids that are reachable ONLY through a transient containment, and the platform holds those ids
     * reserved - so an id handed out here has to clear them. This is the NEGATIVE control for the
     * narrowing: point {@code maxItemId} at {@link PersistedContents} and the ceiling falls to the
     * table's 3, so the authored group below is handed 4 - an id the layouter's bar range already
     * covers. It deliberately passes on the pre-change code too; its job is to fail if the WIDE half
     * of the split is ever narrowed along with the target pass.
     */
    @Test
    public void testItemIdCeilingCountsLayouterItemsBehindTransientContainments()
    {
        EObject form = newForm();
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "Items"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "id"), Integer.valueOf(3)); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        // The layouter's own command bar for that table - transient, so it never reaches Form.form,
        // yet it holds an allocated id.
        EObject layouterBar = newObject(MODEL.autoCommandBar);
        layouterBar.eSet(feature(layouterBar, "name"), "TableTopCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        layouterBar.eSet(feature(layouterBar, "id"), Integer.valueOf(50)); //$NON-NLS-1$
        table.eSet(feature(table, "topCommandBar"), layouterBar); //$NON-NLS-1$

        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Main"); //$NON-NLS-1$ //$NON-NLS-2$
        group.eSet(feature(group, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "items", group); //$NON-NLS-1$

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals("the ceiling must clear the id the layouter item already holds", //$NON-NLS-1$
            Integer.valueOf(51), group.eGet(feature(group, "id"))); //$NON-NLS-1$
        assertEquals("an authored item with a good id keeps it", Integer.valueOf(3), //$NON-NLS-1$
            table.eGet(feature(table, "id"))); //$NON-NLS-1$
    }

    /**
     * On a form with NO computed content the split must be bit-for-bit what it always was, so the
     * exact numbers are pinned rather than "unique and non-zero". The existing invariant assertions
     * would survive a target pass that visited the same objects in a different ORDER, which would
     * silently move ids between authored elements; these equalities would not.
     *
     * <p>Ceiling = 3 (the highest authored id, the root command bar excluded), then in document
     * order: a zero takes 4, a good unique id is kept, the duplicate 3 takes 5, the last zero
     * takes 6.</p>
     */
    @Test
    public void testAuthoredOnlyFormIsNumberedExactlyAsBefore()
    {
        EObject form = newForm();
        EObject zeroFirst = newObject(MODEL.formGroup);
        zeroFirst.eSet(feature(zeroFirst, "name"), "ZeroFirst"); //$NON-NLS-1$ //$NON-NLS-2$
        zeroFirst.eSet(feature(zeroFirst, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "items", zeroFirst); //$NON-NLS-1$
        EObject good = newObject(MODEL.formGroup);
        good.eSet(feature(good, "name"), "Good"); //$NON-NLS-1$ //$NON-NLS-2$
        good.eSet(feature(good, "id"), Integer.valueOf(3)); //$NON-NLS-1$
        addTo(form, "items", good); //$NON-NLS-1$
        EObject duplicate = newObject(MODEL.formGroup);
        duplicate.eSet(feature(duplicate, "name"), "Duplicate"); //$NON-NLS-1$ //$NON-NLS-2$
        duplicate.eSet(feature(duplicate, "id"), Integer.valueOf(3)); //$NON-NLS-1$
        addTo(form, "items", duplicate); //$NON-NLS-1$
        EObject zeroLast = newObject(MODEL.decoration);
        zeroLast.eSet(feature(zeroLast, "name"), "ZeroLast"); //$NON-NLS-1$ //$NON-NLS-2$
        zeroLast.eSet(feature(zeroLast, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "items", zeroLast); //$NON-NLS-1$

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals(Integer.valueOf(4), zeroFirst.eGet(feature(zeroFirst, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(3), good.eGet(feature(good, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(5), duplicate.eGet(feature(duplicate, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(6), zeroLast.eGet(feature(zeroLast, "id"))); //$NON-NLS-1$
        EObject rootBar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(-1), rootBar.eGet(feature(rootBar, "id"))); //$NON-NLS-1$
    }

    /**
     * The same exact-value parity pin for the attribute and command id spaces. Their existing tests
     * assert only "positive and unique", which a reversed target order would satisfy while quietly
     * swapping ids between authored objects; these equalities would not.
     */
    @Test
    public void testAuthoredAttributesAndCommandsAreNumberedExactlyAsBefore()
    {
        EObject form = newForm();
        EObject attrZero = newObject(MODEL.formAttribute);
        attrZero.eSet(feature(attrZero, "name"), "AttrZero"); //$NON-NLS-1$ //$NON-NLS-2$
        attrZero.eSet(feature(attrZero, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "attributes", attrZero); //$NON-NLS-1$
        EObject attrGood = newObject(MODEL.formAttribute);
        attrGood.eSet(feature(attrGood, "name"), "AttrGood"); //$NON-NLS-1$ //$NON-NLS-2$
        attrGood.eSet(feature(attrGood, "id"), Integer.valueOf(2)); //$NON-NLS-1$
        addTo(form, "attributes", attrGood); //$NON-NLS-1$
        EObject attrDup = newObject(MODEL.formAttribute);
        attrDup.eSet(feature(attrDup, "name"), "AttrDup"); //$NON-NLS-1$ //$NON-NLS-2$
        attrDup.eSet(feature(attrDup, "id"), Integer.valueOf(2)); //$NON-NLS-1$
        addTo(form, "attributes", attrDup); //$NON-NLS-1$

        EObject cmdZero = newObject(MODEL.formCommand);
        cmdZero.eSet(feature(cmdZero, "name"), "CmdZero"); //$NON-NLS-1$ //$NON-NLS-2$
        cmdZero.eSet(feature(cmdZero, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "formCommands", cmdZero); //$NON-NLS-1$
        EObject cmdGood = newObject(MODEL.formCommand);
        cmdGood.eSet(feature(cmdGood, "name"), "CmdGood"); //$NON-NLS-1$ //$NON-NLS-2$
        cmdGood.eSet(feature(cmdGood, "id"), Integer.valueOf(5)); //$NON-NLS-1$
        addTo(form, "formCommands", cmdGood); //$NON-NLS-1$

        FormElementWriter.normalizeFormAttributeIds(form);
        FormElementWriter.normalizeFormCommandIds(form);

        // Ceiling 2, then in document order: the zero takes 3, the good id is kept, the duplicate 4.
        assertEquals(Integer.valueOf(3), attrZero.eGet(feature(attrZero, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(2), attrGood.eGet(feature(attrGood, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(4), attrDup.eGet(feature(attrDup, "id"))); //$NON-NLS-1$
        // Ceiling 5, so the zero takes 6 and the good id is kept.
        assertEquals(Integer.valueOf(6), cmdZero.eGet(feature(cmdZero, "id"))); //$NON-NLS-1$
        assertEquals(Integer.valueOf(5), cmdGood.eGet(feature(cmdGood, "id"))); //$NON-NLS-1$
    }

    /**
     * A layouter item is never a renumbering target. Writing into it would mutate an object that is
     * never serialized, and the platform's own repair iterator does not admit it either.
     */
    @Test
    public void testLayouterItemsAreNeverRenumbered()
    {
        EObject form = newForm();
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "Items"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "id"), Integer.valueOf(5)); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        // id 0 is exactly what the layouter leaves behind (ModelAccessHelper attaches these panels
        // without ever allocating one), so this is the value the old walk would have "repaired".
        EObject panel = newObject(modelClass("SelectedItemsActionsPanel")); //$NON-NLS-1$
        panel.eSet(feature(panel, "name"), "SelectedItemsActionsPanel"); //$NON-NLS-1$ //$NON-NLS-2$
        panel.eSet(feature(panel, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        table.eSet(feature(table, "selectedItemsActionsPanel"), panel); //$NON-NLS-1$

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals("a computed item must keep the id the layouter gave it", Integer.valueOf(0), //$NON-NLS-1$
            panel.eGet(feature(panel, "id"))); //$NON-NLS-1$
        assertEquals("an authored item with a good id keeps it", Integer.valueOf(5), //$NON-NLS-1$
            table.eGet(feature(table, "id"))); //$NON-NLS-1$
    }

    /**
     * The hazard the narrowing removes: when a layouter item and an AUTHORED item hold the same id,
     * the wide walk let visit order pick the loser. Here the layouter bar sits under an earlier
     * sibling, so depth-first reaches it first, claims id 7 for a throw-away object and renumbers the
     * authored group - a change that lands in {@code Form.form} and outlives the layouter entirely.
     */
    @Test
    public void testAuthoredItemKeepsItsIdWhenALayouterItemSharesIt()
    {
        EObject form = newForm();
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "Items"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "id"), Integer.valueOf(3)); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$
        EObject layouterBar = newObject(MODEL.autoCommandBar);
        layouterBar.eSet(feature(layouterBar, "name"), "TableTopCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        layouterBar.eSet(feature(layouterBar, "id"), Integer.valueOf(7)); //$NON-NLS-1$
        table.eSet(feature(table, "topCommandBar"), layouterBar); //$NON-NLS-1$

        // Visited AFTER the table's computed subtree, so this is the one the old walk renumbered.
        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Main"); //$NON-NLS-1$ //$NON-NLS-2$
        group.eSet(feature(group, "id"), Integer.valueOf(7)); //$NON-NLS-1$
        addTo(form, "items", group); //$NON-NLS-1$

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals("an ephemeral item must not renumber authored content", Integer.valueOf(7), //$NON-NLS-1$
            group.eGet(feature(group, "id"))); //$NON-NLS-1$
        assertEquals("and the computed item is left exactly as it was", Integer.valueOf(7), //$NON-NLS-1$
            layouterBar.eGet(feature(layouterBar, "id"))); //$NON-NLS-1$
    }

    /**
     * The form root's own {@code autoCommandBar} is a PERSISTED containment, so narrowing the target
     * pass must not lose it - it still gets the platform sentinel {@code -1}.
     */
    @Test
    public void testRootAutoCommandBarKeepsItsSentinelUnderTheNarrowedPass()
    {
        EObject form = newForm();
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        bar.eSet(feature(bar, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Main"); //$NON-NLS-1$ //$NON-NLS-2$
        group.eSet(feature(group, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "items", group); //$NON-NLS-1$

        FormElementWriter.normalizeFormItemIds(form);

        assertEquals("the root command bar keeps the platform sentinel", Integer.valueOf(-1), //$NON-NLS-1$
            bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
        assertEquals("and an authored item is still numbered from 1", Integer.valueOf(1), //$NON-NLS-1$
            group.eGet(feature(group, "id"))); //$NON-NLS-1$
    }

    /**
     * PARITY, not a numeric difference - and the distinction is deliberate. The shipped metamodel has
     * NO transient containment that reaches an {@code AbstractFormAttribute}, so on a real form this
     * narrowing changes nothing at all; claiming otherwise would be inventing evidence. What this
     * pins is the RULE - which traversal decides the targets - so that a metamodel that later grows
     * such a path does not silently start renumbering computed attributes.
     */
    @Test
    public void testComputedAttributeIsNotARenumberingTarget()
    {
        EObject form = newForm();
        EObject authored = newObject(MODEL.formAttribute);
        authored.eSet(feature(authored, "name"), "Customer"); //$NON-NLS-1$ //$NON-NLS-2$
        authored.eSet(feature(authored, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "attributes", authored); //$NON-NLS-1$
        // TWO computed attributes, because one cannot pin both halves of the split - measured, not
        // assumed. A ghost with a good unique id pins the CEILING (drop it from the maximum and the
        // authored attribute below falls to 1) but says nothing about the target pass, since the
        // repair keeps any id that is positive and unique. A ghost with id 0 pins the TARGET PASS
        // (the wide loop would allocate one for it) but says nothing about the ceiling, since 0
        // raises no maximum.
        EObject computedHigh = newObject(MODEL.formAttribute);
        computedHigh.eSet(feature(computedHigh, "name"), "ComputedHigh"); //$NON-NLS-1$ //$NON-NLS-2$
        computedHigh.eSet(feature(computedHigh, "id"), Integer.valueOf(40)); //$NON-NLS-1$
        addTo(form, "ghostAttributes", computedHigh); //$NON-NLS-1$
        EObject computedZero = newObject(MODEL.formAttribute);
        computedZero.eSet(feature(computedZero, "name"), "ComputedZero"); //$NON-NLS-1$ //$NON-NLS-2$
        computedZero.eSet(feature(computedZero, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "ghostAttributes", computedZero); //$NON-NLS-1$

        FormElementWriter.normalizeFormAttributeIds(form);

        assertEquals("the ceiling must still count the computed attribute", Integer.valueOf(41), //$NON-NLS-1$
            authored.eGet(feature(authored, "id"))); //$NON-NLS-1$
        assertEquals("a computed attribute is never written to", Integer.valueOf(40), //$NON-NLS-1$
            computedHigh.eGet(feature(computedHigh, "id"))); //$NON-NLS-1$
        assertEquals("not even one the repair would consider unnumbered", Integer.valueOf(0), //$NON-NLS-1$
            computedZero.eGet(feature(computedZero, "id"))); //$NON-NLS-1$
    }

    /**
     * PARITY for the command id space, on the same terms as
     * {@link #testComputedAttributeIsNotARenumberingTarget}. On a real form the inferred
     * {@code FormStandardCommand} behind {@code FormStandardCommandSource.commands} is not even a
     * {@code FormCommand} - it extends {@code Command} directly and declares no {@code id} - so it
     * never entered this loop. The fixture supplies a computed command anyway, to pin which
     * traversal chooses the targets.
     */
    @Test
    public void testComputedCommandIsNotARenumberingTarget()
    {
        EObject form = newForm();
        EObject authored = newObject(MODEL.formCommand);
        authored.eSet(feature(authored, "name"), "Run"); //$NON-NLS-1$ //$NON-NLS-2$
        authored.eSet(feature(authored, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "formCommands", authored); //$NON-NLS-1$
        // Two of them, for the reason spelled out in the attribute test: a good unique id pins the
        // ceiling, a zero pins the target pass, and neither pins both.
        EObject computedHigh = newObject(MODEL.formCommand);
        computedHigh.eSet(feature(computedHigh, "name"), "ComputedHigh"); //$NON-NLS-1$ //$NON-NLS-2$
        computedHigh.eSet(feature(computedHigh, "id"), Integer.valueOf(60)); //$NON-NLS-1$
        addTo(form, "ghostCommands", computedHigh); //$NON-NLS-1$
        EObject computedZero = newObject(MODEL.formCommand);
        computedZero.eSet(feature(computedZero, "name"), "ComputedZero"); //$NON-NLS-1$ //$NON-NLS-2$
        computedZero.eSet(feature(computedZero, "id"), Integer.valueOf(0)); //$NON-NLS-1$
        addTo(form, "ghostCommands", computedZero); //$NON-NLS-1$

        FormElementWriter.normalizeFormCommandIds(form);

        assertEquals("the ceiling must still count the computed command", Integer.valueOf(61), //$NON-NLS-1$
            authored.eGet(feature(authored, "id"))); //$NON-NLS-1$
        assertEquals("a computed command is never written to", Integer.valueOf(60), //$NON-NLS-1$
            computedHigh.eGet(feature(computedHigh, "id"))); //$NON-NLS-1$
        assertEquals("not even one the repair would consider unnumbered", Integer.valueOf(0), //$NON-NLS-1$
            computedZero.eGet(feature(computedZero, "id"))); //$NON-NLS-1$
    }

    /**
     * The before/after measurement on a form of known composition. Six authored objects hang off
     * persisted containments (the root command bar, a table, a group and its field, one attribute,
     * one command) and six more are reachable only through transient ones (the table's layouter
     * command bar and the button under it, its two actions panels, a computed attribute and a
     * computed command). The wide walk enumerates all twelve; the target pass enumerates the six
     * that can actually be written back to disk.
     */
    @Test
    public void testPersistedWalkEnumeratesOnlyTheAuthoredHalfOfTheForm()
    {
        EObject form = newForm();
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "Items"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", table); //$NON-NLS-1$
        EObject layouterBar = newObject(MODEL.autoCommandBar);
        layouterBar.eSet(feature(layouterBar, "name"), "TableTopCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "topCommandBar"), layouterBar); //$NON-NLS-1$
        EObject layouterButton = newObject(MODEL.decoration);
        layouterButton.eSet(feature(layouterButton, "name"), "LayouterButton"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(layouterBar, "items", layouterButton); //$NON-NLS-1$
        EObject selected = newObject(modelClass("SelectedItemsActionsPanel")); //$NON-NLS-1$
        selected.eSet(feature(selected, "name"), "Selected"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "selectedItemsActionsPanel"), selected); //$NON-NLS-1$
        EObject rows = newObject(modelClass("RowActionsPanel")); //$NON-NLS-1$
        rows.eSet(feature(rows, "name"), "Rows"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "rowActionsPanel"), rows); //$NON-NLS-1$

        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "Main"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", group); //$NON-NLS-1$
        EObject field = newObject(MODEL.decoration);
        field.eSet(feature(field, "name"), "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(group, "items", field); //$NON-NLS-1$

        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), "Customer"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        EObject command = newObject(MODEL.formCommand);
        command.eSet(feature(command, "name"), "Run"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "formCommands", command); //$NON-NLS-1$
        EObject ghostAttribute = newObject(MODEL.formAttribute);
        ghostAttribute.eSet(feature(ghostAttribute, "name"), "GhostAttribute"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "ghostAttributes", ghostAttribute); //$NON-NLS-1$
        EObject ghostCommand = newObject(MODEL.formCommand);
        ghostCommand.eSet(feature(ghostCommand, "name"), "GhostCommand"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "ghostCommands", ghostCommand); //$NON-NLS-1$

        int wide = 0;
        for (TreeIterator<EObject> it = form.eAllContents(); it.hasNext(); it.next())
        {
            wide++;
        }
        int narrow = 0;
        for (EObject each : PersistedContents.descendants(form))
        {
            if (each != null)
            {
                narrow++;
            }
        }

        assertEquals("the wide walk still sees the whole live form", 12, wide); //$NON-NLS-1$
        assertEquals("the target pass sees only what can be written back", 6, narrow); //$NON-NLS-1$
    }

    @Test
    public void testAutoChildrenRussianSuffixes()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        // russianAutoNames=true -> the suffixes follow the RUSSIAN script variant.
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "Btn", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, true, null));
        EObject button = FormElementWriter.findFormItem(form, "Btn"); //$NON-NLS-1$
        EObject tooltip = (EObject)button.eGet(feature(button, "extendedTooltip")); //$NON-NLS-1$
        assertNotNull(tooltip);
        // RasshirennayaPodskazka (built independently from code points).
        String ruSuffix = fromCp(0x0420, 0x0430, 0x0441, 0x0448, 0x0438, 0x0440, 0x0435, 0x043d,
            0x043d, 0x0430, 0x044f, 0x041f, 0x043e, 0x0434, 0x0441, 0x043a, 0x0430, 0x0437, 0x043a,
            0x0430);
        assertEquals("Btn" + ruSuffix, tooltip.eGet(feature(tooltip, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAutoChildNameCollisionGetsCounter()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        // Occupy the would-be tooltip name with a real item.
        EObject group = newObject(MODEL.formGroup);
        group.eSet(feature(group, "name"), "BtnExtendedTooltip"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", group); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "Btn", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        EObject button = FormElementWriter.findFormItem(form, "Btn"); //$NON-NLS-1$
        EObject tooltip = (EObject)button.eGet(feature(button, "extendedTooltip")); //$NON-NLS-1$
        assertEquals("BtnExtendedTooltip1", tooltip.eGet(feature(tooltip, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testButtonIntoTableIsRejected()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "List"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", table); //$NON-NLS-1$
        String err = FormElementWriter.createMember(form, Kind.BUTTON, "B", "List", "Print", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null, null, false, null);
        assertNotNull("the platform forbids buttons directly in tables", err); //$NON-NLS-1$
        assertTrue(err.contains("List")); //$NON-NLS-1$
        assertTrue(err.contains("AutoCommandBar")); // the error advertises the valid alternative //$NON-NLS-1$
        assertEquals(0, ((List<?>)table.eGet(feature(table, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testDecorationIntoCommandBarIsRejected()
    {
        EObject form = newForm();
        String err = FormElementWriter.createMember(form, Kind.DECORATION, "D", "AutoCommandBar", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, null, false, null);
        assertNotNull("the platform forbids decorations in command bars", err); //$NON-NLS-1$
        assertTrue(err.contains("AutoCommandBar")); //$NON-NLS-1$
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(0, ((List<?>)bar.eGet(feature(bar, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testGroupInCommandBarBecomesPopup()
    {
        // The platform's getDefaultGroupType: a group inside a command bar is a Popup (a submenu),
        // with the matching ext-info - never a UsualGroup.
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Menu", "AutoCommandBar", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, null, false, null));
        EObject group = FormElementWriter.findFormItem(form, "Menu"); //$NON-NLS-1$
        assertNotNull(group);
        assertEquals("Popup", literalOf(group, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject extInfo = (EObject)group.eGet(feature(group, "extInfo")); //$NON-NLS-1$
        assertNotNull(extInfo);
        assertEquals("PopupGroupExtInfo", extInfo.eClass().getName()); //$NON-NLS-1$
        // A group at the form root stays a UsualGroup.
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Main", null, //$NON-NLS-1$
            null, null, null, false, null));
        assertEquals("UsualGroup", //$NON-NLS-1$
            literalOf(FormElementWriter.findFormItem(form, "Main"), "type")); //$NON-NLS-1$ //$NON-NLS-2$
        // And a button INSIDE the popup submenu is a command-bar button.
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "MenuBtn", "Menu", "Print", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            null, null, false, null));
        assertEquals("CommandBarButton", //$NON-NLS-1$
            literalOf(FormElementWriter.findFormItem(form, "MenuBtn"), "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateGroupWithExplicitType()
    {
        EObject form = newForm();
        // The 'type' property is case-insensitive and maps the matching extInfo class.
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Tabs", null, "pages", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        EObject group = FormElementWriter.findFormItem(form, "Tabs"); //$NON-NLS-1$
        assertEquals("Pages", literalOf(group, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("PagesGroupExtInfo", //$NON-NLS-1$
            ((EObject)group.eGet(feature(group, "extInfo"))).eClass().getName()); //$NON-NLS-1$
        // A page nested in the Pages group defaults to Page (container-derived).
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Tab1", "Tabs", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        assertEquals("Page", literalOf(FormElementWriter.findFormItem(form, "Tab1"), "type")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testCreateGroupUnknownTypeListsAllowed()
    {
        EObject form = newForm();
        String err = FormElementWriter.createMember(form, Kind.GROUP, "G", null, "Bogus", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null);
        assertNotNull(err);
        assertTrue(err.contains("Bogus")); //$NON-NLS-1$
        assertTrue(err.contains("Allowed group types:")); //$NON-NLS-1$
        assertTrue(err.contains("Popup")); //$NON-NLS-1$
    }

    @Test
    public void testMoveButtonIntoBarRetypesIt()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "Btn", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        EObject button = FormElementWriter.findFormItem(form, "Btn"); //$NON-NLS-1$
        assertEquals("UsualButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        // Root -> bar: the containment moves and the type re-derives to CommandBarButton.
        assertNull(FormElementWriter.moveItem(form, button, "AutoCommandBar")); //$NON-NLS-1$
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(1, ((List<?>)bar.eGet(feature(bar, "items"))).size()); //$NON-NLS-1$
        assertEquals(0, ((List<?>)form.eGet(feature(form, "items"))).size()); //$NON-NLS-1$
        assertEquals("CommandBarButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        // Bar -> root (blank parent): back to UsualButton.
        assertNull(FormElementWriter.moveItem(form, button, null));
        assertEquals(0, ((List<?>)bar.eGet(feature(bar, "items"))).size()); //$NON-NLS-1$
        assertEquals("UsualButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testMoveRejectsCycleAutoChildAndBadPlacement()
    {
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Outer", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Inner", "Outer", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        EObject outer = FormElementWriter.findFormItem(form, "Outer"); //$NON-NLS-1$
        // A group cannot move into its own contained item.
        String cycle = FormElementWriter.moveItem(form, outer, "Inner"); //$NON-NLS-1$
        assertNotNull(cycle);
        assertTrue(cycle.contains("its own contained item")); //$NON-NLS-1$
        // A designer auto-child (the group's extended tooltip) is not movable.
        EObject tooltip = (EObject)outer.eGet(feature(outer, "extendedTooltip")); //$NON-NLS-1$
        assertNotNull(tooltip);
        String autoChild = FormElementWriter.moveItem(form, tooltip, null);
        assertNotNull(autoChild);
        assertTrue(autoChild.contains("cannot be moved")); //$NON-NLS-1$
        // A decoration cannot move into the command bar (same placement rule as create).
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "Deco", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject deco = FormElementWriter.findFormItem(form, "Deco"); //$NON-NLS-1$
        String placement = FormElementWriter.moveItem(form, deco, "AutoCommandBar"); //$NON-NLS-1$
        assertNotNull(placement);
        assertTrue(placement.contains("cannot hold decorations")); //$NON-NLS-1$
        // A form COMMAND has no visual parent at all.
        EObject command = FormElementWriter.findFormCommand(form, "NoSuch"); //$NON-NLS-1$
        assertNull(command);
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Cmd", null, null, //$NON-NLS-1$
            null, null, false, null));
        String notItem = FormElementWriter.moveItem(form,
            FormElementWriter.findFormCommand(form, "Cmd"), null); //$NON-NLS-1$
        assertNotNull(notItem);
        assertTrue(notItem.contains("Attributes and commands have no visual parent")); //$NON-NLS-1$
    }

    // ---- moveItem destination contract (blank / form-name parent -> the form root; null
    // parent -> reorder in place; named-resolution ambiguity guard) - on the form-like model -------

    @Test
    public void testMoveItemBlankParentMovesToFormRoot()
    {
        // The 'parent' contract: a BLANK targetParent means the FORM ROOT - it must re-parent, not
        // fall into the reorder-in-place branch (which would silently leave the item in its group).
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "G", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "D", "G", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        String dest = FormElementWriter.moveItem(form, "D", "", null, "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(dest, dest.contains("the form root")); //$NON-NLS-1$
        EObject deco = FormElementWriter.findFormItem(form, "D"); //$NON-NLS-1$
        assertSame(form, deco.eContainer());
        EObject group = FormElementWriter.findFormItem(form, "G"); //$NON-NLS-1$
        assertEquals(0, ((List<?>)group.eGet(feature(group, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testMoveItemFormNameParentMovesToFormRoot()
    {
        // The form name (case-insensitive) as targetParent is the other spelling of "the form root".
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "G", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "D", "G", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        String dest = FormElementWriter.moveItem(form, "D", "myform", null, "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(dest, dest.contains("the form root")); //$NON-NLS-1$
        assertSame(form, FormElementWriter.findFormItem(form, "D").eContainer()); //$NON-NLS-1$
    }

    @Test
    public void testMoveItemNullParentReordersInCurrentContainer()
    {
        // null targetParent keeps the current container (reorder in place) - never re-parents.
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "G", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "A", "G", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "B", "G", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        String dest = FormElementWriter.moveItem(form, "A", null, "last", "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(dest, dest.contains("group 'G'")); //$NON-NLS-1$
        EObject group = FormElementWriter.findFormItem(form, "G"); //$NON-NLS-1$
        List<?> items = (List<?>)group.eGet(feature(group, "items")); //$NON-NLS-1$
        assertEquals(2, items.size());
        assertSame(FormElementWriter.findFormItem(form, "B"), items.get(0)); //$NON-NLS-1$
        assertSame(FormElementWriter.findFormItem(form, "A"), items.get(1)); //$NON-NLS-1$
    }

    @Test
    public void testMoveItemNamedGroupParentStillReparents()
    {
        // Regression guard: a real group name still re-parents into that group, at the requested
        // position ('first' -> index 0 in the destination payload).
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "G", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "InG", "G", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.DECORATION, "D", null, null, //$NON-NLS-1$
            null, null, false, null));
        String dest = FormElementWriter.moveItem(form, "D", "G", "first", "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(dest, dest.contains("group 'G'")); //$NON-NLS-1$
        assertTrue(dest, dest.contains("at index 0")); //$NON-NLS-1$
        EObject group = FormElementWriter.findFormItem(form, "G"); //$NON-NLS-1$
        List<?> items = (List<?>)group.eGet(feature(group, "items")); //$NON-NLS-1$
        assertSame(FormElementWriter.findFormItem(form, "D"), items.get(0)); //$NON-NLS-1$
    }

    @Test
    public void testMoveItemAmbiguousNameRejected()
    {
        // The name-resolving overload REJECTS an ambiguous item name instead of silently moving the
        // first match (the EObject-based move never sees the ambiguity - its caller resolved already).
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "G", null, null, //$NON-NLS-1$
            null, null, false, null));
        EObject d1 = newObject(MODEL.decoration);
        d1.eSet(feature(d1, "name"), "Dup"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", d1); //$NON-NLS-1$
        EObject d2 = newObject(MODEL.decoration);
        d2.eSet(feature(d2, "name"), "Dup"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject group = FormElementWriter.findFormItem(form, "G"); //$NON-NLS-1$
        addTo(group, "items", d2); //$NON-NLS-1$
        try
        {
            FormElementWriter.moveItem(form, "Dup", null, "first", "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            fail("an ambiguous item name must be rejected"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            assertNotNull(e.getMessage());
            assertTrue(e.getMessage(), e.getMessage().contains("ambiguous")); //$NON-NLS-1$
        }
    }

    @Test
    public void testMoveItemMissingNameRejected()
    {
        EObject form = newForm();
        try
        {
            FormElementWriter.moveItem(form, "NoSuch", null, null, "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$
            fail("a missing item name must be rejected"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            assertNotNull(e.getMessage());
            assertTrue(e.getMessage(), e.getMessage().contains("not found")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains("get_metadata_details")); //$NON-NLS-1$
        }
    }

    @Test
    public void testMoveItemCycleRejectedViaNameOverload()
    {
        // The cycle guard surfaces through the name overload as a thrown, user-facing error that
        // names BOTH spellings ("itself" / "descendant" for the e2e contract, "its own contained
        // item" for the designer-parity wording).
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Outer", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.GROUP, "Inner", "Outer", null, //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        try
        {
            FormElementWriter.moveItem(form, "Outer", "Inner", null, "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            fail("a containment cycle must be rejected"); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            assertNotNull(e.getMessage());
            assertTrue(e.getMessage(), e.getMessage().contains("itself")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains("descendant")); //$NON-NLS-1$
        }
    }

    @Test
    public void testMoveItemIntoBarByNameRetypesButton()
    {
        // The name overload resolves 'AutoCommandBar' like a create parent and re-derives the
        // button type on the bar boundary - the same designer parity the EObject move has.
        EObject form = newForm();
        assertNull(FormElementWriter.createMember(form, Kind.COMMAND, "Print", null, null, //$NON-NLS-1$
            null, null, false, null));
        assertNull(FormElementWriter.createMember(form, Kind.BUTTON, "Btn", null, "Print", //$NON-NLS-1$ //$NON-NLS-2$
            null, null, false, null));
        String dest = FormElementWriter.moveItem(form, "Btn", "AutoCommandBar", "first", "MyForm"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(dest, dest.contains("at index 0")); //$NON-NLS-1$
        EObject button = FormElementWriter.findFormItem(form, "Btn"); //$NON-NLS-1$
        EObject bar = (EObject)form.eGet(feature(form, "autoCommandBar")); //$NON-NLS-1$
        assertSame(bar, button.eContainer());
        assertEquals("CommandBarButton", literalOf(button, "type")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== whole-form creation (reflective, the REAL EDT packages) =================
    // The form EPackage is resolved from the global EMF package registry by nsURI - the design rule:
    // NO compile-time dependency on com._1c.g5.v8.dt.form.model anywhere in the server bundle (the
    // mdclass metamodel cannot lead there: BasicForm.form is typed by the mdclass-own AbstractForm
    // base). The form model bundle is in the OSGi test runtime transitively, so the registry chain
    // and the reflective whole-form defaults ARE headless-testable here.

    @Test
    public void testContentFormEClassReachableWithoutFormModelImport()
    {
        EClass formEClass = FormElementWriter.contentFormEClass();
        assertNotNull(formEClass);
        // The CONCRETE Form (the reference EType is the AbstractForm base on current EDT).
        assertEquals("Form", formEClass.getName()); //$NON-NLS-1$
        assertFalse(formEClass.isAbstract());
        EPackage formPkg = formEClass.getEPackage();
        assertNotNull(formPkg);
        // The sibling classifiers the whole-form build resolves by name on that package.
        assertTrue(formPkg.getEClassifier("AutoCommandBar") instanceof EClass); //$NON-NLS-1$
        assertTrue(formPkg.getEClassifier("FormCommandInterface") instanceof EClass); //$NON-NLS-1$
        assertTrue(formPkg.getEClassifier("FormCommandInterfaceItems") instanceof EClass); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormDefaultsOnRealFormPackage()
    {
        // No FORM factory (null, like a missing injector) and no version (null = the legacy shape,
        // preserving the writer's previous behavior): the reflective fallback must still build a
        // renderable content form with the designer defaults the typed build used to set.
        EObject content = FormElementWriter.createContentForm(null, null, null, true);
        assertNotNull(content);
        assertEquals("Form", content.eClass().getName()); //$NON-NLS-1$
        // The eight form flags.
        for (String flag : new String[] { "saveWindowSettings", "autoTitle", "autoUrl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "autoFillCheck", "allowFormCustomize", "enabled", "showTitle", "showCloseButton" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertEquals(flag, Boolean.TRUE, content.eGet(feature(content, flag)));
        }
        // The children grouping FormChildrenGroup.VERTICAL.
        assertEquals("Vertical", literalOf(content, "group")); //$NON-NLS-1$ //$NON-NLS-2$
        // The render-critical predefined auto command bar: autoFill, LEFT, the -1 id sentinel and
        // the canonical Russian predefined-command-bar name (russianAutoNames=true;
        // FormaKomandnayaPanel, from code points).
        EObject bar = (EObject)content.eGet(feature(content, "autoCommandBar")); //$NON-NLS-1$
        assertNotNull("the WYSIWYG generator requires the predefined autoCommandBar", bar); //$NON-NLS-1$
        assertEquals("AutoCommandBar", bar.eClass().getName()); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, bar.eGet(feature(bar, "autoFill"))); //$NON-NLS-1$
        assertEquals("Left", literalOf(bar, "horizontalAlign")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Integer.valueOf(-1), bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
        String ruBarName = fromCp(0x0424, 0x043e, 0x0440, 0x043c, 0x0430, 0x041a, 0x043e, 0x043c,
            0x0430, 0x043d, 0x0434, 0x043d, 0x0430, 0x044f, 0x041f, 0x0430, 0x043d, 0x0435, 0x043b,
            0x044c);
        assertEquals(ruBarName, bar.eGet(feature(bar, "name"))); //$NON-NLS-1$
        // The (empty) command interface holding an empty navigation panel and command bar.
        EObject commandInterface = (EObject)content.eGet(feature(content, "commandInterface")); //$NON-NLS-1$
        assertNotNull(commandInterface);
        assertNotNull(commandInterface.eGet(feature(commandInterface, "navigationPanel"))); //$NON-NLS-1$
        assertNotNull(commandInterface.eGet(feature(commandInterface, "commandBar"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormEnglishBarName()
    {
        // russianAutoNames=false (English script variant): the fallback predefined command bar gets
        // the canonical English name, like the designer's default-name provider builds it
        // (getFormDefaultName 'Form' + the COMMAND_BAR item name 'CommandBar').
        EObject content = FormElementWriter.createContentForm(null, null, null, false);
        EObject bar = (EObject)content.eGet(feature(content, "autoCommandBar")); //$NON-NLS-1$
        assertNotNull(bar);
        assertEquals("FormCommandBar", bar.eGet(feature(bar, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testCreateContentFormPre851VersionBranch()
    {
        // version < 8.5.1 (and <= 8.3.22): the designer wizard (FormObjectFactory.newForm) uses the
        // legacy children grouping VERTICAL, the legacy boolean showTitle=true, and does NOT set
        // saveWindowSettings (only versions > 8.3.22 get it).
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_3_20, true);
        assertEquals("Vertical", literalOf(content, "group")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, content.eGet(feature(content, "showTitle"))); //$NON-NLS-1$
        assertEquals("saveWindowSettings is only set for versions > 8.3.22", //$NON-NLS-1$
            Boolean.FALSE, content.eGet(feature(content, "saveWindowSettings"))); //$NON-NLS-1$
        // The version-independent flags stay set.
        assertEquals(Boolean.TRUE, content.eGet(feature(content, "autoTitle"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, content.eGet(feature(content, "showCloseButton"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormModern851VersionBranch()
    {
        // version >= 8.5.1: the wizard uses group=AUTO and showTitle851=AUTO (NOT the legacy boolean
        // showTitle), and saveWindowSettings=true (8.5.1 > 8.3.22). The ShowTitle851 enum's literal
        // string is "auto" while its name is "Auto" - the writer must resolve either.
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_5_1, true);
        assertEquals("Auto", literalOf(content, "group")); //$NON-NLS-1$ //$NON-NLS-2$
        String showTitle851 = literalOf(content, "showTitle851"); //$NON-NLS-1$
        assertNotNull("showTitle851 must be set on the 8.5.1+ branch", showTitle851); //$NON-NLS-1$
        assertTrue("showTitle851 must be Auto but was: " + showTitle851, //$NON-NLS-1$
            "Auto".equalsIgnoreCase(showTitle851)); //$NON-NLS-1$
        assertEquals("the legacy showTitle boolean is not set on the 8.5.1+ branch", //$NON-NLS-1$
            Boolean.FALSE, content.eGet(feature(content, "showTitle"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, content.eGet(feature(content, "saveWindowSettings"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormGenerateContentSeedsMainObjectAttribute()
    {
        // generateContent=true (issue #208): the content form is seeded with the main 'Object'
        // attribute like the designer's object-form wizard - name Object, main=true, savedData=true. The
        // value type (<Type>Object.<Name>) is read from the owner's OWN produced object type, which needs
        // a model-resolved owner; headless (owner == null) it is left unset, so the name/main/savedData
        // flags are the headless must-haves and the value type is proven by the e2e/live byte-diff.
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false,
            true, "Document"); //$NON-NLS-1$
        assertNotNull(content);
        List<?> attributes = (List<?>)content.eGet(feature(content, "attributes")); //$NON-NLS-1$
        assertEquals("generateContent must seed exactly one (main Object) attribute", //$NON-NLS-1$
            1, attributes.size());
        EObject mainAttr = (EObject)attributes.get(0);
        assertEquals("the seeded attribute is named Object", //$NON-NLS-1$
            "Object", mainAttr.eGet(feature(mainAttr, "name"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the seeded Object attribute must be the form's main attribute", //$NON-NLS-1$
            Boolean.TRUE, mainAttr.eGet(feature(mainAttr, "main"))); //$NON-NLS-1$
        assertEquals("the seeded Object attribute must carry savedData", //$NON-NLS-1$
            Boolean.TRUE, mainAttr.eGet(feature(mainAttr, "savedData"))); //$NON-NLS-1$
        // The designer's predefined Object attribute also carries view/edit = common("use"); the seed
        // must match it byte-for-byte (issue #208 review). The real form metamodel types view/edit by
        // AdjustableBoolean - assert each was created with common=true.
        EObject view = (EObject)mainAttr.eGet(feature(mainAttr, "view")); //$NON-NLS-1$
        assertNotNull("the seeded Object attribute must carry a view AdjustableBoolean", view); //$NON-NLS-1$
        assertEquals("the seeded Object attribute's view must be common ('use')", //$NON-NLS-1$
            Boolean.TRUE, view.eGet(feature(view, "common"))); //$NON-NLS-1$
        EObject edit = (EObject)mainAttr.eGet(feature(mainAttr, "edit")); //$NON-NLS-1$
        assertNotNull("the seeded Object attribute must carry an edit AdjustableBoolean", edit); //$NON-NLS-1$
        assertEquals("the seeded Object attribute's edit must be common ('use')", //$NON-NLS-1$
            Boolean.TRUE, edit.eGet(feature(edit, "common"))); //$NON-NLS-1$
        // The attribute gets a positive id in the form-attribute id space (survives normalize).
        assertTrue("the seeded attribute must get a positive form-attribute id", //$NON-NLS-1$
            ((Integer)mainAttr.eGet(feature(mainAttr, "id"))).intValue() > 0); //$NON-NLS-1$
        // The render-critical command bar still carries the -1 sentinel (issue #189 untouched).
        EObject bar = (EObject)content.eGet(feature(content, "autoCommandBar")); //$NON-NLS-1$
        assertEquals(Integer.valueOf(-1), bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormGenerateContentSkippedForNonObjectOwner()
    {
        // generateContent must NOT seed an Object attribute for a record-based owner (registers) or any
        // non-object-form type: those forms' main data source is not a <Type>Object value type, so a
        // seeded 'Object' attribute would be semantically wrong (issue #208 review). Even with
        // generateContent=true the form stays EMPTY for an InformationRegister / Constant owner.
        EObject registerForm = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false,
            true, "InformationRegister"); //$NON-NLS-1$
        assertEquals("a register owner must not get a seeded Object attribute", 0, //$NON-NLS-1$
            ((List<?>)registerForm.eGet(feature(registerForm, "attributes"))).size()); //$NON-NLS-1$
        EObject constantForm = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false,
            true, "Constant"); //$NON-NLS-1$
        assertEquals("a constant owner must not get a seeded Object attribute", 0, //$NON-NLS-1$
            ((List<?>)constantForm.eGet(feature(constantForm, "attributes"))).size()); //$NON-NLS-1$
        // An unknown / null owner type is likewise not seeded (defensive).
        EObject unknownForm = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false,
            true, null);
        assertEquals("an unknown owner type must not get a seeded Object attribute", 0, //$NON-NLS-1$
            ((List<?>)unknownForm.eGet(feature(unknownForm, "attributes"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormGenerateContentRussianAttributeName()
    {
        // In a Russian script variant the main attribute Name is the localized 'Объект' (== Object),
        // built independently from code points (not a round-trip of the writer's own literal).
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_5_1, true,
            true, "Catalog"); //$NON-NLS-1$
        List<?> attributes = (List<?>)content.eGet(feature(content, "attributes")); //$NON-NLS-1$
        assertEquals(1, attributes.size());
        EObject mainAttr = (EObject)attributes.get(0);
        // Объект (Obyekt).
        String ruObject = fromCp(0x041e, 0x0431, 0x044a, 0x0435, 0x043a, 0x0442);
        assertEquals("the Russian script variant names the main attribute Объект", //$NON-NLS-1$
            ruObject, mainAttr.eGet(feature(mainAttr, "name"))); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, mainAttr.eGet(feature(mainAttr, "main"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormWithoutGenerateContentSeedsNoAttributes()
    {
        // Default (generateContent omitted / false): the form stays EMPTY - byte-stable existing
        // behaviour. Both the legacy 4-arg overload and the explicit false must seed zero attributes.
        EObject viaOverload = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false);
        assertEquals("the empty-form overload must seed no attributes", //$NON-NLS-1$
            0, ((List<?>)viaOverload.eGet(feature(viaOverload, "attributes"))).size()); //$NON-NLS-1$
        EObject explicitFalse = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false,
            false, "Document"); //$NON-NLS-1$
        assertEquals("generateContent=false must seed no attributes", //$NON-NLS-1$
            0, ((List<?>)explicitFalse.eGet(feature(explicitFalse, "attributes"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testResolveObjectFieldsPerKindDefaultsAndExplicitList()
    {
        // Issue #208 round 2 (Part 1): the object-field resolution mirrors the designer's checkbox list.
        // OMITTED (null) -> the per-kind defaults. English script variant.
        assertEquals("a document with no objectFields defaults to Number/Date", //$NON-NLS-1$
            Arrays.asList("Number", "Date"), //$NON-NLS-1$ //$NON-NLS-2$
            FormElementWriter.resolveObjectFields("Document", null, false)); //$NON-NLS-1$
        assertEquals("a catalog with no objectFields defaults to Code/Description", //$NON-NLS-1$
            Arrays.asList("Code", "Description"), //$NON-NLS-1$ //$NON-NLS-2$
            FormElementWriter.resolveObjectFields("Catalog", null, false)); //$NON-NLS-1$
        // Other object kinds default to NO fields (only the main Object attribute).
        assertTrue("a report defaults to no object fields", //$NON-NLS-1$
            FormElementWriter.resolveObjectFields("Report", null, false).isEmpty()); //$NON-NLS-1$
        // An EXPLICIT list is taken verbatim regardless of the kind.
        assertEquals("an explicit list is taken verbatim", //$NON-NLS-1$
            Arrays.asList("Number", "Posted", "Comment"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            FormElementWriter.resolveObjectFields("Document", //$NON-NLS-1$
                Arrays.asList("Number", "Posted", "Comment"), false)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // An EXPLICIT EMPTY list -> no fields (overrides the per-kind default).
        assertTrue("an explicit empty list yields no fields", //$NON-NLS-1$
            FormElementWriter.resolveObjectFields("Document", Collections.emptyList(), false).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testResolveObjectFieldsRussianDefaults()
    {
        // In a Russian script variant the standard-attribute programmatic names are Russian (a dataPath
        // segment IS the programmatic name), so the per-kind defaults are localized.
        assertEquals("a Russian document defaults to Номер/Дата", //$NON-NLS-1$
            Arrays.asList(fromCp(0x041d, 0x043e, 0x043c, 0x0435, 0x0440), // Nomer
                fromCp(0x0414, 0x0430, 0x0442, 0x0430)), // Data
            FormElementWriter.resolveObjectFields("Document", null, true)); //$NON-NLS-1$
        assertEquals("a Russian catalog defaults to Код/Наименование", //$NON-NLS-1$
            Arrays.asList(fromCp(0x041a, 0x043e, 0x0434), // Kod
                fromCp(0x041d, 0x0430, 0x0438, 0x043c, 0x0435, 0x043d, 0x043e, 0x0432, 0x0430, 0x043d,
                    0x0438, 0x0435)), // Naimenovanie
            FormElementWriter.resolveObjectFields("Catalog", null, true)); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormGenerateContentSeedsBoundObjectFields()
    {
        // Issue #208 round 2 (Part 1): with an explicit object-field list, the seeded object form carries
        // a bound InputField per name (dataPath Object.<name>) under the form root, after the main
        // attribute - mirroring the designer's checked-attribute output. The list resolution itself is
        // covered by testResolveObjectFields*; createForm threads the resolved list to this overload.
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false, true,
            "Document", Arrays.asList("Number", "Date")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotNull(content);
        // The main Object attribute is still seeded (one attribute).
        assertEquals("only the main Object attribute lives in attributes (fields are items)", //$NON-NLS-1$
            1, ((List<?>)content.eGet(feature(content, "attributes"))).size()); //$NON-NLS-1$
        // The two bound fields are form ITEMS (under the root), each an InputField bound to Object.<name>.
        EObject numberField = FormElementWriter.findFormItem(content, "Number"); //$NON-NLS-1$
        EObject dateField = FormElementWriter.findFormItem(content, "Date"); //$NON-NLS-1$
        assertNotNull("the Number field must be seeded", numberField); //$NON-NLS-1$
        assertNotNull("the Date field must be seeded", dateField); //$NON-NLS-1$
        assertEquals("InputField", literalOf(numberField, "type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertObjectSubPath(numberField, "Number"); //$NON-NLS-1$
        assertObjectSubPath(dateField, "Date"); //$NON-NLS-1$
        // Issue #208: the designer's object-form wizard creates these bound object fields with editMode
        // "EnterOnInput" (not createField's standalone "Enter" default), so seedObjectFields re-sets them.
        assertEquals("a seeded object field must be EnterOnInput like the designer's", //$NON-NLS-1$
            "EnterOnInput", literalOf(numberField, "editMode")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a seeded object field must be EnterOnInput like the designer's", //$NON-NLS-1$
            "EnterOnInput", literalOf(dateField, "editMode")); //$NON-NLS-1$ //$NON-NLS-2$
        // Each seeded field reuses createField, so it carries the designer auto-children (a context menu
        // + an extended tooltip) - byte-diff parity with a manually-created field.
        assertNotNull("the seeded field must carry the auto context menu", //$NON-NLS-1$
            numberField.eGet(feature(numberField, "contextMenu"))); //$NON-NLS-1$
        assertNotNull("the seeded field must carry the auto extended tooltip", //$NON-NLS-1$
            numberField.eGet(feature(numberField, "extendedTooltip"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateContentFormGenerateContentEmptyObjectFieldsSeedsOnlyMainAttribute()
    {
        // An explicit EMPTY object-field list -> only the main Object attribute, no bound fields (the
        // 'main attribute only' choice from the designer's list). The form items stay empty.
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false, true,
            "Document", Collections.emptyList()); //$NON-NLS-1$
        assertEquals("the main Object attribute is still seeded", //$NON-NLS-1$
            1, ((List<?>)content.eGet(feature(content, "attributes"))).size()); //$NON-NLS-1$
        assertEquals("an empty object-field list seeds no bound fields", //$NON-NLS-1$
            0, ((List<?>)content.eGet(feature(content, "items"))).size()); //$NON-NLS-1$
    }

    @Test
    public void testValidateObjectFieldsRejectsUnknownNameAndListsAvailable()
    {
        // Issue #208 round 2 (review): an EXPLICIT objectFields name that is not a bindable sub-attribute
        // of the owner's Object is an actionable error - it must NAME the bad value and LIST the available
        // names so the caller can self-correct (the error-shape sentinel the ratchet enforces).
        EObject owner = newOwnerWithAttributes("Posted", "Comment"); //$NON-NLS-1$ //$NON-NLS-2$
        String err = FormElementWriter.validateObjectFields(owner,
            Arrays.asList("BogusAttr_zz")); //$NON-NLS-1$
        assertNotNull("an unknown objectFields name must be rejected", err); //$NON-NLS-1$
        assertTrue("the error must name the offending value", err.contains("BogusAttr_zz")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the error must offer the available names", err.contains("Available:")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the error must list a real bindable attribute", err.contains("Posted")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the available list must be the owner's own attributes", err.contains("Comment")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testValidateObjectFieldsAcceptsKnownNameAndNullEmpty()
    {
        // A name that IS a bindable sub-attribute (case-insensitively), and the null / empty / owner-less
        // inputs, all pass (return null - no rejection). A valid name must not be turned into an error.
        EObject owner = newOwnerWithAttributes("Posted", "Comment"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("a known attribute name (exact) must be accepted", //$NON-NLS-1$
            FormElementWriter.validateObjectFields(owner, Arrays.asList("Posted"))); //$NON-NLS-1$
        assertNull("a known attribute name (case-insensitive) must be accepted", //$NON-NLS-1$
            FormElementWriter.validateObjectFields(owner, Arrays.asList("comment"))); //$NON-NLS-1$
        assertNull("a null list is not validated", //$NON-NLS-1$
            FormElementWriter.validateObjectFields(owner, null));
        assertNull("an empty list is not validated", //$NON-NLS-1$
            FormElementWriter.validateObjectFields(owner, Collections.<String>emptyList()));
        assertNull("a null owner is not validated", //$NON-NLS-1$
            FormElementWriter.validateObjectFields(null, Arrays.asList("Posted"))); //$NON-NLS-1$
    }

    @Test
    public void testValidateObjectFieldsSkipsWhenBindableSetEmpty()
    {
        // Unattended-safe contract: when the owner's bindable set cannot be determined (no custom
        // attributes and no getStandardAttributes() to read), the check is SKIPPED (returns null) rather
        // than rejecting a possibly-valid name - the seed then proceeds best-effort. An owner with an
        // empty 'attributes' list and no standard-attribute getter has an empty bindable set.
        EObject owner = newOwnerWithAttributes();
        assertNull("an owner with no determinable bindable attributes is not validated", //$NON-NLS-1$
            FormElementWriter.validateObjectFields(owner, Arrays.asList("AnyName_zz"))); //$NON-NLS-1$
    }

    /**
     * Builds a minimal owner EObject exposing the given custom attribute names via the {@code attributes}
     * containment feature {@link FormElementWriter#validateObjectFields} reads (a no-{@code
     * getStandardAttributes()} owner exercises the custom-attribute branch alone, which is enough to
     * cover the rejection + available-list shape). Issue #208 (round 2 review).
     */
    @SuppressWarnings("unchecked")
    private static EObject newOwnerWithAttributes(String... attributeNames)
    {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("ownerlike"); //$NON-NLS-1$
        pkg.setNsPrefix("ownerlike"); //$NON-NLS-1$
        pkg.setNsURI("http://ditrix.com/test/ownerlike-writer"); //$NON-NLS-1$

        EClass attribute = f.createEClass();
        attribute.setName("Attribute"); //$NON-NLS-1$
        EAttribute attrName = f.createEAttribute();
        attrName.setName("name"); //$NON-NLS-1$
        attrName.setEType(EcorePackage.Literals.ESTRING);
        attribute.getEStructuralFeatures().add(attrName);

        EClass ownerClass = f.createEClass();
        ownerClass.setName("Owner"); //$NON-NLS-1$
        EReference attributes = f.createEReference();
        attributes.setName("attributes"); //$NON-NLS-1$
        attributes.setEType(attribute);
        attributes.setContainment(true);
        attributes.setUpperBound(-1);
        ownerClass.getEStructuralFeatures().add(attributes);

        pkg.getEClassifiers().add(attribute);
        pkg.getEClassifiers().add(ownerClass);

        EObject owner = new DynamicEObjectImpl(ownerClass);
        for (String name : attributeNames)
        {
            EObject attr = new DynamicEObjectImpl(attribute);
            attr.eSet(attrName, name);
            ((List<EObject>)owner.eGet(attributes)).add(attr);
        }
        return owner;
    }

    /** Asserts a seeded field's dataPath is the 2-segment Object.<sub> path. */
    private static void assertObjectSubPath(EObject field, String sub)
    {
        EObject dataPath = (EObject)field.eGet(feature(field, "dataPath")); //$NON-NLS-1$
        assertNotNull("the seeded field must carry a contained DataPath", dataPath); //$NON-NLS-1$
        assertEquals("the field must bind to Object." + sub, Arrays.asList("Object", sub), //$NON-NLS-1$ //$NON-NLS-2$
            dataPath.eGet(feature(dataPath, "segments"))); //$NON-NLS-1$
    }

    // ==================== issue #262: extension owner value-type fallback + setAsDefault ====================

    @Test
    public void testObjectTypeByNameGuardsAgainstMissingInputs()
    {
        // The by-name fallback (issue #262) must never throw and must return null when any required
        // input is missing - it never even reaches the platform provider lookup in that case.
        assertNull(FormElementWriter.objectTypeByName(null, "MyDp", null, Version.V8_3_20)); //$NON-NLS-1$
        assertNull(FormElementWriter.objectTypeByName("", "MyDp", null, Version.V8_3_20)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.objectTypeByName("DataProcessor", null, null, Version.V8_3_20)); //$NON-NLS-1$
        assertNull(FormElementWriter.objectTypeByName("DataProcessor", "", null, Version.V8_3_20)); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.objectTypeByName("DataProcessor", "MyDp", null, null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testObjectTypeByNameGracefulWithoutLivePlatformProvider()
    {
        // Even with every input present, this headless harness has no live project/configuration, so
        // the platform TYPE_ITEM provider either is not registered for the version or does not know a
        // "DataProcessorObject.<madeUpName>" type - the fallback must return null, not throw (mirrors
        // MetadataTypeBuilderTest#testObjectTypeGracefulWithoutModelOwner: the real success path needs a
        // live provider and is proven by the e2e suite, not headless).
        assertNull(FormElementWriter.objectTypeByName("DataProcessor", "Z_NoSuchDp_e2e_262", null, //$NON-NLS-1$ //$NON-NLS-2$
            Version.V8_3_20));
    }

    @Test
    public void testCreateContentFormGenerateContentLeavesValueTypeUnsetWhenOwnerUnresolvable()
    {
        // Issue #262: headless (owner == null) BOTH the produced-types path and the by-name fallback
        // fail to resolve a value type (no live BM owner / no platform provider in this harness), so the
        // seeded main Object attribute must stay untyped WITHOUT throwing - the new WARN-instead-of-
        // silently-skip path must remain exactly as safe as the old silent skip.
        EObject content = FormElementWriter.createContentForm(null, null, Version.V8_5_1, false, true,
            "DataProcessor"); //$NON-NLS-1$
        List<?> attributes = (List<?>)content.eGet(feature(content, "attributes")); //$NON-NLS-1$
        assertEquals(1, attributes.size());
        EObject mainAttr = (EObject)attributes.get(0);
        assertNull("headless: neither type-resolution path can succeed, so valueType stays unset " //$NON-NLS-1$
            + "(and creation must not throw)", mainAttr.eGet(feature(mainAttr, "valueType"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFindCompatibleSetterPrefersSetDefaultObjectFormFirst()
    {
        // Issue #262: when an owner exposes BOTH setters, setDefaultObjectForm must be tried FIRST
        // (DEFAULT_FORM_SETTER_NAMES order), matching most owners' actual API shape (Catalog/Document/...).
        Method m = FormElementWriter.findCompatibleSetter(FakeOwnerBothSetters.class, "FORM", //$NON-NLS-1$
            FormElementWriter.DEFAULT_FORM_SETTER_NAMES);
        assertNotNull("a compatible setter must be found when both are present", m); //$NON-NLS-1$
        assertEquals("setDefaultObjectForm must win when both setters exist", //$NON-NLS-1$
            "setDefaultObjectForm", m.getName()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFindCompatibleSetterFindsSetDefaultObjectFormAlone()
    {
        Method m = FormElementWriter.findCompatibleSetter(FakeOwnerObjectFormSetterOnly.class, "FORM", //$NON-NLS-1$
            FormElementWriter.DEFAULT_FORM_SETTER_NAMES);
        assertNotNull(m);
        assertEquals("setDefaultObjectForm", m.getName()); //$NON-NLS-1$
    }

    @Test
    public void testFindCompatibleSetterFallsBackToSetDefaultForm()
    {
        // Issue #262 root cause: DataProcessor (and Report/Task) expose ONLY setDefaultForm, not
        // setDefaultObjectForm - the lookup must fall back to it rather than reporting no setter at all.
        Method m = FormElementWriter.findCompatibleSetter(FakeOwnerDefaultFormSetterOnly.class, "FORM", //$NON-NLS-1$
            FormElementWriter.DEFAULT_FORM_SETTER_NAMES);
        assertNotNull("the fallback setDefaultForm must be found", m); //$NON-NLS-1$
        assertEquals("setDefaultForm", m.getName()); //$NON-NLS-1$
    }

    @Test
    public void testFindCompatibleSetterReturnsNullWhenNoneCompatible()
    {
        // Neither setter name matches (setDefaultForm(int) cannot accept a String argument), so the
        // lookup must return null - the caller then reports BOTH names tried, not a bogus match.
        assertNull(FormElementWriter.findCompatibleSetter(FakeOwnerNoCompatibleSetter.class, "FORM", //$NON-NLS-1$
            FormElementWriter.DEFAULT_FORM_SETTER_NAMES));
    }

    @Test
    public void testDescribeSetterNamesListsAllTried()
    {
        // Issue #262: the missing-setter error must name EVERY setter that was tried, not just one.
        assertEquals("setDefaultObjectForm(...) / setDefaultForm(...)", //$NON-NLS-1$
            FormElementWriter.describeSetterNames(FormElementWriter.DEFAULT_FORM_SETTER_NAMES));
    }

    /** Fake owner exposing ONLY {@code setDefaultObjectForm} - most owners (Catalog/Document/...). */
    private static final class FakeOwnerObjectFormSetterOnly
    {
        @SuppressWarnings("unused")
        public void setDefaultObjectForm(String form)
        {
            // no-op fake - only the setter's presence/signature matters to findCompatibleSetter
        }
    }

    /** Fake owner exposing ONLY {@code setDefaultForm} - DataProcessor / Report (issue #262). */
    private static final class FakeOwnerDefaultFormSetterOnly
    {
        @SuppressWarnings("unused")
        public void setDefaultForm(String form)
        {
            // no-op fake
        }
    }

    /** Fake owner exposing BOTH setters - {@code setDefaultObjectForm} must win (tried first). */
    private static final class FakeOwnerBothSetters
    {
        @SuppressWarnings("unused")
        public void setDefaultObjectForm(String form)
        {
            // no-op fake
        }

        @SuppressWarnings("unused")
        public void setDefaultForm(String form)
        {
            // no-op fake
        }
    }

    /** Fake owner with neither compatible setter (a same-named setter with an incompatible parameter
     * type is a deliberate near-miss - it must NOT be treated as a match). */
    private static final class FakeOwnerNoCompatibleSetter
    {
        @SuppressWarnings("unused")
        public void setDefaultForm(int notAFormType)
        {
            // wrong parameter type - must not match a String/Object argument
        }
    }

    // ==================== dynamic form-like EMF metamodel ====================

    private static final FormLikeModel MODEL = new FormLikeModel();

    private static EObject newForm()
    {
        EObject form = newObject(MODEL.form);
        EObject bar = newObject(MODEL.autoCommandBar);
        bar.eSet(feature(bar, "name"), "FormCommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        bar.eSet(feature(bar, "id"), Integer.valueOf(-1)); //$NON-NLS-1$
        form.eSet(feature(form, "autoCommandBar"), bar); //$NON-NLS-1$
        return form;
    }

    private static EObject newStandardCommand(String name, String nameRu)
    {
        EObject command = newObject(MODEL.formStandardCommand);
        command.eSet(feature(command, "name"), name); //$NON-NLS-1$
        command.eSet(feature(command, "nameRu"), nameRu); //$NON-NLS-1$
        return command;
    }

    private static EObject buttonCommand(EObject button)
    {
        return (EObject)button.eGet(feature(button, "commandName")); //$NON-NLS-1$
    }

    private static EObject newObject(EClass eClass)
    {
        return new DynamicEObjectImpl(eClass);
    }

    /** Looks up a classifier of the synthetic form-like package by name (via any exposed EClass). */
    private static EClass modelClass(String name)
    {
        return (EClass)MODEL.formGroup.getEPackage().getEClassifier(name);
    }

    private static EStructuralFeature feature(EObject object, String name)
    {
        return object.eClass().getEStructuralFeature(name);
    }

    /** Reads an EEnum attribute's current literal (dynamic literals implement {@link Enumerator}). */
    private static String literalOf(EObject object, String featureName)
    {
        Object value = object.eGet(feature(object, featureName));
        if (value instanceof EEnumLiteral)
        {
            return ((EEnumLiteral)value).getLiteral();
        }
        return value instanceof Enumerator ? ((Enumerator)value).getLiteral() : null;
    }

    private static void setLiteral(EObject object, String featureName, String literal)
    {
        EAttribute attribute = (EAttribute)feature(object, featureName);
        EEnum eEnum = (EEnum)attribute.getEAttributeType();
        object.eSet(attribute, eEnum.getEEnumLiteralByLiteral(literal));
    }

    @SuppressWarnings("unchecked")
    private static void addTo(EObject owner, String featureName, EObject child)
    {
        ((List<EObject>)owner.eGet(feature(owner, featureName))).add(child);
    }

    private static void assertUniqueNonZeroFormItemIds(EObject form)
    {
        Set<Integer> ids = new HashSet<>();
        int count = 0;
        for (TreeIterator<EObject> it = form.eAllContents(); it.hasNext();)
        {
            EObject object = it.next();
            if (!MODEL.formItem.isInstance(object))
            {
                continue;
            }
            EStructuralFeature idFeature = object.eClass().getEStructuralFeature("id"); //$NON-NLS-1$
            if (idFeature == null)
            {
                continue;
            }
            int id = ((Integer)object.eGet(idFeature)).intValue();
            assertTrue("form-item id must not be 0 on " + object.eClass().getName(), id != 0); //$NON-NLS-1$
            assertTrue("duplicate form-item id " + id, ids.add(Integer.valueOf(id))); //$NON-NLS-1$
            count++;
        }
        assertEquals("root bar + 7 fields + 14 field auto-children + button + button tooltip", //$NON-NLS-1$
            24, count);
    }

    /**
     * A dynamic EMF metamodel reproducing the form-model features the writer touches reflectively:
     * the Form (items / attributes / formCommands / autoCommandBar), FormItem subtypes (Button with
     * its type / placement enums, FormGroup with its group type, AutoCommandBar), the FormCommand with
     * its {@code action} containment ({@code FormCommandHandlerContainer} holding a
     * {@code CommandHandler}, or an extension's {@code FormExtensionCommandHandlerContainer} holding a
     * list of {@code CommandHandlerExtension}) and {@code use} AdjustableBoolean. Lets the reflective write logic be
     * tested without the real {@code com._1c.g5.v8.dt.form.model} package.
     */
    private static final class FormLikeModel
    {
        final EClass form;
        final EClass formItem;
        /** The ABSTRACT base of every group-like item (FormGroup / ContextMenu / AutoCommandBar / the
         * two actions panels) - what the {@code Group} kind token denotes. */
        final EClass group;
        final EClass formGroup;
        final EClass usualGroupExtInfo;
        final EClass autoCommandBar;
        final EClass table;
        final EClass decoration;
        final EClass formAttribute;
        final EClass formCommand;
        final EClass formStandardCommand;

        FormLikeModel()
        {
            EcoreFactory f = EcoreFactory.eINSTANCE;
            EPackage pkg = f.createEPackage();
            pkg.setName("formlike"); //$NON-NLS-1$
            pkg.setNsPrefix("formlike"); //$NON-NLS-1$
            pkg.setNsURI("http://ditrix.com/test/formlike-writer"); //$NON-NLS-1$

            EEnum buttonType = newEnum(f, "ManagedFormButtonType", //$NON-NLS-1$
                "CommandBarButton", "UsualButton", "Hyperlink"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            EEnum placementArea = newEnum(f, "MenuElementPlacementArea", //$NON-NLS-1$
                "MainCmdsLeft", "AutoCmds", "UserCmds"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            EEnum groupType = newEnum(f, "ManagedFormGroupType", //$NON-NLS-1$
                "ButtonGroup", "ColumnGroup", "CommandBar", "UsualGroup", "Popup", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                "Page", "Pages"); //$NON-NLS-1$ //$NON-NLS-2$
            EEnum currentRowUse = newEnum(f, "CurrentRowUse", "DontUse", "Use", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            // The UsualGroupExtInfo layout enums (#235): the children grouping and the through-align /
            // representation tri-states nested under a group's <extInfo>.
            EEnum formChildrenGroup = newEnum(f, "FormChildrenGroup", //$NON-NLS-1$
                "Vertical", "Horizontal", "AlwaysHorizontal", "HorizontalIfPossible"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            EEnum throughAlign = newEnum(f, "FormElementsThroughAlign", "Auto", "Use", "DontUse"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            EEnum groupRepresentation = newEnum(f, "UsualGroupRepresentation", //$NON-NLS-1$
                "None", "WeakSeparation", "NormalSeparation", "StrongSeparation"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            EEnum decorationType = newEnum(f, "ManagedFormDecorationType", "Picture", "Label"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            EEnum fieldType = newEnum(f, "ManagedFormFieldType", "InputField", "LabelField"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            EEnum horizontalAlign = newEnum(f, "ItemHorizontalAlignment", "Auto", "Left"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            EEnum editMode =
                newEnum(f, "TableFieldEditMode", "Directly", "Enter", "EnterOnInput"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

            // The REAL mdclass AdjustableBoolean, not a synthetic look-alike: the form metamodel's
            // view / edit / userVisible / use references all target this very EClass, and the
            // property introspector recognizes them BY THAT TYPE. A synthetic stand-in named
            // "AdjustableBoolean" would diverge from production exactly where the recognition
            // happens, so the fixture points at the genuine type (issue #382).
            EClass adjustableBoolean = MdClassPackage.Literals.ADJUSTABLE_BOOLEAN;

            EClass extensionAdoptedProperty = f.createEClass();
            extensionAdoptedProperty.setName("ExtensionAdoptedProperty"); //$NON-NLS-1$
            extensionAdoptedProperty.setAbstract(true);
            EAttribute adopted = f.createEAttribute();
            adopted.setName("adopted"); //$NON-NLS-1$
            adopted.setEType(EcorePackage.eINSTANCE.getEBooleanObject());
            extensionAdoptedProperty.getEStructuralFeatures().add(adopted);

            // The extInfo family used by the group, table, input-field and tooltip tests.
            EClass extInfoBase = f.createEClass();
            extInfoBase.setName("FormItemExtInfo"); //$NON-NLS-1$
            extInfoBase.setAbstract(true);
            usualGroupExtInfo = subExtInfo(f, extInfoBase, "UsualGroupExtInfo"); //$NON-NLS-1$
            // The UsualGroup layout properties that live under <extInfo> (#235): the children grouping
            // plus united / showLeftMargin / throughAlign / currentRowUse / representation.
            addEnum(f, usualGroupExtInfo, "group", formChildrenGroup); //$NON-NLS-1$
            addBoolean(f, usualGroupExtInfo, "united"); //$NON-NLS-1$
            addBoolean(f, usualGroupExtInfo, "showLeftMargin"); //$NON-NLS-1$
            addEnum(f, usualGroupExtInfo, "throughAlign", throughAlign); //$NON-NLS-1$
            addEnum(f, usualGroupExtInfo, "currentRowUse", currentRowUse); //$NON-NLS-1$
            addEnum(f, usualGroupExtInfo, "representation", groupRepresentation); //$NON-NLS-1$
            EClass popupGroupExtInfo = subExtInfo(f, extInfoBase, "PopupGroupExtInfo"); //$NON-NLS-1$
            EClass pageGroupExtInfo = subExtInfo(f, extInfoBase, "PageGroupExtInfo"); //$NON-NLS-1$
            EClass pagesGroupExtInfo = subExtInfo(f, extInfoBase, "PagesGroupExtInfo"); //$NON-NLS-1$
            EClass columnGroupExtInfo = subExtInfo(f, extInfoBase, "ColumnGroupExtInfo"); //$NON-NLS-1$
            EClass commandBarExtInfo = subExtInfo(f, extInfoBase, "CommandBarExtInfo"); //$NON-NLS-1$
            EClass buttonGroupExtInfo = subExtInfo(f, extInfoBase, "ButtonGroupExtInfo"); //$NON-NLS-1$
            EClass labelDecorationExtInfo = subExtInfo(f, extInfoBase, "LabelDecorationExtInfo"); //$NON-NLS-1$
            EClass dynamicListTableExtInfo =
                subExtInfo(f, extInfoBase, "DynamicListTableExtInfo"); //$NON-NLS-1$
            addEnum(f, labelDecorationExtInfo, "horizontalAlign", horizontalAlign); //$NON-NLS-1$
            EClass inputFieldExtInfo = subExtInfo(f, extInfoBase, "InputFieldExtInfo"); //$NON-NLS-1$
            addBoolean(f, inputFieldExtInfo, "autoMaxWidth"); //$NON-NLS-1$
            addBoolean(f, inputFieldExtInfo, "autoMaxHeight"); //$NON-NLS-1$
            addBoolean(f, inputFieldExtInfo, "wrap"); //$NON-NLS-1$
            addBoolean(f, inputFieldExtInfo, "chooseType"); //$NON-NLS-1$
            addBoolean(f, inputFieldExtInfo, "typeDomainEnabled"); //$NON-NLS-1$
            addBoolean(f, inputFieldExtInfo, "textEdit"); //$NON-NLS-1$

            formItem = f.createEClass();
            formItem.setName("FormItem"); //$NON-NLS-1$
            formItem.setAbstract(true);
            addString(f, formItem, "name"); //$NON-NLS-1$
            addInt(f, formItem, "id"); //$NON-NLS-1$

            // The FormItem hierarchy is reproduced FAITHFULLY (verified against the shipped
            // Form.xcore of 2026.1 and the 2025.2 javadoc): the abstract Group base over FormGroup /
            // ContextMenu / AutoCommandBar / the two actions panels, and ExtendedTooltip UNDER
            // Decoration. The writer's kind-token resolution (issue #343) maps a token to an EClass
            // and its SUBCLASSES, so a flat fixture would test a hierarchy that does not exist.
            group = f.createEClass();
            group.setName("Group"); //$NON-NLS-1$
            group.setAbstract(true);
            group.getESuperTypes().add(formItem);

            // Decoration's shell is created here (its features are added further down, where they
            // read naturally) so ExtendedTooltip can inherit from it without a construction cycle.
            decoration = f.createEClass();
            decoration.setName("Decoration"); //$NON-NLS-1$
            decoration.getESuperTypes().add(formItem);

            // The designer's auto-children (both are FormItems: named, id-bearing).
            EClass contextMenu = f.createEClass();
            contextMenu.setName("ContextMenu"); //$NON-NLS-1$
            contextMenu.getESuperTypes().add(group);
            addBoolean(f, contextMenu, "autoFill"); //$NON-NLS-1$
            // An ExtendedTooltip IS a Decoration - it carries no own copy of type / autoMaxWidth /
            // autoMaxHeight / extInfo, it inherits them.
            EClass extendedTooltip = f.createEClass();
            extendedTooltip.setName("ExtendedTooltip"); //$NON-NLS-1$
            extendedTooltip.getESuperTypes().add(decoration);
            // The two selection panels: group-like designer children with no features of their own
            // that the writer touches; present so the kind classification can be pinned for ALL five
            // Group subclasses.
            EClass selectedItemsActionsPanel = f.createEClass();
            selectedItemsActionsPanel.setName("SelectedItemsActionsPanel"); //$NON-NLS-1$
            selectedItemsActionsPanel.getESuperTypes().add(group);
            EClass rowActionsPanel = f.createEClass();
            rowActionsPanel.setName("RowActionsPanel"); //$NON-NLS-1$
            rowActionsPanel.getESuperTypes().add(group);

            EClass commandHandler = f.createEClass();
            commandHandler.setName("CommandHandler"); //$NON-NLS-1$
            addString(f, commandHandler, "name"); //$NON-NLS-1$

            EClass handlerContainer = f.createEClass();
            handlerContainer.setName("CommandHandlerContainer"); //$NON-NLS-1$
            handlerContainer.setAbstract(true);

            EClass formCommandHandlerContainer = f.createEClass();
            formCommandHandlerContainer.setName("FormCommandHandlerContainer"); //$NON-NLS-1$
            formCommandHandlerContainer.getESuperTypes().add(handlerContainer);
            formCommandHandlerContainer.getEStructuralFeatures().add(
                containment(f, "handler", commandHandler, false)); //$NON-NLS-1$

            // An extension's interception of an adopted command (Form.xcore): a LIST of
            // CommandHandlerExtension, each a CommandHandler plus a call type. The call type is left
            // out - nothing under test reads it; the procedure names are what the writer reports.
            EClass commandHandlerExtension = f.createEClass();
            commandHandlerExtension.setName("CommandHandlerExtension"); //$NON-NLS-1$
            commandHandlerExtension.getESuperTypes().add(commandHandler);
            EClass formExtensionCommandHandlerContainer = f.createEClass();
            formExtensionCommandHandlerContainer.setName("FormExtensionCommandHandlerContainer"); //$NON-NLS-1$
            formExtensionCommandHandlerContainer.getESuperTypes().add(handlerContainer);
            formExtensionCommandHandlerContainer.getEStructuralFeatures().add(
                containment(f, "handlers", commandHandlerExtension, true)); //$NON-NLS-1$

            EClass command = f.createEClass();
            command.setName("Command"); //$NON-NLS-1$
            command.setAbstract(true);

            formCommand = f.createEClass();
            formCommand.setName("FormCommand"); //$NON-NLS-1$
            formCommand.getESuperTypes().add(command);
            formCommand.getESuperTypes().add(extensionAdoptedProperty);
            addString(f, formCommand, "name"); //$NON-NLS-1$
            addInt(f, formCommand, "id"); //$NON-NLS-1$
            formCommand.getEStructuralFeatures().add(
                containment(f, "action", handlerContainer, false)); //$NON-NLS-1$
            formCommand.getEStructuralFeatures().add(
                containment(f, "use", adjustableBoolean, false)); //$NON-NLS-1$
            addEnum(f, formCommand, "currentRowUse", currentRowUse); //$NON-NLS-1$

            formStandardCommand = f.createEClass();
            formStandardCommand.setName("FormStandardCommand"); //$NON-NLS-1$
            formStandardCommand.getESuperTypes().add(command);
            addString(f, formStandardCommand, "name"); //$NON-NLS-1$
            addString(f, formStandardCommand, "nameRu"); //$NON-NLS-1$

            EClass button = f.createEClass();
            button.setName("Button"); //$NON-NLS-1$
            button.getESuperTypes().add(formItem);
            addEnum(f, button, "type", buttonType); //$NON-NLS-1$
            addEnum(f, button, "placementArea", placementArea); //$NON-NLS-1$
            addBoolean(f, button, "visible"); //$NON-NLS-1$
            addBoolean(f, button, "enabled"); //$NON-NLS-1$
            addBoolean(f, button, "autoMaxWidth"); //$NON-NLS-1$
            addBoolean(f, button, "autoMaxHeight"); //$NON-NLS-1$
            addBoolean(f, button, "commandUniqueness"); //$NON-NLS-1$
            EReference commandName = f.createEReference();
            commandName.setName("commandName"); //$NON-NLS-1$
            commandName.setEType(command);
            button.getEStructuralFeatures().add(commandName);
            button.getEStructuralFeatures().add(
                containment(f, "userVisible", adjustableBoolean, false)); //$NON-NLS-1$
            button.getEStructuralFeatures().add(
                containment(f, "extendedTooltip", extendedTooltip, false)); //$NON-NLS-1$

            formGroup = f.createEClass();
            formGroup.setName("FormGroup"); //$NON-NLS-1$
            formGroup.getESuperTypes().add(group);
            formGroup.getESuperTypes().add(extensionAdoptedProperty);
            addEnum(f, formGroup, "type", groupType); //$NON-NLS-1$
            formGroup.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$
            formGroup.getEStructuralFeatures().add(
                containment(f, "extInfo", extInfoBase, false)); //$NON-NLS-1$
            formGroup.getEStructuralFeatures().add(
                containment(f, "extendedTooltip", extendedTooltip, false)); //$NON-NLS-1$

            addEnum(f, decoration, "type", decorationType); //$NON-NLS-1$
            decoration.getESuperTypes().add(extensionAdoptedProperty);
            addBoolean(f, decoration, "visible"); //$NON-NLS-1$
            addBoolean(f, decoration, "enabled"); //$NON-NLS-1$
            addBoolean(f, decoration, "autoMaxWidth"); //$NON-NLS-1$
            addBoolean(f, decoration, "autoMaxHeight"); //$NON-NLS-1$
            decoration.getEStructuralFeatures().add(
                containment(f, "userVisible", adjustableBoolean, false)); //$NON-NLS-1$
            decoration.getEStructuralFeatures().add(
                containment(f, "extInfo", extInfoBase, false)); //$NON-NLS-1$
            decoration.getEStructuralFeatures().add(
                containment(f, "contextMenu", contextMenu, false)); //$NON-NLS-1$
            decoration.getEStructuralFeatures().add(
                containment(f, "extendedTooltip", extendedTooltip, false)); //$NON-NLS-1$

            EClass dataPath = f.createEClass();
            dataPath.setName("DataPath"); //$NON-NLS-1$
            EAttribute segments = f.createEAttribute();
            segments.setName("segments"); //$NON-NLS-1$
            segments.setEType(EcorePackage.Literals.ESTRING);
            segments.setUpperBound(-1);
            dataPath.getEStructuralFeatures().add(segments);

            EClass formField = f.createEClass();
            formField.setName("FormField"); //$NON-NLS-1$
            formField.getESuperTypes().add(formItem);
            addEnum(f, formField, "type", fieldType); //$NON-NLS-1$
            addBoolean(f, formField, "visible"); //$NON-NLS-1$
            addBoolean(f, formField, "enabled"); //$NON-NLS-1$
            addBoolean(f, formField, "showInHeader"); //$NON-NLS-1$
            addBoolean(f, formField, "showInFooter"); //$NON-NLS-1$
            addEnum(f, formField, "headerHorizontalAlign", horizontalAlign); //$NON-NLS-1$
            addEnum(f, formField, "editMode", editMode); //$NON-NLS-1$
            formField.getEStructuralFeatures().add(
                containment(f, "userVisible", adjustableBoolean, false)); //$NON-NLS-1$
            formField.getEStructuralFeatures().add(containment(f, "dataPath", dataPath, false)); //$NON-NLS-1$
            formField.getEStructuralFeatures().add(containment(f, "extInfo", extInfoBase, false)); //$NON-NLS-1$
            formField.getEStructuralFeatures().add(
                containment(f, "contextMenu", contextMenu, false)); //$NON-NLS-1$
            formField.getEStructuralFeatures().add(
                containment(f, "extendedTooltip", extendedTooltip, false)); //$NON-NLS-1$
            formField.getEStructuralFeatures().add(
                layouterContainment(f, "commands", formStandardCommand, true)); //$NON-NLS-1$

            EClass abstractFormAttribute = f.createEClass();
            abstractFormAttribute.setName("AbstractFormAttribute"); //$NON-NLS-1$
            abstractFormAttribute.setAbstract(true);
            addInt(f, abstractFormAttribute, "id"); //$NON-NLS-1$
            addString(f, abstractFormAttribute, "name"); //$NON-NLS-1$
            // view/edit (each an AdjustableBoolean - "use") are declared HERE, on the abstract
            // supertype, exactly as the EDT metamodel declares them - so BOTH FormAttribute and
            // FormAttributeColumn inherit them. Declaring them on the concrete FormAttribute instead
            // left the synthetic column WITHOUT the features, which made the reflective writer a
            // silent no-op there and let a broken column default pass green (issue #382).
            abstractFormAttribute.getEStructuralFeatures().add(
                containment(f, "view", adjustableBoolean, false)); //$NON-NLS-1$
            abstractFormAttribute.getEStructuralFeatures().add(
                containment(f, "edit", adjustableBoolean, false)); //$NON-NLS-1$

            formAttribute = f.createEClass();
            formAttribute.setName("FormAttribute"); //$NON-NLS-1$
            formAttribute.getESuperTypes().add(abstractFormAttribute);
            formAttribute.getESuperTypes().add(extensionAdoptedProperty);
            // The seed (issue #208) sets these on the main Object attribute: main/savedData booleans.
            // Declare them so the headless write logic can be exercised and the test can read them back
            // (an absent feature would make the reflective writer a no-op and the eGet(null) read throw).
            addBoolean(f, formAttribute, "main"); //$NON-NLS-1$
            addBoolean(f, formAttribute, "savedData"); //$NON-NLS-1$
            // A collection attribute's value type + its COLUMNS (issue #295): the writer reads both
            // reflectively, so a headless test can exercise the collection paths (a table bound to a
            // ValueTable attribute, a field bound to one of its columns). 'types' is NON-containment,
            // so a real mcore Type can be dropped in without re-parenting it.
            EClass typeDescription = f.createEClass();
            typeDescription.setName("TypeDescription"); //$NON-NLS-1$
            EReference types = f.createEReference();
            types.setName("types"); //$NON-NLS-1$
            types.setEType(EcorePackage.Literals.EOBJECT);
            types.setUpperBound(-1);
            typeDescription.getEStructuralFeatures().add(types);
            EClass formAttributeColumn = f.createEClass();
            formAttributeColumn.setName("FormAttributeColumn"); //$NON-NLS-1$
            formAttributeColumn.getESuperTypes().add(abstractFormAttribute);
            formAttributeColumn.getEStructuralFeatures().add(
                containment(f, "valueType", typeDescription, false)); //$NON-NLS-1$
            EClass formAttributeAdditionalColumns = f.createEClass();
            formAttributeAdditionalColumns.setName("FormAttributeAdditionalColumns"); //$NON-NLS-1$
            formAttributeAdditionalColumns.getEStructuralFeatures().add(
                containment(f, "columns", formAttributeColumn, true)); //$NON-NLS-1$
            formAttribute.getEStructuralFeatures().add(
                containment(f, "valueType", typeDescription, false)); //$NON-NLS-1$
            formAttribute.getEStructuralFeatures().add(
                containment(f, "columns", formAttributeColumn, true)); //$NON-NLS-1$
            formAttribute.getEStructuralFeatures().add(
                containment(f, "additionalColumns", formAttributeAdditionalColumns, true)); //$NON-NLS-1$
            // A dynamic list is an attribute carrying a DynamicListExtInfo - the shape the table
            // binding classifies as DYNAMIC_LIST_ATTRIBUTE (issue #295 review).
            EClass dynamicListExtInfo = f.createEClass();
            dynamicListExtInfo.setName("DynamicListExtInfo"); //$NON-NLS-1$
            formAttribute.getEStructuralFeatures().add(
                containment(f, "extInfo", dynamicListExtInfo, false)); //$NON-NLS-1$
            formAttribute.getEStructuralFeatures().add(
                containment(f, "notDefaultUseAlwaysAttributes", dataPath, true)); //$NON-NLS-1$
            pkg.getEClassifiers().add(typeDescription);
            pkg.getEClassifiers().add(formAttributeColumn);
            pkg.getEClassifiers().add(formAttributeAdditionalColumns);
            pkg.getEClassifiers().add(dynamicListExtInfo);

            autoCommandBar = f.createEClass();
            autoCommandBar.setName("AutoCommandBar"); //$NON-NLS-1$
            autoCommandBar.getESuperTypes().add(group);
            autoCommandBar.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$

            // The table additions (search string / view status / search control) are one concrete
            // Addition EClass (a Visible FormItem: name/id/enabled/visible), differentiated at runtime by
            // 'type'. Modeling it here lets the grey-fix invariant (additions must be created enabled) be
            // asserted headlessly instead of skipped.
            EClass addition = f.createEClass();
            addition.setName("Addition"); //$NON-NLS-1$
            addition.getESuperTypes().add(formItem);
            addition.getESuperTypes().add(extensionAdoptedProperty);
            addBoolean(f, addition, "enabled"); //$NON-NLS-1$
            addBoolean(f, addition, "visible"); //$NON-NLS-1$

            table = f.createEClass();
            table.setName("Table"); //$NON-NLS-1$
            table.getESuperTypes().add(formItem);
            // A table is a BOUND item: createTable writes its dataPath, and the retype guards read it
            // back to find the tables that need the attribute's rows. The fixture declared the feature
            // only on FormField, so buildDataPath was a silent no-op here (issue #295 review).
            table.getEStructuralFeatures().add(containment(f, "dataPath", dataPath, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                containment(f, "extInfo", extInfoBase, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                containment(f, "autoCommandBar", autoCommandBar, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                containment(f, "searchStringAddition", addition, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                containment(f, "viewStatusAddition", addition, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                containment(f, "searchControlAddition", addition, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                layouterContainment(f, "commands", formStandardCommand, true)); //$NON-NLS-1$
            pkg.getEClassifiers().add(addition);

            // The LAYOUTER-ONLY children (issue #373). In the shipped Form.xcore these sit on
            // CommandBarHolder / SelectedItemsActionsPanelHolder / RowActionsPanelHolder and are
            // declared "contains transient" - transient with derived=false,
            // which is the shape that makes an isDerived()-only check useless. They are ordinary
            // stored slots that simply never reach Form.form, so a test populates them with eSet,
            // exactly as the layouter does at runtime.
            table.getEStructuralFeatures().add(
                layouterContainment(f, "topCommandBar", autoCommandBar, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                layouterContainment(f, "selectedItemsActionsPanel", selectedItemsActionsPanel, false)); //$NON-NLS-1$
            table.getEStructuralFeatures().add(
                layouterContainment(f, "rowActionsPanel", rowActionsPanel, false)); //$NON-NLS-1$

            form = f.createEClass();
            form.setName("Form"); //$NON-NLS-1$
            form.getESuperTypes().add(extensionAdoptedProperty);
            form.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$
            form.getEStructuralFeatures().add(containment(f, "formCommands", formCommand, true)); //$NON-NLS-1$
            form.getEStructuralFeatures().add(
                layouterContainment(f, "commands", formStandardCommand, true)); //$NON-NLS-1$
            form.getEStructuralFeatures().add(
                containment(f, "attributes", formAttribute, true)); //$NON-NLS-1$
            form.getEStructuralFeatures().add(
                containment(f, "autoCommandBar", autoCommandBar, false)); //$NON-NLS-1$
            form.getEStructuralFeatures().add(
                layouterContainment(f, "topCommandBar", autoCommandBar, false)); //$NON-NLS-1$
            // The back-link to the owning MD form (the real model has it too); only the
            // button-command address tests read it.
            EReference mdFormLink = f.createEReference();
            mdFormLink.setName("mdForm"); //$NON-NLS-1$
            mdFormLink.setEType(EcorePackage.eINSTANCE.getEObject());
            form.getEStructuralFeatures().add(mdFormLink);
            // NOT in the shipped metamodel: no transient containment reaches an AbstractFormAttribute
            // or a FormCommand today. These two exist so the RULE ("a computed object is never a
            // renumbering target") can be pinned for those id spaces as well - see the tests that
            // use them, which say so explicitly rather than claiming an observable difference.
            form.getEStructuralFeatures().add(
                layouterContainment(f, "ghostAttributes", formAttribute, true)); //$NON-NLS-1$
            form.getEStructuralFeatures().add(
                layouterContainment(f, "ghostCommands", formCommand, true)); //$NON-NLS-1$
            EReference baseForm = f.createEReference();
            baseForm.setName("baseForm"); //$NON-NLS-1$
            baseForm.setEType(form);
            form.getEStructuralFeatures().add(baseForm);
            EReference extensionForm = f.createEReference();
            extensionForm.setName("extensionForm"); //$NON-NLS-1$
            extensionForm.setEType(form);
            form.getEStructuralFeatures().add(extensionForm);

            pkg.getEClassifiers().add(form);
            // The owner that holds several forms: the level the orphan-item scan must NOT climb to,
            // or it would see a sibling form's items (issue #295 review).
            EClass formOwner = f.createEClass();
            formOwner.setName("FormOwner"); //$NON-NLS-1$
            formOwner.getEStructuralFeatures().add(containment(f, "forms", form, true)); //$NON-NLS-1$
            pkg.getEClassifiers().add(formOwner);
            pkg.getEClassifiers().add(table);
            pkg.getEClassifiers().add(buttonType);
            pkg.getEClassifiers().add(placementArea);
            pkg.getEClassifiers().add(groupType);
            pkg.getEClassifiers().add(currentRowUse);
            pkg.getEClassifiers().add(formChildrenGroup);
            pkg.getEClassifiers().add(throughAlign);
            pkg.getEClassifiers().add(groupRepresentation);
            pkg.getEClassifiers().add(decorationType);
            pkg.getEClassifiers().add(fieldType);
            pkg.getEClassifiers().add(horizontalAlign);
            pkg.getEClassifiers().add(editMode);
            // adjustableBoolean is deliberately NOT added: it is the REAL mdclass EClass, and
            // EClassifier containment is single-parent - adding it here would REPARENT it out of
            // MdClassPackage for the whole JVM, corrupting the metamodel for every later test.
            pkg.getEClassifiers().add(extensionAdoptedProperty);
            pkg.getEClassifiers().add(extInfoBase);
            pkg.getEClassifiers().add(usualGroupExtInfo);
            pkg.getEClassifiers().add(popupGroupExtInfo);
            pkg.getEClassifiers().add(pageGroupExtInfo);
            pkg.getEClassifiers().add(pagesGroupExtInfo);
            pkg.getEClassifiers().add(columnGroupExtInfo);
            pkg.getEClassifiers().add(commandBarExtInfo);
            pkg.getEClassifiers().add(buttonGroupExtInfo);
            pkg.getEClassifiers().add(labelDecorationExtInfo);
            pkg.getEClassifiers().add(dynamicListTableExtInfo);
            pkg.getEClassifiers().add(inputFieldExtInfo);
            pkg.getEClassifiers().add(contextMenu);
            pkg.getEClassifiers().add(extendedTooltip);
            pkg.getEClassifiers().add(selectedItemsActionsPanel);
            pkg.getEClassifiers().add(rowActionsPanel);
            pkg.getEClassifiers().add(formItem);
            pkg.getEClassifiers().add(group);
            pkg.getEClassifiers().add(commandHandler);
            pkg.getEClassifiers().add(handlerContainer);
            pkg.getEClassifiers().add(formCommandHandlerContainer);
            pkg.getEClassifiers().add(commandHandlerExtension);
            pkg.getEClassifiers().add(formExtensionCommandHandlerContainer);
            pkg.getEClassifiers().add(command);
            pkg.getEClassifiers().add(formCommand);
            pkg.getEClassifiers().add(formStandardCommand);
            pkg.getEClassifiers().add(button);
            pkg.getEClassifiers().add(formGroup);
            pkg.getEClassifiers().add(decoration);
            pkg.getEClassifiers().add(dataPath);
            pkg.getEClassifiers().add(formField);
            pkg.getEClassifiers().add(abstractFormAttribute);
            pkg.getEClassifiers().add(formAttribute);
            pkg.getEClassifiers().add(autoCommandBar);
        }

        private static EClass subExtInfo(EcoreFactory f, EClass base, String name)
        {
            EClass extInfo = f.createEClass();
            extInfo.setName(name);
            extInfo.getESuperTypes().add(base);
            return extInfo;
        }

        private static EEnum newEnum(EcoreFactory f, String name, String... literals)
        {
            EEnum eEnum = f.createEEnum();
            eEnum.setName(name);
            int value = 0;
            for (String literal : literals)
            {
                EEnumLiteral eLiteral = f.createEEnumLiteral();
                eLiteral.setName(literal);
                eLiteral.setLiteral(literal);
                eLiteral.setValue(value++);
                eEnum.getELiterals().add(eLiteral);
            }
            return eEnum;
        }

        private static void addString(EcoreFactory f, EClass owner, String name)
        {
            EAttribute attribute = f.createEAttribute();
            attribute.setName(name);
            attribute.setEType(EcorePackage.Literals.ESTRING);
            owner.getEStructuralFeatures().add(attribute);
        }

        private static void addInt(EcoreFactory f, EClass owner, String name)
        {
            EAttribute attribute = f.createEAttribute();
            attribute.setName(name);
            attribute.setEType(EcorePackage.Literals.EINT);
            owner.getEStructuralFeatures().add(attribute);
        }

        private static void addBoolean(EcoreFactory f, EClass owner, String name)
        {
            EAttribute attribute = f.createEAttribute();
            attribute.setName(name);
            attribute.setEType(EcorePackage.Literals.EBOOLEAN);
            owner.getEStructuralFeatures().add(attribute);
        }

        private static void addEnum(EcoreFactory f, EClass owner, String name, EEnum type)
        {
            EAttribute attribute = f.createEAttribute();
            attribute.setName(name);
            attribute.setEType(type);
            owner.getEStructuralFeatures().add(attribute);
        }

        private static EReference containment(EcoreFactory f, String name, EClass type, boolean many)
        {
            EReference reference = f.createEReference();
            reference.setName(name);
            reference.setEType(type);
            reference.setContainment(true);
            reference.setUpperBound(many ? -1 : 1);
            return reference;
        }

        /**
         * A containment the model keeps in memory but never writes - the layouter-only shape of
         * the real metamodel. TRANSIENT with {@code derived} left FALSE on purpose: that is how EDT
         * declares every computed form containment, so a check that asked only about
         * {@code isDerived()} would let all of these through.
         */
        private static EReference layouterContainment(EcoreFactory f, String name, EClass type,
            boolean many)
        {
            EReference reference = containment(f, name, type, many);
            reference.setTransient(true);
            return reference;
        }
    }

    @Test
    public void testEnforceContentFormCommandBarIdReachesTheFormThroughItsOwner()
    {
        // A top-level CommonForm carries its content through the same BasicForm 'form' reference an
        // owned form uses, so the caller can re-assert the id sentinel after fillDefaultReferences
        // without knowing anything about the content object. Issue #297.
        CommonForm commonForm = MdClassFactory.eINSTANCE.createCommonForm();
        EObject content = FormElementWriter.createContentForm(null, null, null, false);
        commonForm.eSet(MdClassPackage.Literals.BASIC_FORM__FORM, content);
        EObject bar = (EObject)content.eGet(feature(content, "autoCommandBar")); //$NON-NLS-1$
        // The BM integration resets the predefined bar's id to the model default.
        bar.eSet(feature(bar, "id"), Integer.valueOf(0)); //$NON-NLS-1$

        FormElementWriter.enforceContentFormCommandBarId(commonForm);

        assertEquals(Integer.valueOf(-1), bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testEnforceContentFormCommandBarIdToleratesAFormWithoutContent()
    {
        // The sentinel re-assert runs AFTER fillDefaultReferences and must tolerate a form whose
        // 'form' reference is not set - it reads the reference rather than assuming it, so it is a
        // no-op instead of an NPE. (Building the content itself is NOT best-effort: a form that
        // cannot get one fails the create, see createCommonFormContent.)
        CommonForm commonForm = MdClassFactory.eINSTANCE.createCommonForm();

        FormElementWriter.enforceContentFormCommandBarId(commonForm);

        assertNull(commonForm.eGet(MdClassPackage.Literals.BASIC_FORM__FORM));
    }

    @Test
    public void testACommonFormContentIsTheSameRenderableShapeAnOwnedFormGets()
    {
        // The whole point of issue #297: a standalone form must be built from the same content as an
        // owned one - flags, the vertical children group and the render-critical predefined command
        // bar with its -1 id - otherwise it renders empty and no member can attach to it.
        EObject content = FormElementWriter.createContentForm(null,
            MdClassFactory.eINSTANCE.createCommonForm(), null, false);

        assertNotNull(content);
        assertEquals("Form", content.eClass().getName()); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, content.eGet(feature(content, "autoTitle"))); //$NON-NLS-1$
        assertEquals("Vertical", literalOf(content, "group")); //$NON-NLS-1$ //$NON-NLS-2$
        EObject bar = (EObject)content.eGet(feature(content, "autoCommandBar")); //$NON-NLS-1$
        assertNotNull(bar);
        assertEquals(Integer.valueOf(-1), bar.eGet(feature(bar, "id"))); //$NON-NLS-1$
    }

    @Test
    public void testCreateCommonFormContentUndoesTheReferenceWhenTheFqnCannotBeGenerated()
    {
        // The content is linked to its form BEFORE the canonical FQN is known. When the generator
        // cannot produce one the create is refused - and the reference to the content that will
        // never be attached must be undone, or the surrounding transaction fails at commit with
        // "Failed to persist reference value" instead of with the actionable message. Issue #297,
        // the trap XdtoWriter already hit for the XDTO package content.
        CommonForm commonForm = MdClassFactory.eINSTANCE.createCommonForm();
        commonForm.setName("F"); //$NON-NLS-1$
        com._1c.g5.v8.bm.core.IBmTransaction tx =
            org.mockito.Mockito.mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator gen =
            org.mockito.Mockito.mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);

        try
        {
            FormElementWriter.createCommonFormContent(tx, commonForm, null, gen, null, false);
            fail("a form whose content FQN cannot be generated must not be reported as created"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("F")); //$NON-NLS-1$
        }

        assertNull("the form must NOT keep a reference to the unattached content", //$NON-NLS-1$
            commonForm.eGet(MdClassPackage.Literals.BASIC_FORM__FORM));
        org.mockito.Mockito.verify(tx, org.mockito.Mockito.never())
            .attachTopObject(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    // ---- attribute COLUMNS of a collection-typed form attribute (issue #295) ---------------------

    @Test
    public void testIsColumnToken()
    {
        assertTrue(FormElementWriter.isColumnToken("Column")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isColumnToken("columns")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isColumnToken("COLUMN")); //$NON-NLS-1$
        // kolonka / kolonki
        assertTrue(FormElementWriter.isColumnToken(fromCp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0430)));
        assertTrue(FormElementWriter.isColumnToken(fromCp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0438)));
        assertFalse(FormElementWriter.isColumnToken("Attribute")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isColumnToken(null));
        assertEquals(FormElementWriter.Kind.COLUMN, FormElementWriter.kindForToken("Column")); //$NON-NLS-1$
    }

    @Test
    public void testParseAttributeColumn()
    {
        FormMemberRef ref =
            FormElementWriter.parse("Catalog.Products.Form.ItemForm.Attribute.Rows.Column.Price"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("Catalog.Products.forms.ItemForm", ref.formPath); //$NON-NLS-1$
        assertEquals("Column", ref.kindToken); //$NON-NLS-1$
        assertEquals("Price", ref.name); //$NON-NLS-1$
        assertEquals("Rows", ref.ownerAttributeName); //$NON-NLS-1$
        assertTrue(ref.isAttributeColumn());
        // A column is NOT an item-level handler: half a dozen call sites branch on isItemLevel(), and
        // folding the column into itemName would silently reroute all of them.
        assertFalse(ref.isItemLevel());
        assertNull(ref.itemName);
        assertNull(ref.itemKindToken);
    }

    @Test
    public void testParseAttributeColumnRussianTokensAndCommonForm()
    {
        // "Реквизит" + "Колонка" on a CommonForm (the 2-segment form path shape).
        String attribute = fromCp(0x0420, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442);
        String column = fromCp(0x041a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0430);
        FormMemberRef ref =
            FormElementWriter.parse("CommonForm.Settings." + attribute + ".Rows." + column + ".Price"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNotNull(ref);
        assertEquals("CommonForm.Settings", ref.formPath); //$NON-NLS-1$
        assertEquals("Price", ref.name); //$NON-NLS-1$
        assertEquals("Rows", ref.ownerAttributeName); //$NON-NLS-1$
        assertTrue(ref.isAttributeColumn());
    }

    @Test
    public void testParseColumnOnlyOnAnAttribute()
    {
        // Only an ATTRIBUTE owns columns. A Field/Table "column" is part of the ITEM tree and is
        // addressed as an item, so this shape must NOT be parsed as a form member at all.
        assertNull(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Field.Rows.Column.Price")); //$NON-NLS-1$
        assertNull(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Table.Rows.Column.Price")); //$NON-NLS-1$
    }

    @Test
    public void testBareColumnFqnIsRefusedWithTheRightShape()
    {
        // 'Column' is a normal two-segment kind token, so parse() accepts '...Form.F.Column.Price'.
        // Without an owner it addresses nothing - and left alone it used to fall through to
        // findFormItem and hit a VISUAL ITEM named Price, editing/deleting the wrong element.
        FormMemberRef bare = FormElementWriter.parse("Catalog.Products.Form.ItemForm.Column.Price"); //$NON-NLS-1$
        assertNotNull(bare);
        assertFalse(bare.isAttributeColumn());
        String err = FormElementWriter.columnAddressingError(bare);
        assertNotNull("a bare Column FQN must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must show the owner-qualified shape", //$NON-NLS-1$
            err.contains("Attribute.<AttributeName>.Column.Price")); //$NON-NLS-1$

        // A well-formed column ref, and every other kind, pass untouched.
        assertNull(FormElementWriter.columnAddressingError(
            FormElementWriter.parse("Catalog.Products.Form.ItemForm.Attribute.Rows.Column.Price"))); //$NON-NLS-1$
        assertNull(FormElementWriter.columnAddressingError(
            FormElementWriter.parse("Catalog.Products.Form.ItemForm.Field.Price"))); //$NON-NLS-1$
        assertNull(FormElementWriter.columnAddressingError(null));
    }

    @Test
    public void testColumnHandlerFqnIsRefusedBeforeItReachesTheItemTree()
    {
        // The leaf kind here is Handler, so the bare-Column guard alone would pass this through -
        // and resolveHandlerContainer looks an item-level handler's owner up BY NAME for every
        // non-Command token, so the handler would be created/rebound/deleted on a visual item that
        // happens to share the column's name. Columns are form DATA and carry no events at all.
        FormMemberRef ref = FormElementWriter.parse(
            "Catalog.Products.Form.ItemForm.Column.Price.Handler.OnChange"); //$NON-NLS-1$
        assertNotNull(ref);
        assertEquals("Handler", ref.kindToken); //$NON-NLS-1$
        assertEquals("Column", ref.itemKindToken); //$NON-NLS-1$
        assertTrue("the shape parses as an ITEM-LEVEL handler", ref.isItemLevel()); //$NON-NLS-1$

        String err = FormElementWriter.columnAddressingError(ref);
        assertNotNull("a handler addressed on a Column must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must say a column has no handlers", //$NON-NLS-1$
            err.contains("no event handlers")); //$NON-NLS-1$
        assertTrue("and point at the ITEM that displays it", err.contains("Field.<ItemName>")); //$NON-NLS-1$

        // A handler on a real ITEM kind stays untouched.
        assertNull(FormElementWriter.columnAddressingError(FormElementWriter.parse(
            "Catalog.Products.Form.ItemForm.Field.Price.Handler.OnChange"))); //$NON-NLS-1$
        // ... and so does a well-formed COLUMN address.
        assertNull(FormElementWriter.columnAddressingError(FormElementWriter.parse(
            "Catalog.Products.Form.ItemForm.Attribute.Rows.Column.Price"))); //$NON-NLS-1$
    }

    @Test
    public void testParsePlainMemberHasNoOwnerAttribute()
    {
        // The new field must stay null for every pre-existing shape (a regression guard for the
        // ownerAttributeName-based branching).
        assertNull(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Attribute.A").ownerAttributeName); //$NON-NLS-1$
        assertNull(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Handler.OnOpen").ownerAttributeName); //$NON-NLS-1$
        assertNull(FormElementWriter.parse( //$NON-NLS-1$
            "Catalog.Products.Form.ItemForm.Field.Price.Handler.OnChange").ownerAttributeName); //$NON-NLS-1$
        assertFalse(FormElementWriter.parse("Catalog.Products.Form.ItemForm.Attribute.A").isAttributeColumn()); //$NON-NLS-1$
    }

    // ============ Showing a collection attribute's columns on the form (issue #295 review) ==========

    @Test
    public void testCreateFieldBindsToACollectionAttributeColumn()
    {
        // A ValueTable attribute could hold columns that NO form element could ever display: a dotted
        // dataPath was accepted only for a dynamic list or the main object attribute, so 'Rows.Price'
        // was refused and the data column stayed invisible.
        EObject form = newForm();
        newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceField", null, //$NON-NLS-1$
            "Rows.Price", null, null, false, null)); //$NON-NLS-1$
        EObject field = FormElementWriter.findFormItem(form, "PriceField"); //$NON-NLS-1$
        assertNotNull("the field bound to the column must exist", field); //$NON-NLS-1$
        EObject dataPath = (EObject)field.eGet(feature(field, "dataPath")); //$NON-NLS-1$
        assertEquals("Rows.Price must split into 2 segments", Arrays.asList("Rows", "Price"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            dataPath.eGet(feature(dataPath, "segments"))); //$NON-NLS-1$
    }

    @Test
    public void testAMainCollectionAttributeStillHasItsColumnsValidated()
    {
        // The column check used to hang off "neither a dynamic list nor the main object attribute",
        // so a collection attribute that ALSO carries main=true (a generated Object attribute retyped
        // to ValueTable) took the main shortcut: any tail was accepted and the field bound to a column
        // that does not exist (issue #295 review).
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Object", "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        rows.eSet(feature(rows, "main"), Boolean.TRUE); //$NON-NLS-1$

        String err = FormElementWriter.createMember(form, Kind.FIELD, "GhostOnMain", null, //$NON-NLS-1$
            "Object.NoSuchColumn", null, null, false, null); //$NON-NLS-1$
        assertNotNull("main must not switch off column validation on a collection", err); //$NON-NLS-1$
        assertTrue("the refusal must name the missing column", err.contains("NoSuchColumn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.findFormItem(form, "GhostOnMain")); //$NON-NLS-1$

        // ...and a column that DOES exist is still accepted on the very same attribute.
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceOnMain", null, //$NON-NLS-1$
            "Object.Price", null, null, false, null)); //$NON-NLS-1$
        assertEquals(Arrays.asList("Object", "Price"), segmentsOf(form, "PriceOnMain")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testAMainNonCollectionAttributeKeepsItsObjectSubAttributeShortcut()
    {
        // The other side of the same branch: the main OBJECT attribute's sub-attributes live outside
        // the form model, so a dotted path on it stays accepted unchecked.
        EObject form = newForm();
        EObject objectAttr = newObject(MODEL.formAttribute);
        objectAttr.eSet(feature(objectAttr, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        objectAttr.eSet(feature(objectAttr, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "attributes", objectAttr); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "NumberField", null, //$NON-NLS-1$
            "Object.Number", null, null, false, null)); //$NON-NLS-1$
    }

    @Test
    public void testCreateFieldRejectsAnUnknownColumnOnACollectionAttribute()
    {
        // Widening the dotted path must not widen it to ANY tail: a column that does not exist is
        // named, with the create_metadata address that would create it.
        EObject form = newForm();
        newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$

        String err = FormElementWriter.createMember(form, Kind.FIELD, "GhostField", null, //$NON-NLS-1$
            "Rows.NoSuchColumn", null, null, false, null); //$NON-NLS-1$
        assertNotNull("a nonexistent column must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must name the missing column", err.contains("NoSuchColumn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("and point at the tool that creates it", err.contains("create_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.findFormItem(form, "GhostField")); //$NON-NLS-1$
    }

    @Test
    public void testCreateTableOverACollectionAttributeTakesItsOwnColumns()
    {
        // A table bound to a ValueTable attribute has no tabular section behind it, so the metadata-
        // aware caller can supply no column names: they come from the ATTRIBUTE's own columns. And it
        // gets NO LineNumber column - an in-memory collection has no such field.
        EObject form = newForm();
        newCollectionAttribute(form, "Rows", "Price", "Qty"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertNull(FormElementWriter.createTable(form, "RowsTable", null, "Rows", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]));

        assertEquals("the column field must be bound to the attribute's column", //$NON-NLS-1$
            Arrays.asList("Rows", "Price"), segmentsOf(form, "RowsTablePrice")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(Arrays.asList("Rows", "Qty"), segmentsOf(form, "RowsTableQty")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull("a collection has no LineNumber field, so no column may address one", //$NON-NLS-1$
            FormElementWriter.findFormItem(form, "RowsTableLineNumber")); //$NON-NLS-1$
    }

    @Test
    public void testATableOnAScalarAttributeIsRefusedAndWritesNothing()
    {
        // The silent-success case: a bare dataPath naming an attribute that was never retyped to a
        // collection fell through to the tabular-section branch and reported SUCCESS while writing a
        // table whose only column addressed '<Attr>.LineNumber' - a field a form attribute does not
        // have (issue #295 review).
        EObject form = newForm();
        EObject plain = newObject(MODEL.formAttribute);
        plain.eSet(feature(plain, "name"), "Plain"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", plain); //$NON-NLS-1$

        String err = FormElementWriter.createTable(form, "PlainTable", null, "Plain", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]);

        assertNotNull("a table on a non-collection attribute must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must say how to fix it", err.contains("ValueTable")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("...and name the tool that does it", err.contains("modify_metadata")); //$NON-NLS-1$ //$NON-NLS-2$
        // Nothing was written: neither the table nor the bogus LineNumber column.
        assertNull("a refused table must leave no item behind", //$NON-NLS-1$
            FormElementWriter.findFormItem(form, "PlainTable")); //$NON-NLS-1$
        assertNull(FormElementWriter.findFormItem(form, "PlainTableLineNumber")); //$NON-NLS-1$
    }

    @Test
    public void testATableOnAnUnknownAttributeIsRefusedAndWritesNothing()
    {
        EObject form = newForm();
        String err = FormElementWriter.createTable(form, "GhostTable", null, "NoSuchAttr", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]);

        assertNotNull("a table on a nonexistent attribute must be refused", err); //$NON-NLS-1$
        assertTrue(err.contains("NoSuchAttr")); //$NON-NLS-1$
        assertNull(FormElementWriter.findFormItem(form, "GhostTable")); //$NON-NLS-1$
    }

    @Test
    public void testATableBoundInsideACollectionAttributeIsRefused()
    {
        // The dotted arm used to win for ANY dotted path, so 'Rows.Price' - a path INTO a collection -
        // was treated as a tabular section and produced a table on a column with an invented
        // 'Rows.Price.LineNumber' (issue #295 review, found by self-review before push).
        EObject form = newForm();
        newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$

        String err = FormElementWriter.createTable(form, "InsideTable", null, "Rows.Price", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]);

        assertNotNull("a table bound inside a collection attribute must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must point at the row source itself", err.contains("'Rows'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.findFormItem(form, "InsideTable")); //$NON-NLS-1$
        assertNull(FormElementWriter.findFormItem(form, "InsideTableLineNumber")); //$NON-NLS-1$
    }

    @Test
    public void testATabularSectionTableIsStillBoundThroughTheMainObjectAttribute()
    {
        // The legitimate dotted shape: the head IS a form attribute (the main object one), and it must
        // keep reaching the tabular-section arm.
        EObject form = newForm();
        EObject objectAttr = newObject(MODEL.formAttribute);
        objectAttr.eSet(feature(objectAttr, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        objectAttr.eSet(feature(objectAttr, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "attributes", objectAttr); //$NON-NLS-1$

        assertNull(FormElementWriter.createTable(form, "Goods", null, "Object.Goods", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.singletonList("Product"), null, null, false, new String[1])); //$NON-NLS-1$
        assertNotNull(FormElementWriter.findFormItem(form, "GoodsLineNumber")); //$NON-NLS-1$
    }

    @Test
    public void testItemsBoundBelowAnAttributeAreFound()
    {
        // What a retype to a collection would strand ABOVE the attribute: an existing field carrying
        // 'Object.Number' when 'Number' is not (and will not be) a column.
        EObject form = newForm();
        EObject objectAttr = newObject(MODEL.formAttribute);
        objectAttr.eSet(feature(objectAttr, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        objectAttr.eSet(feature(objectAttr, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(form, "attributes", objectAttr); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "NumberField", null, //$NON-NLS-1$
            "Object.Number", null, null, false, null)); //$NON-NLS-1$

        assertEquals("the field bound below the attribute must be reported", //$NON-NLS-1$
            Collections.singletonList("NumberField"), //$NON-NLS-1$
            FormElementWriter.itemsBoundBelowAttribute(objectAttr));

        // A field bound to the attribute ITSELF is untouched by a retype, so it is not reported.
        EObject plain = newObject(MODEL.formAttribute);
        plain.eSet(feature(plain, "name"), "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", plain); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceField", null, //$NON-NLS-1$
            "Price", null, null, false, null)); //$NON-NLS-1$
        assertTrue(FormElementWriter.itemsBoundBelowAttribute(plain).isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testItemsBoundBelowAColumnAreFoundFromTheFormRoot()
    {
        // A COLUMN's eContainer() is its owning ATTRIBUTE, not the form, so scanning from there found
        // no items at all and every column retype passed the guard (issue #295 review). The scan now
        // starts at the ROOT container.
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Product"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject column = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
        // A field bound two levels deep: Rows.Product.Description.
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "DeepField", null, //$NON-NLS-1$
            "Rows.Product", null, null, false, null)); //$NON-NLS-1$
        EObject deep = FormElementWriter.findFormItem(form, "DeepField"); //$NON-NLS-1$
        EObject path = (EObject)deep.eGet(feature(deep, "dataPath")); //$NON-NLS-1$
        ((List<String>)path.eGet(feature(path, "segments"))).add("Description"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("the item bound below the COLUMN must be found from the form root", //$NON-NLS-1$
            Collections.singletonList("DeepField"), //$NON-NLS-1$
            FormElementWriter.itemsBoundBelowAttribute(column));
    }

    @Test
    public void testAFieldCannotWalkPastAPrimitiveColumn()
    {
        // Validating only the FIRST tail segment (so 'Rows.Product.Description' works) opened the
        // other side: 'Rows.Price.Amount' was truncated to 'Price', passed the column check and was
        // written whole - a primitive column has no 'Amount' (issue #295 review).
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject price = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
        setPlatformType(price, "Number"); //$NON-NLS-1$

        String err = FormElementWriter.createMember(form, Kind.FIELD, "DeepOnPrimitive", null, //$NON-NLS-1$
            "Rows.Price.Amount", null, null, false, null); //$NON-NLS-1$
        assertNotNull("a path past a primitive column must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must name the column", err.contains("Price")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.findFormItem(form, "DeepOnPrimitive")); //$NON-NLS-1$

        // The column ITSELF still binds - the refusal is about continuing past it.
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceCell2", null, //$NON-NLS-1$
            "Rows.Price", null, null, false, null)); //$NON-NLS-1$
    }

    @Test
    public void testAFieldCannotWalkPastAColumnOfAnyMemberlessPlatformType()
    {
        // Terminality used to be a hand-written list of the four primitives, while the type builder had
        // grown ValueStorage and UUID: 'Rows.Id.Part' on a UUID column was accepted merely because the
        // column existed, and the field was written with a binding that resolves to nothing (issue #295
        // review). The question now goes to MetadataTypeBuilder - the place that decides which platform
        // types this tool builds at all - so the two cannot drift apart again. Both languages, because
        // the platform answers the type name in the configuration's own.
        String[] memberless = {"UUID", "ValueStorage", //$NON-NLS-1$ //$NON-NLS-2$
            MetadataLanguageUtils.cp(0x0423, 0x043d, 0x0438, 0x043a, 0x0430, 0x043b, 0x044c, 0x043d, 0x044b,
                0x0439, 0x0418, 0x0434, 0x0435, 0x043d, 0x0442, 0x0438, 0x0444, 0x0438, 0x043a, 0x0430,
                0x0442, 0x043e, 0x0440), // UnikalnyjIdentifikator
            MetadataLanguageUtils.cp(0x0421, 0x0442, 0x0440, 0x043e, 0x043a, 0x0430)}; // Stroka
        for (String typeName : memberless)
        {
            EObject form = newForm();
            EObject rows = newCollectionAttribute(form, "Rows", "Id"); //$NON-NLS-1$ //$NON-NLS-2$
            EObject id = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
            setPlatformType(id, typeName);

            String err = FormElementWriter.createMember(form, Kind.FIELD, "DeepOnOpaque", null, //$NON-NLS-1$
                "Rows.Id.Part", null, null, false, null); //$NON-NLS-1$
            assertNotNull("a path past a " + typeName + " column must be refused", err); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the refusal must name the column: " + err, err.contains("'Id'")); //$NON-NLS-1$ //$NON-NLS-2$
            assertNull(FormElementWriter.findFormItem(form, "DeepOnOpaque")); //$NON-NLS-1$

            // The column ITSELF still binds - the refusal is about continuing past it.
            assertNull(FormElementWriter.createMember(form, Kind.FIELD, "IdCell", null, //$NON-NLS-1$
                "Rows.Id", null, null, false, null)); //$NON-NLS-1$
        }
    }

    @Test
    public void testAFieldMayWalkPastANonPrimitiveColumn()
    {
        // OUTCOME 3 of NestedAddressing (MEMBERS_OUTSIDE_THIS_MODEL): a column whose type could carry
        // the tail keeps accepting a deeper path - its members live in metadata this writer cannot
        // read, so refusing on "unknown" would break a legitimate 'Rows.Product.Description'. Both
        // shapes that reach this outcome are asserted: a not-yet-typed column and a REFERENCE one.
        EObject form = newForm();
        newCollectionAttribute(form, "Rows", "Product"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull("an untyped column must not block a deeper path", //$NON-NLS-1$
            FormElementWriter.createMember(form, Kind.FIELD, "DeepOnRef", null, //$NON-NLS-1$
                "Rows.Product.Description", null, null, false, null)); //$NON-NLS-1$
        assertNotNull(FormElementWriter.findFormItem(form, "DeepOnRef")); //$NON-NLS-1$

        EObject typedForm = newForm();
        EObject typedRows = newCollectionAttribute(typedForm, "Rows", "Product"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject product = (EObject)((List<?>)typedRows.eGet(feature(typedRows, "columns"))).get(0); //$NON-NLS-1$
        setPlatformType(product, "CatalogRef.Catalog"); //$NON-NLS-1$
        assertNull("a REFERENCE column must not block a deeper path either", //$NON-NLS-1$
            FormElementWriter.createMember(typedForm, Kind.FIELD, "DeepOnTypedRef", null, //$NON-NLS-1$
                "Rows.Product.Description", null, null, false, null)); //$NON-NLS-1$
        assertNotNull(FormElementWriter.findFormItem(typedForm, "DeepOnTypedRef")); //$NON-NLS-1$
        assertEquals(FormElementWriter.NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL,
            FormElementWriter.nestedAddressingOf(product));
    }

    @Test
    public void testAFieldCannotWalkPastACollectionColumnBecauseAColumnOwnsNoColumns()
    {
        // OUTCOME 2 of NestedAddressing (MEMBERS_HAVE_NO_HOME) - the case a two-valued rule had no
        // room for. A ValueTable column is NOT terminal, so "not terminal => pass" accepted
        // 'Rows.Nested.Price' as soon as the column existed. But the members such a value implies are
        // COLUMNS, and the form metamodel puts `columns` on FormAttribute only - a FormAttributeColumn
        // owns none - so 'Price' can never be declared under 'Nested', and the binding is dead on
        // arrival (issue #295 review).
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Nested"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject nested = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
        setPlatformType(nested, "ValueTable"); //$NON-NLS-1$

        assertEquals("a collection COLUMN has members with nowhere to live", //$NON-NLS-1$
            FormElementWriter.NestedAddressing.MEMBERS_HAVE_NO_HOME,
            FormElementWriter.nestedAddressingOf(nested));
        String err = FormElementWriter.createMember(form, Kind.FIELD, "DeepOnNested", null, //$NON-NLS-1$
            "Rows.Nested.Price", null, null, false, null); //$NON-NLS-1$
        assertNotNull("a path past a collection column must be refused", err); //$NON-NLS-1$
        assertTrue("the refusal must name the column: " + err, err.contains("'Nested'")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("...and say WHY nothing can live under it: " + err, //$NON-NLS-1$
            err.contains("owns no") || err.contains("owns none")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.findFormItem(form, "DeepOnNested")); //$NON-NLS-1$

        // The OTHER side: the collection column as the FINAL segment stays addressable - the refusal
        // is about continuing PAST it, never about binding to it.
        assertNull("a field bound to the collection column itself must still be created", //$NON-NLS-1$
            FormElementWriter.createMember(form, Kind.FIELD, "NestedCell", null, //$NON-NLS-1$
                "Rows.Nested", null, null, false, null)); //$NON-NLS-1$
        assertNotNull(FormElementWriter.findFormItem(form, "NestedCell")); //$NON-NLS-1$

        // ...and the same ValueTable type on an ATTRIBUTE, which DOES own columns, keeps its address
        // space: the outcome is decided by the metamodel, not by the type name.
        assertEquals("a collection ATTRIBUTE owns columns, so members can be declared under it", //$NON-NLS-1$
            FormElementWriter.NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL,
            FormElementWriter.nestedAddressingOf(rows));
    }

    @Test
    public void testACompositeColumnStaysAddressableThroughItsReferenceHalf()
    {
        // The refusals fire only when EVERY declared type is provably dead. A column typed
        // {ValueTable, CatalogRef.Catalog} can still resolve 'Description' through its reference half,
        // so widening the guard to "any collection type" would have been a false refusal - the exact
        // inversion this branch has had to undo four times.
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Mixed"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject mixed = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
        setPlatformTypes(mixed, "ValueTable", "CatalogRef.Catalog"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(FormElementWriter.NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL,
            FormElementWriter.nestedAddressingOf(mixed));
        assertNull("a composite carrying a reference must keep the deeper path", //$NON-NLS-1$
            FormElementWriter.createMember(form, Kind.FIELD, "DeepOnMixed", null, //$NON-NLS-1$
                "Rows.Mixed.Description", null, null, false, null)); //$NON-NLS-1$

        // ...while {ValueTable, String} - both halves dead - is refused, and as the COLLECTION case,
        // because "no members at all" is only true when EVERY type is memberless.
        EObject deadRows = newCollectionAttribute(form, "Dead", "Both"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject both = (EObject)((List<?>)deadRows.eGet(feature(deadRows, "columns"))).get(0); //$NON-NLS-1$
        setPlatformTypes(both, "ValueTable", "String"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(FormElementWriter.NestedAddressing.MEMBERS_HAVE_NO_HOME,
            FormElementWriter.nestedAddressingOf(both));
    }

    @Test
    public void testEveryNestedAddressingOutcomeIsDecidedExplicitly()
    {
        // The point of naming the outcomes: there is no third default left. Walking values() means a
        // constant added later and not answered raises here instead of silently reading as "allowed",
        // which is exactly how the collection case slipped through the two-valued rule.
        int refusals = 0;
        for (FormElementWriter.NestedAddressing addressing : FormElementWriter.NestedAddressing.values())
        {
            String message = FormElementWriter.nestedAddressingError(addressing,
                "Rows.Col.Tail", "Rows", "Col"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (addressing == FormElementWriter.NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL)
            {
                assertNull("an addressable continuation must not be refused", message); //$NON-NLS-1$
                continue;
            }
            refusals++;
            assertNotNull("outcome " + addressing + " must answer with a refusal", message); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue("the refusal must name the column (" + addressing + "): " + message, //$NON-NLS-1$ //$NON-NLS-2$
                message.contains("'Col'")); //$NON-NLS-1$
            assertTrue("the refusal must be actionable (" + addressing + "): " + message, //$NON-NLS-1$ //$NON-NLS-2$
                message.contains("dataPath")); //$NON-NLS-1$
        }
        assertEquals("exactly two of the three outcomes refuse", 2, refusals); //$NON-NLS-1$
    }

    @Test
    public void testATableBoundToTheAttributeIsFoundAsARowConsumer()
    {
        // What blocks a retype AWAY from a collection even when it has no columns: a table that needs
        // its rows. The create path already refuses to build a table on a scalar, so the edit path
        // must refuse to turn one into that (issue #295 review).
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows"); //$NON-NLS-1$
        assertNull(FormElementWriter.createTable(form, "RowsTable", null, "Rows", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]));

        assertEquals("the table bound to the attribute must be reported", //$NON-NLS-1$
            Collections.singletonList("RowsTable"), //$NON-NLS-1$
            FormElementWriter.rowConsumersBoundToAttribute(rows));

        // A FIELD bound to the attribute itself is not a row consumer - it must not block a retype.
        EObject plain = newObject(MODEL.formAttribute);
        plain.eSet(feature(plain, "name"), "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", plain); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceField2", null, //$NON-NLS-1$
            "Price", null, null, false, null)); //$NON-NLS-1$
        assertTrue(FormElementWriter.rowConsumersBoundToAttribute(plain).isEmpty());
    }

    @Test
    public void testARowConsumerIsMatchedByAddressNotByLeafName()
    {
        // The name conflict: a COLUMN 'Price' inside 'Rows', and a SEPARATE top-level collection
        // attribute also called 'Price' shown by a table. Matching the leaf name against a
        // one-segment data path made the column answer for that table and refused a legitimate
        // column retype (issue #295 review).
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject column = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
        EObject sameNamedAttribute = newCollectionAttribute(form, "Price"); //$NON-NLS-1$
        assertNull(FormElementWriter.createTable(form, "PriceTable", null, "Price", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]));

        // The table consumes the ATTRIBUTE's rows...
        assertEquals(Collections.singletonList("PriceTable"), //$NON-NLS-1$
            FormElementWriter.rowConsumersBoundToAttribute(sameNamedAttribute));
        // ...and NOT the column's: the column is addressed 'Rows.Price'.
        assertTrue("a same-named column must not answer for the attribute's table", //$NON-NLS-1$
            FormElementWriter.rowConsumersBoundToAttribute(column).isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testATableBoundToAColumnIsStillFoundForThatColumn()
    {
        // The other side of addressing by path: a table bound to 'Rows.Price' DOES consume that
        // column's rows, and the leaf-name match (one segment only) could never have seen it.
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject column = (EObject)((List<?>)rows.eGet(feature(rows, "columns"))).get(0); //$NON-NLS-1$
        EObject table = newObject(MODEL.table);
        table.eSet(feature(table, "name"), "NestedTable"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject path = newObject(modelClass("DataPath")); //$NON-NLS-1$
        ((List<String>)path.eGet(feature(path, "segments"))).add("Rows"); //$NON-NLS-1$ //$NON-NLS-2$
        ((List<String>)path.eGet(feature(path, "segments"))).add("Price"); //$NON-NLS-1$ //$NON-NLS-2$
        table.eSet(feature(table, "dataPath"), path); //$NON-NLS-1$
        addTo(form, "items", table); //$NON-NLS-1$

        assertEquals("a table bound to the COLUMN's path must be found for it", //$NON-NLS-1$
            Collections.singletonList("NestedTable"), //$NON-NLS-1$
            FormElementWriter.rowConsumersBoundToAttribute(column));
    }

    /** Gives {@code member} a value type of the named platform type (primitive or no-qualifier). */
    private static void setPlatformType(EObject member, String typeName)
    {
        setPlatformTypes(member, typeName);
    }

    /** Gives {@code member} a COMPOSITE value type of the named platform types, in order. */
    @SuppressWarnings("unchecked")
    private static void setPlatformTypes(EObject member, String... typeNames)
    {
        EObject typeDescription = newObject(modelClass("TypeDescription")); //$NON-NLS-1$
        for (String typeName : typeNames)
        {
            com._1c.g5.v8.dt.mcore.Type type =
                com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createType();
            type.setName(typeName);
            ((List<EObject>)typeDescription.eGet(feature(typeDescription, "types"))).add(type); //$NON-NLS-1$
        }
        member.eSet(feature(member, "valueType"), typeDescription); //$NON-NLS-1$
    }

    @Test
    public void testTheOrphanScanStopsAtItsOwnForm()
    {
        // getRootContainer climbed PAST the content form (a Form is contained by its BasicForm) into
        // the owner, so the scan reached the owner's OTHER forms: a field named 'Object.Number' on a
        // neighbouring form refused a retype here (issue #295 review). Both forms are put under one
        // container, the way an owner holds them.
        EObject owner = newObject(modelClass("FormOwner")); //$NON-NLS-1$
        EObject thisForm = newForm();
        EObject otherForm = newForm();
        addTo(owner, "forms", thisForm); //$NON-NLS-1$
        addTo(owner, "forms", otherForm); //$NON-NLS-1$

        EObject attr = newObject(MODEL.formAttribute);
        attr.eSet(feature(attr, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        attr.eSet(feature(attr, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(thisForm, "attributes", attr); //$NON-NLS-1$

        // The NEIGHBOUR carries the very path the guard looks for.
        EObject strangerAttr = newObject(MODEL.formAttribute);
        strangerAttr.eSet(feature(strangerAttr, "name"), "Object"); //$NON-NLS-1$ //$NON-NLS-2$
        strangerAttr.eSet(feature(strangerAttr, "main"), Boolean.TRUE); //$NON-NLS-1$
        addTo(otherForm, "attributes", strangerAttr); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(otherForm, Kind.FIELD, "StrangerField", null, //$NON-NLS-1$
            "Object.Number", null, null, false, null)); //$NON-NLS-1$

        assertTrue("a field on a NEIGHBOURING form must not block this retype", //$NON-NLS-1$
            FormElementWriter.itemsBoundBelowAttribute(attr).isEmpty());

        // ...and the same path on THIS form still does.
        assertNull(FormElementWriter.createMember(thisForm, Kind.FIELD, "OwnField", null, //$NON-NLS-1$
            "Object.Number", null, null, false, null)); //$NON-NLS-1$
        assertEquals(Collections.singletonList("OwnField"), //$NON-NLS-1$
            FormElementWriter.itemsBoundBelowAttribute(attr));
    }

    @Test
    public void testAnItemBoundToAnExistingColumnIsNotReported()
    {
        // Collection-to-collection: the column exists, so the field keeps resolving and must not block.
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceCell", null, //$NON-NLS-1$
            "Rows.Price", null, null, false, null)); //$NON-NLS-1$

        assertTrue("an item bound to a real column is not orphaned", //$NON-NLS-1$
            FormElementWriter.itemsBoundBelowAttribute(rows).isEmpty());
    }

    @Test
    public void testATableOnADynamicListGetsNoInventedColumns()
    {
        // A dynamic list's columns are its query fields (EDT fills them) and it has no LineNumber, so
        // the table is created EMPTY instead of carrying a column that addresses nothing.
        EObject form = newForm();
        EObject list = newObject(MODEL.formAttribute);
        list.eSet(feature(list, "name"), "List"); //$NON-NLS-1$ //$NON-NLS-2$
        list.eSet(feature(list, "extInfo"), newObject(modelClass("DynamicListExtInfo"))); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "attributes", list); //$NON-NLS-1$

        assertNull(FormElementWriter.createTable(form, "ListTable", null, "List", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.emptyList(), null, null, false, new String[1]));
        assertNotNull(FormElementWriter.findFormItem(form, "ListTable")); //$NON-NLS-1$
        assertNull("a dynamic list has no LineNumber field to bind a column to", //$NON-NLS-1$
            FormElementWriter.findFormItem(form, "ListTableLineNumber")); //$NON-NLS-1$
    }

    @Test
    public void testDynamicListColumnRegistersUseAlwaysPathExactlyOnce()
    {
        EObject form = newForm();
        EObject list = newDynamicListAttribute(form, "List"); //$NON-NLS-1$

        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "RefColumn1", null, //$NON-NLS-1$
            "List.Ref", null, null, false, null)); //$NON-NLS-1$
        EObject firstItem = FormElementWriter.findFormItem(form, "RefColumn1"); //$NON-NLS-1$
        EObject firstItemPath = (EObject)firstItem.eGet(feature(firstItem, "dataPath")); //$NON-NLS-1$
        List<EObject> registered = useAlwaysPaths(list);
        assertEquals(1, registered.size());
        assertEquals(Arrays.asList("List", "Ref"), pathSegments(registered.get(0))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotSame("the attribute must own a copy, not the field's contained path", //$NON-NLS-1$
            firstItemPath, registered.get(0));

        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "RefColumn2", null, //$NON-NLS-1$
            "List.Ref", null, null, false, null)); //$NON-NLS-1$
        assertEquals("an equal path must not be registered twice", 1, useAlwaysPaths(list).size()); //$NON-NLS-1$
    }

    @Test
    public void testNonDynamicListPathDoesNotRegisterUseAlways()
    {
        EObject form = newForm();
        EObject rows = newCollectionAttribute(form, "Rows", "Price"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "PriceColumn", null, //$NON-NLS-1$
            "Rows.Price", null, null, false, null)); //$NON-NLS-1$

        assertTrue("a collection attribute must not receive a dynamic-list registration", //$NON-NLS-1$
            useAlwaysPaths(rows).isEmpty());
    }

    @Test
    public void testRemovingLastDynamicListPathUserPrunesRegistration()
    {
        EObject form = newForm();
        EObject list = newDynamicListAttribute(form, "List"); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "RefColumn1", null, //$NON-NLS-1$
            "List.Ref", null, null, false, null)); //$NON-NLS-1$
        assertNull(FormElementWriter.createMember(form, Kind.FIELD, "RefColumn2", null, //$NON-NLS-1$
            "List.Ref", null, null, false, null)); //$NON-NLS-1$
        EObject first = FormElementWriter.findFormItem(form, "RefColumn1"); //$NON-NLS-1$
        EObject second = FormElementWriter.findFormItem(form, "RefColumn2"); //$NON-NLS-1$

        FormElementWriter.removeFormMember(form, first);
        assertEquals("the other field still needs the registration", 1, useAlwaysPaths(list).size()); //$NON-NLS-1$
        FormElementWriter.removeFormMember(form, second);
        assertTrue("the last removal must prune the stale registration", useAlwaysPaths(list).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testASurvivorBoundInAnInactiveLanguageKeepsTheRegistration()
    {
        // Real form model: the survivor's legacy binding stores English and Russian (Описание), the
        // Russian one active. It still shows List.Description, so deleting the other item must not
        // drop that field's registration.
        com._1c.g5.v8.dt.form.model.FormFactory factory = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        com._1c.g5.v8.dt.form.model.Form form = factory.createForm();
        com._1c.g5.v8.dt.form.model.FormAttribute list = factory.createFormAttribute();
        list.setName("List"); //$NON-NLS-1$
        list.setExtInfo(factory.createDynamicListExtInfo());
        form.getAttributes().add(list);
        list.getNotDefaultUseAlwaysAttributes().add(typedDataPath(factory, "List", "Description")); //$NON-NLS-1$ //$NON-NLS-2$

        com._1c.g5.v8.dt.form.model.FormField deleted = factory.createFormField();
        deleted.setName("Description1"); //$NON-NLS-1$
        deleted.setDataPath(typedDataPath(factory, "List", "Description")); //$NON-NLS-1$ //$NON-NLS-2$
        form.getItems().add(deleted);
        com._1c.g5.v8.dt.form.model.FormField survivor = factory.createFormField();
        survivor.setName("Description2"); //$NON-NLS-1$
        com._1c.g5.v8.dt.form.model.MultiLanguageDataPath legacy = factory.createMultiLanguageDataPath();
        legacy.getPaths().add(typedDataPath(factory, "List", "Description")); //$NON-NLS-1$ //$NON-NLS-2$
        legacy.getPaths().add(typedDataPath(factory, "List", "Описание")); //$NON-NLS-1$ //$NON-NLS-2$
        legacy.setActiveLanguage(1);
        survivor.setDataPath(legacy);
        form.getItems().add(survivor);

        FormElementWriter.removeFormMember(form, deleted);
        assertEquals("the survivor still shows the field", 1, list.getNotDefaultUseAlwaysAttributes().size()); //$NON-NLS-1$
        assertSame(survivor, FormElementWriter.itemBoundTo(form, Arrays.asList("List", "Description"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static com._1c.g5.v8.dt.form.model.DataPath typedDataPath(
        com._1c.g5.v8.dt.form.model.FormFactory factory, String... segments)
    {
        com._1c.g5.v8.dt.form.model.DataPath path = factory.createDataPath();
        path.getSegments().addAll(Arrays.asList(segments));
        return path;
    }

    @Test
    public void testTabularSectionTableKeepsItsLineNumberColumn()
    {
        // The other side of the same branch: a tabular-section table is unchanged.
        EObject form = newForm();
        assertNull(FormElementWriter.createTable(form, "Goods", null, "Object.Goods", //$NON-NLS-1$ //$NON-NLS-2$
            Collections.singletonList("Product"), null, null, false, new String[1])); //$NON-NLS-1$
        assertNotNull(FormElementWriter.findFormItem(form, "GoodsLineNumber")); //$NON-NLS-1$
        assertNotNull(FormElementWriter.findFormItem(form, "GoodsProduct")); //$NON-NLS-1$
    }

    @Test
    public void testMainTableResolutionErrorAnswersBeforeTheWrite()
    {
        // The wording used to live only inside the write callback, so an unresolvable main table was
        // answered AFTER the destructive prompt. Exposed as a pre-check the caller runs first.
        String err = FormElementWriter.mainTableResolutionError(null, "Catalog.NoSuchObject"); //$NON-NLS-1$
        assertNotNull("an unresolvable main table must be refusable before the write", err); //$NON-NLS-1$
        assertTrue(err.contains("Cannot resolve the main table")); //$NON-NLS-1$
        assertTrue(err.contains("Catalog.NoSuchObject")); //$NON-NLS-1$
        // Nothing requested - nothing to refuse.
        assertNull(FormElementWriter.mainTableResolutionError(null, null));
        assertNull(FormElementWriter.mainTableResolutionError(null, "")); //$NON-NLS-1$
    }

    /** The dot-split segments of the item named {@code itemName}, or {@code null} when it is absent. */
    private static List<?> segmentsOf(EObject form, String itemName)
    {
        EObject item = FormElementWriter.findFormItem(form, itemName);
        if (item == null)
        {
            return null;
        }
        EObject dataPath = (EObject)item.eGet(feature(item, "dataPath")); //$NON-NLS-1$
        return (List<?>)dataPath.eGet(feature(dataPath, "segments")); //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked")
    private static List<EObject> useAlwaysPaths(EObject attribute)
    {
        return (List<EObject>)attribute.eGet(feature(attribute, "notDefaultUseAlwaysAttributes")); //$NON-NLS-1$
    }

    @SuppressWarnings("unchecked")
    private static List<String> pathSegments(EObject dataPath)
    {
        return (List<String>)dataPath.eGet(feature(dataPath, "segments")); //$NON-NLS-1$
    }

    private static EObject newDynamicListAttribute(EObject form, String name)
    {
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), name); //$NON-NLS-1$
        setFormLikeValueType(attribute, "DynamicList"); //$NON-NLS-1$
        attribute.eSet(feature(attribute, "extInfo"), //$NON-NLS-1$
            newObject(modelClass("DynamicListExtInfo"))); //$NON-NLS-1$
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        return attribute;
    }

    /**
     * Adds a ValueTable form attribute named {@code name} carrying {@code columnNames}. The value type
     * is a REAL mcore {@code Type} named ValueTable, because the collection check reads it through
     * {@code McoreUtil}, not through the raw EMF feature.
     */
    @SuppressWarnings("unchecked")
    private static EObject newCollectionAttribute(EObject form, String name, String... columnNames)
    {
        EObject attribute = newObject(MODEL.formAttribute);
        attribute.eSet(feature(attribute, "name"), name); //$NON-NLS-1$
        EObject typeDescription = newObject(modelClass("TypeDescription")); //$NON-NLS-1$
        com._1c.g5.v8.dt.mcore.Type valueTable = com._1c.g5.v8.dt.mcore.McoreFactory.eINSTANCE.createType();
        valueTable.setName("ValueTable"); //$NON-NLS-1$
        ((List<EObject>)typeDescription.eGet(feature(typeDescription, "types"))).add(valueTable); //$NON-NLS-1$
        attribute.eSet(feature(attribute, "valueType"), typeDescription); //$NON-NLS-1$
        for (String columnName : columnNames)
        {
            EObject column = newObject(modelClass("FormAttributeColumn")); //$NON-NLS-1$
            column.eSet(feature(column, "name"), columnName); //$NON-NLS-1$
            ((List<EObject>)attribute.eGet(feature(attribute, "columns"))).add(column); //$NON-NLS-1$
        }
        addTo(form, "attributes", attribute); //$NON-NLS-1$
        return attribute;
    }

    @Test
    public void testPluralKindTokensAreAcceptedInBothLanguages()
    {
        // The bilingual alias catalogue the object filter advertises (MetadataTypeUtils' nested
        // kinds) accepts the SINGULAR and the PLURAL of every form kind, in both languages. This
        // parser accepted only a subset, so an advertised address like
        // '...Form.ItemForm.Fields.Price' resolved the element by NAME and was then rejected on its
        // KIND - a real field reported as objectsNotFound. Every advertised spelling must parse.
        assertEquals(Kind.ATTRIBUTE, FormElementWriter.kindForToken("attributes")); //$NON-NLS-1$
        assertEquals(Kind.ATTRIBUTE, FormElementWriter.kindForToken("\u0440\u0435\u043A\u0432\u0438\u0437\u0438\u0442\u044B")); //$NON-NLS-1$
        assertEquals(Kind.COMMAND, FormElementWriter.kindForToken("commands")); //$NON-NLS-1$
        assertEquals(Kind.COMMAND, FormElementWriter.kindForToken("\u043A\u043E\u043C\u0430\u043D\u0434\u044B")); //$NON-NLS-1$
        assertEquals(Kind.GROUP, FormElementWriter.kindForToken("groups")); //$NON-NLS-1$
        assertEquals(Kind.GROUP, FormElementWriter.kindForToken("\u0433\u0440\u0443\u043F\u043F\u044B")); //$NON-NLS-1$
        assertEquals(Kind.DECORATION, FormElementWriter.kindForToken("decorations")); //$NON-NLS-1$
        assertEquals(Kind.DECORATION, FormElementWriter.kindForToken("\u0434\u0435\u043A\u043E\u0440\u0430\u0446\u0438\u0438")); //$NON-NLS-1$
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken("fields")); //$NON-NLS-1$
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken("\u043F\u043E\u043B\u044F")); //$NON-NLS-1$
        assertEquals(Kind.BUTTON, FormElementWriter.kindForToken("buttons")); //$NON-NLS-1$
        assertEquals(Kind.BUTTON, FormElementWriter.kindForToken("\u043A\u043D\u043E\u043F\u043A\u0438")); //$NON-NLS-1$
        assertEquals(Kind.TABLE, FormElementWriter.kindForToken("tables")); //$NON-NLS-1$
        assertEquals(Kind.TABLE, FormElementWriter.kindForToken("\u0442\u0430\u0431\u043B\u0438\u0446\u044B")); //$NON-NLS-1$
        // Case must not matter either - a location renders these capitalized.
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken("Fields")); //$NON-NLS-1$
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken("\u041F\u043E\u043B\u044F")); //$NON-NLS-1$
    }

    @Test
    public void testHandlerAndFormTokensAcceptBothNumbersAndBothLanguages()
    {
        // Same defect as the visual kinds' plurals, one token over: the alias catalogue publishes
        // Handler/Handlers and both Russian numbers, but this predicate carried its own two
        // literals. So '...Form.F.Handlers.OnCreateAtServer' was not parsed as a handler at all -
        // it fell through to an ordinary member, and a real handler was reported missing.
        assertTrue(FormElementWriter.isHandlerToken("Handler")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isHandlerToken("handlers")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isHandlerToken("\u043E\u0431\u0440\u0430\u0431\u043E\u0442\u0447\u0438\u043A")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isHandlerToken("\u043E\u0431\u0440\u0430\u0431\u043E\u0442\u0447\u0438\u043A\u0438")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isHandlerToken("Handlerz")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isHandlerToken(null));

        // The FORM token has the same shape and the same failure mode, so it is pinned here too.
        assertTrue(FormElementWriter.isFormToken("Form")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isFormToken("Forms")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isFormToken("\u0444\u043E\u0440\u043C\u0430")); //$NON-NLS-1$
        assertTrue(FormElementWriter.isFormToken("\u0444\u043E\u0440\u043C\u044B")); //$NON-NLS-1$
        assertFalse(FormElementWriter.isFormToken("Formz")); //$NON-NLS-1$

        // And the parse path really uses them: a handler addressed with the PLURAL token must come
        // back as a handler reference, at form level and at item level alike.
        FormElementWriter.FormMemberRef formLevel =
            FormElementWriter.parse("Catalog.C.Forms.ItemForm.Handlers.OnCreateAtServer"); //$NON-NLS-1$
        assertNotNull("a plural handler token must still parse", formLevel); //$NON-NLS-1$
        assertTrue(FormElementWriter.isHandlerToken(formLevel.kindToken));
        assertEquals("OnCreateAtServer", formLevel.name); //$NON-NLS-1$

        FormElementWriter.FormMemberRef itemLevel =
            FormElementWriter.parse("Catalog.C.Forms.ItemForm.Fields.Code.Handlers.OnChange"); //$NON-NLS-1$
        assertNotNull("an item-level plural handler token must parse as item-level", itemLevel); //$NON-NLS-1$
        assertTrue(itemLevel.isItemLevel());
        assertEquals("Code", itemLevel.itemName); //$NON-NLS-1$
        assertEquals(Kind.FIELD, FormElementWriter.kindForToken(itemLevel.itemKindToken));
    }

    // ============ the by-name item search walks PERSISTED containments only (issue #350) ============

    @Test
    public void testFindFormItemStillFindsEveryAuthoredItem()
    {
        // The "other side" of the narrowing: what the search found before it must still find. The
        // authored items sit at three depths - form root, a nested group, and the group's field -
        // and each is reached over a PERSISTED containment, so none of them may be lost.
        GhostModel model = new GhostModel();

        assertSame("a root-level item must still resolve", model.panel, //$NON-NLS-1$
            FormElementWriter.findFormItem(model.form, "Panel")); //$NON-NLS-1$
        assertSame("a nested item must still resolve", model.price, //$NON-NLS-1$
            FormElementWriter.findFormItem(model.form, "Price")); //$NON-NLS-1$
        assertSame("the search stays case-insensitive", model.price, //$NON-NLS-1$
            FormElementWriter.findFormItem(model.form, "pRiCe")); //$NON-NLS-1$
        assertSame("an item under the persisted auto command bar must still resolve", model.barButton, //$NON-NLS-1$
            FormElementWriter.findFormItem(model.form, "BarButton")); //$NON-NLS-1$
    }

    @Test
    public void testFindFormItemNeverReadsAComputedContainment()
    {
        // The defect: the walk used eContents(), which EMF builds over EVERY containment of the
        // EClass - derived and transient included - and evaluates each one (eIsSet, then eGet). In
        // the form metamodel those are not empty slots but computations: on an EDT 2026.2 catalog
        // item form the root alone answered three of them with the whole BSL ContextDef, the 22
        // inferred standard commands and the global command-source marker - none of it authored,
        // none of it written to Form.form, and all of it rebuilt on every findItem call.
        GhostModel model = new GhostModel();

        // A MISS forces the whole tree to be walked - the worst case for the traversal.
        assertNull(FormElementWriter.findFormItem(model.form, "NoSuchItem")); //$NON-NLS-1$

        // 1. The computed branch is not entered: its items are not addressable...
        assertNull("an item under a transient containment must not be found", //$NON-NLS-1$
            FormElementWriter.findFormItem(model.form, "RootGhost")); //$NON-NLS-1$
        assertNull("...nor under a derived one, at any depth", //$NON-NLS-1$
            FormElementWriter.findFormItem(model.form, "NestedGhost")); //$NON-NLS-1$

        // 2. ...and, the part a "was it found?" assertion cannot show, it is never READ. Asking the
        // feature AFTER eGet would leave 1. green while the model had already been computed, which
        // is the whole cost being removed here. Counted on both objects, so a check that only covers
        // the root cannot pass.
        assertEquals("the form's computed containment must never be evaluated", //$NON-NLS-1$
            0, model.form.reads);
        assertEquals("nor a descendant's", 0, model.panel.reads); //$NON-NLS-1$
    }

    @Test
    public void testFindUniqueFormItemIgnoresAComputedNamesake()
    {
        // findUniqueFormItem walks the same tree to REJECT an ambiguous name. Over eContents() a
        // computed namesake made the count 2, so a legitimate, uniquely-named authored item was
        // refused with "ambiguous" - the strict resolver's failure mode is worse than the loose
        // one's. Over persisted containments only the authored item is a candidate.
        GhostModel model = new GhostModel();

        assertSame("a computed namesake must not make an authored item ambiguous", model.price, //$NON-NLS-1$
            FormElementWriter.findUniqueFormItem(model.form, "Price")); //$NON-NLS-1$
        assertEquals(0, model.form.reads);
    }

    @Test
    public void testFindUniqueFormItemStillRejectsTwoAuthoredNamesakes()
    {
        // ...while a genuine collision between two PERSISTED items must still be refused: the
        // narrowing removes computed candidates, not the ambiguity check itself.
        GhostModel model = new GhostModel();
        EObject duplicate = new DynamicEObjectImpl(model.field);
        duplicate.eSet(model.field.getEStructuralFeature("name"), "Price"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(model.form, "items", duplicate); //$NON-NLS-1$

        try
        {
            FormElementWriter.findUniqueFormItem(model.form, "Price"); //$NON-NLS-1$
            fail("two authored items with the same name must still be reported as ambiguous"); //$NON-NLS-1$
        }
        catch (RuntimeException expected)
        {
            assertTrue(expected.getMessage().contains("ambiguous")); //$NON-NLS-1$
        }
    }

    /**
     * A dynamic EMF object whose {@code ghostItems} containment behaves like a real derived /
     * transient form feature: it is not stored, it MATERIALIZES its value on read, and it answers
     * {@code eIsSet} without consulting any storage. Every read is counted, so a test can assert the
     * traversal never asked - which a "was the ghost found?" assertion alone cannot show, since a
     * walk that reads the feature and then discards the result looks identical from outside.
     */
    private static final class ComputingEObject extends DynamicEObjectImpl
    {
        private final EReference computed;
        private final List<EObject> materialized = new ArrayList<>();
        int reads;

        ComputingEObject(EClass eClass, EReference computed)
        {
            super(eClass);
            this.computed = computed;
        }

        @Override
        public Object eGet(EStructuralFeature feature, boolean resolve, boolean coreType)
        {
            if (feature == computed)
            {
                reads++;
                return new EcoreEList.UnmodifiableEList<EObject>(this, computed, materialized.size(),
                    materialized.toArray());
            }
            return super.eGet(feature, resolve, coreType);
        }

        @Override
        public boolean eIsSet(EStructuralFeature feature)
        {
            if (feature == computed)
            {
                // A derived feature computes to answer this too - hence it counts as a read.
                reads++;
                return !materialized.isEmpty();
            }
            return super.eIsSet(feature);
        }
    }

    /**
     * A form-shaped dynamic model in which the authored tree and a COMPUTED branch hang off the same
     * objects, mirroring the real metamodel: {@code items} / {@code autoCommandBar} are persisted,
     * while {@code ghostItems} stands for {@code FormStandardCommandSource.commands} and the
     * layouter-only command bars. The form's ghost is TRANSIENT (the shape EDT really uses, with
     * {@code derived=false}) and the nested group's is DERIVED, so neither flag can be dropped from
     * the check without a test noticing. One ghost deliberately shares the name of an authored item,
     * so the ambiguity verdict is exercised as well.
     */
    private static final class GhostModel
    {
        final EClass field;
        final ComputingEObject form;
        final ComputingEObject panel;
        final EObject price;
        final EObject barButton;

        GhostModel()
        {
            EcoreFactory f = EcoreFactory.eINSTANCE;
            EPackage pkg = f.createEPackage();
            pkg.setName("formghost"); //$NON-NLS-1$
            pkg.setNsPrefix("formghost"); //$NON-NLS-1$
            pkg.setNsURI("http://ditrix.com/test/formlike-ghost"); //$NON-NLS-1$

            EClass formItem = f.createEClass();
            formItem.setName("FormItem"); //$NON-NLS-1$
            formItem.setAbstract(true);
            EAttribute name = f.createEAttribute();
            name.setName("name"); //$NON-NLS-1$
            name.setEType(EcorePackage.Literals.ESTRING);
            formItem.getEStructuralFeatures().add(name);

            field = f.createEClass();
            field.setName("FormField"); //$NON-NLS-1$
            field.getESuperTypes().add(formItem);

            EClass autoCommandBar = f.createEClass();
            autoCommandBar.setName("AutoCommandBar"); //$NON-NLS-1$
            autoCommandBar.getESuperTypes().add(formItem);
            autoCommandBar.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$

            EClass formGroup = f.createEClass();
            formGroup.setName("FormGroup"); //$NON-NLS-1$
            formGroup.getESuperTypes().add(formItem);
            formGroup.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$
            // DERIVED here, TRANSIENT on the form below: the two flags are separate, and a check
            // that asked about only one would still let the other branch through.
            EReference groupGhost = computedContainment(f, "ghostItems", formItem, true, false); //$NON-NLS-1$
            formGroup.getEStructuralFeatures().add(groupGhost);

            EClass formClass = f.createEClass();
            formClass.setName("Form"); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(
                containment(f, "autoCommandBar", autoCommandBar, false)); //$NON-NLS-1$
            // TRANSIENT with derived=false - the shape every computed containment the live EDT form
            // root answers with actually has (formContext, commands, commandPanelGlobalCommandSource).
            EReference formGhost = computedContainment(f, "ghostItems", formItem, false, true); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(formGhost);

            pkg.getEClassifiers().add(formItem);
            pkg.getEClassifiers().add(field);
            pkg.getEClassifiers().add(autoCommandBar);
            pkg.getEClassifiers().add(formGroup);
            pkg.getEClassifiers().add(formClass);

            form = new ComputingEObject(formClass, formGhost);
            panel = new ComputingEObject(formGroup, groupGhost);
            setName(panel, "Panel"); //$NON-NLS-1$
            addTo(form, "items", panel); //$NON-NLS-1$
            price = new DynamicEObjectImpl(field);
            setName(price, "Price"); //$NON-NLS-1$
            addTo(panel, "items", price); //$NON-NLS-1$

            // The persisted auto command bar: the writer creates items under it, so it is the proof
            // that the narrowing is about COMPUTED features, not about "anything outside items".
            EObject bar = new DynamicEObjectImpl(autoCommandBar);
            setName(bar, "FormCommandBar"); //$NON-NLS-1$
            form.eSet(formClass.getEStructuralFeature("autoCommandBar"), bar); //$NON-NLS-1$
            barButton = new DynamicEObjectImpl(field);
            setName(barButton, "BarButton"); //$NON-NLS-1$
            addTo(bar, "items", barButton); //$NON-NLS-1$

            // The computed branch: reachable ONLY through the transient / derived containments.
            form.materialized.add(namedItem(field, "RootGhost")); //$NON-NLS-1$
            // ...including one that shadows an authored name, so an over-wide walk reports ambiguity.
            form.materialized.add(namedItem(field, "Price")); //$NON-NLS-1$
            panel.materialized.add(namedItem(field, "NestedGhost")); //$NON-NLS-1$
        }

        private static EObject namedItem(EClass eClass, String itemName)
        {
            EObject item = new DynamicEObjectImpl(eClass);
            setName(item, itemName);
            return item;
        }

        private static void setName(EObject item, String itemName)
        {
            item.eSet(item.eClass().getEStructuralFeature("name"), itemName); //$NON-NLS-1$
        }

        private static EReference containment(EcoreFactory f, String featureName, EClass type,
            boolean many)
        {
            EReference reference = f.createEReference();
            reference.setName(featureName);
            reference.setEType(type);
            reference.setContainment(true);
            reference.setUpperBound(many ? -1 : 1);
            return reference;
        }

        /** A containment EMF computes instead of storing, flagged the way the caller asks. */
        private static EReference computedContainment(EcoreFactory f, String featureName, EClass type,
            boolean derived, boolean isTransient)
        {
            EReference reference = containment(f, featureName, type, true);
            reference.setDerived(derived);
            reference.setTransient(isTransient);
            reference.setVolatile(true);
            return reference;
        }
    }

    // ============ the retype guards scan PERSISTED descendants only (issue #350) ============

    @Test
    public void testRetypeGuardStillSeesEveryAuthoredBinding()
    {
        // The side that must not move. This guard scans for a FEATURE (a bound dataPath), not for a
        // kind, so it may not be narrowed to the form-item tree: a data path also sits on unnamed
        // property holders, and a FormItem-filtered walk would drop them silently. The column
        // exemption (a path whose next segment IS a column is legitimate) must survive too.
        RetypeGuardModel model = new RetypeGuardModel();

        assertEquals("both authored bindings, in metamodel order, and nothing else", //$NON-NLS-1$
            Arrays.asList("QtyField", "PropertyHolder"), //$NON-NLS-1$ //$NON-NLS-2$
            FormElementWriter.itemsBoundBelowAttribute(model.rows));
    }

    @Test
    public void testRetypeGuardIgnoresBindingsUnderAComputedContainment()
    {
        // A path only a computed containment leads to is not authored: it never reaches Form.form
        // and is recomputed after any edit, so passing it over cannot leave a dangling binding in
        // the saved file - which is the only thing this guard exists to prevent. Refusing on it
        // would hand the caller an error they cannot act on, since the by-name resolver no longer
        // addresses that element at all.
        RetypeGuardModel model = new RetypeGuardModel();

        assertFalse("a binding under a computed containment must not block the retype", //$NON-NLS-1$
            FormElementWriter.itemsBoundBelowAttribute(model.rows).contains("GhostField")); //$NON-NLS-1$
        assertEquals("and the computed containment must not even be read", //$NON-NLS-1$
            0, model.form.reads);
    }

    @Test
    public void testRowConsumerGuardStillSeesTheAuthoredTable()
    {
        RetypeGuardModel model = new RetypeGuardModel();

        assertEquals(Collections.singletonList("RowsTable"), //$NON-NLS-1$
            FormElementWriter.rowConsumersBoundToAttribute(model.rows));
    }

    @Test
    public void testRowConsumerGuardIgnoresAComputedTable()
    {
        RetypeGuardModel model = new RetypeGuardModel();

        assertFalse("a computed table does not consume the attribute's authored rows", //$NON-NLS-1$
            FormElementWriter.rowConsumersBoundToAttribute(model.rows).contains("GhostTable")); //$NON-NLS-1$
        assertEquals(0, model.form.reads);
    }

    /**
     * A form-shaped dynamic model for the two retype guards: a {@code Rows} attribute with one
     * {@code Price} column, and bindings of every shape the scan has to judge - one below the
     * attribute at a NON-column segment (blocks), one at the column itself (legitimate), one on a
     * plain object that is not a {@code FormItem} at all (blocks, and pins that the walk is not
     * type-filtered), a {@code Table} bound to the attribute itself (a row consumer), and the same
     * two offenders hanging off a TRANSIENT containment, reachable no other way.
     */
    private static final class RetypeGuardModel
    {
        final ComputingEObject form;
        final EObject rows;

        RetypeGuardModel()
        {
            EcoreFactory f = EcoreFactory.eINSTANCE;
            EPackage pkg = f.createEPackage();
            pkg.setName("formretype"); //$NON-NLS-1$
            pkg.setNsPrefix("formretype"); //$NON-NLS-1$
            pkg.setNsURI("http://ditrix.com/test/formlike-retype"); //$NON-NLS-1$

            EClass dataPath = f.createEClass();
            dataPath.setName("DataPath"); //$NON-NLS-1$
            EAttribute segments = f.createEAttribute();
            segments.setName("segments"); //$NON-NLS-1$
            segments.setEType(EcorePackage.Literals.ESTRING);
            segments.setUpperBound(-1);
            dataPath.getEStructuralFeatures().add(segments);

            EClass formItem = f.createEClass();
            formItem.setName("FormItem"); //$NON-NLS-1$
            formItem.setAbstract(true);
            addName(f, formItem);
            formItem.getEStructuralFeatures().add(containment(f, "dataPath", dataPath, false)); //$NON-NLS-1$

            EClass formField = f.createEClass();
            formField.setName("FormField"); //$NON-NLS-1$
            formField.getESuperTypes().add(formItem);

            EClass table = f.createEClass();
            table.setName("Table"); //$NON-NLS-1$
            table.getESuperTypes().add(formItem);

            EClass formGroup = f.createEClass();
            formGroup.setName("FormGroup"); //$NON-NLS-1$
            formGroup.getESuperTypes().add(formItem);
            formGroup.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$

            // NOT a FormItem, yet it carries a bound data path - the shape a form-item-filtered walk
            // would lose.
            EClass propertyHolder = f.createEClass();
            propertyHolder.setName("PropertyHolder"); //$NON-NLS-1$
            addName(f, propertyHolder);
            propertyHolder.getEStructuralFeatures().add(containment(f, "dataPath", dataPath, false)); //$NON-NLS-1$

            EClass column = f.createEClass();
            column.setName("FormAttributeColumn"); //$NON-NLS-1$
            addName(f, column);

            EClass attribute = f.createEClass();
            attribute.setName("FormAttribute"); //$NON-NLS-1$
            addName(f, attribute);
            attribute.getEStructuralFeatures().add(containment(f, "columns", column, true)); //$NON-NLS-1$

            // Declaration order IS traversal order, so the expected result lists are deterministic.
            EClass formClass = f.createEClass();
            formClass.setName("Form"); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(containment(f, "items", formItem, true)); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(containment(f, "attributes", attribute, true)); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(
                containment(f, "holders", propertyHolder, true)); //$NON-NLS-1$
            EReference ghost = computedContainment(f, "ghostItems", formItem, false, true); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(ghost);

            pkg.getEClassifiers().add(dataPath);
            pkg.getEClassifiers().add(formItem);
            pkg.getEClassifiers().add(formField);
            pkg.getEClassifiers().add(table);
            pkg.getEClassifiers().add(formGroup);
            pkg.getEClassifiers().add(propertyHolder);
            pkg.getEClassifiers().add(column);
            pkg.getEClassifiers().add(attribute);
            pkg.getEClassifiers().add(formClass);

            form = new ComputingEObject(formClass, ghost);

            EObject group = new DynamicEObjectImpl(formGroup);
            setNameOf(group, "Grp"); //$NON-NLS-1$
            addTo(form, "items", group); //$NON-NLS-1$
            addTo(group, "items", bound(formField, "QtyField", dataPath, "Rows", "Qty")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            // Bound AT the column - a legitimate path that must stay unreported.
            addTo(group, "items", bound(formField, "PriceField", dataPath, "Rows", "Price")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            addTo(form, "items", bound(table, "RowsTable", dataPath, "Rows")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            rows = new DynamicEObjectImpl(attribute);
            setNameOf(rows, "Rows"); //$NON-NLS-1$
            EObject price = new DynamicEObjectImpl(column);
            setNameOf(price, "Price"); //$NON-NLS-1$
            addTo(rows, "columns", price); //$NON-NLS-1$
            addTo(form, "attributes", rows); //$NON-NLS-1$

            addTo(form, "holders", //$NON-NLS-1$
                bound(propertyHolder, "PropertyHolder", dataPath, "Rows", "HolderPath")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

            // Reachable ONLY through the transient containment.
            form.materialized.add(bound(formField, "GhostField", dataPath, "Rows", "GhostQty")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            form.materialized.add(bound(table, "GhostTable", dataPath, "Rows")); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** An object of {@code eClass} named {@code name} and bound to the given path segments. */
        private static EObject bound(EClass eClass, String name, EClass dataPathClass,
            String... pathSegments)
        {
            EObject object = new DynamicEObjectImpl(eClass);
            setNameOf(object, name);
            EObject path = new DynamicEObjectImpl(dataPathClass);
            @SuppressWarnings("unchecked")
            List<String> values =
                (List<String>)path.eGet(dataPathClass.getEStructuralFeature("segments")); //$NON-NLS-1$
            values.addAll(Arrays.asList(pathSegments));
            object.eSet(object.eClass().getEStructuralFeature("dataPath"), path); //$NON-NLS-1$
            return object;
        }

        private static void setNameOf(EObject object, String name)
        {
            object.eSet(object.eClass().getEStructuralFeature("name"), name); //$NON-NLS-1$
        }

        private static void addName(EcoreFactory f, EClass owner)
        {
            EAttribute name = f.createEAttribute();
            name.setName("name"); //$NON-NLS-1$
            name.setEType(EcorePackage.Literals.ESTRING);
            owner.getEStructuralFeatures().add(name);
        }

        private static EReference containment(EcoreFactory f, String featureName, EClass type,
            boolean many)
        {
            EReference reference = f.createEReference();
            reference.setName(featureName);
            reference.setEType(type);
            reference.setContainment(true);
            reference.setUpperBound(many ? -1 : 1);
            return reference;
        }

        private static EReference computedContainment(EcoreFactory f, String featureName, EClass type,
            boolean derived, boolean isTransient)
        {
            EReference reference = containment(f, featureName, type, true);
            reference.setDerived(derived);
            reference.setTransient(isTransient);
            reference.setVolatile(true);
            return reference;
        }
    }

    // ============ the form-attribute <extInfo> its VALUE TYPE decides (issue #369) ============
    //
    // Nine platform value types pair with a concrete FormAttributeExtInfo. Setting the value type
    // without it leaves the attribute half-built - which is exactly what "ValueList is not created"
    // looked like from the outside. The matrix below walks EVERY one of the nine, so a category
    // added to (or mis-spelled in) the writer's map cannot pass unnoticed.

    /** Every value-type category that pairs with an ext-info, and the EClass it must produce. */
    private static final String[][] EXT_INFO_MATRIX = {
        {"DynamicList", "DynamicListExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"ValueList", "ValueListExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Planner", "PlannerExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"SpreadsheetDocument", "SpreadsheetDocumentExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Chart", "ChartExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Dendrogram", "DendrogramExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"GanttChart", "GanttChartExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"GeographicalSchema", "GeographicalSchemaExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        // The platform TYPE says Schema, its ext-info EClass says Scheme. Pinned because a
        // "corrected" spelling on either side silently produces an attribute with no ext-info.
        {"GraphicalSchema", "GraphicalSchemeExtInfo"}}; //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void testEveryExtInfoBearingValueTypeGetsItsExtInfo()
    {
        for (String[] pair : EXT_INFO_MATRIX)
        {
            AttrModel model = new AttrModel();
            setValueType(model.attribute, pair[0]);

            String applied = FormElementWriter.syncAttributeExtInfo(model.form, model.attribute);

            assertEquals("value type " + pair[0], pair[1], applied); //$NON-NLS-1$
            EObject extInfo = (EObject)model.attribute.eGet(feature(model.attribute, "extInfo")); //$NON-NLS-1$
            assertNotNull("value type " + pair[0] + " must carry an extInfo", extInfo); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(pair[1], extInfo.eClass().getName());
        }
    }

    @Test
    public void testValueListAlsoGetsTheEmptyItemValueType()
    {
        // The designer writes <itemValueType/> - an EMPTY TypeDescription, i.e. "items of any type".
        // Production .form files carry it, so an MCP-authored ValueList must too.
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "ValueList"); //$NON-NLS-1$

        FormElementWriter.syncAttributeExtInfo(model.form, model.attribute);

        EObject extInfo = (EObject)model.attribute.eGet(feature(model.attribute, "extInfo")); //$NON-NLS-1$
        Object itemValueType = extInfo.eGet(feature(extInfo, "itemValueType")); //$NON-NLS-1$
        assertTrue("a ValueList's itemValueType must be a TypeDescription, not left unset", //$NON-NLS-1$
            itemValueType instanceof TypeDescription);
        assertTrue("and it must be EMPTY (any item type), like the designer's", //$NON-NLS-1$
            ((TypeDescription)itemValueType).getTypes().isEmpty());
    }

    @Test
    public void testAPlainValueTypeGetsNoExtInfo()
    {
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "String"); //$NON-NLS-1$

        assertNull(FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
        assertNull(model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testRetypingAwayFromAnExtInfoTypeCLEARSTheStaleExtInfo()
    {
        // Keeping the previous type's ext-info is a silent inconsistency EDT serialization rejects;
        // the platform's own setExtInfo clears it, so this does too.
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "ValueList"); //$NON-NLS-1$
        FormElementWriter.syncAttributeExtInfo(model.form, model.attribute);
        assertNotNull(model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$

        setValueType(model.attribute, "String"); //$NON-NLS-1$
        assertNull(FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
        assertNull("a stale ValueListExtInfo must not survive a retype to String", //$NON-NLS-1$
            model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testRetypingBetweenExtInfoTypesREPLACESTheExtInfo()
    {
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "ValueList"); //$NON-NLS-1$
        FormElementWriter.syncAttributeExtInfo(model.form, model.attribute);

        setValueType(model.attribute, "Chart"); //$NON-NLS-1$
        assertEquals("ChartExtInfo", //$NON-NLS-1$
            FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
        assertEquals("ChartExtInfo", ((EObject)model.attribute.eGet( //$NON-NLS-1$
            feature(model.attribute, "extInfo"))).eClass().getName()); //$NON-NLS-1$
    }

    @Test
    public void testResyncingTheSameValueTypeKeepsTheSAMEExtInfoInstance()
    {
        // Re-creating it on every write would drop whatever the ext-info already holds (a dynamic
        // list's query text lives there), so an unchanged category must be a no-op.
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "ValueList"); //$NON-NLS-1$
        FormElementWriter.syncAttributeExtInfo(model.form, model.attribute);
        Object first = model.attribute.eGet(feature(model.attribute, "extInfo")); //$NON-NLS-1$

        FormElementWriter.syncAttributeExtInfo(model.form, model.attribute);

        assertSame(first, model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testACompositeValueTypeGetsNoExtInfo()
    {
        // The platform's precondition is types.size() == 1: a composite attribute takes none.
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "ValueList", "String"); //$NON-NLS-1$ //$NON-NLS-2$

        assertNull(FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
        assertNull(model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testAReferenceValueTypeIsClassifiedByItsCATEGORY()
    {
        // CatalogRef.Goods -> category CatalogRef, which pairs with nothing. The category (the name
        // up to the first dot) is what the platform switches on, not the whole name.
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "CatalogRef.Goods"); //$NON-NLS-1$

        assertNull(FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
    }

    @Test
    public void testAnAttributeCOLUMNIsANoOp()
    {
        // A FormAttributeColumn carries a valueType but no extInfo feature - the form metamodel puts
        // extInfo on FormAttribute only. The sync must tolerate that, not fail on it.
        AttrModel model = new AttrModel();
        setValueType(model.column, "ValueList"); //$NON-NLS-1$

        assertNull(FormElementWriter.syncAttributeExtInfo(model.form, model.column));
    }

    @Test
    public void testAnUnknownExtInfoClassifierLeavesTheAttributeAlone()
    {
        // A form EPackage that does not know the classifier (an older platform) must degrade to
        // "no ext-info", the way the platform itself does for an unknown category - never throw.
        AttrModel model = new AttrModel(false);
        setValueType(model.attribute, "ValueList"); //$NON-NLS-1$

        assertNull(FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
        assertNull(model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testAnUnavailableClassifierCLEARSTheStaleExtInfoRatherThanKeepingIt()
    {
        // The nastier half of the same case: the slot is NOT empty. setExtInfoClassifier is
        // best-effort, so on a platform whose form EPackage lacks the NEW classifier it does nothing
        // at all - and reading the slot back then answers the PREVIOUS type's holder. Reporting that
        // as the new pairing would persist a value-type/ext-info mismatch under a success, so the
        // result is verified and an un-creatable slot is cleared instead.
        AttrModel model = new AttrModel();
        setValueType(model.attribute, "ValueList"); //$NON-NLS-1$
        assertEquals("ValueListExtInfo", //$NON-NLS-1$
            FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));

        model.dropClassifier("ChartExtInfo"); //$NON-NLS-1$
        setValueType(model.attribute, "Chart"); //$NON-NLS-1$

        assertNull("an ext-info that cannot be created must not be reported as one that was", //$NON-NLS-1$
            FormElementWriter.syncAttributeExtInfo(model.form, model.attribute));
        assertNull("and the PREVIOUS type's holder must not survive - it describes a type the " //$NON-NLS-1$
            + "attribute no longer has", model.attribute.eGet(feature(model.attribute, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testAnUnavailableItemClassifierCLEARSTheStaleExtInfoToo()
    {
        // The same guarantee on the item side - syncItemExtInfo shares the replacement path.
        ItemModel model = new ItemModel("Decoration", DECORATION_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("Label"); //$NON-NLS-1$
        assertEquals("LabelDecorationExtInfo", //$NON-NLS-1$
            FormElementWriter.syncItemExtInfo(model.form, model.item, null));

        model.dropClassifier("PictureDecorationExtInfo"); //$NON-NLS-1$
        model.setType("Picture"); //$NON-NLS-1$

        assertNull(FormElementWriter.syncItemExtInfo(model.form, model.item, null));
        assertNull("a Picture decoration must not keep the LabelDecorationExtInfo", //$NON-NLS-1$
            model.item.eGet(feature(model.item, "extInfo"))); //$NON-NLS-1$
    }

    // ============ the form-ITEM <extInfo> its TYPE decides (issue #369) ============
    //
    // A form item's `type` is a CLASSIFIER: it decides which concrete extInfo EClass applies. Setting
    // it without re-pairing the extInfo left the item reading back as its new type while its nested
    // holder still described the old one - a Picture decoration carrying a LabelDecorationExtInfo.
    // The matrices below walk every literal of all four typed item kinds.

    /** Every ManagedFormFieldType literal that pairs with an extInfo, and the EClass it produces. */
    private static final String[][] FIELD_EXT_INFO_MATRIX = {
        {"InputField", "InputFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"LabelField", "LabelFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"CheckBoxField", "CheckBoxFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"CalendarField", "CalendarFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"ChartField", "ChartFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"DendrogramField", "DendrogramFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"FormattedDocumentField", "FormattedDocFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"GanttChartField", "GanttChartFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        // The four pairings whose two sides are different words - each is the platform's own, and a
        // "corrected" spelling on either side silently produces a field with no extInfo.
        {"GeographicalSchemaField", "GeographicalMapFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"GraphicalSchemaField", "FlowchartFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"HTMLDocumentField", "HtmlFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"PictureField", "ImageFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"ProgressBarField", "ProgressBarFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"RadioButtonField", "RadioButtonsFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"SpreadsheetDocumentField", "SpreadSheetDocFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"TextDocumentField", "TextDocFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"TrackBarField", "TrackBarFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"PlannerField", "PlannerFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"PeriodField", "PeriodFieldExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"PDFDocumentField", "PDFDocumentFieldExtInfo"}}; //$NON-NLS-1$ //$NON-NLS-2$

    /** Every ManagedFormGroupType literal; a null second slot means "pairs with no extInfo". */
    private static final String[][] GROUP_EXT_INFO_MATRIX = {
        {"UsualGroup", "UsualGroupExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Pages", "PagesGroupExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Page", "PageGroupExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"CommandBar", "CommandBarExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"ButtonGroup", "ButtonGroupExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Popup", "PopupGroupExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"ColumnGroup", "ColumnGroupExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        // The five the platform's createGroupExtInfo has no case for.
        {"ContextMenu", null}, //$NON-NLS-1$
        {"AutoCommandBar", null}, //$NON-NLS-1$
        {"Navigator", null}, //$NON-NLS-1$
        {"RowActionsPanel", null}, //$NON-NLS-1$
        {"SelectedItemsActionsPanel", null}}; //$NON-NLS-1$

    private static final String[][] DECORATION_EXT_INFO_MATRIX = {
        {"Label", "LabelDecorationExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"Picture", "PictureDecorationExtInfo"}}; //$NON-NLS-1$ //$NON-NLS-2$

    private static final String[][] ADDITION_EXT_INFO_MATRIX = {
        {"SearchStringAddition", "SearchStringAdditionExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"ViewStatusAddition", "ViewStatusAdditionExtInfo"}, //$NON-NLS-1$ //$NON-NLS-2$
        {"SearchControlAddition", "SearchControlAdditionExtInfo"}}; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * An {@code ExtendedTooltip} extends {@code Decoration} with no features of its own, so a
     * dispatch on the EClass NAME alone answers "not my kind" for the tooltip that hangs off nearly
     * every visual item. Its node is pinned to {@code LabelDecorationExtInfo} by CLASS, not by type:
     * the platform's decoration check overrides the type switch with an instanceof, and refuses to
     * retype a tooltip at all.
     */
    @Test
    public void testAnExtendedTooltipIsDispatchedAsTheDecorationItIs()
    {
        EObject form = newForm();
        EObject field = addNamedItem(form, "FormField", "PriceField"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject tooltip = newObject(modelClass("ExtendedTooltip")); //$NON-NLS-1$
        field.eSet(feature(field, "extendedTooltip"), tooltip); //$NON-NLS-1$
        setLiteral(tooltip, "type", "Label"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("ExtendedTooltip", tooltip.eClass().getName()); //$NON-NLS-1$
        assertTrue("an ExtendedTooltip IS a Decoration, so its type decides its node", //$NON-NLS-1$
            FormElementWriter.kindDecidesExtInfo(tooltip));
        assertEquals("LabelDecorationExtInfo", //$NON-NLS-1$
            FormElementWriter.expectedExtInfoClassifier(tooltip));

        // Even typed Picture - which the platform rejects outright - the tooltip still calls for the
        // LABEL node, so a correct node is never reported stale over a type the form should not have.
        setLiteral(tooltip, "type", "Picture"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("LabelDecorationExtInfo", //$NON-NLS-1$
            FormElementWriter.expectedExtInfoClassifier(tooltip));

        // A plain decoration, by contrast, does follow its type.
        EObject decoration = addNamedItem(form, "Decoration", "Logo"); //$NON-NLS-1$ //$NON-NLS-2$
        setLiteral(decoration, "type", "Picture"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("PictureDecorationExtInfo", //$NON-NLS-1$
            FormElementWriter.expectedExtInfoClassifier(decoration));

        // A Button pairs with no ext-info at all, and the widened dispatch still says so.
        assertFalse("a Button is no kind whose type decides a node", //$NON-NLS-1$
            FormElementWriter.kindDecidesExtInfo(addNamedItem(form, "Button", "Go"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A {@code Table} is a {@code DataItem} - a SIBLING of {@code FormField}, not a subclass, and
     * nothing in the metamodel subclasses FormField at all. Dispatching on the hierarchy must
     * therefore not start demanding a field node from a table: a table's ext-info follows its data
     * path and is legitimately absent on most real ones.
     */
    @Test
    public void testATableIsNotDraggedIntoTheFieldDispatchByTheHierarchy()
    {
        EObject form = newForm();
        EObject table = addNamedItem(form, "Table", "Goods"); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("a Table is no kind whose type decides its ext-info", //$NON-NLS-1$
            FormElementWriter.kindDecidesExtInfo(table));
        assertNull("nothing is expected of it, so a table carrying no node is not a defect", //$NON-NLS-1$
            FormElementWriter.expectedExtInfoClassifier(table));
    }

    @Test
    public void testEveryFieldTypeGetsItsExtInfo()
    {
        assertItemMatrix("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
    }

    @Test
    public void testEveryGroupTypeGetsItsExtInfoOrNone()
    {
        assertItemMatrix(ITEM_ECLASS_GROUP, GROUP_EXT_INFO_MATRIX);
    }

    @Test
    public void testEveryDecorationTypeGetsItsExtInfo()
    {
        assertItemMatrix("Decoration", DECORATION_EXT_INFO_MATRIX); //$NON-NLS-1$
    }

    @Test
    public void testEveryAdditionTypeGetsItsExtInfo()
    {
        assertItemMatrix("Addition", ADDITION_EXT_INFO_MATRIX); //$NON-NLS-1$
    }

    // ============ the sizes EDT requires to be positive (issue #1050) ============
    //
    // A retyped field gets a bare EMF ext-info whose width / height are 0, which EDT's per-class
    // validators reject ("The value must be greater than zero"). These run on the SHIPPED form model,
    // because the synthetic matrix above has no size features to default.

    /** Sets an enum attribute of a REAL (generated) model object: it takes the Java enum constant, not the EEnumLiteral. */
    private static void setRealLiteral(EObject object, String featureName, String literal)
    {
        EAttribute attribute = (EAttribute)feature(object, featureName);
        EEnum eEnum = (EEnum)attribute.getEAttributeType();
        object.eSet(attribute, eEnum.getEEnumLiteralByLiteral(literal).getInstance());
    }

    /** A real FormField typed {@code fromType}, carrying a fresh ext-info of {@code fromExtInfo}. */
    private static EObject realFieldWithExtInfo(EObject form, String fromType, String fromExtInfo)
    {
        EObject field = realFormObject("FormField", "F"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", field); //$NON-NLS-1$
        setRealLiteral(field, "type", fromType); //$NON-NLS-1$
        EClass extInfoClass = (EClass)realFormPackage().getEClassifier(fromExtInfo);
        field.eSet(feature(field, "extInfo"), realFormPackage().getEFactoryInstance().create(extInfoClass)); //$NON-NLS-1$
        return field;
    }

    private static int intOf(EObject owner, String featureName)
    {
        return ((Integer)owner.eGet(feature(owner, featureName))).intValue();
    }

    @Test
    public void testRetypingAnInputFieldToHtmlGivesEdtsDefaultSize()
    {
        EObject form = FormElementWriter.createContentForm(null, null, null, false);
        EObject field = realFieldWithExtInfo(form, "InputField", "InputFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        setRealLiteral(field, "type", "HTMLDocumentField"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> defaults = new ArrayList<>();

        String applied = FormElementWriter.syncItemExtInfo(form, field, null, defaults);

        assertEquals("HtmlFieldExtInfo", applied); //$NON-NLS-1$
        EObject extInfo = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
        assertEquals(50, intOf(extInfo, "width")); //$NON-NLS-1$
        assertEquals(10, intOf(extInfo, "height")); //$NON-NLS-1$
        assertEquals(List.of("width=50", "height=10"), defaults); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("nothing EDT validates is left at zero", //$NON-NLS-1$
            FormFieldExtInfoDefaults.nonPositiveRequired(extInfo).isEmpty());
    }

    @Test
    public void testTheDefaultsOfEveryValidatedFieldTypeMatchEdtsFactory()
    {
        // type -> {ext-info, then feature=value pairs EDT's FormObjectFactory.newXxxFieldExtInfo sets}.
        String[][] expected = {
            {"HTMLDocumentField", "HtmlFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"SpreadsheetDocumentField", "SpreadSheetDocFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"TextDocumentField", "TextDocFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"ChartField", "ChartFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"GanttChartField", "GanttChartFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"DendrogramField", "DendrogramFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"GraphicalSchemaField", "FlowchartFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"GeographicalSchemaField", "GeographicalMapFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"FormattedDocumentField", "FormattedDocFieldExtInfo", "width=50", "height=10"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {"PDFDocumentField", "PDFDocumentFieldExtInfo", "width=50", "height=10", "scale=100", "currentPageNumber=1"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            {"CalendarField", "CalendarFieldExtInfo", "width=16", "height=9", "widthInMonths=1", "heightInMonths=1"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            {"ProgressBarField", "ProgressBarFieldExtInfo", "width=32", "height=1", "maxValue=100"}, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            {"TrackBarField", "TrackBarFieldExtInfo", "width=32", "height=2", "maxValue=100", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                "step=1", "largeStep=10", "markingStep=5"}}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] row : expected)
        {
            EObject form = FormElementWriter.createContentForm(null, null, null, false);
            EObject field = realFieldWithExtInfo(form, "InputField", "InputFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
            setRealLiteral(field, "type", row[0]); //$NON-NLS-1$
            List<String> defaults = new ArrayList<>();

            assertEquals(row[0], row[1], FormElementWriter.syncItemExtInfo(form, field, null, defaults));

            assertEquals(row[0], Arrays.asList(row).subList(2, row.length), defaults);
            EObject extInfo = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
            for (String pair : defaults)
            {
                String[] kv = pair.split("="); //$NON-NLS-1$
                assertEquals(row[0] + " " + kv[0], Integer.parseInt(kv[1]), intOf(extInfo, kv[0])); //$NON-NLS-1$
            }
            assertTrue(row[0], FormFieldExtInfoDefaults.nonPositiveRequired(extInfo).isEmpty());
        }
    }

    @Test
    public void testASizeCarriedOverFromTheOldNodeBeatsTheDefault()
    {
        EObject form = FormElementWriter.createContentForm(null, null, null, false);
        EObject field = realFieldWithExtInfo(form, "HTMLDocumentField", "HtmlFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject html = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
        html.eSet(feature(html, "width"), Integer.valueOf(70)); //$NON-NLS-1$
        setRealLiteral(field, "type", "SpreadsheetDocumentField"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> defaults = new ArrayList<>();

        FormElementWriter.syncItemExtInfo(form, field, null, defaults);

        EObject sheet = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
        assertEquals("the caller's width survives the retype", 70, intOf(sheet, "width")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("only the missing height is defaulted", 10, intOf(sheet, "height")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("height=10"), defaults); //$NON-NLS-1$
    }

    @Test
    public void testEnsureExtInfoOnAnHtmlFieldWithAnEmptySlotGivesEdtsDefaultSize()
    {
        EObject form = FormElementWriter.createContentForm(null, null, null, false);
        EObject field = realFormObject("FormField", "F"); //$NON-NLS-1$ //$NON-NLS-2$
        addTo(form, "items", field); //$NON-NLS-1$
        setRealLiteral(field, "type", "HTMLDocumentField"); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> defaults = new ArrayList<>();

        EObject extInfo = FormElementWriter.ensureExtInfo(form, field, defaults);

        assertEquals("HtmlFieldExtInfo", extInfo.eClass().getName()); //$NON-NLS-1$
        assertEquals(50, intOf(extInfo, "width")); //$NON-NLS-1$
        assertEquals(10, intOf(extInfo, "height")); //$NON-NLS-1$
        assertEquals(List.of("width=50", "height=10"), defaults); //$NON-NLS-1$ //$NON-NLS-2$
        // A second call reuses the node and reports nothing new.
        List<String> again = new ArrayList<>();
        assertSame(extInfo, FormElementWriter.ensureExtInfo(form, field, again));
        assertTrue(again.isEmpty());
    }

    @Test
    public void testEnsureExtInfoReplacingAStaleHolderKeepsItsPositiveSize()
    {
        EObject form = FormElementWriter.createContentForm(null, null, null, false);
        EObject field = realFieldWithExtInfo(form, "HTMLDocumentField", "SpreadSheetDocFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        EObject stale = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
        stale.eSet(feature(stale, "width"), Integer.valueOf(70)); //$NON-NLS-1$
        List<String> defaults = new ArrayList<>();

        EObject extInfo = FormElementWriter.ensureExtInfo(form, field, defaults);

        assertEquals("HtmlFieldExtInfo", extInfo.eClass().getName()); //$NON-NLS-1$
        assertEquals("the size the stale holder carried survives", 70, intOf(extInfo, "width")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("only the missing height is defaulted", 10, intOf(extInfo, "height")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("height=10"), defaults); //$NON-NLS-1$
    }

    @Test
    public void testATypeWithoutRequiredSizesIsLeftAlone()
    {
        for (String type : new String[] {"LabelField", "CheckBoxField", "RadioButtonField", "PictureField", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "PeriodField", "PlannerField"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            EObject form = FormElementWriter.createContentForm(null, null, null, false);
            EObject field = realFieldWithExtInfo(form, "InputField", "InputFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
            setRealLiteral(field, "type", type); //$NON-NLS-1$
            List<String> defaults = new ArrayList<>();

            assertNotNull(type, FormElementWriter.syncItemExtInfo(form, field, null, defaults));

            assertEquals(type + " gets no size", List.of(), defaults); //$NON-NLS-1$
            EObject extInfo = (EObject)field.eGet(feature(field, "extInfo")); //$NON-NLS-1$
            if (extInfo.eClass().getEStructuralFeature("width") != null) //$NON-NLS-1$
            {
                assertEquals(type, 0, intOf(extInfo, "width")); //$NON-NLS-1$
            }
        }
    }

    /** Sets each literal on a fresh item of {@code eClassName} and checks the extInfo it produces. */
    private static void assertItemMatrix(String eClassName, String[][] matrix)
    {
        for (String[] pair : matrix)
        {
            ItemModel model = new ItemModel(eClassName, matrix);
            model.setType(pair[0]);

            String applied = FormElementWriter.syncItemExtInfo(model.form, model.item, null);

            assertEquals(eClassName + " type " + pair[0], pair[1], applied); //$NON-NLS-1$
            EObject extInfo = (EObject)model.item.eGet(feature(model.item, "extInfo")); //$NON-NLS-1$
            if (pair[1] == null)
            {
                assertNull(eClassName + " type " + pair[0] + " pairs with no extInfo", extInfo); //$NON-NLS-1$ //$NON-NLS-2$
            }
            else
            {
                assertNotNull(eClassName + " type " + pair[0], extInfo); //$NON-NLS-1$
                assertEquals(pair[1], extInfo.eClass().getName());
            }
        }
    }

    @Test
    public void testChangingAnItemTypeREPLACESTheStaleExtInfo()
    {
        // The bug this closes: a Picture decoration kept the LabelDecorationExtInfo it was created
        // with, so every extInfo property then resolved against the wrong EClass.
        ItemModel model = new ItemModel("Decoration", DECORATION_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("Label"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);

        model.setType("Picture"); //$NON-NLS-1$
        assertEquals("PictureDecorationExtInfo", //$NON-NLS-1$
            FormElementWriter.syncItemExtInfo(model.form, model.item, null));
        assertEquals("PictureDecorationExtInfo", ((EObject)model.item.eGet( //$NON-NLS-1$
            feature(model.item, "extInfo"))).eClass().getName()); //$NON-NLS-1$
    }

    @Test
    public void testChangingToATypeThatPairsWithNoExtInfoCLEARSIt()
    {
        ItemModel model = new ItemModel(ITEM_ECLASS_GROUP, GROUP_EXT_INFO_MATRIX);
        model.setType("UsualGroup"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        assertNotNull(model.item.eGet(feature(model.item, "extInfo"))); //$NON-NLS-1$

        model.setType("ContextMenu"); //$NON-NLS-1$
        assertNull(FormElementWriter.syncItemExtInfo(model.form, model.item, null));
        assertNull("a ContextMenu must not keep the UsualGroupExtInfo", //$NON-NLS-1$
            model.item.eGet(feature(model.item, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testResyncingTheSameItemTypeKeepsTheSAMEExtInfoInstance()
    {
        // Re-creating it would reset the layout properties already set on the holder.
        ItemModel model = new ItemModel(ITEM_ECLASS_GROUP, GROUP_EXT_INFO_MATRIX);
        model.setType("Pages"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        Object first = model.item.eGet(feature(model.item, "extInfo")); //$NON-NLS-1$

        FormElementWriter.syncItemExtInfo(model.form, model.item, null);

        assertSame(first, model.item.eGet(feature(model.item, "extInfo"))); //$NON-NLS-1$
    }

    @Test
    public void testAnItemKindWithNoTypeDrivenPairingKeepsItsExtInfo()
    {
        // A Table's extInfo follows its dataPath, not a `type` (it has none), so the sync must leave
        // it alone - clearing it would drop a dynamic list table's DynamicListTableExtInfo.
        ItemModel model = new ItemModel("Table", DECORATION_EXT_INFO_MATRIX, false); //$NON-NLS-1$
        model.item.eSet(feature(model.item, "extInfo"), //$NON-NLS-1$
            model.extInfoClass("LabelDecorationExtInfo")); //$NON-NLS-1$

        assertEquals("LabelDecorationExtInfo", //$NON-NLS-1$
            FormElementWriter.syncItemExtInfo(model.form, model.item, null));
        assertNotNull("a Table's extInfo must survive an item sync", //$NON-NLS-1$
            model.item.eGet(feature(model.item, "extInfo"))); //$NON-NLS-1$
    }

    /** The form-model EClass name of a group - shared by the group matrix tests. */
    private static final String ITEM_ECLASS_GROUP = "FormGroup"; //$NON-NLS-1$

    /**
     * A form-shaped dynamic model holding ONE typed item: a Form whose EPackage owns the item's
     * ext-info classifiers, and the item itself with (optionally) a {@code type} EEnum + an
     * {@code extInfo} reference.
     */
    private static final class ItemModel
    {
        final EObject form;
        final EObject item;
        private final EPackage pkg;
        private final EClass handlerClass;

        ItemModel(String itemEClassName, String[][] matrix)
        {
            this(itemEClassName, matrix, true);
        }

        ItemModel(String itemEClassName, String[][] matrix, boolean withType)
        {
            EcoreFactory f = EcoreFactory.eINSTANCE;
            pkg = f.createEPackage();
            pkg.setName("formitem"); //$NON-NLS-1$
            pkg.setNsPrefix("formitem"); //$NON-NLS-1$
            pkg.setNsURI("http://ditrix.com/test/formlike-item"); //$NON-NLS-1$

            EClass extInfoBase = f.createEClass();
            extInfoBase.setName("ExtInfo"); //$NON-NLS-1$
            extInfoBase.setAbstract(true);
            pkg.getEClassifiers().add(extInfoBase);
            for (String[] pair : matrix)
            {
                if (pair[1] == null || pkg.getEClassifier(pair[1]) != null)
                {
                    continue;
                }
                EClass extInfo = f.createEClass();
                extInfo.setName(pair[1]);
                extInfo.getESuperTypes().add(extInfoBase);
                pkg.getEClassifiers().add(extInfo);
            }
            // The group matrix's "no extInfo" literals still need the UsualGroup class to exist, so
            // the CLEAR case is reached by the mapping and not by a missing classifier.
            if (pkg.getEClassifier("LabelDecorationExtInfo") == null) //$NON-NLS-1$
            {
                EClass extInfo = f.createEClass();
                extInfo.setName("LabelDecorationExtInfo"); //$NON-NLS-1$
                extInfo.getESuperTypes().add(extInfoBase);
                pkg.getEClassifiers().add(extInfo);
            }

            EClass itemClass = f.createEClass();
            itemClass.setName(itemEClassName);
            if (withType)
            {
                EEnum typeEnum = f.createEEnum();
                typeEnum.setName(itemEClassName + "Type"); //$NON-NLS-1$
                int value = 0;
                for (String[] pair : matrix)
                {
                    EEnumLiteral literal = f.createEEnumLiteral();
                    literal.setName(pair[0]);
                    literal.setLiteral(pair[0]);
                    literal.setValue(value++);
                    typeEnum.getELiterals().add(literal);
                }
                pkg.getEClassifiers().add(typeEnum);
                EAttribute type = f.createEAttribute();
                type.setName("type"); //$NON-NLS-1$
                type.setEType(typeEnum);
                itemClass.getEStructuralFeatures().add(type);
            }
            EReference extInfoRef = f.createEReference();
            extInfoRef.setName("extInfo"); //$NON-NLS-1$
            extInfoRef.setEType(extInfoBase);
            extInfoRef.setContainment(true);
            extInfoRef.setUpperBound(1);
            itemClass.getEStructuralFeatures().add(extInfoRef);
            handlerClass = f.createEClass();
            handlerClass.setName("EventHandler"); //$NON-NLS-1$
            EAttribute handlerName = f.createEAttribute();
            handlerName.setName("name"); //$NON-NLS-1$
            handlerName.setEType(EcorePackage.Literals.ESTRING);
            handlerClass.getEStructuralFeatures().add(handlerName);
            EReference handlerEvent = f.createEReference();
            handlerEvent.setName("event"); //$NON-NLS-1$
            handlerEvent.setEType(EcorePackage.Literals.EOBJECT);
            handlerEvent.setUpperBound(1);
            handlerClass.getEStructuralFeatures().add(handlerEvent);
            pkg.getEClassifiers().add(handlerClass);
            // EVERY concrete ExtInfo in the form model is an EventHandlerContainer, so the list
            // goes on the ext-info BASE class - that is where the events an item's ext-info type
            // publishes are bound. Putting it only on the item is what let issue #601 ship inert.
            extInfoBase.getEStructuralFeatures().add(handlerList(f, handlerClass));
            // Of the kinds whose `type` decides their ext-info, only FormField is an
            // EventHandlerContainer itself; FormGroup / Decoration / Addition are NOT, so their
            // bindings can live nowhere but the node. (Table is one too, but its ext-info follows
            // its dataPath, not a `type`.)
            if (ITEM_ECLASSES_WITH_OWN_HANDLERS.contains(itemEClassName))
            {
                itemClass.getEStructuralFeatures().add(handlerList(f, handlerClass));
            }
            pkg.getEClassifiers().add(itemClass);

            EClass formClass = f.createEClass();
            formClass.setName("Form"); //$NON-NLS-1$
            EReference items = f.createEReference();
            items.setName("items"); //$NON-NLS-1$
            items.setEType(itemClass);
            items.setContainment(true);
            items.setUpperBound(-1);
            formClass.getEStructuralFeatures().add(items);
            pkg.getEClassifiers().add(formClass);

            form = new DynamicEObjectImpl(formClass);
            item = new DynamicEObjectImpl(itemClass);
            addTo(form, "items", item); //$NON-NLS-1$
        }

        void setType(String literal)
        {
            EStructuralFeature type = feature(item, "type"); //$NON-NLS-1$
            item.eSet(type, ((EEnum)type.getEType()).getEEnumLiteral(literal).getInstance());
        }

        EObject extInfoClass(String name)
        {
            EClass eClass = (EClass)pkg.getEClassifier(name);
            return pkg.getEFactoryInstance().create(eClass);
        }

        /** Removes an ext-info classifier, standing in for a platform version that lacks it. */
        void dropClassifier(String name)
        {
            pkg.getEClassifiers().remove(pkg.getEClassifier(name));
        }

        /**
         * Subscribes {@code procedure} to an event spelled {@code eventName} (and {@code eventNameRu}
         * when given) ON {@code container} - a real mcore {@code Event}, because that is what the
         * writer reads the spellings off. A {@code null} English name leaves the event nameless.
         */
        void bindOn(EObject container, String eventName, String eventNameRu, String procedure)
        {
            Event event = McoreFactory.eINSTANCE.createEvent();
            event.setName(eventName);
            event.setNameRu(eventNameRu);
            EObject handler = pkg.getEFactoryInstance().create(handlerClass);
            handler.eSet(handlerClass.getEStructuralFeature("name"), procedure); //$NON-NLS-1$
            handler.eSet(handlerClass.getEStructuralFeature("event"), event); //$NON-NLS-1$
            addTo(container, "handlers", handler); //$NON-NLS-1$
        }

        /** The item's live {@code extInfo} node, or {@code null}. */
        EObject extInfo()
        {
            return (EObject)item.eGet(feature(item, "extInfo")); //$NON-NLS-1$
        }

        /** The ENGLISH event name of every binding on {@code container}, in order. */
        @SuppressWarnings("unchecked")
        List<String> eventsIn(EObject container)
        {
            List<String> names = new ArrayList<>();
            for (EObject handler : (List<EObject>)container.eGet(feature(container, "handlers"))) //$NON-NLS-1$
            {
                Event event = (Event)handler.eGet(handlerClass.getEStructuralFeature("event")); //$NON-NLS-1$
                names.add(event == null ? null : event.getName());
            }
            return names;
        }

        /** The PROCEDURE of every binding on {@code container}, in order. */
        @SuppressWarnings("unchecked")
        List<String> proceduresIn(EObject container)
        {
            List<String> names = new ArrayList<>();
            for (EObject handler : (List<EObject>)container.eGet(feature(container, "handlers"))) //$NON-NLS-1$
            {
                names.add((String)handler.eGet(handlerClass.getEStructuralFeature("name"))); //$NON-NLS-1$
            }
            return names;
        }
    }

    /**
     * The item EClasses that are {@code EventHandlerContainer}s in the real form model - checked
     * against the decompiled {@code com._1c.g5.v8.dt.form.model} hierarchy, where {@code FormGroup},
     * {@code Decoration} and {@code Addition} are not.
     */
    private static final Set<String> ITEM_ECLASSES_WITH_OWN_HANDLERS =
        Set.of("FormField", "Table"); //$NON-NLS-1$ //$NON-NLS-2$

    /** A fresh containment {@code handlers} list feature. */
    private static EReference handlerList(EcoreFactory f, EClass handlerClass)
    {
        EReference handlers = f.createEReference();
        handlers.setName("handlers"); //$NON-NLS-1$
        handlers.setEType(handlerClass);
        handlers.setContainment(true);
        handlers.setUpperBound(-1);
        return handlers;
    }

    // ---- what a kind change does to the bindings (issue #601) -----------------------------------
    //
    // Two halves, and the first is the one that was missing: an item's ext-info node IS an
    // EventHandlerContainer, so the events its ext-info TYPE publishes are bound inside the node -
    // a bare replacement destroys them all, including the ones the new kind still publishes. Only
    // after they are carried over does "drop the ones the new kind cannot publish" mean anything.

    /** The Russian spelling of OnChange - ASCII source, like every other 1C token in this repo. */
    private static final String RU_ON_CHANGE =
        "\u041F\u0440\u0438\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0438"; //$NON-NLS-1$

    /**
     * The regression this whole commit exists for. A kind change used to {@code eSet} a FRESH
     * ext-info node over the old one with no carry-over, so every binding inside it was destroyed -
     * in a real ERP configuration that is 11093 InputField bindings, 8798 label-decoration ones and
     * every other ext-published event. The form ROOT twin has always called {@code copySameFeatures}
     * for exactly this reason; the item twin now does too.
     */
    @Test
    public void testAKindChangeCarriesTheExtNodeBindingsOverToTheNewNode()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        assertEquals("InputFieldExtInfo", //$NON-NLS-1$
            FormElementWriter.syncItemExtInfo(model.form, model.item, null));
        model.bindOn(model.extInfo(), "Clearing", null, "GoodsClearing"); //$NON-NLS-1$ //$NON-NLS-2$
        model.bindOn(model.item, "OnChange", RU_ON_CHANGE, "GoodsOnChange"); //$NON-NLS-1$ //$NON-NLS-2$

        List<String> lost = new ArrayList<>();
        model.setType("CheckBoxField"); //$NON-NLS-1$
        assertEquals("CheckBoxFieldExtInfo", //$NON-NLS-1$
            FormElementWriter.syncItemExtInfo(model.form, model.item, lost));

        assertEquals("nothing was dropped, so nothing may be reported as taken", //$NON-NLS-1$
            List.of(), lost);
        assertEquals("the binding moved INTO the new node, with its procedure", //$NON-NLS-1$
            List.of("GoodsClearing"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
        assertEquals(List.of("Clearing"), model.eventsIn(model.extInfo())); //$NON-NLS-1$
        assertEquals("and the item's own binding is untouched", //$NON-NLS-1$
            List.of("GoodsOnChange"), model.proceduresIn(model.item)); //$NON-NLS-1$
    }

    /**
     * The ordering rule, pinned at the mechanism rather than at the loop: the sync itself may never
     * drop a binding, because it runs ONCE PER CHANGE. If it dropped, {@code [type=LabelField,
     * type=InputField]} would delete, at the intermediate kind, exactly what the final kind
     * publishes - the mistake the retype verdict already folds the batch to avoid.
     */
    @Test
    public void testSyncingAKindNeverDropsABindingByItself()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Clearing", null, "GoodsClearing"); //$NON-NLS-1$ //$NON-NLS-2$

        List<String> lost = new ArrayList<>();
        model.setType("LabelField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, lost);
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, lost);

        assertEquals("the round trip through an intermediate kind may not cost a binding", //$NON-NLS-1$
            List.of("GoodsClearing"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
        assertEquals(List.of(), lost);
    }

    /**
     * The assertion whose absence let the first attempt ship inert: the cleanup must reach a binding
     * that lives in the EXT NODE. Both edges at once - the un-published one goes, the published one
     * stays with its procedure, and so does the item's own list.
     */
    @Test
    public void testTheCleanupReachesABindingInTheExtNode()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Clearing", null, "GoodsClearing"); //$NON-NLS-1$ //$NON-NLS-2$
        model.bindOn(model.extInfo(), "AutoComplete", null, "GoodsAutoComplete"); //$NON-NLS-1$ //$NON-NLS-2$
        model.bindOn(model.item, "OnChange", RU_ON_CHANGE, "GoodsOnChange"); //$NON-NLS-1$ //$NON-NLS-2$

        List<String> removed = FormElementWriter.removeHandlersForUnpublishedEvents(model.item,
            Set.of("onchange", "clearing")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("only the un-published one, named with its procedure", //$NON-NLS-1$
            List.of("AutoComplete (GoodsAutoComplete)"), removed); //$NON-NLS-1$
        assertEquals("the published one stays IN THE NODE with its procedure", //$NON-NLS-1$
            List.of("GoodsClearing"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
        assertEquals(List.of("Clearing"), model.eventsIn(model.extInfo())); //$NON-NLS-1$
        assertFalse("the dropped binding must be gone, not merely re-pointed", //$NON-NLS-1$
            model.proceduresIn(model.extInfo()).contains("GoodsAutoComplete")); //$NON-NLS-1$
        assertEquals("and the item's own list is untouched", //$NON-NLS-1$
            List.of("GoodsOnChange"), model.proceduresIn(model.item)); //$NON-NLS-1$
    }

    /**
     * A Decoration is NOT an {@code EventHandlerContainer} - nor is a FormGroup or an Addition - so
     * its bindings can live nowhere but the node. Reading the item's own list answers about nothing
     * at all for three of the four kinds whose {@code type} decides their ext-info.
     */
    @Test
    public void testAnItemKindWithNoOwnHandlerListIsStillCleaned()
    {
        ItemModel model = new ItemModel("Decoration", DECORATION_EXT_INFO_MATRIX); //$NON-NLS-1$
        assertNull("the fixture must model the metamodel: a Decoration holds no handlers", //$NON-NLS-1$
            model.item.eClass().getEStructuralFeature("handlers")); //$NON-NLS-1$
        model.setType("Label"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Click", null, "LabelClick"); //$NON-NLS-1$ //$NON-NLS-2$
        model.bindOn(model.extInfo(), "URLProcessing", null, "LabelUrl"); //$NON-NLS-1$ //$NON-NLS-2$

        List<String> removed = FormElementWriter.removeHandlersForUnpublishedEvents(model.item,
            Set.of("click")); //$NON-NLS-1$

        assertEquals(List.of("URLProcessing (LabelUrl)"), removed); //$NON-NLS-1$
        assertEquals(List.of("LabelClick"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
    }

    /**
     * A type that pairs with NO node has nowhere to carry the bindings to, so they really are lost -
     * which is the platform's own behaviour. They must still be NAMED, or the call silently deletes
     * a user's subscription.
     */
    @Test
    public void testClearingTheExtInfoNamesTheBindingsThatGoWithIt()
    {
        ItemModel model = new ItemModel(ITEM_ECLASS_GROUP, GROUP_EXT_INFO_MATRIX);
        model.setType("Pages"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "OnCurrentPageChange", null, "PagesChanged"); //$NON-NLS-1$ //$NON-NLS-2$

        List<String> lost = new ArrayList<>();
        model.setType("ContextMenu"); //$NON-NLS-1$
        assertNull(FormElementWriter.syncItemExtInfo(model.form, model.item, lost));

        assertNull("a ContextMenu pairs with no node", model.extInfo()); //$NON-NLS-1$
        assertEquals("what the node took must be named back", //$NON-NLS-1$
            List.of("OnCurrentPageChange (PagesChanged)"), lost); //$NON-NLS-1$
    }

    /**
     * The same duty on the other path that loses a node: the classifier exists in the mapping but
     * not in this form model, so the slot is CLEARED rather than left stale - and the bindings go
     * with it.
     */
    @Test
    public void testAPairingThatCannotBeCreatedNamesWhatItTook()
    {
        ItemModel model = new ItemModel("Decoration", DECORATION_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("Label"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Click", null, "LabelClick"); //$NON-NLS-1$ //$NON-NLS-2$

        model.dropClassifier("PictureDecorationExtInfo"); //$NON-NLS-1$
        List<String> lost = new ArrayList<>();
        model.setType("Picture"); //$NON-NLS-1$
        assertNull(FormElementWriter.syncItemExtInfo(model.form, model.item, lost));

        assertEquals(List.of("Click (LabelClick)"), lost); //$NON-NLS-1$
    }

    /** A set that cannot be established ("cannot tell", an unresolved union) deletes no binding. */
    @Test
    public void testAnUnestablishedEventSetRemovesNothing()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Clearing", null, "GoodsClearing"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of(), FormElementWriter.removeHandlersForUnpublishedEvents(model.item, null));
        assertEquals(List.of("GoodsClearing"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
    }

    /** A set established as EMPTY is a kind publishing nothing: every named binding goes, and is named. */
    @Test
    public void testAKnownEmptyEventSetRemovesEveryNamedBinding()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Clearing", null, "GoodsClearing"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("Clearing (GoodsClearing)"), //$NON-NLS-1$
            FormElementWriter.removeHandlersForUnpublishedEvents(model.item, Collections.emptySet()));
        assertEquals(List.of(), model.proceduresIn(model.extInfo()));
    }

    /** A binding whose event names nothing readable is not evidence of an un-published event. */
    @Test
    public void testABindingWithANamelessEventIsKept()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), null, null, "GoodsMystery"); //$NON-NLS-1$

        assertEquals(List.of(), FormElementWriter.removeHandlersForUnpublishedEvents(model.item,
            Set.of("onchange"))); //$NON-NLS-1$
        assertEquals(List.of("GoodsMystery"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
    }

    /**
     * 1C publishes every event under two spellings and a binding may carry either, so the match is
     * made on BOTH - and on case, because the two sides are read from different objects.
     */
    @Test
    public void testEitherSpellingOfTheEventKeepsTheBinding()
    {
        assertEquals("matched on the RUSSIAN spelling alone", List.of(), //$NON-NLS-1$
            removeAgainst(Set.of(RU_ON_CHANGE.toLowerCase(java.util.Locale.ROOT))));
        assertEquals("and on the ENGLISH one in a different case", List.of(), //$NON-NLS-1$
            removeAgainst(Set.of("onchange"))); //$NON-NLS-1$
        assertEquals("a set carrying neither spelling drops it", //$NON-NLS-1$
            List.of("OnChange (GoodsOnChange)"), removeAgainst(Set.of("clearing"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** One OnChange binding in the ext node, run against the given published set. */
    private static List<String> removeAgainst(Set<String> published)
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "OnChange", RU_ON_CHANGE, "GoodsOnChange"); //$NON-NLS-1$ //$NON-NLS-2$
        return FormElementWriter.removeHandlersForUnpublishedEvents(model.item, published);
    }

    /** A binding with no procedure name is reported by its event alone, never as "Event (null)". */
    @Test
    public void testABindingWithNoProcedureIsReportedByItsEvent()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "AutoComplete", null, null); //$NON-NLS-1$

        assertEquals(List.of("AutoComplete"), //$NON-NLS-1$
            FormElementWriter.removeHandlersForUnpublishedEvents(model.item,
                Set.of("onchange"))); //$NON-NLS-1$
    }

    /**
     * The whole drop, not just the decision: without a platform version no event set can be
     * established, and then nothing may be removed. The carry-over has already kept every binding,
     * so this is the safe end of the one direction a headless model can drive.
     */
    @Test
    public void testDroppingWithNoResolvableEventSetKeepsEveryBinding()
    {
        ItemModel model = new ItemModel("FormField", FIELD_EXT_INFO_MATRIX); //$NON-NLS-1$
        model.setType("InputField"); //$NON-NLS-1$
        FormElementWriter.syncItemExtInfo(model.form, model.item, null);
        model.bindOn(model.extInfo(), "Clearing", null, "GoodsClearing"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("nothing may be removed on an event set that could not be read", //$NON-NLS-1$
            List.of(), FormElementWriter.dropUnpublishedItemHandlers(model.item, null));
        assertEquals(List.of("GoodsClearing"), model.proceduresIn(model.extInfo())); //$NON-NLS-1$
    }
    /** Gives {@code member} a real mcore {@code TypeDescription} carrying one {@code Type} per name. */
    private static void setValueType(EObject member, String... typeNames)
    {
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        for (String typeName : typeNames)
        {
            Type type = McoreFactory.eINSTANCE.createType();
            type.setName(typeName);
            td.getTypes().add(type);
        }
        member.eSet(feature(member, "valueType"), td); //$NON-NLS-1$
    }

    /**
     * A form-shaped dynamic model with exactly what the ext-info sync reads: a Form whose EPackage
     * owns the concrete ext-info classifiers, a FormAttribute with {@code valueType} + {@code extInfo},
     * and a FormAttributeColumn with {@code valueType} only.
     */
    private static final class AttrModel
    {
        final EObject form;
        final EObject attribute;
        final EObject column;
        private final EPackage pkg;

        AttrModel()
        {
            this(true);
        }

        /** Removes an ext-info classifier, standing in for a platform version that lacks it. */
        void dropClassifier(String name)
        {
            pkg.getEClassifiers().remove(pkg.getEClassifier(name));
        }

        AttrModel(boolean withExtInfoClassifiers)
        {
            EcoreFactory f = EcoreFactory.eINSTANCE;
            pkg = f.createEPackage();
            pkg.setName("formattr"); //$NON-NLS-1$
            pkg.setNsPrefix("formattr"); //$NON-NLS-1$
            pkg.setNsURI("http://ditrix.com/test/formlike-attr"); //$NON-NLS-1$

            EClass extInfoBase = f.createEClass();
            extInfoBase.setName("FormAttributeExtInfo"); //$NON-NLS-1$
            extInfoBase.setAbstract(true);
            pkg.getEClassifiers().add(extInfoBase);

            if (withExtInfoClassifiers)
            {
                for (String[] pair : EXT_INFO_MATRIX)
                {
                    EClass extInfo = f.createEClass();
                    extInfo.setName(pair[1]);
                    extInfo.getESuperTypes().add(extInfoBase);
                    if ("ValueListExtInfo".equals(pair[1])) //$NON-NLS-1$
                    {
                        extInfo.getEStructuralFeatures().add(
                            singleRef(f, "itemValueType", EcorePackage.Literals.EOBJECT)); //$NON-NLS-1$
                    }
                    pkg.getEClassifiers().add(extInfo);
                }
            }

            EClass abstractAttribute = f.createEClass();
            abstractAttribute.setName("AbstractFormAttribute"); //$NON-NLS-1$
            abstractAttribute.setAbstract(true);
            abstractAttribute.getEStructuralFeatures().add(
                singleRef(f, "valueType", EcorePackage.Literals.EOBJECT)); //$NON-NLS-1$
            pkg.getEClassifiers().add(abstractAttribute);

            EClass attributeClass = f.createEClass();
            attributeClass.setName("FormAttribute"); //$NON-NLS-1$
            attributeClass.getESuperTypes().add(abstractAttribute);
            attributeClass.getEStructuralFeatures().add(singleRef(f, "extInfo", extInfoBase)); //$NON-NLS-1$
            pkg.getEClassifiers().add(attributeClass);

            EClass columnClass = f.createEClass();
            columnClass.setName("FormAttributeColumn"); //$NON-NLS-1$
            columnClass.getESuperTypes().add(abstractAttribute);
            pkg.getEClassifiers().add(columnClass);

            EClass formClass = f.createEClass();
            formClass.setName("Form"); //$NON-NLS-1$
            formClass.getEStructuralFeatures().add(containment(f, "attributes", //$NON-NLS-1$
                abstractAttribute, true));
            pkg.getEClassifiers().add(formClass);

            form = new DynamicEObjectImpl(formClass);
            attribute = new DynamicEObjectImpl(attributeClass);
            column = new DynamicEObjectImpl(columnClass);
            addTo(form, "attributes", attribute); //$NON-NLS-1$
            addTo(form, "attributes", column); //$NON-NLS-1$
        }

        private static EReference singleRef(EcoreFactory f, String featureName, EClass type)
        {
            EReference reference = f.createEReference();
            reference.setName(featureName);
            reference.setEType(type);
            reference.setContainment(true);
            reference.setUpperBound(1);
            return reference;
        }

        private static EReference containment(EcoreFactory f, String featureName, EClass type,
            boolean many)
        {
            EReference reference = f.createEReference();
            reference.setName(featureName);
            reference.setEType(type);
            reference.setContainment(true);
            reference.setUpperBound(many ? -1 : 1);
            return reference;
        }
    }

    // ---- the form ROOT extInfo: where a record/object form keeps its write and read events -----
    //
    // FormExtInfo is an EventHandlerContainer of its own (item ext-infos are not), so a record
    // form binds BeforeWriteAtServer INSIDE <extInfo> while OnCreateAtServer sits on the root.
    // Issue #591 is the missing node; #592 is the two lists being read as if they were one.

    /** A dynamic model shaped like a form ROOT whose extInfo is itself a handler container. */
    private static final class FormRootModel
    {
        EObject form;
        EStructuralFeature rootHandlers;
        EObject event;
        EObject attribute;

        EObject extInfo()
        {
            return (EObject)form.eGet(form.eClass().getEStructuralFeature("extInfo")); //$NON-NLS-1$
        }

        EStructuralFeature extInfoHandlers()
        {
            return extInfo().eClass().getEStructuralFeature("handlers"); //$NON-NLS-1$
        }

        void setMain(boolean main)
        {
            attribute.eSet(attribute.eClass().getEStructuralFeature("main"), //$NON-NLS-1$
                Boolean.valueOf(main));
        }

        @SuppressWarnings("unchecked")
        EObject addMainAttribute(String name, String typeName)
        {
            EClass attributeType = attribute.eClass();
            EObject added = attributeType.getEPackage().getEFactoryInstance().create(attributeType);
            added.eSet(attributeType.getEStructuralFeature("name"), name); //$NON-NLS-1$
            added.eSet(attributeType.getEStructuralFeature("main"), Boolean.TRUE); //$NON-NLS-1$
            TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
            Type type = McoreFactory.eINSTANCE.createType();
            type.setName(typeName);
            description.getTypes().add(type);
            added.eSet(attributeType.getEStructuralFeature("valueType"), description); //$NON-NLS-1$
            ((List<EObject>)form.eGet(form.eClass().getEStructuralFeature("attributes"))).add(added); //$NON-NLS-1$
            return added;
        }

        @SuppressWarnings("unchecked")
        void detach(EObject attr)
        {
            ((List<EObject>)form.eGet(form.eClass().getEStructuralFeature("attributes"))).remove(attr); //$NON-NLS-1$
        }

        void giveExtInfo(String kind)
        {
            EPackage pkg = form.eClass().getEPackage();
            EClass kindClass = (EClass)pkg.getEClassifier(kind);
            form.eSet(form.eClass().getEStructuralFeature("extInfo"), //$NON-NLS-1$
                pkg.getEFactoryInstance().create(kindClass));
        }

        void retypeMainAttribute(String typeName)
        {
            TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
            Type type = McoreFactory.eINSTANCE.createType();
            type.setName(typeName);
            description.getTypes().add(type);
            attribute.eSet(attribute.eClass().getEStructuralFeature("valueType"), description); //$NON-NLS-1$
        }
    }

    private static EAttribute dynAttribute(String name, EClassifier type)
    {
        EAttribute attribute = EcoreFactory.eINSTANCE.createEAttribute();
        attribute.setName(name);
        attribute.setEType(type);
        return attribute;
    }

    private static EReference dynContainment(String name, EClassifier type, boolean many)
    {
        EReference reference = EcoreFactory.eINSTANCE.createEReference();
        reference.setName(name);
        reference.setEType(type);
        reference.setContainment(true);
        reference.setUpperBound(many ? -1 : 1);
        return reference;
    }

    private static FormRootModel newFormRootModel(String mainTypeName, boolean mainFlag)
    {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("form"); //$NON-NLS-1$
        pkg.setNsURI("http://g5.1c.ru/v8/dt/form/rootextinfotest"); //$NON-NLS-1$
        pkg.setNsPrefix("form"); //$NON-NLS-1$

        EClass eventType = f.createEClass();
        eventType.setName("Event"); //$NON-NLS-1$
        eventType.getEStructuralFeatures().add(dynAttribute("name", EcorePackage.Literals.ESTRING)); //$NON-NLS-1$
        eventType.getEStructuralFeatures().add(dynAttribute("nameRu", EcorePackage.Literals.ESTRING)); //$NON-NLS-1$
        pkg.getEClassifiers().add(eventType);

        EClass eventHandler = f.createEClass();
        eventHandler.setName("EventHandler"); //$NON-NLS-1$
        EReference eventRef = f.createEReference();
        eventRef.setName("event"); //$NON-NLS-1$
        eventRef.setEType(eventType);
        eventHandler.getEStructuralFeatures().add(eventRef);
        eventHandler.getEStructuralFeatures().add(dynAttribute("name", EcorePackage.Literals.ESTRING)); //$NON-NLS-1$
        pkg.getEClassifiers().add(eventHandler);

        EClass extInfoBase = f.createEClass();
        extInfoBase.setName("ExtInfo"); //$NON-NLS-1$
        extInfoBase.setAbstract(true);
        pkg.getEClassifiers().add(extInfoBase);

        // The form ext-info kinds used by the root synchronization and publication tests.
        for (String kind : new String[]{"InformationRegisterManagerFormExtInfo", //$NON-NLS-1$
            "CatalogFormExtInfo", "CubeRecordSetFormExtInfo", "ObjectFormExtInfo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "DynamicListFormExtInfo"}) //$NON-NLS-1$
        {
            EClass formExtInfo = f.createEClass();
            formExtInfo.setName(kind);
            formExtInfo.getESuperTypes().add(extInfoBase);
            formExtInfo.getEStructuralFeatures().add(dynContainment("handlers", eventHandler, true)); //$NON-NLS-1$
            pkg.getEClassifiers().add(formExtInfo);
        }

        EClass attributeType = f.createEClass();
        attributeType.setName("FormAttribute"); //$NON-NLS-1$
        attributeType.getEStructuralFeatures().add(dynAttribute("name", EcorePackage.Literals.ESTRING)); //$NON-NLS-1$
        attributeType.getEStructuralFeatures()
            .add(dynAttribute("main", EcorePackage.Literals.EBOOLEAN)); //$NON-NLS-1$
        attributeType.getEStructuralFeatures().add(dynContainment("valueType", //$NON-NLS-1$
            McoreFactory.eINSTANCE.createTypeDescription().eClass(), false));
        pkg.getEClassifiers().add(attributeType);

        EClass formType = f.createEClass();
        formType.setName("Form"); //$NON-NLS-1$
        formType.getEStructuralFeatures().add(dynContainment("handlers", eventHandler, true)); //$NON-NLS-1$
        formType.getEStructuralFeatures().add(dynContainment("attributes", attributeType, true)); //$NON-NLS-1$
        formType.getEStructuralFeatures().add(dynContainment("extInfo", extInfoBase, false)); //$NON-NLS-1$
        pkg.getEClassifiers().add(formType);

        FormRootModel m = new FormRootModel();
        m.form = pkg.getEFactoryInstance().create(formType);
        m.rootHandlers = formType.getEStructuralFeature("handlers"); //$NON-NLS-1$
        m.event = pkg.getEFactoryInstance().create(eventType);
        m.event.eSet(eventType.getEStructuralFeature("name"), "BeforeWriteAtServer"); //$NON-NLS-1$ //$NON-NLS-2$
        m.attribute = pkg.getEFactoryInstance().create(attributeType);
        m.attribute.eSet(attributeType.getEStructuralFeature("name"), "Record"); //$NON-NLS-1$ //$NON-NLS-2$
        m.attribute.eSet(attributeType.getEStructuralFeature("main"), Boolean.valueOf(mainFlag)); //$NON-NLS-1$
        @SuppressWarnings("unchecked")
        List<EObject> attributes =
            (List<EObject>)m.form.eGet(formType.getEStructuralFeature("attributes")); //$NON-NLS-1$
        attributes.add(m.attribute);
        m.retypeMainAttribute(mainTypeName);
        return m;
    }

    @Test
    public void testSyncFormExtInfoFollowsTheMainAttributeType()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", true); //$NON-NLS-1$

        assertEquals("a record-manager main attribute pairs with the register form ext-info", //$NON-NLS-1$
            "InformationRegisterManagerFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNotNull("the ext-info node itself must exist on the form root", m.extInfo()); //$NON-NLS-1$
        assertEquals("InformationRegisterManagerFormExtInfo", m.extInfo().eClass().getName()); //$NON-NLS-1$
    }

    @Test
    public void testSyncFormExtInfoReplacesAStaleKindAndClearsAnUnmappedOne()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$

        // Retyped to another mapped category: the ext-info follows.
        m.retypeMainAttribute("InformationRegisterRecordManager.MyRegister"); //$NON-NLS-1$
        assertEquals("InformationRegisterManagerFormExtInfo", //$NON-NLS-1$
            FormElementWriter.syncFormExtInfo(m.form));

        // Retyped to a category the platform pairs with nothing: the stale node is CLEARED, not kept.
        m.retypeMainAttribute("String"); //$NON-NLS-1$
        assertNull(FormElementWriter.syncFormExtInfo(m.form));
        assertNull("a form whose main type maps to no ext-info must carry none", m.extInfo()); //$NON-NLS-1$
    }

    /**
     * {@code CubeRecordSetFormExtInfo} is written by {@code RecordSetFormContainGenerator} and by
     * nothing else - {@code createFormExtInfo} has no case for that category. The mapping carries
     * the generator's pairing too, so the node is KEPT because it is the right one, not by an
     * exception for kinds we cannot produce.
     */
    @Test
    public void testSyncFormExtInfoKeepsAKindOnlyTheGeneratorWrites()
    {
        FormRootModel m = newFormRootModel("ExternalDataSourceCubeRecordSet.Sales", true); //$NON-NLS-1$
        m.giveExtInfo("CubeRecordSetFormExtInfo"); //$NON-NLS-1$

        assertEquals("the cube record set pairs with the kind the generator writes", //$NON-NLS-1$
            "CubeRecordSetFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNotNull(m.extInfo());
    }

    /**
     * A chart-of-accounts object form is the case that decides WHICH platform mapping to mirror:
     * the generator and the designer-XML importer both pair it with {@code ObjectFormExtInfo},
     * while {@code createFormExtInfo} has no case for it and would clear the node. Every such form
     * in a real configuration carries the node, so the narrow mapping is the wrong one to copy.
     */
    @Test
    public void testSyncFormExtInfoPairsAChartOfAccountsFormWithTheObjectKind()
    {
        FormRootModel m = newFormRootModel("ChartOfAccountsObject.Main", true); //$NON-NLS-1$

        assertEquals("ObjectFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNotNull(m.extInfo());
    }

    /**
     * {@code InformationRegisterManager} is admitted as a main attribute type by the platform
     * ({@code FormAttributeService.MAIN_ATRRIBUTE_TYPE_PREFIX}) and paired with no kind by any of
     * its three writers - so the node goes, handlers and all.
     */
    @Test
    public void testSyncFormExtInfoClearsWhenNoWriterPairsTheCategory()
    {
        FormRootModel m = newFormRootModel("InformationRegisterManager.MyRegister", true); //$NON-NLS-1$
        m.giveExtInfo("CatalogFormExtInfo"); //$NON-NLS-1$

        assertNull("no writer pairs that category with a kind", //$NON-NLS-1$
            FormElementWriter.syncFormExtInfo(m.form));
        assertNull("a category that maps to nothing leaves no node behind", m.extInfo()); //$NON-NLS-1$
    }

    /**
     * Promoting an attribute takes the flag off the previous main, mirroring
     * {@code FormAttributeService.setMainAttribute}: the platform demotes first, then re-derives
     * the node. Left undone, the form would carry two main attributes - which the platform reports
     * as an error - and the root node would follow whichever came first in the list.
     */
    @Test
    public void testPromotingAnAttributeDemotesThePreviousMain()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        EObject promoted = m.addMainAttribute("Register", //$NON-NLS-1$
            "InformationRegisterRecordManager.MyRegister"); //$NON-NLS-1$

        assertEquals("the attribute that lost the flag is named back to the caller", //$NON-NLS-1$
            List.of("Record"), FormElementWriter.demoteOtherMainAttributes(m.form, promoted)); //$NON-NLS-1$
        assertFalse("the previous main must not keep the flag", //$NON-NLS-1$
            FormElementWriter.isMainAttribute(m.attribute));
        assertEquals("with one main attribute left, the node follows THAT one", //$NON-NLS-1$
            "InformationRegisterManagerFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
    }

    /**
     * A batch of {@code [main=true, main=false]} promotes the attribute and takes it back, and the
     * platform's two calls would have demoted the previous main on the way through. The demotion
     * therefore follows the PROMOTION the batch performed, not the flag it is left with - so the
     * form is left with no main attribute at all, and its root ext-info goes with it.
     */
    @Test
    public void testAPromotionTakenBackInTheSameBatchStillDemotesThePrevious()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        EObject promoted = m.addMainAttribute("Register", //$NON-NLS-1$
            "InformationRegisterRecordManager.MyRegister"); //$NON-NLS-1$
        // ... and the batch takes the flag back off it.
        promoted.eSet(promoted.eClass().getEStructuralFeature("main"), Boolean.FALSE); //$NON-NLS-1$

        assertEquals("the previous main was demoted on the way through", //$NON-NLS-1$
            List.of("Record"), FormElementWriter.demoteOtherMainAttributes(m.form, promoted)); //$NON-NLS-1$
        assertNull("with no main attribute left, the root node goes", //$NON-NLS-1$
            FormElementWriter.syncFormExtInfo(m.form));
        assertNull(m.extInfo());
    }

    @Test
    public void testAMainFlagOutsideTheFormsAttributeListDemotesNothingEvenWhenPromoted()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        EObject nested = m.addMainAttribute("Column", "String"); //$NON-NLS-1$ //$NON-NLS-2$
        m.detach(nested);

        assertEquals("a flag outside the form's attribute list decides nothing", //$NON-NLS-1$
            List.of(), FormElementWriter.demoteOtherMainAttributes(m.form, nested));
        assertTrue("the form's real main attribute keeps its flag", //$NON-NLS-1$
            FormElementWriter.isMainAttribute(m.attribute));
    }

    /**
     * The map says the category pairs with a kind; THIS form model may still not have that EClass.
     * {@code replaceExtInfoClassifier} then clears the slot rather than leave a stale node, so the
     * handlers are lost - and the consent gate has to know that before it decides not to ask.
     */
    @Test
    public void testAKindThisModelCannotCreateCountsAsALoss()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("this package HAS the catalog kind", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, true, CATALOG, false));
        // TaskObject is in the mapping, and this test package declares no TaskFormExtInfo.
        assertTrue("a kind this model cannot create loses the node just the same", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, true, "TaskObject", false)); //$NON-NLS-1$
    }

    /**
     * The flag only means anything on the form's OWN attribute list - the list
     * {@code FormUtil.getMainAttribute} reads. A {@code main} on a nested attribute (a table
     * column) names no main attribute, so it must not demote the one the form actually has.
     */
    @Test
    public void testAMainFlagOutsideTheFormsAttributeListDemotesNothing()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        EObject nested = m.addMainAttribute("Column", "String"); //$NON-NLS-1$ //$NON-NLS-2$
        m.detach(nested);

        assertEquals("a flag outside the form's attribute list decides nothing", //$NON-NLS-1$
            List.of(), FormElementWriter.demoteOtherMainAttributes(m.form, nested));
        assertTrue("the form's real main attribute keeps its flag", //$NON-NLS-1$
            FormElementWriter.isMainAttribute(m.attribute));
    }

    /**
     * Promoting a different main attribute CHANGES the ext-info kind, and the platform carries the
     * old node's data across ({@code copyDataOfSameFeatures}) rather than dropping it. For a form
     * root the data that matters is the event handlers bound inside.
     */
    @Test
    public void testAKindChangeCarriesTheBoundHandlersOver()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        m.retypeMainAttribute("InformationRegisterRecordManager.MyRegister"); //$NON-NLS-1$
        assertEquals("InformationRegisterManagerFormExtInfo", //$NON-NLS-1$
            FormElementWriter.syncFormExtInfo(m.form));

        assertEquals("the handlers bound in the old ext-info must survive the kind change", //$NON-NLS-1$
            1, ((List<?>)m.extInfo().eGet(m.extInfoHandlers())).size());
    }

    /** The two categories these tests move between, spelled once. */
    private static final String CATALOG = "CatalogObject"; //$NON-NLS-1$
    private static final String REGISTER = "InformationRegisterRecordManager"; //$NON-NLS-1$

    /**
     * The category the BATCH leaves decides the loss, not the one the model still carries. A batch
     * that retypes the main attribute and re-writes its main flag in one call would otherwise be
     * judged against the type it is replacing - and would promise no loss while deleting the node.
     */
    @Test
    public void testTheLossIsJudgedByTheCategoryTheBatchLeaves()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        // The model still says CatalogObject; the batch is about to write String.
        assertTrue("a retype to an unpaired category in the SAME batch loses the handlers", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, true, "String", false)); //$NON-NLS-1$
        assertFalse("a retype to another PAIRED category only changes the kind", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, true, REGISTER, false));
    }

    /**
     * The consent gate is asked about exactly one shape: the node holds handlers AND the form is
     * left with no kind at all. Everything else - an empty node, or a kind CHANGE, whose data is
     * carried over - loses nothing and must be written without a prompt.
     */
    @Test
    public void testOnlyALossOfBoundHandlersCountsAsDestructive()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$

        assertFalse("an EMPTY node carries nothing to lose", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, false, CATALOG, false));
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        assertTrue("main=false leaves no main attribute, so the bound handlers go with the node", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, false, CATALOG, false));
        assertFalse("re-writing main=true keeps the kind, so nothing is lost", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, true, CATALOG, false));

        // Another attribute takes over: the kind CHANGES, and copySameFeatures carries the
        // handlers across - a change of kind is not a loss.
        EObject register = m.addMainAttribute("Register", //$NON-NLS-1$
            "InformationRegisterRecordManager.MyRegister"); //$NON-NLS-1$
        assertFalse("a kind change carries the handlers over", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, register, true, REGISTER, false));
        assertFalse("and demoting THIS one leaves the other main deciding", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, m.attribute, false, CATALOG, false));
    }

    @Test
    public void testAPromotionToAnUnpairedCategoryIsDestructiveToo()
    {
        FormRootModel m = newFormRootModel("CatalogObject.Goods", true); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", FormElementWriter.syncFormExtInfo(m.form)); //$NON-NLS-1$
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
        EObject unpaired = m.addMainAttribute("Manager", //$NON-NLS-1$
            "InformationRegisterManager.MyRegister"); //$NON-NLS-1$

        assertTrue("promoting an attribute no writer pairs with a kind empties the node", //$NON-NLS-1$
            FormElementWriter.clearsBoundFormExtInfo(m.form, unpaired, true, "InformationRegisterManager", false)); //$NON-NLS-1$
    }

    /**
     * Taking the main flag off is the platform's {@code resetExtInfo}: {@code form.setExtInfo(null)},
     * unconditional, whatever kind the node was and whatever it held. The handlers bound inside go
     * with it, exactly as {@code copyDataOfSameFeatures} no-ops on a null destination.
     */
    @Test
    public void testSyncFormExtInfoClearsTheNodeWhenNoAttributeIsMain()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", false); //$NON-NLS-1$
        m.giveExtInfo("InformationRegisterManagerFormExtInfo"); //$NON-NLS-1$

        assertNull(FormElementWriter.syncFormExtInfo(m.form));
        assertNull("a form with no main attribute carries no root ext-info", m.extInfo()); //$NON-NLS-1$
    }

    @Test
    public void testSyncFormExtInfoIgnoresAnAttributeThatIsNotMain()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", false); //$NON-NLS-1$

        assertNull("only the MAIN attribute decides the form ext-info", //$NON-NLS-1$
            FormElementWriter.syncFormExtInfo(m.form));
        assertNull(m.extInfo());
    }

    @Test
    public void testDuplicateGuardSpansTheRootAndItsExtInfo()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", true); //$NON-NLS-1$
        FormElementWriter.syncFormExtInfo(m.form);

        // Bound where EDT puts it: inside the extInfo.
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        // The ROOT must now refuse the same event: one binding, two lists.
        String duplicate = FormElementWriter.bindEventHandler(m.form, m.rootHandlers, m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1]); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("a binding inside the extInfo is still a binding", duplicate); //$NON-NLS-1$
        assertTrue(duplicate.contains("already exists")); //$NON-NLS-1$
        assertEquals("nothing may be appended to the root", //$NON-NLS-1$
            0, ((List<?>)m.form.eGet(m.rootHandlers)).size());
    }

    @Test
    public void testDuplicateGuardSpansTheExtInfoAndItsRoot()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", true); //$NON-NLS-1$
        FormElementWriter.syncFormExtInfo(m.form);

        // The other direction: bound at the root first (how an older build of this tool left forms).
        assertNull(FormElementWriter.bindEventHandler(m.form, m.rootHandlers, m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$

        String duplicate = FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(),
            m.event, "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1]); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(duplicate);
        assertEquals("nothing may be appended to the extInfo", //$NON-NLS-1$
            0, ((List<?>)m.extInfo().eGet(m.extInfoHandlers())).size());
    }

    @Test
    public void testFindFormHandlerReachesABindingInsideTheExtInfo()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", true); //$NON-NLS-1$
        FormElementWriter.syncFormExtInfo(m.form);
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "BeforeWriteAtServer", null, new String[1])); //$NON-NLS-1$ //$NON-NLS-2$
        EObject bound = (EObject)((List<?>)m.extInfo().eGet(m.extInfoHandlers())).get(0);

        assertSame("delete_metadata and the rebind path address a handler through this lookup", //$NON-NLS-1$
            bound, FormElementWriter.findFormHandler(m.form, "BeforeWriteAtServer")); //$NON-NLS-1$
        assertNull("an event nothing is bound to still answers null", //$NON-NLS-1$
            FormElementWriter.findFormHandler(m.form, "OnReadAtServer")); //$NON-NLS-1$
    }

    /**
     * A duplicate refused inside the root's extInfo names its route only when the handler FQN reaches
     * the very binding the refusal names (issue #628). The FQN of a form event resolves through the
     * form ROOT - {@link FormElementWriter#resolveHandlerContainer} hands rebind and delete the root,
     * whose own list {@link FormElementWriter#findFormHandler} reads first - so the check must ask the
     * root, not the extInfo the binding was attempted on. A binding that lives only inside the extInfo
     * is reached that way and gets the route; in the mixed state an older build left (#592: the same
     * event bound in BOTH lists) the extInfo's own binding is the one refused, the FQN reaches the
     * root's, and naming the route would steer the caller into changing a binding the refusal does
     * not name.
     */
    @Test
    public void testADuplicateInsideTheExtInfoIsRoutedOnlyWhereTheRootReachesIt()
    {
        FormRootModel m = newFormRootModel("InformationRegisterRecordManager.MyRegister", true); //$NON-NLS-1$
        FormElementWriter.syncFormExtInfo(m.form);
        String fqn = "InformationRegister.MyRegister.Form.RecordForm.Handler.BeforeWriteAtServer"; //$NON-NLS-1$
        assertNull(FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "ExtBeforeWrite", null, new String[1], fqn)); //$NON-NLS-1$ //$NON-NLS-2$

        String routed = FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(), m.event,
            "BeforeWriteAtServer", "Other", null, new String[1], fqn); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(routed);
        assertTrue(routed, routed.contains("it is bound to procedure 'ExtBeforeWrite'")); //$NON-NLS-1$
        assertTrue(routed, routed.contains("call modify_metadata on '" + fqn //$NON-NLS-1$
            + "' with a 'procedure' property")); //$NON-NLS-1$

        // The legacy mixed state, built by hand: the guard (rightly) refuses to create it.
        EClass handlerType = ((EReference)m.rootHandlers).getEReferenceType();
        EObject atRoot = handlerType.getEPackage().getEFactoryInstance().create(handlerType);
        atRoot.eSet(handlerType.getEStructuralFeature("event"), m.event); //$NON-NLS-1$
        atRoot.eSet(handlerType.getEStructuralFeature("name"), "RootBeforeWrite"); //$NON-NLS-1$ //$NON-NLS-2$
        @SuppressWarnings("unchecked")
        List<EObject> rootList = (List<EObject>)m.form.eGet(m.rootHandlers);
        rootList.add(atRoot);
        assertSame("the handler FQN now reaches the ROOT's binding", atRoot, //$NON-NLS-1$
            FormElementWriter.findFormHandler(m.form, "BeforeWriteAtServer")); //$NON-NLS-1$

        String unrouted = FormElementWriter.bindEventHandler(m.extInfo(), m.extInfoHandlers(),
            m.event, "BeforeWriteAtServer", "Other", null, new String[1], fqn); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(unrouted);
        assertTrue(unrouted, unrouted.contains("it is bound to procedure 'ExtBeforeWrite'")); //$NON-NLS-1$
        assertFalse(unrouted, unrouted.contains("modify_metadata")); //$NON-NLS-1$
        assertFalse(unrouted, unrouted.contains("delete_metadata")); //$NON-NLS-1$
    }
}
