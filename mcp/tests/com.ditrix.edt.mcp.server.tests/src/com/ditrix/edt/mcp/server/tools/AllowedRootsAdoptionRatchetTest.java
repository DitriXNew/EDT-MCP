/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.GuideLoader;
import com.ditrix.edt.mcp.server.utils.PathSpelling;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A location outside a project is taken as {@code <root>/<path>} through {@link AllowedRoots}: every such parameter
 * says so with {@link AllowedRoots#SHAPE}, no other path-like parameter is declared, and no source outside the owner
 * decides an Allowed root itself.
 */
public class AllowedRootsAdoptionRatchetTest
{
    /** The location parameters by tool; the list only grows. */
    static final Map<String, Set<String>> LOCATIONS = new TreeMap<>(Map.ofEntries(
        Map.entry("create_project", Set.of("location")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("import_existing_project", Set.of("path")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("import_project_from_file", Set.of("filePath", "location")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Map.entry("import_configuration_from_xml", Set.of("importPath", "location")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Map.entry("export_configuration_to_xml", Set.of("outputPath")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("export_configuration_to_file", Set.of("outputFile")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("build_external_objects", Set.of("outputDir")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("compare_configurations", Set.of("mergeRulesFile")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("merge_rules", Set.of("filePath", "basedOn")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Map.entry("create_infobase", Set.of("infobaseFile")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("infobase_extensions", Set.of("cfePath")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("get_event_log", Set.of("logDir")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("get_tech_log", Set.of("path")), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("manage_tech_log", Set.of("location", "path", "outputPath")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Map.entry("manage_profiling_results", Set.of("exportPath", "importPath")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Map.entry("create_metadata", Set.of("templateFile")))); //$NON-NLS-1$ //$NON-NLS-2$

    /** A parameter name that reads as a filesystem location. */
    private static final Pattern PATH_LIKE = Pattern.compile("(?i).*(path|dir|directory|file|folder|location)"); //$NON-NLS-1$

    /** Path-like names that are not filesystem locations: tree or model addresses. */
    private static final Set<String> NOT_LOCATIONS = Set.of("expandPath", "profile"); //$NON-NLS-1$ //$NON-NLS-2$

    /** Code that decides containment or spelling of a caller's location itself instead of asking the owner. */
    private static final Pattern OWN_DECISION = Pattern.compile(
        "\\bisAbsolute\\(\\)\\s*\\)?\\s*\\{?[^;\\n]*\\b(must be|absolute)" //$NON-NLS-1$
            + "|\\bPREF_ALLOWED_ROOTS\\b|mcpAllowedRoots|EDT_MCP_ALLOWED_ROOTS"); //$NON-NLS-1$

    /** The owner, its preference key and the preference page may name the configuration. */
    private static final Set<String> OWNERS = Set.of("AllowedRoots.java", "ToolPreferences.java", //$NON-NLS-1$ //$NON-NLS-2$
        "GeneralTab.java", "PreferenceInitializer.java"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Absolute-path checks that never see a caller's location: the stdio launcher's own
     * command-line paths, git's own files, and an invariant on an already-resolved location.
     */
    private static final Set<String> NOT_CALLER_LOCATIONS = Set.of("PrivatePaths.java", //$NON-NLS-1$
        "StdioBootstrap.java", "GitCommonPath.java", "TechLogCapture.java"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @After
    public void tearDown()
    {
        McpToolRegistry.getInstance().clear();
    }

    @Test
    public void guideExamplesUseWindowedLocations()
    {
        List<String> problems = new ArrayList<>();
        LOCATIONS.forEach((tool, names) -> {
            String guide = GuideLoader.load(tool);
            for (String name : names)
            {
                // JSON, unquoted keys in merge_rules and the infobaseFile="..." call notation.
                Matcher values = Pattern.compile("\\b" + Pattern.quote(name) + "\"?\\s*[:=]\\s*\"([^\"]+)\"")
                    .matcher(guide);
                while (values.find())
                {
                    String rule = PathSpelling.rootRelativeRule(values.group(1));
                    if (rule != null)
                    {
                        problems.add(tool + "." + name + " " + rule + ": " + values.group(1));
                    }
                }
            }
        });
        Matcher clone = Pattern.compile("\"clone [^\"]+ ([^\" ]+)\"").matcher(GuideLoader.load("git"));
        assertTrue("git needs a clone example", clone.find());
        do
        {
            assertEquals(clone.group(), null, PathSpelling.rootRelativeRule(clone.group(1)));
        }
        while (clone.find());
        assertEquals(List.of(), problems);
    }

    @Test
    public void everyLocationParameterTakesARootAndNoOtherPathIsDeclared()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        BuiltInToolRegistrar.registerAll(registry);
        List<String> problems = new ArrayList<>();
        Set<String> registered = new TreeSet<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            registered.add(tool.getName());
            problems.addAll(violations(tool.getName(), tool.getInputSchema(),
                LOCATIONS.getOrDefault(tool.getName(), Set.of())));
        }
        for (String name : LOCATIONS.keySet())
        {
            if (!registered.contains(name))
            {
                problems.add(name + ": listed with locations but no such tool is registered"); //$NON-NLS-1$
            }
        }
        assertTrue("Allowed-root adoption violations:\n  " + String.join("\n  ", problems), problems.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void noSourceOutsideTheOwnerDecidesARoot() throws IOException
    {
        Path sources = ModuleAddressAdoptionRatchetTest.sourceRoot();
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.walk(sources))
        {
            for (Path file : (Iterable<Path>)files.filter(f -> f.toString().endsWith(".java"))::iterator) //$NON-NLS-1$
            {
                String name = file.getFileName().toString();
                if (OWNERS.contains(name) || NOT_CALLER_LOCATIONS.contains(name))
                {
                    continue;
                }
                problems.addAll(sourceViolations(sources.relativize(file).toString(),
                    Files.readString(file, StandardCharsets.UTF_8)));
            }
        }
        assertTrue("sources that decide an Allowed root themselves:\n  " + String.join("\n  ", problems), //$NON-NLS-1$ //$NON-NLS-2$
            problems.isEmpty());
    }

    /** The checkers themselves, so an empty result does not pass vacuously. */
    @Test
    public void theCheckersRefuseAbsolutePathsAndOwnCopies()
    {
        String good = JsonSchemaBuilder.object().stringProperty("outputDir", AllowedRoots.describe("Target")) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("expandPath", "Tree path.").build(); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of(), violations("t", good, Set.of("outputDir"))); //$NON-NLS-1$ //$NON-NLS-2$

        String absolute = JsonSchemaBuilder.object().stringProperty("outputDir", "Absolute target folder.").build(); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("t: 'outputDir' does not take '<root>/<path>' through AllowedRoots.describe"), //$NON-NLS-1$
            violations("t", absolute, Set.of("outputDir"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("t: declares path-like 'outputDir' that is not a listed location"), //$NON-NLS-1$
            violations("t", absolute, Set.of())); //$NON-NLS-1$
        assertEquals(List.of("t: listed location 'logDir' is not declared"), //$NON-NLS-1$
            violations("t", good, Set.of("outputDir", "logDir"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        assertEquals(List.of(), sourceViolations("A.java", "AllowedRoots.resolve(value, \"outputDir\").path();")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, sourceViolations("A.java", //$NON-NLS-1$
            "if (!folder.isAbsolute()) { return error(\"must be an absolute folder\"); }").size()); //$NON-NLS-1$
        assertEquals(1, sourceViolations("A.java", "node.get(ToolPreferences.PREF_ALLOWED_ROOTS, \"\")").size()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static List<String> violations(String tool, String inputSchema, Set<String> locations)
    {
        List<String> problems = new ArrayList<>();
        JsonObject declared = properties(inputSchema);
        for (String name : new TreeSet<>(declared.keySet()))
        {
            JsonObject property = declared.getAsJsonObject(name);
            boolean string = property.has("type") && "string".equals(property.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String description = property.has("description") ? property.get("description").getAsString() : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (locations.contains(name))
            {
                if (!string || !description.endsWith(AllowedRoots.SHAPE))
                {
                    problems.add(tool + ": '" + name + "' does not take '<root>/<path>' through AllowedRoots.describe"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            else if (string && PATH_LIKE.matcher(name).matches() && !NOT_LOCATIONS.contains(name))
            {
                problems.add(tool + ": declares path-like '" + name + "' that is not a listed location"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        for (String name : new TreeSet<>(locations))
        {
            if (!declared.has(name))
            {
                problems.add(tool + ": listed location '" + name + "' is not declared"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return problems;
    }

    static List<String> sourceViolations(String file, String source)
    {
        List<String> problems = new ArrayList<>();
        Matcher own = OWN_DECISION.matcher(source);
        while (own.find())
        {
            problems.add(file + ": " + own.group()); //$NON-NLS-1$
        }
        return problems;
    }

    private static JsonObject properties(String schema)
    {
        JsonElement properties = JsonParser.parseString(schema).getAsJsonObject().get("properties"); //$NON-NLS-1$
        return properties != null && properties.isJsonObject() ? properties.getAsJsonObject() : new JsonObject();
    }
}
