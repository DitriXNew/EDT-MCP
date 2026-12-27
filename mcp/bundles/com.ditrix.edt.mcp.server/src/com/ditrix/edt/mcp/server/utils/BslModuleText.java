/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;

public final class BslModuleText
{
    /** Dominant delimiter, preferring CRLF on ties. Null when there is no line break. */
    public static String detectDominantDelimiter(String text)
    {
        if (text == null || text.isEmpty())
        {
            return null;
        }
        int crlf = countOccurrences(text, "\r\n"); //$NON-NLS-1$
        int lf = countOccurrences(text, "\n") - crlf; // bare LF not part of a CRLF //$NON-NLS-1$
        if (crlf == 0 && lf == 0)
        {
            return null;
        }
        return crlf >= lf ? "\r\n" : "\n"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    public static int countOccurrences(String text, String search)
    {
        if (search.isEmpty())
        {
            return 0;
        }
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(search, idx)) >= 0)
        {
            count++;
            idx++;
        }
        return count;
    }

    private BslModuleText()
    {
    }

    /** Default charset for BSL files in EDT (always UTF-8). */
    private static final String UTF_8 = "UTF-8"; //$NON-NLS-1$
    private static final byte[] UTF8_BOM = { (byte)0xEF, (byte)0xBB, (byte)0xBF };

    /**
     * Reads all lines from an IFile with UTF-8 BOM detection.
     * BSL files in EDT are typically saved as UTF-8 with BOM.
     *
     * @param file the IFile to read
     * @return list of lines
     * @throws Exception if reading fails
     */
    public static List<String> readFileLines(IFile file) throws Exception
    {
        // Try IFile.getContents() first (workspace API); fall back to filesystem
        // if workspace is not synchronized (common in large projects)
        List<String> lines = new ArrayList<>();
        // Wrap in BufferedInputStream to support mark/reset for BOM detection; // NOSONAR explanatory comment, not commented-out code
        // rawIs is closed by try-with-resources since BufferedInputStream wraps it
        try (InputStream input = new BufferedInputStream(open(file)))
        {
            // Detect UTF-8 BOM (EF BB BF)
            boolean isUtf8Bom = consumeBom(input);
            String charset = UTF_8;
            if (!isUtf8Bom)
            {
                try
                {
                    charset = file.getCharset();
                }
                catch (Exception ce)
                {
                    charset = UTF_8;
                }
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(input, charset)))
            {
                String line;
                while ((line = reader.readLine()) != null)
                {
                    lines.add(line);
                }
            }
        }
        return lines;
    }

    /**
     * Reads full text from an IFile preserving original line separators.
     * Needed when mapping TextEdit offsets to lines because EDT offsets are
     * based on raw file content rather than normalized LF-only text.
     *
     * @param file the IFile to read
     * @return full file text
     * @throws Exception if reading fails
     */
    public static String readFileText(IFile file) throws Exception
    {
        return readFileText(file, false);
    }

    /**
     * A module's text and how the offsets EDT reports for the file map to it: EDT's BSL lexer reads a leading BOM
     * as a character, so in a file that has one every offset of the model, of a text match and of a text edit
     * counts it, while {@code text} starts after it.
     */
    public record OffsetText(String text, int skipped)
    {
        /** The place in {@code text} of an offset EDT reported. */
        public int at(int edtOffset)
        {
            return edtOffset - skipped;
        }
    }

    /** Reads a module together with the shift of EDT's offsets in it. */
    public static OffsetText readOffsetText(IFile file) throws Exception
    {
        return decode(open(file), file, false);
    }

    /** Strict read for an edit planned from one saved byte snapshot, including the EDT offset shift. */
    public static OffsetText decodeSnapshot(IFile file, byte[] bytes) throws Exception
    {
        return decode(new ByteArrayInputStream(bytes), file, true);
    }

    /** UTF-8 bytes with the requested BOM, leaving separators and the last line exactly as supplied. */
    public static byte[] utf8Bytes(String text, boolean withBom)
    {
        byte[] contentBytes = text.getBytes(StandardCharsets.UTF_8);
        if (!withBom)
        {
            return contentBytes;
        }
        byte[] output = new byte[UTF8_BOM.length + contentBytes.length];
        System.arraycopy(UTF8_BOM, 0, output, 0, UTF8_BOM.length);
        System.arraycopy(contentBytes, 0, output, UTF8_BOM.length, contentBytes.length);
        return output;
    }

    /** Strict decoding prevents a read/edit/write cycle from replacing malformed source bytes. */
    public static String readFileText(IFile file, boolean strict) throws Exception
    {
        return decodeText(open(file), file, strict);
    }

    /**
     * Strict read of the saved file, bypassing the workspace cache: a leading UTF-8 BOM is dropped and malformed
     * bytes throw, so a caller comparing against it never takes a replaced character for a match.
     */
    public static String readSavedTextStrict(IFile file) throws Exception
    {
        return decodeText(file.getContents(true), file, true);
    }

    /**
     * Decodes bytes just written to {@code file} exactly as {@link #readFileText(IFile)} would decode them when it
     * reads the file back: a leading UTF-8 BOM is dropped, and without one the file's declared charset applies. A
     * writer hashes this to answer the token a later read reports (#978), without reading the file again.
     *
     * @param file the file the bytes were written to (its charset decides a BOM-less decode)
     * @param written the exact bytes written
     * @return the text a read of the file returns
     * @throws Exception if decoding fails
     */
    public static String decodeWrittenText(IFile file, byte[] written) throws Exception
    {
        return decodeText(new ByteArrayInputStream(written), file, false);
    }

    private static String decodeText(InputStream rawIs, IFile file, boolean strict) throws Exception
    {
        return decode(rawIs, file, strict).text();
    }

    private static OffsetText decode(InputStream rawIs, IFile file, boolean strict) throws Exception
    {
        try (InputStream input = new BufferedInputStream(rawIs))
        {
            boolean isUtf8Bom = consumeBom(input);
            String charset = UTF_8;
            if (!isUtf8Bom)
            {
                try
                {
                    charset = file.getCharset();
                }
                catch (Exception ce)
                {
                    if (strict)
                    {
                        throw ce;
                    }
                    charset = UTF_8;
                }
                if (charset == null || charset.isBlank())
                {
                    charset = UTF_8; // no declared charset: the same default as an unreadable one
                }
            }
            CodingErrorAction action = strict ? CodingErrorAction.REPORT : CodingErrorAction.REPLACE;
            try (InputStreamReader reader = new InputStreamReader(input, Charset.forName(charset).newDecoder()
                .onMalformedInput(action).onUnmappableCharacter(action)))
            {
                StringBuilder content = new StringBuilder();
                char[] buffer = new char[4096];
                int read;
                while ((read = reader.read(buffer)) != -1)
                {
                    content.append(buffer, 0, read);
                }
                return new OffsetText(content.toString(), isUtf8Bom ? 1 : 0);
            }
        }
    }

    private static InputStream open(IFile file) throws Exception
    {
        try
        {
            return file.getContents();
        }
        catch (Exception e)
        {
            // Fallback: read directly from filesystem, bypassing workspace sync
            java.io.File fsFile = file.getLocation() != null
                ? file.getLocation().toFile() : null;
            if (fsFile == null || !fsFile.exists())
            {
                throw e; // Re-throw original if filesystem path not available
            }
            return new FileInputStream(fsFile);
        }

    }

    private static boolean consumeBom(InputStream input) throws java.io.IOException
    {
        input.mark(UTF8_BOM.length);
        if (java.util.Arrays.equals(input.readNBytes(UTF8_BOM.length), UTF8_BOM))
        {
            return true;
        }
        input.reset();
        return false;
    }
}
