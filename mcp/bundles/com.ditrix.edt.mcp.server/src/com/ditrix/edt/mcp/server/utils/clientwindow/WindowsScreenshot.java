// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.GDI32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.*;
import com.sun.jna.platform.win32.WinGDI.BITMAPINFO;
import com.sun.jna.platform.win32.WinNT.HANDLE;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

/** Capture the selected window only. Never copy the user's screen or write an image cache to disk. */
final class WindowsScreenshot
{
    private static final int PW_RENDERFULLCONTENT = 2;

    public interface Drawing extends StdCallLibrary
    {
        Drawing INSTANCE = Native.load("gdi32", Drawing.class);
        boolean GdiFlush();
    }

    private WindowsScreenshot() { }

    static Map<String, Object> capture(HWND window, long pid)
    {
        RECT bounds = new RECT();
        if (!User32.INSTANCE.GetWindowRect(window, bounds)) { throw WindowsNative.failure("GetWindowRect"); }
        int width = bounds.right - bounds.left;
        int height = bounds.bottom - bounds.top;
        checkSize(width, height);
        int[] pixels = print(window, pid, width, height, PW_RENDERFULLCONTENT).orElseThrow(
            () -> new IllegalStateException("Window closed or PrintWindow failed. Refresh windowDiagnostics=text."));
        return encode(width, height, pixels);
    }

    /** Pixels as 0x??RRGGBB, or empty when the process no longer shows the window or it did not print. */
    static Optional<int[]> print(HWND window, long pid, int width, int height, int flags)
    {
        GDI32 gdi = GDI32.INSTANCE;
        HDC dc = gdi.CreateCompatibleDC(null);
        if (dc == null) { throw WindowsNative.failure("CreateCompatibleDC"); }
        try
        {
            BITMAPINFO info = new BITMAPINFO();
            info.bmiHeader.biSize = info.bmiHeader.size();
            info.bmiHeader.biWidth = width;
            info.bmiHeader.biHeight = -height; // top-down BGRX
            info.bmiHeader.biPlanes = 1;
            info.bmiHeader.biBitCount = 32;
            PointerByReference bits = new PointerByReference();
            HBITMAP bitmap = gdi.CreateDIBSection(dc, info, 0, bits, null, 0);
            if (bitmap == null) { throw WindowsNative.failure("CreateDIBSection"); }
            try
            {
                HANDLE previous = gdi.SelectObject(dc, bitmap);
                if (previous == null) { throw WindowsNative.failure("SelectObject"); }
                try
                {
                    if (!WindowsDiagnostics.owned(window, pid)
                        || !User32.INSTANCE.PrintWindow(window, dc, flags))
                    {
                        return Optional.empty();
                    }
                }
                finally { gdi.SelectObject(dc, previous); }
                // Synchronize GDI drawing before directly reading the DIB section.
                if (!Drawing.INSTANCE.GdiFlush()) { throw WindowsNative.failure("GdiFlush"); }
                return Optional.of(bits.getValue().getIntArray(0, width * height));
            }
            finally { gdi.DeleteObject(bitmap); }
        }
        finally { gdi.DeleteDC(dc); }
    }

    static void checkSize(int width, int height)
    {
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192 || (long) width * height > 9_000_000)
        {
            throw new IllegalArgumentException("Window has invalid dimensions or exceeds 9 megapixels. Use windowDiagnostics=text.");
        }
    }

    static Map<String, Object> encode(int width, int height, int[] pixels)
    {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, pixels, 0, width);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(bytes))
        {
            if (!ImageIO.write(image, "png", stream)) { throw new IOException("PNG encoder unavailable"); }
        }
        catch (IOException e) { throw new IllegalStateException("Cannot encode window as PNG.", e); }
        if (bytes.size() > 2 * 1024 * 1024)
        {
            throw new IllegalStateException("PNG exceeds 2 MiB. Use windowDiagnostics=text.");
        }
        return Map.of("width", width, "height", height, "pngBase64", Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }
}
