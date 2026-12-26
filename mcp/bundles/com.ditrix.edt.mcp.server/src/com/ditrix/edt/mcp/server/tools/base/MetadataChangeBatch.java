// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolArgumentValidator;
import com.ditrix.edt.mcp.server.protocol.ToolCallArguments;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.UnknownArguments;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.MetadataAddressKinds;
import com.ditrix.edt.mcp.server.utils.MetadataDeleteBatch;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The parsed and statically checked request of {@code apply_metadata_changes} (#582). A step is
 * {@code {action, ...the arguments of that action's own tool}}; it is checked against the REAL schema and
 * {@code validateRequest} of the delegated tool, so an unknown field, a wrong type or a bad value is refused by the
 * same rules as a direct call, and a parameter added to that tool later works here without a change. Every error of
 * every step is collected: one answer names them all.
 */
public final class MetadataChangeBatch
{
    private static final String OPERATION_PREFIX = "operations["; //$NON-NLS-1$

    /** The most steps one batch may hold. */
    public static final int MAX_STEPS = 50;

    /** Error reason: a key the schema of the step's tool does not declare. */
    public static final String UNKNOWN_FIELD = "unknownField"; //$NON-NLS-1$

    /** Error reason: a value the schema or the tool's own request check refuses. */
    public static final String INVALID_ARGUMENT = "invalidArgument"; //$NON-NLS-1$

    /** Error reason: a key that belongs to the whole batch. */
    public static final String FORBIDDEN_STEP_KEY = "forbiddenStepKey"; //$NON-NLS-1$

    /** Error reason: an action this tool does not run. */
    public static final String UNSUPPORTED_STEP = "unsupportedStep"; //$NON-NLS-1$

    /** Error reason: the step's tool is switched off or not available on this host. */
    public static final String TOOL_DISABLED = "toolDisabled"; //$NON-NLS-1$

    static final String KEY_ACTION = "action"; //$NON-NLS-1$
    static final String ACTION_CREATE = "create"; //$NON-NLS-1$
    static final String ACTION_MODIFY = "modify"; //$NON-NLS-1$
    static final String ACTION_DELETE = "delete"; //$NON-NLS-1$

    /** The delegated tool of each action. */
    static final Map<String, String> TOOL_BY_ACTION = Map.of(
        ACTION_CREATE, "create_metadata", //$NON-NLS-1$
        ACTION_MODIFY, "modify_metadata", //$NON-NLS-1$
        ACTION_DELETE, "delete_metadata"); //$NON-NLS-1$

    /** The keys that belong to the batch, not to a step. */
    static final Set<String> BATCH_KEYS = Set.of(McpKeys.PROJECT_NAME, "confirm", "expectedHash", //$NON-NLS-1$ //$NON-NLS-2$
        "waitForReadySeconds", "waitSeconds"); //$NON-NLS-1$ //$NON-NLS-2$

    /** One step of the batch. */
    public record Step(int index, String action, String toolName, JsonObject sent, Map<String, String> arguments,
        List<String> targets)
    {
        /** The target shown for the step: its first one, or {@code null}. */
        public String fqn()
        {
            return targets.isEmpty() ? null : targets.get(0);
        }
    }

    private final String projectName;
    private final List<Step> steps;
    private final List<Map<String, Object>> errors;
    private final JsonArray operations;

    private MetadataChangeBatch(String projectName, List<Step> steps, List<Map<String, Object>> errors,
        JsonArray operations)
    {
        this.projectName = projectName;
        this.steps = steps;
        this.errors = errors;
        this.operations = operations;
    }

    /**
     * Parses and statically checks the operations.
     *
     * @param projectName the batch's project
     * @param operationsJson the {@code operations} argument
     * @param lookup the tool registry lookup
     * @param enabled whether a tool is switched on and available on this host
     * @return the batch; {@link #errors()} is empty when it may run
     */
    public static MetadataChangeBatch parse(String projectName, String operationsJson,
        Function<String, IMcpTool> lookup, Predicate<String> enabled)
    {
        List<Step> steps = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        JsonArray array = null;
        try
        {
            JsonElement element = JsonParser.parseString(operationsJson == null ? "" : operationsJson); //$NON-NLS-1$
            array = element.isJsonArray() ? element.getAsJsonArray() : null;
        }
        catch (RuntimeException e)
        {
            array = null;
        }
        if (array == null || array.isEmpty() || array.size() > MAX_STEPS)
        {
            errors.add(error(-1, INVALID_ARGUMENT, "operations must be a JSON array of 1 to " + MAX_STEPS //$NON-NLS-1$
                + " steps, each {action, ...that tool's own arguments}.")); //$NON-NLS-1$
            return new MetadataChangeBatch(projectName, steps, errors, null);
        }
        for (int i = 0; i < array.size(); i++)
        {
            Step step = parseStep(i, array.get(i), projectName, lookup, enabled, errors);
            if (step != null)
            {
                steps.add(step);
            }
        }
        return new MetadataChangeBatch(projectName, steps, errors, array);
    }

    private static Step parseStep(int index, JsonElement element, String projectName,
        Function<String, IMcpTool> lookup, Predicate<String> enabled, List<Map<String, Object>> errors)
    {
        int before = errors.size();
        if (!element.isJsonObject())
        {
            errors.add(error(index, INVALID_ARGUMENT, OPERATION_PREFIX + index + "] must be an object {action, ...}.")); //$NON-NLS-1$
            return null;
        }
        JsonObject sent = element.getAsJsonObject();
        String action = sent.has(KEY_ACTION) && sent.get(KEY_ACTION).isJsonPrimitive()
            ? sent.get(KEY_ACTION).getAsString() : null;
        String toolName = action == null ? null : TOOL_BY_ACTION.get(action);
        if (toolName == null)
        {
            errors.add(error(index, UNSUPPORTED_STEP, OPERATION_PREFIX + index + "].action '" + action //$NON-NLS-1$
                + "' is not supported: use create, modify or delete. " + ("rename".equals(action) //$NON-NLS-1$ //$NON-NLS-2$
                    ? "Rename is not part of a batch: call rename_metadata_object separately, then send the rest " //$NON-NLS-1$
                        + "as a new batch." : McpConstants.NOTHING_RAN))); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
        JsonObject arguments = stepArguments(index, sent, errors);
        IMcpTool tool = lookup.apply(toolName);
        if (!(tool instanceof AbstractMetadataWriteTool writer) || !enabled.test(toolName))
        {
            errors.add(error(index, TOOL_DISABLED, OPERATION_PREFIX + index + "] needs " + toolName //$NON-NLS-1$
                + ", which is switched off or not available in this EDT. " + McpConstants.NOTHING_RAN)); //$NON-NLS-1$
            return null;
        }
        Map<String, String> params = checkArguments(index, toolName, writer, arguments, projectName, errors);
        List<String> targets = targets(action, arguments);
        for (String target : targets)
        {
            String refused = MetadataAddressKinds.refusal(target);
            if (refused != null)
            {
                errors.add(error(index, INVALID_ARGUMENT, prefix(index, toolName) + refused));
            }
        }
        if (errors.size() > before)
        {
            return null;
        }
        return new Step(index, action, toolName, sent, params, targets);
    }

    /** The step's tool arguments: every key but {@code action}; a batch-level key is refused, not passed on. */
    private static JsonObject stepArguments(int index, JsonObject sent, List<Map<String, Object>> errors)
    {
        JsonObject arguments = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : sent.entrySet())
        {
            if (KEY_ACTION.equals(entry.getKey()))
            {
                continue;
            }
            if (BATCH_KEYS.contains(entry.getKey()))
            {
                errors.add(error(index, FORBIDDEN_STEP_KEY, OPERATION_PREFIX + index + "] carries '" + entry.getKey() //$NON-NLS-1$
                    + "', which belongs to the whole batch: pass it once at the top level of " //$NON-NLS-1$
                    + "apply_metadata_changes, not in a step.")); //$NON-NLS-1$
            }
            else
            {
                arguments.add(entry.getKey(), entry.getValue());
            }
        }
        return arguments;
    }

    /** Checks the arguments against the tool's schema and its own request check; returns them as parameters. */
    private static Map<String, String> checkArguments(int index, String toolName, AbstractMetadataWriteTool writer,
        JsonObject arguments, String projectName, List<Map<String, Object>> errors)
    {
        Map<String, Object> raw = ToolCallArguments.toArgumentMap(arguments);
        String invalid = ToolArgumentValidator.validate(toolName, writer.getInputSchema(), raw);
        if (invalid != null)
        {
            errors.add(error(index, INVALID_ARGUMENT, prefix(index, toolName) + invalid));
        }
        List<String> unknown = UnknownArguments.find(toolName, writer.getInputSchema(), raw);
        if (!unknown.isEmpty())
        {
            errors.add(error(index, UNKNOWN_FIELD,
                prefix(index, toolName) + UnknownArguments.refusal(toolName, writer.getInputSchema(), unknown)));
        }
        Map<String, String> params = ToolCallArguments.toParams(arguments);
        if (invalid == null && unknown.isEmpty())
        {
            Map<String, String> withProject = new LinkedHashMap<>(params);
            withProject.put(McpKeys.PROJECT_NAME, projectName);
            String refused = writer.validateRequest(withProject);
            if (refused != null)
            {
                errors.add(error(index, INVALID_ARGUMENT, prefix(index, toolName) + messageOf(refused)));
            }
        }
        return params;
    }

    private static String prefix(int index, String toolName)
    {
        return OPERATION_PREFIX + index + "] (" + toolName + "): "; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The text of a tool's JSON refusal, or the text itself. */
    static String messageOf(String refusal)
    {
        try
        {
            JsonObject json = JsonParser.parseString(refusal).getAsJsonObject();
            JsonElement text = json.get(ToolResult.KEY_ERROR);
            return text != null && text.isJsonPrimitive() ? text.getAsString() : refusal;
        }
        catch (RuntimeException e)
        {
            return refusal;
        }
    }

    /** The FQNs a step addresses: its {@code fqn}, or for a delete batch the {@code fqn} of each operation. */
    private static List<String> targets(String action, JsonObject arguments)
    {
        List<String> targets = new ArrayList<>();
        if (arguments.has("fqn") && arguments.get("fqn").isJsonPrimitive()) //$NON-NLS-1$ //$NON-NLS-2$
        {
            targets.add(arguments.get("fqn").getAsString()); //$NON-NLS-1$
        }
        JsonArray deletes = ACTION_DELETE.equals(action) ? deleteOperations(arguments.get("operations")) : null; //$NON-NLS-1$
        if (deletes != null)
        {
            for (JsonElement item : deletes)
            {
                if (item.isJsonObject() && item.getAsJsonObject().has("fqn") //$NON-NLS-1$
                    && item.getAsJsonObject().get("fqn").isJsonPrimitive()) //$NON-NLS-1$
                {
                    targets.add(item.getAsJsonObject().get("fqn").getAsString()); //$NON-NLS-1$
                }
            }
        }
        return targets;
    }

    /**
     * The delete step's nested operation list, whether sent as an array or as the JSON-encoded string the delegated
     * {@code delete_metadata} also accepts, so the consent and the virtual state name the same targets it deletes.
     */
    private static JsonArray deleteOperations(JsonElement operations)
    {
        if (operations == null)
        {
            return null;
        }
        if (operations.isJsonArray())
        {
            return operations.getAsJsonArray();
        }
        if (operations.isJsonPrimitive() && operations.getAsJsonPrimitive().isString())
        {
            try
            {
                JsonElement parsed = JsonParser.parseString(operations.getAsString());
                return parsed.isJsonArray() ? parsed.getAsJsonArray() : null;
            }
            catch (RuntimeException e)
            {
                return null;
            }
        }
        return null;
    }

    static Map<String, Object> error(int operationIndex, String reason, String message)
    {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("operationIndex", operationIndex); //$NON-NLS-1$
        error.put("reason", reason); //$NON-NLS-1$
        error.put("error", message); //$NON-NLS-1$
        return error;
    }

    /** The project every step runs in. */
    public String projectName()
    {
        return projectName;
    }

    /** The steps, in order; empty when parsing failed. */
    public List<Step> steps()
    {
        return steps;
    }

    /**
     * The operation as it was sent, at its original position: an invalid operation has no {@link Step}, so a report
     * about it reads its identifying fields from here.
     *
     * @param index the operation index
     * @return the operation object, or {@code null} when there is none or it is not an object
     */
    public JsonObject rawOperation(int index)
    {
        return operations != null && index >= 0 && index < operations.size() && operations.get(index).isJsonObject()
            ? operations.get(index).getAsJsonObject() : null;
    }

    /** Every error found, all steps at once; empty when the batch may run. */
    public List<Map<String, Object>> errors()
    {
        return errors;
    }

    /** Whether any step deletes. */
    public boolean hasDelete()
    {
        return steps.stream().anyMatch(step -> ACTION_DELETE.equals(step.action()));
    }

    /**
     * The hash that binds a consent to exactly these steps: SHA-256 of the project and the steps with keys sorted
     * and target FQNs in canonical English. Independent of key order and of Russian or English type tokens.
     *
     * @return lower-case hex
     */
    public String contentHash()
    {
        return contentHash(Map.of());
    }

    /**
     * {@link #contentHash()} that also binds the scope a delete step's own preview reported (its form-scope
     * {@code contentHash}), so a confirm of a batch whose form changed since the preview is refused (#582). Every
     * part of the canonical text is length-prefixed: no key or value can imitate a separator.
     *
     * @param scopeHashes the preview scope tokens by step index; empty for none
     * @return lower-case hex
     */
    public String contentHash(Map<Integer, String> scopeHashes)
    {
        StringBuilder canonical = new StringBuilder();
        field(canonical, projectName);
        for (Step step : steps)
        {
            field(canonical, canonical(step.sent()));
        }
        new TreeMap<>(scopeHashes).forEach((index, scope) -> {
            canonical.append("scope"); //$NON-NLS-1$
            field(canonical, String.valueOf(index));
            field(canonical, scope);
        });
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256") //$NON-NLS-1$
                .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest)
            {
                hex.append(String.format("%02x", b)); //$NON-NLS-1$
            }
            return hex.toString();
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static StringBuilder field(StringBuilder out, String value)
    {
        return out.append(value.length()).append(':').append(value);
    }

    private static String canonical(JsonElement element)
    {
        if (element.isJsonObject())
        {
            Map<String, String> sorted = new TreeMap<>();
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet())
            {
                JsonElement value = entry.getValue();
                boolean fqn = "fqn".equals(entry.getKey()) && value.isJsonPrimitive(); //$NON-NLS-1$
                sorted.put(entry.getKey(), fqn ? MetadataDeleteBatch.canonicalFqn(value.getAsString())
                    : canonical(value));
            }
            StringBuilder out = new StringBuilder("{"); //$NON-NLS-1$
            sorted.forEach((key, value) -> field(field(out, key), value));
            return out.append('}').toString();
        }
        if (element.isJsonArray())
        {
            StringBuilder out = new StringBuilder("["); //$NON-NLS-1$
            for (JsonElement item : element.getAsJsonArray())
            {
                field(out, canonical(item));
            }
            return out.append(']').toString();
        }
        return element.toString();
    }
}
