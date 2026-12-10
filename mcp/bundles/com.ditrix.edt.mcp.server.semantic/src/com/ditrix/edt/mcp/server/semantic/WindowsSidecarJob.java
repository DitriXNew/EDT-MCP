// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import com.sun.jna.*;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinNT.HANDLE;

final class WindowsSidecarJob implements AutoCloseable {
    // JNA platform 5.18.1 does not expose Job Object operations.
    public interface JobApi extends StdCallLibrary {
        HANDLE CreateJobObjectW(Pointer attributes, WString name);
        boolean SetInformationJobObject(HANDLE job, int infoClass, Pointer info, int length);
        boolean AssignProcessToJobObject(HANDLE job, HANDLE process);
    }
    private HANDLE handle;

    WindowsSidecarJob(Process process) throws IOException {
        var api = Native.load("kernel32", JobApi.class);
        handle = api.CreateJobObjectW(null, null);
        if (handle == null || handle.getPointer() == null) { throw new IOException("Cannot create Windows sidecar Job Object"); }
        boolean assigned = false;
        try {
            // JOBOBJECT_EXTENDED_LIMIT_INFORMATION on x86_64; LimitFlags at offset 16.
            var limits = new Memory(144);
            limits.clear();
            limits.setInt(16, 0x2000);
            if (!api.SetInformationJobObject(handle, 9, limits, 144)) { throw new IOException("Cannot set KILL_ON_JOB_CLOSE"); }
            HANDLE child = Kernel32.INSTANCE.OpenProcess(0x0100 | 0x0001, false, (int)process.pid());
            if (child == null || child.getPointer() == null) { throw new IOException("Cannot open sidecar process for Job Object"); }
            try {
                if (!api.AssignProcessToJobObject(handle, child)) { throw new IOException("Cannot assign sidecar to Windows Job Object"); }
                assigned = true;
            } finally { Kernel32.INSTANCE.CloseHandle(child); }
        } finally { if (!assigned) { close(); } }
    }

    @Override public void close() {
        if (handle != null) { Kernel32.INSTANCE.CloseHandle(handle); handle = null; }
    }
}
