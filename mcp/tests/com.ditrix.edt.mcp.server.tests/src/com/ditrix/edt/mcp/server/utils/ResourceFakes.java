/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Hand-made fakes of the workspace interfaces ({@code IFile}, {@code IFolder}, the rule factory) for the tests of
 * the guarded write and the rollback: a method answers what was scripted by name, any other call fails the test,
 * so a test sees every call the code under test makes. Plain {@link Proxy} objects - no mocking library.
 */
public final class ResourceFakes
{
    /** A scripted fake: the answers by method name; the calls it saw, in order, as {@code name(args)}. */
    public static final class Script
    {
        private final Map<String, Function<Object[], Object>> answers = new HashMap<>();
        private final java.util.List<String> calls = new java.util.ArrayList<>();

        /**
         * @param method the method name
         * @param answer computes the answer (or throws) from the call's arguments
         * @return this script
         */
        public Script on(String method, Function<Object[], Object> answer)
        {
            answers.put(method, answer);
            return this;
        }

        /** @return the calls seen so far, as {@code name} entries in order */
        public java.util.List<String> calls()
        {
            return calls;
        }

        /**
         * @param type the interface to fake
         * @return the fake
         */
        public <T> T as(Class<T> type)
        {
            InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                switch (name)
                {
                case "toString": //$NON-NLS-1$
                    return type.getSimpleName() + "Fake"; //$NON-NLS-1$
                case "hashCode": //$NON-NLS-1$
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals": //$NON-NLS-1$
                    return Boolean.valueOf(proxy == args[0]);
                default:
                    break;
                }
                calls.add(name);
                Function<Object[], Object> answer = answers.get(name);
                if (answer == null)
                {
                    throw new AssertionError("unscripted call " + type.getSimpleName() + "." + name); //$NON-NLS-1$ //$NON-NLS-2$
                }
                Object result = answer.apply(args == null ? new Object[0] : args);
                if (result == null && method.getReturnType() == boolean.class)
                {
                    return Boolean.FALSE;
                }
                return result;
            };
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
        }
    }

    private ResourceFakes()
    {
        // Utility class
    }

    /** @return an empty script */
    public static Script script()
    {
        return new Script();
    }
}
