/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.DateFractions;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * What a write of a property of an object an extension ADOPTED from its base configuration does to the
 * extension's {@code .mdo}, decided before anything is written (issues #709 / #710).
 *
 * <p><b>Why.</b> EDT keeps a property of an adopted object in the extension's {@code .mdo} only when the
 * extension marks it: EDT's {@code .mdo} writer for an extension
 * ({@code com._1c.g5.v8.dt.internal.md.extension.resource.MdExtXmlFormatter.shouldSaveFeature}) drops the
 * value of a property whose same-named state in the object's extension block is unset or None, and the
 * write still answers that the save task ran. {@link #wouldDrop} mirrors that predicate exactly, and a write
 * it answers {@code true} for is refused - the file would not change. Three properties are not refused but
 * written the way EDT's own editors write them:</p>
 * <ul>
 * <li>an adopted defined type's {@code type} (#709): from runtime 8.3.18 its state is multi-state - the
 * adopter leaves the native type EMPTY and keeps the composition in the extension block's
 * {@code typeExtension}, each type with its own state. The write ADDS types there as {@code Extended},
 * keeps every base type and every type the extension checks as it is, and replaces only the types an
 * earlier call (or EDT) added. EDT's type-extension editor offers {@code Extended} for a defined type only
 * from 8.3.20 ({@code TypeDescriptionExtensionLevel}: CHECKED_ONLY below), and refuses some compositions
 * ({@code TypeExtensionTreeValidator}); both are mirrored, so a composition EDT's editor would refuse is
 * never written;</li>
 * <li>an adopted command's {@code commandParameterType} (#1248): from runtime 8.3.25 the same
 * composition rules apply to {@code commandParameterTypeExtension} in its command block;</li>
 * <li>an adopted event subscription's {@code source} (#710): from 8.3.17 it is extensible - the native list
 * becomes the base sources plus the requested ones and the state {@code Extended}, through EDT's own
 * {@link IMdAdoptedPropertyAccess#setValue} with {@code EXTENSIBLE} (what EDT's adopter calls to extend a
 * value); a call that adds nothing returns the state to None, so the source follows the base again.</li>
 * </ul>
 * <p>Every other type of an adopted object is refused: from 8.3.18 EDT changes it only through its type
 * extension, and below that an extension can only check it; the refusal says which. The platform version
 * that decides all of this is the extension project's RUNTIME version (its
 * {@code Runtime-Version}), the one EDT's adopter, derived data, property access and type editor use - not
 * its compatibility mode. An object the extension owns ({@code NATIVE}) is never touched by any of it.</p>
 *
 * <p>Facts read from the bytecode of EDT 2026.1.2 (md.extension 4.2.1, metadata.extension 5.0.1,
 * md.ui.extension 5.0.101) and 2026.2.1 (4.2.2 / 5.0.2 / 5.0.102), identical on both apart from
 * constant-pool indices: the formatter predicate and its one exemption (an extension root's synonym); the
 * property-type delegates of every runtime version; the type-extension level, the states the type-extension
 * tree offers and its validator; the adopter of a defined type and of an event subscription; the dialog
 * commit, which leaves the type extension UNSET when nothing is selected. Base values are read in a read
 * transaction of the BASE project's model; only names and qualifier values cross into the extension's
 * write transaction.</p>
 */
public final class AdoptedPropertyRouter
{
    static final EStructuralFeature BASIC_FEATURE_TYPE = MdClassPackage.Literals.BASIC_FEATURE__TYPE;

    static final EStructuralFeature COMMAND_PARAMETER_TYPE = MdClassPackage.Literals.BASIC_COMMAND__COMMAND_PARAMETER_TYPE;
    static final String FROM_BASE = "fromBase"; //$NON-NLS-1$
    private AdoptedPropertyRouter()
    {
        // Utility class
    }

    // ================================ EDT's .mdo writer ================================

    /**
     * Whether EDT's {@code .mdo} writer for an extension would leave {@code feature} of {@code object} out of
     * the file - {@code MdExtXmlFormatter.shouldSaveFeature} answering {@code false} before it asks the
     * generic rule. The predicate, verbatim: an {@link MdObject} whose belonging is
     * {@link com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging#ADOPTED}, with an extension block whose class has a feature of EXACTLY the same
     * name (case-sensitive; {@code toolTip} does not find {@code tooltip}) typed
     * {@link MdPropertyState}, that is not the synonym of a {@link com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension} (an extension
     * root's synonym is always written), whose state is unset or {@link MdPropertyState#NONE}.
     *
     * @param object the object written, may be {@code null}
     * @param feature the native feature written, may be {@code null}
     * @return {@code true} when the value would not reach the file
     */
    public static boolean wouldDrop(EObject object, EStructuralFeature feature)
    {
        return AdoptedStatePolicy.wouldDrop(object, feature);
    }

    /**
     * Whether a state feature of an extension block decides that the same-named native value is written -
     * EDT's {@code MdExtXmlFormatter.isStateDependentFeature}, verbatim: every state does, except the synonym
     * of a {@link com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension}. An extension root's synonym is the extension's own text: the
     * formatter always writes it, and EDT offers no state for it at any runtime version - below 8.3.22 no
     * synonym has a state, and from 8.3.22 on the property-type delegate answers an empty list for
     * Configuration + synonym before it asks its table. It is the one exemption of the formatter; both facts
     * are read from the bytecode of EDT 2026.2.2 (md.extension 4.2.2 and its delegates v8.3.8 - v8.5.1).
     *
     * @param extension the extension block that declares the state
     * @param state the state feature of the block
     * @return {@code false} for the one state EDT ignores
     */
    public static boolean isStateDependent(ObjectExtension extension, EStructuralFeature state)
    {
        return AdoptedStatePolicy.isStateDependent(extension, state);
    }

    /**
     * The state the extension block of {@code object} holds for {@code feature}: the value of the
     * same-named {@link MdPropertyState} feature of the block.
     *
     * @param object the object, may be {@code null}
     * @param feature the native feature, may be {@code null}
     * @return the state, or {@code null} when there is no block, no such state or it is unset
     */
    public static MdPropertyState stateOf(EObject object, EStructuralFeature feature)
    {
        return AdoptedStatePolicy.stateOf(object, feature);
    }

    // ================================ EDT's type-extension level ================================

    /**
     * What EDT's type-extension editor lets an extension do with the types of an adopted object's type -
     * the mirror of {@code TypeDescriptionExtensionLevel.getExtensionLevel} (md.ui.extension, an unexported
     * package), decided by the class of the object that owns the type and the runtime version.
     */
    enum Level
    {
        /** One state for the whole type (accounting flags; external-source fields below 8.3.24). */
        ONE_STATUS_ONLY,
        /** Types can only be checked against the base (defined types, charts, common attributes below 8.3.20). */
        CHECKED_ONLY,
        /** Types can be added ({@code Extended}). */
        CAN_EXTEND
    }

    // ================================ the routing ================================

    /** One prepared change as the router sees it. */
    public static final class Change
    {
        final EStructuralFeature feature;
        final Object value;
        final EStructuralFeature binding;

        /**
         * @param feature the feature the change writes
         * @param value the value it writes - the built {@link TypeDescription} of a type change
         * @param binding a second feature the same change writes (a style item's {@code type}), or {@code null}
         */
        public Change(EStructuralFeature feature, Object value, EStructuralFeature binding)
        {
            this.feature = feature;
            this.value = value;
            this.binding = binding;
        }
    }

    /** What one call writes, and where. */
    public static final class Request
    {
        final MdObject target;
        final String fqn;
        final IProject project;
        final MetadataScope scope;
        final Configuration config;
        final Version version;
        final List<Change> changes;

        /**
         * @param target the object the batch is written to
         * @param fqn the FQN the call addresses, for the messages
         * @param project the project the object belongs to (the extension)
         * @param scope its resolution root
         * @param config its configuration
         * @param version its runtime version, {@code null} when EDT does not know it yet
         * @param changes the prepared batch, in order
         */
        public Request(MdObject target, String fqn, IProject project, MetadataScope scope, // NOSONAR the request is the whole of what a call writes and where
            Configuration config, Version version, List<Change> changes)
        {
            this.target = target;
            this.fqn = fqn;
            this.project = project;
            this.scope = scope;
            this.config = config;
            this.version = version;
            this.changes = changes;
        }
    }

    /** What the router decided for one change. */
    public static final class Decision
    {
        /** The kinds of decision. */
        public enum Kind
        {
            /** Written as prepared. */
            PLAIN,
            /** Not written: it changes nothing, or a later write of the same type supersedes it. */
            DROP,
            /** Written to the type extension of an adopted defined type or command. */
            TYPE_EXTENSION,
            /** Written as the adopted event subscription's extended source. */
            EXTENDED_SOURCE
        }

        static final Decision PLAIN = new Decision(Kind.PLAIN, null);
        static final Decision DROP = new Decision(Kind.DROP, null);

        private final Kind kind;
        private final Object plan;

        Decision(Kind kind, Object plan)
        {
            this.kind = kind;
            this.plan = plan;
        }

        /** @return the kind */
        public Kind kind()
        {
            return kind;
        }

        /** @return the plan of a {@link Kind#TYPE_EXTENSION} decision, else {@code null} */
        public TypePlan typePlan()
        {
            return plan instanceof TypePlan ? (TypePlan)plan : null;
        }

        /** @return the plan of an {@link Kind#EXTENDED_SOURCE} decision, else {@code null} */
        public SourcePlan sourcePlan()
        {
            return plan instanceof SourcePlan ? (SourcePlan)plan : null;
        }
    }

    /** The router's answer for a batch: a refusal, or one decision per change and the notes of unchanged ones. */
    public static final class Routing
    {
        private final String refusal;
        private final List<Decision> decisions;
        private final List<String> notes;
        /** The call and the platform the routing asked, to read the base again before the write. */
        private final Request request;
        private final Environment env;
        /** The base value each planned write was built from, by the feature it writes. */
        private final Map<EStructuralFeature, BaseRead> bases;

        Routing(String refusal, List<Decision> decisions, List<String> notes)
        {
            this(refusal, decisions, notes, null, null, Map.of());
        }

        Routing(String refusal, List<Decision> decisions, List<String> notes, Request request, // NOSONAR the routing keeps what its base re-check needs
            Environment env, Map<EStructuralFeature, BaseRead> bases)
        {
            this.refusal = refusal;
            this.decisions = decisions;
            this.notes = notes;
            this.request = request;
            this.env = env;
            this.bases = bases;
        }

        /**
         * Reads the base value of every planned write ({@link Decision.Kind#TYPE_EXTENSION},
         * {@link Decision.Kind#EXTENDED_SOURCE}) again, in a read transaction of the BASE project's model, and
         * refuses the call when it is not the one the plan was built from: the base configuration is another
         * project, edited independently, and a plan composes the extension's value from its base types or
         * sources, so a plan built from a base value that changed meanwhile - while the call waited for
         * consent - would write a value that drops what the base added. The caller asks right before the write
         * transaction: no transaction spans two projects' models, so this is the last point where the base can
         * be read before the extension is written.
         *
         * @return the ready {@link ToolResult#error} JSON when a base value changed or can no longer be read,
         *     else {@code null}; {@code null} too for a batch with no planned write (nothing is read then)
         */
        public String baseChangedRefusal()
        {
            if (request == null || bases.isEmpty())
            {
                return null;
            }
            String base = env.baseProjectName(request.project);
            for (Map.Entry<EStructuralFeature, BaseRead> planned : bases.entrySet())
            {
                EStructuralFeature feature = planned.getKey();
                BaseRead now = recheckBase(feature);
                String text = AdoptedBaseReads.baseChanged(planned.getValue(), now, feature.getName(), request.fqn, base);
                if (text != null)
                {
                    return ToolResult.error(text).toJson();
                }
            }
            return null;
        }

        private BaseRead recheckBase(EStructuralFeature feature)
        {
            if (env != PLATFORM)
            {
                return env.readBase(request.project, request.target, feature);
            }
            return ReadToolExecution.readOnHost(request.project, "Recheck adopted property base", () -> {
                var current = ProjectContext.of(request.project.getName()).resolveMetadataRootInTransaction();
                MdObject target = current.ok()
                    ? MetadataNodeResolver.resolveAddress(current.scope(), request.fqn, true) : null;
                return target == null || !ExtensionServices.isAdopted(target)
                    ? BaseRead.notFound() : env.readBase(request.project, target, feature);
            });
        }

        /** @return whether the batch is refused; nothing may be written then */
        public boolean isRefused()
        {
            return refusal != null;
        }

        /** @return the ready {@link ToolResult#error} JSON of a refused batch, else {@code null} */
        public String refusal()
        {
            return refusal;
        }

        /**
         * @param index the position of the change in the batch
         * @return the decision for it
         */
        public Decision decision(int index)
        {
            return decisions.get(index);
        }

        /** @return what the confirmation says about changes that change nothing; never {@code null} */
        public List<String> notes()
        {
            return notes;
        }
    }

    /**
     * Decides every change of a batch, through EDT's services: see {@link AdoptedBatchRouting#route(Request, Environment)}.
     *
     * @param request the batch
     * @return the routing
     */
    public static Routing route(Request request)
    {
        return AdoptedBatchRouting.route(request, PLATFORM);
    }

    /**
     * The refusal of a write EDT's {@code .mdo} writer would drop, for the writers that bypass the generic
     * property batch (a membership {@code content} payload, a predefined item of an adopted owner).
     *
     * @param target the object written
     * @param feature the native feature the write changes
     * @param fqn the FQN of the object, for the message
     * @param project the project the object belongs to
     * @param version the project's runtime version, or {@code null}
     * @return the ready {@link ToolResult#error} JSON, or {@code null} when EDT would write it
     */
    public static String refusalIfDropped(MdObject target, EStructuralFeature feature, String fqn,
        IProject project, Version version)
    {
        return AdoptedPropertyRules.refusalIfDropped(target, feature, fqn, project, version, PLATFORM);
    }

    /** A decision with its note, or a refusal text; a plan also keeps the base value it was built from. */
    static final class Routed
    {
        final Decision decision;
        final String note;
        final String refusal;
        final BaseRead base;

        private Routed(Decision decision, String note, String refusal, BaseRead base)
        {
            this.decision = decision;
            this.note = note;
            this.refusal = refusal;
            this.base = base;
        }

        static Routed refuse(String refusal)
        {
            return new Routed(null, null, refusal, null);
        }

        static Routed unchanged(String note)
        {
            return new Routed(Decision.DROP, note, null, null);
        }

        static Routed plan(Decision decision, BaseRead base)
        {
            return new Routed(decision, null, null, base);
        }
    }

    // ================================ the plans and their writes ================================

    /** What a routed write did, for the confirmation. */
    public static final class Outcome
    {
        private final boolean changed;
        private final String note;

        Outcome(boolean changed, String note)
        {
            this.changed = changed;
            this.note = note;
        }

        /** @return whether the write changed the object */
        public boolean changed()
        {
            return changed;
        }

        /** @return what the confirmation says about it */
        public String note()
        {
            return note;
        }
    }

    /** The planned type extension of an adopted defined type or command (#709, #1248). */
    public static final class TypePlan
    {
        final String fqn;
        final EStructuralFeature feature;
        final Set<String> baseNames;
        final List<TypeItem> additions;
        final TypeDescription request;
        final List<String> requestedBase;
        final List<String> requestedKept;
        private final List<String> predictedAdded;
        private final List<String> predictedRemoved;
        /** The type extension the routing judged: its states by type name, and its qualifier values. */
        final Map<String, MdPropertyState> readStates;
        final Qualifiers readQualifiers;
        final Refresh refresh;
        private Outcome outcome;

        void recordOutcome(boolean changed, String note)
        {
            outcome = new Outcome(changed, note);
        }

        TypePlan(String fqn, EStructuralFeature feature, Set<String> baseNames, List<TypeItem> additions, // NOSONAR the plan is the whole of what the write needs
            TypeDescription request, List<String> requestedBase, List<String> requestedKept,
            List<String> predictedAdded, List<String> predictedRemoved, Map<String, MdPropertyState> readStates,
            Qualifiers readQualifiers)
        {
            this.fqn = fqn;
            this.feature = feature;
            this.baseNames = Collections.unmodifiableSet(new LinkedHashSet<>(baseNames));
            this.additions = Collections.unmodifiableList(additions.stream().map(AdoptedTypes::typeSnapshot).toList());
            this.request = com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS
                ? MetadataTypeSnapshot.snapshotTypeDescription(request) : request;
            this.requestedBase = Collections.unmodifiableList(new ArrayList<>(requestedBase));
            this.requestedKept = Collections.unmodifiableList(new ArrayList<>(requestedKept));
            this.predictedAdded = Collections.unmodifiableList(new ArrayList<>(predictedAdded));
            this.predictedRemoved = Collections.unmodifiableList(new ArrayList<>(predictedRemoved));
            this.readStates = Collections.unmodifiableMap(new LinkedHashMap<>(readStates));
            this.readQualifiers = readQualifiers;
            this.refresh = null;
        }

        TypePlan(String fqn, Refresh refresh)
        {
            this.fqn = fqn;
            this.feature = BASIC_FEATURE_TYPE;
            this.baseNames = Set.of();
            this.additions = List.of();
            this.request = null;
            this.requestedBase = List.of();
            this.requestedKept = List.of();
            this.predictedAdded = List.of();
            this.predictedRemoved = List.of();
            this.readStates = Map.of();
            this.readQualifiers = Qualifiers.NONE;
            this.refresh = refresh;
        }

        /** @return what the write did, or {@code null} before it ran */
        public Outcome outcome()
        {
            return outcome;
        }

        /** @return the warning of the consent preview: what the write adds and what it removes */
        public String consentWarning()
        {
            if (refresh != null)
            {
                return "Refreshes the controlled type from the base configuration and keeps Extended types.";
            }
            String text = "Adds " + (predictedAdded.isEmpty() ? "no type" : String.join(", ", predictedAdded)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (feature == COMMAND_PARAMETER_TYPE ? " to commandParameterTypeExtension of the adopted command"
                    : " to the type extension of the adopted defined type")
                + "; its base types are left as they are"; //$NON-NLS-1$
            if (!predictedRemoved.isEmpty())
            {
                text += ". Removes the earlier additions " + String.join(", ", predictedRemoved) //$NON-NLS-1$ //$NON-NLS-2$
                    + ", which can drop values of those types on the next database update"; //$NON-NLS-1$
            }
            return text + "."; //$NON-NLS-1$
        }
    }

    record Refresh(TypeDescription replacement, boolean multiState, MdPropertyState nativeState,
        BaseRead nativeType, Map<String, MdPropertyState> states, Qualifiers qualifiers, IMdAdoptedPropertyAccess access)
    {
        Refresh
        {
            if (com.ditrix.edt.mcp.server.host.HostKind.current() == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS)
            {
                replacement = MetadataTypeSnapshot.snapshotTypeDescription(replacement);
            }
        }
    }

    /** An adopted event subscription's source, as it is to be written (#710). */
    public static final class SourcePlan
    {
        final String fqn;
        final EStructuralFeature feature;
        final List<String> baseNames;
        final Map<String, TypeItem> built;
        final List<TypeItem> additions;
        final List<String> additionNames;
        final IMdAdoptedPropertyAccess access;
        /** The source the routing judged: the names its own source held, and the state ({@code null}: unset). */
        final Set<String> readNames;
        final MdPropertyState readState;
        private Outcome outcome;

        void recordOutcome(boolean changed, String note)
        {
            outcome = new Outcome(changed, note);
        }

        SourcePlan(String fqn, EStructuralFeature feature, List<String> baseNames, Map<String, TypeItem> built, // NOSONAR the plan is the whole of what the write needs
            List<TypeItem> additions, List<String> additionNames, IMdAdoptedPropertyAccess access,
            Set<String> readNames, MdPropertyState readState)
        {
            this.fqn = fqn;
            this.feature = feature;
            this.baseNames = Collections.unmodifiableList(new ArrayList<>(baseNames));
            Map<String, TypeItem> snapshots = new LinkedHashMap<>();
            built.forEach((name, item) -> snapshots.put(name, AdoptedTypes.typeSnapshot(item)));
            this.built = Collections.unmodifiableMap(snapshots);
            this.additions = Collections.unmodifiableList(additions.stream().map(AdoptedTypes::typeSnapshot).toList());
            this.additionNames = Collections.unmodifiableList(new ArrayList<>(additionNames));
            this.access = access;
            this.readNames = Collections.unmodifiableSet(new LinkedHashSet<>(readNames));
            this.readState = readState;
        }

        /** @return what the write did, or {@code null} before it ran */
        public Outcome outcome()
        {
            return outcome;
        }

        /** @return the warning of the consent preview: what the subscription handles afterwards */
        public String consentWarning()
        {
            return additions.isEmpty()
                ? "Returns the source of the adopted event subscription to the base configuration's (no stored data " //$NON-NLS-1$
                    + "changes)." //$NON-NLS-1$
                : "Sets the source of the adopted event subscription to the base sources plus " //$NON-NLS-1$
                    + String.join(", ", additionNames) + " (no stored data changes)."; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Writes an adopted defined type's type extension inside the write transaction: the extension's
     * current type extension is read again and must be the one the routing judged - its states and qualifier
     * values (the consent gate can hold the call between the two, and EDT's editor can change it meanwhile) -
     * every base type and every type it checks or notifies about is kept as it is, the requested additions
     * replace the earlier ones as {@code Extended} ({@link AdoptedTypeComposition#composeTypeExtension}), and the result is set - or
     * the feature unset when no type is left, as EDT's type-extension dialog leaves it with nothing selected.
     * The native type is left as it is, as that dialog leaves it; while the defined type's {@code type} state
     * is None, EDT's {@code .mdo} writer leaves it out of the extension's file. A type extension that holds a
     * type whose name cannot be read is never replaced: the write could not tell whether to keep that type.
     *
     * @param target the adopted defined type, inside the transaction
     * @param plan the plan
     * @throws IllegalStateException when the object has no type extension any more, its type extension is
     *             not the one the routing judged, or it holds a type whose name cannot be read (rolls back)
     */
    public static void applyTypeExtension(EObject target, TypePlan plan)
    {
        applyTypeExtension(target, plan, null);
    }

    public static void applyTypeExtension(EObject target, TypePlan plan, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        AdoptedTypeWrite.applyTypeExtension(target, plan, tx);
    }

    /**
     * Writes an adopted event subscription's source inside the write transaction: the subscription's own source
     * and its source state are read again and must be the ones the routing judged (the consent gate can hold the
     * call between the two, and EDT's editor can change them meanwhile); then the base sources - each the item
     * the own source already holds for it, as it does after an earlier extended write (an adoption leaves it
     * empty), else the item built for it in the extension - followed by the additions.
     * With additions the list is written through {@link IMdAdoptedPropertyAccess#setValue} with
     * {@link MdPropertyType#EXTENSIBLE} - the value and the state {@code Extended}; without, the state goes
     * back to None and the list to the base sources, so the source follows the base again.
     *
     * @param target the adopted event subscription, inside the transaction
     * @param plan the plan, with the adopted-property access it is written through
     * @throws IllegalStateException when the object has no extension block any more, its source or source
     *             state is not the one the routing judged, a base source can no longer be carried, or the own
     *             source to be replaced holds a source whose name cannot be read (rolls back)
     */
    public static void applySource(EObject target, SourcePlan plan)
    {
        applySource(target, plan, null);
    }

    public static void applySource(EObject target, SourcePlan plan, com._1c.g5.v8.bm.core.IBmTransaction tx)
    {
        AdoptedSourceWrite.applySource(target, plan, tx);
    }

    // ================================ the compositions ================================

    /** A type extension as a write leaves it, and how it differs from the current one. */
    static final class Composition
    {
        final TypeDescriptionExtension next;
        final List<String> kept;
        final List<String> added;
        final List<String> stillExtended;
        final List<String> removed;
        final boolean changed;

        Composition(TypeDescriptionExtension next, List<String> kept, List<String> added, // NOSONAR a value of five parts
            List<String> stillExtended, List<String> removed, boolean changed)
        {
            this.next = next;
            this.kept = kept;
            this.added = added;
            this.stillExtended = stillExtended;
            this.removed = removed;
            this.changed = changed;
        }
    }

    /**
     * Inside the write transaction, for a change the routing wrote as prepared ({@link Decision.Kind#PLAIN}):
     * refuses - and so rolls back - when EDT's {@code .mdo} writer would now leave it out ({@link #wouldDrop}),
     * because the extension state of the property (or of the second feature the change writes) was set to None
     * after the routing judged it, while the call waited; written anyway, the value would not reach the file
     * while the call reports it written. A property of any other object never refuses.
     *
     * @param target the object written, inside the transaction
     * @param feature the native feature the change writes
     * @param binding a second feature the same change writes, or {@code null}
     * @param fqn the FQN the call addresses, for the message, or {@code null}
     * @throws IllegalStateException when the value would be dropped (rolls back)
     */
    public static void requireStillWritten(EObject target, EStructuralFeature feature, EStructuralFeature binding,
        String fqn)
    {
        AdoptedStatePolicy.requireStillWritten(target, feature, binding, fqn);
    }

    // ================================ helpers ================================

    /**
     * The qualifier values of a type description or a type extension, copied out of the model: a value of
     * this class crosses from the base's read transaction into the extension's write, a live base object
     * never does. {@code null} parts are qualifiers the type does not carry.
     */
    static final class Qualifiers
    {
        static final Qualifiers NONE = new Qualifiers(null, null, null, null, null, null, null, null);

        final Integer stringLength;
        final Boolean stringFixed;
        final Integer numberPrecision;
        final Integer numberScale;
        final Boolean numberNonNegative;
        final DateFractions dateFractions;
        final Integer binaryLength;
        final Boolean binaryFixed;

        Qualifiers(Integer stringLength, Boolean stringFixed, Integer numberPrecision, Integer numberScale, // NOSONAR a value of the four qualifier sets
            Boolean numberNonNegative, DateFractions dateFractions, Integer binaryLength, Boolean binaryFixed)
        {
            this.stringLength = stringLength;
            this.stringFixed = stringFixed;
            this.numberPrecision = numberPrecision;
            this.numberScale = numberScale;
            this.numberNonNegative = numberNonNegative;
            this.dateFractions = dateFractions;
            this.binaryLength = binaryLength;
            this.binaryFixed = binaryFixed;
        }

        static Qualifiers of(TypeDescription type)
        {
            return type == null ? NONE
                : AdoptedQualifierValues.of(type.getStringQualifiers(), type.getNumberQualifiers(), type.getDateQualifiers(),
                    type.getBinaryQualifiers());
        }

        static Qualifiers of(TypeDescriptionExtension type)
        {
            return type == null ? NONE
                : AdoptedQualifierValues.of(type.getStringQualifiers(), type.getNumberQualifiers(), type.getDateQualifiers(),
                    type.getBinaryQualifiers());
        }

        void applyTo(TypeDescription description)
        {
            AdoptedQualifierValues.applyTo(description, this);
        }

        /** Whether these values carry the qualifiers of the kind {@code typeName} names. */
        boolean has(String typeName)
        {
            switch (typeName)
            {
                case AdoptedTypeComposition.STRING:
                    return stringLength != null;
                case AdoptedTypeComposition.NUMBER:
                    return numberPrecision != null;
                case AdoptedTypeComposition.DATE:
                    return dateFractions != null;
                case AdoptedTypeComposition.BINARY:
                    return binaryLength != null;
                default:
                    return false;
            }
        }

        /**
         * Whether these (requested) qualifiers of the kind {@code typeName} names differ from {@code stands}.
         * Qualifiers a request does not carry do not differ: they are the ones the type stands with. A Date
         * without qualifiers is a date and time, as the platform reads it.
         */
        boolean differ(String typeName, Qualifiers stands)
        {
            switch (typeName)
            {
                case AdoptedTypeComposition.STRING:
                    return stringLength != null && !(Objects.equals(stringLength, stands.stringLength)
                        && Objects.equals(stringFixed, stands.stringFixed));
                case AdoptedTypeComposition.NUMBER:
                    return numberPrecision != null && !(Objects.equals(numberPrecision, stands.numberPrecision)
                        && Objects.equals(numberScale, stands.numberScale)
                        && Objects.equals(numberNonNegative, stands.numberNonNegative));
                case AdoptedTypeComposition.DATE:
                    return dateFractions != null && dateFractions != (stands.dateFractions == null
                        ? DateFractions.DATE_TIME : stands.dateFractions);
                case AdoptedTypeComposition.BINARY:
                    return binaryLength != null && !(Objects.equals(binaryLength, stands.binaryLength)
                        && Objects.equals(binaryFixed, stands.binaryFixed));
                default:
                    return false;
            }
        }

        /** How the type of the kind {@code typeName} names stands with these qualifiers, for a message. */
        String spell(String typeName)
        {
            switch (typeName)
            {
                case AdoptedTypeComposition.STRING:
                    return spellLength(AdoptedTypeComposition.STRING, stringLength, stringFixed);
                case AdoptedTypeComposition.NUMBER:
                    return spellNumber(numberPrecision, numberScale, numberNonNegative);
                case AdoptedTypeComposition.DATE:
                    return dateFractions == null ? AdoptedTypeComposition.DATE : AdoptedTypeComposition.DATE + "(" + dateFractions.getName() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
                case AdoptedTypeComposition.BINARY:
                    return spellLength(AdoptedTypeComposition.BINARY, binaryLength, binaryFixed);
                default:
                    return typeName;
            }
        }

        private static String spellLength(String name, Integer length, Boolean fixed)
        {
            if (length == null)
            {
                return name;
            }
            return name + "(" + length + (Boolean.TRUE.equals(fixed) ? ", fixed" : "") + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }

        /** How a Number stands with the given precision, scale and sign qualifiers, for a message. */
        private static String spellNumber(Integer precision, Integer scale, Boolean nonNegative)
        {
            if (precision == null)
            {
                return AdoptedTypeComposition.NUMBER;
            }
            return AdoptedTypeComposition.NUMBER + "(" + precision + ", " + scale //$NON-NLS-1$ //$NON-NLS-2$
                + (Boolean.TRUE.equals(nonNegative) ? ", nonNegative" : "") + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        @Override
        public boolean equals(Object other)
        {
            if (!(other instanceof Qualifiers))
            {
                return false;
            }
            Qualifiers that = (Qualifiers)other;
            return Objects.equals(stringLength, that.stringLength) && Objects.equals(stringFixed, that.stringFixed)
                && Objects.equals(numberPrecision, that.numberPrecision) && Objects.equals(numberScale, that.numberScale)
                && Objects.equals(numberNonNegative, that.numberNonNegative) && dateFractions == that.dateFractions
                && Objects.equals(binaryLength, that.binaryLength) && Objects.equals(binaryFixed, that.binaryFixed);
        }

        @Override
        public int hashCode()
        {
            return Objects.hash(stringLength, stringFixed, numberPrecision, numberScale, numberNonNegative,
                dateFractions, binaryLength, binaryFixed);
        }
    }

    // ================================ the platform ================================

    /** What the base configuration holds for an adopted object's property: names and values only. */
    static final class BaseRead
    {
        /** How the read ended. */
        enum Status
        {
            /** The base object was found and read. */
            FOUND,
            /** The base project, or its model, is not ready. */
            BASE_NOT_READY,
            /** EDT does not find the base object of the adopted copy. */
            NOT_FOUND,
            /** A service is missing, or the read failed. */
            UNAVAILABLE
        }

        final Status status;
        final String detail;
        final List<String> typeNames;
        final List<Boolean> typeSets;
        final Qualifiers qualifiers;

        BaseRead(Status status, String detail, List<String> typeNames, List<Boolean> typeSets,
            Qualifiers qualifiers)
        {
            this.status = status;
            this.detail = detail;
            this.typeNames = Collections.unmodifiableList(new ArrayList<>(typeNames));
            this.typeSets = Collections.unmodifiableList(new ArrayList<>(typeSets));
            this.qualifiers = qualifiers;
        }

        static BaseRead found(List<String> typeNames, List<Boolean> typeSets, Qualifiers qualifiers)
        {
            return new BaseRead(Status.FOUND, null, typeNames, typeSets, qualifiers);
        }

        static BaseRead notReady()
        {
            return new BaseRead(Status.BASE_NOT_READY, null, List.of(), List.of(), Qualifiers.NONE);
        }

        static BaseRead notFound()
        {
            return new BaseRead(Status.NOT_FOUND, null, List.of(), List.of(), Qualifiers.NONE);
        }

        static BaseRead unavailable(String detail)
        {
            return new BaseRead(Status.UNAVAILABLE, detail, List.of(), List.of(), Qualifiers.NONE);
        }
    }

    /** How EDT's type information describes one type of a type feature. */
    static final class TypeInfoView
    {
        final boolean single;
        final boolean strongSingle;

        TypeInfoView(boolean single, boolean strongSingle)
        {
            this.single = single;
            this.strongSingle = strongSingle;
        }
    }

    /** EDT's type information for one type feature: the types its editor lists, and whether it mixes single ones. */
    interface TypeInfos
    {
        /** @return whether single types may be combined with others in this feature */
        boolean mixSingleEnable();

        /**
         * @param typeName the English type name
         * @param typeSet whether the type is a type set
         * @return how EDT describes it, or {@code null} when EDT does not list it
         */
        TypeInfoView info(String typeName, boolean typeSet);
    }

    /**
     * The platform calls the router makes, behind one seam so a test can decide every case against an
     * in-memory model. Package-visible: only the tests, in this package, supply another one.
     */
    interface Environment
    {
        /**
         * @param owner the adopted object
         * @param feature the native feature
         * @param version the runtime version
         * @return the extension states EDT offers for it ({@link com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider#getPropertyTypes}),
         *     or {@code null} when the service is not available
         */
        Collection<MdPropertyType> propertyTypes(EObject owner, EStructuralFeature feature, Version version);

        /**
         * Reads what the base configuration holds for {@code feature} of the base object of {@code adopted}, in
         * a read transaction on the BASE project's model.
         *
         * @param extensionProject the extension project
         * @param adopted the adopted object
         * @param feature the native feature
         * @return the read; never {@code null}
         */
        BaseRead readBase(IProject extensionProject, MdObject adopted, EStructuralFeature feature);

        /**
         * @param owner the adopted object
         * @param feature its type feature
         * @return EDT's type information for it, or {@code null} when it is not available
         */
        TypeInfos typeInfos(MdObject owner, EStructuralFeature feature);

        /**
         * Builds one event-subscription source by its type name in the extension (an object the extension
         * adopted or owns).
         *
         * @param request the call
         * @param typeName the English type name, e.g. {@code DocumentObject.Invoice}
         * @return the item, or {@code null} when the extension cannot build it
         */
        TypeItem buildSourceItem(Request request, String typeName);

        default TypeItem buildFeatureItem(Request request, String typeName)
        {
            return buildSourceItem(request, typeName);
        }

        /** @return EDT's adopted-property access, or {@code null} when it is not available */
        IMdAdoptedPropertyAccess access();

        /**
         * @param extensionProject the extension project
         * @return the name of its base configuration project, or {@code null} when it cannot be told
         */
        String baseProjectName(IProject extensionProject);
    }

    static final Environment PLATFORM = AdoptedPlatform.INSTANCE;

    record BaseValue<T>(BaseRead.Status status, String detail, T value)
    {
        String statusText()
        {
            return switch (status)
            {
                case BASE_NOT_READY -> "base project is unavailable or still loading; check list_projects";
                case NOT_FOUND -> "EDT cannot find the base object; check the adoption";
                case UNAVAILABLE -> detail;
                case FOUND -> "";
            };
        }
    }
}
