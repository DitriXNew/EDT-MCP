// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import org.eclipse.swt.graphics.Rectangle;

import com.ditrix.edt.mcp.server.utils.Refusals;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.RECT;

/** The top-level window one child process of EDT draws in. Use on Windows only. */
public final class RenderWindow
{
    /** Client pixels as 0xRRGGBB, row by row. */
    public record Pixels(int width, int height, int[] rgb)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof Pixels that && width == that.width && height == that.height
                && Arrays.equals(rgb, that.rgb);
        }

        @Override
        public int hashCode()
        {
            return 31 * (31 * Integer.hashCode(width) + Integer.hashCode(height)) + Arrays.hashCode(rgb);
        }

        @Override
        public String toString()
        {
            return "Pixels[" + width + 'x' + height + ", " + (rgb == null ? 0 : rgb.length) + " pixels]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    private static final int CLIENT_WITH_FULL_CONTENT = 1 | 2; // PW_CLIENTONLY | PW_RENDERFULLCONTENT

    /** The print each render process still owes: a hung one gets no second worker. */
    private static final Map<Long, WindowWorker<?>> PRINTS = new HashMap<>();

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
    public Pixels pixels() throws Exception // NOSONAR passes on the interrupt and the failure of the worker
    {
        RECT client = new RECT();
        HWND window = hwnd();
        if (!User32.INSTANCE.GetClientRect(window, client) || client.right <= 0 || client.bottom <= 0
            || WindowsNative.desktops().IsHungAppWindow(window))
        {
            return null;
        }
        int[] rgb = bounded(pid, WindowWorker.ANSWER_MS,
            () -> WindowsScreenshot.print(window, pid, client.right, client.bottom, CLIENT_WITH_FULL_CONTENT)
                .orElse(null));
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

    /** Runs the call for that process, or gives {@code null} when it or an earlier one does not return in time. */
    static <T> T bounded(long pid, long millis, Callable<T> call) throws Exception // NOSONAR the call's own failure
    {
        WindowWorker<T> worker = begin(pid, call);
        return worker == null ? null : answer(pid, worker, millis);
    }

    /** Starts the call, or gives {@code null} while an earlier one for that process has not returned. */
    static <T> WindowWorker<T> begin(long pid, Callable<T> call)
    {
        WindowWorker<T> worker = new WindowWorker<>("EDT-MCP form preview print", call); //$NON-NLS-1$
        synchronized (PRINTS)
        {
            if (PRINTS.containsKey(pid))
            {
                return null;
            }
            worker.start(() -> forget(pid, worker));
            PRINTS.put(pid, worker);
        }
        return worker;
    }

    static <T> T answer(long pid, WindowWorker<T> worker, long millis) throws Exception // NOSONAR the call's own failure
    {
        try
        {
            T answer = worker.answer(millis);
            // The call has returned: the next one need not wait for the end of the thread.
            forget(pid, worker);
            return answer;
        }
        catch (TimeoutException e)
        {
            return null;
        }
        catch (ExecutionException e)
        {
            forget(pid, worker);
            throw e.getCause() instanceof Exception failure ? failure : e;
        }
    }

    private static void forget(long pid, WindowWorker<?> worker)
    {
        synchronized (PRINTS)
        {
            PRINTS.remove(pid, worker);
        }
    }

    /** Whether a print of that process has not returned yet. */
    static boolean printing(long pid)
    {
        synchronized (PRINTS)
        {
            return PRINTS.containsKey(pid);
        }
    }

    private HWND hwnd()
    {
        return WindowsNative.hwnd(id);
    }
}
