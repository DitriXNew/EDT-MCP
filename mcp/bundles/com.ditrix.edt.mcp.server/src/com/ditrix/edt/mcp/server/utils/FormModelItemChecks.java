/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelValidator.*;
import static com.ditrix.edt.mcp.server.utils.FormValidationValues.*;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

/** Data bindings and extension information on form items and attributes. */
final class FormModelItemChecks
{
    private FormModelItemChecks() { }

    private static final String FEATURE_DATA_PATH = "dataPath"; //$NON-NLS-1$
    private static final String FEATURE_SEGMENTS = "segments"; //$NON-NLS-1$
    private static final String FEATURE_COMMAND_NAME = "commandName"; //$NON-NLS-1$
    private static final String ECLASS_EXTENDED_TOOLTIP = "ExtendedTooltip"; //$NON-NLS-1$
    private static final String FEATURE_TYPE = "type"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_LABEL = "Label"; //$NON-NLS-1$
    private static final String ECLASS_BUTTON = "Button"; //$NON-NLS-1$
    private static final String ECLASS_FORM_FIELD = "FormField"; //$NON-NLS-1$
    private static final String ECLASS_TABLE = "Table"; //$NON-NLS-1$

    /** Checks the ext-info whose classifier is decided by each form attribute's value type. */
    static void checkAttributeExtInfos(EObject formModel, List<Finding> findings)
    {
        for (EObject attribute : list(formModel, FEATURE_ATTRIBUTES))
        {
            String expected = FormAttributeExtInfo.attributeExtInfoClassifierNameFor(attribute);
            EObject actual = FormItemExtInfo.extInfoInstance(attribute);
            String path = FormValidationTree.pathOf(attribute);
            if (expected == null)
            {
                // A SINGLE type with no pairing forbids an ext-info outright - the writer clears
                // one there. A type that is not single cannot be read, and a finding would guess.
                if (actual != null && FormAttributeExtInfo.singleValueTypeCategory(attribute) != null)
                {
                    findings.add(new Finding(SEVERITY_ERROR, CODE_STALE_EXT_INFO, path,
                        "This attribute carries a '" + actual.eClass().getName() //$NON-NLS-1$
                            + "' although its value type calls for none.")); //$NON-NLS-1$
                }
                continue;
            }
            if (actual == null)
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_EXT_INFO, path,
                    "This attribute has no '" + expected //$NON-NLS-1$
                        + "', which its value type requires.")); //$NON-NLS-1$
            }
            else if (!expected.equals(actual.eClass().getName()))
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_STALE_EXT_INFO, path,
                    "This attribute carries a '" + actual.eClass().getName() //$NON-NLS-1$
                        + "' but its value type calls for a '" + expected //$NON-NLS-1$
                        + "'.")); //$NON-NLS-1$
            }
        }
    }

    // --- items ---------------------------------------------------------------------------------

    /**
     * Per-item checks: the data path a field reads through, the command a button runs, and every
     * ext-info pairing the shared requirement query can prove.
     */
    static void checkItems(EObject formModel, List<EObject> items, List<Finding> findings)
    {
        Set<String> dataRoots = FormValidationTree.dataPathRoots(formModel);
        for (EObject item : items)
        {
            String path = FormValidationTree.pathOf(item);
            checkDataPath(item, dataRoots, path, findings);
            checkButtonCommand(formModel, item, path, findings);
            checkItemExtInfo(formModel, item, path, findings);
            checkExtInfoSizes(item, path, findings);
        }
    }

    /**
     * A field or table reads its data through a path whose FIRST segment names a form ATTRIBUTE.
     * Later segments walk that attribute's own type, which this validator does not resolve - a
     * wrong answer there would be worse than no answer.
     */
    private static void checkDataPath(EObject item, Set<String> dataRoots, String path,
        List<Finding> findings)
    {
        String eClassName = item.eClass().getName();
        if (!ECLASS_FORM_FIELD.equals(eClassName) && !ECLASS_TABLE.equals(eClassName))
        {
            return;
        }
        EObject dataPath = single(item, FEATURE_DATA_PATH);
        if (dataPath == null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_DATA_PATH, path,
                "This " + eClassName + " has no data path, so it displays nothing. Set 'dataPath'.")); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        List<String> segments = strings(dataPath, FEATURE_SEGMENTS);
        String root = segments.isEmpty() ? null : segments.get(0);
        if (root == null || root.isEmpty())
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_EMPTY_DATA_PATH, path,
                "This " + eClassName + " has an empty data path, so it displays nothing.")); //$NON-NLS-1$ //$NON-NLS-2$
            return;
        }
        if (!dataRoots.contains(root.toLowerCase(Locale.ROOT)))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_UNRESOLVED_DATA_PATH, path,
                "The data path '" + String.join(".", segments) + "' starts with '" + root //$NON-NLS-1$ //$NON-NLS-2$
                    + "', which is not a form attribute. A path roots at an attribute; nothing " //$NON-NLS-1$
                    + "binds to a form parameter by data path.")); //$NON-NLS-1$
        }
    }

    /**
     * A button runs a command, and the reference may point at a form command OR at a standard
     * command the platform infers - both are legitimate, so only a MISSING or unreachable target
     * is a defect.
     */
    private static void checkButtonCommand(EObject formModel, EObject item, String path,
        List<Finding> findings)
    {
        if (!ECLASS_BUTTON.equals(item.eClass().getName())
            || item.eClass().getEStructuralFeature(FEATURE_COMMAND_NAME) == null)
        {
            return;
        }
        EObject command = single(item, FEATURE_COMMAND_NAME);
        if (command == null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_COMMAND_REFERENCE, path,
                "This button runs no command. Point it at a form command or a standard command.")); //$NON-NLS-1$
            return;
        }
        if (FormValidationTree.isUnreachable(command, formModel))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_UNRESOLVED_COMMAND_REFERENCE, path,
                "This button points at a command that is not in the model any more.")); //$NON-NLS-1$
        }
    }

    /**
     * An {@code ExtendedTooltip} is pinned to type {@code Label}, and the platform rejects any other
     * type for the TYPE itself - independently of the node the tooltip carries. Carrying the right
     * ext-info is therefore no evidence here: every one of the 347938 tooltips in a real
     * configuration is a Label, so one typed otherwise is malformed however correct its node.
     */
    private static void checkExtendedTooltipType(EObject element, String path, List<Finding> findings)
    {
        if (!ECLASS_EXTENDED_TOOLTIP.equals(element.eClass().getName()))
        {
            return;
        }
        String type = literalOf(element, FEATURE_TYPE);
        if (type != null && !TYPE_LITERAL_LABEL.equals(type))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_INVALID_EXTENDED_TOOLTIP_TYPE, path,
                "This extended tooltip is typed '" + type //$NON-NLS-1$
                    + "'; the platform accepts only 'Label' and rejects the form otherwise.")); //$NON-NLS-1$
        }
    }

    /**
     * The ext-info an item carries against the one its pairing requires, for EVERY kind that has a
     * readable pairing - by kind and type for most, by the dataPath for a Table, which is why this
     * asks {@code FormPairingRules.extInfoRequirement} rather than the type-driven helper: that one
     * answers {@code null} for a table and left a table missing its node unreported (issue #612).
     *
     * <p>An unreadable requirement says nothing. A missing node means the element was built by
     * something that did not know the rule; a MISMATCHED one means its type changed and the node did
     * not follow.</p>
     */
    private static void checkItemExtInfo(EObject formModel, EObject element, String path,
        List<Finding> findings)
    {
        checkExtendedTooltipType(element, path, findings);
        FormElementWriter.ExtInfoRequirement requirement =
            FormPairingRules.extInfoRequirement(formModel, element);
        if (!requirement.readable())
        {
            return;
        }
        EObject actual = FormItemExtInfo.extInfoInstance(element);
        String expected = requirement.classifier();
        if (expected == null)
        {
            if (actual != null)
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_STALE_EXT_INFO, path,
                    "This element carries a '" + actual.eClass().getName() + "' but its current type " //$NON-NLS-1$ //$NON-NLS-2$
                        + "pairs with no ext-info at all; the type changed and the node stayed.")); //$NON-NLS-1$
            }
            return;
        }
        if (actual == null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_EXT_INFO, path,
                "This element has no '" + expected + "', so its type-specific properties " //$NON-NLS-1$ //$NON-NLS-2$
                    + "and events are unavailable.")); //$NON-NLS-1$
            return;
        }
        if (!expected.equals(actual.eClass().getName()))
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_STALE_EXT_INFO, path,
                "This element carries a '" + actual.eClass().getName() + "' but its kind calls for a '" //$NON-NLS-1$ //$NON-NLS-2$
                    + expected + "'; the type changed and the node did not follow.")); //$NON-NLS-1$
        }
    }

    /**
     * A field whose ext-info EDT validates as "greater than zero" (an HTML, spreadsheet, chart ...
     * field, a calendar, a progress or track bar) and that holds a zero there. EDT reports it as an
     * unnamed {@code form-legacy-emf-check} "The value must be greater than zero"; this names the
     * element and the property. Read off the ext-info the element actually carries, so it also
     * catches a node left behind by a retype, whatever the pairing check says.
     */
    private static void checkExtInfoSizes(EObject element, String path, List<Finding> findings)
    {
        EObject extInfo = FormItemExtInfo.extInfoInstance(element);
        if (extInfo == null)
        {
            return;
        }
        for (Map.Entry<String, Integer> broken : FormFieldExtInfoDefaults.nonPositiveRequired(extInfo).entrySet())
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_NON_POSITIVE_EXT_INFO_SIZE, path,
                "The '" + broken.getKey() + "' of this element's '" + extInfo.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is " + broken.getValue() + ", but EDT requires a value greater than zero " //$NON-NLS-1$ //$NON-NLS-2$
                    + "(its check reports 'The value must be greater than zero'). Set '" //$NON-NLS-1$
                    + broken.getKey() + "' with modify_metadata.")); //$NON-NLS-1$
        }
    }
}
