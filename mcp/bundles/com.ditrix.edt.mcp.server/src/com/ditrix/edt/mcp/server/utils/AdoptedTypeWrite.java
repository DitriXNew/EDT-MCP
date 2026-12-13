/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFeatureExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Composition;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Refresh;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypePlan;

/** Rechecks the planned extension and applies its changes in the write transaction. */
final class AdoptedTypeWrite
{
    private AdoptedTypeWrite()
    {
    }

    private static EStructuralFeature requireTypeExtensionFeature(ObjectExtension extension, TypePlan plan)
    {
        EStructuralFeature typeExtensionFeature = AdoptedDefinedTypes.extensionFeature(extension, plan.feature);
        if (typeExtensionFeature == null)
        {
            throw Refusals.state(AdoptedWriteRefusals.noBlockRefusal(plan.feature.getName(), plan.fqn, null));
        }
        return typeExtensionFeature;
    }

    static void applyTypeExtension(EObject target, TypePlan plan, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        if (plan.refresh != null)
        {
            applyRefresh(target, plan, tx);
            return;
        }
        ObjectExtension extension = target instanceof MdObject ? ((MdObject)target).getExtension() : null;
        if (!ExtensionServices.isAdopted(target))
        {
            throw Refusals.state(AdoptedWriteRefusals.changedRefusal(plan.feature.getName(), plan.fqn, "its adoption"));
        }
        EStructuralFeature typeExtensionFeature = requireTypeExtensionFeature(extension, plan);
        TypeDescriptionExtension current = (TypeDescriptionExtension)extension.eGet(typeExtensionFeature);
        if (!plan.readStates.equals(AdoptedExtensionValues.statesByName(current)) || !plan.readQualifiers.equals(Qualifiers.of(current)))
        {
            throw Refusals.state(AdoptedWriteRefusals.changedRefusal(plan.feature.getName(), plan.fqn, "its type extension")); //$NON-NLS-1$
        }
        List<TypeItem> additions = plan.additions.stream().map(item -> AdoptedTypes.currentType(item, tx)).toList();
        Composition composition = AdoptedTypeComposition.composeTypeExtension(current, plan.baseNames, additions, plan.request);
        if (composition.changed)
        {
            writeTypeExtension(extension, typeExtensionFeature, current, composition, plan);
        }
        plan.recordOutcome(composition.changed, AdoptedTypeNotes.typeNote(plan, composition));
    }

    private static void writeTypeExtension(ObjectExtension extension, EStructuralFeature typeExtensionFeature,
        TypeDescriptionExtension current, Composition composition, TypePlan plan)
    {
        String unreadable = AdoptedExtensionValues.unreadableTypeRefusal(current, plan.fqn, null, plan.feature.getName());
        if (unreadable != null)
        {
            throw Refusals.state(unreadable);
        }
        if (composition.next.getTypes().isEmpty())
        {
            extension.eUnset(typeExtensionFeature);
        }
        else
        {
            extension.eSet(typeExtensionFeature, composition.next);
        }
    }

    private static void applyRefresh(EObject target, TypePlan plan, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        Refresh refresh = plan.refresh;
        if (!(target instanceof MdObject owner) || !ExtensionServices.isAdopted(owner)
            || !(owner.getExtension() instanceof BasicFeatureExtension block))
        {
            throw Refusals.state(AdoptedWriteRefusals.changedRefusal("type", plan.fqn, "its adoption"));
        }
        TypeDescriptionExtension current = block.getTypeExtension();
        verifyControlledType(target, plan, block, current);
        if (refresh.multiState())
        {
            List<TypeItem> checked = refresh.replacement().getTypes().stream().map(item -> AdoptedTypes.currentType(item, tx)).toList();
            TypeDescriptionExtension next = AdoptedFeatureRefresh.refreshedTypeExtension(current, refresh.replacement(), checked);
            block.setTypeExtension(next.getTypes().isEmpty() ? null : next);
        }
        else
        {
            TypeDescription replacement = tx == null ? refresh.replacement()
                : MetadataTypeSnapshot.typesInTransaction(refresh.replacement(), tx);
            refresh.access().setValue(target, AdoptedPropertyRouter.BASIC_FEATURE_TYPE, MdPropertyType.CHECKABLE, replacement);
        }
        plan.recordOutcome(true, "Refreshed the controlled type of " + plan.fqn + " from the base configuration.");
    }

    private static void verifyControlledType(EObject target, TypePlan plan, BasicFeatureExtension block,
        TypeDescriptionExtension current)
    {
        Refresh refresh = plan.refresh;
        BaseRead nativeType = AdoptedBaseReads.snapshotType((TypeDescription)target.eGet(AdoptedPropertyRouter.BASIC_FEATURE_TYPE));
        String unreadable = AdoptedExtensionValues.unreadableTypeRefusal(current, plan.fqn, null, plan.feature.getName());
        if (unreadable != null)
        {
            throw Refusals.state(unreadable);
        }
        if (!refresh.states().equals(AdoptedFeatureRefresh.extensionStates(current)) || !refresh.qualifiers().equals(Qualifiers.of(current))
            || refresh.nativeState() != block.getType() || !sameNativeType(nativeType, refresh.nativeType()))
        {
            throw Refusals.state(AdoptedWriteRefusals.changedRefusal("type", plan.fqn, "its controlled type"));
        }
    }

    private static boolean sameNativeType(BaseRead current, BaseRead planned)
    {
        return current.status == planned.status && AdoptedBaseReads.sameTypes(current, planned)
            && current.qualifiers.equals(planned.qualifiers);
    }
}
