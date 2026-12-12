/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.Locale;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.platform.version.Version;

/**
 * The address of a project's own configuration ROOT - the {@link Configuration} object of a
 * configuration or an extension project - and the properties of it that {@code modify_metadata} sets
 * (issue #741: an extension's version had to be edited in {@code Configuration.mdo} by hand at every
 * release, because neither {@code get_metadata_details} nor {@code modify_metadata} could address it).
 *
 * <p>The canonical address is {@link #FQN}, EDT's own top-object FQN of the root:
 * {@code MdUtil.getTopMdObjectFullyQualifiedName} answers {@code Configuration} for the Configuration
 * EClass, so the export of the root and the markers of its top object are addressed by it as well.
 * Also accepted: the Russian token, case-insensitively, and {@code Configuration.<Name>} with the root's
 * own programmatic Name - the shape an agent types after the "Expected format: Type.Name" hint - matched
 * like a Name in modify_metadata and delete_metadata (ignoring case, with their one-way yo retry). Another Name
 * is refused with the real one, never answered with this project's root. A command-interface tail wins:
 * {@code Configuration.CommandInterface} and {@code Configuration.MainSectionCommandInterface} stay the
 * addresses of the configuration's command interfaces ({@link CommandInterfaceAddress}).</p>
 *
 * <p>Deliberately NOT a type of {@code MetadataTypeUtils} and NOT reachable from
 * {@link MetadataNodeResolver}'s {@code resolveExisting} / {@code resolveAddress} /
 * {@code resolveForCreate}: those back delete, rename, adopt, create and reference targets, and the root
 * would become deletable, adoptable and a reference target in every tool at once. The callers that need
 * the root ask for it here: {@code get_metadata_details}, {@code modify_metadata} and the vendor-support
 * guard of a change ({@link VendorSupportGuard}).</p>
 */
public final class ConfigurationRoot
{
    /** The canonical address of the root: EDT's own top-object FQN of a Configuration. */
    public static final String FQN = "Configuration"; //$NON-NLS-1$

    /** The English token, lower-cased for the case-insensitive match. */
    private static final String EN_TOKEN = "configuration"; //$NON-NLS-1$

    /** The Russian token ("konfiguraciya"), lower-cased, built from code points. */
    private static final String RU_TOKEN = MetadataLanguageUtils.cp(0x043a, 0x043e, 0x043d, 0x0444, 0x0438,
        0x0433, 0x0443, 0x0440, 0x0430, 0x0446, 0x0438, 0x044f);

    private ConfigurationRoot()
    {
        // Utility class
    }

    /**
     * The properties of the root that {@code modify_metadata} sets: its identity text and the information
     * block {@code get_configuration_properties} reports, without its name. Named through
     * {@link MdClassPackage.Literals}, so a model rename fails the build instead of silently shrinking the
     * surface. A holder, so asking whether a token names the root never initializes the metadata package.
     *
     * <p>Why exactly these nine (the Configuration class is identical in EDT 2026.1 and 2026.2):</p>
     * <ul>
     * <li>they are what EDT's own editor lets a user edit: on an EXTENSION root
     * {@code AdoptedConfigurationRule} enables synonym, version, vendor, copyright, both information
     * addresses and the brief / detailed information, and {@code AdoptedMdObjectRule} the comment; on a
     * native root {@code ConfigurationRule} disables or hides none of them;</li>
     * <li>they persist on an extension root. EDT's {@code MdExtXmlFormatter} drops a native property of an
     * adopted object while the object's extension holds a same-named property state that is unset or
     * {@code None}. A {@code ConfigurationExtension} holds no state for eight of the nine; it holds one
     * for the synonym ({@code MdObjectExtension.synonym}), but the formatter's
     * {@code isStateDependentFeature} exempts the synonym of a {@code ConfigurationExtension}, so the root
     * synonym is always written. None of the nine can therefore report a write that the file never
     * receives.</li>
     * </ul>
     *
     * <p>What the editor also enables on an extension root stays closed here: {@code caption} and
     * {@code shortCaption} carry a property state, so the formatter would drop them while it is unset;
     * {@code scriptVariant} is copied from the base configuration when the root is adopted
     * ({@code ConfigurationAdopterParticipant}); {@code configurationExtensionPurpose} is the extension's own setting, which stays
     * with EDT; {@code namePrefix}, {@code configurationExtensionCompatibilityMode} and
     * {@code keepMappingToExtendedConfigurationObjectsByIDs} carry no property state and are taken on an
     * extension's root only ({@link #extensionSettableProperties()}, issue #1062). The name is the root's identity (an extension's name is how the infobase knows it), and the
     * behaviour settings, the object collections, the pictures and the update-catalog address are not part
     * of this surface either.</p>
     */
    private static final class Settable
    {
        static final List<String> NAMES = List.of(
            MdClassPackage.Literals.MD_OBJECT__SYNONYM.getName(),
            MdClassPackage.Literals.MD_OBJECT__COMMENT.getName(),
            MdClassPackage.Literals.CONFIGURATION__VERSION.getName(),
            MdClassPackage.Literals.CONFIGURATION__VENDOR.getName(),
            MdClassPackage.Literals.CONFIGURATION__COPYRIGHT.getName(),
            MdClassPackage.Literals.CONFIGURATION__BRIEF_INFORMATION.getName(),
            MdClassPackage.Literals.CONFIGURATION__DETAILED_INFORMATION.getName(),
            MdClassPackage.Literals.CONFIGURATION__VENDOR_INFORMATION_ADDRESS.getName(),
            MdClassPackage.Literals.CONFIGURATION__CONFIGURATION_INFORMATION_ADDRESS.getName());

        private Settable()
        {
            // Holder
        }
    }

    /**
     * What an EXTENSION root takes in addition to the nine (issue #1062): the extension's own settings that
     * carry no property state, so EDT's formatter keeps them on an adopted root. The extension purpose
     * stays with EDT. A holder, like {@link Settable}.
     */
    private static final class ExtensionSettable
    {
        static final List<String> NAMES = List.of(
            MdClassPackage.Literals.CONFIGURATION__KEEP_MAPPING_TO_EXTENDED_CONFIGURATION_OBJECTS_BY_IDS.getName(),
            MdClassPackage.Literals.CONFIGURATION__NAME_PREFIX.getName(),
            MdClassPackage.Literals.CONFIGURATION__CONFIGURATION_EXTENSION_COMPATIBILITY_MODE.getName());

        private ExtensionSettable()
        {
            // Holder
        }
    }

    /**
     * Native compatibility mode (#1242) and data lock control mode (#1152). The latter is a plain enum
     * feature: EDT's editor binds it with no command, refactoring or side effect,
     * {@code ConfigurationRule} DISABLES it for a configuration used only on mobile devices (this tool
     * refuses it there too, {@link #isMobileOnly}), and a {@code ConfigurationExtension} holds no property
     * state for it, so the write is always kept on disk.
     * EDT's {@code AdoptedConfigurationRule} does not enable it on an extension root, so an extension root
     * does not take it. A holder, like {@link Settable}.
     */
    private static final class NativeSettable
    {
        static final String LOCK_MODE = MdClassPackage.Literals.CONFIGURATION__DATA_LOCK_CONTROL_MODE.getName();
        static final String COMPATIBILITY = MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE.getName();
        static final List<String> NAMES = List.of(LOCK_MODE, COMPATIBILITY);

        private NativeSettable()
        {
            // Holder
        }
    }

    /**
     * What a root of EITHER kind takes in addition to the nine (issue #1169): the default roles, a plain
     * non-containment list of {@code Role} references. EDT's {@code ConfigurationRule} neither hides nor
     * disables it on a native root. On an extension root {@code AdoptedConfigurationRule} enables it
     * through the adopted-property rule (its property type is {@code EXTENSIBLE}) only while the extension
     * block's {@code defaultRoles} state is Extended, Checked or Notify - exactly when EDT's
     * {@code .mdo} writer keeps the value, so the generic adopted-property route refuses a write while the
     * state is None (and {@code {name:'defaultRoles', state:'Extended'}} sets it). A holder, like
     * {@link Settable}.
     */
    private static final class RolesSettable
    {
        static final List<String> NAMES = List.of(
            MdClassPackage.Literals.CONFIGURATION__DEFAULT_ROLES.getName());

        private RolesSettable()
        {
            // Holder
        }
    }

    /** What a root address resolved to: the root's node, or why it cannot be addressed here. */
    public static final class Resolution
    {
        /** The root as a top-level node (owner and feature {@code null}); {@code null} when refused. */
        public final MetadataNodeResolver.MetadataNode node;
        /** Why the address cannot be answered in this project; {@code null} when it resolved. */
        public final String error;

        private Resolution(MetadataNodeResolver.MetadataNode node, String error)
        {
            this.node = node;
            this.error = error;
        }
    }

    /**
     * Whether {@code token} is the root's type token, English or Russian, in any case.
     *
     * @param token the token, may be {@code null}
     * @return {@code true} for {@code Configuration} or the Russian token
     */
    public static boolean isToken(String token)
    {
        if (token == null)
        {
            return false;
        }
        String t = token.trim().toLowerCase(Locale.ROOT);
        return t.equals(EN_TOKEN) || t.equals(RU_TOKEN);
    }

    /**
     * Whether {@code fqn} names a configuration root: the bare token, or the token and one non-blank Name
     * segment that is not a command-interface tail. Says nothing about whether the Name is this project's.
     *
     * @param fqn the requested address, may be {@code null}
     * @return {@code true} when the address has the shape of a root address
     */
    public static boolean isAddress(String fqn)
    {
        if (fqn == null)
        {
            return false;
        }
        String trimmed = fqn.trim();
        String[] parts = trimmed.split("\\.", -1); //$NON-NLS-1$
        if (parts.length == 1)
        {
            return isToken(parts[0]);
        }
        return parts.length == 2 && isToken(parts[0]) && !parts[1].trim().isEmpty()
            && !CommandInterfaceAddress.hasCommandInterfaceTail(trimmed);
    }

    /**
     * Resolves a root address against a project's resolution root.
     *
     * @param scope the project's resolution root
     * @param fqn the requested address, may be {@code null}
     * @return {@code null} when {@code fqn} is not a root address; otherwise the root's node, or the
     *     reason it cannot be addressed in this project - an external-objects project (whose configuration
     *     is the LINKED base, never its own root), a project without a configuration, or a Name that is
     *     not this configuration's
     */
    public static Resolution resolve(MetadataScope scope, String fqn)
    {
        if (!isAddress(fqn))
        {
            return null;
        }
        if (scope != null && scope.isExternalObjects())
        {
            return new Resolution(null, externalObjectsRefusal(scope));
        }
        Configuration configuration = scope == null ? null : scope.configuration();
        if (configuration == null)
        {
            return new Resolution(null, "The project has no configuration loaded, so '" + FQN //$NON-NLS-1$
                + "' cannot be resolved. Retry once list_projects reports the project ready."); //$NON-NLS-1$
        }
        String[] parts = fqn.trim().split("\\.", -1); //$NON-NLS-1$
        if (parts.length == 2)
        {
            String name = parts[1].trim();
            if (!namesConfiguration(name, configuration))
            {
                return new Resolution(null, "'" + fqn.trim() + "' names a configuration called '" + name //$NON-NLS-1$ //$NON-NLS-2$
                    + "', but the configuration of this project is '" + configuration.getName() //$NON-NLS-1$
                    + "'. Address its root as '" + FQN + "'."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return new Resolution(new MetadataNodeResolver.MetadataNode(configuration, null, null, true), null);
    }

    /**
     * Whether {@code name} names {@code configuration}: by the one rule every Name is found by
     * ({@link MetadataTypeUtils#findByName}, ignoring case), with the yo retry modify_metadata and
     * delete_metadata resolve an address with ({@link MetadataNodeResolver#yoRetryFqn}) - so a Name spelt with
     * yo names a root whose Name is stored with ye. One-way like that retry: it normalizes the address, never
     * the stored Name.
     */
    private static boolean namesConfiguration(String name, Configuration configuration)
    {
        List<Configuration> root = List.of(configuration);
        if (MetadataTypeUtils.findByName(root, name) != null)
        {
            return true;
        }
        String retry = MetadataNodeResolver.yoRetryFqn(name);
        return retry != null && MetadataTypeUtils.findByName(root, retry) != null;
    }

    /**
     * The properties of the root {@code modify_metadata} sets, in the order a refusal names them.
     *
     * @return the nine property names (unmodifiable)
     */
    public static List<String> settableProperties()
    {
        return Settable.NAMES;
    }

    /**
     * Whether {@code name} is one of the root's settable properties, in any case.
     *
     * @param name the property name, may be {@code null}
     * @return {@code true} for one of {@link #settableProperties()}
     */
    public static boolean isSettable(String name)
    {
        if (name == null)
        {
            return false;
        }
        for (String settable : Settable.NAMES)
        {
            if (settable.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The properties of an EXTENSION's root {@code modify_metadata} sets: the nine, then the extension's own
     * settings {@code keepMappingToExtendedConfigurationObjectsByIDs}, {@code namePrefix} and
     * {@code configurationExtensionCompatibilityMode}, then the default roles (issue #1169).
     *
     * @return the thirteen property names (unmodifiable)
     */
    public static List<String> extensionSettableProperties()
    {
        List<String> all = new java.util.ArrayList<>(Settable.NAMES);
        all.addAll(ExtensionSettable.NAMES);
        all.addAll(RolesSettable.NAMES);
        return List.copyOf(all);
    }

    /**
     * Whether {@code name} is one of the extension root's own settings that only an extension's root takes,
     * in any case.
     *
     * @param name the property name, may be {@code null}
     * @return {@code true} for one of the three extension-only settings
     */
    public static boolean isExtensionOnly(String name)
    {
        if (name == null)
        {
            return false;
        }
        for (String own : ExtensionSettable.NAMES)
        {
            if (own.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The properties of a NATIVE configuration's root {@code modify_metadata} sets: the nine, then the
     * data lock control mode, compatibility mode and default roles.
     *
     * @return the native property names (unmodifiable)
     */
    public static List<String> nativeSettableProperties()
    {
        List<String> all = new java.util.ArrayList<>(Settable.NAMES);
        all.addAll(NativeSettable.NAMES);
        all.addAll(RolesSettable.NAMES);
        return List.copyOf(all);
    }

    /** What a native root used only on mobile devices still takes: the native list without data lock control mode. */
    private static List<String> mobileOnlySettableProperties()
    {
        List<String> all = new java.util.ArrayList<>(nativeSettableProperties());
        all.remove(NativeSettable.LOCK_MODE);
        return all;
    }

    /**
     * Whether {@code name} is the default roles, which a root of either kind takes, in any case.
     *
     * @param name the property name, may be {@code null}
     * @return {@code true} for {@code defaultRoles}
     */
    public static boolean isRolesSetting(String name)
    {
        if (name == null)
        {
            return false;
        }
        for (String own : RolesSettable.NAMES)
        {
            if (own.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code name} is a setting only a native configuration's root takes, in any case.
     *
     * @param name the property name, may be {@code null}
     * @return {@code true} for a native-only mode
     */
    public static boolean isNativeOnly(String name)
    {
        if (name == null)
        {
            return false;
        }
        for (String own : NativeSettable.NAMES)
        {
            if (own.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code name} is settable on the root of a project of the given kind: the nine on any root, the
     * extension's own settings on an extension's root only, compatibility and data lock control modes on a native
     * configuration's root only, the default roles on either.
     *
     * @param name the property name, may be {@code null}
     * @param extension whether the project is an extension
     * @return {@code true} when {@code modify_metadata} sets it there
     */
    public static boolean isSettable(String name, boolean extension)
    {
        return isSettable(name) || isRolesSetting(name) || extension && isExtensionOnly(name)
            || !extension && isNativeOnly(name);
    }

    /**
     * Whether the configuration is used only on mobile devices: EDT's {@code ConfigurationRule} disables the
     * data lock control mode for it.
     *
     * @param configuration the root, may be {@code null}
     * @return {@code true} for a mobile-device-only configuration
     */
    public static boolean isMobileOnly(Configuration configuration)
    {
        return configuration != null && MdClassUtil.isMobileApplicationUsePurposes(configuration.getUsePurposes());
    }

    /**
     * {@link #isSettable(String, boolean)} for a root that may be a mobile-device-only configuration, whose
     * data lock control mode EDT disables.
     *
     * @param name the property name, may be {@code null}
     * @param extension whether the project is an extension
     * @param mobileOnly whether the configuration is used only on mobile devices
     * @return {@code true} when {@code modify_metadata} sets it there
     */
    public static boolean isSettable(String name, boolean extension, boolean mobileOnly)
    {
        return isSettable(name, extension) && !(mobileOnly && NativeSettable.LOCK_MODE.equalsIgnoreCase(name));
    }

    /**
     * {@link #notSettableMessage(String, boolean)} for a root that may be a mobile-device-only
     * configuration.
     *
     * @param name the refused property name
     * @param extension whether the project is an extension
     * @param mobileOnly whether the configuration is used only on mobile devices
     * @return the actionable message
     */
    public static String notSettableMessage(String name, boolean extension, boolean mobileOnly)
    {
        if (!extension && mobileOnly && NativeSettable.LOCK_MODE.equalsIgnoreCase(name))
        {
            return "'" + name + "' is not settable on this configuration root: EDT disables this property for a " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration used only on mobile devices (usePurposes). Settable there: " //$NON-NLS-1$
                + String.join(", ", mobileOnlySettableProperties()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return notSettableMessage(name, extension);
    }

    /**
     * The refusal of a property the root of a project of the given kind does not take: for an extension the
     * thirteen it takes, for another project the reason an extension-only setting is not there.
     *
     * @param name the refused property name
     * @param extension whether the project is an extension
     * @return the actionable message
     */
    public static String notSettableMessage(String name, boolean extension)
    {
        if (extension && NativeSettable.LOCK_MODE.equalsIgnoreCase(name))
        {
            return "'" + name + "' is a setting of a configuration, and this project is an extension. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Settable on an extension's root: " + String.join(", ", extensionSettableProperties()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (extension)
        {
            return "'" + name + "' is not settable on the configuration root ('" + FQN + "') through " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "modify_metadata. Settable on an extension's root: " //$NON-NLS-1$
                + String.join(", ", extensionSettableProperties()) + ". The control state of an adopted " //$NON-NLS-1$ //$NON-NLS-2$
                + "property (compatibilityMode, interfaceCompatibilityMode, defaultLanguage, ...) is set with " //$NON-NLS-1$
                + "{name, state: None|Checked|Extended|Notify}. The root's name, the other properties that " //$NON-NLS-1$
                + "change how the configuration behaves, its object collections and configurationExtensionPurpose " //$NON-NLS-1$
                + "are changed in EDT."; //$NON-NLS-1$
        }
        if (isExtensionOnly(name))
        {
            return "'" + name + "' is a setting of an extension, and this project is not an extension. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Settable on a configuration root: " + String.join(", ", nativeSettableProperties()) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return notSettableMessage(name);
    }

    /**
     * The refusal of a property the root does not take through {@code modify_metadata}.
     *
     * @param name the refused property name
     * @return the actionable message: what is settable, and what stays with EDT
     */
    public static String notSettableMessage(String name)
    {
        return "'" + name + "' is not settable on the configuration root ('" + FQN + "') through " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "modify_metadata. Settable there: " + String.join(", ", nativeSettableProperties()) + ". The root's " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "name, script variant, default language, run and interface modes and object collections " //$NON-NLS-1$
            + "are changed in EDT. Extension settings belong to the extension project."; //$NON-NLS-1$
    }

    /** Read each project's own configuration in its own transaction after the base write. */
    public static List<String> compatibilityWarnings(IProject base)
    {
        List<IProject> extensions = ProjectStateChecker.cascadeParticipants(base);
        if (extensions.isEmpty()) { return List.of(); }
        Modes current = readModes(base);
        if (current == null || current.mode == null)
        {
            return List.of("Could not verify compatibilityMode against open extensions. Check the projects in EDT.");
        }
        List<String> warnings = new java.util.ArrayList<>();
        for (IProject project : extensions)
        {
            Modes extension = readModes(project);
            if (extension == null)
            {
                warnings.add("Could not check compatibilityMode for extension '" + project.getName() + "'.");
            }
            else
            {
                warnings.addAll(extension.warnings(project.getName(), current.mode));
            }
        }
        return warnings;
    }

    private static Modes readModes(IProject project)
    {
        try
        {
            var model = BmModelResolver.resolve(project);
            if (!model.isAvailable()) { return null; }
            return BmTransactions.read(model.getModel(), "Check configuration compatibility", (tx, monitor) ->
                tx.getTopObjectByFqn(FQN) instanceof Configuration root ? Modes.of(root) : null);
        }
        catch (RuntimeException e)
        {
            // An extension can close during discovery. Preserve the committed write and flag the missing check.
            return null;
        }
    }

    record Modes(CompatibilityMode mode, boolean checked, CompatibilityMode own)
    {
        static Modes of(Configuration root)
        {
            boolean checked = root.getExtension() instanceof ConfigurationExtension block
                && block.getCompatibilityMode() == MdPropertyState.CHECKED;
            return new Modes(root.getCompatibilityMode(), checked, root.getConfigurationExtensionCompatibilityMode());
        }

        List<String> warnings(String project, CompatibilityMode base)
        {
            String prefix = "Extension '" + project + "': ";
            List<String> warnings = new java.util.ArrayList<>();
            if (checked && mode != base)
            {
                warnings.add(prefix + "Checked compatibilityMode " + mode + " differs from the base " + base
                    + ". Refresh the controlled value with state Checked on the extension root.");
            }
            if (own != null && own.getValue() > base.getValue())
            {
                warnings.add(prefix + "configurationExtensionCompatibilityMode " + own
                    + " exceeds the base compatibilityMode " + base + ". Review the extension's own mode.");
            }
            return warnings;
        }
    }

    /** Why an external-objects project has no root to address; says only what the scope knows. */
    private static String externalObjectsRefusal(MetadataScope scope)
    {
        IProject project = scope.project();
        String subject = project == null ? "This is an external-objects project" //$NON-NLS-1$
            : "Project '" + project.getName() + "' is an external-objects project"; //$NON-NLS-1$ //$NON-NLS-2$
        String base = scope.baseProjectName();
        String linked;
        if (base != null)
        {
            linked = " (it is linked to the configuration project '" + base + "')"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            linked = scope.configuration() != null ? " (it is linked to a base configuration)" : ""; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String where = base != null ? "in that configuration project" //$NON-NLS-1$
            : "in a configuration or extension project"; //$NON-NLS-1$
        return subject + ": it has no configuration root of its own" + linked + ". Address '" + FQN + "' " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + where + "."; //$NON-NLS-1$
    }

    /**
     * EDT's BmConfigurationCompatibilityModeModel keeps the stored mode in the combo even for a
     * legacy project. Other choices range from 8.3.6 through the project's Runtime-Version.
     * Without a known runtime the caller cannot safely choose a new mode.
     */
    public static List<String> compatibilityModes(Configuration config, Version runtime)
    {
        CompatibilityMode maximum = runtime == null ? null
            : MdClassUtil.getCompatibilityMode(runtime.getMajor(), runtime.getMinor(), runtime.getMicro());
        if (maximum == null)
        {
            return List.of();
        }
        CompatibilityMode current = config.getCompatibilityMode();
        return CompatibilityMode.VALUES.stream()
            .filter(mode -> mode == current || (mode.getValue() >= CompatibilityMode.VERSION8_36_VALUE
                && mode.getValue() <= maximum.getValue()))
            .map(CompatibilityMode::getLiteral).toList();
    }
}
