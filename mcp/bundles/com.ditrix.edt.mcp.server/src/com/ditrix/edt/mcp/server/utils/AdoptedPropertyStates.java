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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.MdExtensionTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdClassExtensionTypePackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Row;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Status;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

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
 * does not hold for them and a call that names one is refused with the reason ({@link #notAValueState});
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
    /** One requested change: a property (as typed) and the state it should get. */
    public record Request(String property, MdPropertyState state) { }

    /** The requests of one call, or why the call is refused. */
    public record Parsed(List<Request> requests, String error) { }

    /** A property value as read: what it is (attributes only) and how it is shown. */
    record Snap(Object value, String text, boolean comparable) { }

    /**
     * One requested property, as decided by {@link #step}: the state it had ({@code from}), the state asked
     * for ({@code to}), what the base held for a Checked request ({@code baseValue}, {@code baseText}) and
     * what follows from them - whether it changes, whether the base value is copied, and the note of the
     * answer. A step is a function of what the object and the base held when it was decided, so
     * {@link #confirm} decides it again in the write transaction and takes only an equal record.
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
        private final String fqn;

        private Plan(List<Step> steps, String error, String fqn)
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
    static final BaseReader PLATFORM_READER = (project, adopted, features) -> readBase(project, adopted,
        source -> snapshots(source, features));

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
            if (entry != null && entry.has("state")) //$NON-NLS-1$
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
            if (name == null || name.isEmpty())
            {
                return refusedParse("Each entry in 'properties' needs a non-empty 'name'."); //$NON-NLS-1$
            }
            if (!entry.has("state")) //$NON-NLS-1$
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
                if (!"name".equals(key) && !"state".equals(key)) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    return refusedParse("'" + name + "' has the unknown field '" + key + "'. A state entry takes " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "only the fields 'name' and 'state'. Nothing was changed."); //$NON-NLS-1$
                }
            }
            String stateText = text(entry.get("state")); //$NON-NLS-1$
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

    // ================================ the model ================================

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
    private static String settableNames(MdObject owner, Map<String, EAttribute> states)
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

    private static MdPropertyState currentState(MdObject owner, EAttribute stateFeature)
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

    private static String offeredText(Set<MdPropertyState> offered)
    {
        List<String> names = new ArrayList<>();
        names.add(MdPropertyState.NONE.getName());
        offered.forEach(state -> names.add(state.getName()));
        return String.join(", ", names); //$NON-NLS-1$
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
        return plan(project, target, fqn, version, requests, AdoptedPropertyRouter.PLATFORM, PLATFORM_READER);
    }

    static Plan plan(IProject project, MdObject target, String fqn, Version version, List<Request> requests, // NOSONAR the call's context
        AdoptedPropertyRouter.Environment env, BaseReader reader)
    {
        String stateless = stateless(target);
        if (stateless != null)
        {
            return refused(fqn, stateless + ". Nothing was changed."); //$NON-NLS-1$
        }
        Map<String, EAttribute> states = stateFeatures(target);
        List<Prepared> prepared = new ArrayList<>();
        for (Request request : requests)
        {
            Prepared one = prepare(target, fqn, version, request, states, env);
            if (one.error != null)
            {
                return new Plan(List.of(), one.error, fqn);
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
            Step step = step(target, fqn, one, base.value());
            if (step.note().startsWith(REFUSED))
            {
                return new Plan(List.of(), step.note().substring(REFUSED.length()), fqn);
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
            .filter(one -> one.request.state() == MdPropertyState.CHECKED)
            .map(one -> one.feature).toList();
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
        List<String> free = prepared.stream().filter(one -> one.request.state() != MdPropertyState.CHECKED)
            .map(one -> one.feature.getName() + ": " + one.request.state().getName()).toList(); //$NON-NLS-1$
        return free.isEmpty() ? "" //$NON-NLS-1$
            : " The call is applied as a whole, so its entries that need no base value (" //$NON-NLS-1$
                + String.join(", ", free) + ") were not applied either; send them in a call of their own."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final String REFUSED = "\u0000refused:"; //$NON-NLS-1$

    private static Plan refused(String fqn, String why)
    {
        return new Plan(List.of(), "The properties' states of " + fqn + " were not changed: " + why, fqn); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private record Prepared(Request request, EStructuralFeature feature, EAttribute stateFeature,
        MdPropertyState from, String error) { }

    private static Prepared prepare(MdObject target, String fqn, Version version, Request request,
        Map<String, EAttribute> states, AdoptedPropertyRouter.Environment env)
    {
        String name = request.property();
        EStructuralFeature feature = findFeature(target, name);
        if (feature == null)
        {
            return failed(request, "'" + name + "' is not a property of " + fqn + ". Properties of it that have a " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "state: " + settableNames(target, states) + ". Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // Before any state is judged, None included: a state that is not the state of a value in the .mdo.
        String notAValue = notAValueState(target, fqn, feature);
        if (notAValue != null)
        {
            return failed(request, notAValue);
        }
        EAttribute stateFeature = states.get(feature.getName());
        if (stateFeature == null)
        {
            return failed(request, "'" + feature.getName() + "' of " + fqn + " has no control state in its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension block, so it cannot be set. Properties of it that have a state: " //$NON-NLS-1$
                + settableNames(target, states) + ". Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        MdPropertyState current = currentState(target, stateFeature);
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
        if (types == null && (!none || mayBePerType(target, feature)))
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
        if (none)
        {
            // None is allowed whatever EDT offers for a property that has one state: it removes control.
            return new Prepared(request, feature, stateFeature, current, null);
        }
        Set<MdPropertyState> offered = offered(types);
        if (offered.isEmpty())
        {
            return failed(request, "EDT offers no control state for '" + feature.getName() + "' at the runtime " //$NON-NLS-1$ //$NON-NLS-2$
                + "version " + version + " (it is a plain value of an adopted object). Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!offered.contains(request.state()))
        {
            return failed(request, "'" + feature.getName() + "' cannot be " + request.state().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ": EDT offers " + offeredText(offered) + " for it, as its editor does. Nothing was changed."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (request.state() == MdPropertyState.CHECKED && feature instanceof EReference
            && ((EReference)feature).isContainment())
        {
            return failed(request, "'" + feature.getName() + "' is a containment, whose base " //$NON-NLS-1$ //$NON-NLS-2$
                + "value cannot be copied into the extension; check it in EDT. Nothing was changed."); //$NON-NLS-1$
        }
        return new Prepared(request, feature, stateFeature, current, null);
    }

    private static Prepared failed(Request request, String why)
    {
        return new Prepared(request, null, null, null, "Property states were not changed: " + why); //$NON-NLS-1$
    }

    /**
     * Decides one request from what the object and the base hold right now. It is the only place a step is
     * decided: by {@link #plan} in the read preparation and again by {@link #confirm} in the write transaction.
     */
    private static Step step(MdObject target, String fqn, Prepared one, Map<String, Snap> base)
    {
        String name = one.feature.getName();
        MdPropertyState to = one.request.state();
        MdPropertyState from = one.from;
        Snap own = snapshot(target, one.feature);
        if (to == from && to != MdPropertyState.CHECKED)
        {
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " already has the state " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + to.getName() + ", left as it is.", false); //$NON-NLS-1$
        }
        switch (to)
        {
        case NONE:
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now None: the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + noneEffect(target, one.feature) + "; EDT's writer drops the stored value (" + own.text() //$NON-NLS-1$
                + ") from the .mdo together with the state.", true); //$NON-NLS-1$
        case CHECKED:
            Snap baseSnap = base.get(name);
            if (baseSnap == null)
            {
                return refusedStep(one, name, "the base configuration has no such property to check against. " //$NON-NLS-1$
                    + "Nothing was changed."); //$NON-NLS-1$
            }
            if (!baseSnap.comparable() || !own.comparable())
            {
                return refusedStep(one, name, "its value cannot be compared with the base configuration's. " //$NON-NLS-1$
                    + "Nothing was changed."); //$NON-NLS-1$
            }
            boolean same = sameAsBase(one.feature, own, baseSnap);
            if (one.feature instanceof EReference)
            {
                if (!same)
                {
                    return refusedStep(one, name, "it refers to " + own.text() + ", the base configuration's " //$NON-NLS-1$ //$NON-NLS-2$
                        + "refers to " + baseSnap.text() + ", and a reference of another project's model " //$NON-NLS-1$ //$NON-NLS-2$
                        + "cannot be copied. Make the extension's value the base's first, or check it in " //$NON-NLS-1$
                        + "EDT. Nothing was changed."); //$NON-NLS-1$
                }
                if (to == from)
                {
                    return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " already has the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "state Checked and its value (" + own.text() + ") is the base configuration's, left as " //$NON-NLS-1$ //$NON-NLS-2$
                        + "it is.", false, baseSnap.text()); //$NON-NLS-1$
                }
                return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now Checked; its " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "value (" + own.text() + ") already is the base configuration's.", true, baseSnap.text()); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (to == from)
            {
                // already Checked: only a value that drifted from the base is repaired, by copying the base's
                return new Step(name, from, to, !same, baseSnap.value(), "'" + name + "' of " + fqn //$NON-NLS-1$ //$NON-NLS-2$
                    + (same ? " already has the state Checked and its value (" + own.text() //$NON-NLS-1$
                        + ") is the base configuration's, left as it is." //$NON-NLS-1$
                        : " already had the state Checked but its value " + own.text() + " differed from the base " //$NON-NLS-1$ //$NON-NLS-2$
                            + "configuration's; the base value " + baseSnap.text() + " was copied into the " //$NON-NLS-1$ //$NON-NLS-2$
                            + "extension, so the control matches."), !same, baseSnap.text()); //$NON-NLS-1$
            }
            return new Step(name, from, to, !same, baseSnap.value(), "'" + name + "' of " + fqn //$NON-NLS-1$ //$NON-NLS-2$
                + " is now Checked" + (same ? "; its value (" + own.text() + ") already is the base " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "configuration's." //$NON-NLS-1$
                    : "; the base configuration's value " + baseSnap.text() + " was copied into the extension " //$NON-NLS-1$ //$NON-NLS-2$
                        + "(it held " + own.text() + "), so the control matches."), true, baseSnap.text()); //$NON-NLS-1$ //$NON-NLS-2$
        case EXTENDED:
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now Extended: the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "extension keeps a value of its own, currently " + own.text() + ".", true); //$NON-NLS-1$ //$NON-NLS-2$
        default:
            return new Step(name, from, to, false, null, "'" + name + "' of " + fqn + " is now Notify: EDT " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "notifies when the base configuration's value changes; the extension's value stays " //$NON-NLS-1$
                + own.text() + ".", true); //$NON-NLS-1$
        }
    }

    /** What a property that is None means: the compatibility mode of an extension root is its own setting. */
    private static String noneEffect(MdObject target, EStructuralFeature feature)
    {
        if (target instanceof Configuration && feature.getName().equals("compatibilityMode")) //$NON-NLS-1$
        {
            EStructuralFeature own = target.eClass().getEStructuralFeature("configurationExtensionCompatibilityMode"); //$NON-NLS-1$
            if (own != null)
            {
                return "extension no longer controls it, and the extension's own " //$NON-NLS-1$
                    + "configurationExtensionCompatibilityMode (" + snapshot(target, own).text() + ") applies"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return "extension no longer controls it and follows the base configuration"; //$NON-NLS-1$
    }

    private static Step refusedStep(Prepared one, String name, String why)
    {
        return new Step(name, one.from, one.request.state(), false, null,
            REFUSED + "Property states were not changed: '" + name + "' " + why, false); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static EStructuralFeature findFeature(MdObject target, String name)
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
     * plan is {@linkplain #confirm confirmed} on the object of the transaction.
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
        List<Prepared> bound = confirm(project, applyTo, plan, reader);
        for (int i = 0; i < bound.size(); i++)
        {
            Step step = plan.steps().get(i);
            if (!step.changed())
            {
                continue;
            }
            EStructuralFeature feature = bound.get(i).feature;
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

    /**
     * The one re-check of the write transaction. Every requested step - one that changes the object and one
     * that leaves it as it is alike - is decided again by the same {@link #step} that planned it, from the
     * object of the transaction and, for Checked, from the base read again, and has to come out as the same
     * record. A step is a function of the property's state, of the extension's own value and, for Checked, of
     * the base's value, so an equal step means that what the answer says about the property ("already has
     * the state", "is now", "was copied") holds for the object that is written. Any difference refuses the
     * whole call before anything is touched.
     *
     * <p>The states EDT offers ({@link #prepare}) are not asked again: in EDT 2026.2 (md.extension 4.2.2) they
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
    private static List<Prepared> confirm(IProject project, EObject applyTo, Plan plan, BaseReader reader)
    {
        if (!(applyTo instanceof MdObject) || stateless((MdObject)applyTo) != null)
        {
            throw new ConcurrentChangeException("the object is no longer an adopted object with an extension " //$NON-NLS-1$
                + "block, nothing changed"); //$NON-NLS-1$
        }
        MdObject owner = (MdObject)applyTo;
        Map<String, EAttribute> states = stateFeatures(owner);
        List<Prepared> bound = new ArrayList<>();
        for (Step step : plan.steps())
        {
            EStructuralFeature feature = findFeature(owner, step.property());
            EAttribute stateFeature = feature == null ? null : states.get(feature.getName());
            if (stateFeature == null)
            {
                throw new ConcurrentChangeException("'" + step.property() + "' no longer has a control state, " //$NON-NLS-1$ //$NON-NLS-2$
                    + "nothing changed"); //$NON-NLS-1$
            }
            bound.add(new Prepared(new Request(step.property(), step.to()), feature, stateFeature,
                currentState(owner, stateFeature), null));
        }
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
            Step now = step(owner, plan.fqn, bound.get(i), base.value());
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

    // ================================ reading ================================

    /**
     * The state rows of an adopted object: one per property whose state is not None - Checked ones compared
     * with the base configuration's value (MATCH / MISMATCH), the others listed with the base value
     * (UNCHECKED). A state of content the extension keeps in a file of its own is listed with
     * {@link #CONTENT_TEXT} on both sides - the content is not read - and the synonym of an extension's root
     * is no row ({@link #stateFeatures}). When the base cannot be read, the rows that {@linkplain #needsBase
     * need it} say why (UNAVAILABLE) and the others stay as they are. Run it in the read boundary of the
     * extension's model.
     *
     * @param project the extension project
     * @param owner the adopted object
     * @return the rows, in the order the model declares the states; empty without a block or a state
     */
    public static List<Row> stateRows(IProject project, MdObject owner)
    {
        return stateRows(project, owner, PLATFORM_READER);
    }

    static List<Row> stateRows(IProject project, MdObject owner, BaseReader reader)
    {
        Map<String, EAttribute> states = stateFeatures(owner);
        Map<EStructuralFeature, MdPropertyState> held = new LinkedHashMap<>();
        List<EStructuralFeature> ofBase = new ArrayList<>();
        states.forEach((name, stateFeature) ->
        {
            MdPropertyState state = currentState(owner, stateFeature);
            if (state != MdPropertyState.NONE)
            {
                EStructuralFeature feature = owner.eClass().getEStructuralFeature(name);
                held.put(feature, state);
                if (needsBase(feature))
                {
                    ofBase.add(feature);
                }
            }
        });
        // The base is read for the rows that need it and only they depend on the outcome; without such a row
        // it is not read at all.
        BaseValue<Map<String, Snap>> read = ofBase.isEmpty() ? null : reader.read(project, owner, ofBase);
        List<Row> rows = new ArrayList<>();
        held.forEach((feature, state) ->
        {
            String name = feature.getName();
            Snap own = snapshot(owner, feature);
            String controlled = state.getName() + ": " + own.text(); //$NON-NLS-1$
            Snap baseSnap;
            if (!needsBase(feature))
            {
                // content: the same fixed marker on both sides, whatever the base project is doing (it does
                // not compare, so a Checked one - a state EDT does not offer for content - is UNAVAILABLE)
                baseSnap = own;
            }
            else if (read.status() != BaseRead.Status.FOUND)
            {
                rows.add(new Row(name, controlled, read.statusText(), Status.UNAVAILABLE, false));
                return;
            }
            else
            {
                baseSnap = read.value().get(name);
            }
            String baseText = baseSnap == null ? "-" : baseSnap.text(); //$NON-NLS-1$
            Status status = Status.UNCHECKED;
            if (state == MdPropertyState.CHECKED)
            {
                status = baseSnap == null || !baseSnap.comparable() || !own.comparable() ? Status.UNAVAILABLE
                    : sameAsBase(feature, own, baseSnap) ? Status.MATCH : Status.MISMATCH;
            }
            rows.add(new Row(name, controlled, baseText, status, false));
        });
        return rows;
    }

    /**
     * Whether the row of a property needs the base configuration: the row of a VALUE shows the base's value
     * beside the extension's, whatever its state, and compares the two when it is Checked. The row of content
     * the extension keeps in a file of its own ({@link #isContent}) shows {@link #CONTENT_TEXT} on both sides
     * and reads neither, so nothing of it comes from the base and a base that cannot be read does not touch it.
     */
    static boolean needsBase(EStructuralFeature feature)
    {
        return !isContent(feature);
    }

    // ================================ values ================================

    /** How the rows show a property that is content of its own file: it is never read. */
    static final String CONTENT_TEXT = "(content in a file of its own)"; //$NON-NLS-1$

    /**
     * One property of an object as {@link Snap}; only a single-valued attribute or reference compares.
     * Content of its own file ({@link #isContent}) is named, not read: {@code eGet} would load the module,
     * the form or the rights the feature stands for.
     */
    static Snap snapshot(EObject object, EStructuralFeature feature)
    {
        if (isContent(feature))
        {
            return new Snap(null, CONTENT_TEXT, false);
        }
        if (feature.isMany())
        {
            return manySnapshot(object, feature);
        }
        Object value = object.eGet(feature);
        if (feature instanceof EAttribute)
        {
            String text = value == null ? "-" //$NON-NLS-1$
                : EcoreUtil.convertToString(((EAttribute)feature).getEAttributeType(), value);
            return new Snap(value, text, true);
        }
        if (value == null)
        {
            return new Snap(null, "-", true); //$NON-NLS-1$
        }
        if (value instanceof MdObject && !((MdObject)value).eIsProxy())
        {
            String name = ((MdObject)value).getName();
            return new Snap(null, name == null ? "-" : name, name != null); //$NON-NLS-1$
        }
        return new Snap(null, "(unresolved)", false); //$NON-NLS-1$
    }

    /**
     * Whether the extension's value is the base's - the one comparison behind a Checked step and a Checked
     * row: a reference by the name(s) it shows (the two sides are objects of different models), anything
     * else by value.
     */
    private static boolean sameAsBase(EStructuralFeature feature, Snap own, Snap base)
    {
        return feature instanceof EReference ? Objects.equals(own.text(), base.text())
            : Objects.equals(own.value(), base.value());
    }

    /** A many-valued property: attributes compare as lists, references as lists of names; shown joined. */
    private static Snap manySnapshot(EObject object, EStructuralFeature feature)
    {
        List<?> values = (List<?>)object.eGet(feature);
        List<Object> items = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Object item : values)
        {
            if (feature instanceof EAttribute)
            {
                items.add(item);
                texts.add(EcoreUtil.convertToString(((EAttribute)feature).getEAttributeType(), item));
            }
            else
            {
                String name = item instanceof MdObject && !((MdObject)item).eIsProxy() ? ((MdObject)item).getName()
                    : null;
                if (name == null)
                {
                    return new Snap(null, "(unresolved)", false); //$NON-NLS-1$
                }
                items.add(name);
                texts.add(name);
            }
        }
        return new Snap(items, texts.isEmpty() ? "-" : String.join(", ", texts), true); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The base side of a property. {@code extendedConfigurationObject} is the one property whose base value
     * is not the same feature of the base object (it is null there): an adopted object links to its base
     * object by the base object's UUID.
     */
    static Snap baseSnapshot(EObject source, EStructuralFeature feature)
    {
        if (EXTENDED_OBJECT.equals(feature.getName()) && source instanceof MdObject)
        {
            java.util.UUID uuid = ((MdObject)source).getUuid();
            return new Snap(uuid, uuid == null ? "-" : uuid.toString(), true); //$NON-NLS-1$
        }
        return snapshot(source, feature);
    }

    private static final String EXTENDED_OBJECT = "extendedConfigurationObject"; //$NON-NLS-1$

    private static Map<String, Snap> snapshots(EObject source, List<EStructuralFeature> features)
    {
        Map<String, Snap> snaps = new LinkedHashMap<>();
        for (EStructuralFeature feature : features)
        {
            EStructuralFeature own = source.eClass().getEStructuralFeature(feature.getName());
            if (own != null)
            {
                snaps.put(feature.getName(), baseSnapshot(source, own));
            }
        }
        return snaps;
    }

    /**
     * Reads the base object of an adopted object. A root whose base EDT's adopter does not find is looked up
     * as the base project's configuration.
     */
    private static <T> BaseValue<T> readBase(IProject project, MdObject adopted, Function<EObject, T> snapshot)
    {
        BaseValue<T> read = AdoptedPropertyRouter.readBaseValue(project, adopted, snapshot);
        if (read.status() == BaseRead.Status.NOT_FOUND && adopted instanceof Configuration)
        {
            return readBaseRoot(project, snapshot);
        }
        return read;
    }

    private static <T> BaseValue<T> readBaseRoot(IProject project, Function<EObject, T> snapshot)
    {
        IProject base = ExtensionOriginUtils.resolveBaseProject(project);
        BmModelResolver.Resolution model = base == null ? null : BmModelResolver.resolve(base);
        IConfigurationProvider provider = Activator.getDefault().getConfigurationProvider();
        if (model == null || !model.isAvailable())
        {
            return new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null);
        }
        if (provider == null)
        {
            return new BaseValue<>(BaseRead.Status.UNAVAILABLE, "EDT's configuration provider is unavailable", null);
        }
        try
        {
            return BmTransactions.read(model.getModel(), "Read the base configuration root", (tx, monitor) -> //$NON-NLS-1$
            {
                EObject root = provider.getConfiguration(base);
                if (root instanceof IBmObject)
                {
                    root = (EObject)tx.getObjectById(((IBmObject)root).bmGetId());
                }
                return root == null ? new BaseValue<T>(BaseRead.Status.NOT_FOUND, null, null)
                    : new BaseValue<T>(BaseRead.Status.FOUND, null, snapshot.apply(root));
            });
        }
        catch (RuntimeException e)
        {
            Activator.logError("Error reading the base configuration root", e); //$NON-NLS-1$
            return new BaseValue<>(BaseRead.Status.UNAVAILABLE, AdoptedPropertyRouter.describe(e), null);
        }
    }
}
