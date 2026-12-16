/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.ProducedTypeKind;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.TypeTarget;

/** Explains vocabulary restrictions for each destination of a type description. */
final class MetadataTypeRules
{
    private static final String UNKNOWN_TYPE_KIND = "Unknown type kind '"; //$NON-NLS-1$
    /** Opens a diagnostic about a type kind; the caller appends the kind and the closing quote. */
    static final String TYPE_KIND = "Type kind '"; //$NON-NLS-1$

    private MetadataTypeRules()
    {
    }

    /**
     * The platform narrows event-subscription source candidates through
     * {@code EventSourceTypeInfoCategory}, whose membership is platform data not readable from the
     * checked-in sources. This suffix list is anchored in a census of {@code <types>} values under
     * the EventSubscriptions of a full production ERP configuration. It deliberately does not
     * impose a per-metadata-kind restriction: the census establishes which suffixes occur, not which
     * kind/suffix pairs the platform prohibits, and an unproven pair matrix would create false
     * refusals.
     */
    static final String[] EVENT_SOURCE_PRODUCED_TYPE_SUFFIXES = {
        "Object", "Manager", "RecordSet", "RecordManager", "ValueManager"}; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /**
     * The refusal of a kind that names no type this platform version knows, worded for the TARGET like
     * {@link #formOnlyTypeRefusal}. A DefinedType's own type lists only what EDT's DefinedType category
     * offers, so its advice names neither another DefinedType nor an abstract produced type, nor sends
     * the caller to a FORM attribute - EDT refuses the first two there, and the third is not where the
     * caller is setting a type (issue #727).
     *
     * @param kind the requested kind, as the caller spelled it
     * @param typeTarget what the type description was being built for
     * @return the actionable refusal
     */
    static String unknownTypeKindRefusal(String kind, TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DEFINED_TYPE)
        {
            return UNKNOWN_TYPE_KIND + kind + "'. A defined type takes what EDT's DefinedType type " //$NON-NLS-1$
                + "editor offers: String / Number / Boolean / Date / ValueStorage / UUID, a reference " //$NON-NLS-1$
                + "({kind:'Ref', ref:'Type.Name'}), a produced type with its ref such as " //$NON-NLS-1$
                + "{kind:'DocumentObject', ref:'Invoice'}, or a platform value such as ValueTable / " //$NON-NLS-1$
                + "ValueTree / FixedArray / ValueList (English or Russian) - this one names no type this " //$NON-NLS-1$
                + "platform version knows."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.DCS_PARAMETER)
        {
            // Produced types and the form-only platform values are not built here, so the general
            // inventory would advertise kinds this target refuses (issue #920).
            return UNKNOWN_TYPE_KIND + kind + "'. A data-composition parameter or field takes String / " //$NON-NLS-1$
                + "Number / Boolean / Date / ValueStorage / UUID, " + MetadataTypeNames.STANDARD_PERIOD + " (" + MetadataTypeNames.RU_STANDARD_PERIOD //$NON-NLS-1$ //$NON-NLS-2$
                + "), a DefinedType ({kind:'DefinedType', ref:'Name'}), a characteristic value " //$NON-NLS-1$
                + "({kind:'Characteristic', ref:'Name'}), or a reference " //$NON-NLS-1$
                + "({kind:'Ref', ref:'Catalog.Name'}, {kind:'Ref', ref:'CatalogRef.Name'} or " //$NON-NLS-1$
                + "{kind:'CatalogRef', ref:'Name'}) - this one names no type this platform version knows."; //$NON-NLS-1$
        }
        return UNKNOWN_TYPE_KIND + kind
            + "'. Use String / Number / Boolean / Date / ValueStorage / " //$NON-NLS-1$
            + "UUID, ValueTable / ValueTree (in-memory collections - a FORM attribute or a " //$NON-NLS-1$
            + "DefinedType's own type only), a " //$NON-NLS-1$
            + "DefinedType ({kind:'DefinedType', ref:'Name'} or {kind:'DefinedType.Name'}), a " //$NON-NLS-1$
            + "produced type ({kind:'DocumentObject', ref:'Invoice'} or " //$NON-NLS-1$
            + "{kind:'ExchangePlanObject'}), or a reference ({kind:'Ref', ref:'Type.Name'}). On a " //$NON-NLS-1$
            + "FORM attribute any platform type name " //$NON-NLS-1$
            + "also works (ValueList / SpreadsheetDocument / Chart / StandardPeriod / ..., English or " //$NON-NLS-1$
            + "Russian) - this one names no type this platform version knows."; //$NON-NLS-1$
    }

    /**
     * Whether {@code typeTarget} builds the whole vocabulary a FORM attribute builds: concrete produced
     * types, the in-memory collections and any platform type the version knows. A
     * {@link TypeTarget#DEFINED_TYPE} builds it too, and then leaves the verdict on every built item to
     * EDT's DefinedType category.
     */
    static boolean buildsFormVocabulary(TypeTarget typeTarget)
    {
        return typeTarget == TypeTarget.FORM_ATTRIBUTE || typeTarget == TypeTarget.DEFINED_TYPE;
    }

    static String unknownProducedTypePrefix(String kind, ProducedTypeKind producedKind)
    {
        return TYPE_KIND + kind + "' uses produced-type suffix '" //$NON-NLS-1$
            + producedKind.producedSuffix + "', but prefix '" + producedKind.prefix //$NON-NLS-1$
            + "' is not a known metadata type token. Replace it with a supported English or Russian " //$NON-NLS-1$
            + "metadata type token, for example {kind:'Document" + producedKind.producedSuffix //$NON-NLS-1$
            + "', ref:'Invoice'}."; //$NON-NLS-1$
    }

    static String unresolvedDefinedType(String kind, String ref, boolean isExtensionProject)
    {
        String requested = MetadataTypeNames.isInlineDefinedTypeKind(kind) ? kind : kind + "." + ref; //$NON-NLS-1$
        return "Cannot resolve the reference target for DefinedType '" + requested + "'. Use " //$NON-NLS-1$ //$NON-NLS-2$
            + "{kind:'DefinedType', ref:'Name'}, {kind:'Ref', ref:'DefinedType.Name'}, or " //$NON-NLS-1$
            + "{kind:'DefinedType.Name'}, and check the object exists." //$NON-NLS-1$
            + extensionAdoptHint(isExtensionProject);
    }

    /** The refusal of a bare {@code DynamicList} type spec, naming the property that builds one. */
    static String dynamicListKindRefusal(String kind)
    {
        return TYPE_KIND + kind + "' is the dynamic-list pseudo-type, which a bare type spec " //$NON-NLS-1$
            + "cannot build: a dynamic list also needs its query. Convert the form attribute with the " //$NON-NLS-1$
            + "'queryText' property instead (optionally with 'customQuery' / 'mainTable'), e.g. " //$NON-NLS-1$
            + "{name:'queryText', value:'SELECT Ref FROM Catalog.Products'}."; //$NON-NLS-1$
    }

    /**
     * The refusal of a platform type this version DOES know but which this tool does not build for the
     * target at hand (SpreadsheetDocument, Chart, ValueList, StandardPeriod, ...): a FORM attribute takes
     * it, and so does a DefinedType's own type when EDT's DefinedType category offers it (issue #727), so
     * no wording may call a form attribute the ONLY place it is built. Worded per TARGET like
     * {@link #collectionKindRefusal}, and worded as a statement about what this TOOL builds rather than
     * about what the platform can store: the reachable set here is the whole platform type system, so a
     * blanket "the database cannot hold this" would over-claim for its edges. What every target can say
     * truthfully is where the type IS accepted.
     * <p>
     * The type is named as RECOGNIZED (it is) rather than as unknown - the "Unknown type kind" wording
     * sent callers hunting for a spelling mistake that was not there (issue #369).
     *
     * @param kind the requested kind, as the caller spelled it
     * @param typeTarget what the type description was being built for
     * @return the actionable refusal
     */
    static String formOnlyTypeRefusal(String kind, TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DCS_PARAMETER)
        {
            return TYPE_KIND + kind + "' is a platform value this tool does not build for a " //$NON-NLS-1$
                + "data-composition parameter: it belongs on a FORM attribute (fqn " //$NON-NLS-1$
                + "'Type.Object.Form.FormName.Attribute.Name'). Give " //$NON-NLS-1$
                + "the parameter a primitive, " + MetadataTypeNames.STANDARD_PERIOD + " or a reference type instead."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (typeTarget == TypeTarget.SESSION_PARAMETER)
        {
            return TYPE_KIND + kind + "' is a platform value this tool does not build for a " //$NON-NLS-1$
                + "session parameter. " + SESSION_PARAMETER_VOCABULARY; //$NON-NLS-1$
        }
        return TYPE_KIND + kind + "' is a platform value this tool does not build for a stored " //$NON-NLS-1$
            + "metadata feature: it belongs on a FORM attribute (fqn " //$NON-NLS-1$
            + "'Type.Object.Form.FormName.Attribute.Name'). Set " //$NON-NLS-1$
            + "it on a form attribute; a stored feature takes String / Number / Boolean / Date / " //$NON-NLS-1$
            + "ValueStorage / UUID or a reference ({kind:'Ref', ref:'Type.Name'})."; //$NON-NLS-1$
    }

    /** The refusal of a runtime produced type on an ordinary persisted metadata feature. */
    static String producedTypeRefusal(String kind)
    {
        return TYPE_KIND + kind + "' is a runtime object type: it belongs on an event " //$NON-NLS-1$
            + "subscription's 'source' or on a FORM attribute (fqn " //$NON-NLS-1$
            + "'Type.Object.Form.FormName.Attribute.Name'). A stored metadata feature takes a " //$NON-NLS-1$
            + "reference ({kind:'Ref', ref:'Type.Name'}) or a primitive " //$NON-NLS-1$
            + "(String / Number / Boolean / Date) instead."; //$NON-NLS-1$
    }

    /**
     * The refusal of an in-memory collection kind, worded for the TARGET that refused it. The stored
     * metadata wording ("never in a stored metadata feature", "use {@code ValueStorage}") is TRUE only
     * for a persisted feature; a DCS parameter is neither stored nor served by {@code ValueStorage}, so
     * repeating it there would state a platform fact that does not hold and give advice that does not
     * apply (issue #295 review). Each target claims only what is true of it.
     *
     * @param kind the requested collection kind
     * @param typeTarget what the type description was being built for
     * @return the actionable refusal
     */
    static String collectionKindRefusal(String kind, TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DCS_PARAMETER)
        {
            return TYPE_KIND + kind + "' is an IN-MEMORY collection, and this tool does not build " //$NON-NLS-1$
                + "one for a data-composition parameter: the collection kinds belong on a FORM " //$NON-NLS-1$
                + "attribute (fqn 'Type.Object.Form.FormName.Attribute.Name'). Give the parameter a " //$NON-NLS-1$
                + "primitive or a reference type instead."; //$NON-NLS-1$
        }
        if (typeTarget == TypeTarget.SESSION_PARAMETER)
        {
            return TYPE_KIND + kind + "' is a collection this tool does not build for a session " //$NON-NLS-1$
                + "parameter. " + SESSION_PARAMETER_VOCABULARY; //$NON-NLS-1$
        }
        return TYPE_KIND + kind + "' is an IN-MEMORY collection: the platform holds it " //$NON-NLS-1$
            + "only in a FORM attribute (fqn 'Type.Object.Form.FormName.Attribute.Name'), " //$NON-NLS-1$
            + "never in a stored metadata feature. Set it on a form attribute, or use " //$NON-NLS-1$
            + "{kind:'ValueStorage'} to persist arbitrary data here."; //$NON-NLS-1$
    }

    /**
     * The extension-adopt hint appended to an unresolved-reference error (issue #262 "Мелочь (UX)"): a
     * reference target that exists in the BASE configuration is simply invisible to an EXTENSION
     * project's resolvers until it is adopted, and the plain "not found" wording gives no clue why. Empty
     * (never {@code null}) for a base-configuration project, so callers can append it unconditionally.
     *
     * @param isExtensionProject whether the project being modified is a configuration EXTENSION
     * @return the hint sentence (with a leading space), or an empty string
     */
    static String extensionAdoptHint(boolean isExtensionProject)
    {
        return isExtensionProject
            ? " If this is an extension project, adopt the target object from the base " //$NON-NLS-1$
                + "configuration first (adopt_metadata_object) and retry." //$NON-NLS-1$
            : ""; //$NON-NLS-1$
    }

    /** What a session parameter's type accepts, appended to each of its refusals. */
    private static final String SESSION_PARAMETER_VOCABULARY = "A session parameter takes FixedArray / " //$NON-NLS-1$
        + "FixedStructure / FixedMap, String / Number / Boolean / Date / ValueStorage / UUID or a " //$NON-NLS-1$
        + "reference ({kind:'Ref', ref:'Type.Name'}); for Array / Structure / Map use the Fixed " //$NON-NLS-1$
        + "counterpart."; //$NON-NLS-1$
}
