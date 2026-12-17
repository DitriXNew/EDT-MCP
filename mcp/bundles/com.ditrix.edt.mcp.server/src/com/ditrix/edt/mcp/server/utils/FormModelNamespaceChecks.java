/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelValidator.*;
import static com.ditrix.edt.mcp.server.utils.FormValidationValues.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

/** Member names, IDs and presentation flags in each form namespace. */
final class FormModelNamespaceChecks
{
    private static final String THIS = "This "; //$NON-NLS-1$

    private FormModelNamespaceChecks() { }

    private static final String FEATURE_COLUMNS = "columns"; //$NON-NLS-1$
    private static final String FEATURE_PARAMETERS = "parameters"; //$NON-NLS-1$
    private static final String FEATURE_VIEW = "view"; //$NON-NLS-1$
    private static final String FEATURE_EDIT = "edit"; //$NON-NLS-1$
    private static final String ECLASS_FORM_ATTRIBUTE = "FormAttribute"; //$NON-NLS-1$
    private static final String ECLASS_FORM_ATTRIBUTE_COLUMN = "FormAttributeColumn"; //$NON-NLS-1$

    // --- namespaces ----------------------------------------------------------------------------

    /**
     * Names and ids repeat across namespaces legitimately - a command and an item may share a name -
     * so each list is judged on its own. Getting this wrong in both directions is a defect this
     * repository has already had once, in the rename path.
     */
    static void checkNamespaces(EObject formModel, List<EObject> items, List<Finding> findings)
    {
        judgeNamespace(list(formModel, FEATURE_ATTRIBUTES), "Attribute", findings); //$NON-NLS-1$
        judgeNamespace(list(formModel, FEATURE_FORM_COMMANDS), "Command", findings); //$NON-NLS-1$
        judgeNamespace(list(formModel, FEATURE_PARAMETERS), "Parameter", findings); //$NON-NLS-1$
        judgeNamespace(items, "item", true, findings); //$NON-NLS-1$
        for (EObject attribute : list(formModel, FEATURE_ATTRIBUTES))
        {
            // Each columns list is its OWN id scope - the platform's normalization repairs
            // duplicates per list - and an attribute's additional-columns groups carry lists too.
            judgeColumns(attribute, "Attribute." + nameOf(attribute) + ".Column", findings); //$NON-NLS-1$ //$NON-NLS-2$
            for (EObject group : FormValidationTree.additionalColumnGroups(attribute))
            {
                // Keep the diagnostic label: additional columns have a separate table-path
                // namespace, addressed as Attribute.A.Column.Table.Name by resolveFormMember.
                judgeColumns(group, "Attribute." + nameOf(attribute) + ".AdditionalColumn", //$NON-NLS-1$ //$NON-NLS-2$
                    findings);
            }
        }
    }

    private static void judgeColumns(EObject owner, String label, List<Finding> findings)
    {
        List<EObject> columns = list(owner, FEATURE_COLUMNS);
        if (!columns.isEmpty())
        {
            judgeNamespace(columns, label, findings);
        }
    }

    /** Names and ids of ONE list, plus the members that carry neither. */
    private static void judgeNamespace(List<EObject> members, String kindLabel, List<Finding> findings)
    {
        judgeNamespace(members, kindLabel, false, findings);
    }

    /** @param itemPaths whether each finding is addressed by the member's own kind token */
    private static void judgeNamespace(List<EObject> members, String kindLabel, boolean itemPaths,
        List<Finding> findings)
    {
        Set<String> names = new HashSet<>();
        Set<String> reported = new LinkedHashSet<>();
        Map<Integer, String> ids = new HashMap<>();
        for (EObject member : members)
        {
            String name = nameOf(member);
            // The label names the NAMESPACE; the path has to be an address a caller can paste
            // back, and only the element itself knows its kind token.
            String path;
            if (itemPaths)
            {
                path = FormValidationTree.pathOf(member);
            }
            else
            {
                path = kindLabel + "." + (name.isEmpty() ? "(unnamed)" : name); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (FormMemberKinds.isOrInherits(member.eClass(), ECLASS_FORM_ATTRIBUTE)
                || FormMemberKinds.isOrInherits(member.eClass(), ECLASS_FORM_ATTRIBUTE_COLUMN))
            {
                checkPresentationFlags(member, path, findings);
            }
            judgeName(member, kindLabel, path, name, names, reported, findings);
            judgeId(member, kindLabel, path, ids, findings);
        }
    }

    private static void judgeName(EObject member, String kindLabel, String path, String name,
        Set<String> names, Set<String> reported, List<Finding> findings)
    {
        if (name.isEmpty())
        {
            if (!FormValidationTree.isAddition(member))
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_UNNAMED_MEMBER, path,
                    THIS + member.eClass().getName() + " has no name, so no tool can address " //$NON-NLS-1$
                        + "it and a second unnamed one is indistinguishable from it.")); //$NON-NLS-1$
            }
        }
        else
        {
            String key = name.toLowerCase(Locale.ROOT);
            if (!names.add(key) && reported.add(key))
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_DUPLICATE_NAME, path,
                    "More than one " + kindLabel + " is named '" + name //$NON-NLS-1$ //$NON-NLS-2$
                        + "'; the name no longer addresses one member. Rename all but one.")); //$NON-NLS-1$
            }
        }
    }

    /** Both platform-created form attributes and columns carry view and edit holders. */
    private static void checkPresentationFlags(EObject member, String path, List<Finding> findings)
    {
        String memberKind = FormMemberKinds.isOrInherits(member.eClass(),
            ECLASS_FORM_ATTRIBUTE_COLUMN) ? "column" : "attribute"; //$NON-NLS-1$ //$NON-NLS-2$
        checkPresentationFlag(member, memberKind, FEATURE_VIEW, path, findings);
        checkPresentationFlag(member, memberKind, FEATURE_EDIT, path, findings);
    }

    private static void checkPresentationFlag(EObject member, String memberKind, String featureName,
        String path, List<Finding> findings)
    {
        if (single(member, featureName) == null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_PRESENTATION_FLAG, path,
                THIS + memberKind + " has no '" + featureName + "' holder. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "The platform's own factory gives every form attribute and column both " //$NON-NLS-1$
                    + "'view' and 'edit', and a form written without them can be refused when " //$NON-NLS-1$
                    + "the configuration loads.")); //$NON-NLS-1$
        }
    }

    /**
     * A member is addressed by id, so it needs one. Only a MISSING id (the {@code 0} the model
     * answers when the {@code <id>} element is absent) is judged: negative ids are what the platform
     * writes for the singular nested items, and an {@code Addition} legitimately carries none.
     */
    private static void judgeId(EObject member, String kindLabel, String path, Map<Integer, String> ids,
        List<Finding> findings)
    {
        Object raw = value(member, FEATURE_ID);
        if (!(raw instanceof Integer))
        {
            return;
        }
        int id = ((Integer)raw).intValue();
        if (id == 0)
        {
            if (!FormValidationTree.isAddition(member))
            {
                findings.add(new Finding(SEVERITY_ERROR, CODE_MISSING_ID, path,
                    THIS + kindLabel + " has no id; it serializes without an <id> element and EDT " //$NON-NLS-1$
                        + "then refuses the form.")); //$NON-NLS-1$
            }
            return;
        }
        String first = ids.putIfAbsent(Integer.valueOf(id), nameOf(member));
        if (first != null)
        {
            findings.add(new Finding(SEVERITY_ERROR, CODE_DUPLICATE_ID, path,
                "Id " + id + " is used by both '" + first + "' and '" + nameOf(member) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "'; EDT addresses this " + kindLabel + " by id and refuses the form.")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
