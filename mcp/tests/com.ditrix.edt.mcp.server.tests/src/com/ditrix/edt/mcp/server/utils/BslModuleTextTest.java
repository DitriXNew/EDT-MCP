// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.junit.Test;

public class BslModuleTextTest
{
    /** A stream is allowed to deliver only a prefix of the BOM on its first non-empty read. */
    @Test
    public void aSplitBomIsStillStrippedAndCountedInEdtOffsets() throws Exception
    {
        String text = "Процедура Печать()\r\nКонецПроцедуры";
        byte[] raw = ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8);
        IFile file = ResourceFakes.script()
            .on("getContents", args -> new ByteArrayInputStream(raw)
            {
                @Override public int available() { return 0; }
                @Override public synchronized int read(byte[] b, int off, int len)
                {
                    return super.read(b, off, Math.min(1, len));
                }
            })
            .on("getCharset", args -> StandardCharsets.UTF_8.name())
            .as(IFile.class);
        assertEquals(new BslModuleText.OffsetText(text, 1), BslModuleText.readOffsetText(file));
        assertEquals(List.of("Процедура Печать()", "КонецПроцедуры"), BslModuleText.readFileLines(file));
        assertEquals(text, BslModuleText.readFileText(file, true));
    }

    @Test
    public void aShortBomlessFileRetainsEveryCharacter() throws Exception
    {
        IFile file = ResourceFakes.script().on("getCharset", args -> "UTF-8").as(IFile.class);
        for (String text : List.of("", "A", "A\n", "А"))
        {
            assertEquals(new BslModuleText.OffsetText(text, 0),
                BslModuleText.decodeSnapshot(file, text.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
