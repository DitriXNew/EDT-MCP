// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2025-2026 DitriX
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Every registered tool answers a project name no project can have the way it answers an unknown project:
 * a tool error naming the value, never an exception.
 */
public class IllegalProjectNameContractTest
{
    private static final String APPLICATION = "eclipse.application";
    private static final String ILLEGAL = "bad/name";
    private static final String UNKNOWN = "NoSuchProject";
    private static final String CATALOG = "Catalog.Products";
    private static final String MODULE = "CommonModule.Common";
    private static final String FQN = "fqn";
    private static final String METHOD_NAME = "methodName";
    private static final String APPLICATION_ID = "applicationId";
    private static final String PROJECT_NAME = "projectName";
    private static final String BASE_PROJECT_NAME = "baseProjectName";

    /** Arguments, by tool or tool.parameter, that carry the call past the checks made before the project's. */
    private static final Map<String, Map<String, String>> ARGUMENTS = Map.ofEntries(
        row("apply_metadata_changes", "operations", "[{\"action\":\"delete\",\"fqn\":\"Catalog.Products\"}]"),
        row("ask_workmate", "question", "Sample"),
        row("compare_configurations", "otherRevision", "HEAD", "ancestorRevision", "HEAD"),
        row("create_project." + BASE_PROJECT_NAME, "projectKind", "extension", PROJECT_NAME, UNKNOWN),
        row("delete_infobase", "infobaseName", "Sample"),
        row("delete_metadata", FQN, CATALOG),
        row("get_content_assist", FQN, MODULE),
        row("get_form_layout_snapshot", FQN, "CommonForm.Main"),
        row("get_form_screenshot", FQN, "CommonForm.Main"),
        row("get_method_call_hierarchy", FQN, MODULE, METHOD_NAME, "Run"),
        row("get_module_structure", FQN, MODULE),
        row("get_outgoing_structures", FQN, MODULE, METHOD_NAME, "Run"),
        row("get_symbol_info", FQN, MODULE),
        row("get_template_screenshot", FQN, "CommonTemplate.Main"),
        row("git", "command", "status"),
        row("go_to_definition", "symbol", "Common.Run"),
        row("launch", APPLICATION_ID, "Sample"),
        row("launch.externalObjectProjectName", PROJECT_NAME, UNKNOWN, "externalObjectName", "Report"),
        row("modify_metadata", "properties", "[{\"name\":\"comment\",\"value\":\"x\"}]"),
        row("read_method_source", FQN, MODULE, METHOD_NAME, "Run"),
        row("read_module_source", FQN, MODULE),
        row("remove_breakpoint", FQN, MODULE, "lineNumber", "1"),
        row("run_yaxunit_tests", APPLICATION_ID, "Sample"),
        row("set_breakpoint", FQN, MODULE),
        row("set_infobase_credentials", APPLICATION_ID, "Sample", "user", "Sample"),
        row("template_content", "method", "read", FQN, "CommonTemplate.Main"),
        row("terminate_launch", "all", "true"),
        row("update_database", APPLICATION_ID, "Sample"),
        row("validate_query", "queryText", "SELECT 1"),
        row("write_module_source", FQN, MODULE, "mode", "replace", "source", "// x"),
        row("write_module_source.fromProjectName", FQN, MODULE, "mode", "append", "source", "", "fromFqn", MODULE,
            "methodNames", "[\"Run\"]"));

    /** They name a project to create or its base, so they refuse the name by their own rule. */
    private static final Set<String> OWN_ANSWER = Set.of("create_project.projectName",
        "import_configuration_from_xml.projectName", "import_configuration_from_xml.baseProjectName",
        "import_project_from_file.projectName", "import_project_from_file.baseProjectName");

    /** Calls whose answer is not about the project, with the reason; they still must not throw. */
    private static final Map<String, String> ANSWERS_SOMETHING_ELSE = Map.ofEntries(
        Map.entry("adopt_metadata_object.extensionProjectName", "projectName is resolved first"),
        Map.entry("clone_metadata_object.targetProjectName", "projectName is resolved first"),
        Map.entry("clone_metadata_set.targetProjectName", "projectName is resolved first"),
        Map.entry("write_module_source.fromProjectName", "projectName is resolved first"),
        Map.entry("cancel_job.projectName", "the job is looked up by jobId"),
        Map.entry("get_job_status.projectName", "the job is looked up by jobId"),
        Map.entry("get_check_description.projectName", "the check is looked up by checkId"),
        Map.entry("get_platform_documentation.projectName", "the type is looked up by typeName"),
        Map.entry("list_breakpoints.projectName", "a filter that matches nothing"),
        Map.entry("list_configurations.projectName", "a filter that matches nothing"),
        Map.entry("terminate_launch.projectName", "the confirmation comes first"),
        Map.entry("open_editor.projectName", "UI navigation is off by default"),
        Map.entry("get_template_screenshot.projectName", "no display here"),
        Map.entry("get_configuration_properties.projectName", "no EDT services here"),
        Map.entry("get_problem_summary.projectName", "no EDT services here"),
        Map.entry("get_project_errors.projectName", "no EDT services here"),
        Map.entry("set_extension_base_project.projectName", "no EDT services here"),
        Map.entry("set_extension_base_project.baseProjectName", "no EDT services here"));

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private McpToolRegistry registry;
    private String savedApplication;

    @Before
    public void setUp()
    {
        // The headless host runs every tool on the calling thread, without a display.
        savedApplication = System.getProperty(APPLICATION);
        System.setProperty(APPLICATION, HostKind.APPLICATION_ID);
        registry = McpToolRegistry.getInstance();
        BuiltInToolRegistrar.registerAll(registry);
    }

    @After
    public void tearDown()
    {
        registry.clear();
        if (savedApplication == null)
        {
            System.clearProperty(APPLICATION);
        }
        else
        {
            System.setProperty(APPLICATION, savedApplication);
        }
    }

    @Test
    public void everyToolAnswersANameNoProjectCanHave() throws Exception
    {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, IMcpTool> call : projectParameters().entrySet())
        {
            String key = call.getKey();
            String answer = answer(call.getValue(), key, ILLEGAL, problems);
            if (answer == null)
            {
                continue;
            }
            // Never sent with a legal name: these tools would go on to create the project.
            if (!OWN_ANSWER.contains(key))
            {
                String unknown = answer(call.getValue(), key, UNKNOWN, problems);
                if (unknown != null && !unknown.replace(UNKNOWN, ILLEGAL).equals(answer.replace(UNKNOWN, ILLEGAL)))
                {
                    problems.add(key + " answers " + answer + " but an unknown project gets " + unknown);
                }
            }
            if (!ANSWERS_SOMETHING_ELSE.containsKey(key) && !(isError(answer) && answer.contains(ILLEGAL)))
            {
                problems.add(key + " does not name the value in a tool error: " + answer);
            }
        }
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    @Test
    public void everyRowNamesARegisteredProjectParameter()
    {
        Map<String, IMcpTool> known = projectParameters();
        Set<String> stale = new TreeSet<>(OWN_ANSWER);
        stale.addAll(ANSWERS_SOMETHING_ELSE.keySet());
        ARGUMENTS.keySet().forEach(key -> stale.add(key.indexOf('.') < 0 ? key + '.' + PROJECT_NAME : key));
        stale.removeAll(known.keySet());
        assertEquals(Set.of(), stale);
    }

    /** @return the tools by {@code tool.parameter}, for each parameter that carries a project name */
    private Map<String, IMcpTool> projectParameters()
    {
        Map<String, IMcpTool> found = new TreeMap<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            JsonObject properties = schema(tool).getAsJsonObject("properties");
            if (properties != null)
            {
                properties.keySet().stream().filter(name -> name.endsWith("rojectName"))
                    .forEach(name -> found.put(tool.getName() + '.' + name, tool));
            }
        }
        return found;
    }

    private String answer(IMcpTool tool, String key, String project, List<String> problems) throws Exception
    {
        Map<String, String> arguments = arguments(tool, key);
        arguments.put(key.substring(key.indexOf('.') + 1), project);
        try
        {
            // A job id is new in every call.
            return String.valueOf(tool.execute(arguments)).replaceAll("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", "id");
        }
        catch (RuntimeException e)
        {
            problems.add(key + " threw " + e + " for '" + project + "'");
            return null;
        }
    }

    private Map<String, String> arguments(IMcpTool tool, String key) throws Exception
    {
        JsonObject schema = schema(tool);
        Map<String, String> arguments = new LinkedHashMap<>();
        if (schema.has("required"))
        {
            schema.getAsJsonArray("required").forEach(name -> arguments.put(name.getAsString(),
                sample(name.getAsString(), schema.getAsJsonObject("properties").getAsJsonObject(name.getAsString()))));
        }
        arguments.putAll(files(key));
        arguments.putAll(ARGUMENTS.getOrDefault(tool.getName(), Map.of()));
        arguments.putAll(ARGUMENTS.getOrDefault(key, Map.of()));
        return arguments;
    }

    /** The paths a tool checks before the project; every one is inside the test's own folder. */
    private Map<String, String> files(String key) throws Exception
    {
        Path root = folder.getRoot().toPath();
        switch (key.substring(0, key.indexOf('.')))
        {
        case "build_external_objects":
            return Map.of("outputDir", root.resolve("out").toString());
        case "create_infobase":
            return Map.of("infobaseFile", root.resolve("infobase").toString());
        case "export_configuration_to_file":
            return Map.of("outputFile", root.resolve("out.cf").toString());
        case "export_configuration_to_xml":
            return Map.of("outputPath", root.resolve("xml").toString());
        case "import_configuration_from_xml":
            Files.writeString(root.resolve("Proc.xml"), "<MetaDataObject/>");
            return Map.of("importPath", root.toString());
        case "import_project_from_file":
            Path file = root.resolve(key.endsWith(BASE_PROJECT_NAME) ? "in.cfe" : "in.cf");
            Files.write(file, new byte[] {1});
            return Map.of("filePath", file.toString());
        default:
            return Map.of();
        }
    }

    private static String sample(String name, JsonObject declared)
    {
        if (declared.has("enum"))
        {
            return declared.getAsJsonArray("enum").get(0).getAsString();
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        switch (declared.has("type") ? declared.get("type").getAsString() : "")
        {
        case "integer":
            return "1";
        case "array":
            return lower.endsWith("fqns") ? "[\"" + CATALOG + "\"]" : "[\"en\"]";
        default:
            return lower.endsWith(FQN) ? CATALOG : "Sample";
        }
    }

    private static JsonObject schema(IMcpTool tool)
    {
        return JsonParser.parseString(tool.getInputSchema()).getAsJsonObject();
    }

    private static boolean isError(String answer)
    {
        // The YAML tools render the same error as YAML.
        return answer.startsWith("{\"success\":false") || answer.startsWith("success: false");
    }

    private static Map.Entry<String, Map<String, String>> row(String key, String... namesAndValues)
    {
        Map<String, String> arguments = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2)
        {
            arguments.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return Map.entry(key, arguments);
    }
}
