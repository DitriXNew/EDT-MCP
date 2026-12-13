/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.OptionalLong;

import org.eclipse.swt.widgets.Shell;

/** UI boundary of the consent gate. The gate owns the deadline and the decision. */
public interface ConsentPrompt
{
    @FunctionalInterface
    interface Factory
    {
        ConsentPrompt create(Shell shell, String toolName, ConsentPreview preview, int waitSeconds);
    }

    /** Told of a button press at the press, before the dialog closes. */
    @FunctionalInterface
    interface AnswerListener
    {
        /**
         * @param buttonId the pressed button's id
         * @param atNanos when it was pressed ({@link System#nanoTime()})
         */
        void answered(int buttonId, long atNanos);
    }

    void setAnswerListener(AnswerListener listener);

    OptionalLong answeredAtNanos();

    void setCutoffNanos(long cutoff);

    void create();

    int open();

    Shell getShell();

    boolean close();
}
