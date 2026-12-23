/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeSet;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;
import com.ditrix.edt.mcp.server.host.Log;

/**
 * Event subscriptions that fire for an object only because a type set in their source covers it: a whole kind
 * ({@code CatalogObject}) or a defined type. Such a source does not name the object, so it is no reference to it.
 * Call inside a read of the configuration's model.
 */
final class TypeSetSubscriptions
{
    /** One subscription, with the type sets of its source that cover the object. */
    record Covering(String name, List<String> typeSets, String event, String handler)
    {
    }

    /** @param complete {@code false} when time ran out or a source could not be read */
    record Result(List<Covering> subscriptions, boolean complete)
    {
        static final Result NONE = new Result(List.of(), true);
    }

    private final Set<String> ownTypes = new HashSet<>();
    private final Set<String> ownCategories = new HashSet<>();
    private final Map<String, Boolean> coverageBySet = new HashMap<>();

    private TypeSetSubscriptions(MdObject target)
    {
        MdTypes types = MdClassUtil.getProducedTypes(target);
        if (types == null)
        {
            return;
        }
        for (EObject slot : types.eContents())
        {
            TypeItem type = typeItem(slot);
            String name = type == null ? null : McoreUtil.getTypeName(type);
            if (name != null)
            {
                ownTypes.add(name);
                ownCategories.add(McoreUtil.getTypeCategory(type));
            }
        }
    }

    /** The type or type set a produced-types slot holds, or {@code null}. */
    static TypeItem typeItem(EObject slot)
    {
        if (slot instanceof MdType type)
        {
            return type.getType();
        }
        return slot instanceof MdTypeSet set ? set.getTypeSet() : null;
    }

    /**
     * @param timeLeft asked before each subscription; {@code false} ends the walk with an incomplete result
     */
    static Result covering(MdObject target, Iterable<EventSubscription> subscriptions, BooleanSupplier timeLeft)
    {
        TypeSetSubscriptions search = new TypeSetSubscriptions(target);
        if (search.ownTypes.isEmpty())
        {
            return Result.NONE;
        }
        List<Covering> found = new ArrayList<>();
        boolean complete = true;
        for (EventSubscription subscription : subscriptions)
        {
            if (!timeLeft.getAsBoolean())
            {
                complete = false;
                break;
            }
            try
            {
                List<String> sets = search.coveringSets(subscription);
                if (!sets.isEmpty())
                {
                    found.add(new Covering(subscription.getName(), sets, subscription.getEvent(),
                        subscription.getHandler()));
                }
            }
            catch (RuntimeException e)
            {
                complete = false;
                Log.warning("Cannot read the source of event subscription " + subscription.getName(), e); //$NON-NLS-1$
            }
        }
        found.sort(Comparator.comparing(Covering::name, String.CASE_INSENSITIVE_ORDER));
        return new Result(found, complete);
    }

    /** The type names of the subscription's source, in source order; empty when it has no source. */
    static List<String> sourceTypeNames(EventSubscription subscription)
    {
        List<String> names = new ArrayList<>();
        if (subscription.getSource() == null)
        {
            return names;
        }
        for (TypeItem item : subscription.getSource().getTypes())
        {
            String name = McoreUtil.getTypeName(item);
            if (name != null)
            {
                names.add(name);
            }
        }
        return names;
    }

    /** The source's type sets that cover the object; empty when the source also names the object itself. */
    private List<String> coveringSets(EventSubscription subscription)
    {
        List<String> sets = new ArrayList<>();
        if (subscription.getSource() == null)
        {
            return sets;
        }
        for (TypeItem item : subscription.getSource().getTypes())
        {
            String name = McoreUtil.getTypeName(item);
            if (name != null && ownTypes.contains(name))
            {
                return List.of();
            }
            if (name != null && item instanceof TypeSet set && covers(name, set, subscription))
            {
                sets.add(name);
            }
        }
        return sets;
    }

    /**
     * Whether EDT expands the set to a type of the object. The first expansion after a model change walks the
     * project's whole type index, so a kind-wide set of another category, which cannot match, is not expanded.
     */
    private boolean covers(String name, TypeSet set, EventSubscription context)
    {
        boolean kindWide = name.indexOf('.') < 0;
        if (kindWide && !ownCategories.contains(name))
        {
            return false;
        }
        return coverageBySet.computeIfAbsent(name, key -> set.types(context).stream()
            .anyMatch(type -> ownTypes.contains(McoreUtil.getTypeName(type))));
    }
}
