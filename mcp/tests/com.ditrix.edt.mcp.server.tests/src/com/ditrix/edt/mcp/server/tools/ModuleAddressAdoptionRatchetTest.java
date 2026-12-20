/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.TestFrames;
import com.ditrix.edt.mcp.server.dispatch.McpProtocolHandler;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.settings.ToolPolicy;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.utils.ModuleAddressSchema;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A tool converted to module addresses ({@code fqn} + {@code moduleType}) takes no file path any more and declares
 * the address through {@link ModuleAddressSchema}, so its text is the same as in every other tool. Each family adds
 * its tools to {@link #CONVERTED} in the change that converts them; the list only grows.
 */
public class ModuleAddressAdoptionRatchetTest
{
    // The converted tools by MCP name, one set per family so that parallel conversions edit different lines.
    private static final Set<String> FAMILY_A_MODULES = Set.of("list_modules", "read_module_source", //$NON-NLS-1$ //$NON-NLS-2$
        "read_method_source", "write_module_source", "get_module_structure"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private static final Set<String> FAMILY_B_PROBLEMS = Set.of("get_project_errors", "get_problem_summary", "get_markers", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "apply_quick_fix"); //$NON-NLS-1$
    private static final Set<String> FAMILY_C_SEARCH = Set.of("search_in_code", "search_in_dcs"); //$NON-NLS-1$ //$NON-NLS-2$
    private static final Set<String> FAMILY_D_REFERENCES = Set.of("get_method_call_hierarchy", "find_references", //$NON-NLS-1$ //$NON-NLS-2$
        "go_to_definition", "get_symbol_info", "get_content_assist", "get_outgoing_structures", "validate_query", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "open_editor"); //$NON-NLS-1$
    private static final Set<String> FAMILY_E_DEBUG = Set.of("set_breakpoint", "remove_breakpoint", "list_breakpoints", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "wait_for_break", "step", "debug_pause", "run_yaxunit_tests"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final Set<String> FAMILY_F_FORMS = Set.of("get_form_screenshot", "get_form_layout_snapshot", //$NON-NLS-1$ //$NON-NLS-2$
        "get_template_screenshot", "validate_form_model"); //$NON-NLS-1$ //$NON-NLS-2$

    static final Set<String> CONVERTED = union(FAMILY_A_MODULES, FAMILY_B_PROBLEMS, FAMILY_C_SEARCH,
        FAMILY_D_REFERENCES, FAMILY_E_DEBUG, FAMILY_F_FORMS);

    /** The path parameters a converted tool may neither declare nor read; {@code module} is a path alias. */
    static final Set<String> PATH_PARAMETERS = Set.of("modulePath", "modulePaths", "fromModulePath", "filePath", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "formPath", "templatePath", "fileMask", "module"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** Answer fields that carry a path; a converted tool answers the address ({@code file} only outside metadata). */
    static final Set<String> PATH_ANSWER_FIELDS = Set.of("modulePath", "modulePaths", "filePath", "formPath", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "templatePath", "resolvedFile"); //$NON-NLS-1$ //$NON-NLS-2$

    /** A quoted literal, or the shared key constant, naming a path parameter. */
    private static final Pattern PATH_READ = Pattern.compile("\"(" + String.join("|", PATH_PARAMETERS) + ")\"" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        + "|McpKeys\\s*\\.\\s*MODULE_PATH\\b"); //$NON-NLS-1$

    private final ToolPolicy savedPolicy = McpToolRegistry.getInstance().policy();

    @After
    public void tearDown()
    {
        McpToolRegistry.getInstance().setPolicy(savedPolicy);
        McpToolRegistry.getInstance().clear();
    }

    /**
     * Every converted tool, called through dispatch with each retired path parameter, is refused with the address
     * advice before it runs; a read-only one would otherwise run unfiltered and only note the ignored key.
     */
    @Test
    public void convertedToolsRefuseEveryRetiredPathBeforeTheyRun()
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        BuiltInToolRegistrar.registerAll(registry);
        List<IMcpTool> catalogue = new ArrayList<>();
        Map<String, AtomicBoolean> ran = new TreeMap<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            if (CONVERTED.contains(tool.getName()))
            {
                AtomicBoolean flag = new AtomicBoolean();
                ran.put(tool.getName(), flag);
                catalogue.add(recording(tool, flag));
            }
            else
            {
                catalogue.add(tool);
            }
        }
        registry.replaceAll(catalogue);
        registry.setPolicy(new ToolPolicy()
        {
            @Override public Set<String> getDisabledTools() { return Set.of(); }
            @Override public boolean storedProgressiveDisclosure() { return false; }
        });
        assertEquals(CONVERTED, ran.keySet());

        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, AtomicBoolean> tool : ran.entrySet())
        {
            for (String retired : new TreeSet<>(RetiredPathArguments.NAMES))
            {
                String response = new McpProtocolHandler().processRequest(TestFrames.request("1", "tools/call", //$NON-NLS-1$ //$NON-NLS-2$
                    "{\"name\":\"" + tool.getKey() + "\",\"arguments\":{\"projectName\":\"P\",\"" + retired //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "\":\"x\"}}")); //$NON-NLS-1$
                JsonObject result = JsonParser.parseString(response).getAsJsonObject().getAsJsonObject("result"); //$NON-NLS-1$
                boolean refused = result != null && result.has("isError") && result.get("isError").getAsBoolean() //$NON-NLS-1$ //$NON-NLS-2$
                    && response.contains("Unknown argument") && response.contains("'" + retired + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    && response.contains(RetiredPathArguments.ADVICE.strip());
                if (tool.getValue().getAndSet(false) || !refused)
                {
                    problems.add(tool.getKey() + " ran or was not refused with '" + retired + "': " + response); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        assertTrue("retired path parameters not refused:\n  " + String.join("\n  ", problems), problems.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The tool with its every interface, whose {@code execute} only records that it ran. */
    private static IMcpTool recording(IMcpTool tool, AtomicBoolean ran)
    {
        Set<Class<?>> interfaces = new LinkedHashSet<>();
        for (Class<?> type = tool.getClass(); type != null; type = type.getSuperclass())
        {
            interfaces.addAll(List.of(type.getInterfaces()));
        }
        return (IMcpTool) Proxy.newProxyInstance(ModuleAddressAdoptionRatchetTest.class.getClassLoader(),
            interfaces.toArray(new Class<?>[0]), (proxy, method, args) -> {
                if ("execute".equals(method.getName())) //$NON-NLS-1$
                {
                    ran.set(true);
                    return "{\"success\":true}"; //$NON-NLS-1$
                }
                try
                {
                    return method.invoke(tool, args);
                }
                catch (InvocationTargetException e)
                {
                    throw e.getCause();
                }
            });
    }

    @Test
    public void convertedToolsTakeNoPathAndDeclareTheSharedAddress() throws Exception
    {
        McpToolRegistry registry = McpToolRegistry.getInstance();
        BuiltInToolRegistrar.registerAll(registry);
        Path sources = sourceRoot();
        List<String> problems = new ArrayList<>();
        Set<String> registered = new TreeSet<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            registered.add(tool.getName());
            if (CONVERTED.contains(tool.getName()))
            {
                Path file = sources.resolve(tool.getClass().getName().replace('.', '/') + ".java"); //$NON-NLS-1$
                problems.addAll(violations(tool.getName(), tool.getInputSchema(),
                    Files.readString(file, StandardCharsets.UTF_8)));
                problems.addAll(answerViolations(tool.getName(), tool.getOutputSchema()));
            }
        }
        for (String name : CONVERTED)
        {
            if (!registered.contains(name))
            {
                problems.add(name + ": listed as converted but no such tool is registered"); //$NON-NLS-1$
            }
        }
        assertTrue("module-address adoption violations:\n  " + String.join("\n  ", problems), problems.isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The checker itself, so an empty list does not pass vacuously. */
    @Test
    public void theCheckerAcceptsTheSharedSchemaAndRefusesPathsAndCopies()
    {
        String shared = ModuleAddressSchema.addModuleList(ModuleAddressSchema.addCopySource(
            ModuleAddressSchema.addModule(JsonSchemaBuilder.object().stringProperty("projectName", "p", true), true)), //$NON-NLS-1$ //$NON-NLS-2$
            false).build();
        assertEquals(List.of(), violations("t", shared, "ModuleAddressArguments.read(params, ctx, need);")); //$NON-NLS-1$ //$NON-NLS-2$

        String withPath = JsonSchemaBuilder.object().stringProperty("modulePath", "p").build(); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("t: declares path parameter 'modulePath'", "t: reads a path parameter: \"modulePath\""), //$NON-NLS-1$ //$NON-NLS-2$
            violations("t", withPath, "JsonUtils.extractStringArgument(params, \"modulePath\")")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("t: reads a path parameter: McpKeys.MODULE_PATH"), //$NON-NLS-1$
            violations("t", shared, "params.get(McpKeys.MODULE_PATH)")); //$NON-NLS-1$ //$NON-NLS-2$

        String ownCopy = JsonSchemaBuilder.object().stringProperty(McpKeys.FQN, ModuleAddressSchema.FQN_DESCRIPTION)
            .enumProperty(McpKeys.MODULE_TYPE, "Kind.", "Module", "FormModule").build(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(List.of("t: 'moduleType' is not the shared definition; declare it with ModuleAddressSchema"), //$NON-NLS-1$
            violations("t", ownCopy, "")); //$NON-NLS-1$ //$NON-NLS-2$

        String kindWithoutOwner = JsonSchemaBuilder.object()
            .stringProperty(McpKeys.FROM_MODULE_TYPE, ModuleAddressSchema.FROM_MODULE_TYPE_DESCRIPTION).build();
        assertEquals(List.of("t: declares 'fromModuleType' without 'fromFqn'"), //$NON-NLS-1$
            violations("t", kindWithoutOwner, "")); //$NON-NLS-1$ //$NON-NLS-2$

        String answer = JsonSchemaBuilder.object().stringProperty("resolvedFile", "x") //$NON-NLS-1$ //$NON-NLS-2$
            .property("rows", "r", Map.of("type", "array", "items", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                ModuleAddressSchema.addAnswerFields(JsonSchemaBuilder.object().stringProperty("modulePath", "m")).buildMap())) //$NON-NLS-1$ //$NON-NLS-2$
            .build();
        assertEquals(List.of("t: answers path field 'modulePath'", "t: answers path field 'resolvedFile'"), //$NON-NLS-1$ //$NON-NLS-2$
            answerViolations("t", answer)); //$NON-NLS-1$
        assertEquals(List.of(), answerViolations("t", JsonSchemaBuilder.object() //$NON-NLS-1$
            .property("rows", "r", Map.of("type", "array", "items", ModuleAddressSchema.answerItemSchema())).build())); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertEquals(List.of(), answerViolations("t", null)); //$NON-NLS-1$

        // YAXUnit's modules are test module names, not the address list.
        assertEquals(List.of(), violations("t", //$NON-NLS-1$
            JsonSchemaBuilder.object().stringArrayProperty(McpKeys.MODULES, "Test modules.").build(), "")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("t: 'modules' is not the shared definition; declare it with ModuleAddressSchema"), //$NON-NLS-1$
            violations("t", JsonSchemaBuilder.object().objectArrayProperty(McpKeys.MODULES, "M.").build(), "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        // A form or template tool takes the object's fqn alone; any description is its own.
        assertEquals(List.of(), violations("t", //$NON-NLS-1$
            JsonSchemaBuilder.object().stringProperty(McpKeys.FQN, "Form FQN.").build(), "")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Every property name anywhere in the output schema that is a path field. */
    static List<String> answerViolations(String tool, String outputSchema)
    {
        Set<String> found = new TreeSet<>();
        if (outputSchema != null)
        {
            collectPathFields(JsonParser.parseString(outputSchema), found);
        }
        List<String> problems = new ArrayList<>();
        for (String name : found)
        {
            problems.add(tool + ": answers path field '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return problems;
    }

    private static void collectPathFields(JsonElement element, Set<String> found)
    {
        if (element.isJsonArray())
        {
            element.getAsJsonArray().forEach(item -> collectPathFields(item, found));
            return;
        }
        if (!element.isJsonObject())
        {
            return;
        }
        JsonObject object = element.getAsJsonObject();
        JsonElement properties = object.get("properties"); //$NON-NLS-1$
        if (properties != null && properties.isJsonObject())
        {
            for (String name : properties.getAsJsonObject().keySet())
            {
                if (PATH_ANSWER_FIELDS.contains(name))
                {
                    found.add(name);
                }
            }
        }
        object.entrySet().forEach(entry -> collectPathFields(entry.getValue(), found));
    }

    static List<String> violations(String tool, String inputSchema, String source)
    {
        List<String> problems = new ArrayList<>();
        JsonObject declared = properties(inputSchema);
        for (String name : new TreeSet<>(declared.keySet()))
        {
            if (PATH_PARAMETERS.contains(name))
            {
                problems.add(tool + ": declares path parameter '" + name + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        Matcher read = PATH_READ.matcher(source);
        while (read.find())
        {
            problems.add(tool + ": reads a path parameter: " + read.group()); //$NON-NLS-1$
        }
        JsonObject shared = properties(ModuleAddressSchema.addModuleList(
            ModuleAddressSchema.addCopySource(ModuleAddressSchema.addModule(JsonSchemaBuilder.object(), false)), false)
            .build());
        Map<String, String> pairs = Map.of(McpKeys.MODULE_TYPE, McpKeys.FQN, McpKeys.FROM_MODULE_TYPE, McpKeys.FROM_FQN);
        for (String name : new TreeSet<>(shared.keySet()))
        {
            if (!declared.has(name) || isNameList(declared.get(name)))
            {
                continue;
            }
            String owner = pairs.get(name);
            if (owner != null && !declared.has(owner))
            {
                problems.add(tool + ": declares '" + name + "' without '" + owner + "'"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            boolean pairedFqn = (McpKeys.FQN.equals(name) && declared.has(McpKeys.MODULE_TYPE))
                || McpKeys.FROM_FQN.equals(name);
            boolean mustMatch = !McpKeys.FQN.equals(name) || pairedFqn;
            if (mustMatch && !shared.get(name).equals(declared.get(name)))
            {
                problems.add(tool + ": '" + name + "' is not the shared definition; declare it with ModuleAddressSchema"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return problems;
    }

    /** A list of plain names, such as run_yaxunit_tests' test modules, is another vocabulary than the address list. */
    private static boolean isNameList(JsonElement property)
    {
        JsonElement items = property.isJsonObject() ? property.getAsJsonObject().get("items") : null; //$NON-NLS-1$
        JsonElement type = items != null && items.isJsonObject() ? items.getAsJsonObject().get("type") : null; //$NON-NLS-1$
        return type != null && "string".equals(type.getAsString()); //$NON-NLS-1$
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... families)
    {
        Set<String> all = new TreeSet<>();
        for (Set<String> family : families)
        {
            all.addAll(family);
        }
        return Set.copyOf(all);
    }

    private static JsonObject properties(String schema)
    {
        JsonElement properties = JsonParser.parseString(schema).getAsJsonObject().get("properties"); //$NON-NLS-1$
        return properties != null && properties.isJsonObject() ? properties.getAsJsonObject() : new JsonObject();
    }

    private static Path sourceRoot()
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath(); //$NON-NLS-1$
        while (root != null && !Files.isRegularFile(root.resolve("CLAUDE.md"))) //$NON-NLS-1$
        {
            root = root.getParent();
        }
        assertNotNull("Cannot locate source tree", root); //$NON-NLS-1$
        return root.resolve("mcp/bundles/com.ditrix.edt.mcp.server/src"); //$NON-NLS-1$
    }
}
