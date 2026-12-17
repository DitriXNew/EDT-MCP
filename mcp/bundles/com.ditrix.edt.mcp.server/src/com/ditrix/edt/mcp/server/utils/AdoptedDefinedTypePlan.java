/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Composition;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Decision;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routed;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypeInfos;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypePlan;

/** Classifies a defined type request and builds the plan checked before consent. */
final class AdoptedDefinedTypePlan
{
    private static final String OF = "' of "; //$NON-NLS-1$
    private static final String TYPES = ".types["; //$NON-NLS-1$

    private AdoptedDefinedTypePlan()
    {
    }

    static Routed planDefinedType(Request request, EStructuralFeature feature, Environment env, String base,
        TypeDescription requested, ObjectExtension extension, EStructuralFeature typeExtensionFeature)
    {
        String fqn = request.fqn;
        String property = feature.getName();
        BaseRead baseRead = env.readBase(request.project, request.target, feature);
        String baseRefusal = AdoptedWriteRefusals.baseRefusal(baseRead, property, fqn, base);
        if (baseRefusal != null)
        {
            return Routed.refuse(baseRefusal);
        }
        TypeInfos infos = env.typeInfos(request.target, feature);
        if (infos == null)
        {
            return Routed.refuse("'" + property + OF + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "configuration" + AdoptedWriteRefusals.named(base) + ", and EDT's type information for its type, which decides which " //$NON-NLS-1$ //$NON-NLS-2$
                + "types EDT's type-extension editor offers, is not available; " + AdoptedWriteRefusals.LIST_PROJECTS_READY + "." //$NON-NLS-1$ //$NON-NLS-2$
                + AdoptedWriteRefusals.NOTHING_CHANGED);
        }
        TypeDescriptionExtension current = (TypeDescriptionExtension)extension.eGet(typeExtensionFeature);
        Classification classified = classify(requested, current, baseRead, infos, fqn, base, property);
        if (classified.refusal != null)
        {
            return Routed.refuse(classified.refusal);
        }
        Set<String> baseNames = new LinkedHashSet<>(baseRead.typeNames);
        Composition predicted = AdoptedTypeComposition.composeTypeExtension(current, baseNames, classified.additions, requested);
        if (!predicted.changed)
        {
            return Routed.unchanged("'" + property + OF + fqn + " unchanged: its type extension already holds what the " //$NON-NLS-1$ //$NON-NLS-2$
                + "call asks for" + AdoptedTypeNotes.typeDetails(classified.requestedBase, classified.requestedKept)); //$NON-NLS-1$
        }
        String unreadable = AdoptedExtensionValues.unreadableTypeRefusal(current, fqn, base, property);
        if (unreadable != null)
        {
            return Routed.refuse(unreadable);
        }
        String compositionRefusal = AdoptedTypeRestrictions.compositionRefusal(predicted.next, baseRead, infos, fqn, base);
        if (compositionRefusal != null)
        {
            return Routed.refuse(compositionRefusal);
        }
        TypePlan plan = new TypePlan(fqn, feature, baseNames, classified.additions, requested,
            classified.requestedBase, classified.requestedKept, predicted.added, predicted.removed,
            AdoptedExtensionValues.statesByName(current), Qualifiers.of(current));
        return Routed.plan(new Decision(Decision.Kind.TYPE_EXTENSION, plan), baseRead);
    }

    /** The request's types sorted into base types, types the extension checks, and additions. */
    private static final class Classification
    {
        private final List<TypeItem> additions = new ArrayList<>();
        private final List<String> requestedBase = new ArrayList<>();
        private final List<String> requestedKept = new ArrayList<>();
        private String refusal;
    }

    private static Classification classify(TypeDescription request, TypeDescriptionExtension current,
        BaseRead baseRead, TypeInfos infos, String fqn, String base, String property)
    {
        Classification result = new Classification();
        Map<String, MdPropertyState> currentStates = AdoptedExtensionValues.statesByName(current);
        Qualifiers currentQualifiers = Qualifiers.of(current);
        Qualifiers requestQualifiers = Qualifiers.of(request);
        ClassificationContext context = new ClassificationContext(baseRead, infos, currentQualifiers,
            requestQualifiers, fqn, base, property);
        Set<String> seen = new LinkedHashSet<>();
        List<TypeItem> items = request.getTypes();
        for (int i = 0; i < items.size(); i++)
        {
            TypeItem item = items.get(i);
            String name = AdoptedTypes.typeName(item);
            if (name == null)
            {
                result.refusal = "'" + property + OF + fqn + " was not written: the name of " + property + TYPES + i //$NON-NLS-1$ //$NON-NLS-2$
                    + "] cannot be read." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
                return result;
            }
            if (!seen.add(name))
            {
                continue;
            }
            context.classifyItem(item, name, i, currentStates.get(name), result);
            if (result.refusal != null)
            {
                return result;
            }
        }
        return result;
    }

    private record ClassificationContext(BaseRead baseRead, TypeInfos infos, Qualifiers currentQualifiers,
        Qualifiers requestQualifiers, String fqn, String base, String property)
    {
        void classifyItem(TypeItem item, String name, int i, MdPropertyState currentState, Classification result)
        {
            if (baseRead.typeNames.contains(name))
            {
                classifyBase(name, i, currentState, result);
            }
            else if (AdoptedTypeComposition.isControlled(currentState))
            {
                if (requestQualifiers.differ(name, currentQualifiers))
                {
                    result.refusal = "'" + name + "' (" + property + TYPES + i + "]) is a type the extension checks on " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + AdoptedWriteRefusals.adopted(fqn, base) + ", as " + currentQualifiers.spell(name) //$NON-NLS-1$
                        + "; modify_metadata leaves the types the " //$NON-NLS-1$
                        + "extension checks as they stand. Pass it as it stands or leave it out." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
                    return;
                }
                result.requestedKept.add(name);
            }
            else
            {
                String refusal = AdoptedTypeRestrictions.additionRefusal(item, name, i, infos, fqn, base, property);
                if (refusal != null)
                {
                    result.refusal = refusal;
                    return;
                }
                result.additions.add(item);
            }
        }

        private void classifyBase(String name, int i, MdPropertyState currentState, Classification result)
        {
            Qualifiers stands = currentState != null && currentQualifiers.has(name) ? currentQualifiers
                : baseRead.qualifiers;
            if (requestQualifiers.differ(name, stands))
            {
                result.refusal = "'" + name + "' (" + property + TYPES + i + "]) is already a base type of " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + AdoptedWriteRefusals.adopted(fqn, base) + ", as " + stands.spell(name) //$NON-NLS-1$
                    + "; modify_metadata leaves base types as they stand " //$NON-NLS-1$
                    + "- EDT changes one by marking the base type Extended in its type-extension editor. Pass it " //$NON-NLS-1$
                    + "as it stands or leave it out: pass only the types to add." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
                return;
            }
            result.requestedBase.add(name);
        }
    }
}
