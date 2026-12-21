/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.swt.graphics.ImageData;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;
import com.ditrix.edt.mcp.server.utils.EditorScreenshotHelper;
import com.ditrix.edt.mcp.server.utils.EditorScreenshotHelper.CaptureResult;
import com.ditrix.edt.mcp.server.utils.FormPageSwitchTest;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe.NativeRenderMode;

/**
 * Tests for {@link GetFormScreenshotTool}.
 * <p>
 * Covers tool metadata, the IMAGE response type, the input schema, and the
 * "projectName is required when formPath is specified" validation that returns
 * before any {@code Display} access. Capturing the form needs a live workbench
 * with the WYSIWYG editor and is covered by the E2E suite.
 */
public class GetFormScreenshotToolTest
{
    @Test
    public void testName()
    {
        assertEquals("get_form_screenshot", new GetFormScreenshotTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(GetFormScreenshotTool.NAME, new GetFormScreenshotTool().getName());
    }

    @Test
    public void testResponseTypeImage()
    {
        assertEquals(ResponseType.IMAGE, new GetFormScreenshotTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new GetFormScreenshotTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new GetFormScreenshotTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"fqn\"")); //$NON-NLS-1$
        assertFalse(schema.contains("\"formPath\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"refresh\"")); //$NON-NLS-1$
        assertTrue(schema.contains("\"showElement\"")); //$NON-NLS-1$
        // The refresh contract: a forced re-render either happens or the tool errors; it must
        // never silently return a stale image, and the schema documents that.
        assertTrue(schema.contains("re-render")); //$NON-NLS-1$
    }

    @Test
    public void testGuideHasMigratedDetail()
    {
        String guide = new GetFormScreenshotTool().getGuide();
        assertNotNull(guide);
        assertTrue(guide.length() > 0);
        // Detail moved out of the slimmed description/schema must live in the guide.
        assertTrue(guide.contains("nativeFormBufferedLayoutRender")); //$NON-NLS-1$
        assertTrue(guide.contains("CommonForm")); //$NON-NLS-1$
    }

    // ==================== Argument validation (no live workbench needed) ====================

    @Test
    public void testFqnWithoutProjectName()
    {
        Map<String, String> params = new HashMap<>();
        params.put("fqn", "Catalog.Products.Form.ItemForm"); //$NON-NLS-1$ //$NON-NLS-2$
        String result = text(new GetFormScreenshotTool().execute(params));
        assertTrue(result, result.contains("projectName is required when fqn is specified")); //$NON-NLS-1$
    }

    @Test
    public void testANonFormFqnIsRefusedWithTheShapeInBothLanguages()
    {
        for (String bad : new String[] { "Catalog.Products", "Catalog.Products.Attribute.Price", //$NON-NLS-1$ //$NON-NLS-2$
            "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.\u0422\u043e\u0432\u0430\u0440\u044b" }) // Справочник.Товары
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("fqn", bad); //$NON-NLS-1$
            String result = text(new GetFormScreenshotTool().execute(params));
            assertTrue(result, result.contains("'" + bad + "' is not a form FQN")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(result, result.contains("Catalog.Products.Form.ItemForm")); //$NON-NLS-1$
        }
    }

    @Test
    public void testANestedFormIsRefusedBeforeAnyLookup()
    {
        for (String nested : new String[] { "ExternalDataSource.Eds.Table.T.Form.F", //$NON-NLS-1$
            "\u0412\u043d\u0435\u0448\u043d\u0438\u0439\u0418\u0441\u0442\u043e\u0447\u043d\u0438\u043a\u0414\u0430\u043d\u043d\u044b\u0445.Eds.\u0422\u0430\u0431\u043b\u0438\u0446\u0430.T.\u0424\u043e\u0440\u043c\u0430.F" })
        {
            Map<String, String> params = new HashMap<>();
            params.put("projectName", "P"); //$NON-NLS-1$ //$NON-NLS-2$
            params.put("fqn", nested); //$NON-NLS-1$
            String result = text(new GetFormScreenshotTool().execute(params));
            assertTrue(result, result.contains("not supported")); //$NON-NLS-1$
        }
    }

    /** One line of the answer: a YAML scalar may be folded and quotes doubled. */
    private static String text(String result)
    {
        return result.replaceAll("\\s+", " ").replace("''", "'"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    // ==================== showElement: a failed restore is never hidden ====================

    /** Controller stand-in that always has the mapping root ready. */
    private static final class ReadyController
    {
        @SuppressWarnings("unused") // invoked reflectively (MappingController.getMappingRoot(Class))
        Object getMappingRoot(Class<?> mappingClass)
        {
            return new FormPageSwitchTest.FakeMapping();
        }
    }

    /** A WYSIWYG viewer whose control is gone, so the print fallback has no image either. */
    public static final class ViewerWithoutControl
    {
        public Object getControl()
        {
            return null;
        }
    }

    /** The reflectively driven editor surface: renders run until render {@code throwOnRender}, no image. */
    private static final class EditorWithoutImage
    {
        @SuppressWarnings("unused") // read reflectively
        final Form form;
        @SuppressWarnings("unused") // read reflectively
        final ReadyController controller = new ReadyController();
        @SuppressWarnings("unused") // read reflectively
        Object hippoSession = new Object();
        int renders;
        int throwOnRender = Integer.MAX_VALUE;

        EditorWithoutImage(Form form)
        {
            this.form = form;
        }

        @SuppressWarnings("unused") // invoked reflectively (the synchronous render body)
        private void rebuildInternal(Object renderedForm, FormPageSwitchTest.FakeMapping mapping,
            FormPageSwitchTest.FakeEvent event, boolean updateOnly)
        {
            if (renders++ == throwOnRender)
            {
                throw new IllegalStateException("render failed"); //$NON-NLS-1$
            }
            hippoSession = new Object();
        }

        @SuppressWarnings("unused") // invoked reflectively (readFormImageData)
        private ImageData getFormImageData()
        {
            return null;
        }
    }

    @Test
    public void testImageReadFailureCarriesTheRestoreFailure()
    {
        Form form = FormFactory.eINSTANCE.createForm();
        FormGroup pages = FormFactory.eINSTANCE.createFormGroup();
        pages.setType(ManagedFormGroupType.PAGES);
        FormGroup page = FormFactory.eINSTANCE.createFormGroup();
        page.setType(ManagedFormGroupType.PAGE);
        FormField field = FormFactory.eINSTANCE.createFormField();
        field.setName("Target"); //$NON-NLS-1$
        field.setId(7);
        page.getItems().add(field);
        pages.getItems().add(page);
        form.getItems().add(pages);
        EditorWithoutImage editor = new EditorWithoutImage(form);
        editor.throwOnRender = 2; // the switch's select and frame-clear render, then the restore throws
        EditorScreenshotHelper.ShowElementTarget target = EditorScreenshotHelper.resolveShowElement(editor, "Target"); //$NON-NLS-1$
        assertNull(target.getError());

        CaptureResult result = GetFormScreenshotTool.captureShowingElement(editor, new ViewerWithoutControl(), true,
            null, target);

        assertFalse(result.isSuccess());
        assertTrue(result.getError(), result.getError().contains("Form image data is not available")); //$NON-NLS-1$
        assertTrue("the caller must learn the editor was left switched: " + result.getError(), //$NON-NLS-1$
            result.getError().contains("could not be returned to the page it showed before")); //$NON-NLS-1$
        assertEquals(3, editor.renders);
    }

    @Test
    public void noImageSourceRefusesBeforeDisplayAccess()
    {
        var absent = NativeRenderMode.ABSENT;
        String advice = GetFormScreenshotTool.renderFailureAdvice(absent, absent, true);
        assertTrue(advice.contains("EDT 2027.1 exposes no form image"));
        assertTrue(advice.contains("get_form_layout_snapshot"));
        assertTrue(!advice.contains("Buffered"));
        if (NativeRenderModeProbe.hasRenderingPreferences())
            assertTrue(new GetFormScreenshotTool().execute(Map.of("refresh", "true")).contains(advice));
    }
}
