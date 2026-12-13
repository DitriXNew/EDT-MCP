/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;

/** Seeds the main object attribute with its owner type and designer defaults. */
final class FormObjectAttribute
{
    private FormObjectAttribute()
    {
    }

    /** The English programmatic Name of a managed object form's main attribute. */
    private static final String MAIN_ATTRIBUTE_NAME_EN = "Object"; //$NON-NLS-1$
    /** The form attribute's "store the value with the form's data" flag (the main Object carries it). */
    private static final String FEATURE_SAVED_DATA = "savedData"; //$NON-NLS-1$

    /**
     * Seeds the form's main {@code Object} attribute the way the designer's object-form wizard does -
     * a near-copy of {@link #createAttribute} / the {@code configureDynamicListQuery} main-attribute
     * path, fully reflective (no {@code form.model} import). A no-op when the owner is not an object-form
     * type (see {@link MetadataTypeObjects#hasObjectFormMainAttribute}), the form does not expose the
     * {@code attributes} feature, or it already has a main attribute. Package-visible for the headless
     * test.
     * <p>
     * The seeded attribute carries the full flag set a designer object form persists for its predefined
     * {@code Object} attribute: {@code main = true}, {@code savedData = true}, and the presentation flags
     * {@code view.common = true} / {@code edit.common = true} (each an {@code AdjustableBoolean} - "use"),
     * so the generated attribute is byte-identical to the designer's (verified against the committed
     * fixture {@code Catalogs/Catalog/Forms/ItemForm/Form.form}). Issue #208.
     *
     * @param content the content form being built (tx-bound when called from {@link FormObjectWriter#createForm})
     * @param russianAutoNames whether the configuration script variant is Russian (Name {@code Объект})
     * @param ownerEnglishType the owner's English-singular TYPE token, or {@code null}/blank (the
     *     object-form-type GATE; the value type itself comes from {@code owner}'s produced types)
     * @param owner the owner metadata object (re-fetched inside the active BM transaction), or
     *     {@code null} when called headless - the value type is then left unset, the seed still applies
     * @param version the platform version - only used by the {@link #objectTypeByName} fallback below
     *     (selects the TYPE_ITEM provider); may be {@code null} (then the fallback is skipped too)
     */
    static void seedMainObjectAttribute(EObject content, boolean russianAutoNames,
        String ownerEnglishType, EObject owner, Version version)
    {
        // Only an object-form owner (Catalog / Document / ChartOf* / ExchangePlan / BusinessProcess /
        // Task / Report / DataProcessor) carries a main Object attribute of type <Type>Object.<Name>.
        // For a record-based owner (Information / Accumulation / Accounting / Calculation register),
        // Constant, or any other type the Object attribute does not apply, so seed nothing rather than a
        // misnamed / value-type-less main attribute (issue #208). The gate is on the static type KIND,
        // not on a runtime proxy resolve: a Catalog created in the SAME transaction may not yet resolve
        // its CatalogObject.X proxy, but it IS an object-form type and must still be seeded.
        if (!MetadataTypeObjects.hasObjectFormMainAttribute(ownerEnglishType))
        {
            return;
        }
        if (content.eClass().getEStructuralFeature(FEATURE_ATTRIBUTES) == null
            || FormRootExtInfo.hasMainAttribute(content))
        {
            return;
        }
        EObject attr = FormModelAccess.createFromFeatureType(content, FEATURE_ATTRIBUTES);
        if (attr == null)
        {
            return;
        }
        FormModelValues.setStringFeature(attr, FEATURE_NAME, russianAutoNames ? RU_MAIN_ATTRIBUTE_NAME
            : MAIN_ATTRIBUTE_NAME_EN);
        FormModelValues.setIntFeature(attr, FEATURE_ID, FormIdAllocation.nextAttributeId(content));
        bindObjectType(attr, owner, ownerEnglishType, version);
        FormModelValues.setBooleanFeature(attr, FEATURE_MAIN, true);
        FormModelValues.setBooleanFeature(attr, FEATURE_SAVED_DATA, true);
        // The designer's predefined Object attribute also carries view/edit = common("use"), so the
        // generated attribute is byte-identical to a designer-built object form (issue #208). These are
        // the same AbstractFormAttribute defaults every other new attribute needs, so they come from the
        // one shared helper rather than a copy that can drift out of step (issue #382).
        FormAttributeWriter.applyFormAttributeDefaults(attr);
        FormModelAccess.addToList(content, FEATURE_ATTRIBUTES, attr);
        // The designer pairs a root ext-info with the main attribute it just seeded (#591).
        FormRootExtInfo.syncFormExtInfo(content);
    }

    private static void bindObjectType(EObject attr, EObject owner, String ownerEnglishType, Version version)
    {
        // The value type is <Type>Object.<Name> (e.g. DocumentObject.Invoice), taken from the owner's OWN
        // produced object type (MdClassUtil.getProducedTypes -> BasicDbObjectTypes.getObjectType). That
        // path never materializes for an object CREATED IN AN EXTENSION project (issue #262) - its
        // derived produced-types data does not carry an object type the same way a base-config object's
        // does - so a null result here falls back to resolving the SAME value type directly BY NAME
        // (objectTypeByName). Left unset only when BOTH paths fail (owner is null / headless, or the
        // platform genuinely has no such type), which is now reported loudly instead of a silent skip.
        String ownerName = (owner instanceof MdObject) ? ((MdObject)owner).getName() : null;
        EObject objectType = MetadataTypeObjects.objectType(owner);
        if (objectType == null)
        {
            objectType = objectTypeByName(ownerEnglishType, ownerName, owner, version);
        }
        EStructuralFeature valueTypeFeature = attr.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        if (objectType != null && valueTypeFeature instanceof EReference)
        {
            attr.eSet(valueTypeFeature, objectType);
        }
        else if (objectType == null)
        {
            // Neither the produced-types path nor the by-name fallback resolved a value type - say so
            // loudly (naming the owner) instead of the previous silent skip, so the gap is diagnosable
            // rather than surfacing only as a cascade of downstream form-validation markers. Issue #262.
            String fallbackLabel = ownerName != null ? ownerEnglishType + "." + ownerName : "<unknown>"; //$NON-NLS-1$ //$NON-NLS-2$
            String ownerLabel = (owner instanceof IBmObject) ? ((IBmObject)owner).bmGetFqn() : fallbackLabel;
            Log.warning("create_metadata form-object seeding could not resolve the main Object " //$NON-NLS-1$
                + "attribute's value type for owner '" + ownerLabel + "'; the attribute was left untyped"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Fallback for {@link MetadataTypeObjects#objectType(EObject)} when the owner's produced object type
     * has not materialized (issue #262): an object CREATED IN AN EXTENSION project never resolves a
     * produced {@code <Type>Object.<Name>} proxy through {@code MdClassUtil.getProducedTypes} the way a
     * base-configuration object does. Resolves the SAME value type directly BY NAME
     * ({@code <Kind>Object.<Name>}, e.g. {@code DataProcessorObject.MyDataProcessor}) through the
     * platform {@code TYPE_ITEM} provider - the identical by-name mechanism {@link FormEventCatalog#resolveType} already
     * uses elsewhere in this file to resolve a form element's platform base type ({@code createProxy} +
     * {@code EcoreUtil.resolve} against a live context). {@code owner} doubles as the resolve context (it
     * is tx-bound / resource-set-attached whenever this runs for real); {@code null} is tolerated (the
     * resolve then simply cannot succeed, mirroring {@link MetadataTypeObjects#objectType}'s own
     * unattended-safe contract). Never throws.
     *
     * @param ownerEnglishType the owner's English-singular TYPE token (e.g. {@code DataProcessor}), or
     *     {@code null}/blank
     * @param ownerName the owner object's programmatic Name, or {@code null}/blank
     * @param owner the resolve context (normally the owner itself), or {@code null}
     * @param version the platform version (selects the {@code TYPE_ITEM} provider), or {@code null}
     * @return a fresh {@code TypeDescription} carrying the resolved type, or {@code null} when any input
     *     is missing or the platform does not know a type by that name either
     */
    static EObject objectTypeByName(String ownerEnglishType, String ownerName, EObject owner, Version version)
    {
        if (ownerEnglishType == null || ownerEnglishType.isEmpty() || ownerName == null || ownerName.isEmpty()
            || version == null)
        {
            return null;
        }
        IEObjectProvider provider =
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version);
        if (provider == null)
        {
            return null;
        }
        String objectTypeName = objectTypeName(ownerEnglishType, ownerName);
        EObject resolved = FormEventCatalog.resolveType(provider, owner, objectTypeName);
        if (!(resolved instanceof TypeItem))
        {
            // The platform TYPE_ITEM provider only knows PLATFORM type names - createProxy throws
            // "unknown name" for configuration-produced types, so there is no further fallback here.
            // The real #262 fix lives in MetadataTypeObjects.objectType (the generic eGet path).
            return null;
        }
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        // getTypes() is a NON-containment reference list, like MetadataTypeObjects#objectType's own
        // TypeDescription build - the resolved platform Type is SHARED, not detached.
        td.getTypes().add((TypeItem)resolved);
        return td;
    }

    private static String objectTypeName(String ownerEnglishType, String ownerName)
    {
        // A STANDALONE type (external data processor / report) names its object type WITHOUT the
        // "Object" suffix in the DT model - ExternalDataProcessor.<Name>, not
        // ExternalDataProcessorObject.<Name>; only the XML (Designer) export renames it. Appending
        // the suffix there would look up a name the model does not have.
        MetadataTypeUtils.MetadataTypeInfo ownerInfo =
            MetadataTypeUtils.resolve(ownerEnglishType);
        return ownerInfo != null && ownerInfo.isStandalone()
            ? ownerEnglishType + "." + ownerName : ownerEnglishType + "Object." + ownerName; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
