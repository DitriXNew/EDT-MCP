// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.transport;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.McpServer;
import com.ditrix.edt.mcp.server.ipc.EndpointRegistry;

/** Tests outside OSGi have no host to supply the listener's call state. */
public final class TestIpcListeners
{
    private TestIpcListeners() { }

    public static IpcListener open(EndpointRegistry registry) throws IOException
    {
        return Activator.getDefault() == null
            ? new IpcListener(registry, "test", null, new McpServer()) //$NON-NLS-1$
            : new IpcListener(registry, "test", null); //$NON-NLS-1$
    }

    @FunctionalInterface
    public interface ListenerCheck
    {
        void run(IpcListener listener) throws Exception;
    }

    /** Publish a real listener for status checks, then restore the plugin's listener even if a check fails. */
    public static void withListener(EndpointRegistry registry, ListenerCheck check) throws Exception
    {
        Field field = StdioPluginSupport.class.getDeclaredField("LISTENER"); //$NON-NLS-1$
        // AtomicReference.set accepts Object after erasure. Verify the declared element type before writing.
        if (!(field.getGenericType() instanceof ParameterizedType type)
            || type.getRawType() != AtomicReference.class || type.getActualTypeArguments()[0] != IpcListener.class)
        {
            throw new AssertionError(field.toGenericString());
        }
        field.setAccessible(true);
        AtomicReference<?> slot = (AtomicReference<?>)field.get(null);
        Method set = AtomicReference.class.getMethod("set", Object.class); //$NON-NLS-1$
        IpcListener previous = IpcListener.class.cast(slot.get());
        try (IpcListener listener = open(registry))
        {
            set.invoke(slot, listener);
            check.run(listener);
        }
        finally
        {
            set.invoke(slot, previous);
        }
    }
}
