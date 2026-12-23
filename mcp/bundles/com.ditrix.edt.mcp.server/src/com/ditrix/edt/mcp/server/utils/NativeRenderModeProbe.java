/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import com.ditrix.edt.mcp.server.host.Log;

/**
 * Reflective access to EDT's native form render state without a bundle dependency on EDT internals.
 */
public final class NativeRenderModeProbe
{
    private static final String NATIVE_RENDER_SERVICE = "NativeRenderService"; //$NON-NLS-1$
    private static final String SERVICE = "com._1c.g5.v8.dt.form.layout.service.";
    public static final String NATIVE = "nativeFormLayoutRender";
    public static final String BUFFERED = "nativeFormBufferedLayoutRender";
    public static final String CALCULATION = "nativeFormLayoutCalculation";
    public static final String STANDALONE = "nativeFormStandaloneWindow";
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean CAPTURED = new AtomicBoolean();
    private static final AtomicReference<Modes> STARTUP = new AtomicReference<>(new Modes(NativeRenderMode.UNKNOWN,
        NativeRenderMode.UNKNOWN, NativeRenderMode.UNKNOWN, NativeRenderMode.UNKNOWN));

    /** ABSENT is a release without the capability. UNKNOWN means the value could not be read. */
    public enum NativeRenderMode
    {
        ON, OFF, UNKNOWN, ABSENT
    }

    private NativeRenderModeProbe()
    {
    }

    private static Class<?> service(String name)
    {
        try
        {
            return Class.forName(SERVICE + name, false, NativeRenderModeProbe.class.getClassLoader());
        }
        catch (Exception | LinkageError failure)
        {
            warnOnce(name, failure);
            return null;
        }
    }

    private static void warnOnce(String member, Throwable failure)
    {
        if (WARNED.add(member))
            Log.warning("Could not read EDT form rendering setting via " + member + ": "
                + failure.getClass().getSimpleName());
    }

    private static NativeRenderMode read(Class<?> type, String method)
    {
        if (type == null)
            return NativeRenderMode.UNKNOWN;
        try
        {
            return (boolean)type.getMethod(method).invoke(null) ? NativeRenderMode.ON : NativeRenderMode.OFF;
        }
        catch (Exception | LinkageError failure)
        {
            warnOnce(method, failure);
            return NativeRenderMode.UNKNOWN;
        }
    }

    private static boolean hasRenderingPreferences(Class<?> type)
    {
        if (type == null)
            return false;
        try
        {
            return ReflectionUtils.findMethod(type, "renderingPreferencesSnapshot") != null
                || ReflectionUtils.findMethod(type, "isStandaloneWindowPreferred") != null
                || ReflectionUtils.findMethod(type, "isRenderingPreferenceOverridden", String.class) != null;
        }
        catch (RuntimeException | LinkageError failure)
        {
            warnOnce("renderingPreferencesSnapshot", failure);
            return false;
        }
    }

    public static boolean hasRenderingPreferences()
    {
        return hasRenderingPreferences(service(NATIVE_RENDER_SERVICE));
    }

    static Modes probe(Class<?> render, Class<?> transform)
    {
        NativeRenderMode nativeMode = read(render, "isNativeRender");
        if (hasRenderingPreferences(render))
            return new Modes(nativeMode, NativeRenderMode.ABSENT, read(transform, "isNativeTransformator"),
                read(render, "isStandaloneWindowPreferred"));
        return new Modes(nativeMode, read(render, "isBufferedRender"), NativeRenderMode.ABSENT,
            NativeRenderMode.ABSENT);
    }

    private static Modes modes()
    {
        Class<?> render = service(NATIVE_RENDER_SERVICE);
        return probe(render, hasRenderingPreferences(render) ? service("TransformatorServiceProvider") : null);
    }

    /** Freeze activation values once. EDT 2027.1 can change preferences afterwards. */
    public static void captureStartupModes()
    {
        if (CAPTURED.compareAndSet(false, true))
            STARTUP.set(modes());
    }

    public static NativeRenderMode getStartupNativeRenderMode()
    {
        return STARTUP.get().nativeMode();
    }

    public static NativeRenderMode getStartupBufferedRenderMode()
    {
        return STARTUP.get().buffered();
    }

    public static NativeRenderMode getNativeRenderMode()
    {
        return read(service(NATIVE_RENDER_SERVICE), "isNativeRender");
    }

    public static NativeRenderMode getBufferedRenderMode()
    {
        Class<?> type = service(NATIVE_RENDER_SERVICE);
        return hasRenderingPreferences(type) ? NativeRenderMode.ABSENT : read(type, "isBufferedRender");
    }

    public static Map<String, Object> status()
    {
        Modes initial = STARTUP.get();
        Modes current = hasRenderingPreferences() ? modes() : initial;
        return current.status(initial, System::getProperty);
    }

    record Modes(NativeRenderMode nativeMode, NativeRenderMode buffered, NativeRenderMode calculation,
        NativeRenderMode standalone)
    {
        Map<String, Object> status(Modes initial, UnaryOperator<String> property)
        {
            Map<String, Object> flags = new LinkedHashMap<>();
            flags.put(NATIVE, state(initial.nativeMode, nativeMode, property.apply(NATIVE)));
            if (buffered == NativeRenderMode.ABSENT)
            {
                flags.put(CALCULATION, state(initial.calculation, calculation, property.apply(CALCULATION)));
                flags.put(STANDALONE, state(initial.standalone, standalone, property.apply(STANDALONE)));
            }
            else
                flags.put(BUFFERED, state(initial.buffered, buffered, property.apply(BUFFERED)));
            return flags;
        }

        private Map<String, Object> state(NativeRenderMode initial, NativeRenderMode current, String requested)
        {
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("atStartup", initial.name().toLowerCase(Locale.ROOT));
            if (requested != null)
                state.put("requested", requested);
            if (buffered == NativeRenderMode.ABSENT)
            {
                state.put("current", current.name().toLowerCase(Locale.ROOT));
                state.put("overridden", requested != null);
            }
            return state;
        }
    }
}
