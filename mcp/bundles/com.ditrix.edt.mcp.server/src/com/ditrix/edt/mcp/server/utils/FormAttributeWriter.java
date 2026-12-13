/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Creates data members, parameters and commands with their designer defaults. */
final class FormAttributeWriter
{
    private FormAttributeWriter()
    {
    }

    private static final String FEATURE_USE = "use"; //$NON-NLS-1$
    /** The form attribute's "use in edit mode" presentation flag (an {@code AdjustableBoolean}). */
    private static final String FEATURE_EDIT = "edit"; //$NON-NLS-1$
    /** The form attribute's "use in view mode" presentation flag (an {@code AdjustableBoolean}). */
    private static final String FEATURE_VIEW = "view"; //$NON-NLS-1$

    static String createAttribute(EObject formModel, String name, String titleLanguage,
        String title, String[] createdKind)
    {
        if (FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), name) != null)
        {
            return "Form attribute already exists: " + name; //$NON-NLS-1$
        }
        EObject attr = FormModelAccess.createFromFeatureType(formModel, FEATURE_ATTRIBUTES);
        if (attr == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form attribute for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(attr, FEATURE_NAME, name);
        FormModelValues.setIntFeature(attr, FEATURE_ID, FormIdAllocation.nextAttributeId(formModel));
        setDefaultValueType(attr);
        applyFormAttributeDefaults(attr);
        FormModelValues.applyTitle(attr, titleLanguage, title);
        FormModelAccess.addToList(formModel, FEATURE_ATTRIBUTES, attr);
        FormModelValues.recordKind(attr, createdKind);
        return null;
    }

    /**
     * Creates a form PARAMETER ({@code FormParameter}) in the form's own {@code parameters}
     * containment. Mirrors {@link #createAttribute} - a parameter is a data member of the form, not
     * an item in its tree - with two differences that come from the platform model: it carries no
     * {@code id} (the form-wide attribute id space is not shared with it) and no {@code title}
     * (its features are name / valueType / keyParameter / comment). Its {@code valueType} starts
     * as the empty {@code TypeDescription} an attribute's does and is then set with
     * {@code modify_metadata}, through the same shared type vocabulary (issue #396).
     *
     * @param formModel the tx-bound form content model
     * @param name the new parameter's programmatic name
     * @param title a requested title, REFUSED because the platform type has no such feature
     * @param createdKind out-parameter for the created EClass name
     * @return an error message, or {@code null} on success
     */
    static String createParameter(EObject formModel, String name, String title,
        String[] createdKind)
    {
        if (title != null && !title.isEmpty())
        {
            // Silently dropping it would report a success that did not happen: a FormParameter
            // has no title feature at all, and applyTitle no-ops on a missing feature.
            return "A form parameter has no title: the platform type carries name / valueType / " //$NON-NLS-1$
                + "keyParameter / comment only. Use 'comment' for a human note, or drop 'title'."; //$NON-NLS-1$
        }
        if (FormMemberLookup.findFormParameter(formModel, name) != null)
        {
            return "Form parameter already exists: " + name; //$NON-NLS-1$
        }
        EObject parameter = FormModelAccess.createFromFeatureType(formModel, FEATURE_PARAMETERS);
        if (parameter == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form parameter for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(parameter, FEATURE_NAME, name);
        setDefaultValueType(parameter);
        FormModelAccess.addToList(formModel, FEATURE_PARAMETERS, parameter);
        FormModelValues.recordKind(parameter, createdKind);
        return null;
    }

    static String createCommand(EObject formModel, String name, String titleLanguage,
        String title, String[] createdKind)
    {
        if (FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_FORM_COMMANDS), name) != null)
        {
            return "Form command already exists: " + name; //$NON-NLS-1$
        }
        EObject cmd = FormModelAccess.createFromFeatureType(formModel, FEATURE_FORM_COMMANDS);
        if (cmd == null)
        {
            throw FormModelAccess.modelLacks("Cannot create a form command for this form model."); //$NON-NLS-1$
        }
        FormModelValues.setStringFeature(cmd, FEATURE_NAME, name);
        FormModelValues.setIntFeature(cmd, FEATURE_ID, FormIdAllocation.nextCommandId(formModel));
        // The platform factory's defaults: use=AdjustableBoolean(common) and currentRowUse=Auto -
        // without them the exported command is unusable.
        FormModelValues.setAdjustableBooleanFeature(cmd, FEATURE_USE);
        FormEnumValues.setEnumFeature(cmd, "currentRowUse", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        FormModelValues.applyTitle(cmd, titleLanguage, title);
        FormModelAccess.addToList(formModel, FEATURE_FORM_COMMANDS, cmd);
        FormModelValues.recordKind(cmd, createdKind);
        return null;
    }

    /** Sets the attribute's valueType to a fresh empty TypeDescription (the form default type). */
    static void setDefaultValueType(EObject attribute)
    {
        EStructuralFeature feature = attribute.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        if (!(feature instanceof EReference))
        {
            return;
        }
        EClass typeClass = ((EReference)feature).getEReferenceType();
        if (typeClass == null || typeClass.getEPackage() == null)
        {
            return;
        }
        attribute.eSet(feature, typeClass.getEPackage().getEFactoryInstance().create(typeClass));
    }

    /**
     * Applies the designer's {@code AbstractFormAttribute} presentation defaults - {@code view} and
     * {@code edit}, each an {@code AdjustableBoolean} with {@code common = true} - to a newly created
     * form attribute or attribute column.
     * <p>
     * The platform REQUIRES these blocks: an attribute written without them makes the configuration
     * unloadable, the XDTO reader rejecting the generated {@code Form.xml} (issue #382). Every
     * GUI-created attribute carries them, so a new one must too.
     * <p>
     * Both features are declared on {@code AbstractFormAttribute}, the common supertype of
     * {@code FormAttribute} and {@code FormAttributeColumn}, which is why this single helper serves the
     * attribute, the column and the seeded main object attribute alike - one point of judgment rather
     * than three call sites free to drift apart.
     *
     * @param attribute the freshly created form attribute or attribute column
     */
    static void applyFormAttributeDefaults(EObject attribute)
    {
        FormModelValues.setAdjustableBooleanFeature(attribute, FEATURE_VIEW);
        FormModelValues.setAdjustableBooleanFeature(attribute, FEATURE_EDIT);
    }
}
