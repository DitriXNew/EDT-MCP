/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.e1c.langtool.v8.dt.cli.api;

/**
 * Test double of LanguageTool's CLI-API exception, under its exact name. Part of the signature by
 * which the server recognises a LanguageTool refusal is this class name (it has no build-time
 * dependency on LanguageTool, which is not in the target platform), so the tests need a class that
 * answers to it. Like the real one, it is built either from a message or around a cause.
 */
public class TranslationCliApiException
    extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    public TranslationCliApiException(String message)
    {
        super(message);
    }

    public TranslationCliApiException(Throwable cause)
    {
        super(cause);
    }
}
