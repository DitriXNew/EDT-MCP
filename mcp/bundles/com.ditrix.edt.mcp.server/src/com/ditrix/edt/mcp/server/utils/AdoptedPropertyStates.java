/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Row;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * The control STATE of an adopted object's properties - None, Checked, Extended, Notify - which an extension
 * keeps in the object's extension block (the same-named {@link MdPropertyState} feature), read and changed
 * the way EDT's property editor does it (issues #1063 / #1062).
 *
 * <p>Facts read from the bytecode of EDT 2026.2 (md.extension 4.2.2, metadata.extension 5.0.2):</p>
 * <ul>
 * <li>{@link IMdAdoptedPropertyAccess#setPropertyState} only sets the state feature of the extension block
 * (it creates a missing block as an instance of the class that declares the state). It does not touch the
 * property's own value;</li>
 * <li>EDT's {@code MdExtXmlFormatter} drops the native value of an adopted object from the {@code .mdo}
 * while the same-named state is unset or {@code None} (see {@link AdoptedPropertyRouter#wouldDrop}). So
 * setting {@code None} is what removes {@code <compatibilityMode>8.3.27</compatibilityMode>} from the
 * root's file together with the {@code <compatibilityMode>Checked</compatibilityMode>} line: the model
 * keeps the value, the file does not, and the object follows the base configuration;</li>
 * <li>the states a property may take are the ones {@code IMdPropertyTypeProvider.getPropertyTypes} offers
 * for it: {@code CHECKABLE} - Checked, {@code EXTENSIBLE} - Extended, {@code CHECKABLE_OR_EXTENSIBLE} - both,
 * {@code CHECKABLE_OR_NOTIFY} - Checked or Notify; None is always allowed for a property that has one
 * state. {@code MULTI_STATE} is the per-type state of a type, which this class does not touch, with None
 * either: {@code MdAdoptedPropertyAccess.setValue} writes the state of the whole property for every
 * property type but that one, so EDT keeps none for it and control belongs to the entries of the type
 * extension;</li>
 * <li>a Checked value that differs from the base's is a CRITICAL_DATA_INTEGRITY issue of EDT's extension
 * validator, so Checked is only written after the base value was copied in.</li>
 * </ul>
 *
 * <p>Two kinds of state in a block are NOT the state of a value in the {@code .mdo}, so what is said above
 * does not hold for them and a call that names one is refused with the reason ({@link AdoptedStateFeatures#notAValueState});
 * both are read from the model and the bytecode of EDT 2026.2.2 (MdClass.xcore, md.extension 4.2.2):</p>
 * <ul>
 * <li>the synonym of an extension's ROOT: {@code MdExtXmlFormatter.isStateDependentFeature} exempts it, so its
 * value is always written, and EDT offers no state for it ({@link AdoptedPropertyRouter#isStateDependent}).
 * It is no state of the root at all here: not listed, not read, not set;</li>
 * <li>CONTENT the extension keeps in a file of its own - every native feature the model declares
 * {@code transient} ({@code @ExternalProperty}): the modules, a form's {@code form}, a template's
 * {@code template}, a role's {@code rights}, the command interfaces, the home page work area, a flowchart, a
 * style, an XDTO {@code package}, a common picture's {@code picture}. Nothing of it is in the {@code .mdo},
 * so the formatter has no value to drop: the state only records that the extension holds that content, and
 * EDT sets it when the content is adopted or removed. Such a state is listed by the rows (without reading
 * the content) and is not set here.</li>
 * </ul>
 */
public final class AdoptedPropertyStates
{
    private static final String STATE_2 = "state"; //$NON-NLS-1$

    /** One requested change: a property (as typed) and the state it should get. */
    public record Request(String property, MdPropertyState state) { }

    /** The requests of one call, or why the call is refused. */
    public record Parsed(List<Request> requests, String error) { }

    /** A property value as read: what it is (attributes only) and how it is shown. */
    record Snap(Object value, String text, boolean comparable) { }

    /**
     * One requested property, as decided by {@link AdoptedStateSteps#step}: the state it had ({@code from}), the state asked
     * for ({@code to}), what the base held for a Checked request ({@code baseValue}, {@code baseText}) and
     * what follows from them - whether it changes, whether the base value is copied, and the note of the
     * answer. A step is a function of what the object and the base held when it was decided, so
     * {@link AdoptedStatePlanner#confirm} decides it again in the write transaction and takes only an equal record.
     */
    public record Step(String property, MdPropertyState from, MdPropertyState to, boolean copyValue,
        Object baseValue, String note, boolean changed, String baseText)
    {
        /** A step that holds no base snapshot (it does not go to Checked). */
        Step(String property, MdPropertyState from, MdPropertyState to, boolean copyValue, Object baseValue,
            String note, boolean changed)
        {
            this(property, from, to, copyValue, baseValue, note, changed, null);
        }
    }

    /** The outcome of planning: the steps, or the refusal. */
    public static final class Plan
    {
        private final List<Step> steps;
        private final String error;
        final String fqn;

        Plan(List<Step> steps, String error, String fqn)
        {
            this.steps = steps;
            this.error = error;
            this.fqn = fqn;
        }

        /** @return why the call is refused, or {@code null} */
        public String error()
        {
            return error;
        }

        /** @return the steps, in request order */
        public List<Step> steps()
        {
            return steps;
        }

        /** @return whether any step changes the model */
        public boolean changes()
        {
            return steps.stream().anyMatch(Step::changed);
        }

        /** @return the names of the properties that change, in request order */
        public List<String> changedNames()
        {
            return steps.stream().filter(Step::changed).map(Step::property).toList();
        }

        /** @return what to tell the caller about each step */
        public List<String> notes()
        {
            return steps.stream().map(Step::note).toList();
        }
    }

    /** Reads the base values of some features of the base object of an adopted object. */
    interface BaseReader
    {
        BaseValue<Map<String, Snap>> read(IProject project, MdObject adopted, List<EStructuralFeature> features);
    }

    /** The production reader. */
    static final BaseReader PLATFORM_READER = (project, adopted, features) -> AdoptedStateSnapshots.readBase(project, adopted,
        source -> AdoptedStateSnapshots.snapshots(source, features));

    private AdoptedPropertyStates()
    {
        // Utility class
    }

    // ================================ the request ================================

    /**
     * Whether any entry of a {@code properties} list carries a {@code state}.
     *
     * @param properties the entries, may be {@code null}
     * @return {@code true} when this is a property-state call
     */
    public static boolean hasStateEntries(List<JsonObject> properties)
    {
        if (properties == null)
        {
            return false;
        }
        for (JsonObject entry : properties)
        {
            if (entry != null && entry.has(STATE_2))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads a property-state call: every entry is {@code {name, state}} and nothing else.
     *
     * @param properties the entries
     * @return the requests, or the refusal naming the first bad entry
     */
    public static Parsed parse(List<JsonObject> properties)
    {
        List<Request> requests = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonObject entry : properties)
        {
            String name = text(entry.get("name")); //$NON-NLS-1$
            Parsed invalid = validateEntry(entry, name);
            if (invalid != null)
            {
                return invalid;
            }
            String stateText = text(entry.get(STATE_2));
            MdPropertyState state = parseState(stateText);
            if (state == null)
            {
                return refusedParse("'" + name + "' has the state '" + stateText + "', which is none of None, " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "Checked, Extended, Notify."); //$NON-NLS-1$
            }
            if (!seen.add(name.toLowerCase(Locale.ROOT)))
            {
                return refusedParse("'" + name + "' is listed twice in 'properties'."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            requests.add(new Request(name, state));
        }
        return new Parsed(requests, null);
    }

    private static Parsed validateEntry(JsonObject entry, String name)
    {
        if (name == null || name.isEmpty())
        {
            return refusedParse("Each entry in 'properties' needs a non-empty 'name'."); //$NON-NLS-1$
        }
        if (!entry.has(STATE_2))
        {
            return refusedParse("'" + name + "' has no 'state', and a call that sets a property's state takes " //$NON-NLS-1$ //$NON-NLS-2$
                + "only {name, state} entries - set values and states in separate calls."); //$NON-NLS-1$
        }
        if (entry.has("value") || entry.has("language")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return refusedParse("'" + name + "' has both a 'state' and a 'value' / 'language'. A state entry is " //$NON-NLS-1$ //$NON-NLS-2$
                + "{name, state} only: Checked copies the base configuration's value itself."); //$NON-NLS-1$
        }
        for (String key : entry.keySet())
        {
            if (!"name".equals(key) && !STATE_2.equals(key)) //$NON-NLS-1$
            {
                return refusedParse("'" + name + "' has the unknown field '" + key + "'. A state entry takes " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "only the fields 'name' and 'state'. Nothing was changed."); //$NON-NLS-1$
            }
        }
        return null;
    }

    private static Parsed refusedParse(String message)
    {
        return new Parsed(List.of(), message);
    }

    private static String text(JsonElement element)
    {
        return element == null || element.isJsonNull() || !element.isJsonPrimitive() ? null
            : element.getAsString().trim();
    }

    /**
     * @param text a state name, any case, may be {@code null}
     * @return the state, or {@code null} when it is none of the four
     */
    public static MdPropertyState parseState(String text)
    {
        if (text == null)
        {
            return null;
        }
        for (MdPropertyState state : MdPropertyState.values())
        {
            if (state.getName().equalsIgnoreCase(text.trim()))
            {
                return state;
            }
        }
        return null;
    }

    // ================================ planning ================================

    /**
     * Plans a property-state call on the production platform. Run it in the read boundary of the extension's
     * model, like the other preparations.
     *
     * @param project the extension project
     * @param target the adopted object the call addresses
     * @param fqn the address, for the messages
     * @param version the extension's runtime version, may be {@code null}
     * @param requests the requests
     * @return the plan, or the refusal
     */
    public static Plan plan(IProject project, MdObject target, String fqn, Version version, List<Request> requests)
    {
        return AdoptedStatePlanner.plan(project, target, fqn, version, requests, AdoptedPropertyRouter.PLATFORM, PLATFORM_READER);
    }

    // ================================ applying ================================

    /**
     * The plan cannot be confirmed in the write transaction: the object or the base changed since it was
     * planned, or the base can no longer be read. Nothing was written.
     */
    public static final class ConcurrentChangeException extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;

        ConcurrentChangeException(String message)
        {
            super(message);
        }
    }

    /**
     * Applies a plan to the object inside the write transaction: for Checked the base value is copied in
     * first and then the state is set; every other state is only set. Nothing is touched before the whole
     * plan is {@linkplain AdoptedStatePlanner#confirm confirmed} on the object of the transaction.
     *
     * @param project the extension project, for re-reading the base
     * @param applyTo the object, re-fetched in the write transaction
     * @param plan the plan
     * @param access EDT's adopted-property access
     * @param reader re-reads the base values of the Checked steps
     * @throws ConcurrentChangeException when a requested step is no longer what the plan holds
     */
    public static void apply(IProject project, EObject applyTo, Plan plan, IMdAdoptedPropertyAccess access, // NOSONAR the call's context
        BaseReader reader)
    {
        var bound = AdoptedStatePlanner.confirm(project, applyTo, plan, reader);
        for (int i = 0; i < bound.size(); i++)
        {
            Step step = plan.steps().get(i);
            if (!step.changed())
            {
                continue;
            }
            EStructuralFeature feature = bound.get(i).feature();
            if (step.copyValue())
            {
                if (step.baseValue() == null)
                {
                    applyTo.eUnset(feature);
                }
                else if (feature.isMany() && step.baseValue() instanceof Collection)
                {
                    // the plan's list is shared with the Plan: hand EMF its own copy
                    applyTo.eSet(feature, new ArrayList<>((Collection<?>)step.baseValue()));
                }
                else
                {
                    applyTo.eSet(feature, step.baseValue());
                }
            }
            if (step.from() != step.to())
            {
                access.setPropertyState(applyTo, feature, step.to());
            }
        }
    }

    /** {@link #apply(IProject, EObject, Plan, IMdAdoptedPropertyAccess, BaseReader)} with the production reader. */
    public static void apply(IProject project, EObject applyTo, Plan plan, IMdAdoptedPropertyAccess access)
    {
        apply(project, applyTo, plan, access, PLATFORM_READER);
    }

    // ================================ reading ================================

    /**
     * The state rows of an adopted object: one per property whose state is not None - Checked ones compared
     * with the base configuration's value (MATCH / MISMATCH), the others listed with the base value
     * (UNCHECKED). A state of content the extension keeps in a file of its own is listed with
     * {@link AdoptedStateSnapshots#CONTENT_TEXT} on both sides - the content is not read - and the synonym of an extension's root
     * is no row ({@link AdoptedStateFeatures#stateFeatures}). When the base cannot be read, the rows that {@linkplain AdoptedStateRows#needsBase
     * need it} say why (UNAVAILABLE) and the others stay as they are. Run it in the read boundary of the
     * extension's model.
     *
     * @param project the extension project
     * @param owner the adopted object
     * @return the rows, in the order the model declares the states; empty without a block or a state
     */
    public static List<Row> stateRows(IProject project, MdObject owner)
    {
        return AdoptedStateRows.stateRows(project, owner, PLATFORM_READER);
    }
}
