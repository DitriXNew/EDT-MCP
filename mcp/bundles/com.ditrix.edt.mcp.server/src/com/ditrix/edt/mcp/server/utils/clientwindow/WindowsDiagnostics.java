// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils.clientwindow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

/** Runs only on the private desktop worker. Never turn a caller-supplied handle into an HWND. */
final class WindowsDiagnostics
{
    private static final int MAX_CONTROLS = 64;
    private static final int MAX_CHARS = 1024;
    private static final int WM_GETTEXT = 0x000D;
    private static final int SMTO_ABORTIFHUNG = 2;
    private static final int EM_GETPASSWORDCHAR = 0x00D2;
    private static final int ES_PASSWORD = 0x20;
    private static final int GWL_STYLE = -16;

    // The last argument is an optional PDWORD_PTR (pointer-sized even on 64-bit Windows).
    public interface Messages extends StdCallLibrary
    {
        LRESULT SendMessageTimeoutW(HWND window, int message, WPARAM count, Pointer buffer,
            int flags, int timeout, Pointer result);
    }

    private static final class Library
    {
        static final Messages MESSAGES = Native.load("user32", Messages.class);
    }

    private final List<Map<String, Object>> controls = new ArrayList<>();
    private int visited;
    private boolean incomplete;

    static Map<String, Object> inspect(List<WindowController.Window> windows, String windowId)
    {
        if (windowId != null)
        {
            var window = windows.stream().filter(item -> item.id().equals(windowId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Window no longer listed. Refresh windowDiagnostics=text."));
            return WindowsScreenshot.capture(WindowsNative.hwnd(window.id()), window.pid());
        }
        WindowsDiagnostics reader = new WindowsDiagnostics();
        List<Map<String, Object>> entries = new ArrayList<>();
        for (var window : windows)
        {
            if (entries.size() >= 32) { reader.incomplete = true; break; }
            entries.add(reader.describe(window));
        }
        return Map.of("windows", entries, "incomplete", reader.incomplete);
    }

    private Map<String, Object> describe(WindowController.Window window)
    {
        HWND hwnd = WindowsNative.hwnd(window.id());
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("windowId", window.id());
        entry.put("pid", window.pid());
        entry.put("class", window.windowClass());
        entry.put("title", window.title());
        if (!owned(hwnd, window.pid())) { incomplete = true; return entry; }
        User32 api = User32.INSTANCE;
        HWND owner = api.GetWindow(hwnd, new DWORD(4)); // GW_OWNER
        entry.put("likelyModal", "#32770".equals(window.windowClass())
            || (owner != null && !api.IsWindowEnabled(owner)));
        int start = controls.size();
        api.EnumChildWindows(hwnd, (child, ignored) -> {
            try
            {
                if (++visited > MAX_CONTROLS) { incomplete = true; return false; }
                readControl(child, window.pid());
                return true;
            }
            catch (RuntimeException e) { incomplete = true; return false; }
        }, null);
        entry.put("controls", List.copyOf(controls.subList(start, controls.size())));
        return entry;
    }

    static boolean owned(HWND hwnd, long pid)
    {
        IntByReference process = new IntByReference();
        return User32.INSTANCE.GetWindowThreadProcessId(hwnd, process) != 0
            && Integer.toUnsignedLong(process.getValue()) == pid && User32.INSTANCE.IsWindowVisible(hwnd);
    }

    static boolean readable(String type, int style)
    {
        return "Static".equalsIgnoreCase(type) || "Button".equalsIgnoreCase(type)
            || ("Edit".equalsIgnoreCase(type) && (style & ES_PASSWORD) == 0);
    }

    private boolean masked(HWND child)
    {
        try (Memory result = new Memory(Native.POINTER_SIZE))
        {
            result.clear();
            LRESULT status = Library.MESSAGES.SendMessageTimeoutW(child, EM_GETPASSWORDCHAR,
                new WPARAM(0), null, SMTO_ABORTIFHUNG, 30, result);
            if (status == null || status.longValue() == 0) { incomplete = true; return true; }
            return result.getInt(0) != 0;
        }
    }

    private void readControl(HWND child, long pid)
    {
        if (!owned(child, pid)) { return; }
        User32 api = User32.INSTANCE;
        char[] name = new char[256];
        api.GetClassName(child, name, name.length);
        String type = Native.toString(name);
        Native.setLastError(0);
        int style = api.GetWindowLong(child, GWL_STYLE);
        if (style == 0 && Native.getLastError() != 0) { incomplete = true; return; }
        if (!readable(type, style)) { return; }
        // EM_SETPASSWORDCHAR can enable masking after creation without ES_PASSWORD.
        if ("Edit".equalsIgnoreCase(type) && masked(child)) { return; }
        try (Memory buffer = new Memory((long) MAX_CHARS * Native.WCHAR_SIZE))
        {
            buffer.clear();
            LRESULT status = Library.MESSAGES.SendMessageTimeoutW(child, WM_GETTEXT, new WPARAM(MAX_CHARS),
                buffer, SMTO_ABORTIFHUNG, 30, null);
            if (status == null || status.longValue() == 0) { incomplete = true; return; }
            String text = Native.toString(buffer.getCharArray(0, MAX_CHARS));
            if (text.length() == MAX_CHARS - 1) { incomplete = true; }
            if (!text.isBlank())
            {
                controls.add(Map.of("class", type, "text", text, "enabled", api.IsWindowEnabled(child)));
            }
        }
    }
}
