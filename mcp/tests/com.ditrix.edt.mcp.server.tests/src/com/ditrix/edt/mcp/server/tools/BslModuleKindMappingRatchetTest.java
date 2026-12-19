// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.BslModuleAddress;

/**
 * Module kind tokens and file names belong to {@link BslModuleAddress}: a string literal that is a kind token,
 * its Russian token, its feature name or its file name ({@code ObjectModule}, {@code "/Module.bsl"}) cannot
 * appear in a new place.
 */
public class BslModuleKindMappingRatchetTest
{
    private static final String OWNER = "BslModuleAddress.java"; //$NON-NLS-1$

    @Test
    public void moduleKindMappingsCannotGrow() throws Exception
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath(); //$NON-NLS-1$
        while (root != null && !Files.isRegularFile(root.resolve("CLAUDE.md"))) //$NON-NLS-1$
        {
            root = root.getParent();
        }
        assertNotNull("Cannot locate source tree", root); //$NON-NLS-1$
        Path bundles = root.resolve("mcp/bundles"); //$NON-NLS-1$
        Pattern mapping = mappingLiteral();
        Pattern nonCode = Pattern.compile("/\\*[\\s\\S]*?\\*/|//[^\\r\\n]*|'(?:\\\\.|[^'\\\\\\r\\n])+'" //$NON-NLS-1$
            + "|\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\""); //$NON-NLS-1$
        Map<String, Integer> actual = new TreeMap<>();
        for (String bundle : List.of("com.ditrix.edt.mcp.server", "com.ditrix.edt.mcp.server.semantic")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Path source = bundles.resolve(bundle).resolve("src"); //$NON-NLS-1$
            try (var files = Files.walk(source))
            {
                for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) //$NON-NLS-1$
                {
                    if (file.getFileName().toString().equals(OWNER))
                    {
                        continue;
                    }
                    int count = 0;
                    Matcher token = nonCode.matcher(Files.readString(file));
                    while (token.find())
                    {
                        String text = token.group();
                        if (text.startsWith("\"") && mapping.matcher(unescape(text.substring(1, text.length() - 1))).matches()) //$NON-NLS-1$
                        {
                            count++;
                        }
                    }
                    if (count > 0)
                    {
                        actual.put(bundles.relativize(file).toString().replace('\\', '/'), count);
                    }
                }
            }
        }
        assertEquals("Module kind tokens and file names belong to BslModuleAddress (Kind.token(), fileName(), " //$NON-NLS-1$
            + "featureName()); tighten this inventory when a caller migrates", expected(), actual); //$NON-NLS-1$
    }

    /** A whole literal that is a kind token, a Russian token, a feature name or a file name, with any folder. */
    private static Pattern mappingLiteral()
    {
        List<String> names = new ArrayList<>();
        for (BslModuleAddress.Kind kind : BslModuleAddress.Kind.values())
        {
            names.add(Pattern.quote(kind.token()));
            names.add(Pattern.quote(kind.russianToken()));
            if (kind != BslModuleAddress.Kind.MODULE)
            {
                // The bare "module" is a parameter and JSON key name too, so only the longer feature names count.
                names.add(Pattern.quote(kind.featureName()));
            }
        }
        return Pattern.compile("(?:.*/)?(?:" + String.join("|", names) + ")(?:\\.bsl)?"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String unescape(String literal)
    {
        Matcher escape = Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(literal); //$NON-NLS-1$
        StringBuilder text = new StringBuilder();
        while (escape.find())
        {
            escape.appendReplacement(text, Matcher.quoteReplacement(
                String.valueOf((char)Integer.parseInt(escape.group(1), 16))));
        }
        return escape.appendTail(text).toString();
    }

    private static Map<String, Integer> expected()
    {
        String core = "com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/"; //$NON-NLS-1$
        String semantic = "com.ditrix.edt.mcp.server.semantic/src/com/ditrix/edt/mcp/server/semantic/"; //$NON-NLS-1$
        Map<String, Integer> expected = new TreeMap<>();
        // The semantic bundle does not depend on the core bundle, so it cannot reach the owner.
        expected.put(semantic + "MethodExtractor.java", 4); //$NON-NLS-1$
        expected.put(semantic + "SemanticUi.java", 1); //$NON-NLS-1$
        expected.put(core + "tools/hierarchy/CallerReport.java", 1); //$NON-NLS-1$
        expected.put(core + "tools/impl/GetMetadataObjectsTool.java", 9); //$NON-NLS-1$
        expected.put(core + "tools/impl/GoToDefinitionTool.java", 1); //$NON-NLS-1$
        // The moduleType values of its objectName input; they go with that input.
        expected.put(core + "tools/impl/WriteModuleSourceTool.java", 5); //$NON-NLS-1$
        expected.put(core + "utils/BslCallTargetResolver.java", 4); //$NON-NLS-1$
        expected.put(core + "utils/EmptyModuleRemoval.java", 4); //$NON-NLS-1$
        // The trailing segment of a marker presentation, a nested-kind token of the FQN filter.
        expected.put(core + "utils/MetadataTypeUtils.java", 1); //$NON-NLS-1$
        expected.put(core + "utils/MethodReferenceValidator.java", 2); //$NON-NLS-1$
        expected.put(core + "utils/ProfilingReport.java", 1); //$NON-NLS-1$
        return expected;
    }
}
