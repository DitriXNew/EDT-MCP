/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.EventSubscriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.SourcePlan;

/** Rechecks and writes the subscription source in the write transaction. */
final class AdoptedSourceWrite
{
    private static final String SOURCE = "source"; //$NON-NLS-1$
    private static final String SOURCE_OF = "'source' of "; //$NON-NLS-1$

    private AdoptedSourceWrite()
    {
    }

    private static IMdAdoptedPropertyAccess requireSourceAccess(EObject target, SourcePlan plan)
    {
        IMdAdoptedPropertyAccess access = plan.access;
        if (!(target instanceof MdObject) || !(((MdObject)target).getExtension() instanceof EventSubscriptionExtension))
        {
            throw Refusals.state(AdoptedWriteRefusals.noBlockRefusal(SOURCE, plan.fqn, null));
        }
        if (access == null)
        {
            throw Refusals.state(AdoptedWriteRefusals.serviceRefusal(SOURCE, plan.fqn, "IMdAdoptedPropertyAccess", null)); //$NON-NLS-1$
        }
        return access;
    }

    static void applySource(EObject target, SourcePlan plan, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        IMdAdoptedPropertyAccess access = requireSourceAccess(target, plan);
        Object current = target.eGet(plan.feature);
        MdPropertyState state = AdoptedStatePolicy.stateOf(target, plan.feature);
        if (!plan.readNames.equals(AdoptedExtensionValues.itemsByName(current).keySet()) || AdoptedExtensionValues.effective(state) != AdoptedExtensionValues.effective(plan.readState))
        {
            throw Refusals.state(AdoptedWriteRefusals.changedRefusal(SOURCE, plan.fqn, "its source")); //$NON-NLS-1$
        }
        Map<String, TypeItem> built = new LinkedHashMap<>();
        plan.built.forEach((name, item) -> built.put(name, AdoptedTypes.currentType(item, tx)));
        List<TypeItem> additions = plan.additions.stream().map(item -> AdoptedTypes.currentType(item, tx)).toList();
        List<TypeItem> next = composeSource(current instanceof TypeDescription ? (TypeDescription)current : null,
            plan.baseNames, built, additions, plan.fqn);
        TypeDescription value = McoreFactory.eINSTANCE.createTypeDescription();
        value.getTypes().addAll(next);
        writeSource(target, plan, current, state, value, access);
    }

    private static void writeSource(EObject target, SourcePlan plan, Object current, MdPropertyState state,
        TypeDescription value, IMdAdoptedPropertyAccess access)
    {
        if (!plan.additions.isEmpty())
        {
            if (state == MdPropertyState.EXTENDED && AdoptedExtensionValues.itemsByName(current).keySet().equals(AdoptedExtensionValues.itemsByName(value).keySet()))
            {
                plan.recordOutcome(false, SOURCE_OF + plan.fqn + " unchanged: it is already Extended with " //$NON-NLS-1$
                    + "the base sources plus " + String.join(", ", plan.additionNames)); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            AdoptedExtensionValues.requireReadableSource(current, plan.fqn);
            access.setValue(target, plan.feature, MdPropertyType.EXTENSIBLE, value);
            plan.recordOutcome(true, plan.fqn + " is adopted: its source is Extended - the base sources " //$NON-NLS-1$ //$NON-NLS-2$
                + AdoptedTypeNotes.listOrNone(plan.baseNames) + " plus " + String.join(", ", plan.additionNames)); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        if (state == null || state == MdPropertyState.NONE)
        {
            plan.recordOutcome(false, SOURCE_OF + plan.fqn + " unchanged: it already follows the base " //$NON-NLS-1$
                + "configuration (state None)"); //$NON-NLS-1$
            return;
        }
        AdoptedExtensionValues.requireReadableSource(current, plan.fqn);
        target.eSet(plan.feature, value);
        access.setPropertyState(target, plan.feature, MdPropertyState.NONE);
        plan.recordOutcome(true, plan.fqn + " is adopted and the call adds no source beyond the base " //$NON-NLS-1$ //$NON-NLS-2$
            + "configuration's: the source is no longer extended (state None) and follows the base configuration"); //$NON-NLS-1$
    }

    /**
     * The source a write leaves: each base source in base order (a writing order only - the order of a type
     * description's types carries no meaning, and EDT's own type editor sorts them into the platform's runtime
     * order) - the item the subscription's own source already
     * holds for it, as it does after an earlier extended write (this serves a {@code .mdo} written that way; an
     * adoption leaves the own source empty), else the item built for it in the extension - then each addition,
     * deduplicated by name.
     *
     * @param current the current native source, may be {@code null}
     * @param baseNames the base sources, in base order
     * @param built the items built in the extension, by base name
     * @param additions the sources to add
     * @param fqn the FQN of the subscription, for the message
     * @return the items, in order
     * @throws IllegalStateException when a base source can be carried neither way
     */
    static List<TypeItem> composeSource(TypeDescription current, List<String> baseNames, Map<String, TypeItem> built,
        List<TypeItem> additions, String fqn)
    {
        Map<String, TypeItem> copy = AdoptedExtensionValues.itemsByName(current);
        List<TypeItem> next = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (String name : baseNames)
        {
            TypeItem item = copy.containsKey(name) ? copy.get(name) : built.get(name);
            if (item == null)
            {
                throw Refusals.state(SOURCE_OF + fqn + " was not written: the base source '" + name //$NON-NLS-1$
                    + "' is no longer held by the extension; retry the call." + AdoptedWriteRefusals.NOTHING_CHANGED); //$NON-NLS-1$
            }
            if (names.add(name))
            {
                next.add(item);
            }
        }
        for (TypeItem addition : additions)
        {
            String name = AdoptedTypes.typeName(addition);
            if (name != null && names.add(name))
            {
                next.add(addition);
            }
        }
        return next;
    }
}
