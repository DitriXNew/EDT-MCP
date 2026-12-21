// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.SnapshotDiff.Difference;

/** The snapshot compares content, not storage: a copy is equal, a real change is named by its path. */
public class ModelSnapshotTest
{
    private static final FormFactory F = FormFactory.eINSTANCE;
    private static final ModelSnapshot.Filter ALL = new ModelSnapshot.Filter()
    {
    };

    @Test
    public void testAFreshCopyHasNoDifferences()
    {
        Form source = form();
        assertEquals(List.of(), diff(source, EcoreUtil.copy(source)));
    }

    @Test
    public void testAChangedTitleIsReportedAtItsPath()
    {
        Form source = form();
        Form base = EcoreUtil.copy(source);
        field(source, "Code").getTitle().put("en", "Item code"); //$NON-NLS-1$ //$NON-NLS-2$

        List<Difference> differences = diff(source, base);

        assertEquals(1, differences.size());
        Difference difference = differences.get(0);
        assertEquals(SnapshotDiff.CHANGED, difference.change());
        assertTrue(difference.path(), difference.path().startsWith("items[Code].title")); //$NON-NLS-1$
        assertEquals("Item code", difference.source()); //$NON-NLS-1$
        assertEquals("Code", difference.base()); //$NON-NLS-1$
    }

    @Test
    public void testLongValuesAreComparedWholeAndShortenedOnlyInTheAnswer()
    {
        // Same 400-character prefix, same length, same String.hashCode(): "Aa" and "BB" collide.
        String prefix = "x".repeat(450); //$NON-NLS-1$
        assertEquals((prefix + "Aa").hashCode(), (prefix + "BB").hashCode()); //$NON-NLS-1$ //$NON-NLS-2$
        Form source = form();
        Form base = EcoreUtil.copy(source);
        field(source, "Code").getTitle().put("en", prefix + "Aa"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        field(base, "Code").getTitle().put("en", prefix + "BB"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        List<Difference> differences = diff(source, base);

        assertEquals(1, differences.size());
        assertEquals(prefix + "Aa", differences.get(0).source()); //$NON-NLS-1$
        String shown = differences.get(0).toMap().get("source"); //$NON-NLS-1$
        assertEquals("x".repeat(400) + "...(452 chars)", shown); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testBinaryValuesAreComparedByEveryByte()
    {
        // Two arrays with equal length and equal Arrays.hashCode must still differ.
        byte[] first = { 0, 31 };
        byte[] second = { 1, 0 };
        assertEquals(java.util.Arrays.hashCode(first), java.util.Arrays.hashCode(second));
        org.eclipse.emf.ecore.EcoreFactory ecore = org.eclipse.emf.ecore.EcoreFactory.eINSTANCE;
        org.eclipse.emf.ecore.EClass picture = ecore.createEClass();
        picture.setName("Picture"); //$NON-NLS-1$
        EAttribute binary = ecore.createEAttribute();
        binary.setName("content"); //$NON-NLS-1$
        binary.setEType(org.eclipse.emf.ecore.EcorePackage.Literals.EBYTE_ARRAY);
        picture.getEStructuralFeatures().add(binary);
        org.eclipse.emf.ecore.EPackage pack = ecore.createEPackage();
        pack.setName("snapshot"); //$NON-NLS-1$
        pack.getEClassifiers().add(picture);
        org.eclipse.emf.ecore.EObject a = EcoreUtil.create(picture);
        org.eclipse.emf.ecore.EObject b = EcoreUtil.create(picture);
        a.eSet(binary, first);
        b.eSet(binary, second);

        assertEquals(1, SnapshotDiff.compare(ModelSnapshot.of(a, ALL), ModelSnapshot.of(b, ALL)).size());
    }

    @Test
    public void testTheStoredOrderOfAMapDoesNotCount()
    {
        Form source = form();
        Form base = EcoreUtil.copy(source);
        field(source, "Code").getTitle().put("ru", "Code ru"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        field(base, "Code").getTitle().clear(); //$NON-NLS-1$
        field(base, "Code").getTitle().put("ru", "Code ru"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        field(base, "Code").getTitle().put("en", "Code"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(List.of(), diff(source, base));
    }

    @Test
    public void testAFeatureSetToItsDefaultReadsAsUnset()
    {
        Form source = form();
        Form base = EcoreUtil.copy(source);
        FormField field = field(base, "Code"); //$NON-NLS-1$
        EAttribute defaulted = null;
        for (EAttribute attribute : field.eClass().getEAllAttributes())
        {
            if (!attribute.isMany() && attribute.isChangeable() && !attribute.isDerived()
                && attribute.getDefaultValue() != null && !field.eIsSet(attribute))
            {
                defaulted = attribute;
                break;
            }
        }
        assertNotNull("a form field has an attribute with a default", defaulted); //$NON-NLS-1$
        field.eSet(defaulted, defaulted.getDefaultValue());

        assertEquals(List.of(), diff(source, base));
    }

    @Test
    public void testAddedRemovedAndReorderedItemsAreReported()
    {
        Form source = form();
        Form base = EcoreUtil.copy(source);
        source.getItems().add(F.createFormField());
        ((FormField)source.getItems().get(2)).setName("Added"); //$NON-NLS-1$
        source.getItems().move(0, 1);
        base.getItems().add(named("Removed")); //$NON-NLS-1$

        List<String> changes = diff(source, base).stream().map(d -> d.change() + " " + d.path()) //$NON-NLS-1$
            .collect(Collectors.toList());

        assertEquals(List.of("added items[Added]", "removed items[Removed]", "reordered items"), changes); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testAChangeInsideAGroupNamesTheNestedPath()
    {
        Form source = form();
        FormGroup group = F.createFormGroup();
        group.setName("Header"); //$NON-NLS-1$
        group.getItems().add(named("Inner")); //$NON-NLS-1$
        source.getItems().add(group);
        Form base = EcoreUtil.copy(source);
        ((FormField)group.getItems().get(0)).getTitle().put("en", "Inner title"); //$NON-NLS-1$ //$NON-NLS-2$

        List<Difference> differences = diff(source, base);

        assertEquals(1, differences.size());
        assertTrue(differences.get(0).path(), differences.get(0).path().startsWith("items[Header].items[Inner].title")); //$NON-NLS-1$
    }

    private static List<Difference> diff(Form source, Form base)
    {
        return SnapshotDiff.compare(ModelSnapshot.of(source, ALL), ModelSnapshot.of(base, ALL));
    }

    private static Form form()
    {
        Form form = F.createForm();
        FormField code = named("Code"); //$NON-NLS-1$
        code.getTitle().put("en", "Code"); //$NON-NLS-1$ //$NON-NLS-2$
        form.getItems().add(code);
        form.getItems().add(named("Description")); //$NON-NLS-1$
        return form;
    }

    private static FormField named(String name)
    {
        FormField field = F.createFormField();
        field.setName(name);
        return field;
    }

    private static FormField field(Form form, String name)
    {
        return (FormField)form.getItems().stream().filter(item -> name.equals(item.getName())).findFirst()
            .orElseThrow();
    }
}
