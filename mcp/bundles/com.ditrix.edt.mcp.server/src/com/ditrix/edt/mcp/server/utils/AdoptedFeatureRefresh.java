/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.MdExtensionTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFeatureExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Decision;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Refresh;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routed;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypeInfos;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypePlan;

/** Prepares a controlled feature refresh from an immutable base snapshot. */
final class AdoptedFeatureRefresh
{
    private AdoptedFeatureRefresh()
    {
    }

    static Routed routeBasicFeatureRefresh(Request request, Environment env)
    {
        MdObject target = request.target;
        String fqn = request.fqn;
        String baseName = env.baseProjectName(request.project);
        if (request.version == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.unknownVersionRefusal("type", fqn, baseName));
        }
        if (!(target.getExtension() instanceof BasicFeatureExtension block))
        {
            return Routed.refuse(AdoptedWriteRefusals.noBlockRefusal("type", fqn, baseName));
        }
        Collection<MdPropertyType> types = AdoptedPropertyRules.basicFeaturePropertyTypes(target, request.version, env);
        if (types == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.serviceRefusal("type", fqn, "IMdPropertyTypeProvider", baseName));
        }
        boolean multiState = types.contains(MdPropertyType.MULTI_STATE);
        IMdAdoptedPropertyAccess access = null;
        if (!multiState)
        {
            if (!types.contains(MdPropertyType.CHECKABLE) || block.getType() != MdPropertyState.CHECKED)
            {
                return Routed.refuse("'type' of " + fqn + " is not controlled. Mark it Checked in EDT before using 'fromBase'.");
            }
            access = env.access();
            if (access == null)
            {
                return Routed.refuse(AdoptedWriteRefusals.serviceRefusal("type", fqn, "IMdAdoptedPropertyAccess", baseName));
            }
        }
        return new FeatureRefresh(request, env, baseName, block, multiState, access).plan();
    }

    /** Read-side planning only. The write receives the same snapshots through Refresh. */
    private record FeatureRefresh(Request request, Environment env, String baseName, BasicFeatureExtension block,
        boolean multiState, IMdAdoptedPropertyAccess access)
    {
        Routed plan()
        {
            String fqn = request.fqn;
            BaseRead base = env.readBase(request.project, request.target, AdoptedPropertyRouter.BASIC_FEATURE_TYPE);
            String refusal = AdoptedWriteRefusals.baseRefusal(base, "type", fqn, baseName);
            if (refusal != null)
            {
                return Routed.refuse(refusal);
            }
            TypeDescriptionExtension current = block.getTypeExtension();
            refusal = AdoptedExtensionValues.unreadableTypeRefusal(current, fqn, baseName,
                AdoptedPropertyRouter.BASIC_FEATURE_TYPE.getName());
            if (refusal != null)
            {
                return Routed.refuse(refusal);
            }

            TypeDescription nativeType = (TypeDescription)request.target.eGet(AdoptedPropertyRouter.BASIC_FEATURE_TYPE);
            BaseRead nativeRead = AdoptedBaseReads.snapshotType(nativeType);
            Map<String, MdPropertyState> states = extensionStates(current);
            TypeDescription replacement = McoreFactory.eINSTANCE.createTypeDescription();
            refusal = populateReplacement(replacement, base, states, existingItems(current, nativeType));
            if (refusal != null)
            {
                return Routed.refuse(refusal);
            }
            if (multiState)
            {
                Routed result = checkExtension(current, replacement, states, base);
                if (result != null)
                {
                    return result;
                }
            }
            else if (nativeRead.status == BaseRead.Status.FOUND && AdoptedBaseReads.sameTypes(nativeRead, base)
                && nativeRead.qualifiers.equals(base.qualifiers))
            {
                return unchanged();
            }
            TypePlan plan = new TypePlan(fqn, new Refresh(replacement, multiState, block.getType(),
                nativeRead, states, Qualifiers.of(current), access));
            return Routed.plan(new Decision(Decision.Kind.TYPE_EXTENSION, plan), base);
        }

        private Map<String, TypeItem> existingItems(TypeDescriptionExtension current, TypeDescription nativeType)
        {
            Map<String, TypeItem> existing = new LinkedHashMap<>();
            if (multiState && current != null)
            {
                for (TypeExtension item : current.getTypes())
                {
                    existing.put(AdoptedTypes.typeKey(item.getType()), item.getType());
                }
            }
            else if (nativeType != null)
            {
                for (TypeItem item : nativeType.getTypes())
                {
                    existing.put(AdoptedTypes.typeKey(item), item);
                }
            }
            return existing;
        }

        private String populateReplacement(TypeDescription replacement, BaseRead base,
            Map<String, MdPropertyState> states, Map<String, TypeItem> existing)
        {
            for (int i = 0; i < base.typeNames.size(); i++)
            {
                String name = base.typeNames.get(i);
                String key = AdoptedTypes.typeKey(name, base.typeSets.get(i));
                MdPropertyState state = states.get(key);
                if (state == MdPropertyState.EXTENDED || state == MdPropertyState.NOTIFY)
                {
                    return "Base type '" + name + "' collides with a retained type of " + request.fqn
                        + ". Review its state in EDT's type-extension editor and retry 'fromBase'.";
                }
                TypeItem item = existing.get(key);
                if (item == null)
                {
                    item = env.buildFeatureItem(request, name);
                }
                if (item == null || !key.equals(AdoptedTypes.typeKey(item)))
                {
                    return "Cannot refresh 'type' of " + request.fqn + " from base type '" + name
                        + "'. Adopt the referenced metadata in the extension or refresh the type in EDT.";
                }
                replacement.getTypes().add(item);
            }
            base.qualifiers.applyTo(replacement);
            return null;
        }

        /** Returns a final decision for a no-op or refusal, otherwise the caller may build the plan. */
        private Routed checkExtension(TypeDescriptionExtension current, TypeDescription replacement,
            Map<String, MdPropertyState> states, BaseRead base)
        {
            TypeDescriptionExtension next = refreshedTypeExtension(current, replacement, replacement.getTypes());
            if (states.equals(extensionStates(next)) && Qualifiers.of(current).equals(Qualifiers.of(next)))
            {
                return unchanged();
            }
            if (!states.containsValue(MdPropertyState.EXTENDED))
            {
                return null;
            }
            TypeInfos infos = env.typeInfos(request.target, AdoptedPropertyRouter.BASIC_FEATURE_TYPE);
            if (infos == null)
            {
                return Routed.refuse(AdoptedWriteRefusals.serviceRefusal("type", request.fqn, "type information", baseName));
            }
            String refusal = AdoptedTypeRestrictions.compositionRefusal(next, base, infos, request.fqn, baseName);
            return refusal == null ? null : Routed.refuse(refusal + " Review the retained Extended types in EDT.");
        }

        private Routed unchanged()
        {
            return Routed.unchanged("'type' of " + request.fqn + " already matches the base configuration.");
        }
    }

    static Map<String, MdPropertyState> extensionStates(TypeDescriptionExtension extension)
    {
        Map<String, MdPropertyState> states = new LinkedHashMap<>();
        if (extension != null)
        {
            for (TypeExtension item : extension.getTypes())
            {
                states.put(AdoptedTypes.typeKey(item.getType()), item.getState());
            }
        }
        return states;
    }

    static TypeDescriptionExtension refreshedTypeExtension(TypeDescriptionExtension current,
        TypeDescription replacement, List<TypeItem> checked)
    {
        TypeDescriptionExtension next = MdExtensionTypeUtil.newTypeDescriptionExtension();
        Set<String> checkedNames = new HashSet<>();
        Set<String> keptNames = new HashSet<>();
        for (TypeItem item : checked)
        {
            next.getTypes().add(MdExtensionTypeUtil.newTypeExtension(item, MdPropertyState.CHECKED));
            checkedNames.add(AdoptedTypes.typeName(item));
        }
        if (current != null)
        {
            for (TypeExtension item : current.getTypes())
            {
                if (item.getState() == MdPropertyState.EXTENDED || item.getState() == MdPropertyState.NOTIFY)
                {
                    next.getTypes().add(MdExtensionTypeUtil.newTypeExtension(item.getType(), item.getState()));
                    keptNames.add(AdoptedTypes.typeName(item.getType()));
                }
            }
        }
        AdoptedTypeComposition.setQualifiers(next, replacement, current, checkedNames, keptNames);
        return next;
    }
}
