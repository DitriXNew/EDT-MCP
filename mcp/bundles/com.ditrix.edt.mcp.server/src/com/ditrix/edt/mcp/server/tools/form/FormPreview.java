// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.form;

import org.eclipse.swt.graphics.Rectangle;

import com._1c.g5.v8.dt.form.model.FormItem;

/** The preview of one open form editor on EDT 2027.1 or newer. Called off the UI thread. */
interface FormPreview
{
    /** Starts a new render; {@link #rendered()} then answers for that render only. */
    void refresh() throws Exception; // NOSONAR reflective boundary

    /** Whether EDT has answered the latest render. Throws a refusal when that render failed. */
    boolean rendered() throws Exception; // NOSONAR reflective boundary

    /** Asks for a viewport of that size, away from the screen and without touching the workbench. */
    void resize(int width, int height);

    /** The current pixels, or {@code null} while the preview is not ready to be read. */
    RenderedFrame frame() throws Exception; // NOSONAR reflective boundary

    /** The form inside the frame, or {@code null} when the viewport cuts it. */
    Rectangle formArea(RenderedFrame frame);

    /** Whether the editor has a selection, which the preview outlines. */
    boolean hasSelection() throws Exception; // NOSONAR reflective boundary

    /**
     * Selects in the preview only: EDT opens the enclosing pages, scrolls to the item and outlines it.
     *
     * @param item the item, or {@code null} for no selection
     * @return {@code false} when the preview does not take a selection yet
     */
    boolean select(FormItem item) throws Exception; // NOSONAR reflective boundary

    /** Selects the form itself: it is always drawn, with an outline along its edges. Same answer as {@link #select}. */
    boolean selectForm() throws Exception; // NOSONAR reflective boundary

    /** Whether the next frame already shows a selection that was just made. */
    boolean selectsAtOnce();

    /** Shows the editor's own selection again. */
    void restoreSelection() throws Exception; // NOSONAR reflective boundary

    /** Starts the preview over with its default pages and the editor's own selection; {@link #rendered()} tells when. */
    void startOver() throws Exception; // NOSONAR reflective boundary

    /** Gives the preview its place in the editor back. */
    void release() throws Exception; // NOSONAR reflective boundary
}
