// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import static org.mockito.Mockito.mock;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com._1c.g5.v8.dt.platform.doc.PlatformDocProvider;
import com._1c.g5.v8.dt.platform.doc.PlatformDocTreeLoader;

/** The platform's own help reader over synthetic files; restores the process-wide provider when closed. */
final class PlatformHelpFixture implements AutoCloseable
{
    private static final String OBJECTS = "SyntaxHelperContext/objects/"; //$NON-NLS-1$

    private final StringBuilder tree = new StringBuilder();
    private final Map<String, String> pages = new HashMap<>();
    private final Map<String, IOException> failures = new HashMap<>();
    private final Field providerField = field("provider"); //$NON-NLS-1$
    private final Field resolvedField = field("providerResolved"); //$NON-NLS-1$
    private final Object previousProvider = providerField.get(null);
    private final boolean previousResolved = resolvedField.getBoolean(null);

    /** How many files the reader opened. */
    final AtomicInteger reads = new AtomicInteger();

    /** Thrown for the tree when set. */
    IOException treeFailure;

    PlatformHelpFixture() throws ReflectiveOperationException
    {
        Class<?> loaderClass = PlatformDocProvider.class.getConstructors()[0].getParameterTypes()[0];
        Object loader = mock(loaderClass, call -> {
            switch (call.getMethod().getName())
            {
            case "getInputStream": //$NON-NLS-1$
                reads.incrementAndGet();
                if (treeFailure != null)
                {
                    throw treeFailure;
                }
                return stream("<root>" + tree + "</root>"); //$NON-NLS-1$ //$NON-NLS-2$
            case "getHtmlInputStream": //$NON-NLS-1$
                reads.incrementAndGet();
                return page(call.getArgument(1) + ":" + call.getArgument(2)); //$NON-NLS-1$
            default:
                return null;
            }
        });
        Constructor<?> treeLoader = PlatformDocTreeLoader.class.getDeclaredConstructor(loaderClass);
        treeLoader.setAccessible(true);
        providerField.set(null,
            PlatformDocProvider.class.getConstructors()[0].newInstance(loader, treeLoader.newInstance(loader)));
        resolvedField.setBoolean(null, true);
    }

    /** Files a type page with its members, each made by {@link #member}. */
    PlatformHelpFixture type(int code, String name, String nameRu, String... members)
    {
        tree.append(node(id(code), name, nameRu, OBJECTS + name + ".html")) //$NON-NLS-1$
            .append("<node ru-name=\"\u0413\u0440\u0443\u043f\u043f\u0430\" en-name=\"Group\" catalog=\"true\">"); //$NON-NLS-1$
        for (String member : members)
        {
            tree.append(member);
        }
        tree.append("</node></node>"); //$NON-NLS-1$
        return this;
    }

    /**
     * One member page.
     *
     * @param folder methods, properties, events or ctors
     * @param en the English page's content, {@code null} when the page is not written in English
     * @param ru the Russian page's content, or {@code null}
     */
    String member(int type, String folder, int code, String name, String nameRu, String en, String ru)
    {
        String path = OBJECTS + type + '/' + folder + '/' + name + code + ".html"; //$NON-NLS-1$
        put("en:" + path, en); //$NON-NLS-1$
        put("ru:" + path, ru); //$NON-NLS-1$
        char kind = "methods".equals(folder) ? 'M' : "properties".equals(folder) ? 'A' //$NON-NLS-1$ //$NON-NLS-2$
            : "events".equals(folder) ? 'E' : 'C'; //$NON-NLS-1$
        return node(id(type) + kind + String.format("%05d", code), name, nameRu, path) + "</node>"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Makes one page unreadable in both languages. */
    void unreadable(int type, String folder, int code, String name, IOException failure)
    {
        String path = OBJECTS + type + '/' + folder + '/' + name + code + ".html"; //$NON-NLS-1$
        failures.put("en:" + path, failure); //$NON-NLS-1$
        failures.put("ru:" + path, failure); //$NON-NLS-1$
    }

    /** The markup of one parameter; {@code prefix} is empty or a syntax variant such as {@code sv-0-}. */
    static String parameter(String prefix, int index, String name, String description)
    {
        return parameter(prefix, index, name, "Structure", description); //$NON-NLS-1$
    }

    static String parameter(String prefix, int index, String name, String type, String description)
    {
        String id = prefix + "parameter-" + index; //$NON-NLS-1$
        return "<div class=\"parameter\"><div class=\"parameter-title\"><span id=\"" + id + "\" data-optional=\"1\">" //$NON-NLS-1$ //$NON-NLS-2$
            + name + "</span> (optional)</div><div class=\"parameter-content\"><div class=\"types\">Type: " //$NON-NLS-1$
            + "<a href=\"v8help://x.html\" id=\"" + id + "-type-0\">" + type + "</a>.</div>" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "<div class=\"description\" id=\"" + id + "-description\">" + description + "</div></div></div>"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static String section(String id, String html)
    {
        return "<div class=\"chapter-content\" id=\"" + id + "\">" + html + "</div>"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private void put(String key, String content)
    {
        if (content != null)
        {
            pages.put(key, "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body><div id=\"content\">" //$NON-NLS-1$
                + content + "</div></body></html>"); //$NON-NLS-1$
        }
    }

    private Object page(String key) throws IOException
    {
        if (failures.containsKey(key))
        {
            throw failures.get(key);
        }
        if (!pages.containsKey(key))
        {
            throw new FileNotFoundException();
        }
        return stream(pages.get(key));
    }

    private static String id(int type)
    {
        return String.format("00060O%05d", type); //$NON-NLS-1$
    }

    private static String node(String id, String name, String nameRu, String path)
    {
        return "<node id=\"" + id + "\" ru-name=\"" + nameRu + "\" en-name=\"" + name + "\" ru-element=\"" + nameRu //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "\" en-element=\"" + name + "\" href=\"" + path + "\" catalog=\"false\">"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static ByteArrayInputStream stream(String text)
    {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Field field(String name) throws ReflectiveOperationException
    {
        Field field = PlatformHelpService.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Override
    public void close() throws ReflectiveOperationException
    {
        providerField.set(null, previousProvider);
        resolvedField.setBoolean(null, previousResolved);
    }
}
