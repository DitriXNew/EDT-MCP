/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.BinaryQualifiers;
import com._1c.g5.v8.dt.mcore.StringQualifiers;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypeInfoView;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypeInfos;

/** Checks additions and combinations permitted by the type extension editor. */
final class AdoptedTypeRestrictions
{
    private AdoptedTypeRestrictions()
    {
    }

    /**
     * Whether EDT's type-extension tree offers {@code Extended} for {@code item}
     * ({@code TypeExtensionTree.createAvailableStates} at CAN_EXTEND): a type of an object the extension
     * owns always; otherwise not a type set, and not a single type while the type does not mix single types.
     * A type EDT's tree does not list at all is not offered either.
     */
    static String additionRefusal(TypeItem item, String name, int index, TypeInfos infos, String fqn, // NOSONAR the refusal names the item, its place, the object and the base
        String base, String property)
    {
        String head = "'" + name + "' (" + property + ".types[" + index + "]) cannot be added to " + AdoptedWriteRefusals.adopted(fqn, base) + ": "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        boolean typeSet = item instanceof TypeSet;
        TypeInfoView info = infos.info(name, typeSet);
        if (info == null)
        {
            return head + "EDT's type-extension editor does not offer it for this type." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
        }
        if (isExtensionOwnType(item))
        {
            return null;
        }
        if (typeSet)
        {
            return head + "it is a type set, which EDT lets an extension only check against the base, not add." //$NON-NLS-1$
                + AdoptedWriteRefusals.NOTHING_CHANGED;
        }
        if (!infos.mixSingleEnable() && (info.single || info.strongSingle))
        {
            return head + "it is a type that cannot be combined with other types, which EDT lets an extension " //$NON-NLS-1$
                + "only check against the base, not add." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The rules of EDT's {@code TypeExtensionTreeValidator} on the composition the write leaves: a type that
     * cannot be combined with others (a single type while mixing is off, a strong single type, an unlimited
     * String, an unlimited BinaryData) in a composition of more than one type; and an {@code Extended} type
     * next to a base type that cannot be part of a composite type.
     */
    static String compositionRefusal(TypeDescriptionExtension next, BaseRead baseRead, TypeInfos infos,
        String fqn, String base)
    {
        boolean mix = infos.mixSingleEnable();
        List<String> names = new ArrayList<>();
        List<String> singles = new ArrayList<>();
        for (TypeExtension type : next.getTypes())
        {
            String name = AdoptedTypes.typeName(type.getType());
            names.add(name);
            TypeInfoView info = infos.info(name, type.getType() instanceof TypeSet);
            if (mustStandAlone(info, mix, name, next))
            {
                singles.add(name);
            }
        }
        if (!singles.isEmpty() && names.size() > 1)
        {
            return "The type of " + AdoptedWriteRefusals.adopted(fqn, base) + " would become " + String.join(", ", names) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ", which EDT's type-extension editor refuses: " + String.join(", ", singles) //$NON-NLS-1$ //$NON-NLS-2$
                + " cannot be combined with other types (a single type, an unlimited String or an unlimited " //$NON-NLS-1$
                + "BinaryData stays alone)." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
        }
        String blob = nonCompositeBaseType(baseRead, infos, mix);
        if (blob == null)
        {
            return null;
        }
        return blockedAdditionsRefusal(next, blob, fqn, base);
    }

    private static String blockedAdditionsRefusal(TypeDescriptionExtension next, String blob, String fqn, String base)
    {
        List<String> blocked = new ArrayList<>();
        for (TypeExtension type : next.getTypes())
        {
            String name = AdoptedTypes.typeName(type.getType());
            if (type.getState() == MdPropertyState.EXTENDED && !blob.equals(name))
            {
                blocked.add(name);
            }
        }
        if (!blocked.isEmpty())
        {
            return "'" + String.join("', '", blocked) + "' cannot be added to " + AdoptedWriteRefusals.adopted(fqn, base) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ": its base type " //$NON-NLS-1$
                + "'" + blob + "' cannot be part of a composite type, so EDT's type-extension editor refuses any " //$NON-NLS-1$ //$NON-NLS-2$
                + "type added next to it." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
        }
        return null;
    }

    private static boolean mustStandAlone(TypeInfoView info, boolean mix, String name, TypeDescriptionExtension next)
    {
        return info != null && (info.single && !mix || info.strongSingle)
            || AdoptedTypeComposition.STRING.equals(name) && unlimited(next.getStringQualifiers())
            || AdoptedTypeComposition.BINARY.equals(name) && unlimited(next.getBinaryQualifiers());
    }

    private static String nonCompositeBaseType(BaseRead baseRead, TypeInfos infos, boolean mix)
    {
        for (int i = 0; i < baseRead.typeNames.size(); i++)
        {
            String name = baseRead.typeNames.get(i);
            TypeInfoView info = infos.info(name, baseRead.typeSets.get(i).booleanValue());
            if (info != null && (info.strongSingle || !mix && info.single || unlimited(name, baseRead.qualifiers)))
            {
                return name;
            }
        }
        return null;
    }

    private static boolean unlimited(String name, Qualifiers qualifiers)
    {
        return AdoptedTypeComposition.STRING.equals(name) && Objects.equals(qualifiers.stringLength, Integer.valueOf(0))
            || AdoptedTypeComposition.BINARY.equals(name) && Objects.equals(qualifiers.binaryLength, Integer.valueOf(0));
    }

    private static boolean unlimited(StringQualifiers qualifiers)
    {
        return qualifiers != null && qualifiers.getLength() == 0;
    }

    private static boolean unlimited(BinaryQualifiers qualifiers)
    {
        return qualifiers != null && qualifiers.getLength() == 0;
    }

    /**
     * Whether {@code item} is a type of an object the extension owns: its nearest containing metadata object
     * is {@link ObjectBelonging#NATIVE} ({@code TypeExtensionTree.isNativeType}).
     */
    static boolean isExtensionOwnType(TypeItem item)
    {
        for (EObject container = item == null ? null : item.eContainer(); container != null;
            container = container.eContainer())
        {
            if (container instanceof MdObject)
            {
                return ((MdObject)container).getObjectBelonging() == ObjectBelonging.NATIVE;
            }
        }
        return false;
    }
}
