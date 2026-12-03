/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Valid UTF-8 on purpose: detecting invalid characters cannot protect these binary resources. */
public final class MetadataCloneBinaryFixture
{
    private MetadataCloneBinaryFixture() { }

    public static byte[] largeBytes()
    {
        byte[] bytes = new byte[8 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte)' ');
        byte[] text = "Catalog.Source; set_A();".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(text, 0, bytes, 0, text.length);
        return bytes;
    }

    public static InputStream streamingOnly(byte[] bytes)
    {
        return new ByteArrayInputStream(bytes)
        {
            @Override
            public byte[] readAllBytes()
            {
                throw new AssertionError("Binary resource was read in full for text processing");
            }
        };
    }
}
