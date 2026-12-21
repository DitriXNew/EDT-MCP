/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe.NativeRenderMode;

/**
 * Tests for {@link NativeRenderModeProbe}.
 *
 * <p>These tests deliberately do NOT pin a mode. The surefire JVM runs inside the Tycho target
 * platform, so EDT's {@code NativeRenderService} IS on the classpath and the probe answers with
 * whatever this installation is actually configured to do - which differs between a developer
 * machine and a CI runner. Asserting a value would make the test a statement about the
 * environment; what the probe owes its callers is that it always ANSWERS: one of the
 * documented states, never null, never a thrown reflection failure leaking out.
 */
public class NativeRenderModeProbeTest
{
    @Test
    public void testNativeRenderModeIsAlwaysDocumented()
    {
        NativeRenderMode mode = NativeRenderModeProbe.getNativeRenderMode();

        assertTrue("native mode must be readable on both targets: " + mode,
            mode == NativeRenderMode.ON || mode == NativeRenderMode.OFF); //$NON-NLS-1$
        assertEquals("the mode must round-trip through the enum: " + mode, //$NON-NLS-1$
            mode, NativeRenderMode.valueOf(mode.name()));
    }

    @Test
    public void testBufferedRenderModeIsAlwaysDocumented()
    {
        NativeRenderMode mode = NativeRenderModeProbe.getBufferedRenderMode();

        assertNotNull("the probe must never answer null", mode); //$NON-NLS-1$
        assertEquals("the mode must round-trip through the enum: " + mode, //$NON-NLS-1$
            mode, NativeRenderMode.valueOf(mode.name()));
    }

    @Test
    public void testStartupRenderModesAreAlwaysDocumented()
    {
        NativeRenderModeProbe.captureStartupModes();

        assertDocumentedMode(NativeRenderModeProbe.getStartupNativeRenderMode());
        assertDocumentedMode(NativeRenderModeProbe.getStartupBufferedRenderMode());
    }

    @Test
    public void testCaptureStartupModesIsIdempotent()
    {
        NativeRenderModeProbe.captureStartupModes();
        NativeRenderMode nativeMode = NativeRenderModeProbe.getStartupNativeRenderMode();
        NativeRenderMode bufferedMode = NativeRenderModeProbe.getStartupBufferedRenderMode();

        NativeRenderModeProbe.captureStartupModes();

        assertEquals("repeated capture must not change the startup native mode", //$NON-NLS-1$
            nativeMode, NativeRenderModeProbe.getStartupNativeRenderMode());
        assertEquals("repeated capture must not change the startup buffered mode", //$NON-NLS-1$
            bufferedMode, NativeRenderModeProbe.getStartupBufferedRenderMode());
    }

    /**
     * The reason the probe exists: it must report the mode EDT is actually in rather than a value
     * derived from the current system property instead of EDT's startup state (issue #522). Setting the
     * property must therefore leave the answer alone.
     */
    @Test
    public void testTheAnswerDoesNotFollowTheSystemProperty()
    {
        String property = "nativeFormBufferedLayoutRender"; //$NON-NLS-1$
        String original = System.getProperty(property);
        try
        {
            System.setProperty(property, "true"); //$NON-NLS-1$
            NativeRenderMode withTrue = NativeRenderModeProbe.getBufferedRenderMode();
            System.setProperty(property, "false"); //$NON-NLS-1$
            NativeRenderMode withFalse = NativeRenderModeProbe.getBufferedRenderMode();

            assertEquals("the effective mode must not change with the requested property", //$NON-NLS-1$
                withTrue, withFalse);
        }
        finally
        {
            if (original == null)
            {
                System.clearProperty(property);
            }
            else
            {
                System.setProperty(property, original);
            }
        }
    }

    private static void assertDocumentedMode(NativeRenderMode mode)
    {
        assertNotNull("the startup snapshot must never answer null", mode); //$NON-NLS-1$
        assertEquals("the startup mode must round-trip through the enum: " + mode, //$NON-NLS-1$
            mode, NativeRenderMode.valueOf(mode.name()));
    }

    @Test
    public void missingBufferedGetterCannotMaskNativeMode()
    {
        var modes = NativeRenderModeProbe.probe(NativeOnly.class, Preferences.class);
        assertEquals(NativeRenderMode.ON, modes.nativeMode());
        assertEquals(NativeRenderMode.ABSENT, modes.buffered());
        assertEquals(NativeRenderMode.UNKNOWN, modes.standalone());
        assertEquals(NativeRenderMode.OFF, modes.calculation());
    }

    public static class NativeOnly
    {
        public static boolean isNativeRender() { return true; }
        public static Map<String, String> renderingPreferencesSnapshot() { throw new AssertionError(); }
    }

    public static class Legacy
    {
        public static boolean isNativeRender() { return true; }
        public static boolean isBufferedRender() { return false; }
    }

    public static class Preferences
    {
        public static boolean isNativeRender() { return false; }
        public static boolean isStandaloneWindowPreferred() { return true; }
        public static boolean isNativeTransformator() { return false; }
    }

    public static class Broken extends Preferences
    {
        public static boolean isStandaloneWindowPreferred() { throw new IllegalStateException(); }
        public static boolean isNativeRender() { return true; }
    }

    @Test
    public void legacyStatusKeepsOnlyStartupAndRequestedInOrder()
    {
        var modes = NativeRenderModeProbe.probe(Legacy.class, null);
        assertEquals(NativeRenderMode.ABSENT, modes.standalone());
        assertEquals("{nativeFormLayoutRender={atStartup=on}, nativeFormBufferedLayoutRender={atStartup=off, requested=false}}",
            modes.status(modes, key -> key.contains("Buffered") ? "false" : null).toString());
    }

    @Test
    public void failedPreferenceDoesNotHideCurrentNativeModeOrChangeStartup()
    {
        var initial = NativeRenderModeProbe.probe(Preferences.class, Preferences.class);
        var now = NativeRenderModeProbe.probe(Broken.class, Preferences.class);
        assertEquals(NativeRenderMode.ABSENT, now.buffered());
        assertEquals(NativeRenderMode.UNKNOWN, now.standalone());
        assertEquals(Map.of(
            "nativeFormLayoutRender", Map.of("atStartup", "off", "current", "on", "overridden", true, "requested", "TRUE"),
            "nativeFormLayoutCalculation", Map.of("atStartup", "off", "current", "off", "overridden", false),
            "nativeFormStandaloneWindow", Map.of("atStartup", "on", "current", "unknown", "overridden", false)),
            now.status(initial, key -> key.equals("nativeFormLayoutRender") ? "TRUE" : null));
    }
}
