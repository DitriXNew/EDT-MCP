/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Reads the module a tool's arguments name - {@code fqn} + {@code moduleType}, the copy source
 * {@code fromFqn} + {@code fromModuleType}, or a {@code modules} list of such pairs - and resolves it to its
 * {@link BslModuleAddress} and its file. Validation without the model comes first; the owner is resolved in one
 * BM read of the project's own scope; the file is located outside that read and held to the containment rule of
 * a module path ({@link BslModuleFiles#resolveAddressedModuleFile}). Every refusal is ready error JSON.
 */
public final class ModuleAddressArguments
{
    /** What a resolved module needs on disk. */
    public enum Need
    {
        /** A read: the module file must exist. */
        EXISTING_FILE,
        /** A write or a filter: the owner must have the kind; the file may be missing. */
        FILE_MAY_BE_MISSING
    }

    private static final String TASK = "Resolve module address"; //$NON-NLS-1$
    private static final String ITEM_EXAMPLE = "e.g. [{\"fqn\": \"CommonModule.Calc\"}, " //$NON-NLS-1$
        + "{\"fqn\": \"Catalog.Products\", \"moduleType\": \"ObjectModule\"}]"; //$NON-NLS-1$

    private ModuleAddressArguments()
    {
    }

    /** A resolved module: its canonical address, its project and its file. */
    public static final class Module
    {
        private final BslModuleAddress address;
        private final IFile file;
        private final boolean fileExists;

        Module(BslModuleAddress address, IFile file, boolean fileExists)
        {
            this.address = address;
            this.file = file;
            this.fileExists = fileExists;
        }

        /** @return the canonical address: Names as the model spells them, English tokens */
        public BslModuleAddress address()
        {
            return address;
        }

        /** @return the module file, inside its project; it may not exist under {@link Need#FILE_MAY_BE_MISSING} */
        public IFile file()
        {
            return file;
        }

        /** @return the project the module was resolved in */
        public IProject project()
        {
            return file.getProject();
        }

        /** @return whether the file existed when it was resolved */
        public boolean fileExists()
        {
            return fileExists;
        }
    }

    /** The modules an argument named, or the error JSON to return. */
    public static final class Outcome
    {
        private final List<Module> modules;
        private final String errorJson;

        private Outcome(List<Module> modules, String errorJson)
        {
            this.modules = modules;
            this.errorJson = errorJson;
        }

        static Outcome of(List<Module> modules)
        {
            return new Outcome(List.copyOf(modules), null);
        }

        static Outcome error(String message)
        {
            return new Outcome(List.of(), ToolResult.error(message).toJson());
        }

        static Outcome errorJson(String json)
        {
            return new Outcome(List.of(), json);
        }

        /** @return whether the argument resolved; otherwise return {@link #errorJson()} */
        public boolean ok()
        {
            return errorJson == null;
        }

        /** @return the error JSON, or {@code null} on success */
        public String errorJson()
        {
            return errorJson;
        }

        /** @return the one module, or {@code null} when an optional argument was absent */
        public Module module()
        {
            return modules.isEmpty() ? null : modules.get(0);
        }

        /** @return every module, in the order named, duplicates removed; empty when absent */
        public List<Module> modules()
        {
            return modules;
        }
    }

    /** One named module before resolution; {@code label} prefixes its refusals, which name {@code names}. */
    record Request(String fqn, String moduleType, String label, BslModuleAddress.Arguments names)
    {
        Request(String fqn, String moduleType, String label)
        {
            this(fqn, moduleType, label, BslModuleAddress.Arguments.MODULE);
        }
    }

    /** The requests an argument holds, or the refusal of its shape. */
    record Parsed(List<Request> requests, String error)
    {
        static Parsed of(List<Request> requests)
        {
            return new Parsed(requests, null);
        }

        static Parsed refused(String error)
        {
            return new Parsed(List.of(), error);
        }
    }

    // ==================== entry points ====================

    /**
     * The required module of {@code fqn} + {@code moduleType}.
     *
     * @param params the tool's arguments
     * @param project the project to resolve in, from {@link ProjectContext#of}
     * @param need what the module needs on disk
     * @return the module, or the error JSON
     */
    public static Outcome read(Map<String, String> params, ProjectContext project, Need need)
    {
        return resolve(project, requestOf(params), need);
    }

    /**
     * The optional copy source of {@code fromFqn} + {@code fromModuleType}; its file must exist. Absent when
     * neither is given ({@link Outcome#module()} is {@code null}).
     *
     * @param params the tool's arguments
     * @param project the source's project: the target's, or the one the caller names for the source
     * @return the source module, none, or the error JSON
     */
    public static Outcome readCopySource(Map<String, String> params, ProjectContext project)
    {
        return resolve(project, copyRequestOf(params), Need.EXISTING_FILE);
    }

    /**
     * The optional {@code modules} list: every item must resolve, else the whole call is refused naming the
     * item. Absent, {@code null} or {@code []} answers no modules.
     *
     * @param params the tool's arguments
     * @param project the project to resolve in
     * @param need what each module needs on disk
     * @return the modules in the order named, or the error JSON
     */
    public static Outcome readList(Map<String, String> params, ProjectContext project, Need need)
    {
        return resolve(project, listRequestsOf(params), need);
    }

    /**
     * The refusal of {@code fqn} + {@code moduleType} and of the copy source that needs no model, for a tool
     * that must answer a malformed address before it checks the project.
     *
     * @param params the tool's arguments
     * @return the error JSON, or {@code null} when both may be resolved
     */
    public static String refusalWithoutModel(Map<String, String> params)
    {
        for (Parsed parsed : List.of(requestOf(params), copyRequestOf(params)))
        {
            String error = parsed.error() != null ? parsed.error() : validateWithoutModel(parsed.requests());
            if (error != null)
            {
                return Outcome.error(error).errorJson();
            }
        }
        return null;
    }

    private static Outcome resolve(ProjectContext project, Parsed parsed, Need need)
    {
        if (parsed.error() != null)
        {
            return Outcome.error(parsed.error());
        }
        if (parsed.requests().isEmpty())
        {
            return Outcome.of(List.of());
        }
        String early = validateWithoutModel(parsed.requests());
        if (early != null)
        {
            return Outcome.error(early);
        }
        if (project == null || !project.exists())
        {
            return Outcome.error(ProjectContext.notFoundMessage(project == null ? null : project.name()));
        }
        IProject resource = project.project();
        try
        {
            Resolution resolution = ReadToolExecution.readModel(resource, TASK, () -> resolveInModel(resource, parsed));
            if (resolution.errorJson != null)
            {
                return Outcome.errorJson(resolution.errorJson);
            }
            return Outcome.of(filesOf(resource, resolution.addresses, parsed.requests(), need));
        }
        catch (IllegalArgumentException | IllegalStateException e)
        {
            String refusal = refusalOf(e);
            if (refusal == null)
            {
                throw e;
            }
            return Outcome.error(refusal);
        }
    }

    /** The body of the model read of {@link #resolve}: a refusal comes back as a value, never as a throw. */
    private static Resolution resolveInModel(IProject resource, Parsed parsed)
    {
        ProjectContext.ConfigurationResult root =
            ProjectContext.of(resource.getName()).resolveMetadataRootInTransaction();
        if (!root.ok())
        {
            return new Resolution(null, root.errorJson());
        }
        try
        {
            return new Resolution(addressesIn(root.scope(), parsed.requests()), null);
        }
        catch (IllegalArgumentException e)
        {
            // Answered as a value: the platform task wrapper must not see our refusal.
            String refusal = refusalOf(e);
            if (refusal == null)
            {
                throw e;
            }
            return new Resolution(null, ToolResult.error(refusal).toJson());
        }
    }

    private record Resolution(List<BslModuleAddress> addresses, String errorJson)
    {
    }

    // ==================== parsing the arguments ====================

    static Parsed requestOf(Map<String, String> params)
    {
        return Parsed.of(List.of(new Request(JsonUtils.extractStringArgument(params, McpKeys.FQN),
            JsonUtils.extractStringArgument(params, McpKeys.MODULE_TYPE), ""))); //$NON-NLS-1$
    }

    static Parsed copyRequestOf(Map<String, String> params)
    {
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FROM_FQN);
        String moduleType = JsonUtils.extractStringArgument(params, McpKeys.FROM_MODULE_TYPE);
        if (isBlank(fqn))
        {
            return isBlank(moduleType) ? Parsed.of(List.of())
                : Parsed.refused(McpKeys.FROM_MODULE_TYPE + " applies only with " + McpKeys.FROM_FQN //$NON-NLS-1$
                    + ": pass " + McpKeys.FROM_FQN + ", the object that owns the module to copy from."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return Parsed.of(List.of(new Request(fqn, moduleType, "Copy source: ", //$NON-NLS-1$
            BslModuleAddress.Arguments.COPY_SOURCE)));
    }

    static Parsed listRequestsOf(Map<String, String> params)
    {
        String raw = params == null ? null : params.get(McpKeys.MODULES);
        String trimmed = raw == null ? "" : raw.trim(); //$NON-NLS-1$
        if (trimmed.isEmpty() || "null".equals(trimmed)) //$NON-NLS-1$
        {
            return Parsed.of(List.of());
        }
        JsonElement element;
        try
        {
            element = JsonParser.parseString(trimmed);
        }
        catch (RuntimeException e)
        {
            element = null;
        }
        if (element == null || !element.isJsonArray())
        {
            return Parsed.refused(shapeMessage("it is not a JSON array")); //$NON-NLS-1$
        }
        return requestsIn(element.getAsJsonArray());
    }

    /** The requests of the {@code modules} items, or the refusal of the first malformed item. */
    private static Parsed requestsIn(JsonArray items)
    {
        List<Request> requests = new ArrayList<>(items.size());
        for (int i = 0; i < items.size(); i++)
        {
            String label = McpKeys.MODULES + " item " + (i + 1); //$NON-NLS-1$
            JsonElement item = items.get(i);
            if (!item.isJsonObject())
            {
                return Parsed.refused(shapeMessage(label + " is not an object")); //$NON-NLS-1$
            }
            JsonObject object = item.getAsJsonObject();
            String unknown = JsonUtils.unknownMemberError(object, label, McpKeys.FQN, McpKeys.MODULE_TYPE);
            if (unknown != null)
            {
                return Parsed.refused(unknown);
            }
            String fqn = stringMember(object, McpKeys.FQN);
            String moduleType = stringMember(object, McpKeys.MODULE_TYPE);
            boolean typeNotAString = moduleType == null && object.has(McpKeys.MODULE_TYPE)
                && !object.get(McpKeys.MODULE_TYPE).isJsonNull();
            if (fqn == null || typeNotAString)
            {
                return Parsed.refused(shapeMessage(label + " needs a string fqn and, optionally, a string moduleType")); //$NON-NLS-1$
            }
            requests.add(new Request(fqn, moduleType, label + " (fqn '" + PathSpelling.display(fqn) + "'): ")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return Parsed.of(requests);
    }

    private static String shapeMessage(String what)
    {
        return "'" + McpKeys.MODULES + "' must be an array of {fqn, moduleType} objects, " + ITEM_EXAMPLE //$NON-NLS-1$ //$NON-NLS-2$
            + "; " + what + ". Nothing was done."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String stringMember(JsonObject object, String name)
    {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
    }

    private static boolean isBlank(String value)
    {
        return value == null || value.isBlank();
    }

    // ==================== resolution ====================

    /** The first refusal of the requests' shape, owner class and kind, read without the project model. */
    static String validateWithoutModel(List<Request> requests)
    {
        for (Request request : requests)
        {
            try
            {
                BslModuleAddress.parse(request.fqn(), request.moduleType(), request.names());
            }
            catch (IllegalArgumentException e)
            {
                String refusal = refusalOf(e);
                if (refusal == null)
                {
                    throw e;
                }
                return request.label() + refusal;
            }
        }
        return null;
    }

    /**
     * Resolves the requests against a scope and locates their files - the composition {@link #read} runs with a
     * BM read between the two steps. A refusal names the request.
     *
     * @throws IllegalArgumentException a refusal
     */
    static List<Module> resolveIn(MetadataScope scope, IProject project, List<Request> requests, Need need)
    {
        return filesOf(project, addressesIn(scope, requests), requests, need);
    }

    /** Resolves each request in the scope; call inside a read transaction. */
    static List<BslModuleAddress> addressesIn(MetadataScope scope, List<Request> requests)
    {
        List<BslModuleAddress> addresses = new ArrayList<>(requests.size());
        for (Request request : requests)
        {
            try
            {
                addresses.add(BslModuleAddress.resolve(scope, request.fqn(), request.moduleType(), request.names()));
            }
            catch (IllegalArgumentException e)
            {
                String refusal = refusalOf(e);
                if (refusal == null)
                {
                    throw e;
                }
                throw Refusals.argument(request.label() + refusal);
            }
        }
        return addresses;
    }

    /** Locates each address's file and applies {@code need}; duplicates are dropped. */
    static List<Module> filesOf(IProject project, List<BslModuleAddress> addresses, List<Request> requests,
        Need need)
    {
        Set<BslModuleAddress> seen = new LinkedHashSet<>();
        List<Module> modules = new ArrayList<>(addresses.size());
        for (int i = 0; i < addresses.size(); i++)
        {
            BslModuleAddress address = addresses.get(i);
            if (!seen.add(address))
            {
                continue;
            }
            String label = requests.get(i).label();
            IFile file;
            try
            {
                file = BslModuleFiles.resolveAddressedModuleFile(project, address);
            }
            catch (IllegalArgumentException | IllegalStateException e)
            {
                String refusal = refusalOf(e);
                if (refusal == null)
                {
                    throw e;
                }
                throw Refusals.argument(label + refusal);
            }
            boolean exists = file.exists();
            if (!exists && need == Need.EXISTING_FILE)
            {
                throw Refusals.argument(label + missingFileMessage(address));
            }
            modules.add(new Module(address, file, exists));
        }
        return modules;
    }

    /**
     * A file-name stem of the requested address, for a tool's result file: lower case, every run of characters
     * other than letters and digits one {@code -}, e.g. {@code commonmodule-calc-module}.
     *
     * @param params the tool's arguments
     * @return the stem, or {@code null} when no {@code fqn} was given
     */
    public static String resultFileStem(Map<String, String> params)
    {
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
        if (isBlank(fqn))
        {
            return null;
        }
        String moduleType = JsonUtils.extractStringArgument(params, McpKeys.MODULE_TYPE);
        String address = isBlank(moduleType) ? fqn : fqn + '-' + moduleType;
        return address.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "-"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The refusal for a module whose owner has the kind but whose file was never written.
     *
     * @param address the resolved address
     * @return the message, naming the module and the tool that creates it
     */
    public static String missingFileMessage(BslModuleAddress address)
    {
        return "Module '" + address.describe() + "' has no source file yet: its object exists, the module was " //$NON-NLS-1$ //$NON-NLS-2$
            + "never written. Create it with write_module_source mode=create."; //$NON-NLS-1$
    }

    /** Our own refusal's text, also an ambiguous Name's; {@code null} for any other failure. */
    private static String refusalOf(RuntimeException e)
    {
        String refusal = Refusals.messageOf(e);
        if (refusal != null)
        {
            return refusal;
        }
        MetadataNodeResolver.AmbiguousAddressException ambiguous = MetadataNodeResolver.AmbiguousAddressException.in(e);
        return ambiguous == null ? null : ambiguous.getMessage();
    }
}
