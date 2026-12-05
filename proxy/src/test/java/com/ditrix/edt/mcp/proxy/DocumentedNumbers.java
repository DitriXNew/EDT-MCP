/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
// Mirrors com.ditrix.edt.mcp.server.DocumentedNumbers of the EDT plugin's tests, which this module does not compile against.
// Everything but this note and the package line is identical to it; MirroredSourcesTest compares the two files.
package com.ditrix.edt.mcp.proxy;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The check that the numbers a module's documents state are its constants: each row is a phrase of a document,
 * with the constants' values in its {@code %s}, and the document must hold it. Both are read alike - whitespace runs
 * as one space, a table's {@code |} with one space either side - and the values are written in the root locale, so a
 * phrase matches whatever the machine's locale and however a table is aligned. Each module's
 * {@code DocumentedNumbersTest} holds its rows; the proxy's MirroredSourcesTest keeps its copy of this file
 * identical to the plugin's.
 */
public final class DocumentedNumbers
{
    private DocumentedNumbers()
    {
        // Helpers only
    }

    /**
     * Fails with every phrase a document no longer states with the constants' numbers.
     *
     * @param root what the documents' paths are relative to
     * @param rows each row: the document's path, the phrase, the values that fill its {@code %s}
     */
    public static void assertStated(Path root, Object[][] rows) throws IOException
    {
        List<String> missing = new ArrayList<>();
        for (Object[] row : rows)
        {
            String text = normalised(Files.readString(root.resolve((String)row[0]), StandardCharsets.UTF_8));
            Object[] values = new Object[row.length - 2];
            System.arraycopy(row, 2, values, 0, values.length);
            String phrase = normalised(String.format(Locale.ROOT, (String)row[1], values));
            if (!text.contains(phrase))
            {
                missing.add(row[0] + ": " + phrase); //$NON-NLS-1$
            }
        }
        assertEquals("phrases the documents no longer state with the constants' numbers", List.of(), missing); //$NON-NLS-1$
    }

    /**
     * A static constant the test's package cannot read directly.
     *
     * @param className the class that declares it
     * @param name its name
     * @return its value
     */
    public static Object constant(String className, String name) throws ReflectiveOperationException
    {
        Field field = Class.forName(className).getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    private static String normalised(String text)
    {
        return text.replaceAll("\\s+", " ").replaceAll(" *\\| *", " | "); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
