/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.AdoptedTypeCell;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.ExcludedCommandsSupport;
import com.ditrix.edt.mcp.server.utils.FieldListSupport;
import com.ditrix.edt.mcp.server.utils.FormItemExtInfo;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.Pagination;

/** Formats assignable properties, admitted values and default state. */
public final class AssignableProperties
{
    private AssignableProperties()
    {
    }

    /**
     * Renders a node's ASSIGNABLE-property schema as a Markdown table: per property its value kind,
     * current value, and (for an enum) the allowed values. This is the discovery view for
     * modify_metadata - it lists exactly what can be set and the valid enum literals. The shared
     * {@link MarkdownUtils} builder escapes every cell.
     * <p>
     * Widened to any {@link EObject} so it also serves a FORM MEMBER: for a form element the table is
     * the element's own assignable features UNION its {@code extInfo}'s layout properties (the general
     * reflective extInfo path, issue #235). A plain mdclass object has no {@code extInfo}
     * ({@link FormItemExtInfo#resolveExtInfoEClass} returns {@code null}), so it takes the
     * single-argument introspection and its output is byte-identical - the mdclass assignable view is
     * unchanged.
     *
     * @param fqn the (normalized) FQN, for the section heading
     * @param obj the resolved node (a top object, an mdclass member, or a form member)
     * @return the Markdown section
     */
    public static String formatAssignable(String fqn, EObject obj)
    {
        return formatAssignableSection("## Assignable properties: ", fqn, obj); //$NON-NLS-1$
    }

    /** The Allowed cell of an extension root's defaultRoles row while its control state is None (issue #1169). */
    static final String DEFAULT_ROLES_STATE_NOTE = "state must be Extended/Checked/Notify"; //$NON-NLS-1$

    /** A form member's properties that differ from the model default, for its own read. */
    static FormStructureReader.Table setPropertiesTable(EObject member)
    {
        EObject extInfo = matchingExtInfo(member);
        List<String> rows = new ArrayList<>();
        for (MetadataPropertyIntrospector.PropertyInfo p : properties(member, null, extInfo, null))
        {
            if (p.currentValue != null && !p.currentValue.isBlank() && !"[]".equals(p.currentValue) //$NON-NLS-1$
                && PropertyState.isSet(p.onExtInfo ? extInfo : member, p.feature))
            {
                rows.add(MarkdownUtils.tableRow(p.name, p.currentValue));
            }
        }
        return new FormStructureReader.Table("Properties", //$NON-NLS-1$
            rows.isEmpty() ? "" : MarkdownUtils.tableHeader("Property", "Value"), rows, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "\n_(only those set; assignable:true lists every settable property)_\n\n"); //$NON-NLS-1$
    }

    /** The live extInfo of a form element, unless a changed type left it stale (then {@code null}). */
    private static EObject matchingExtInfo(EObject obj)
    {
        EObject live = FormItemExtInfo.extInfoInstance(obj);
        EClass byType = FormItemExtInfo.resolveExtInfoEClass(obj);
        return live != null && byType != null && live.eClass().getName().equals(byType.getName()) ? live : null;
    }

    /** Renders the separately-labeled content-root section appended for a common form. */
    public static String formatFormContentRootAssignable(String fqn, EObject obj)
    {
        return formatAssignableSection("## Form content root assignable properties: ", fqn, obj); //$NON-NLS-1$
    }

    /**
     * Renders the configuration ROOT's assignable section (issue #741) under its canonical address: the
     * shared table, which for a {@link Configuration} lists only the properties {@code modify_metadata}
     * sets on the root, then the sentence that says what else reads the root - no more than
     * {@code get_configuration_properties} renders (its name, behaviour settings and languages, not every
     * other property).
     *
     * @param config the project's own configuration
     * @return the Markdown section
     */
    public static String formatConfigurationRootAssignable(Configuration config)
    {
        return formatConfigurationRootAssignable(config, false);
    }

    /**
     * The root's assignable section for a project of the given kind: an extension's root also offers its own
     * settings (issue #1062).
     *
     * @param config the project's own configuration
     * @param extension whether the project is an extension
     * @return the Markdown section
     */
    public static String formatConfigurationRootAssignable(Configuration config, boolean extension)
    {
        return formatConfigurationRootAssignable(config, extension, null);
    }

    /**
     * The root's assignable section, with compatibilityMode choices bounded by the project's runtime (#1242).
     *
     * @param config the project's own configuration
     * @param extension whether the project is an extension
     * @param runtime the project's runtime version, or {@code null} when unknown
     * @return the Markdown section
     */
    public static String formatConfigurationRootAssignable(Configuration config, boolean extension, Version runtime)
    {
        return formatAssignableSection("## Assignable properties: ", ConfigurationRoot.FQN, config, null, //$NON-NLS-1$
            name -> ConfigurationRoot.isSettable(name, extension, ConfigurationRoot.isMobileOnly(config)), runtime)
            + "\nOnly these properties of the " //$NON-NLS-1$
            + "configuration root are settable; get_configuration_properties also reads its name, behaviour " //$NON-NLS-1$
            + "settings and languages.\n"; //$NON-NLS-1$
    }

    /** Shared table body; callers supply the heading that identifies the represented surface. */
    static String formatAssignableSection(String heading, String fqn, EObject obj)
    {
        return formatAssignableSection(heading, fqn, obj, null);
    }

    static String formatAssignableSection(String heading, String fqn, EObject obj, IProject project)
    {
        return formatAssignableSection(heading, fqn, obj, project, null);
    }

    /**
     * The shared table, listing only the properties {@code admit} accepts when it is given - for a plain object
     * (no extInfo, not the configuration root); {@code null} lists every assignable property.
     */
    static String formatAssignableSection(String heading, String fqn, EObject obj, IProject project,
        java.util.function.Predicate<String> admit)
    {
        return formatAssignableSection(heading, fqn, obj, project, admit, null);
    }

    static String formatAssignableSection(String heading, String fqn, EObject obj, IProject project,
        java.util.function.Predicate<String> admit, Version runtime)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(heading).append(fqn).append("\n\n"); //$NON-NLS-1$
        sb.append("Set these with `modify_metadata`. For an ENUM property the value must be one of " //$NON-NLS-1$
            + "the listed Allowed values; a FIELD_LIST property takes a JSON array of the listed field " //$NON-NLS-1$
            + "addresses (at most " + FieldListSupport.MAX_LISTED + " are listed, then the rest is " //$NON-NLS-1$ //$NON-NLS-2$
            + "counted).\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Property", "Kind", "Current", "Allowed values")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // A form element additionally exposes the assignable properties nested in its <extInfo> (e.g. a
        // UsualGroup's group / united layout props). When it carries a LIVE extInfo instance (the common
        // designer-authored case) render those props off that instance, so their Current column shows the
        // SET values just like the direct features do; fall back to the EClass-only listing (kind +
        // allowed values, no Current) when the <extInfo> slot is empty, and to the single-arg
        // introspection for a plain mdclass object (no extInfo - byte-identical, mdclass view unchanged).
        EClass extInfoEClass = FormItemExtInfo.resolveExtInfoEClass(obj); // type-authoritative
        // Read Current values off the live instance ONLY when it MATCHES the type-derived class. A form
        // group whose `type` was changed carries a STALE extInfo (class != the type-derived one); list the
        // NEW type's props (kind + allowed, no Current) rather than the stale instance's, so the assignable
        // view stays consistent with the group's current type (#235 review).
        EObject liveExtInfo = matchingExtInfo(obj);
        var props = properties(obj, admit, liveExtInfo, extInfoEClass);
        List<String> atDefault = new ArrayList<>();
        appendProperties(sb, project, obj, liveExtInfo, props, atDefault, runtime);
        if (!atDefault.isEmpty())
        {
            // Kept out of the Current cell: Current is a value the caller may send back to modify_metadata, so a
            // hint would corrupt it (the derived bar visible is a value, not a stored default).
            sb.append("\nAt the model default (not written to the source file): ") //$NON-NLS-1$
                .append(String.join(", ", atDefault)).append(".\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (FormStructureReader.isAutoCommandBar(obj))
        {
            sb.append("\nThe platform does not use the command bar's own visible/enabled; the owner (the form or " //$NON-NLS-1$
                + "the table) decides whether the bar is shown. Current for visible is derived from the owner, " //$NON-NLS-1$
                + "as the EDT form editor does: false when the owner hides the bar (commandBarLocation is None " //$NON-NLS-1$
                + "on the Taxi interface or in an older project, showCommandBar is false on the 8.5 interface) " //$NON-NLS-1$
                + "and the bar is the designer default (horizontalAlign Left, autoFill on); enabled is shown as " //$NON-NLS-1$
                + "stored, or the model default. Setting visible or enabled on the bar changes nothing; set " //$NON-NLS-1$
                + "commandBarLocation (Taxi) or showCommandBar (8.5 interface) on the owner instead.\n"); //$NON-NLS-1$
        }
        return sb.toString();
    }

    private static Iterable<MetadataPropertyIntrospector.PropertyInfo> properties(EObject obj,
        java.util.function.Predicate<String> admit, EObject liveExtInfo, EClass extInfoEClass)
    {
        if (liveExtInfo != null)
        {
            return MetadataPropertyIntrospector.introspect(obj, liveExtInfo);
        }
        else if (extInfoEClass != null)
        {
            return MetadataPropertyIntrospector.introspect(obj, extInfoEClass);
        }
        else if (obj instanceof Configuration)
        {
            // The configuration root offers only what modify_metadata sets on it (issue #741), and its
            // collections - every top object of the configuration - are never read for the table.
            return MetadataPropertyIntrospector.introspectOnly(obj,
                admit != null ? admit : ConfigurationRoot::isSettable);
        }
        else
        {
            return admit == null ? MetadataPropertyIntrospector.introspect(obj)
                : MetadataPropertyIntrospector.introspectOnly(obj, admit);
        }
    }

    private static void appendProperties(StringBuilder sb, IProject project, EObject obj, EObject liveExtInfo,
        Iterable<MetadataPropertyIntrospector.PropertyInfo> props, List<String> atDefault, Version runtime)
    {
        for (MetadataPropertyIntrospector.PropertyInfo p : props)
        {
            if (obj.eClass().getEPackage() == com._1c.g5.v8.dt.form.model.FormPackage.eINSTANCE
                && FormItemExtInfo.isAllocatedId(p.name))
            {
                continue;
            }
            if (PropertyState.isAutoCommandBarVisibleProperty(obj, p))
            {
                // The bar's own flag is not used by the platform: its owner decides (issue #1136).
                String shown = String.valueOf(FormStructureReader.isAutoCommandBarShown(obj));
                sb.append(MarkdownUtils.tableRow(p.name, p.valueKind.toString(), shown,
                    p.allowedValues.isEmpty() ? null : String.join(", ", p.allowedValues))); //$NON-NLS-1$
                continue;
            }
            if (p.currentValue != null && !p.currentValue.isBlank() && !"[]".equals(p.currentValue) //$NON-NLS-1$
                && !PropertyState.isSet(p.onExtInfo ? liveExtInfo : obj, p.feature))
            {
                atDefault.add(p.name);
            }
            String allowed = allowedValues(obj, p, runtime);
            boolean controlledType = p.feature == MdClassPackage.Literals.BASIC_FEATURE__TYPE
                || p.feature == MdClassPackage.Literals.BASIC_COMMAND__COMMAND_PARAMETER_TYPE;
            String current = controlledType
                ? AdoptedTypeCell.render(obj, p.feature, p.currentValue, project) : wireValue(p);
            sb.append(MarkdownUtils.tableRow(p.name, p.valueKind.toString(), current, allowed));
        }
    }

    private static String allowedValues(EObject obj, MetadataPropertyIntrospector.PropertyInfo p, Version runtime)
    {
        // A field list offers every lockable field of the object for data locking - several KB on an
        // ERP-size document - so its Allowed cell is bounded (issue #740), as are form commands.
        if (p.feature == MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE_TYPE)
        {
            return TemplateContentSupport.RETYPE_TARGETS;
        }
        String allowed;
        if (p.allowedValues.isEmpty())
        {
            allowed = null;
        }
        else if (p.valueKind == MetadataPropertyIntrospector.ValueKind.FIELD_LIST)
        {
            allowed = Pagination.boundedListing(p.allowedValues, FieldListSupport.MAX_LISTED);
        }
        else if (p.valueKind == MetadataPropertyIntrospector.ValueKind.EXCLUDED_COMMANDS)
        {
            allowed = Pagination.boundedListing(p.allowedValues, ExcludedCommandsSupport.MAX_LISTED);
        }
        else
        {
            allowed = String.join(", ", p.allowedValues); //$NON-NLS-1$
        }
        if (obj instanceof Configuration config && p.feature == MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE)
        {
            List<String> modes = ConfigurationRoot.compatibilityModes(config, runtime);
            allowed = modes.isEmpty() ? "Runtime-Version unavailable" : String.join(", ", modes);
        }
        if (obj instanceof Configuration && p.feature == MdClassPackage.Literals.CONFIGURATION__DEFAULT_ROLES
            && AdoptedPropertyRouter.wouldDrop(obj, p.feature))
        {
            // Issue #1169: an extension root whose defaultRoles state is None refuses the write (EDT's writer
            // would drop the value), so the row says what to do first; the Current cell stays a pure value.
            allowed = DEFAULT_ROLES_STATE_NOTE;
        }
        return allowed;
    }

    private static String wireValue(MetadataPropertyIntrospector.PropertyInfo property)
    {
        if (property.readFailed)
        {
            return "[unreadable]";
        }
        if (property.valueKind == MetadataPropertyIntrospector.ValueKind.MANY_REFERENCE
            && property.collectionItems != null)
        {
            var addresses = new com.google.gson.JsonArray();
            property.collectionItems.forEach(item -> addresses.add(item.identity()));
            return addresses.toString();
        }
        if (property.valueKind == MetadataPropertyIntrospector.ValueKind.REFERENCE
            && property.currentValue != null
            && !property.valueIdentity.startsWith("StandardCommandGroup."))
        {
            return property.valueIdentity;
        }
        return property.currentValue;
    }
}
