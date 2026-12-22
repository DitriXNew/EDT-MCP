// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.junit.Test;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.ManagedFormGroupType;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** The capture protocol against a scripted preview and an injected clock. */
public class FormPreviewCaptureTest
{
    private static final int FORM_COLOR = 0xBFCDDB;
    private static final int OUTLINE = 0x1E90FF;
    private static final int TEXT = 0x333333;

    private long millis;
    private final Form form = FormFactory.eINSTANCE.createForm();
    private final FormGroup outer = group("Outer", 1, ManagedFormGroupType.PAGES); //$NON-NLS-1$
    private final FormGroup outA = group("OutA", 2, ManagedFormGroupType.PAGE); //$NON-NLS-1$
    private final FormGroup outB = group("OutB", 3, ManagedFormGroupType.PAGE); //$NON-NLS-1$
    private final FormGroup inner = group("Inner", 4, ManagedFormGroupType.PAGES); //$NON-NLS-1$
    private final FormGroup inA = group("InA", 5, ManagedFormGroupType.PAGE); //$NON-NLS-1$
    private final FormGroup inB = group("InB", 6, ManagedFormGroupType.PAGE); //$NON-NLS-1$
    private final FormField head = field("Head", 7); //$NON-NLS-1$
    private final FormField field = field("Target", 8); //$NON-NLS-1$

    public FormPreviewCaptureTest()
    {
        form.getItems().add(head);
        form.getItems().add(outer);
        outer.getItems().add(outA);
        outer.getItems().add(outB);
        outB.getItems().add(inner);
        inner.getItems().add(inA);
        inner.getItems().add(inB);
        inB.getItems().add(field);
    }

    private static FormGroup group(String name, int id, ManagedFormGroupType type)
    {
        FormGroup group = FormFactory.eINSTANCE.createFormGroup();
        group.setName(name);
        group.setId(id);
        group.setType(type);
        return group;
    }

    private static FormField field(String name, int id)
    {
        FormField field = FormFactory.eINSTANCE.createFormField();
        field.setName(name);
        field.setId(id);
        return field;
    }

    /** Paints the state the capture asked for: a page colour, an outline for a selection, black or cut frames. */
    private final class Preview implements FormPreview
    {
        final List<String> calls = new ArrayList<>();
        final Map<List<Object>, RenderedFrame> painted = new HashMap<>();
        int formWidth = 60;
        int formHeight = 40;
        int blankFrames;
        boolean neverPainted;
        boolean emptyForm;
        boolean answered = true;
        boolean editorSelection = true;
        boolean pagesStick;
        /** The preview ignores this many selections, as a busy render process does. */
        int ignoredSelections;
        boolean atOnce;
        boolean drawsAfterStartOver = true;
        FormItem hidden;
        /** The page of the outer and of the inner group; 0 is the first one. */
        int outerPage;
        int innerPage;
        boolean outlined = true;
        boolean formOutlined;
        int width;
        int height;
        long startsUntil;

        @Override
        public void refresh()
        {
            calls.add("refresh"); //$NON-NLS-1$
        }

        @Override
        public boolean rendered()
        {
            return answered && millis >= startsUntil;
        }

        @Override
        public void resize(int newWidth, int newHeight)
        {
            calls.add("resize " + newWidth + 'x' + newHeight); //$NON-NLS-1$
            width = newWidth;
            height = newHeight;
        }

        @Override
        public RenderedFrame frame()
        {
            if (neverPainted || blankFrames-- > 0)
            {
                return new RenderedFrame(4, 4, new int[16]);
            }
            // The page index is the colour, so two pages never look the same.
            int shade = FORM_COLOR + outerPage * 16 + (outerPage == 1 ? innerPage : 0);
            return painted.computeIfAbsent(
                List.of(width, height, formWidth, formHeight, shade, outlined, emptyForm, formOutlined),
                state -> paint(shade));
        }

        private RenderedFrame paint(int shade)
        {
            RenderedFrame plain = RenderedFrameTest.formIn(width, height, formWidth, formHeight, shade);
            var image = plain.toImageData();
            if (!emptyForm)
            {
                image.setPixel(1, 1, TEXT);
            }
            if (outlined)
            {
                image.setPixel(0, 0, OUTLINE);
            }
            for (int x = 0; formOutlined && x < formWidth; x++)
            {
                image.setPixel(x, 0, OUTLINE);
                image.setPixel(x, formHeight - 1, OUTLINE);
            }
            for (int y = 0; formOutlined && y < formHeight; y++)
            {
                image.setPixel(0, y, OUTLINE);
                image.setPixel(formWidth - 1, y, OUTLINE);
            }
            return RenderedFrame.of(image);
        }

        @Override
        public Rectangle formArea(RenderedFrame frame)
        {
            return frame.borderedForm();
        }

        @Override
        public boolean hasSelection()
        {
            return editorSelection;
        }

        @Override
        public boolean select(FormItem item)
        {
            calls.add("select " + (item == null ? "-" : item.getName())); //$NON-NLS-1$ //$NON-NLS-2$
            if (ignoredSelections-- > 0)
            {
                return true;
            }
            formOutlined = false;
            outlined = item != null && item != hidden;
            if (item == null || item == hidden || pagesStick && calls.contains("select Target") && item != field) //$NON-NLS-1$
            {
                return true;
            }
            for (var at = (org.eclipse.emf.ecore.EObject)item; at != null; at = at.eContainer())
            {
                innerPage = at == inA ? 0 : at == inB ? 1 : innerPage;
                outerPage = at == outA ? 0 : at == outB ? 1 : outerPage;
            }
            return true;
        }

        @Override
        public boolean selectForm()
        {
            calls.add("select form"); //$NON-NLS-1$
            if (ignoredSelections-- <= 0)
            {
                outlined = false;
                formOutlined = true;
            }
            return true;
        }

        @Override
        public boolean selectsAtOnce()
        {
            return atOnce;
        }

        @Override
        public void restoreSelection()
        {
            calls.add("restoreSelection"); //$NON-NLS-1$
        }

        @Override
        public void startOver()
        {
            calls.add("startOver"); //$NON-NLS-1$
            startsUntil = millis + 5_000;
            answered = drawsAfterStartOver;
        }

        @Override
        public void release()
        {
            calls.add("release"); //$NON-NLS-1$
        }

        String last(int count)
        {
            return String.join(",", calls.subList(calls.size() - count, calls.size())); //$NON-NLS-1$
        }
    }

    private final Preview preview = new Preview();
    private FormPreviewCapture.Bounds bounds = FormPreviewCapture.IMAGE;

    private RenderedFrame capture(FormItem item, boolean refresh) throws Exception
    {
        return new FormPreviewCapture(preview, () -> TimeUnit.MILLISECONDS.toNanos(millis), pause -> {
            millis += pause;
            return true;
        }, bounds).capture(item == null ? null : FormPreviewCapture.Target.of(item.getName(), item), refresh);
    }

    private String refusal(FormItem item, boolean refresh) throws Exception
    {
        try
        {
            capture(item, refresh);
        }
        catch (IllegalStateException e)
        {
            assertTrue("a refusal, not a defect: " + e, e instanceof Refusals.Marker); //$NON-NLS-1$
            return e.getMessage();
        }
        fail("an image was returned"); //$NON-NLS-1$
        return null;
    }

    @Test
    public void aPlainCaptureIsTheFormWithoutTheOutlineOrTheBorder() throws Exception
    {
        preview.blankFrames = 3;
        RenderedFrame image = capture(null, false);
        assertEquals(60, image.width());
        assertEquals(40, image.height());
        assertEquals("the editor's outline is not part of the form", FORM_COLOR, image.toImageData().getPixel(0, 0)); //$NON-NLS-1$
        assertFalse(preview.calls.contains("refresh")); //$NON-NLS-1$
        assertEquals("select -,release,restoreSelection", preview.last(3)); //$NON-NLS-1$
    }

    @Test
    public void aFormLargerThanTheViewportGetsMoreRoom() throws Exception
    {
        preview.formHeight = 5000;
        RenderedFrame image = capture(null, false);
        assertEquals(60, image.width());
        assertEquals(5000, image.height());
        assertEquals(List.of("resize 2048x2048", "resize 2048x4096", "resize 2048x8192"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            preview.calls.stream().filter(call -> call.startsWith("resize")).toList()); //$NON-NLS-1$
    }

    @Test
    public void aFormOverTheBoundIsRefusedNotCut() throws Exception
    {
        preview.formHeight = 9000;
        String refusal = refusal(null, false);
        assertTrue(refusal, refusal.contains("does not fit 2048x8192 pixels")); //$NON-NLS-1$
        assertEquals("release,restoreSelection", preview.last(2)); //$NON-NLS-1$
    }

    /** The bounds of an image divided by 32 in both directions: the frames stay small. */
    private List<String> resizesOfAForm(int width, int height, boolean fits) throws Exception
    {
        bounds = new FormPreviewCapture.Bounds(64, 256, FormPreviewCapture.IMAGE.maxPixels() / (32 * 32));
        preview.formWidth = width;
        preview.formHeight = height;
        if (fits)
        {
            RenderedFrame image = capture(null, false);
            assertEquals(width, image.width());
            assertEquals(height, image.height());
        }
        else
        {
            String refusal = refusal(null, false);
            assertTrue(refusal, refusal.contains("does not fit " + preview.width + 'x' + preview.height + " pixels")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return preview.calls.stream().filter(call -> call.startsWith("resize")).toList(); //$NON-NLS-1$
    }

    @Test
    public void aFormOverTheDoubledSidesGetsTheLargestViewportTheBoundAllows() throws Exception
    {
        assertEquals(List.of("resize 64x64", "resize 128x128", "resize 197x198"), resizesOfAForm(156, 156, true)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void aFormOverTheLargestViewportIsRefusedAfterOneMoreStep() throws Exception
    {
        assertEquals(List.of("resize 64x64", "resize 128x128", "resize 197x198"), resizesOfAForm(210, 210, false)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void aSingleSideGetsThePixelsTheOtherLeaves()
    {
        FormPreviewCapture.Bounds image = FormPreviewCapture.IMAGE;
        assertEquals(new Point(4096, 4096), image.larger(2048, 2048, true, true));
        assertEquals(new Point(6324, 6325), image.larger(4096, 4096, true, true));
        assertEquals(new Point(4882, 8192), image.larger(4096, 8192, true, false));
        assertEquals(new Point(4882, 8192), image.larger(4096, 8192, true, true));
        assertEquals(new Point(8192, 4882), image.larger(8192, 4096, false, true));
    }

    @Test
    public void nothingIsLargerThanTheClampedViewport()
    {
        FormPreviewCapture.Bounds image = FormPreviewCapture.IMAGE;
        for (Point last : List.of(new Point(6324, 6325), new Point(4882, 8192), new Point(8192, 4882)))
        {
            assertTrue(image.fit(last.x, last.y));
            assertEquals(last, image.larger(last.x, last.y, true, true));
            assertEquals(last, image.larger(last.x, last.y, true, false));
            assertEquals(last, image.larger(last.x, last.y, false, true));
        }
    }

    @Test
    public void aBlankPreviewIsRefusedInBoundedTime() throws Exception
    {
        preview.neverPainted = true;
        String refusal = refusal(null, false);
        assertTrue(refusal, refusal.contains("stayed blank")); //$NON-NLS-1$
        assertTrue(millis >= FormPreviewCapture.FRAME_MS && millis < FormPreviewCapture.FRAME_MS * 2);
        assertEquals("release,restoreSelection", preview.last(2)); //$NON-NLS-1$
    }

    @Test
    public void aBorderAroundNothingIsRefusedAsBlank() throws Exception
    {
        preview.emptyForm = true;
        preview.editorSelection = false;
        preview.outlined = false;
        String refusal = refusal(null, false);
        assertTrue(refusal, refusal.contains("stayed blank")); //$NON-NLS-1$
    }

    /** The preview keeps the outline of a drawn item: an image with the outline is not the form. */
    @Test
    public void anOutlineThatStaysIsRefused() throws Exception
    {
        preview.ignoredSelections = Integer.MAX_VALUE;
        String refusal = refusal(null, false);
        assertTrue(refusal, refusal.contains("without its selection outline")); //$NON-NLS-1$
        assertTrue(millis < FormPreviewCapture.FRAME_MS * 2);
        assertEquals("release,restoreSelection", preview.last(2)); //$NON-NLS-1$
    }

    @Test
    public void anOutlineAroundNothingIsRefused() throws Exception
    {
        preview.emptyForm = true;
        String refusal = refusal(null, false);
        assertTrue(refusal, refusal.contains("without its selection outline")); //$NON-NLS-1$
    }

    @Test
    public void aLatePreviewIsAskedUntilTheOutlineIsGone() throws Exception
    {
        preview.ignoredSelections = 1;
        RenderedFrame image = capture(null, false);
        assertEquals(FORM_COLOR, image.toImageData().getPixel(0, 0));
        assertEquals("select -,select form,select -,release,restoreSelection", preview.last(5)); //$NON-NLS-1$
    }

    /** The editor's selection is an item the form does not draw: there is no outline to remove. */
    @Test
    public void aSelectedHiddenItemDoesNotStopTheCapture() throws Exception
    {
        preview.outlined = false;
        assertEquals(FORM_COLOR, capture(null, false).toImageData().getPixel(0, 0));
        preview.calls.clear();
        preview.atOnce = true;
        assertEquals(FORM_COLOR, capture(null, false).toImageData().getPixel(0, 0));
        assertFalse("a frame drawn on request needs no proof", preview.calls.contains("select form")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRenderWithoutAnAnswerIsRefusedAndNothingIsRead() throws Exception
    {
        preview.answered = false;
        String refusal = refusal(null, true);
        assertTrue(refusal, refusal.contains("refresh=true was requested but the form could not be re-rendered in time")); //$NON-NLS-1$
        assertEquals(List.of("refresh"), preview.calls); //$NON-NLS-1$
        assertTrue(refusal(null, false).startsWith("EDT has not rendered the form in time")); //$NON-NLS-1$
    }

    @Test
    public void showElementOpensThePageAndPutsTheDefaultPagesBack() throws Exception
    {
        RenderedFrame plain = capture(null, false);
        preview.calls.clear();
        preview.outlined = true;
        RenderedFrame shown = capture(field, false);
        assertFalse("another page is another image", shown.sameAs(plain)); //$NON-NLS-1$
        assertFalse("the outline of the element is not part of the image", //$NON-NLS-1$
            shown.toImageData().getPixel(0, 0) == OUTLINE);
        assertEquals(0, preview.outerPage);
        assertEquals(0, preview.innerPage);
        assertEquals("select -,select Target,select -,select InA,select OutA,select Head,select -,release,restoreSelection", //$NON-NLS-1$
            preview.last(9));
        assertTrue(capture(null, false).sameAs(plain));
    }

    @Test
    public void anElementAlreadyInViewChangesNothing() throws Exception
    {
        RenderedFrame plain = capture(null, false);
        preview.calls.clear();
        assertTrue(capture(head, false).sameAs(plain));
        assertEquals("select Head,select -,release,restoreSelection", preview.last(4)); //$NON-NLS-1$
    }

    @Test
    public void pagesThatDoNotComeBackStartThePreviewOver() throws Exception
    {
        preview.pagesStick = true;
        assertNotNull(capture(field, false));
        assertEquals("startOver,release,restoreSelection", preview.last(3)); //$NON-NLS-1$
        assertTrue("the editor shows the form again when the call ends", preview.rendered()); //$NON-NLS-1$
    }

    @Test
    public void aPreviewThatDoesNotStartOverIsReported() throws Exception
    {
        preview.pagesStick = true;
        preview.drawsAfterStartOver = false;
        String refusal = refusal(field, false);
        assertTrue(refusal, refusal.contains("could not be returned to the page")); //$NON-NLS-1$
        assertEquals("startOver,release,restoreSelection", preview.last(3)); //$NON-NLS-1$
    }

    @Test
    public void anElementThePreviewDoesNotDrawIsRefusedByName() throws Exception
    {
        preview.hidden = field;
        String refusal = refusal(field, false);
        assertTrue(refusal, refusal.contains("does not draw element 'Target'")); //$NON-NLS-1$
        assertEquals("startOver,release,restoreSelection", preview.last(3)); //$NON-NLS-1$
    }

    @Test
    public void aCancelledCaptureStillGivesThePreviewBack() throws Exception
    {
        try
        {
            new FormPreviewCapture(preview, () -> 0, pause -> false).capture(null, false);
            fail("the pause was interrupted"); //$NON-NLS-1$
        }
        catch (IllegalStateException e)
        {
            assertEquals("The screenshot was cancelled.", e.getMessage()); //$NON-NLS-1$
        }
        assertEquals("release,restoreSelection", preview.last(2)); //$NON-NLS-1$
    }
}
