/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.host.Log;

/** Validates requested owner fields and creates the corresponding bound inputs. */
final class FormObjectFields
{
    private FormObjectFields()
    {
    }

    /**
     * Seeds one bound {@code InputField} per name in {@code objectFields} on the just-seeded object form,
     * each with dataPath {@code <MainAttr>.<name>} (e.g. {@code Object.Number} / {@code Объект.Номер}),
     * placed under the form ROOT, after the main attribute. A no-op when {@code objectFields} is null /
     * empty or the form has no main object attribute (createField's dotted-path acceptance depends on
     * it). Reuses {@link FormFieldWriter#createField}, so a seeded field is byte-identical to a manually-created one
     * (same designer defaults + auto-children). The field name defaults to the attribute name. The id
     * normalization the caller runs afterwards assigns the final item ids. Issue #208.
     * <p>
     * Each {@link FormFieldWriter#createField} result is captured: a non-null return is an error (a name collision -
     * {@link FormModelNames#ERR_ITEM_EXISTS} - or a failed item create) and is NOT silently dropped, otherwise the
     * caller would be misled by a success result while a requested field was skipped. The skipped
     * field names are logged via {@link Log#warning(String)} so the gap is visible (the bound
     * object fields are best-effort here, like the table columns; an EXPLICIT list's names are already
     * validated up-front by {@link #validateObjectFields}, so any collision here is between requested
     * names or with the main attribute). Issue #208 (round 2 review).
     */
    static void seedObjectFields(EObject content, boolean russianAutoNames, List<String> objectFields)
    {
        if (objectFields == null || objectFields.isEmpty())
        {
            return;
        }
        EObject mainAttribute = mainAttribute(content);
        if (mainAttribute == null)
        {
            return;
        }
        String mainName = FormModelValues.stringFeature(mainAttribute, FEATURE_NAME);
        List<String> skipped = new ArrayList<>();
        for (String fieldName : objectFields)
        {
            if (emptyFieldName(fieldName))
            {
                continue;
            }
            String trimmed = fieldName.trim();
            // The field's own name = the attribute name (the designer's default field name). The bound
            // dataPath is "<MainAttr>.<attr>" so it resolves to the object's sub-attribute.
            String fieldError = FormFieldWriter.createField(content, trimmed, null, mainName + "." + trimmed, null, //$NON-NLS-1$
                null, russianAutoNames, null);
            if (fieldError != null)
            {
                skipped.add(trimmed);
            }
            else
            {
                // The designer's object-form wizard creates these bound object fields with editMode
                // "EnterOnInput" (the table-column path already uses it), whereas createField's default
                // "Enter" is for a manually-created standalone field. Re-set the just-created field
                // (named after the attribute) for byte-parity with the designer. Issue #208.
                EObject seededField = FormItemLookup.findItem(content, trimmed);
                if (seededField != null)
                {
                    FormEnumValues.setEnumFeature(seededField, FEATURE_EDIT_MODE, "EnterOnInput"); //$NON-NLS-1$
                }
            }
        }
        if (!skipped.isEmpty())
        {
            Log.warning("create_metadata form-object seeding skipped bound object field(s) " //$NON-NLS-1$
                + String.join(", ", skipped) + " (name collision or failed item create); the form was " //$NON-NLS-1$ //$NON-NLS-2$
                + "still created without them"); //$NON-NLS-1$
        }
    }

    private static boolean emptyFieldName(String fieldName)
    {
        return fieldName == null || fieldName.trim().isEmpty();
    }

    /**
     * Validates an EXPLICIT {@code objectFields} list against the owner's bindable sub-attributes - its
     * custom attributes ({@code attributes} feature) plus its standard attributes
     * ({@code getStandardAttributes()}, e.g. Number / Date / Code / Description). Returns an actionable
     * error message (naming the first offending value and listing the available names) when a requested
     * field is not a bindable sub-attribute, or {@code null} when every name resolves. A blank entry is
     * tolerated (skipped by {@link FormObjectFields#seedObjectFields}). Unattended-safe: when the owner's bindable set
     * cannot be determined (none collected), the check is skipped (returns {@code null}) rather than
     * rejecting a possibly-valid name. Package-visible for the headless unit test. Issue #208 (round 2
     * review).
     */
    static String validateObjectFields(EObject owner, List<String> objectFields)
    {
        if (objectFields == null || objectFields.isEmpty() || owner == null)
        {
            return null;
        }
        Set<String> available = FormBindableAttributes.collectBindableSubAttributeNames(owner);
        if (available.isEmpty())
        {
            return null;
        }
        Set<String> availableLower = new HashSet<>();
        for (String name : available)
        {
            availableLower.add(name.toLowerCase(Locale.ROOT));
        }
        for (String fieldName : objectFields)
        {
            if (emptyFieldName(fieldName))
            {
                continue;
            }
            String trimmed = fieldName.trim();
            if (!availableLower.contains(trimmed.toLowerCase(Locale.ROOT)))
            {
                List<String> sorted = new ArrayList<>(available);
                Collections.sort(sorted);
                return "Unknown objectFields name '" + trimmed + "'. A bound object field must name a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "sub-attribute of the owner's Object (a standard or custom attribute). Available: " //$NON-NLS-1$
                    + String.join(", ", sorted); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Resolves the bound object fields the generated form renders, mirroring the designer's "New form"
     * checkbox list:
     * <ul>
     * <li>an OMITTED ({@code null}) list -> the per-kind defaults: a {@code Document} -> Number/Date
     * (Russian: Номер/Дата), a {@code Catalog} -> Code/Description (Russian: Код/Наименование), any
     * other object kind -> none;</li>
     * <li>an EXPLICIT list (incl. an empty one) -> taken verbatim (an empty list -> no fields, only the
     * main {@code Object} attribute).</li>
     * </ul>
     * The default names follow the configuration script variant ({@code russianAutoNames}) because a
     * dataPath segment IS the standard attribute's programmatic name (Russian on a Russian config).
     * Returns an empty list (never {@code null}) when no field applies. Package-visible for the headless
     * unit test. Issue #208.
     */
    static List<String> resolveObjectFields(String ownerEnglishType, List<String> objectFields,
        boolean russianAutoNames)
    {
        if (objectFields != null)
        {
            return objectFields;
        }
        if ("Document".equalsIgnoreCase(ownerEnglishType)) //$NON-NLS-1$
        {
            return Arrays.asList(russianAutoNames ? RU_DOCUMENT_NUMBER : EN_DOCUMENT_NUMBER,
                russianAutoNames ? RU_DOCUMENT_DATE : EN_DOCUMENT_DATE);
        }
        if ("Catalog".equalsIgnoreCase(ownerEnglishType)) //$NON-NLS-1$
        {
            return Arrays.asList(russianAutoNames ? RU_CATALOG_CODE : EN_CATALOG_CODE,
                russianAutoNames ? RU_CATALOG_DESCRIPTION : EN_CATALOG_DESCRIPTION);
        }
        return Collections.emptyList();
    }

    /** The form's main object attribute ({@code main = true}), or {@code null} when none is present. */
    private static EObject mainAttribute(EObject formModel)
    {
        for (EObject attr : FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (FormRootExtInfo.isMainAttribute(attr))
            {
                return attr;
            }
        }
        return null;
    }
}
