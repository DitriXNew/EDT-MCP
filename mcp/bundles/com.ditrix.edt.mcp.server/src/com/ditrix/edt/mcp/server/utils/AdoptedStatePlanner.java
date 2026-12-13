/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.BaseReader;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.ConcurrentChangeException;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Plan;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Snap;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Step;
import com.ditrix.edt.mcp.server.utils.AdoptedStateRules.Prepared;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

final class AdoptedStatePlanner
{
    private AdoptedStatePlanner() { }

    static Plan plan(IProject project, MdObject target, String fqn, Version version, List<Request> requests, // NOSONAR the call's context
        AdoptedPropertyRouter.Environment env, BaseReader reader)
    {
        String stateless = stateless(target);
        if (stateless != null)
        {
            return refused(fqn, stateless + ". Nothing was changed."); //$NON-NLS-1$
        }
        Map<String, EAttribute> states = AdoptedStateFeatures.stateFeatures(target);
        List<Prepared> prepared = new ArrayList<>();
        for (Request request : requests)
        {
            Prepared one = AdoptedStateRules.prepare(target, fqn, version, request, states, env);
            if (one.error() != null)
            {
                return new Plan(List.of(), one.error(), fqn);
            }
            prepared.add(one);
        }
        BaseValue<Map<String, Snap>> base = baseOfChecked(project, target, prepared, reader);
        if (base.status() != BaseRead.Status.FOUND)
        {
            return refused(fqn, "Checked copies the base configuration's value, and it cannot be read: " //$NON-NLS-1$
                + base.statusText() + "." + heldBack(prepared) + " Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<Step> steps = new ArrayList<>();
        for (Prepared one : prepared)
        {
            Step step = AdoptedStateSteps.step(target, fqn, one, base.value());
            if (step.note().startsWith(AdoptedStateSteps.REFUSED))
            {
                return new Plan(List.of(), step.note().substring(AdoptedStateSteps.REFUSED.length()), fqn);
            }
            steps.add(step);
        }
        return new Plan(steps, null, fqn);
    }

    /** Why an object has no property states to set, or {@code null}: it is adopted and has an extension block. */
    private static String stateless(MdObject target)
    {
        if (target.getObjectBelonging() != ObjectBelonging.ADOPTED)
        {
            return "the object is not adopted from a base configuration, and only an adopted object's " //$NON-NLS-1$
                + "properties have a control state"; //$NON-NLS-1$
        }
        if (target.getExtension() == null)
        {
            return "the object has no extension block in its .mdo, so there is no state to set"; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The base values of the properties requested as Checked - the one state that is decided against the
     * base. Nothing is read, and the answer is an empty FOUND, when no request is Checked.
     */
    private static BaseValue<Map<String, Snap>> baseOfChecked(IProject project, MdObject target,
        List<Prepared> prepared, BaseReader reader)
    {
        List<EStructuralFeature> toRead = prepared.stream()
            .filter(one -> one.request().state() == MdPropertyState.CHECKED)
            .map(one -> one.feature()).toList();
        return toRead.isEmpty() ? new BaseValue<>(BaseRead.Status.FOUND, null, Map.of())
            : reader.read(project, target, toRead);
    }

    /**
     * What a call refused for an unreadable base says of its entries that need no base value. Only Checked is
     * decided against the base ({@link #baseOfChecked}), so a call without it never reads the base; a call
     * that mixes the two is still refused as a whole - it is one write, applied wholly or not at all - and the
     * refusal names the entries that can be sent on their own. Empty when every entry is Checked.
     */
    private static String heldBack(List<Prepared> prepared)
    {
        List<String> free = prepared.stream().filter(one -> one.request().state() != MdPropertyState.CHECKED)
            .map(one -> one.feature().getName() + ": " + one.request().state().getName()).toList(); //$NON-NLS-1$
        return free.isEmpty() ? "" //$NON-NLS-1$
            : " The call is applied as a whole, so its entries that need no base value (" //$NON-NLS-1$
                + String.join(", ", free) + ") were not applied either; send them in a call of their own."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Plan refused(String fqn, String why)
    {
        return new Plan(List.of(), "The properties' states of " + fqn + " were not changed: " + why, fqn); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The one re-check of the write transaction. Every requested step - one that changes the object and one
     * that leaves it as it is alike - is decided again by the same {@link AdoptedStateSteps#step} that planned it, from the
     * object of the transaction and, for Checked, from the base read again, and has to come out as the same
     * record. A step is a function of the property's state, of the extension's own value and, for Checked, of
     * the base's value, so an equal step means that what the answer says about the property ("already has
     * the state", "is now", "was copied") holds for the object that is written. Any difference refuses the
     * whole call before anything is touched.
     *
     * <p>The states EDT offers ({@link AdoptedStateRules#prepare}) are not asked again: in EDT 2026.2 (md.extension 4.2.2) they
     * are a table per runtime version keyed by the feature, which the provider's delegates answer without
     * reading the object, so nothing the object holds can change them.</p>
     *
     * <p>What this cannot close is the gap between the base read here and the commit of the extension's
     * transaction. The base is another BM model: keeping its read transaction open across this commit would
     * nest the transactions of two models in a lock order nothing else in the plug-in takes. A base edit
     * that lands in that gap is what EDT's validator and the state rows report afterwards (MISMATCH).</p>
     *
     * @return each step's property bound to the object of the transaction, in the order of the steps
     */
    static List<Prepared> confirm(IProject project, EObject applyTo, Plan plan, BaseReader reader)
    {
        if (!(applyTo instanceof MdObject) || stateless((MdObject)applyTo) != null)
        {
            throw new ConcurrentChangeException("the object is no longer an adopted object with an extension " //$NON-NLS-1$
                + "block, nothing changed"); //$NON-NLS-1$
        }
        MdObject owner = (MdObject)applyTo;
        Map<String, EAttribute> states = AdoptedStateFeatures.stateFeatures(owner);
        List<Prepared> bound = bind(owner, states, plan);
        BaseValue<Map<String, Snap>> base = baseOfChecked(project, owner, bound, reader);
        if (base.status() != BaseRead.Status.FOUND)
        {
            // a failed read is not a changed value: say what failed
            throw new ConcurrentChangeException("the base configuration's value cannot be read again (" //$NON-NLS-1$
                + base.statusText() + "), nothing changed"); //$NON-NLS-1$
        }
        for (int i = 0; i < bound.size(); i++)
        {
            Step planned = plan.steps().get(i);
            Step now = AdoptedStateSteps.step(owner, plan.fqn, bound.get(i), base.value());
            if (!now.equals(planned))
            {
                throw new ConcurrentChangeException(drift(planned, now, base.value().get(planned.property()))
                    + " changed concurrently, nothing changed"); //$NON-NLS-1$
            }
        }
        return bound;
    }

    /** What of a step is no longer as planned: its state, the base's value, or a value its note reports. */
    private static String drift(Step planned, Step now, Snap base)
    {
        if (now.from() != planned.from())
        {
            return "the state of '" + planned.property() + "' (" + planned.from().getName() + " when the call " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "was planned, " + now.from().getName() + " now)"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (planned.to() == MdPropertyState.CHECKED
            && (base == null || !Objects.equals(base.text(), planned.baseText())))
        {
            return "the base value of '" + planned.property() + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "a value reported for '" + planned.property() + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static List<Prepared> bind(MdObject owner, Map<String, EAttribute> states, Plan plan)
    {
        List<Prepared> bound = new ArrayList<>();
        for (Step step : plan.steps())
        {
            EStructuralFeature feature = AdoptedStateFeatures.findFeature(owner, step.property());
            EAttribute stateFeature = feature == null ? null : states.get(feature.getName());
            if (stateFeature == null)
            {
                throw new ConcurrentChangeException("'" + step.property() + "' no longer has a control state, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "nothing changed"); //$NON-NLS-1$
            }
            bound.add(new Prepared(new Request(step.property(), step.to()), feature, stateFeature,
                AdoptedStateFeatures.currentState(owner, stateFeature), null));
        }
        return bound;
    }
}
