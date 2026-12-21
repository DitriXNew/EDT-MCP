/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool;
import com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.CreateMetadataTool;
import com.ditrix.edt.mcp.server.tools.dcs.DcsTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteInfobaseTool;
import com.ditrix.edt.mcp.server.tools.impl.ModifyMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.DeleteMetadataTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportConfigurationToFileTool;
import com.ditrix.edt.mcp.server.tools.impl.ExportConfigurationToXmlTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMarkersTool;
import com.ditrix.edt.mcp.server.tools.impl.GetMethodCallHierarchyTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProblemSummaryTool;
import com.ditrix.edt.mcp.server.tools.impl.GetProjectErrorsTool;
import com.ditrix.edt.mcp.server.tools.launch.LaunchTool;
import com.ditrix.edt.mcp.server.tools.impl.RenameMetadataObjectTool;
import com.ditrix.edt.mcp.server.tools.impl.ResyncToDiskTool;
import com.ditrix.edt.mcp.server.tools.impl.SearchInCodeTool;
import com.ditrix.edt.mcp.server.tools.impl.SearchInDcsTool;
import com.ditrix.edt.mcp.server.tools.registry.BuiltInToolRegistrar;
import com.ditrix.edt.mcp.server.tools.base.OperationJob;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

/**
 * Enforces CLAUDE.md rule #6 (schema/execute parameter parity) automatically — the
 * direction {@code ToolContractConsistencyTest} explicitly leaves "not asserted":
 * every parameter key that {@code execute()} pulls out of {@code params} MUST be a
 * declared {@code inputSchema} property, and every declared property must actually be
 * read. A renamed/typo'd key (schema {@code fqn} vs code {@code objectFqn}) or an
 * orphaned schema property then fails the build instead of slipping through review.
 * A retired key may be checked solely to reject the request with migration advice;
 * the named exception below is covered by a behavior test.
 * <p>
 * Mechanism: a source scan of each registered tool under {@code tools} and its parameter readers for the
 * project's parameter-accessor idioms ({@code JsonUtils.extract*Argument} /
 * {@code requireArgument(s)} / direct {@code params.get(...)}), cross-checked against
 * the property names parsed from the live {@code getInputSchema()}.
 * <p>
 * Convention assumption: params are read with a key that is either a STRING LITERAL
 * or a {@code String} CONSTANT — a shared {@code McpKeys.*} key or a tool-local
 * {@code static final String}. Constant keys are resolved back to their literal value
 * (from {@code McpKeys.java} plus the tool's own source) before scanning, so the
 * parity guarantee stays strict. Other non-literal idioms ({@code getOrDefault},
 * key-iteration, a {@code readParam(...)} helper) are still unmodelled: the
 * {@code declared -> read} direction will flag such a read as "unread" — that is a
 * signal to make the read explicit or model the new idiom here, NOT to loosen the test.
 */
public class SchemaExecuteParamParityTest
{
    /**
     * Single-key accessors: extract*Argument(params, "key" ...) and requireArgument(params, "key" ...).
     * {@code extractSelectorArgument} is {@code ApplyQuickFixTool}'s local wrapper around
     * {@code JsonUtils.extractIntArgument} that additionally rejects an explicitly-supplied
     * out-of-range 1-based selector (index/variant/line) instead of silently defaulting it - modeled
     * here (per this class's own doc comment) rather than left "unmodelled".
     */
    private static final Pattern SINGLE_KEY = Pattern.compile(
        "(?:extractStringArgument|extractArrayArgument|extractObjectArray|extractBooleanArgument|extractLongArgument|" //$NON-NLS-1$
            + "extractIntArgument|extractStrictInt|extractDoubleArgument|extractSelectorArgument|requireArgument)\\s*\\(\\s*params\\s*,\\s*\"([a-zA-Z][a-zA-Z0-9]*)\""); //$NON-NLS-1$

    /** Varargs: requireArguments(params, "a", "b", ...). Captures the whole quoted-list tail. */
    private static final Pattern MULTI_KEY = Pattern.compile(
        "requireArguments\\s*\\(\\s*params\\s*,\\s*((?:\"[a-zA-Z][a-zA-Z0-9]*\"\\s*,?\\s*)+)\\)"); //$NON-NLS-1$

    /** Direct map access: params.get("key") / params.containsKey("key"). */
    private static final Pattern DIRECT_KEY = Pattern.compile(
        "params\\s*\\.\\s*(?:get|containsKey)\\s*\\(\\s*\"([a-zA-Z][a-zA-Z0-9]*)\""); //$NON-NLS-1$

    private static final Pattern QUOTED = Pattern.compile("\"([a-zA-Z][a-zA-Z0-9]*)\""); //$NON-NLS-1$

    /** The shared module-address reader: each entry point reads a fixed pair of keys from {@code params}. */
    private static final Pattern MODULE_ADDRESS_READER = Pattern.compile(
        "ModuleAddressArguments\\s*\\.\\s*(read|readCopySource|readList)\\s*\\(\\s*params\\b"); //$NON-NLS-1$

    private static final Map<String, List<String>> MODULE_ADDRESS_KEYS = Map.of(
        "read", List.of("fqn", "moduleType"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "readCopySource", List.of("fromFqn", "fromModuleType"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "readList", List.of("modules")); //$NON-NLS-1$ //$NON-NLS-2$

    /** The setup tools' shared reader of {@code waitSeconds}. */
    private static final Pattern SETUP_WAIT_READER = Pattern.compile(
        "OperationJob\\s*\\.\\s*readWaitSeconds\\s*\\(\\s*params\\s*\\)"); //$NON-NLS-1$

    /** A {@code [modifier] static final String NAME = "value"} constant definition. */
    private static final Pattern STRING_CONSTANT = Pattern.compile(
        "static\\s+final\\s+String\\s+(\\w+)\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*+)\""); //$NON-NLS-1$

    /** A bare constant or a constant qualified by its declaring class, e.g. HierarchyRequest.KEY_DEPTH. */
    private static final Pattern CONSTANT_REFERENCE = Pattern.compile(
        "\\b(?:[A-Z]\\w*\\s*\\.\\s*)?([A-Za-z_]\\w*)\\b");

    @Test
    public void readsQualifiedKeysFromTheToolsOwnParameterReaders()
    {
        String source = "params.get(Request.KEY_MODE); params.containsKey(Options.PARAM_OFFSET); "
            + "JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME); params.get(KEY_LEVEL);";
        org.junit.Assert.assertEquals(Set.of("mode", "offset", "projectName", "level"),
            readKeys(source, Map.of("KEY_MODE", "mode", "PARAM_OFFSET", "offset",
                "PROJECT_NAME", "projectName", "KEY_LEVEL", "level")));
    }

    @Test
    public void strictIntegerAccessorCountsAsAParameterRead()
    {
        Matcher match = SINGLE_KEY.matcher("JsonNumbers.extractStrictInt(params, \"depth\", 1, 1, 10)");
        org.junit.Assert.assertTrue(match.find());
        org.junit.Assert.assertEquals("depth", match.group(1));
    }

    @Test
    public void theModuleAddressReaderReadsItsKeys()
    {
        String source = "ModuleAddressArguments.read(params, ctx, Need.EXISTING_FILE); " //$NON-NLS-1$
            + "ModuleAddressArguments.readCopySource(params, source); ModuleAddressArguments.readList(params, ctx, n);"; //$NON-NLS-1$
        org.junit.Assert.assertEquals(Set.of("fqn", "moduleType", "fromFqn", "fromModuleType", "modules"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            readKeys(source, Map.of()));
    }

    @Test
    public void theSetupWaitReaderReadsItsKey()
    {
        org.junit.Assert.assertEquals(Set.of("waitSeconds"), //$NON-NLS-1$
            readKeys("Integer waitSeconds = OperationJob.readWaitSeconds(params);", Map.of())); //$NON-NLS-1$
    }

    @After
    public void tearDown()
    {
        McpToolRegistry.getInstance().clear();
    }

    @Test
    public void everyKeyReadInExecuteIsDeclaredInTheSchema()
    {
        File implDir = locateToolsImplSourceDir();
        String sharedKeys = readSharedKeysSource(implDir);
        McpToolRegistry registry = McpToolRegistry.getInstance();
        BuiltInToolRegistrar.registerAll(registry);

        List<String> problems = new ArrayList<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            Class<?> cls = tool.getClass();
            if (!cls.getPackageName().startsWith(IMcpTool.class.getPackageName() + ".")) //$NON-NLS-1$
            {
                continue;
            }
            String source = readSource(implDir, cls);
            Set<String> declared = declaredProperties(tool);
            Set<String> read = readKeys(source, parseStringConstants(sharedKeys + "\n" + source)); //$NON-NLS-1$
            // A retired key is read only to refuse it with the tool's own advice, or while a setting withdraws it
            // from the schema (UnknownArguments.RETIRED). ModifyMetadataToolTest.
            // testRemovedTemplatePayloadRefusedBeforeAnyOtherMutation verifies the template refusal.
            read.removeIf(key -> UnknownArguments.RETIRED.contains(tool.getName() + "." + key)); //$NON-NLS-1$
            for (String key : read)
            {
                if (!declared.contains(key))
                {
                    problems.add(cls.getSimpleName() + ": execute() reads param '" + key //$NON-NLS-1$
                        + "' that is NOT a declared inputSchema property (rule #6)"); //$NON-NLS-1$
                }
            }
        }
        assertTrue("schema/execute parity (read-but-undeclared) violations:\n  " //$NON-NLS-1$
            + String.join("\n  ", problems), problems.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void everyDeclaredPropertyIsReadInExecute()
    {
        File implDir = locateToolsImplSourceDir();
        String sharedKeys = readSharedKeysSource(implDir);
        McpToolRegistry registry = McpToolRegistry.getInstance();
        BuiltInToolRegistrar.registerAll(registry);

        List<String> problems = new ArrayList<>();
        for (IMcpTool tool : registry.getAllTools())
        {
            Class<?> cls = tool.getClass();
            if (!cls.getPackageName().startsWith(IMcpTool.class.getPackageName() + ".")) //$NON-NLS-1$
            {
                continue;
            }
            String source = readSource(implDir, cls);
            Set<String> declared = declaredProperties(tool);
            Set<String> read = readKeys(source, parseStringConstants(sharedKeys + "\n" + source)); //$NON-NLS-1$
            for (String prop : declared)
            {
                // An orphaned/typo'd schema property: declared but the code never reads
                // it by that name (a renamed key, or a dead property).
                if (!read.contains(prop))
                {
                    problems.add(cls.getSimpleName() + ": inputSchema declares '" + prop //$NON-NLS-1$
                        + "' but execute() never reads it by that name (orphan / typo - rule #6)"); //$NON-NLS-1$
                }
            }
        }
        assertTrue("schema/execute parity (declared-but-unread) violations:\n  " //$NON-NLS-1$
            + String.join("\n  ", problems), problems.isEmpty()); //$NON-NLS-1$
    }

    // === helpers ===

    private static Set<String> declaredProperties(IMcpTool tool)
    {
        Set<String> names = new HashSet<>();
        try
        {
            JsonElement parsed = JsonParser.parseString(tool.getInputSchema());
            if (parsed.isJsonObject())
            {
                JsonElement props = parsed.getAsJsonObject().get("properties"); //$NON-NLS-1$
                if (props != null && props.isJsonObject())
                {
                    names.addAll(props.getAsJsonObject().keySet());
                }
            }
        }
        catch (RuntimeException e)
        {
            // schema well-formedness is asserted by ToolContractConsistencyTest
        }
        return names;
    }

    private static Set<String> readKeys(String rawSource, Map<String, String> constants)
    {
        // Strip line comments first: accessor calls are routinely split as
        // `extractBooleanArgument(params, //$NON-NLS-1$\n "key", default)`, so the
        // trailing //$NON-NLS-N$ marker sits between `params,` and the key and would
        // otherwise hide the read. Param keys never contain "//", so removing
        // //...EOL cannot drop or invent a key (it may truncate an unrelated string
        // literal, which is irrelevant to key extraction).
        String source = rawSource.replaceAll("//[^\\n]*", ""); //$NON-NLS-1$
        // Model the constant-key idiom: a param read through a String constant
        // (a shared McpKeys.* key or a tool-local KEY_*) is rewritten to the
        // constant's literal value so the literal-key patterns below see it.
        source = CONSTANT_REFERENCE.matcher(source).replaceAll(match -> {
            String value = constants.get(match.group(1));
            return Matcher.quoteReplacement(value == null ? match.group() : "\"" + value + "\"");
        });
        Set<String> keys = new LinkedHashSet<>();
        Matcher m = SINGLE_KEY.matcher(source);
        while (m.find())
        {
            keys.add(m.group(1));
        }
        m = DIRECT_KEY.matcher(source);
        while (m.find())
        {
            keys.add(m.group(1));
        }
        m = MODULE_ADDRESS_READER.matcher(source);
        while (m.find())
        {
            keys.addAll(MODULE_ADDRESS_KEYS.get(m.group(1)));
        }
        if (SETUP_WAIT_READER.matcher(source).find())
        {
            keys.add(OperationJob.KEY_WAIT_SECONDS);
        }
        m = MULTI_KEY.matcher(source);
        while (m.find())
        {
            Matcher q = QUOTED.matcher(m.group(1));
            while (q.find())
            {
                keys.add(q.group(1));
            }
        }
        return keys;
    }

    /** Parses every {@code static final String NAME = "value"} definition out of the given source. */
    private static Map<String, String> parseStringConstants(String source)
    {
        Map<String, String> consts = new HashMap<>();
        Matcher m = STRING_CONSTANT.matcher(source);
        while (m.find())
        {
            consts.put(m.group(1), m.group(2));
        }
        return consts;
    }

    /**
     * Reads the shared {@code protocol/McpKeys.java} source (sibling of {@code tools/impl})
     * so canonical {@code McpKeys.*} param keys resolve to their literal values. Returns ""
     * if absent (then only tool-local constants resolve).
     */
    private static String readSharedKeysSource(File implDir)
    {
        File serverDir = implDir.getParentFile().getParentFile(); // .../server/tools/impl -> .../server
        File f = new File(serverDir, "protocol/McpKeys.java"); //$NON-NLS-1$
        if (!f.isFile())
        {
            return ""; //$NON-NLS-1$
        }
        try
        {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        }
        catch (Exception e)
        {
            return ""; //$NON-NLS-1$
        }
    }

    // Include only the delegates that read the tool's arguments or define keys used by those reads.
    // Scanning the whole package could attribute other tools' keys to this tool.
    private static final Map<Class<?>, List<String>> PARAMETER_READERS = Map.ofEntries(
        Map.entry(CompareConfigurationsTool.class, List.of("compare/ComparisonArguments")),
        Map.entry(MergeRulesTool.class, List.of("compare/MergeRulesArguments")),
        Map.entry(CreateInfobaseTool.class, List.of("infobase/InfobaseCreation")),
        Map.entry(CreateMetadataTool.class, List.of("metadata/write/CreationRequest",
            "metadata/write/CreationTarget",
            "metadata/write/CreationOptions",
            "metadata/write/CommonModuleOptions",
            "metadata/write/CreateOwnedForm",
            "metadata/write/CreationLifecycle")),
        Map.entry(DcsTool.class, List.of("dcs/DcsCommands", "dcs/DcsActionShape")),
        Map.entry(DeleteInfobaseTool.class, List.of("infobase/InfobaseDeletion")),
        Map.entry(DeleteMetadataTool.class, List.of("metadata/write/DeleteRequest",
            "metadata/write/DeleteMetadataPolicy",
            "metadata/write/DeleteMetadataDeadline",
            "metadata/write/FormBatchDelete",
            "metadata/write/DeleteRegistration",
            "metadata/write/DeleteExportReport")),
        Map.entry(ExportConfigurationToFileTool.class, List.of("fileexport/FileExport")),
        Map.entry(ExportConfigurationToXmlTool.class, List.of("exportxml/XmlExport")),
        Map.entry(GetMethodCallHierarchyTool.class, List.of("hierarchy/CallHierarchyService", "hierarchy/HierarchyRequest")),
        Map.entry(GetMarkersTool.class, List.of("problems/ProblemFields")),
        Map.entry(GetProblemSummaryTool.class, List.of("problems/ProblemModules")),
        Map.entry(GetProjectErrorsTool.class, List.of("problems/ProblemFields", "problems/ProblemModules")),
        Map.entry(LaunchTool.class, List.of("launch/LaunchRequest")),
        Map.entry(ModifyMetadataTool.class, List.of("metadata/write/ModificationRequest")),
        Map.entry(RenameMetadataObjectTool.class, List.of("rename/RenameOperation", "rename/RenameOptions")),
        Map.entry(SearchInCodeTool.class, List.of("search/SearchScopeArguments", "problems/ProblemFields")),
        Map.entry(SearchInDcsTool.class, List.of("search/SearchScopeArguments", "problems/ProblemFields")),
        Map.entry(ResyncToDiskTool.class, List.of("resync/ResyncFields",
            "resync/ResyncGuards",
            "resync/ResyncRefresh",
            "resync/ResyncRevalidation")));

    private static String readSource(File implDir, Class<?> cls)
    {
        File toolsDir = implDir.getParentFile();
        String tool = sourcePath(cls);
        StringBuilder source = new StringBuilder();
        appendReader(source, toolsDir, tool);
        Class<?> base = cls.getSuperclass();
        if (base.getPackageName().equals("com.ditrix.edt.mcp.server.tools.metadata.write")) //$NON-NLS-1$
        {
            appendReader(source, toolsDir, sourcePath(base));
        }
        for (String reader : PARAMETER_READERS.getOrDefault(cls, List.of()))
        {
            appendReader(source, toolsDir, reader);
        }
        return source.toString();
    }

    private static String sourcePath(Class<?> cls)
    {
        return cls.getName().substring(IMcpTool.class.getPackageName().length() + 1).replace('.', '/');
    }

    private static void appendReader(StringBuilder source, File toolsDir, String reader)
    {
        File file = new File(toolsDir, reader + ".java"); //$NON-NLS-1$
        try
        {
            source.append('\n').append(Files.readString(file.toPath(), StandardCharsets.UTF_8));
        }
        catch (java.io.IOException e)
        {
            throw new AssertionError("failed reading parameter source " + file, e);
        }
    }

    /**
     * Locate {@code .../com.ditrix.edt.mcp.server/src/.../tools/impl} by walking up from
     * the working directory (Tycho surefire runs inside the repo checkout). Fails loudly
     * rather than silently passing if the source tree cannot be found.
     */
    private static File locateToolsImplSourceDir()
    {
        String rel = "bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/tools/impl"; //$NON-NLS-1$
        File dir = new File(System.getProperty("user.dir")); //$NON-NLS-1$
        for (int i = 0; i < 12 && dir != null; i++)
        {
            File direct = new File(dir, rel);
            if (direct.isDirectory())
            {
                return direct;
            }
            File underMcp = new File(dir, "mcp/" + rel); //$NON-NLS-1$
            if (underMcp.isDirectory())
            {
                return underMcp;
            }
            dir = dir.getParentFile();
        }
        fail("could not locate the tools/impl source dir by walking up from user.dir=" //$NON-NLS-1$
            + System.getProperty("user.dir") //$NON-NLS-1$
            + " (looked for '" + rel + "'). Adjust the locator for this build layout."); //$NON-NLS-1$ //$NON-NLS-2$
        return null; // unreachable
    }
}
