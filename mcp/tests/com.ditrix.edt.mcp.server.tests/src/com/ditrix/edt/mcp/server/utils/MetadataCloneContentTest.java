/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.List;

import org.junit.Test;

import com.google.gson.JsonObject;

public class MetadataCloneContentTest
{
    @Test
    public void picturesAndOtherEdtBlobsAreAlwaysOpaque()
    {
        for (String extension : List.of("gif", "bmp", "png", "jpg", "jpeg", "zip", "svg", "ico", "tif",
            "tiff", "mxl", "mxs", "geo", "bin", "pdf", "cf", "cfe", "epf", "erf", "unknown"))
        {
            assertEquals(extension, MetadataCloneContent.BINARY,
                MetadataCloneContent.classify("Content." + extension.toUpperCase(java.util.Locale.ROOT), null));
        }
        for (String key : List.of("@pictureContent:Picture.bsl", "/items/0@picture"))
        {
            assertEquals(MetadataCloneContent.BINARY, MetadataCloneContent.classify("Picture.bsl", key));
        }
        for (String extension : List.of("bsl", "mdo", "form", "dcs", "xml", "html", "htm", "txt", "rights"))
        {
            assertEquals(extension, MetadataCloneContent.TEXT, MetadataCloneContent.classify("Text." + extension, null));
        }
    }

    @Test
    public void manifestKeepsTheCapturedPolicyEvenWithATextExtension()
    {
        JsonObject manifest = new JsonObject();
        manifest.addProperty("file", "Content.bsl");
        MetadataCloneContent.BINARY.put(manifest);
        assertEquals(MetadataCloneContent.BINARY, MetadataCloneContent.of(manifest));
        manifest.remove("contentKind");
        manifest.addProperty("pictureContent", true);
        assertEquals(MetadataCloneContent.BINARY, MetadataCloneContent.of(manifest));
    }

    @Test
    public void hashingAndDiskVerificationStreamBinaryBytesAndDetectDrift() throws Exception
    {
        byte[] bytes = MetadataCloneBinaryFixture.largeBytes();
        String expected = MetadataClonePlan.bytesHash(bytes);
        assertEquals(expected, MetadataCloneContent.BINARY.hash(MetadataCloneBinaryFixture.streamingOnly(bytes)));
        var file = MetadataCloneFilesFixture.file("Copy/Content.bsl", true, "unused");
        when(file.getContents(true)).thenAnswer(call -> MetadataCloneBinaryFixture.streamingOnly(bytes));
        assertNull(MetadataCloneDiskVerifier.verifyCopiedFile(file, expected, MetadataCloneContent.BINARY));
        assertThrows(IllegalStateException.class,
            () -> MetadataCloneDiskVerifier.verifyCopiedFile(file, "changed", MetadataCloneContent.BINARY));
    }
}
