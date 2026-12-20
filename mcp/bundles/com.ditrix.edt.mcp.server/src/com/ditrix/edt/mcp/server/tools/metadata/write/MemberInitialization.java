/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Props;

import java.util.Map;
import java.util.UUID;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.DcsMainSchemaOwner;

/** Chooses the factory or plain model initializer for an owned metadata child. */
public final class MemberInitialization
{
    private MemberInitialization() {}

    /**
     * Immutable inputs for building one member child inside the write transaction, grouping the
     * arguments so the child-creation helpers stay within the parameter limit.
     */
    public static final class MemberChildSpec
    {
        public final IModelObjectFactory factory;
        public final EClass elementType;
        public final EObject owner;
        public final Version version;
        public final String name;
        public final Props props;
        /** The resolved synonyms, code to text; {@code null} or empty when none. */
        public final Map<String, String> synonyms;
        public final EStructuralFeature feature;
        /** The platform type provider a member left without its mandatory type is defaulted with. */
        public final IEObjectProvider typeProvider;

        /**
         * The spec the write transaction builds: the type provider is the platform's one for the
         * project's version, looked up only for a member with a value type
         * ({@link MemberTypeDefaults#typeProviderFor}).
         */
        public MemberChildSpec(IModelObjectFactory factory, EClass elementType, EObject owner, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version, String name, Props props, Map<String, String> synonyms,
            EStructuralFeature feature)
        {
            this(factory, elementType, owner, version, name, props, synonyms, feature,
                MemberTypeDefaults.typeProviderFor(elementType, version));
        }

        /** A spec with an explicit type provider (the headless tests pass a mocked one). */
        public MemberChildSpec(IModelObjectFactory factory, EClass elementType, EObject owner, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version, String name, Props props, Map<String, String> synonyms,
            EStructuralFeature feature, IEObjectProvider typeProvider)
        {
            this.factory = factory;
            this.elementType = elementType;
            this.owner = owner;
            this.version = version;
            this.name = name;
            this.props = props;
            this.synonyms = synonyms;
            this.feature = feature;
            this.typeProvider = typeProvider;
        }
    }

    /**
     * Creates and attaches one member child to its (tx-fetched) owner, dispatching to the
     * factory-initialized or the plain construction path ({@link #isFactoryInitializedChild}).
     * Performs the irreversible BM mutation; runs inside the write transaction at the same point the
     * inline code did.
     *
     * @return the created child
     */
    public static MdObject createMemberChild(MemberChildSpec spec)
    {
        // prepareMainSchema judged an adopted report's main-DCS state in the preparation read; it can become None
        // before this transaction, and EDT's .mdo writer would then drop the reference (issue #919). Recheck the
        // transaction-local owner before anything is created, so a refusal rolls back a clean no-op.
        if (spec.props.setAsDefault && MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(spec.elementType))
        {
            AdoptedPropertyRouter.requireStillWritten(spec.owner, DcsMainSchemaOwner.feature(spec.owner), null, null);
        }
        return isFactoryInitializedChild(spec.elementType) ? createFactoryInitializedChild(spec)
            : createPlainChild(spec);
    }

    /**
     * Factory-initialized member path (Form / Template / Recalculation, and every member with a value
     * type): the parent-aware factory hands the member to its OWNER's type initializer, which wires
     * the designer defaults - a Recalculation's produced types, an attribute's or a dimension's type
     * and input flags. A bare create is the fallback when the factory declines, and a member left
     * without its mandatory type gets the per-kind default ({@link MemberTypeDefaults#ensureMandatoryType}). Explicit
     * synonym / comment are applied after the factory, so they win. Performs the BM mutation inside
     * the write transaction.
     *
     * @return the created and attached child
     */
    private static MdObject createFactoryInitializedChild(MemberChildSpec spec)
    {
        MdObject child = (MdObject)spec.factory.create(spec.elementType, spec.owner, spec.version);
        if (child == null)
        {
            child = (MdObject)EcoreUtil.create(spec.elementType);
        }
        child.setName(spec.name);
        if (child.getUuid() == null)
        {
            child.setUuid(UUID.randomUUID());
        }
        // The factory does not default a template's type; set the platform default.
        if (child instanceof BasicTemplate && ((BasicTemplate)child).getTemplateType() == null)
        {
            ((BasicTemplate)child).setTemplateType(TemplateType.SPREADSHEET_DOCUMENT);
        }
        MemberTypeDefaults.ensureMandatoryType(child, spec.typeProvider);
        CreationFeatures.applyScalarProps(child, spec.props, spec.synonyms);
        CreationFeatures.addToFeature(spec.owner, spec.feature, child);
        // setAsDefault was validated by prepareMainSchema (issue #919): the report now points at its new DCS.
        if (spec.props.setAsDefault && child instanceof BasicTemplate)
        {
            DcsMainSchemaOwner.setMain(spec.owner, (BasicTemplate)child);
        }
        spec.factory.fillDefaultReferences(child);
        return child;
    }

    /**
     * Plain member path (EnumValue, Command, TabularSection, ...: the members with no value type): a
     * bare {@code EcoreUtil.create}, named, given a UUID and attached. Performs the BM mutation inside
     * the write transaction.
     *
     * @return the created and attached child
     */
    private static MdObject createPlainChild(MemberChildSpec spec)
    {
        MdObject child = (MdObject)EcoreUtil.create(spec.elementType);
        child.setName(spec.name);
        child.setUuid(UUID.randomUUID());
        CreationFeatures.applyScalarProps(child, spec.props, spec.synonyms);
        CreationFeatures.addToFeature(spec.owner, spec.feature, child);
        return child;
    }

    // ---- form-content member creation (the cross-model hop into the editable Form) ---------------

    /**
     * A child whose valid default content must be wired by the model-object factory rather than by a
     * bare {@code EcoreUtil.create}: a Recalculation needs its produced types, a Form its form type, a
     * Template its template type, and every member with a value type ({@link MemberTypeDefaults#carriesMandatoryType})
     * its type. These are CONTAINED objects - the platform serializes them inline in the owner's
     * {@code .mdo}, like other members (empirically: a Recalculation lands as
     * {@code <recalculations><producedTypes/><name/></...>} inside the register file) - but creating
     * them with {@code EcoreUtil.create} would leave them ill-formed: a register dimension without a
     * type breaks EDT's derived data for the whole register (issue #700). Plain members (EnumValue,
     * Command, TabularSection, ...) are everything else. The classification keys off the platform
     * base types and the metamodel, so it is robust to the concrete owner-specific element subtypes.
     */
    private static boolean isFactoryInitializedChild(EClass elementType)
    {
        return MdClassPackage.Literals.BASIC_FORM.isSuperTypeOf(elementType)
            || MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(elementType)
            || MdClassPackage.Literals.RECALCULATION.isSuperTypeOf(elementType)
            || MemberTypeDefaults.carriesMandatoryType(elementType);
    }
}
