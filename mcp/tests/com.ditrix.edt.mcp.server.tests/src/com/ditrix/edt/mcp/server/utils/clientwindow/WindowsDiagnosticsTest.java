// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.utils.clientwindow;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.Test;

public class WindowsDiagnosticsTest
{
    @Test public void readsOnlySupportedControlsWithoutPasswordStyle()
    {
        assertTrue(WindowsDiagnostics.readable("Static", 0));
        assertTrue(WindowsDiagnostics.readable("Button", 0x20));
        assertTrue(WindowsDiagnostics.readable("EDIT", 0x50000000));
        assertFalse(WindowsDiagnostics.readable("Edit", 0x50000020));
        assertFalse(WindowsDiagnostics.readable("V8Window", 0));
    }

    @Test public void rejectsForeignAndStaleHandlesBeforeAnyNativeCall()
    {
        var windows = List.of(new WindowController.Window("15", 20, "", "V8Window"));
        assertThrows(IllegalArgumentException.class, () -> WindowsDiagnostics.inspect(windows, "16"));
        assertThrows(IllegalArgumentException.class, () -> WindowsDiagnostics.inspect(List.of(), "15"));
        assertEquals(Map.of("windows", List.of(), "incomplete", false), WindowsDiagnostics.inspect(List.of(), null));
    }

    @Test public void rejectsOversizedOrEmptySurfacesBeforeAllocation()
    {
        WindowsScreenshot.checkSize(3840, 2160);
        assertThrows(IllegalArgumentException.class, () -> WindowsScreenshot.checkSize(0, 10));
        assertThrows(IllegalArgumentException.class, () -> WindowsScreenshot.checkSize(Integer.MAX_VALUE, 2));
        assertThrows(IllegalArgumentException.class, () -> WindowsScreenshot.checkSize(4096, 4096));
    }

    @Test public void pngPreservesColorAndRowOrderWithoutUsingTheReservedAlphaByte() throws Exception
    {
        var result = WindowsScreenshot.encode(1, 2, new int[] { 0x00ff0000, 0x330000ff });
        byte[] png = Base64.getDecoder().decode((String) result.get("pngBase64"));
        var image = ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(1, image.getWidth());
        assertEquals(2, image.getHeight());
        assertEquals(0xffff0000, image.getRGB(0, 0));
        assertEquals(0xff0000ff, image.getRGB(0, 1));
    }
}
