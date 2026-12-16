/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFeatureExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionPackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Level;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;

/** Determines which property states are available on this owner and runtime version. */
final class AdoptedPropertyRules
{
    private AdoptedPropertyRules()
    {
    }

    /** {@link AdoptedPropertyRouter#refusalIfDropped(MdObject, EStructuralFeature, String, IProject, Version)} against {@code env}. */
    static String refusalIfDropped(MdObject target, EStructuralFeature feature, String fqn, IProject project,
        Version version, Environment env)
    {
        if (feature == null || !AdoptedStatePolicy.wouldDrop(target, feature))
        {
            return null;
        }
        return ToolResult.error(droppedRefusal(target, feature, fqn, project, version, env)).toJson();
    }

    /**
     * The refusal of a type of an adopted object other than a defined type's {@code type} (and an event
     * subscription's {@code source}), worded by what EDT offers for it at the extension's platform version
     * ({@link com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider#getPropertyTypes}): a multi-state type (8.3.18 and later; a command's
     * parameter type from 8.3.25) lives in the object's type extension, which EDT's type-extension editor
     * changes - unless that editor only checks the types of this owner ({@link AdoptedStatePolicy#levelOf}); a checkable one
     * (below that) can only be checked against the base; with none an extension cannot change it. When that
     * cannot be told - the version is not known yet, or the service is missing - the refusal claims nothing
     * about the platform.
     */
    static String otherTypeRefusal(Request request, EStructuralFeature feature, Environment env)
    {
        return otherTypeRefusal(request, feature, env.baseProjectName(request.project),
            availableTypes(request, feature, env));
    }

    static String otherTypeRefusal(Request request, EStructuralFeature feature, String base,
        Collection<MdPropertyType> types)
    {
        String property = feature.getName();
        Version version = request.version;
        String head = "'" + property + "' of " + request.fqn + " was not written: " + request.fqn + " is adopted from the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "base configuration" + AdoptedWriteRefusals.named(base) + ", and "; //$NON-NLS-1$ //$NON-NLS-2$
        String way;
        if (canRefresh(request, feature, types))
        {
            way = "modify_metadata accepts 'fromBase' as the type value to refresh the controlled type. "
                + "For a different type, change it in the base configuration" + AdoptedWriteRefusals.named(base)
                + " or use EDT's editor for the adopted object.";
        }
        else if (types == null)
        {
            way = "modify_metadata writes the type of an adopted object only for a defined type's 'type' or "
                + "a command's 'commandParameterType' (and " //$NON-NLS-1$
                + "changes an adopted event subscription's 'source'). Change it in the base configuration" //$NON-NLS-1$
                + AdoptedWriteRefusals.named(base) + ", or in EDT's editors of the adopted object where EDT lets an extension change it."; //$NON-NLS-1$
        }
        else if (types.contains(MdPropertyType.MULTI_STATE)
            && AdoptedStatePolicy.levelOf(request.target.eClass(), version) == Level.CAN_EXTEND)
        {
            way = "EDT changes an adopted object's type only in its type extension, which modify_metadata writes " //$NON-NLS-1$
                + "for an adopted defined type's 'type' or a command's 'commandParameterType' "
                + "(and changes an adopted event subscription's " //$NON-NLS-1$
                + "'source'). Change it in EDT's type-extension editor of the adopted object, or in the base " //$NON-NLS-1$
                + "configuration" + AdoptedWriteRefusals.named(base) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (types.contains(MdPropertyType.MULTI_STATE) || types.contains(MdPropertyType.CHECKABLE)
            || types.contains(MdPropertyType.CHECKABLE_OR_NOTIFY))
        {
            way = "an extension for platform " + version + " can only check '" + property + "' against the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "configuration, not change it; change it in the base configuration" + AdoptedWriteRefusals.named(base) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            way = "an extension for platform " + version + " cannot change '" + property //$NON-NLS-1$ //$NON-NLS-2$
                + "'; change it in the base configuration" + AdoptedWriteRefusals.named(base) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return head + way + AdoptedWriteRefusals.NOTHING_CHANGED;
    }

    static boolean canRefresh(Request request, EStructuralFeature feature, Collection<MdPropertyType> types)
    {
        return feature == AdoptedPropertyRouter.BASIC_FEATURE_TYPE && types != null && (types.contains(MdPropertyType.MULTI_STATE)
            || types.contains(MdPropertyType.CHECKABLE) && AdoptedStatePolicy.stateOf(request.target, feature) == MdPropertyState.CHECKED);
    }

    static Collection<MdPropertyType> availableTypes(Request request, EStructuralFeature feature, Environment env)
    {
        Version version = request.version;
        if (version == null)
        {
            return null;
        }
        return feature == AdoptedPropertyRouter.BASIC_FEATURE_TYPE
            ? basicFeaturePropertyTypes(request.target, version, env) : env.propertyTypes(request.target, feature, version);
    }

    static Collection<MdPropertyType> basicFeaturePropertyTypes(MdObject target, Version version, Environment env)
    {
        if (version.isGreaterThan(Version.V8_3_17) && target.getExtension() instanceof BasicFeatureExtension block)
        {
            var types = env.propertyTypes(block, MdClassExtensionPackage.Literals.BASIC_FEATURE_EXTENSION__TYPE_EXTENSION,
                version);
            if (types == null || !types.isEmpty())
            {
                return types;
            }
        }
        return env.propertyTypes(target, AdoptedPropertyRouter.BASIC_FEATURE_TYPE, version);
    }

    /**
     * The refusal of a write EDT's {@code .mdo} writer would drop, worded by the extension states EDT offers
     * for the property at the extension's platform version: none (the platform does not let an extension
     * change it), only checkable ones (an extension can only check it), or an extensible one (EDT's editor can
     * mark it Extended).
     */
    static String droppedRefusal(MdObject target, EStructuralFeature feature, String fqn, IProject project,
        Version version, Environment env)
    {
        String base = env.baseProjectName(project);
        String property = feature.getName();
        String head = "'" + property + "' of " + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "configuration" + AdoptedWriteRefusals.named(base) + ", and EDT writes a property of an adopted object to the extension's " //$NON-NLS-1$ //$NON-NLS-2$
            + ".mdo only when the extension marks it - the extension state of '" + property + "' is None, so EDT " //$NON-NLS-1$ //$NON-NLS-2$
            + "would leave the value out and the file would not change. "; //$NON-NLS-1$
        Collection<MdPropertyType> types = version == null ? null : env.propertyTypes(target, feature, version);
        String way;
        if (types == null)
        {
            way = "Change it in the base configuration" + AdoptedWriteRefusals.named(base) //$NON-NLS-1$
                + ", or mark it in EDT's property editor of the adopted object where EDT offers a state for it."; //$NON-NLS-1$
        }
        else if (types.contains(MdPropertyType.EXTENSIBLE) || types.contains(MdPropertyType.CHECKABLE_OR_EXTENSIBLE))
        {
            way = "To change it in the extension, mark '" + property + "' Extended in EDT's property editor of the " //$NON-NLS-1$ //$NON-NLS-2$
                + "adopted object; or change it in the base configuration" + AdoptedWriteRefusals.named(base) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (types.contains(MdPropertyType.CHECKABLE) || types.contains(MdPropertyType.CHECKABLE_OR_NOTIFY))
        {
            way = "An extension for platform " + version + " can only check '" + property + "' against the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "configuration, not change it; change it in the base configuration" + AdoptedWriteRefusals.named(base) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            way = "An extension for platform " + version + " cannot change '" + property //$NON-NLS-1$ //$NON-NLS-2$
                + "'; change it in the base configuration" + AdoptedWriteRefusals.named(base) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return head + way + AdoptedWriteRefusals.NOTHING_CHANGED;
    }
}
