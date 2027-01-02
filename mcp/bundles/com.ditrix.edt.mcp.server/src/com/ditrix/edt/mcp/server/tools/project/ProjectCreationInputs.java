/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.project;

import java.util.Locale;

import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IConfigurationProjectManager;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.ConfigurationExtensionPurpose;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ProjectImportValidation;

/**
 * The read-only resolutions {@code create_project} makes before it creates anything: the platform version, an
 * extension's purpose and compatibility mode, and the EDT services a standalone configuration is created with. Each
 * answers its value, or a ready-to-return JSON error; none of them touches the workspace.
 */
public final class ProjectCreationInputs
{
    /** Regex matching any non-alphanumeric character. */
    private static final String RE_NON_ALNUM = "[^A-Za-z0-9]"; //$NON-NLS-1$

    private ProjectCreationInputs()
    {
        // utility class
    }

    /**
     * Parses the optional platform-version string (read-only). A {@code null} {@code versionStr}
     * yields {@link Version#LATEST}; a malformed value yields a ready-to-return JSON error.
     *
     * @return a {@link VersionResolution} carrying the parsed {@link Version}, or a ready-to-return
     *     JSON error for a malformed value
     */
    public static VersionResolution parseVersion(String versionStr)
    {
        try
        {
            Version version = (versionStr != null) ? new Version(versionStr) : Version.LATEST;
            return new VersionResolution(null, version);
        }
        catch (Exception e)
        {
            return new VersionResolution(ToolResult.error("Invalid version string '" + versionStr //$NON-NLS-1$
                + "'. Use a dot-separated version like '8.3.27'. " //$NON-NLS-1$
                + "Original error: " + e.getMessage()).toJson(), null); //$NON-NLS-1$
        }
    }

    /**
     * {@link #parseVersion} for the version a new project is created with: an explicit version this EDT has no
     * platform support for is refused here, because EDT fails inside its own create on one and hides the cause. An
     * omitted version is not checked.
     *
     * @return a {@link VersionResolution} carrying the parsed {@link Version}, or a ready-to-return JSON error for a
     *     malformed or unsupported value
     */
    public static VersionResolution resolveNewProjectVersion(String versionStr)
    {
        VersionResolution parsed = parseVersion(versionStr);
        if (versionStr == null || parsed.error != null)
        {
            return parsed;
        }
        // The parsed form always has three parts, so the shared check judges support and not the spelling.
        String refusal = ProjectImportValidation.validateRuntimeVersion(parsed.version.toString(), "version", //$NON-NLS-1$
            "Pass a supported version, or install support for this one in EDT."); //$NON-NLS-1$
        return refusal == null ? parsed : new VersionResolution(ToolResult.error(refusal).toJson(), null);
    }

    /**
     * Maps the {@code purpose} parameter string to a {@link ConfigurationExtensionPurpose}
     * (read-only). Defaults to {@link ConfigurationExtensionPurpose#CUSTOMIZATION} when blank.
     *
     * @return a {@link PurposeResolution} carrying the resolved purpose, or a ready-to-return
     *     JSON error for an unknown value
     */
    public static PurposeResolution resolveExtensionPurpose(String purposeStr)
    {
        ConfigurationExtensionPurpose purpose = ConfigurationExtensionPurpose.CUSTOMIZATION;
        if (purposeStr != null && !purposeStr.isEmpty())
        {
            switch (purposeStr)
            {
                case "Customization": //$NON-NLS-1$
                    purpose = ConfigurationExtensionPurpose.CUSTOMIZATION;
                    break;
                case "AddOn": //$NON-NLS-1$
                    purpose = ConfigurationExtensionPurpose.ADD_ON;
                    break;
                case "Patch": //$NON-NLS-1$
                    purpose = ConfigurationExtensionPurpose.PATCH;
                    break;
                default:
                    return new PurposeResolution(ToolResult.error("Unknown purpose value: '" + purposeStr //$NON-NLS-1$
                        + "'. Allowed values: Customization, AddOn, Patch.").toJson(), null); //$NON-NLS-1$
            }
        }
        return new PurposeResolution(null, purpose);
    }

    /**
     * Resolves the optional {@code compatibilityMode} string to a {@link CompatibilityMode}
     * (read-only). Tries an exact {@link CompatibilityMode#get} first, then a normalized
     * (alphanumeric, lower-cased) match against each candidate's literal and name. A {@code null}
     * {@code compatModeStr} yields a {@code null} mode with no error.
     *
     * @return a {@link CompatModeResolution} carrying the resolved mode (possibly {@code null}),
     *     or a ready-to-return JSON error for an unknown value
     */
    public static CompatModeResolution resolveCompatibilityMode(String compatModeStr)
    {
        CompatibilityMode compatMode = null;
        if (compatModeStr != null)
        {
            compatMode = CompatibilityMode.get(compatModeStr);
            if (compatMode == null)
            {
                compatMode = matchCompatibilityModeByNormalizedName(compatModeStr);
            }
            if (compatMode == null)
            {
                return new CompatModeResolution(buildUnknownCompatModeError(compatModeStr), null);
            }
        }
        return new CompatModeResolution(null, compatMode);
    }

    /**
     * Finds the {@link CompatibilityMode} whose literal or name matches {@code compatModeStr}
     * after stripping non-alphanumerics and lower-casing both sides (read-only).
     *
     * @return the matching mode, or {@code null} when none matches
     */
    private static CompatibilityMode matchCompatibilityModeByNormalizedName(String compatModeStr)
    {
        String normalizedInput = compatModeStr.replaceAll(RE_NON_ALNUM, "").toLowerCase(Locale.ROOT); //$NON-NLS-1$
        for (CompatibilityMode candidate : CompatibilityMode.VALUES)
        {
            String normalizedCandidate = candidate.getLiteral()
                .replaceAll(RE_NON_ALNUM, "").toLowerCase(Locale.ROOT); //$NON-NLS-1$
            if (normalizedInput.equals(normalizedCandidate))
            {
                return candidate;
            }
            String normalizedName = candidate.getName()
                .replaceAll(RE_NON_ALNUM, "").toLowerCase(Locale.ROOT); //$NON-NLS-1$
            if (normalizedInput.equals(normalizedName))
            {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Builds the ready-to-return JSON error for an unrecognized {@code compatibilityMode} value,
     * listing up to the first three known literals as examples (read-only).
     */
    private static String buildUnknownCompatModeError(String compatModeStr)
    {
        StringBuilder examples = new StringBuilder();
        int shown = 0;
        for (CompatibilityMode candidate : CompatibilityMode.VALUES)
        {
            if (shown > 0)
            {
                examples.append(", "); //$NON-NLS-1$
            }
            examples.append("'").append(candidate.getLiteral()).append("'"); //$NON-NLS-1$ //$NON-NLS-2$
            shown++;
            if (shown >= 3)
            {
                break;
            }
        }
        int total = CompatibilityMode.VALUES.size();
        return ToolResult.error("Unknown compatibilityMode value: '" + compatModeStr //$NON-NLS-1$
            + "'. Use a CompatibilityMode enum literal (e.g. " + examples //$NON-NLS-1$
            + (total > 3 ? " and " + (total - 3) + " more" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "), or omit to use the base configuration's mode.").toJson(); //$NON-NLS-1$
    }

    /**
     * Resolves the {@link IModelObjectFactory} and {@link IConfigurationProjectManager} services
     * required by the standalone-configuration path (read-only lookups).
     *
     * @return {@link ConfigurationServices#ok} with the resolved services, or
     *     {@link ConfigurationServices#failure} carrying a ready-to-return JSON error
     */
    public static ConfigurationServices resolveConfigurationServices()
    {
        IModelObjectFactory factory = EdtAccess.projects().getModelObjectFactory();
        if (factory == null)
        {
            return ConfigurationServices.failure(
                ToolResult.error("IModelObjectFactory (MD) not available. MdPlugin may not be ready.").toJson()); //$NON-NLS-1$
        }

        IConfigurationProjectManager configMgr = EdtAccess.projects().getConfigurationProjectManager();
        if (configMgr == null)
        {
            return ConfigurationServices.failure(ToolResult.error(
                "IConfigurationProjectManager service not available. The EDT platform may not be ready.").toJson()); //$NON-NLS-1$
        }
        return ConfigurationServices.ok(factory, configMgr);
    }

    /**
     * Outcome of {@link #parseVersion} and {@link #resolveNewProjectVersion}: either a ready-to-return
     * JSON {@code error}, or the parsed {@link Version}. Exactly one field is non-null.
     */
    public static final class VersionResolution
    {
        public final String error;
        public final Version version;

        public VersionResolution(String error, Version version)
        {
            this.error = error;
            this.version = version;
        }
    }

    /**
     * Outcome of {@link #resolveExtensionPurpose}: either a ready-to-return JSON {@code error},
     * or the resolved {@link ConfigurationExtensionPurpose}. Exactly one field is non-null.
     */
    public static final class PurposeResolution
    {
        public final String error;
        public final ConfigurationExtensionPurpose purpose;

        private PurposeResolution(String error, ConfigurationExtensionPurpose purpose)
        {
            this.error = error;
            this.purpose = purpose;
        }
    }

    /**
     * Outcome of {@link #resolveCompatibilityMode}: either a ready-to-return JSON {@code error},
     * or the resolved {@link CompatibilityMode} (which may legitimately be {@code null} when no
     * value was supplied). The {@code error} field disambiguates the two null cases.
     */
    public static final class CompatModeResolution
    {
        public final String error;
        public final CompatibilityMode compatMode;

        private CompatModeResolution(String error, CompatibilityMode compatMode)
        {
            this.error = error;
            this.compatMode = compatMode;
        }
    }

    /**
     * Outcome of {@link #resolveConfigurationServices}: either a ready-to-return JSON {@code error},
     * or the resolved {@link IModelObjectFactory} and {@link IConfigurationProjectManager}. The
     * value fields are non-null exactly when {@code error} is null.
     */
    public static final class ConfigurationServices
    {
        public final String error;
        public final IModelObjectFactory factory;
        public final IConfigurationProjectManager configMgr;

        private ConfigurationServices(String error, IModelObjectFactory factory,
            IConfigurationProjectManager configMgr)
        {
            this.error = error;
            this.factory = factory;
            this.configMgr = configMgr;
        }

        static ConfigurationServices failure(String error)
        {
            return new ConfigurationServices(error, null, null);
        }

        static ConfigurationServices ok(IModelObjectFactory factory, IConfigurationProjectManager configMgr)
        {
            return new ConfigurationServices(null, factory, configMgr);
        }
    }
}
