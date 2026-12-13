/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;

/** Resolves object-form and dynamic-list model types. */
public final class MetadataTypeObjects
{
    private MetadataTypeObjects()
    {
    }

    /**
     * The English-singular TYPE tokens whose object form carries a main {@code Object} attribute of type
     * {@code <Type>Object.<Name>} - the reference / object metadata kinds with an object module (Catalog,
     * Document, the three ChartOf* plans, ExchangePlan, BusinessProcess, Task) plus Report / DataProcessor
     * (whose object form's main attribute is likewise {@code ReportObject} / {@code DataProcessorObject}).
     * Record-based owners (Information / Accumulation / Accounting / Calculation registers), Constant,
     * Enum, etc. are deliberately EXCLUDED: their object/record form's main data source is not a
     * {@code <Type>Object} value type, so seeding an {@code Object} attribute there would be semantically
     * wrong (issue #208 review).
     */
    private static final Set<String> OBJECT_FORM_TYPES = new HashSet<>(Arrays.asList(
        "Catalog", "Document", "ChartOfCharacteristicTypes", "ChartOfAccounts", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "ChartOfCalculationTypes", "ExchangePlan", "BusinessProcess", "Task", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "Report", "DataProcessor", //$NON-NLS-1$ //$NON-NLS-2$
        // The standalone twins: an external data processor / report has exactly the same object
        // form with a main Object attribute (the committed ExternalObjects fixture is that shape),
        // and its produced types carry the objectType the seed reads. Leaving them out made
        // generateContent=true silently seed nothing on an external owner (issue #309 review).
        "ExternalDataProcessor", "ExternalReport")); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Whether a metadata owner addressed by {@code englishSingularType} (the canonical English-singular
     * TYPE token, e.g. {@code Catalog} / {@code Document}) has an object form whose main attribute is the
     * {@code Object} attribute of type {@code <Type>Object.<Name>}. Only for such owners may
     * {@code create_metadata}'s {@code generateContent} seed the main {@code Object} attribute; for any
     * other owner (registers, Constant, ...) the object-form {@code Object} attribute does not apply, so
     * the seed must be skipped. The check is on the static type KIND, not on a runtime proxy resolve (a
     * Catalog created in the same BM transaction may not yet resolve its {@code CatalogObject.X} proxy, but
     * it IS an object-form type and must still be seeded). See issue #208.
     *
     * @param englishSingularType the owner's English-singular TYPE token, or {@code null}
     * @return {@code true} when the owner carries a {@code <Type>Object} main form attribute
     */
    public static boolean hasObjectFormMainAttribute(String englishSingularType)
    {
        return englishSingularType != null && OBJECT_FORM_TYPES.contains(englishSingularType);
    }

    /**
     * Builds a {@link TypeDescription} carrying ONLY the {@code DynamicList} platform pseudo-type - the
     * value type a form list attribute uses ({@code <types>DynamicList</types>} on disk). Reuses the
     * same platform type provider as {@link MetadataTypeBuilder#build}. Returns {@code null} when the platform version is
     * unknown, the provider is unavailable, or the platform does not expose a {@code DynamicList} type
     * proxy; the caller then relies on the {@code DynamicListExtInfo} alone (which EDT also accepts as a
     * dynamic list). The returned object is an mcore {@code TypeDescription} ready to {@code eSet} onto a
     * form attribute's {@code valueType} feature.
     *
     * @param version the platform version (to create the type proxy)
     * @return the dynamic-list type description, or {@code null} when it cannot be built
     */
    public static EObject dynamicListType(Version version)
    {
        if (version == null)
        {
            return null;
        }
        IEObjectProvider provider =
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version);
        if (provider == null)
        {
            return null;
        }
        EObject proxy = provider.createProxy(MetadataTypeNames.DYNAMIC_LIST_TYPE);
        if (!(proxy instanceof TypeItem))
        {
            return null;
        }
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        td.getTypes().add((TypeItem)proxy);
        return td;
    }

    /**
     * Builds a {@link TypeDescription} carrying ONLY the OBJECT value-type of {@code owner} - the type the
     * main {@code Object} attribute of a managed object form carries
     * ({@code <types><Type>Object.<Name></types>} on disk, e.g. {@code DocumentObject.Invoice} /
     * {@code CatalogObject.Goods}). The object type is taken from the owner's OWN produced types (the same
     * path {@code MetadataReferenceService.collectProducedTypesReferences} uses), NOT synthesized from a
     * type token: {@link MdClassUtil#getProducedTypes} returns the owner's derived {@link MdTypes}, and
     * the holder's generic {@code objectType} feature carries an {@link MdType} whose
     * {@link MdType#getType() Type} is the {@code <Type>Object.<Name>} value the attribute needs. The owner
     * is a PRE-EXISTING object resolved inside the same BM transaction, so its produced-types derived data
     * is already computed and resolvable here.
     * <p>
     * Mirrors the working {@link MetadataTypeDispatch#addType} Ref path: the model-owned {@code Type} is added straight into a
     * fresh {@code TypeDescription}'s {@code getTypes()} - a NON-containment reference list, so the type is
     * SHARED (not detached from the owner's produced types). Returns {@code null} when the owner is blank,
     * has no produced object type yet, or is not an object-form owner (the caller then seeds the attribute
     * without a value type rather than failing). The returned object is an mcore {@code TypeDescription}
     * ready to {@code eSet} onto a form attribute's {@code valueType} feature. Never throws
     * (unattended-safe). The wrong path would be {@code MdTypeUtil.getRefType}, which yields the REF type
     * ({@code CatalogRef.X}); the main {@code Object} attribute needs the OBJECT type
     * ({@code <Type>Object.<Name>}) from the holder's {@code objectType} feature.
     *
     * @param owner the owner metadata object (re-fetched inside the active BM transaction), or {@code null}
     * @return the object value-type description, or {@code null} when it cannot be built
     */
    public static EObject objectType(EObject owner)
    {
        if (!(owner instanceof MdObject))
        {
            return null;
        }
        // The produced-types holder is a per-kind subtype (CatalogTypes, DocumentTypes,
        // DataProcessorTypes, ...), and not every subtype extends BasicDbObjectTypes. Read the
        // common EMF feature generically through eGet instead of gating on a generated subtype.
        Type objType = modelProducedType((MdObject)owner, "objectType"); //$NON-NLS-1$
        if (objType == null)
        {
            return null;
        }
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        // getTypes() is a NON-containment reference list, so the model-owned Type is SHARED, not detached
        // (the same way the Ref path adds MdTypeUtil.getRefType(target) - itself a model-owned Type).
        td.getTypes().add(objType);
        return td;
    }

    /** Reads one model-owned produced {@link Type} through its holder's generic EMF feature. */
    private static Type modelProducedType(MdObject owner, String featureName)
    {
        try
        {
            MdTypes producedTypes = MdClassUtil.getProducedTypes(owner);
            MdType mdType = MetadataTypeReference.featureValue(producedTypes, featureName, MdType.class);
            return mdType != null ? mdType.getType() : null;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
