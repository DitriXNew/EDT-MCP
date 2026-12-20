/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

/**
 * Structural validation of a managed form's model - the connectivity a form needs to be openable
 * and editable, which neither BSL validation nor EDT's own markers answer (issue #473).
 *
 * <p>Read-only by construction: it takes the tx-bound form model and returns findings. Nothing here
 * repairs, exports or touches the model, so the same call is usable from a WRITE transaction before
 * commit as well as from a read-only audit.</p>
 *
 * <p><b>What it walks, and why that matters.</b> Everything structural goes through
 * {@link PersistedContents}, never {@code eAllContents()}: on an EDT 2026.2 form the root alone
 * answers three COMPUTED containments - the whole BSL context, the 22 inferred standard commands
 * and a global-command-source marker - none of them authored by anyone. Judged through
 * {@code eAllContents()} they would each fail an "unnamed" or "no id" check, and the report would be
 * a list of defects the user cannot fix and did not create.</p>
 *
 * <p><b>What the rules were measured against.</b> The name and id rules exempt {@code Addition}
 * (a table's search string, view status and search control). Across a full real configuration -
 * 323 668 persisted items - those are the ONLY items carrying no name (176) and the only ones whose
 * id is absent (209). Negative ids are normal for the singular nested items (an extended tooltip's
 * id is negative), so only a MISSING id is judged.</p>
 */
public final class FormModelValidator
{
    static final String FEATURE_ATTRIBUTES = "attributes"; //$NON-NLS-1$
    static final String FEATURE_FORM_COMMANDS = "formCommands"; //$NON-NLS-1$
    static final String FEATURE_HANDLERS = "handlers"; //$NON-NLS-1$
    static final String FEATURE_ID = "id"; //$NON-NLS-1$
    static final String FEATURE_EXT_INFO = "extInfo"; //$NON-NLS-1$
    /** The label the handler table uses for a form-level owner; kept identical on purpose. */
    static final String FORM_PATH = "(form)"; //$NON-NLS-1$

    public static final String SEVERITY_ERROR = "error"; //$NON-NLS-1$
    public static final String SEVERITY_WARNING = "warning"; //$NON-NLS-1$

    // The finding codes, declared once - see CODES below for the contract they form.
    public static final String CODE_MULTIPLE_MAIN_ATTRIBUTES = "multiple-main-attributes"; //$NON-NLS-1$
    public static final String CODE_ORPHAN_FORM_EXT_INFO = "orphan-form-ext-info"; //$NON-NLS-1$
    public static final String CODE_MISSING_AUTO_COMMAND_BAR = "missing-auto-command-bar"; //$NON-NLS-1$
    public static final String CODE_INVALID_AUTO_COMMAND_BAR_ID = "invalid-auto-command-bar-id"; //$NON-NLS-1$
    public static final String CODE_UNNAMED_MEMBER = "unnamed-member"; //$NON-NLS-1$
    public static final String CODE_DUPLICATE_NAME = "duplicate-name"; //$NON-NLS-1$
    public static final String CODE_MISSING_ID = "missing-id"; //$NON-NLS-1$
    public static final String CODE_DUPLICATE_ID = "duplicate-id"; //$NON-NLS-1$
    public static final String CODE_MISSING_DATA_PATH = "missing-data-path"; //$NON-NLS-1$
    public static final String CODE_EMPTY_DATA_PATH = "empty-data-path"; //$NON-NLS-1$
    public static final String CODE_UNRESOLVED_DATA_PATH = "unresolved-data-path"; //$NON-NLS-1$
    public static final String CODE_MISSING_COMMAND_REFERENCE = "missing-command-reference"; //$NON-NLS-1$
    public static final String CODE_UNRESOLVED_COMMAND_REFERENCE = "unresolved-command-reference"; //$NON-NLS-1$
    public static final String CODE_INVALID_EXTENDED_TOOLTIP_TYPE = "invalid-extended-tooltip-type"; //$NON-NLS-1$
    public static final String CODE_MISSING_EXT_INFO = "missing-ext-info"; //$NON-NLS-1$
    public static final String CODE_STALE_EXT_INFO = "stale-ext-info"; //$NON-NLS-1$
    public static final String CODE_NON_POSITIVE_EXT_INFO_SIZE = "non-positive-ext-info-size"; //$NON-NLS-1$
    public static final String CODE_MISSING_PRESENTATION_FLAG = "missing-presentation-flag"; //$NON-NLS-1$
    public static final String CODE_EMPTY_COMMAND_ACTION = "empty-command-action"; //$NON-NLS-1$
    public static final String CODE_EXTENSION_HANDLER_WITHOUT_CALL_TYPE =
        "extension-handler-without-call-type"; //$NON-NLS-1$
    public static final String CODE_INVALID_EXTENSION_CALL_TYPE = "invalid-extension-call-type"; //$NON-NLS-1$
    public static final String CODE_DUPLICATE_HANDLER_BINDING = "duplicate-handler-binding"; //$NON-NLS-1$
    public static final String CODE_EMPTY_HANDLER_NAME = "empty-handler-name"; //$NON-NLS-1$
    public static final String CODE_UNRESOLVED_EVENT_REFERENCE = "unresolved-event-reference"; //$NON-NLS-1$
    public static final String CODE_FOREIGN_EVENT_REFERENCE = "foreign-event-reference"; //$NON-NLS-1$
    public static final String CODE_INVALID_FORM_VALUE_TYPE = FormValueTypePolicy.INVALID_TYPE;
    public static final String CODE_UNAVAILABLE_FORM_VALUE_TYPES = FormValueTypePolicy.UNAVAILABLE;
    public static final String CODE_INVALID_SOURCE_VALUE = "invalid-source-value"; //$NON-NLS-1$
    public static final String CODE_UNREADABLE_SOURCE_CONTENT = "unreadable-source-content"; //$NON-NLS-1$
    public static final String CODE_SOURCE_LOAD_WARNING = "source-load-warning"; //$NON-NLS-1$
    public static final String CODE_SOURCE_NOT_CHECKED = "source-not-checked"; //$NON-NLS-1$

    /**
     * Every finding code this engine can emit. A code is documented as STABLE for a caller to
     * branch on, so the set is declared once here and pinned against the tool guide by
     * {@code ValidateFormModelToolTest}: a new code with no guide row now fails the build,
     * which is what three rounds of "the guide does not list it" needed and did not have.
     */
    public static final List<String> CODES = List.of(
        CODE_MULTIPLE_MAIN_ATTRIBUTES, CODE_ORPHAN_FORM_EXT_INFO, CODE_MISSING_AUTO_COMMAND_BAR,
        CODE_INVALID_AUTO_COMMAND_BAR_ID, CODE_UNNAMED_MEMBER, CODE_DUPLICATE_NAME,
        CODE_MISSING_ID, CODE_DUPLICATE_ID, CODE_MISSING_DATA_PATH,
        CODE_EMPTY_DATA_PATH, CODE_UNRESOLVED_DATA_PATH, CODE_MISSING_COMMAND_REFERENCE,
        CODE_UNRESOLVED_COMMAND_REFERENCE, CODE_INVALID_EXTENDED_TOOLTIP_TYPE, CODE_MISSING_EXT_INFO,
        CODE_STALE_EXT_INFO, CODE_NON_POSITIVE_EXT_INFO_SIZE, CODE_MISSING_PRESENTATION_FLAG, CODE_EMPTY_COMMAND_ACTION,
        CODE_EXTENSION_HANDLER_WITHOUT_CALL_TYPE, CODE_INVALID_EXTENSION_CALL_TYPE,
        CODE_DUPLICATE_HANDLER_BINDING, CODE_EMPTY_HANDLER_NAME, CODE_UNRESOLVED_EVENT_REFERENCE,
        CODE_FOREIGN_EVENT_REFERENCE, CODE_INVALID_FORM_VALUE_TYPE, CODE_UNAVAILABLE_FORM_VALUE_TYPES,
        CODE_INVALID_SOURCE_VALUE, CODE_UNREADABLE_SOURCE_CONTENT, CODE_SOURCE_LOAD_WARNING,
        CODE_SOURCE_NOT_CHECKED);

    private FormModelValidator()
    {
    }

    @FunctionalInterface
    public interface EventPublication
    {
        /** The names of the events {@code container} publishes; EMPTY means "cannot tell". */
        List<String> publishedBy(EObject container);
    }

    /**
     * One structural defect, addressed the way every other form tool addresses a member so the
     * caller can paste the path straight into {@code modify_metadata} or {@code get_metadata_details}.
     */
    public static final class Finding
    {
        /** {@link #SEVERITY_ERROR} or {@link #SEVERITY_WARNING}. */
        public final String severity;
        /** A stable kebab-case code, safe to branch on. */
        public final String code;
        /**
         * WHERE the defect is, in the address vocabulary the other form tools use -
         * {@code Field.Description}, {@code Attribute.A.Column.C}, {@code (form)} for the root.
         *
         * <p>Most of these paste straight into {@code get_metadata_details} or
         * {@code modify_metadata}. Three cannot, by construction: an {@code Addition} and an
         * additional column have no address in that vocabulary at all, and a DUPLICATE name is
         * ambiguous - which is the defect being reported. There the path is a location, not an
         * address.</p>
         */
        public final String path;
        /** What is wrong, in one sentence, naming what to do about it where that is knowable. */
        public final String message;

        Finding(String severity, String code, String path, String message)
        {
            this.severity = severity;
            this.code = code;
            this.path = path;
            this.message = message;
        }
    }

    /**
     * Validates the form's structure.
     *
     * @param formModel the editable content form, on the tx-bound model (never {@code null})
     * @return the findings, in walk order, empty when the form is structurally sound
     */
    public static List<Finding> validate(EObject formModel)
    {
        return validate(formModel, container -> List.of());
    }

    /**
     * Validates the form's structure with a source for the events each handler owner publishes.
     *
     * @param formModel the editable content form, on the tx-bound model (never {@code null})
     * @param publication the platform event publication, empty when it cannot be determined
     * @return the findings, in walk order, empty when the form is structurally sound
     */
    public static List<Finding> validate(EObject formModel, EventPublication publication)
    {
        List<Finding> findings = new ArrayList<>();
        List<EObject> items = FormValidationTree.itemTree(formModel);
        FormModelRootChecks.checkMainAttribute(formModel, findings);
        FormModelRootChecks.checkFormExtInfo(formModel, findings);
        FormModelRootChecks.checkAutoCommandBar(formModel, findings);
        FormModelNamespaceChecks.checkNamespaces(formModel, items, findings);
        FormModelItemChecks.checkAttributeExtInfos(formModel, findings);
        FormModelItemChecks.checkItems(formModel, items, findings);
        FormModelHandlerChecks.checkHandlers(formModel, items, publication, findings);
        FormModelCommandChecks.checkCommandActions(formModel, findings);
        FormModelRootChecks.checkValueTypes(formModel, findings);
        return findings;
    }

    /**
     * The findings for what EDT's parser reported on the form's source file ({@link FormSourceCheck}).
     * The path of each is a location in the form content ({@code <form FQN>.Form:<line>:<column>}), not a form address.
     *
     * @param problems the source-file problems
     * @return the findings, in the same order
     */
    public static List<Finding> sourceFindings(List<FormSourceCheck.Problem> problems)
    {
        List<Finding> findings = new ArrayList<>();
        for (FormSourceCheck.Problem problem : problems)
        {
            switch (problem.kind())
            {
                case INVALID_VALUE -> findings.add(new Finding(SEVERITY_ERROR, CODE_INVALID_SOURCE_VALUE,
                    problem.location(), problem.message()));
                case UNREADABLE -> findings.add(new Finding(SEVERITY_ERROR, CODE_UNREADABLE_SOURCE_CONTENT,
                    problem.location(), problem.message()));
                case WARNING -> findings.add(new Finding(SEVERITY_WARNING, CODE_SOURCE_LOAD_WARNING,
                    problem.location(), problem.message()));
                default -> findings.add(new Finding(SEVERITY_WARNING, CODE_SOURCE_NOT_CHECKED,
                    problem.location(), problem.message()));
            }
        }
        return findings;
    }
}
