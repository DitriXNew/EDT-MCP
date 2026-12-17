/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.md.extension.MdExtensionTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicCommandExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.DefinedTypeExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionPackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Change;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Level;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routed;

/** Checks the owner and platform capabilities before planning a defined type or command type update. */
final class AdoptedDefinedTypes
{
    private static final String OF = "' of "; //$NON-NLS-1$

    private AdoptedDefinedTypes()
    {
    }

    /** Match the planned property to its own block again inside the write transaction. */
    static EStructuralFeature extensionFeature(ObjectExtension block, EStructuralFeature property)
    {
        if (property == AdoptedPropertyRouter.COMMAND_PARAMETER_TYPE && block instanceof BasicCommandExtension)
        {
            return MdClassExtensionPackage.Literals.BASIC_COMMAND_EXTENSION__COMMAND_PARAMETER_TYPE_EXTENSION;
        }
        return property == MdClassPackage.Literals.DEFINED_TYPE__TYPE && block instanceof DefinedTypeExtension
            ? MdExtensionTypeUtil.getTypeExtensionFeature(block) : null;
    }

    static Routed routeTypeExtension(Request request, Change change, Environment env)
    {
        MdObject target = request.target;
        String fqn = request.fqn;
        String property = change.feature.getName();
        Version version = request.version;
        String base = env.baseProjectName(request.project);
        if (version == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.unknownVersionRefusal(property, fqn, base));
        }
        if (change.feature == AdoptedPropertyRouter.COMMAND_PARAMETER_TYPE && version.isLessThan(Version.V8_3_25))
        {
            return Routed.refuse("'" + property + OF + fqn + " was not written: an extension for platform "
                + version + " can only check '" + property + "' against the base configuration"
                + AdoptedWriteRefusals.named(base) + ". Adding parameter types requires platform 8.3.25 or later."
                + AdoptedWriteRefusals.NOTHING_CHANGED);
        }
        ObjectExtension extension = target.getExtension();
        EStructuralFeature typeExtensionFeature = extensionFeature(extension, change.feature);
        if (typeExtensionFeature == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.noBlockRefusal(property, fqn, base));
        }
        Collection<MdPropertyType> types = env.propertyTypes(target, change.feature, version);
        if (types == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.serviceRefusal(property, fqn, "IMdPropertyTypeProvider", base)); //$NON-NLS-1$
        }
        if (!types.contains(MdPropertyType.MULTI_STATE) || AdoptedStatePolicy.levelOf(target.eClass(), version) != Level.CAN_EXTEND)
        {
            if (change.feature == AdoptedPropertyRouter.COMMAND_PARAMETER_TYPE)
            {
                return Routed.refuse(AdoptedPropertyRules.otherTypeRefusal(request, change.feature, base, types));
            }
            return Routed.refuse("'" + property + OF + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "configuration" + AdoptedWriteRefusals.named(base) + ", and EDT lets an extension for platform " + version //$NON-NLS-1$ //$NON-NLS-2$
                + " only check a defined type's types against the base, not add any; adding types needs " //$NON-NLS-1$
                + "platform 8.3.20 or later (the extension project's platform version). Change the type in the " //$NON-NLS-1$
                + "base configuration" + AdoptedWriteRefusals.named(base) + "." + AdoptedWriteRefusals.NOTHING_CHANGED); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!(change.value instanceof TypeDescription))
        {
            return Routed.refuse("'" + property + OF + fqn + " was not written: the value is not a type." //$NON-NLS-1$ //$NON-NLS-2$
                + AdoptedWriteRefusals.NOTHING_CHANGED);
        }
        return AdoptedDefinedTypePlan.planDefinedType(request, change.feature, env, base,
            (TypeDescription)change.value, extension, typeExtensionFeature);
    }
}
