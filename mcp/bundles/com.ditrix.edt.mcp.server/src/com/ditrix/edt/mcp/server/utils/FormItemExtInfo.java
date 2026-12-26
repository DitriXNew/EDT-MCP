/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Resolves the extension classifier selected by a field, group, decoration or table addition. */
public final class FormItemExtInfo
{
    private FormItemExtInfo()
    {
    }

    /** Attaches a fresh extInfo of the named concrete classifier to an item (best-effort). */
    static void setExtInfoClassifier(EObject formModel, EObject item, String classifier)
    {
        EStructuralFeature feature = item.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        // A null classifier means "this type pairs with no extInfo" (a ContextMenu / AutoCommandBar /
        // Navigator group): leave the slot alone rather than resolving a classifier called null.
        if (classifier == null || !(feature instanceof EReference))
        {
            return;
        }
        EClass extInfoClass = FormModelAccess.formEClass(formModel, classifier);
        if (extInfoClass != null && extInfoClass.getEPackage() != null)
        {
            item.eSet(feature, extInfoClass.getEPackage().getEFactoryInstance().create(extInfoClass));
        }
    }

    /**
     * Resolves the CONCRETE {@code extInfo} EClass of a form {@code element} for READ-ONLY listing (no
     * instantiation, no mutation). When the element already carries an {@code extInfo} instance its own
     * EClass is returned - the fully general path that works for ANY element kind (field, decoration,
     * table, ...), since those carry their extInfo from creation. When the slot is empty the concrete
     * class is derived from the element's kind: a {@code FormGroup}'s matches its {@code type} literal
     * (the {@code FormObjectFactory} pairs, via {@link FormGroupWriter#groupExtInfoClassifierFor}). Returns
     * {@code null} when the element has no {@code extInfo} feature (e.g. an mdclass object - the extInfo
     * path is then a no-op) or the concrete class cannot be resolved.
     *
     * @param element the form element to inspect
     * @return the concrete extInfo EClass, or {@code null}
     */
    public static EClass resolveExtInfoEClass(EObject element)
    {
        if (element == null)
        {
            return null;
        }
        EStructuralFeature feature = element.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        EObject existing = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        String classifierName = extInfoClassifierNameFor(element);
        if (existing != null)
        {
            // A form group's `type` is authoritative: a live extInfo whose class no longer matches the
            // group's current type is STALE (the type was changed via modify_metadata), so the
            // type-derived class wins - the stale holder is re-resolved here and RECREATED by
            // ensureExtInfo instead of being reused against the wrong type (#235 review: a separate
            // `type` change previously left a stale extInfo the next call reused).
            if (classifierName != null && !existing.eClass().getName().equals(classifierName))
            {
                EClass derived = FormModelAccess.formEClass(element, classifierName);
                if (derived != null)
                {
                    return derived;
                }
            }
            return existing.eClass();
        }
        return classifierName != null ? FormModelAccess.formEClass(element, classifierName) : null;
    }

    /**
     * The form {@code element}'s LIVE nested {@code extInfo} instance, read reflectively from the
     * single-valued {@code extInfo} reference, or {@code null} when the element has no {@code extInfo}
     * feature (e.g. an mdclass object) or the slot is empty. The READ-ONLY counterpart of
     * {@link FormItemPairing#ensureExtInfo} - no instantiation, no mutation: {@code get_metadata_details} uses it to
     * render the extInfo layout props' CURRENT values off the live instance (the same single-valued
     * {@code extInfo} read the reuse branch of {@link #resolveExtInfoEClass} and
     * {@code ModifyMetadataTool.extInfoOf} perform). Fully reflective.
     *
     * @param element the form element to inspect
     * @return the element's live extInfo instance, or {@code null}
     */
    public static EObject extInfoInstance(EObject element)
    {
        return element == null ? null : FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
    }

    /**
     * The ext-info classifier the element's CURRENT type calls for, or {@code null} when its type
     * pairs with none. Read-only counterpart of the dispatch the writer uses, for a validator that
     * has to tell "this type wants none" from "this kind has no opinion" - see
     * {@link #kindDecidesExtInfo(EObject)}.
     */
    static String expectedExtInfoClassifier(EObject element)
    {
        return element == null ? null : extInfoClassifierNameFor(element);
    }

    /**
     * Whether this element's KIND has an opinion at all about which ext-info it carries - by its
     * {@code type} for most, by the class alone for an {@code ExtendedTooltip}. A {@code null}
     * answer from {@link #expectedExtInfoClassifier} means "this type pairs with none" only for
     * these; for every other kind it means "no opinion".
     */
    static boolean kindDecidesExtInfo(EObject element)
    {
        if (element == null)
        {
            return false;
        }
        EClass eClass = element.eClass();
        return FormMemberKinds.isOrInherits(eClass, ECLASS_FORM_GROUP) || FormMemberKinds.isOrInherits(eClass, ECLASS_FORM_FIELD)
            || FormMemberKinds.isOrInherits(eClass, ECLASS_DECORATION) || FormMemberKinds.isOrInherits(eClass, ECLASS_ADDITION);
    }

    static String extInfoClassifierNameFor(EObject element)
    {
        EClass eClass = element.eClass();
        String typeLiteral = FormEnumValues.enumLiteralOf(element, FEATURE_TYPE);
        if (FormMemberKinds.isOrInherits(eClass, ECLASS_EXTENDED_TOOLTIP))
        {
            // A tooltip is pinned to the label node whatever its type says: the platform's own
            // check overrides the type switch with a plain "is it an ExtendedTooltip", and pins the
            // type to Label separately. Reading the type here would demand a picture node for a
            // tooltip the platform rejects for its TYPE, and call a correct node stale.
            return ECLASS_LABEL_DECORATION_EXT_INFO;
        }
        if (FormMemberKinds.isOrInherits(eClass, ECLASS_FORM_GROUP))
        {
            // EMF answers ButtonGroup for an unset type (the first literal of
            // ManagedFormGroupType), so this fallback is reached only by a model whose group has no
            // type feature at all - there the plain-group shape is the honest guess.
            return FormGroupWriter.groupExtInfoClassifierFor(typeLiteral != null ? typeLiteral : TYPE_LITERAL_USUAL_GROUP);
        }
        if (FormMemberKinds.isOrInherits(eClass, ECLASS_FORM_FIELD))
        {
            return FIELD_EXT_INFO_BY_TYPE.get(typeLiteral);
        }
        if (FormMemberKinds.isOrInherits(eClass, ECLASS_DECORATION))
        {
            return DECORATION_EXT_INFO_BY_TYPE.get(typeLiteral);
        }
        if (FormMemberKinds.isOrInherits(eClass, ECLASS_ADDITION))
        {
            return ADDITION_EXT_INFO_BY_TYPE.get(typeLiteral);
        }
        return null;
    }

    /** {@code ManagedFormFieldType} literal &rarr; its {@code FieldExtInfo} classifier. */
    private static final Map<String, String> FIELD_EXT_INFO_BY_TYPE = buildFieldExtInfoMap();

    private static Map<String, String> buildFieldExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put("InputField", ECLASS_INPUT_FIELD_EXT_INFO); //$NON-NLS-1$
        m.put("LabelField", "LabelFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CheckBoxField", "CheckBoxFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CalendarField", "CalendarFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ChartField", "ChartFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("DendrogramField", "DendrogramFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("FormattedDocumentField", "FormattedDocFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GanttChartField", "GanttChartFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // The four pairings whose two sides are NOT the same word. Each is the platform's, verbatim.
        m.put("GeographicalSchemaField", "GeographicalMapFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GraphicalSchemaField", "FlowchartFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("HTMLDocumentField", "HtmlFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PictureField", "ImageFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ProgressBarField", "ProgressBarFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("RadioButtonField", "RadioButtonsFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SpreadsheetDocumentField", "SpreadSheetDocFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TextDocumentField", "TextDocFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TrackBarField", "TrackBarFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PlannerField", "PlannerFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PeriodField", "PeriodFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PDFDocumentField", "PDFDocumentFieldExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // 'None' is deliberately absent: the platform's switch has no case for it either, so a
        // type-less field carries no extInfo.
        return Collections.unmodifiableMap(m);
    }

    /** {@code ManagedFormDecorationType} literal &rarr; its {@code DecorationExtInfo} classifier. */
    private static final Map<String, String> DECORATION_EXT_INFO_BY_TYPE = Collections.unmodifiableMap(
        decorationExtInfoMap());

    private static Map<String, String> decorationExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put(TYPE_LITERAL_LABEL, ECLASS_LABEL_DECORATION_EXT_INFO);
        m.put("Picture", "PictureDecorationExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        return m;
    }

    /** {@code ManagedFormAdditionType} literal &rarr; its {@code AdditionExtInfo} classifier. */
    private static final Map<String, String> ADDITION_EXT_INFO_BY_TYPE = Collections.unmodifiableMap(
        additionExtInfoMap());

    private static Map<String, String> additionExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put("SearchStringAddition", "SearchStringAdditionExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ViewStatusAddition", "ViewStatusAdditionExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SearchControlAddition", "SearchControlAdditionExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        return m;
    }

    /** The platform allocates this feature across all form members. */
    public static boolean isAllocatedId(String name)
    {
        return "id".equalsIgnoreCase(name);
    }
}
