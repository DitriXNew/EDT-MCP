/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Request;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

final class AdoptedStateRules
{
    private AdoptedStateRules() { }

    record Prepared(Request request, EStructuralFeature feature, EAttribute stateFeature,
        MdPropertyState from, String error) { }

    static Prepared prepare(MdObject target, String fqn, Version version, Request request,
        Map<String, EAttribute> states, AdoptedPropertyRouter.Environment env)
    {
        String name = request.property();
        EStructuralFeature feature = AdoptedStateFeatures.findFeature(target, name);
        if (feature == null)
        {
            return failed(request, "'" + name + "' is not a property of " + fqn + ". Properties of it that have a " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "state: " + AdoptedStateFeatures.settableNames(target, states) + ". Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Before any state is judged, None included: a state that is not the state of a value in the .mdo.
        String notAValue = AdoptedStateFeatures.notAValueState(target, fqn, feature);
        if (notAValue != null)
        {
            return failed(request, notAValue);
        }
        EAttribute stateFeature = states.get(feature.getName());
        if (stateFeature == null)
        {
            return failed(request, "'" + feature.getName() + "' of " + fqn + " has no control state in its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension block, so it cannot be set. Properties of it that have a state: " //$NON-NLS-1$
                + AdoptedStateFeatures.settableNames(target, states) + ". Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        MdPropertyState current = AdoptedStateFeatures.currentState(target, stateFeature);

        Prepared resolved = new Prepared(request, feature, stateFeature, current, null);
        return validate(target, version, resolved, env);
    }

    private static Prepared validate(MdObject target, Version version, Prepared resolved,
        AdoptedPropertyRouter.Environment env)
    {
        Request request = resolved.request();
        EStructuralFeature feature = resolved.feature();
        boolean none = request.state() == MdPropertyState.NONE;
        // What EDT says of the property at this version; null when it cannot be asked.
        Collection<MdPropertyType> types = version == null ? null : env.propertyTypes(target, feature, version);
        // Before any state is judged, None included: control that belongs to the entries of the type extension.
        if (types != null && types.contains(MdPropertyType.MULTI_STATE))
        {
            return failed(request, "'" + feature.getName() + "' has a state per type, not one state: at the " //$NON-NLS-1$ //$NON-NLS-2$
                + "runtime version " + version + " EDT controls each type in the property's type extension and " //$NON-NLS-1$ //$NON-NLS-2$
                + "keeps no state of the property as a whole, so none of the four states - None included - is " //$NON-NLS-1$
                + (feature == AdoptedPropertyRouter.COMMAND_PARAMETER_TYPE
                    ? "set here; pass the full set of additions as the structured 'commandParameterType' value. "
                    : "set here; change it with its 'type' value (fromBase refreshes a controlled type) or in EDT. ") //$NON-NLS-1$
                + "Nothing was changed."); //$NON-NLS-1$
        }
        // The rules cannot be read. None needs them for one kind of property only: the one EDT may control per
        // type, where they alone tell whether the property has a state of its own at this version.
        if (types == null && (!none || AdoptedStateFeatures.mayBePerType(target, feature)))
        {
            return rulesUnavailable(request, feature, version, none);
        }
        if (none)
        {
            // None is allowed whatever EDT offers for a property that has one state: it removes control.
            return resolved;
        }
        return validateOffered(resolved, version, types);
    }

    private static Prepared validateOffered(Prepared resolved, Version version, Collection<MdPropertyType> types)
    {
        Request request = resolved.request();
        EStructuralFeature feature = resolved.feature();
        Set<MdPropertyState> offered = AdoptedStateFeatures.offered(types);
        if (offered.isEmpty())
        {
            return failed(request, "EDT offers no control state for '" + feature.getName() + "' at the runtime " //$NON-NLS-1$ //$NON-NLS-2$
                + "version " + version + " (it is a plain value of an adopted object). Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!offered.contains(request.state()))
        {
            return failed(request, "'" + feature.getName() + "' cannot be " + request.state().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ": EDT offers " + AdoptedStateFeatures.offeredText(offered) + " for it, as its editor does. Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (request.state() == MdPropertyState.CHECKED && feature instanceof EReference
            && ((EReference)feature).isContainment())
        {
            return failed(request, "'" + feature.getName() + "' is a containment, whose base " //$NON-NLS-1$ //$NON-NLS-2$
                + "value cannot be copied into the extension; check it in EDT. Nothing was changed."); //$NON-NLS-1$
        }
        return resolved;
    }

    private static Prepared failed(Request request, String why)
    {
        return new Prepared(request, null, null, null, "Property states were not changed: " + why); //$NON-NLS-1$
    }

    private static Prepared rulesUnavailable(Request request, EStructuralFeature feature, Version version, boolean none)
    {
        String perType = none ? " Without them it cannot be told whether '" + feature.getName() + "' has one " //$NON-NLS-1$ //$NON-NLS-2$
            + "state or a state per type, so None is not set either." : ""; //$NON-NLS-1$ //$NON-NLS-2$
        return failed(request, (version == null
            ? "the runtime version of the extension is not known yet, so EDT's property rules cannot be read " //$NON-NLS-1$
                + "for '" + feature.getName() + "'." //$NON-NLS-1$ //$NON-NLS-2$
            : "EDT's property rules are not available, so the states of '" + feature.getName() //$NON-NLS-1$
                + "' cannot be checked.") //$NON-NLS-1$
            + perType + " Check list_projects and retry. Nothing was changed."); //$NON-NLS-1$
    }
}
