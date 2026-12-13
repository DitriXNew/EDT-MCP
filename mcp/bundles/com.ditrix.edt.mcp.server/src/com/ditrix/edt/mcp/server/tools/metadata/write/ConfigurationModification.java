/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;
import java.util.function.Function;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest.ModifyArgs;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.google.gson.JsonObject;

public final class ConfigurationModification
{
    private final ModifyMetadataService service;

    ConfigurationModification(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Dispatches the configuration ROOT (issue #741): {@code Configuration}, its Russian token, or
     * {@code Configuration.<its Name>}. The root takes only 'properties', and of them only
     * the nine of {@link ConfigurationRoot#settableProperties()}, the default roles of either root, an
     * extension root's own three, or a native root's compatibility mode and data lock control mode (not for a mobile-device-only
     * configuration); every refusal comes
     * before anything is written. An
     * accepted call goes down the generic property path with the root as a top-level node, so its
     * validation, its one BM write transaction, the export of the root's own top object
     * ({@link ConfigurationRoot#FQN}) and its result are those of any other object. Returns {@code null}
     * when the FQN is not a root address, so the caller continues down the normal path.
     */
    String dispatchConfigurationRoot(WriteProject ctx, ModifyArgs args)
    {
        if (HostKind.current() == HostKind.HEADLESS)
        {
            RootDispatch decision = WriteProject.readPreparation(ctx.project, () -> {
                var root = ConfigurationRoot.resolve(ctx.preparationScope(), args.fqn);
                if (root == null) return new RootDispatch(false, null);
                String refusal = configurationRootRefusal(root.error, args.hasRolePayload,
                    args.hasContentPayload, args.properties, ExtensionOriginUtils.isExtensionProject(ctx.project),
                    root.node != null && ConfigurationRoot.isMobileOnly((Configuration)root.node.object));
                return new RootDispatch(true, refusal == null ? null : ToolResult.error(refusal).toJson());
            });
            if (!decision.matches) return null;
            if (decision.error != null) return decision.error;
            return ConfigurationRootEdit.withRootWarnings(new PropertyModification(service).applyGenericPropertyChanges(ctx, args.projectName, ConfigurationRoot.FQN,
                null, args.properties, args.normReport), args.properties, ctx.project);
        }
        return dispatchConfigurationRoot(ctx.scope, args.fqn, args.hasRolePayload, args.hasContentPayload,
            args.properties,
            root -> ConfigurationRootEdit.withRootWarnings(new PropertyModification(service).applyGenericPropertyChanges(ctx, args.projectName, ConfigurationRoot.FQN, root,
                args.properties, args.normReport), args.properties, ctx.project));
    }

    /**
     * The warnings a write of an extension root's own settings deserves (issue #1062): what EDT does NOT do
     * when {@code namePrefix} changes or {@code keepMappingToExtendedConfigurationObjectsByIDs} is turned off.
     * Package-visible for tests.
     *
     * @param properties the 'properties' entries of the call
     * @return the warnings, empty when none applies
     */
    public static List<String> rootWarnings(List<JsonObject> properties)
    {
        return ConfigurationRootEdit.rootWarnings(properties);
    }

    private record RootDispatch(boolean matches, String error) { }

    /**
     * The root dispatch itself: resolves a root address, judges the call with
     * {@link #configurationRootRefusal}, and hands the root to {@code write} only when nothing was
     * refused. The allow-list is the only barrier between a root call and the generic property path,
     * which can set ANY assignable feature of the root - its object collections included - so the order
     * is the point: no refused call reaches {@code write}. Package-visible for tests.
     *
     * @param scope the project's resolution root
     * @param fqn the requested address
     * @param rolePayload whether a role payload was sent
     * @param contentPayload whether a 'content' payload was sent
     * @param properties the 'properties' entries
     * @param write writes the properties on the resolved root (a top-level node) and answers the result
     * @return {@code null} when {@code fqn} is not a root address; else the refusal as ready JSON, or
     *     what {@code write} answered
     */
    public static String dispatchConfigurationRoot(MetadataScope scope, String fqn, boolean rolePayload,
        boolean contentPayload, List<JsonObject> properties,
        Function<MetadataNodeResolver.MetadataNode, String> write)
    {
        ConfigurationRoot.Resolution root = WriteProject.readPreparation(scope.project(), () -> ConfigurationRoot.resolve(scope, fqn));
        if (root == null)
        {
            return null;
        }
        String refusal = configurationRootRefusal(root.error, rolePayload, contentPayload, properties,
            scope.project() != null && ExtensionOriginUtils.isExtensionProject(scope.project()),
            root.node != null && ConfigurationRoot.isMobileOnly((Configuration)root.node.object));
        if (refusal != null)
        {
            return ToolResult.error(refusal).toJson();
        }
        return write.apply(root.node);
    }

    /**
     * The refusal of a call on the configuration root, judged in the order the dispatch must: the address
     * (another configuration's Name, a project with no root of its own), then the payload, then the
     * properties. Package-visible for tests.
     *
     * @param resolutionError why the address does not name this project's root, or {@code null}
     * @param rolePayload whether a role payload was sent
     * @param contentPayload whether a 'content' payload was sent
     * @param properties the 'properties' entries
     * @return the first refusal that applies, or {@code null} when the call may proceed
     */
    public static String configurationRootRefusal(String resolutionError, boolean rolePayload, boolean contentPayload,
        List<JsonObject> properties)
    {
        return configurationRootRefusal(resolutionError, rolePayload, contentPayload, properties, false);
    }

    /**
     * {@link #configurationRootRefusal(String, boolean, boolean, List, boolean)} for the root of a
     * configuration that may be used only on mobile devices (EDT disables its data lock control mode).
     *
     * @param extension whether the project is an extension
     * @param mobileOnly whether the configuration is used only on mobile devices
     * @return the first refusal that applies, or {@code null} when the call may proceed
     */
    public static String configurationRootRefusal(String resolutionError, boolean rolePayload, boolean contentPayload,
        List<JsonObject> properties, boolean extension, boolean mobileOnly)
    {
        if (resolutionError != null)
        {
            return resolutionError;
        }
        String payloadError = configurationRootPayloadError(rolePayload, contentPayload);
        return payloadError != null ? payloadError
            : configurationRootPropertiesError(properties, extension, mobileOnly);
    }

    /**
     * The refusal of a call on the configuration root of a project of the given kind (the extension's own
     * settings are taken on an extension's root only, issue #1062). Package-visible for tests.
     *
     * @param extension whether the project is an extension
     * @return the first refusal that applies, or {@code null} when the call may proceed
     */
    public static String configurationRootRefusal(String resolutionError, boolean rolePayload, boolean contentPayload,
        List<JsonObject> properties, boolean extension)
    {
        return configurationRootRefusal(resolutionError, rolePayload, contentPayload, properties, extension, false);
    }

    /**
     * The refusal of a payload other than 'properties' on the configuration root (a 'commands' payload is
     * refused by the command-interface dispatch before this). Package-visible for tests.
     *
     * @param rolePayload whether a role payload was sent
     * @param contentPayload whether a 'content' payload was sent
     * @return the refusal naming the payload, or {@code null} when none was sent
     */
    public static String configurationRootPayloadError(boolean rolePayload, boolean contentPayload)
    {
        return ConfigurationRootEdit.configurationRootPayloadError(rolePayload, contentPayload);
    }

    /**
     * The refusal of the configuration root's 'properties' when any entry is not settable there - checked
     * for the whole batch before anything is written, like the generic validation. Package-visible for
     * tests.
     *
     * @param properties the 'properties' entries
     * @return the refusal of the first entry without a name or with a property the root does not take, or
     *     {@code null} when every entry is settable
     */
    public static String configurationRootPropertiesError(List<JsonObject> properties)
    {
        return configurationRootPropertiesError(properties, false);
    }

    /**
     * {@link #configurationRootPropertiesError(List)} for a root of the given project kind.
     *
     * @param extension whether the project is an extension: its root also takes the extension's own settings
     */
    public static String configurationRootPropertiesError(List<JsonObject> properties, boolean extension)
    {
        return configurationRootPropertiesError(properties, extension, false);
    }

    /**
     * {@link #configurationRootPropertiesError(List, boolean)} for a configuration that may be used only on
     * mobile devices, whose data lock control mode EDT disables.
     *
     * @param extension whether the project is an extension
     * @param mobileOnly whether the configuration is used only on mobile devices
     */
    public static String configurationRootPropertiesError(List<JsonObject> properties, boolean extension,
        boolean mobileOnly)
    {
        return ConfigurationRootEdit.configurationRootPropertiesError(properties, extension, mobileOnly);
    }
}
