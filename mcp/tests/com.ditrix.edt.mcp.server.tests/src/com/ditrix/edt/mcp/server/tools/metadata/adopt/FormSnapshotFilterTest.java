// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.EventHandler;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.SnapshotDiff.Difference;

/**
 * The stored base copy of an adopted form holds less than its source: EDT's copier drops handlers, ids, the
 * attributes the extension did not adopt and the data paths that start at them. None of that is staleness.
 */
public class FormSnapshotFilterTest
{
    private static final FormFactory F = FormFactory.eINSTANCE;

    @Test
    public void testAFreshAdoptionOfAnItemFormIsUpToDate()
    {
        // The shape of an adopted item form: the source binds its fields to the main attribute 'Object',
        // which the extension did not adopt, so the base copy has neither the attribute nor the paths.
        Form source = itemForm();
        Form base = baseCopy(source);
        Form extension = EcoreUtil.copy(base);

        assertEquals(List.of(), diff(source, base, extension));
    }

    @Test
    public void testAChangedSourceItemIsReported()
    {
        Form source = itemForm();
        Form base = baseCopy(source);
        Form extension = EcoreUtil.copy(base);
        field(source, "Code").getTitle().put("en", "Item code"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        List<Difference> differences = diff(source, base, extension);

        assertEquals(1, differences.size());
        assertTrue(differences.get(0).path(), differences.get(0).path().startsWith("items[Code].title")); //$NON-NLS-1$
    }

    @Test
    public void testAnAddedSourceItemIsReported()
    {
        Form source = itemForm();
        Form base = baseCopy(source);
        Form extension = EcoreUtil.copy(base);
        source.getItems().add(field("Comment", "Object", "Comment")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        List<Difference> differences = diff(source, base, extension);

        assertEquals(1, differences.size());
        assertEquals(SnapshotDiff.ADDED, differences.get(0).change());
        assertEquals("items[Comment]", differences.get(0).path()); //$NON-NLS-1$
    }

    @Test
    public void testHandlersIdsAndNotAdoptedAttributesAreNotStaleness()
    {
        Form source = itemForm();
        Form base = baseCopy(source);
        Form extension = EcoreUtil.copy(base);
        EventHandler handler = F.createEventHandler();
        handler.setName("OnOpen"); //$NON-NLS-1$
        source.getHandlers().add(handler);
        source.getAttributes().add(attribute("Extra", 7)); //$NON-NLS-1$
        field(source, "Code").setId(99); //$NON-NLS-1$

        assertEquals(List.of(), diff(source, base, extension));
    }

    @Test
    public void testAnAdoptedAttributeIsComparedAndItsIdIsNot()
    {
        Form source = itemForm();
        source.getAttributes().add(attribute("List", 2)); //$NON-NLS-1$
        Form base = baseCopy(source);
        FormAttribute copied = attribute("List", 40); //$NON-NLS-1$
        base.getAttributes().add(copied);
        Form extension = EcoreUtil.copy(base);
        extension.getAttributes().get(0).setAdopted(Boolean.TRUE);

        assertEquals(List.of(), diff(source, base, extension));

        source.getAttributes().get(1).getTitle().put("en", "Rows"); //$NON-NLS-1$ //$NON-NLS-2$
        List<Difference> differences = diff(source, base, extension);
        assertEquals(1, differences.size());
        assertTrue(differences.get(0).path(), differences.get(0).path().startsWith("attributes[List].title")); //$NON-NLS-1$
    }

    @Test
    public void testAnAttributeTheExtensionAddedItselfDoesNotCount()
    {
        Form source = itemForm();
        source.getAttributes().add(attribute("List", 2)); //$NON-NLS-1$
        Form base = baseCopy(source);
        Form extension = EcoreUtil.copy(base);
        FormAttribute own = attribute("List", 5); //$NON-NLS-1$
        own.setAdopted(Boolean.FALSE);
        extension.getAttributes().add(own);

        assertEquals(List.of(), diff(source, base, extension));
    }

    private static List<Difference> diff(Form source, Form base, Form extension)
    {
        FormSnapshotFilter filter = FormSnapshotFilter.forExtensionForm(extension);
        return SnapshotDiff.compare(ModelSnapshot.of(source, filter), ModelSnapshot.of(base, filter));
    }

    /** The base copy EDT stores for an extension that adopted no form attribute. */
    private static Form baseCopy(Form source)
    {
        Form base = EcoreUtil.copy(source);
        base.getAttributes().clear();
        base.getHandlers().clear();
        for (Object item : base.getItems())
        {
            if (item instanceof FormField field)
            {
                field.setDataPath(null);
            }
        }
        return base;
    }

    private static Form itemForm()
    {
        Form form = F.createForm();
        form.getAttributes().add(attribute("Object", 1)); //$NON-NLS-1$
        FormField code = field("Code", "Object", "Code"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        code.setId(1);
        form.getItems().add(code);
        form.getItems().add(field("Description", "Object", "Description")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return form;
    }

    private static FormAttribute attribute(String name, int id)
    {
        FormAttribute attribute = F.createFormAttribute();
        attribute.setName(name);
        attribute.setId(id);
        return attribute;
    }

    private static FormField field(String name, String... segments)
    {
        FormField field = F.createFormField();
        field.setName(name);
        DataPath path = F.createDataPath();
        path.getSegments().addAll(List.of(segments));
        field.setDataPath(path);
        return field;
    }

    private static FormField field(Form form, String name)
    {
        return (FormField)form.getItems().stream().filter(item -> name.equals(item.getName())).findFirst()
            .orElseThrow();
    }
}
