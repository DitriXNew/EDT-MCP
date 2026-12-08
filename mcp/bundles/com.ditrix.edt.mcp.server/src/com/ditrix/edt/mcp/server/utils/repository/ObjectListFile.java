/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/**
 * The {@code -Objects} file of a repository command: XML in UTF-8 with a BOM, top-level objects under their English
 * type token ({@code Справочник.Товары} is written {@code Catalog.Товары}) and the configuration root as
 * {@code <Configuration>}. The root never includes its children: that would be the whole configuration.
 */
final class ObjectListFile
{
    /** The address of the configuration root in an object list. */
    static final String CONFIGURATION_ROOT = "Configuration"; //$NON-NLS-1$

    private static final String NAMESPACE = "http://v8.1c.ru/8.3/config/objects"; //$NON-NLS-1$

    private static final byte[] BOM = {(byte)0xEF, (byte)0xBB, (byte)0xBF};

    private ObjectListFile()
    {
    }

    /**
     * Canonicalizes an object list: English type tokens, duplicates removed, order kept.
     *
     * @param objects {@code Type.Name} addresses in either language, or {@code Configuration}
     * @return the canonical addresses
     * @throws IllegalArgumentException for an empty list or an address that is not a top-level object
     */
    static List<String> canonical(Collection<String> objects)
    {
        if (objects == null || objects.isEmpty())
        {
            throw new IllegalArgumentException("The object list is empty. Without -Objects Designer acts on the " //$NON-NLS-1$
                + "whole configuration, so Designer was not launched; name at least one object."); //$NON-NLS-1$
        }
        Set<String> result = new LinkedHashSet<>();
        for (String object : objects)
        {
            result.add(canonicalObject(object));
        }
        return new ArrayList<>(result);
    }

    private static String canonicalObject(String object)
    {
        String address = object == null ? "" : object.strip(); //$NON-NLS-1$
        if (!address.codePoints().allMatch(ObjectListFile::isXmlCharacter))
        {
            throw new IllegalArgumentException("An object address holds a control character or another character " //$NON-NLS-1$
                + "that an XML 1.0 file cannot carry; remove it."); //$NON-NLS-1$
        }
        if (CONFIGURATION_ROOT.equalsIgnoreCase(address) || "Конфигурация".equalsIgnoreCase(address)) //$NON-NLS-1$
        {
            return CONFIGURATION_ROOT;
        }
        String[] parts = address.split("\\.", -1); //$NON-NLS-1$
        if (parts.length != 2 || parts[1].isBlank())
        {
            throw new IllegalArgumentException("'" + address + "' is not a top-level object address: use " //$NON-NLS-1$ //$NON-NLS-2$
                + "Type.Name (e.g. Catalog.Products) or Configuration for the configuration root."); //$NON-NLS-1$
        }
        String type = MetadataTypeUtils.toEnglishSingular(parts[0]);
        if (type == null)
        {
            throw new IllegalArgumentException("'" + parts[0] + "' in '" + address //$NON-NLS-1$ //$NON-NLS-2$
                + "' is not a metadata type: use Type.Name (e.g. Catalog.Products)."); //$NON-NLS-1$
        }
        return type + "." + parts[1]; //$NON-NLS-1$
    }

    /**
     * @param canonical addresses from {@link #canonical(Collection)}
     * @param includeChildObjects whether a top-level object brings its subordinate objects (forms, templates)
     * @return the file content: UTF-8 with a BOM
     */
    static byte[] content(List<String> canonical, boolean includeChildObjects)
    {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"); //$NON-NLS-1$
        xml.append("<Objects xmlns=\"").append(NAMESPACE).append("\" version=\"1.0\">\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String address : canonical)
        {
            if (CONFIGURATION_ROOT.equals(address))
            {
                xml.append("\t<Configuration includeChildObjects=\"false\"/>\n"); //$NON-NLS-1$
            }
            else
            {
                xml.append("\t<Object fullName=\"").append(escape(address)) //$NON-NLS-1$
                    .append("\" includeChildObjects=\"").append(includeChildObjects).append("\"/>\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        xml.append("</Objects>\n"); //$NON-NLS-1$
        byte[] body = xml.toString().getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[BOM.length + body.length];
        System.arraycopy(BOM, 0, bytes, 0, BOM.length);
        System.arraycopy(body, 0, bytes, BOM.length, body.length);
        return bytes;
    }

    /** XML 1.0 {@code Char} without tab and line breaks, which no object name holds. */
    private static boolean isXmlCharacter(int codePoint)
    {
        return codePoint >= 0x20 && codePoint <= 0xD7FF || codePoint >= 0xE000 && codePoint <= 0xFFFD
            || codePoint >= 0x10000 && codePoint <= 0x10FFFF;
    }

    private static String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            .replace("\"", "&quot;"); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
