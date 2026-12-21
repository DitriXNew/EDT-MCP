// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.util.List;
import java.util.Set;

import org.eclipse.swt.graphics.Rectangle;

import com.ditrix.edt.mcp.server.utils.Refusals;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.RECT;

/** The top-level window one child process of EDT draws in. Use on Windows only. */
public final class RenderWindow
{
    /** Client pixels as 0xRRGGBB, row by row. */
    public record Pixels(int width, int height, int[] rgb) { }

    private static final int CLIENT_WITH_FULL_CONTENT = 1 | 2; // PW_CLIENTONLY | PW_RENDERFULLCONTENT

    private final String id;
    private final long pid;

    private RenderWindow(String id, long pid)
    {
        this.id = id;
        this.pid = pid;
    }

    /** The only visible window of that class the process owns, or {@code null} while there is none. */
    public static RenderWindow visible(long pid, String classPrefix)
    {
        List<WindowController.Window> found = new WindowsNative().windows(Set.of(pid)).stream()
            .filter(window -> window.windowClass().startsWith(classPrefix)).toList();
        if (found.size() > 1)
        {
            throw Refusals.state("EDT's render process shows " + found.size() //$NON-NLS-1$
                + " windows, so the one with the form cannot be told apart. Close the extra preview windows and retry."); //$NON-NLS-1$
        }
        return found.isEmpty() ? null : new RenderWindow(found.get(0).id(), pid);
    }

    /** The outer rectangle in screen pixels, or {@code null} when the window is gone. */
    public Rectangle bounds()
    {
        RECT rect = new RECT();
        return User32.INSTANCE.GetWindowRect(hwnd(), rect)
            ? new Rectangle(rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top) : null;
    }

    /** What the window paints, or {@code null} when it is gone, hidden or does not answer. */
    public Pixels pixels()
    {
        RECT client = new RECT();
        HWND window = hwnd();
        if (!User32.INSTANCE.GetClientRect(window, client) || client.right <= 0 || client.bottom <= 0
            || WindowsNative.desktops().IsHungAppWindow(window))
        {
            return null;
        }
        int[] rgb = WindowsScreenshot.print(window, pid, client.right, client.bottom, CLIENT_WITH_FULL_CONTENT);
        if (rgb == null)
        {
            return null;
        }
        for (int i = 0; i < rgb.length; i++)
        {
            rgb[i] &= 0xFFFFFF;
        }
        return new Pixels(client.right, client.bottom, rgb);
    }

    private HWND hwnd()
    {
        return WindowsNative.hwnd(id);
    }
}
