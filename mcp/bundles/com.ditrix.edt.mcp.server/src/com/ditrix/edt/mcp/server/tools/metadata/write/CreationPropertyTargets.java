/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Props;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.DcsMainSchemaOwner;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Classifies metadata paths and validates the main schema of a new report template. */
public final class CreationPropertyTargets
{
    private CreationPropertyTargets() {}

    /**
     * Validates {@code setAsDefault} on a template create (issue #919) before any BM work and implies its
     * type: the new template becomes the main data composition schema of its Report / ExternalReport, as
     * EDT's report DCS wizard does, so it must be a DataCompositionSchema template ({@code templateType}
     * defaults to it). An adopted report keeps its main DCS out of the extension's {@code .mdo} unless the
     * extension marks the property, and that refusal is EDT's own rule ({@link AdoptedPropertyRouter}).
     * Non-template creates ignore {@code setAsDefault}. Runs in the create preparation read.
     *
     * @return the refusal JSON, or {@code null} when the create may proceed
     */
    public static String prepareMainSchema(EObject owner, EClass createClass, String normFqn, Props props,
        IProject project, Version version)
    {
        if (!props.setAsDefault || createClass == null
            || !MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(createClass))
        {
            return null;
        }
        if (!DcsMainSchemaOwner.supports(owner))
        {
            return ToolResult.error("setAsDefault on a template makes it the main data composition schema of " //$NON-NLS-1$
                + "its report, so it applies only to 'Report.<Name>.Template.<Template>' or " //$NON-NLS-1$
                + "'ExternalReport.<Name>.Template.<Template>'; '" + normFqn + "' is not one. Omit setAsDefault. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Nothing was created.").toJson(); //$NON-NLS-1$
        }
        if (props.templateType == null)
        {
            props.templateType = TemplateType.DATA_COMPOSITION_SCHEMA;
        }
        else if (props.templateType != TemplateType.DATA_COMPOSITION_SCHEMA)
        {
            return ToolResult.error("setAsDefault makes '" + normFqn + "' the report's main data composition " //$NON-NLS-1$ //$NON-NLS-2$
                + "schema, which must be a DataCompositionSchema template, not " + props.templateType.getLiteral() //$NON-NLS-1$
                + ". Pass templateType DataCompositionSchema (or omit it), or omit setAsDefault. Nothing was " //$NON-NLS-1$
                + "created.").toJson(); //$NON-NLS-1$
        }
        String ownerFqn = normFqn.substring(0, normFqn.lastIndexOf('.', normFqn.lastIndexOf('.') - 1));
        return AdoptedPropertyRouter.refusalIfDropped((MdObject)owner, DcsMainSchemaOwner.feature(owner),
            MetadataTypeUtils.toCanonicalEnglishFqn(ownerFqn), project, version);
    }

    /**
     * Whether a create of {@code fqn} takes modify_metadata's properties: a subsystem, a ScheduledJob, or an
     * HTTPService URLTemplate or its Method.
     */
    public static boolean takesWriterProperties(String fqn)
    {
        return writerClass(fqn) != null;
    }

    /**
     * The kind whose modify_metadata rules a create of {@code fqn} takes its properties by, in either language:
     * a subsystem (top-level or nested), a top-level ScheduledJob, an HTTPService URLTemplate
     * ({@code HTTPService.S.URLTemplate.T}) or its Method ({@code HTTPService.S.URLTemplate.T.Method.M});
     * {@code null} for any other address.
     */
    public static EClass writerClass(String fqn)
    {
        if (SubsystemUtils.parseSubsystemPath(fqn) != null)
        {
            return MdClassPackage.Literals.SUBSYSTEM;
        }
        if (isScheduledJobFqn(fqn))
        {
            return MdClassPackage.Literals.SCHEDULED_JOB;
        }
        return httpWriterClass(fqn);
    }

    private static EClass httpWriterClass(String fqn)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        if (canonical == null)
        {
            return null;
        }
        String[] parts = canonical.split("\\."); //$NON-NLS-1$
        if (parts.length < 4 || !"HTTPService".equals(parts[0]) || !"URLTemplate".equals(parts[2])) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        if (parts.length == 4)
        {
            return MdClassPackage.Literals.URL_TEMPLATE;
        }
        return parts.length == 6 && "Method".equals(parts[4]) ? MdClassPackage.Literals.METHOD : null; //$NON-NLS-1$
    }

    /** Whether {@code fqn} addresses a top-level ScheduledJob, in either language. */
    public static boolean isScheduledJobFqn(String fqn)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        if (canonical == null)
        {
            return false;
        }
        String[] parts = canonical.split("\\."); //$NON-NLS-1$
        return parts.length == 2 && "ScheduledJob".equals(parts[0]); //$NON-NLS-1$
    }
}
