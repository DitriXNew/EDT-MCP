// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Guid;

/** Which GPU device=auto would pick, found with the same DXGI/D3D12 calls the sidecar makes (native/embed-sidecar dxgi.rs). */
final class GpuProbe {
    record Adapter(String name, long vram, boolean software, boolean d3d12) {}

    // The sidecar's AUTO_MIN_VRAM: nominal 2 GB cards report slightly less.
    static final long AUTO_MIN_VRAM = 1900L * 1024 * 1024;
    private static CompletableFuture<String> result;
    private static CompletableFuture<List<Adapter>> enumeration;

    private GpuProbe() {}

    static synchronized CompletableFuture<String> detect() {
        if (result == null) {
            result = !windows() ? CompletableFuture.completedFuture(text("gpuNotWindows"))
                : enumeration().handle(GpuProbe::outcome);
        }
        return result;
    }

    /** The verdict for an enumeration that completed, or the unknown-GPU text for one that failed. */
    private static String outcome(List<Adapter> adapters, Throwable e) {
        if (e == null) {
            return verdict(adapters);
        }
        return text("gpuUnknown", String.valueOf(recoverable(e).getMessage()));
    }

    // One enumeration per EDT session, off the caller's thread; the monitor is never held while it runs.
    private static synchronized CompletableFuture<List<Adapter>> enumeration() {
        if (enumeration == null) {
            enumeration = windows() ? CompletableFuture.supplyAsync(() -> List.copyOf(adapters()))
                : CompletableFuture.completedFuture(List.of());
        }
        return enumeration;
    }

    private static boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    // Mirrors the sidecar's resolve_device: the hardware DirectX 12 adapter with the most dedicated memory.
    static Optional<Adapter> best(List<Adapter> adapters) {
        return adapters.stream()
            .filter(a -> !a.software() && a.d3d12() && !a.name().equalsIgnoreCase("Microsoft Basic Render Driver"))
            .max(Comparator.comparingLong(Adapter::vram)); // ties keep the first (lowest index), as the sidecar does
    }

    /** The adapter device=auto would run on, if any. */
    static Optional<Adapter> autoAdapter(List<Adapter> adapters) {
        return best(adapters).filter(a -> a.vram() >= AUTO_MIN_VRAM);
    }

    /** This machine's adapters, enumerated once per EDT session; empty off Windows or when enumeration fails. */
    static List<Adapter> installed() {
        try { return enumeration().join(); }
        catch (java.util.concurrent.CompletionException e) { recoverable(e); return List.of(); }
    }

    // Like the probe before it: a runtime or linkage failure means "no GPU"; any other Error propagates.
    private static Throwable recoverable(Throwable e) {
        Throwable cause = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
        if (cause instanceof Error error && !(cause instanceof LinkageError)) { throw error; }
        return cause;
    }

    static String verdict(List<Adapter> adapters) {
        var best = best(adapters);
        if (best.isEmpty()) { return text("gpuNone"); }
        var gpu = best.get();
        if (gpu.vram() < AUTO_MIN_VRAM) { return text("gpuSmall", gpu.name(), Long.toString(gpu.vram() / (1024 * 1024))); }
        return text("gpuFound", gpu.name(), String.format(Locale.ROOT, "%.1f", gpu.vram() / 1073741824.0));
    }

    // IDXGIFactory1::EnumAdapters1 (slot 12), IDXGIAdapter1::GetDesc1 (slot 10), D3D12CreateDevice at feature level 11_0.
    static List<Adapter> adapters() {
        var factoryOut = new Memory(Native.POINTER_SIZE);
        factoryOut.clear();
        var create = NativeLibrary.getInstance("dxgi").getFunction("CreateDXGIFactory1", Function.ALT_CONVENTION);
        if (create.invokeInt(new Object[] { new Guid.GUID("{770aae78-f26f-4dba-a829-253c83d1b387}"), factoryOut }) < 0
            || factoryOut.getPointer(0) == null) {
            return List.of();
        }
        Pointer factory = factoryOut.getPointer(0);
        Function d3d12;
        try { d3d12 = NativeLibrary.getInstance("d3d12").getFunction("D3D12CreateDevice", Function.ALT_CONVENTION); }
        catch (UnsatisfiedLinkError e) { d3d12 = null; }
        var device = new Guid.GUID("{189819f1-1db6-4b57-be54-1821339b85f7}");
        var result = new ArrayList<Adapter>();
        try {
            for (int index = 0; index < 128; index++) {
                var adapterOut = new Memory(Native.POINTER_SIZE);
                adapterOut.clear();
                if (method(factory, 12).invokeInt(new Object[] { factory, index, adapterOut }) < 0 || adapterOut.getPointer(0) == null) { break; }
                Pointer adapter = adapterOut.getPointer(0);
                try {
                    // DXGI_ADAPTER_DESC1: WCHAR[128], four UINTs, three SIZE_Ts, LUID, Flags.
                    var desc = new Memory(512);
                    desc.clear();
                    if (method(adapter, 10).invokeInt(new Object[] { adapter, desc }) >= 0) {
                        int sizes = 256 + 16;
                        long vram = Native.POINTER_SIZE == 8 ? desc.getLong(sizes) : desc.getInt(sizes) & 0xffffffffL;
                        int flags = desc.getInt(sizes + 3L * Native.POINTER_SIZE + 8);
                        boolean software = (flags & 2) != 0;
                        boolean supported = !software && d3d12 != null
                            && d3d12.invokeInt(new Object[] { adapter, 0xb000, device, null }) >= 0;
                        result.add(new Adapter(desc.getWideString(0), vram, software, supported));
                    }
                } finally { release(adapter); }
            }
        } finally { release(factory); }
        return result;
    }

    private static Function method(Pointer com, int slot) {
        return Function.getFunction(com.getPointer(0).getPointer((long) slot * Native.POINTER_SIZE), Function.ALT_CONVENTION);
    }

    private static void release(Pointer com) { method(com, 2).invokeInt(new Object[] { com }); }
}
