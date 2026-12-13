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

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.extension.MdExtensionTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Composition;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;

/** Combines base, controlled and extended types and retains their qualifiers. */
final class AdoptedTypeComposition
{
    private AdoptedTypeComposition()
    {
    }

    /** The type names whose qualifiers a type description carries, one qualifier set each. */
    static final String STRING = "String"; //$NON-NLS-1$
    static final String NUMBER = "Number"; //$NON-NLS-1$
    static final String DATE = "Date"; //$NON-NLS-1$
    static final String BINARY = "BinaryData"; //$NON-NLS-1$

    /**
     * The type extension a write leaves, from the current one: every current type of a base name, whatever
     * its state other than None, and every current type the extension checks or notifies about is kept -
     * a new type extension with the same type item and state, in the current order; then each addition,
     * deduplicated, as {@code Extended}. A current {@code Extended} type that is neither a base type nor
     * passed again is removed. Qualifiers per kind (String / Number / Date / BinaryData): an added type of
     * that kind takes the request's; otherwise a kept one keeps the current ones; otherwise there are none.
     * {@link Composition#changed} compares the types and states as a set, and the qualifiers by value.
     *
     * @param current the current type extension, may be {@code null}
     * @param baseNames the base composition's type names
     * @param additions the types to add, in request order
     * @param request the requested type (its qualifiers)
     * @return the composition
     */
    static Composition composeTypeExtension(TypeDescriptionExtension current, Set<String> baseNames,
        List<TypeItem> additions, TypeDescription request)
    {
        TypeDescriptionExtension next = MdExtensionTypeUtil.newTypeDescriptionExtension();
        Set<String> additionNames = additionNames(additions);
        List<String> kept = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        Map<String, MdPropertyState> currentStates = AdoptedExtensionValues.statesByName(current);
        if (current != null)
        {
            for (TypeExtension type : current.getTypes())
            {
                retainType(type, baseNames, additionNames, names, kept, removed, next);
            }
        }
        List<String> added = new ArrayList<>();
        List<String> stillExtended = new ArrayList<>();
        Set<String> addedKinds = new LinkedHashSet<>();
        for (TypeItem addition : additions)
        {
            String name = AdoptedTypes.typeName(addition);
            if (name == null || !names.add(name))
            {
                continue;
            }
            next.getTypes().add(MdExtensionTypeUtil.newTypeExtension(addition, MdPropertyState.EXTENDED));
            addedKinds.add(name);
            if (currentStates.get(name) == MdPropertyState.EXTENDED)
            {
                stillExtended.add(name);
            }
            else
            {
                added.add(name);
            }
        }
        Set<String> keptKinds = new LinkedHashSet<>(kept);
        setQualifiers(next, request, current, addedKinds, keptKinds);
        boolean changed = !currentStates.equals(AdoptedExtensionValues.statesByName(next))
            || !Qualifiers.of(current).equals(Qualifiers.of(next));
        return new Composition(next, kept, added, stillExtended, removed, changed);
    }

    private static Set<String> additionNames(List<TypeItem> additions)
    {
        Set<String> additionNames = new LinkedHashSet<>();
        for (TypeItem addition : additions)
        {
            String name = AdoptedTypes.typeName(addition);
            if (name != null)
            {
                additionNames.add(name);
            }
        }
        return additionNames;
    }

    private static void retainType(TypeExtension type, Set<String> baseNames, Set<String> additionNames,
        Set<String> names, List<String> kept, List<String> removed, TypeDescriptionExtension next)
    {
        String name = AdoptedTypes.typeName(type.getType());
        MdPropertyState state = type.getState();
        if (name == null || state == null || state == MdPropertyState.NONE)
        {
            return;
        }
        if (baseNames.contains(name) || isControlled(state))
        {
            if (names.add(name))
            {
                next.getTypes().add(MdExtensionTypeUtil.newTypeExtension(type.getType(), state));
                kept.add(name);
            }
        }
        else if (!additionNames.contains(name) && !removed.contains(name))
        {
            removed.add(name);
        }
    }

    static boolean isControlled(MdPropertyState state)
    {
        return state == MdPropertyState.CHECKED || state == MdPropertyState.NOTIFY;
    }

    static void setQualifiers(TypeDescriptionExtension next, TypeDescription request,
        TypeDescriptionExtension current, Set<String> addedKinds, Set<String> keptKinds)
    {
        if (addedKinds.contains(NUMBER))
        {
            next.setNumberQualifiers(copy(request.getNumberQualifiers()));
        }
        else if (keepsQualifiers(keptKinds, NUMBER, current))
        {
            next.setNumberQualifiers(copy(current.getNumberQualifiers()));
        }
        if (addedKinds.contains(STRING))
        {
            next.setStringQualifiers(copy(request.getStringQualifiers()));
        }
        else if (keepsQualifiers(keptKinds, STRING, current))
        {
            next.setStringQualifiers(copy(current.getStringQualifiers()));
        }
        if (addedKinds.contains(DATE))
        {
            next.setDateQualifiers(copy(request.getDateQualifiers()));
        }
        else if (keepsQualifiers(keptKinds, DATE, current))
        {
            next.setDateQualifiers(copy(current.getDateQualifiers()));
        }
        if (addedKinds.contains(BINARY))
        {
            next.setBinaryQualifiers(copy(request.getBinaryQualifiers()));
        }
        else if (keepsQualifiers(keptKinds, BINARY, current))
        {
            next.setBinaryQualifiers(copy(current.getBinaryQualifiers()));
        }
    }

    private static boolean keepsQualifiers(Set<String> keptKinds, String kind, TypeDescriptionExtension current)
    {
        return keptKinds.contains(kind) && current != null;
    }

    private static <T extends EObject> T copy(T qualifiers)
    {
        return qualifiers == null ? null : EcoreUtil.copy(qualifiers);
    }
}
