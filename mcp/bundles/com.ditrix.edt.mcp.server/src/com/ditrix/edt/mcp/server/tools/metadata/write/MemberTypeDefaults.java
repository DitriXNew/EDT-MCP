/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Supplies platform-aware defaults for members whose type cannot be omitted. */
public final class MemberTypeDefaults
{
    private MemberTypeDefaults() {}

    /** The name of a member's value-type feature in the metamodel ({@code contains TypeDescription[1] type}). */
    private static final String TYPE_FEATURE = "type"; //$NON-NLS-1$

    /**
     * The member's MANDATORY value-type feature: a required, contained {@code TypeDescription} named
     * {@code type}, or {@code null} when the class has none. Read from the metamodel rather than
     * listed: every {@code BasicFeature} has it (attributes, dimensions, resources, tabular-section
     * and addressing attributes, accounting flags), and so does {@code SequenceDimension}, which is
     * NOT a {@code BasicFeature} ({@code MdClass.xcore}). A command's parameter type is a different,
     * optional feature, so a command does not qualify.
     *
     * @param eClass the member's class
     * @return the type feature, or {@code null}
     */
    static EReference mandatoryTypeFeature(EClass eClass)
    {
        EStructuralFeature feature = eClass.getEStructuralFeature(TYPE_FEATURE);
        if (feature instanceof EReference reference && reference.isContainment() && reference.isRequired()
            && McorePackage.Literals.TYPE_DESCRIPTION.isSuperTypeOf(reference.getEReferenceType()))
        {
            return reference;
        }
        return null;
    }

    /**
     * Whether a member of {@code elementType} must carry a value type ({@link #mandatoryTypeFeature}).
     *
     * @param elementType the member's class
     * @return {@code true} for a member with a mandatory value type
     */
    public static boolean carriesMandatoryType(EClass elementType)
    {
        return mandatoryTypeFeature(elementType) != null;
    }

    /**
     * The platform type provider {@link #ensureMandatoryType} defaults a member's type with: the
     * registry's {@code TypeItem} provider for the project's version - the one the owner initializers
     * and {@link MetadataTypeBuilder#build} use - or {@code null} for a member without a value type
     * (it needs none) or an unknown version.
     *
     * @param elementType the member's class
     * @param version the project's platform version (may be {@code null})
     * @return the type provider, or {@code null}
     */
    public static IEObjectProvider typeProviderFor(EClass elementType, Version version)
    {
        return carriesMandatoryType(elementType) && version != null
            ? IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version) : null;
    }

    /**
     * Gives an object (a member, or a top object such as a SessionParameter) that must carry a value
     * type, but has none, the designer's default for its kind ({@link #defaultTypeSpec}). This is the
     * fallback for a factory that declined (an
     * initializer's {@code IllegalArgumentException} reaches us as {@code null}) or returned its bare
     * fallback object; a type the owner's initializer did set is kept. Runs inside the write
     * transaction, before the object is attached.
     *
     * @param member the new object
     * @param typeProvider the platform type provider for the project's version (may be {@code null})
     * @throws IllegalStateException when the default type cannot be built - the create is then rolled
     *     back rather than writing an object without its mandatory type
     */
    static void ensureMandatoryType(MdObject member, IEObjectProvider typeProvider)
    {
        EReference typeFeature = mandatoryTypeFeature(member.eClass());
        if (typeFeature == null || member.eGet(typeFeature) != null)
        {
            return;
        }
        // CubeInitializer starts a dimension with an empty type description.
        if (MdClassPackage.Literals.DIMENSION.isSuperTypeOf(member.eClass()))
        {
            member.eSet(typeFeature, McoreFactory.eINSTANCE.createTypeDescription());
            return;
        }
        MetadataTypeBuilder.Result built = MetadataTypeBuilder.buildWithProvider(
            defaultTypeSpec(member.eClass()), typeProvider, null, null, false,
            MetadataTypeBuilder.TypeTarget.METADATA);
        if (built.error != null)
        {
            throw built.asException("Cannot set the default type of the new " + member.eClass().getName() //$NON-NLS-1$
                + " '" + member.getName() + "': " + built.error); //$NON-NLS-1$ //$NON-NLS-2$
        }
        member.eSet(typeFeature, built.typeDescription);
    }

    /** The default length of a string member and the default precision of a numeric resource. */
    private static final int DEFAULT_TYPE_SIZE = 10;

    /**
     * The designer's default value type for a new object of {@code memberClass}, as the
     * {@code create_metadata} type spec ({@code {types:[{kind, ...}]}}). It mirrors EDT's type
     * initializers ({@code com._1c.g5.v8.dt.md.model.*Initializer}): {@code Number(10,0)} for an
     * accumulation, accounting or calculation register resource; {@code Boolean} for a chart of
     * accounts' accounting flag and ext-dimension accounting flag; {@code String(10)} for every other
     * member - attributes, dimensions, an information register's resource, tabular-section and
     * addressing attributes, a sequence's dimension, and a SessionParameter (EDT's New Session
     * Parameter wizard: String, length 10, variable).
     *
     * @param memberClass the member's class
     * @return the type spec
     */
    public static JsonObject defaultTypeSpec(EClass memberClass)
    {
        JsonObject item = new JsonObject();
        if (MdClassPackage.Literals.ACCUMULATION_REGISTER_RESOURCE.isSuperTypeOf(memberClass)
            || MdClassPackage.Literals.ACCOUNTING_REGISTER_RESOURCE.isSuperTypeOf(memberClass)
            || MdClassPackage.Literals.CALCULATION_REGISTER_RESOURCE.isSuperTypeOf(memberClass))
        {
            item.addProperty("kind", "Number"); //$NON-NLS-1$ //$NON-NLS-2$
            item.addProperty("precision", DEFAULT_TYPE_SIZE); //$NON-NLS-1$
            item.addProperty("scale", 0); //$NON-NLS-1$
        }
        else if (MdClassPackage.Literals.ACCOUNTING_FLAG.isSuperTypeOf(memberClass)
            || MdClassPackage.Literals.EXT_DIMENSION_ACCOUNTING_FLAG.isSuperTypeOf(memberClass))
        {
            item.addProperty("kind", "Boolean"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            item.addProperty("kind", "String"); //$NON-NLS-1$ //$NON-NLS-2$
            item.addProperty("length", DEFAULT_TYPE_SIZE); //$NON-NLS-1$
        }
        JsonArray types = new JsonArray();
        types.add(item);
        JsonObject spec = new JsonObject();
        spec.add("types", types); //$NON-NLS-1$
        return spec;
    }

    // ---- helpers --------------------------------------------------------------------------------
}
