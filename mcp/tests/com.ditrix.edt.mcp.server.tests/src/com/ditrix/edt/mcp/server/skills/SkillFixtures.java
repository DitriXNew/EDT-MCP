/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.skills;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Catalogues of made-up skill files under the bundled names. */
public final class SkillFixtures
{
    /** The tool lists of the first fixture skills, by listing position. */
    private static final String[] LISTED = { "tool_a tool_b", "tool_b" }; //$NON-NLS-1$ //$NON-NLS-2$

    private SkillFixtures()
    {
    }

    /** @return a {@code SKILL.md} text with the given frontmatter fields and body */
    public static String skillFile(String name, String description, String body)
    {
        return "---\nname: " + name + "\ndescription: " + description + "\n---\n" + body;
    }

    /** @return the description every fixture skill has */
    public static String description(String name)
    {
        return "Load for " + name + ".";
    }

    /**
     * A catalogue whose every bundled name reads a fixture file; the first skill lists {@code tool_a} and
     * {@code tool_b}, the second {@code tool_b}, the others list none.
     */
    public static SkillCatalogue catalogue(boolean crlf, boolean bom)
    {
        Map<String, String> texts = new HashMap<>();
        for (int i = 0; i < SkillCatalogue.NAMES.size(); i++)
        {
            String name = SkillCatalogue.NAMES.get(i);
            String tools = ""; //$NON-NLS-1$
            if (i < LISTED.length)
            {
                tools = "\nmetadata:\n  edt-mcp-tools: " + LISTED[i]; //$NON-NLS-1$
            }
            texts.put(name, "---\nname: " + name + "\ndescription: " + description(name) + tools + "\n---\n# " + name
                + "\n\nBody. \u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.\n");
        }
        return catalogue(texts, crlf, bom);
    }

    /** A catalogue reading the given texts by skill name, line ends and BOM as asked. */
    public static SkillCatalogue catalogue(Map<String, String> texts, boolean crlf, boolean bom)
    {
        Map<String, byte[]> files = new HashMap<>();
        texts.forEach((name, value) -> {
            String text = crlf ? value.replace("\n", "\r\n") : value;
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bom)
            {
                byte[] withBom = new byte[bytes.length + 3];
                withBom[0] = (byte)0xEF;
                withBom[1] = (byte)0xBB;
                withBom[2] = (byte)0xBF;
                System.arraycopy(bytes, 0, withBom, 3, bytes.length);
                bytes = withBom;
            }
            files.put(SkillCatalogue.BUNDLE_DIR + name + '/' + SkillCatalogue.SKILL_FILE, bytes);
        });
        return new SkillCatalogue(files::get);
    }
}
