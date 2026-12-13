/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.md.extension.MdExtensionTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdClassExtensionTypePackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EStructuralFeature;

final class AdoptedStateFeatures
{
    private AdoptedStateFeatures() { }

    /**
     * The properties of {@code owner} that have a state in its extension block: the state feature (by
     * the property's name) in declaration order.
     *
     * <p>The name has to match exactly, as EDT's formatter looks it up ({@code toolTip} does not find a
     * block's {@code tooltip}), and the one state the formatter ignores - the synonym of an extension's root
     * ({@link AdoptedPropertyRouter#isStateDependent}) - is no state of the object.</p>
     *
     * @param owner the adopted object
     * @return property name to the state feature; empty without an extension block
     */
    static Map<String, EAttribute> stateFeatures(MdObject owner)
    {
        Map<String, EAttribute> states = new LinkedHashMap<>();
        ObjectExtension extension = owner.getExtension();
        if (extension != null)
        {
            for (EAttribute attribute : extension.eClass().getEAllAttributes())
            {
                if (attribute.getEType() == MdClassExtensionTypePackage.Literals.MD_PROPERTY_STATE
                    && owner.eClass().getEStructuralFeature(attribute.getName()) != null
                    && AdoptedPropertyRouter.isStateDependent(extension, attribute))
                {
                    states.put(attribute.getName(), attribute);
                }
            }
        }
        return states;
    }

    /**
     * Whether a native feature is content the extension keeps in a file of its own: the model declares it
     * {@code transient}, so its value is never part of the {@code .mdo} and reading it would load that file.
     */
    static boolean isContent(EStructuralFeature feature)
    {
        return feature.isTransient();
    }

    /** The properties of {@code owner} whose state a call may set: the states of values, in declaration order. */
    static String settableNames(MdObject owner, Map<String, EAttribute> states)
    {
        List<String> names = new ArrayList<>();
        for (String name : states.keySet())
        {
            if (!isContent(owner.eClass().getEStructuralFeature(name)))
            {
                names.add(name);
            }
        }
        return String.join(", ", names); //$NON-NLS-1$
    }

    /**
     * Why the state of a property is not the state of a value in the {@code .mdo} - so "None drops the value",
     * "Checked copies the base's" and "Extended keeps a value of its own" would describe nothing EDT does -
     * or {@code null} when it is. See the class comment for the two kinds.
     *
     * @param target the adopted object
     * @param fqn its address, for the message
     * @param feature the native feature the request names
     * @return the reason, ready to follow "Property states were not changed: ", or {@code null}
     */
    static String notAValueState(MdObject target, String fqn, EStructuralFeature feature)
    {
        ObjectExtension extension = target.getExtension();
        EStructuralFeature state = extension == null ? null
            : extension.eClass().getEStructuralFeature(feature.getName());
        if (state != null && !AdoptedPropertyRouter.isStateDependent(extension, state))
        {
            return "'" + feature.getName() + "' of " + fqn + " has no control state: the synonym of an " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension's root is the extension's own text, EDT offers no state for it and always writes " //$NON-NLS-1$
                + "its value to the .mdo, whatever the block holds. Set the text with {name: '" //$NON-NLS-1$
                + feature.getName() + "', value}. Nothing was changed."; //$NON-NLS-1$
        }
        if (state != null && isContent(feature))
        {
            return "'" + feature.getName() + "' of " + fqn + " is content the extension keeps in a file of its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "own (a module, a form, a template, rights, a command interface, ...), not a value in the " //$NON-NLS-1$
                + ".mdo. Its state records whether the extension holds that content, and EDT sets it when the " //$NON-NLS-1$
                + "content is adopted or removed; setting the state alone would leave it disagreeing with the " //$NON-NLS-1$
                + "files. Nothing was changed."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Whether a property is the one EDT may control per type: the object's type description, as EDT's own
     * {@code MdExtensionTypeUtil.getTypeDescriptionFeature} names it (the {@code type} of an attribute-like
     * member, a constant, a defined type, ..., and a command's {@code commandParameterType}). Whether it IS
     * controlled per type depends on the runtime version - {@code MULTI_STATE} from 8.3.18, a command's from
     * 8.3.25, one state of the whole property below - and only the provider answers that; no other property
     * is {@code MULTI_STATE} in any delegate of EDT 2026.2.2 (v8.3.8 - v8.5.1).
     */
    static boolean mayBePerType(MdObject target, EStructuralFeature feature)
    {
        return feature == MdExtensionTypeUtil.getTypeDescriptionFeature(target);
    }

    static MdPropertyState currentState(MdObject owner, EAttribute stateFeature)
    {
        Object value = owner.getExtension().eGet(stateFeature);
        return value instanceof MdPropertyState ? (MdPropertyState)value : MdPropertyState.NONE;
    }

    /**
     * The states EDT offers for a property, from the property types its provider answers.
     *
     * @param types what {@code IMdPropertyTypeProvider.getPropertyTypes} answered
     * @return the states other than None; empty when EDT offers none
     */
    static Set<MdPropertyState> offered(Collection<MdPropertyType> types)
    {
        Set<MdPropertyState> states = EnumSet.noneOf(MdPropertyState.class);
        for (MdPropertyType type : types)
        {
            switch (type)
            {
            case CHECKABLE:
                states.add(MdPropertyState.CHECKED);
                break;
            case EXTENSIBLE:
                states.add(MdPropertyState.EXTENDED);
                break;
            case CHECKABLE_OR_EXTENSIBLE:
                states.add(MdPropertyState.CHECKED);
                states.add(MdPropertyState.EXTENDED);
                break;
            case CHECKABLE_OR_NOTIFY:
                states.add(MdPropertyState.CHECKED);
                states.add(MdPropertyState.NOTIFY);
                break;
            default:
                break;
            }
        }
        return states;
    }

    static String offeredText(Set<MdPropertyState> offered)
    {
        List<String> names = new ArrayList<>();
        names.add(MdPropertyState.NONE.getName());
        offered.forEach(state -> names.add(state.getName()));
        return String.join(", ", names); //$NON-NLS-1$
    }

    static EStructuralFeature findFeature(MdObject target, String name)
    {
        for (EStructuralFeature feature : target.eClass().getEAllStructuralFeatures())
        {
            if (feature.getName().equalsIgnoreCase(name))
            {
                return feature;
            }
        }
        return null;
    }
}
