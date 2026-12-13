/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

/** Shared model features, classifiers, enum literals and localized designer names. */
final class FormModelNames
{
    private FormModelNames()
    {
    }

    // Form-model feature names (reflective).
    static final String FEATURE_ITEMS = "items"; //$NON-NLS-1$
    static final String FEATURE_ATTRIBUTES = "attributes"; //$NON-NLS-1$
    /** The COLUMNS of a form attribute whose value type is an in-memory collection (issue #295). */
    static final String FEATURE_COLUMNS = "columns"; //$NON-NLS-1$
    static final String FEATURE_ADDITIONAL_COLUMNS = "additionalColumns"; //$NON-NLS-1$
    static final String FEATURE_TABLE_PATH = "tablePath"; //$NON-NLS-1$
    static final String FEATURE_FORM_COMMANDS = "formCommands"; //$NON-NLS-1$
    /** The inferred commands of a {@code FormStandardCommandSource}; transient, but readable. */
    static final String FEATURE_STANDARD_COMMANDS = "commands"; //$NON-NLS-1$

    /** The form's own {@code parameters} containment - FormParameter, issue #396. */
    static final String FEATURE_PARAMETERS = "parameters"; //$NON-NLS-1$
    static final String FEATURE_VALUE_TYPE = "valueType"; //$NON-NLS-1$
    static final String FEATURE_TYPE = "type"; //$NON-NLS-1$
    static final String FEATURE_EXT_INFO = "extInfo"; //$NON-NLS-1$
    static final String FEATURE_ID = "id"; //$NON-NLS-1$
    static final String FEATURE_NAME = "name"; //$NON-NLS-1$
    /** The RUSSIAN name of a platform member (an event, in particular) - the twin of {@code name}. */
    static final String FEATURE_NAME_RU = "nameRu"; //$NON-NLS-1$
    /** The event an EventHandler is bound to (its {@code name} / {@code nameRu} is the event name). */
    static final String FEATURE_EVENT = "event"; //$NON-NLS-1$
    /** The command-bar / menu "auto-fill from the form commands" flag. */
    static final String FEATURE_AUTO_FILL = "autoFill"; //$NON-NLS-1$
    /** The default field ext-info EClass (a plain input field, before the value type is known). */
    static final String ECLASS_INPUT_FIELD_EXT_INFO = "InputFieldExtInfo"; //$NON-NLS-1$
    /** The form attribute's "is the form's main data source" flag. */
    static final String FEATURE_MAIN = "main"; //$NON-NLS-1$
    /** A FormField/column's edit-mode enum feature (Enter / EnterOnInput). */
    static final String FEATURE_EDIT_MODE = "editMode"; //$NON-NLS-1$
    /** The dynamic-list ext-info EClass and its query-carrying features. */
    static final String ECLASS_DYNAMIC_LIST_EXT_INFO = "DynamicListExtInfo"; //$NON-NLS-1$
    static final String FEATURE_ENABLED = "enabled"; //$NON-NLS-1$
    static final String FEATURE_AUTO_COMMAND_BAR = "autoCommandBar"; //$NON-NLS-1$
    static final String FEATURE_ACTION = "action"; //$NON-NLS-1$
    static final String FEATURE_HANDLER = "handler"; //$NON-NLS-1$
    static final String FEATURE_MD_FORM = "mdForm"; //$NON-NLS-1$
    static final String FEATURE_GROUP = "group"; //$NON-NLS-1$
    static final String FEATURE_BASE_FORM = "baseForm"; //$NON-NLS-1$
    static final String FEATURE_EXTENSION_FORM = "extensionForm"; //$NON-NLS-1$

    // Concrete form-model classifier names (resolved on the form EPackage).
    static final String ECLASS_FORM_GROUP = "FormGroup"; //$NON-NLS-1$
    static final String ECLASS_DECORATION = "Decoration"; //$NON-NLS-1$
    static final String ECLASS_ABSTRACT_FORM_ATTRIBUTE = "AbstractFormAttribute"; //$NON-NLS-1$
    static final String ECLASS_FORM_ITEM = "FormItem"; //$NON-NLS-1$
    static final String ECLASS_FORM_FIELD = "FormField"; //$NON-NLS-1$
    static final String ECLASS_USUAL_GROUP_EXT_INFO = "UsualGroupExtInfo"; //$NON-NLS-1$
    static final String ECLASS_LABEL_DECORATION_EXT_INFO = "LabelDecorationExtInfo"; //$NON-NLS-1$
    static final String ECLASS_FORM_COMMAND = "FormCommand"; //$NON-NLS-1$
    static final String ECLASS_FORM_STANDARD_COMMAND = "FormStandardCommand"; //$NON-NLS-1$

    /** A form PARAMETER - a data member of the form, not an item in its tree (issue #396). */
    static final String ECLASS_FORM_PARAMETER = "FormParameter"; //$NON-NLS-1$
    static final String ECLASS_AUTO_COMMAND_BAR = "AutoCommandBar"; //$NON-NLS-1$
    static final String ECLASS_CONTEXT_MENU = "ContextMenu"; //$NON-NLS-1$
    static final String ECLASS_TABLE = "Table"; //$NON-NLS-1$
    /** The concrete table-addition EClass (search string / view status / search control). */
    static final String ECLASS_ADDITION = "Addition"; //$NON-NLS-1$
    static final String ECLASS_EXTENDED_TOOLTIP = "ExtendedTooltip"; //$NON-NLS-1$
    /** The {@code callType} EAttribute (EEnum {@code ExtendedMethodCallType}) on EventHandlerExtension. */
    static final String FEATURE_CALL_TYPE = "callType"; //$NON-NLS-1$
    static final String TYPE_LITERAL_USUAL_GROUP = "UsualGroup"; //$NON-NLS-1$
    static final String TYPE_LITERAL_LABEL = "Label"; //$NON-NLS-1$
    /** Group {@code type} literals whose items are command-bar buttons (CommandBarButton). */
    static final String TYPE_LITERAL_COMMAND_BAR = "CommandBar"; //$NON-NLS-1$
    static final String TYPE_LITERAL_BUTTON_GROUP = "ButtonGroup"; //$NON-NLS-1$
    static final String TYPE_LITERAL_POPUP = "Popup"; //$NON-NLS-1$
    static final String TYPE_LITERAL_PAGES = "Pages"; //$NON-NLS-1$
    static final String TYPE_LITERAL_COLUMN_GROUP = "ColumnGroup"; //$NON-NLS-1$
    /** The single handler "event" of a form command (its FQN leaf: {@code Command.X.Handler.Action}). */
    static final String COMMAND_ACTION_EVENT = "Action"; //$NON-NLS-1$
    /** The horizontal-alignment feature name on a command bar / label-decoration ext info. */
    static final String KEY_HORIZONTAL_ALIGN = "horizontalAlign"; //$NON-NLS-1$
    /** The event-handlers collection feature name on a form element. */
    static final String KEY_HANDLERS = "handlers"; //$NON-NLS-1$
    /** The auto-max-width boolean feature name on a visual item / ext info. */
    static final String KEY_AUTO_MAX_WIDTH = "autoMaxWidth"; //$NON-NLS-1$
    /** The auto-max-height boolean feature name on a visual item / ext info. */
    static final String KEY_AUTO_MAX_HEIGHT = "autoMaxHeight"; //$NON-NLS-1$
    /** The concrete {@code Button} form-item EClass / platform-type-map key. */
    static final String ELEM_BUTTON = "Button"; //$NON-NLS-1$
    /** The leading fragment of the "invalid event" error message. */
    static final String ERR_EVENT_PREFIX = "Event '"; //$NON-NLS-1$
    /** The leading fragment of the "item already exists" error message. */
    static final String ERR_ITEM_EXISTS = "Form item already exists: "; //$NON-NLS-1$
    /** The legacy managed-form platform type name (swapped with {@code ClientApplicationForm}). */
    static final String TYPE_MANAGED_FORM = "ManagedForm"; //$NON-NLS-1$

    // Russian kind / form tokens, built from code points so this source stays pure ASCII (the same
    // non-UTF-8 Tycho-build guard the rest of the project uses; no raw Cyrillic literals).
    static final String RU_ATTRIBUTE = cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442);
    static final String RU_COMMAND = cp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430);
    static final String RU_GROUP = cp(0x0433, 0x0440, 0x0443, 0x043f, 0x043f, 0x0430);
    static final String RU_DECORATION = cp(0x0434, 0x0435, 0x043a, 0x043e, 0x0440, 0x0430, 0x0446, 0x0438, 0x044f);
    static final String RU_FIELD = cp(0x043f, 0x043e, 0x043b, 0x0435);
    static final String RU_BUTTON = cp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0430);
    static final String RU_TABLE = cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430);
    static final String RU_ATTRIBUTES = cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442, 0x044b);
    static final String RU_COMMANDS = cp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x044b);
    static final String RU_PARAMETER = cp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440);
    static final String RU_PARAMETERS = cp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440, 0x044b);
    static final String RU_GROUPS = cp(0x0433, 0x0440, 0x0443, 0x043f, 0x043f, 0x044b);
    static final String RU_DECORATIONS = cp(0x0434, 0x0435, 0x043a, 0x043e, 0x0440, 0x0430, 0x0446, 0x0438, 0x0438);
    static final String RU_FIELDS = cp(0x043f, 0x043e, 0x043b, 0x044f);
    static final String RU_BUTTONS = cp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0438);
    static final String RU_TABLES = cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x044b);
    static final String RU_COLUMN = cp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0430);
    static final String RU_COLUMNS = cp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0438);
    // The Russian platform NAMES of the value types this writer classifies are not repeated here: the
    // classification is asked of MetadataTypeBuilder, whose bilingual kind maps are the same ones the
    // type builder resolves a spec with (issue #295 review).
    // Unlike the kind tokens above (matched through the lowercasing kindForToken), this one is an
    // event LEAF: it is both matched case-insensitively and EMITTED as a scoping address segment,
    // so it is held in the capitalized spelling EDT renders.
    static final String RU_ACTION = cp(0x0414, 0x0435, 0x0439, 0x0441, 0x0442, 0x0432, 0x0438, 0x0435);
    // Auto-child name suffixes, localized by the configuration SCRIPT VARIANT the way the designer's
    // FormObjectDefaultNameProvider localizes them (RasshirennayaPodskazka / KontekstnoeMenyu).
    static final String RU_SUFFIX_EXTENDED_TOOLTIP = cp(0x0420, 0x0430, 0x0441, 0x0448,
        0x0438, 0x0440, 0x0435, 0x043d, 0x043d, 0x0430, 0x044f, 0x041f, 0x043e, 0x0434, 0x0441,
        0x043a, 0x0430, 0x0437, 0x043a, 0x0430);
    static final String RU_SUFFIX_CONTEXT_MENU = cp(0x041a, 0x043e, 0x043d, 0x0442, 0x0435,
        0x043a, 0x0441, 0x0442, 0x043d, 0x043e, 0x0435, 0x041c, 0x0435, 0x043d, 0x044e);
    /** ru "КоманднаяПанель" - the script-variant suffix for a table's own command bar name. */
    static final String RU_SUFFIX_COMMAND_BAR = cp(0x041a, 0x043e, 0x043c, 0x0430, 0x043d,
        0x0434, 0x043d, 0x0430, 0x044f, 0x041f, 0x0430, 0x043d, 0x0435, 0x043b, 0x044c);
    /** ru "СтрокаПоиска" - the script-variant suffix for a table's search-string addition name. */
    static final String RU_SUFFIX_SEARCH_STRING = cp(0x0421, 0x0442, 0x0440, 0x043e, 0x043a,
        0x0430, 0x041f, 0x043e, 0x0438, 0x0441, 0x043a, 0x0430);
    /** ru "СостояниеПросмотра" - the script-variant suffix for a table's view-status addition name. */
    static final String RU_SUFFIX_VIEW_STATUS = cp(0x0421, 0x043e, 0x0441, 0x0442, 0x043e,
        0x044f, 0x043d, 0x0438, 0x0435, 0x041f, 0x0440, 0x043e, 0x0441, 0x043c, 0x043e, 0x0442, 0x0440,
        0x0430);
    /** ru "УправлениеПоиском" - the script-variant suffix for a table's search-control addition name. */
    static final String RU_SUFFIX_SEARCH_CONTROL = cp(0x0423, 0x043f, 0x0440, 0x0430, 0x0432,
        0x043b, 0x0435, 0x043d, 0x0438, 0x0435, 0x041f, 0x043e, 0x0438, 0x0441, 0x043a, 0x043e, 0x043c);
    static final String RU_LINE_NUMBER = cp(0x041d, 0x043e, 0x043c, 0x0435, 0x0440, 0x0421,
        0x0442, 0x0440, 0x043e, 0x043a, 0x0438);
    /** ru "Объект" - the main object-form attribute Name in a Russian script variant (== "Object"). */
    static final String RU_MAIN_ATTRIBUTE_NAME = cp(0x041e, 0x0431, 0x044a, 0x0435, 0x043a,
        0x0442);
    // The standard-attribute programmatic names the EDT "New form" wizard binds by default. They are
    // bilingual: in a Russian script variant the standard attributes carry the Russian programmatic
    // name (a dotted dataPath segment IS the programmatic name), so the generated dataPath matches the
    // owner's actual sub-attribute (e.g. "Объект.Номер" vs "Object.Number"). Issue #208.
    static final String EN_DOCUMENT_NUMBER = "Number"; //$NON-NLS-1$
    static final String RU_DOCUMENT_NUMBER = cp(0x041d, 0x043e, 0x043c, 0x0435, 0x0440);
    static final String EN_DOCUMENT_DATE = "Date"; //$NON-NLS-1$
    static final String RU_DOCUMENT_DATE = cp(0x0414, 0x0430, 0x0442, 0x0430);
    static final String EN_CATALOG_CODE = "Code"; //$NON-NLS-1$
    static final String RU_CATALOG_CODE = cp(0x041a, 0x043e, 0x0434);
    static final String EN_CATALOG_DESCRIPTION = "Description"; //$NON-NLS-1$
    static final String RU_CATALOG_DESCRIPTION =
        cp(0x041d, 0x0430, 0x0438, 0x043c, 0x0435, 0x043d, 0x043e, 0x0432, 0x0430, 0x043d, 0x0438, 0x0435);

    /** Builds a string from BMP code points (keeps this source pure ASCII). Delegates to the shared
     * {@link MetadataLanguageUtils#cp}. */
    static String cp(int... codePoints)
    {
        return MetadataLanguageUtils.cp(codePoints);
    }
}
