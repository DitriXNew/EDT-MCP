/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.List;
import java.util.Locale;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.google.gson.JsonObject;

/** Parses supported properties and prepares the metadata-specific changes before writing. */
public final class CreationProperties
{
    private static final String COMMENT = "comment"; //$NON-NLS-1$

    private CreationProperties() {}

    /**
     * The properties a create decides itself, so the {@code properties} of a create never set them: the Name
     * is the address's last segment, the parent is the address's chain, and identity and belonging are the
     * new object's own (issue #930).
     */
    private static final List<EStructuralFeature> CREATE_DECIDES = List.of(MdClassPackage.Literals.MD_OBJECT__NAME,
        MdClassPackage.Literals.MD_OBJECT__UUID, MdClassPackage.Literals.MD_OBJECT__OBJECT_BELONGING,
        MdClassPackage.Literals.MD_OBJECT__EXTENDED_CONFIGURATION_OBJECT, MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS,
        MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM);

    /**
     * Prepares the properties a SUBSYSTEM takes at creation beyond synonym / comment
     * ({@link Props#writerProperties}) by modify_metadata's own rules ({@link MetadataPropertyApplier#prepareForCreate}),
     * into {@link Props#writerChanges}, which the creating transaction applies after the factory defaults - so
     * a new subsystem gets, for instance, {@code includeInCommandInterface=false} in the same write that
     * creates it (issue #930). What the create decides itself ({@link #CREATE_DECIDES}) is refused. Runs in
     * the create preparation, before anything is written. Package-visible for tests.
     *
     * @param project the project (may be {@code null} in tests)
     * @param scope its resolution root
     * @param config its configuration
     * @param version its platform version, or {@code null}
     * @param eClass the kind being created
     * @param props the parsed properties; {@link Props#writerChanges} is refilled
     * @param normReport the yo-normalization report of the call
     * @param isExtensionProject whether the project is an extension
     * @return the refusal JSON, or {@code null} when every property validated
     */
    static String prepareWriterChanges(IProject project, MetadataScope scope, Configuration config, Version version, // NOSONAR the modify preparation's context, passed through as is
        EClass eClass, Props props, MdNameNormalizer.Report normReport, boolean isExtensionProject)
    {
        props.writerChanges.clear();
        if (props.writerProperties.isEmpty())
        {
            return null;
        }
        for (JsonObject prop : props.writerProperties)
        {
            String name = CreateMetadataService.asString(prop.get("name")); //$NON-NLS-1$
            for (EStructuralFeature decided : CREATE_DECIDES)
            {
                if (decided.getEContainingClass().isSuperTypeOf(eClass) && decided.getName().equalsIgnoreCase(name))
                {
                    return ToolResult.error("Property '" + name + "' cannot be set at creation: create_metadata " //$NON-NLS-1$ //$NON-NLS-2$
                        + "decides it - the Name is the FQN's last segment, a nested subsystem's parent is " //$NON-NLS-1$
                        + "its chain, and the identity and belonging are the new object's own. Remove it. " //$NON-NLS-1$
                        + "Nothing was created.").toJson(); //$NON-NLS-1$
                }
            }
        }
        MdObject prototype = (MdObject)MdClassFactory.eINSTANCE.create(eClass);
        String error = MetadataPropertyApplier.prepareForCreate(project, scope, config, version, prototype,
            props.writerProperties, props.writerChanges, normReport, isExtensionProject);
        if (error != null)
        {
            props.writerChanges.clear();
        }
        return error;
    }

    /**
     * Parses the {@code properties} array into the supported {@link Props}. Returns a JSON error
     * string when a property is malformed or unsupported, or {@code null} on success. With
     * {@code writerAccepted} - a subsystem create - a property create_metadata does not apply itself is
     * kept for modify_metadata's rules ({@link Props#writerProperties}, {@link #prepareWriterChanges});
     * otherwise it is refused by name (issue #930).
     */
    static String parseProperties(List<JsonObject> properties, Props out,
        MdNameNormalizer.Report normReport, boolean writerAccepted)
    {
        for (JsonObject prop : properties)
        {
            String name = CreateMetadataService.asString(prop.get("name")); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                return ToolResult.error(ERR_PROPERTY_NEEDS_NAME).toJson();
            }
            String value = CreateMetadataService.asString(prop.get(KEY_VALUE));
            String lower = name.toLowerCase(Locale.ROOT);
            if ((KEY_SYNONYM.equals(lower) || COMMENT.equals(lower)) && value == null)
            {
                // An absent, null, object or array value reads as no text at all, and the object was created
                // without the synonym / comment the call asked for - refused instead (#930 review).
                return ToolResult.error(ERR_PROPERTY_PREFIX + name + "' needs a text value, e.g. {name: '" + name //$NON-NLS-1$
                    + "', value: 'Goods'}; an absent, null, object or array value has no text to write. " //$NON-NLS-1$
                    + "Nothing was created.").toJson(); //$NON-NLS-1$
            }
            String error = applyCreateProperty(prop, name, value, out, normReport, writerAccepted);
            if (error != null) return error;
        }
        return null;
    }

    private static String applyCreateProperty(JsonObject prop, String name, String value, Props out,
        MdNameNormalizer.Report normReport, boolean writerAccepted)
    {
        switch (name.toLowerCase(Locale.ROOT))
        {
            case KEY_SYNONYM:
                out.synonym = normReport.apply(KEY_SYNONYM, value);
                out.language = CreateMetadataService.asString(prop.get(KEY_LANGUAGE));
                break;
            case COMMENT:
                out.comment = normReport.apply(COMMENT, value);
                break;
            case "templatetype": //$NON-NLS-1$
                out.templateType = TemplateContentSupport.resolveType(value);
                String typeError = TemplateContentSupport.unsupportedTypeError(out.templateType, value);
                if (typeError != null)
                {
                    return typeError;
                }
                break;
            default:
                if (writerAccepted)
                {
                    out.writerProperties.add(prop);
                    break;
                }
                return ToolResult.error(ERR_PROPERTY_PREFIX + name + "' is not supported yet in " //$NON-NLS-1$
                    + "create_metadata. This version applies synonym, comment, and templateType on templates. Set other " //$NON-NLS-1$
                    + "properties (including type) via modify_metadata." //$NON-NLS-1$
                    + (out.templateTarget ? templateTypeHint(name) : "")).toJson(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * For a refused 'type': a TEMPLATE's content type is not set afterwards but at creation, through
     * 'templateType' (issue #919: following "set type via modify_metadata" cost a second call).
     */
    public static boolean isTemplateFqn(String fqn)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        if (canonical == null)
        {
            return false;
        }
        String[] parts = canonical.split("\\."); //$NON-NLS-1$
        return parts.length >= 2 && ("CommonTemplate".equals(parts[0]) //$NON-NLS-1$
            || "Template".equals(parts[parts.length - 2])); //$NON-NLS-1$
    }

    public static String templateTypeHint(String refusedName)
    {
        return "type".equalsIgnoreCase(refusedName) //$NON-NLS-1$
            ? " A template's content type is not 'type': create it with properties:[{name:'templateType', " //$NON-NLS-1$
                + "value:'DataCompositionSchema'}] (or TextDocument / SpreadsheetDocument), and add setAsDefault=true " //$NON-NLS-1$
                + "to make a report template the report's main data composition schema." //$NON-NLS-1$
            : ""; //$NON-NLS-1$
    }
}
