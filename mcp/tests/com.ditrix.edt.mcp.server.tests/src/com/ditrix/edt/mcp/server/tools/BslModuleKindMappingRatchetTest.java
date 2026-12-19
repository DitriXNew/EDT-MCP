// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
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
 * appear in a new place. The inventory pins the exact literals per file, so swapping one cannot hide another.
 */
public class BslModuleKindMappingRatchetTest
{
    private static final String OWNER = "BslModuleAddress.java"; //$NON-NLS-1$
    private static final Pattern NON_CODE = Pattern.compile("/\\*[\\s\\S]*?\\*/|//[^\\r\\n]*" //$NON-NLS-1$
        + "|'(?:\\\\.|[^'\\\\\\r\\n])+'|\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\""); //$NON-NLS-1$
    private static final Pattern MAPPING = mappingLiteral();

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
        Map<String, List<String>> actual = new TreeMap<>();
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
                    List<String> found = mappingLiteralsIn(Files.readString(file));
                    if (!found.isEmpty())
                    {
                        actual.put(bundles.relativize(file).toString().replace('\\', '/'), found);
                    }
                }
            }
        }
        assertEquals("Module kind tokens and file names belong to BslModuleAddress (Kind.token(), fileName(), " //$NON-NLS-1$
            + "featureName()); tighten this inventory when a caller migrates", expected(), actual); //$NON-NLS-1$
    }

    /** The matcher itself: whole tokens and module file names with either separator; no route or prose. */
    @Test
    public void theMatcherSeesKindLiteralsAndFileNamesOnly()
    {
        for (String literal : new String[] { "ObjectModule", "objectModule", "Module", "ObjectModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "/Module.bsl", "Forms/F/Module.bsl", "Forms\\F\\Module.bsl", "\\CommandModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            BslModuleAddress.Kind.SESSION_MODULE.russianToken() })
        {
            assertTrue(literal, MAPPING.matcher(literal).matches());
        }
        for (String literal : new String[] { "docs/Module", "/ObjectModule", "Forms\\F\\Module", "module", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "MODULE", BslModuleAddress.Kind.MODULE.russianToken().toLowerCase(java.util.Locale.ROOT), //$NON-NLS-1$
            "Modules", "ModuleType", "Module.bsl.bak", "Module.txt", "FormModule", "ObjectModule ", "" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        {
            assertFalse(literal, MAPPING.matcher(literal).matches());
        }
    }

    /** A classifier that normalises case before it compares is still a classifier. */
    @Test
    public void theMatcherIgnoresTheCaseOfAModuleFileName()
    {
        for (String literal : new String[] { "objectmodule.bsl", "OBJECTMODULE.BSL", "/module.bsl", "module.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "forms/f/module.bsl", "managermodule", "MANAGERMODULE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            BslModuleAddress.Kind.OBJECT_MODULE.russianToken().toLowerCase(java.util.Locale.ROOT) })
        {
            assertTrue(literal, MAPPING.matcher(literal).matches());
        }
        assertEquals(List.of("objectmodule.bsl"), mappingLiteralsIn( //$NON-NLS-1$
            "class A { boolean b(String path) { return path.toLowerCase(Locale.ROOT).endsWith(\"objectmodule.bsl\"); } }")); //$NON-NLS-1$
    }

    /** The source scan decodes Java escapes, so a backslash path or a unicode escape cannot hide a literal. */
    @Test
    public void theScanDecodesEscapesAndSkipsCommentsAndChars()
    {
        String source = "class A {\n" //$NON-NLS-1$
            + "  String a = \"Forms\\\\F\\\\Module.bsl\";\n" //$NON-NLS-1$
            + "  String b = \"\\u004fbjectModule\";\n" //$NON-NLS-1$
            + "  String c = \"docs/Module\"; char q = '\"'; String d = \"say \\\"ManagerModule\\\"\";\n" //$NON-NLS-1$
            + "  // \"SessionModule\"\n" //$NON-NLS-1$
            + "  /* \"CommandModule\" */ String e = \"RecordSetModule\";\n" //$NON-NLS-1$
            + "}\n"; //$NON-NLS-1$
        assertEquals(List.of("Forms\\F\\Module.bsl", "ObjectModule", "RecordSetModule"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            mappingLiteralsIn(source));
    }

    /** The mapping literals of a Java source, decoded and sorted. */
    private static List<String> mappingLiteralsIn(String source)
    {
        List<String> found = new ArrayList<>();
        Matcher token = NON_CODE.matcher(source);
        while (token.find())
        {
            String text = token.group();
            if (text.startsWith("\"")) //$NON-NLS-1$
            {
                String value = unescape(text.substring(1, text.length() - 1));
                if (MAPPING.matcher(value).matches())
                {
                    found.add(value);
                }
            }
        }
        Collections.sort(found);
        return found;
    }

    /**
     * A whole literal that is a kind token, a Russian token or a feature name, optionally with {@code .bsl};
     * or a path of either separator that ends in a module file name. Case is ignored, so a classifier that
     * normalises case first ({@code "objectmodule.bsl"}) is seen too, except for the bare {@code Module} and
     * its Russian token: in lower case they are parameter and JSON key names.
     */
    private static Pattern mappingLiteral()
    {
        List<String> names = new ArrayList<>();
        for (BslModuleAddress.Kind kind : BslModuleAddress.Kind.values())
        {
            names.add(Pattern.quote(kind.token()));
            names.add(Pattern.quote(kind.russianToken()));
        }
        String any = "(?iu:" + String.join("|", names) + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String bare = Pattern.quote(BslModuleAddress.Kind.MODULE.token()) + '|'
            + Pattern.quote(BslModuleAddress.Kind.MODULE.russianToken());
        return Pattern.compile("(?:[\\s\\S]*[/\\\\])?" + any + "(?i:\\.bsl)" //$NON-NLS-1$ //$NON-NLS-2$
            + "|(?!(?iu:" + bare + ")$)" + any + "|" + bare); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Decodes the Java escapes of a string literal body. */
    private static String unescape(String literal)
    {
        StringBuilder text = new StringBuilder(literal.length());
        for (int i = 0; i < literal.length(); i++)
        {
            char c = literal.charAt(i);
            if (c != '\\' || i + 1 == literal.length())
            {
                text.append(c);
                continue;
            }
            char next = literal.charAt(++i);
            if (next == 'u')
            {
                while (i + 1 < literal.length() && literal.charAt(i + 1) == 'u')
                {
                    i++;
                }
                text.append((char)Integer.parseInt(literal.substring(i + 1, i + 5), 16));
                i += 4;
                continue;
            }
            text.append(switch (next)
            {
                case 'b' -> '\b';
                case 't' -> '\t';
                case 'n' -> '\n';
                case 'f' -> '\f';
                case 'r' -> '\r';
                case 's' -> ' ';
                default -> next;
            });
        }
        return text.toString();
    }

    private static Map<String, List<String>> expected()
    {
        String core = "com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/"; //$NON-NLS-1$
        String semantic = "com.ditrix.edt.mcp.server.semantic/src/com/ditrix/edt/mcp/server/semantic/"; //$NON-NLS-1$
        Map<String, List<String>> expected = new TreeMap<>();
        // The semantic bundle does not depend on the core bundle, so it cannot reach the owner.
        expected.put(semantic + "MethodExtractor.java", List.of("/ManagerModule.bsl", "ObjectModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "RecordSetModule.bsl", "ValueManagerModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put(semantic + "SemanticUi.java", List.of("Module")); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put(core + "tools/hierarchy/CallerReport.java", List.of("Module")); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put(core + "tools/impl/GetMetadataObjectsTool.java", List.of("ManagerModule", "ManagerModule", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "ObjectModule", "ObjectModule", "commandModule", "managerModule", "objectModule", "recordSetModule", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            "valueManagerModule")); //$NON-NLS-1$
        expected.put(core + "tools/impl/GoToDefinitionTool.java", List.of("/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        // The moduleType values of its objectName input; they go with that input.
        expected.put(core + "tools/impl/WriteModuleSourceTool.java", List.of("CommandModule", "ManagerModule", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Module", "ObjectModule", "RecordSetModule")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // A dummy URI for the BSL resource-service lookup; it names no real module.
        expected.put(core + "utils/BslModuleUtils.java", List.of("/nopr/module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put(core + "utils/BslCallTargetResolver.java", List.of("ManagerModule.bsl", "Module.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "ObjectModule.bsl", "ValueManagerModule.bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put(core + "utils/EmptyModuleRemoval.java", List.of("ManagerModule.bsl", "ObjectModule.bsl", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "managerModule", "objectModule")); //$NON-NLS-1$ //$NON-NLS-2$
        // The trailing segment of a marker presentation, a nested-kind token of the FQN filter.
        expected.put(core + "utils/MetadataTypeUtils.java", List.of("Module")); //$NON-NLS-1$ //$NON-NLS-2$
        expected.put(core + "utils/MethodReferenceValidator.java", List.of("/Module.bsl", "/Module.bsl")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        expected.put(core + "utils/ProfilingReport.java", List.of("Module")); //$NON-NLS-1$ //$NON-NLS-2$
        return expected;
    }
}
