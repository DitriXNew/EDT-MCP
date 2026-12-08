/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttributeColumn;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.form.model.PropertyInfo;
import com._1c.g5.v8.dt.form.service.FormIdentifierService;
import com._1c.g5.v8.dt.form.service.attribute.FormAttributeManagementService;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.form.util.PropertyInfoUtil;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldTableDef;
import com._1c.g5.v8.dt.metadata.mdclass.AccountingRegister;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.CalculationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessorAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;

/**
 * Shared writer for the editable FORM CONTENT model ({@code com._1c.g5.v8.dt.form.model.Form}, a
 * separate top object reached from a {@code BasicForm} mdo via {@code getForm()}).
 *
 * <p>Form elements are constructed reflectively (by feature / classifier name); nested platform
 * paths are validated through EDT's typed data-tree service. Form-MEMBER editing (adding a form attribute,
 * command or visual item, binding event handlers, moving items) resolves everything on the editable
 * form instance's own EPackage; form-OBJECT creation ({@link #createForm}) resolves the form
 * EPackage from the global EMF package registry by its nsURI ({@code http://g5.1c.ru/v8/dt/form} -
 * the mdclass {@code BasicForm.form} reference is typed by the mdclass-own {@code AbstractForm}
 * base, so the mdclass metamodel deliberately does NOT lead into the form package) and builds the
 * renderable content form with EDT's default structure through that package's factory.</p>
 *
 * <p>This is the canonical home for the form-write logic that {@code create_metadata} (and, until
 * they are removed, the {@code add_form_*} tools) use. Mutation MUST run inside a BM write
 * transaction on the re-fetched content form; the shared scaffold ({@link #resolveForEdit} +
 * {@link #writeEditableForm} / {@link #readEditableForm}) owns the resolve -&gt; transact -&gt;
 * force-export pipeline, so tools only supply the per-call work.</p>
 */
public final class FormElementWriter
{
    /** Same service-access pattern as UseAlwaysSupport; replaceable only by headless tests. */
    static Supplier<IDataSourceInfoAssociationService> dataSourcesSource =
        () -> ServiceAccess.get(IDataSourceInfoAssociationService.class);

    static Supplier<FormAttributeManagementService> attributeManagementSource = () -> {
        Activator activator = Activator.getDefault();
        return activator == null ? null : activator.getFormAttributeManagementService();
    };

    @FunctionalInterface
    interface TableResolver
    {
        AdditionalColumnTable resolve(EObject formModel, String ownerName, List<String> tableSegments);
    }

    static TableResolver additionalColumnTables = FormElementWriter::resolveAdditionalColumnTable;

    /** Canonical path and both-language child names from EDT, or an actionable refusal. */
    static final class AdditionalColumnTable
    {
        final List<String> segments;
        final List<String> childNames;
        final String error;

        AdditionalColumnTable(List<String> segments, List<String> childNames, String error)
        {
            this.segments = segments;
            this.childNames = childNames;
            this.error = error;
        }
    }

    // Form-model feature names (reflective).
    private static final String FEATURE_ITEMS = "items"; //$NON-NLS-1$
    private static final String FEATURE_ATTRIBUTES = "attributes"; //$NON-NLS-1$
    /** The COLUMNS of a form attribute whose value type is an in-memory collection (issue #295). */
    private static final String FEATURE_COLUMNS = "columns"; //$NON-NLS-1$
    private static final String FEATURE_ADDITIONAL_COLUMNS = "additionalColumns"; //$NON-NLS-1$
    private static final String FEATURE_TABLE_PATH = "tablePath"; //$NON-NLS-1$
    private static final String FEATURE_FORM_COMMANDS = "formCommands"; //$NON-NLS-1$
    /** The inferred commands of a {@code FormStandardCommandSource}; transient, but readable. */
    private static final String FEATURE_STANDARD_COMMANDS = "commands"; //$NON-NLS-1$
    /** Dynamic-list paths whose UseAlways value differs from the unchecked default. */
    private static final String FEATURE_NOT_DEFAULT_USE_ALWAYS_ATTRIBUTES =
        "notDefaultUseAlwaysAttributes"; //$NON-NLS-1$

    /** The form's own {@code parameters} containment - FormParameter, issue #396. */
    private static final String FEATURE_PARAMETERS = "parameters"; //$NON-NLS-1$
    private static final String FEATURE_TITLE = "title"; //$NON-NLS-1$
    private static final String FEATURE_VALUE_TYPE = "valueType"; //$NON-NLS-1$
    private static final String FEATURE_TYPE = "type"; //$NON-NLS-1$
    private static final String FEATURE_EXT_INFO = "extInfo"; //$NON-NLS-1$
    private static final String FEATURE_ID = "id"; //$NON-NLS-1$
    private static final String FEATURE_NAME = "name"; //$NON-NLS-1$
    /** The RUSSIAN name of a platform member (an event, in particular) - the twin of {@code name}. */
    private static final String FEATURE_NAME_RU = "nameRu"; //$NON-NLS-1$
    /** The event an EventHandler is bound to (its {@code name} / {@code nameRu} is the event name). */
    private static final String FEATURE_EVENT = "event"; //$NON-NLS-1$
    /** The command-bar / menu "auto-fill from the form commands" flag. */
    private static final String FEATURE_AUTO_FILL = "autoFill"; //$NON-NLS-1$
    /** The default field ext-info EClass (a plain input field, before the value type is known). */
    private static final String ECLASS_INPUT_FIELD_EXT_INFO = "InputFieldExtInfo"; //$NON-NLS-1$
    /** The form attribute's "is the form's main data source" flag. */
    private static final String FEATURE_MAIN = "main"; //$NON-NLS-1$
    /** The form attribute's "store the value with the form's data" flag (the main Object carries it). */
    private static final String FEATURE_SAVED_DATA = "savedData"; //$NON-NLS-1$
    /** The form attribute's "use in view mode" presentation flag (an {@code AdjustableBoolean}). */
    private static final String FEATURE_VIEW = "view"; //$NON-NLS-1$
    /** The form attribute's "use in edit mode" presentation flag (an {@code AdjustableBoolean}). */
    private static final String FEATURE_EDIT = "edit"; //$NON-NLS-1$
    /** A FormField/column's edit-mode enum feature (Enter / EnterOnInput). */
    private static final String FEATURE_EDIT_MODE = "editMode"; //$NON-NLS-1$
    /** The English programmatic Name of a managed object form's main attribute. */
    private static final String MAIN_ATTRIBUTE_NAME_EN = "Object"; //$NON-NLS-1$
    /** The dynamic-list ext-info EClass and its query-carrying features. */
    private static final String ECLASS_DYNAMIC_LIST_EXT_INFO = "DynamicListExtInfo"; //$NON-NLS-1$
    private static final String FEATURE_QUERY_TEXT = "queryText"; //$NON-NLS-1$
    private static final String FEATURE_CUSTOM_QUERY = "customQuery"; //$NON-NLS-1$
    private static final String FEATURE_AUTO_FILL_AVAILABLE_FIELDS = "autoFillAvailableFields"; //$NON-NLS-1$
    /** "Dynamic data reading" - the designer enables it for a new dynamic list. */
    private static final String FEATURE_DYNAMIC_DATA_READ = "dynamicDataRead"; //$NON-NLS-1$
    /** The dynamic list's main table - a DbViewDef reference (resolved from an object FQN). */
    private static final String FEATURE_MAIN_TABLE = "mainTable"; //$NON-NLS-1$
    private static final String FEATURE_VISIBLE = "visible"; //$NON-NLS-1$
    private static final String FEATURE_ENABLED = "enabled"; //$NON-NLS-1$
    private static final String FEATURE_USER_VISIBLE = "userVisible"; //$NON-NLS-1$
    private static final String FEATURE_AUTO_COMMAND_BAR = "autoCommandBar"; //$NON-NLS-1$
    private static final String FEATURE_SEARCH_STRING_ADDITION = "searchStringAddition"; //$NON-NLS-1$
    private static final String FEATURE_VIEW_STATUS_ADDITION = "viewStatusAddition"; //$NON-NLS-1$
    private static final String FEATURE_SEARCH_CONTROL_ADDITION = "searchControlAddition"; //$NON-NLS-1$
    private static final String FEATURE_SOURCE = "source"; //$NON-NLS-1$
    private static final String FEATURE_ACTION = "action"; //$NON-NLS-1$
    private static final String FEATURE_HANDLER = "handler"; //$NON-NLS-1$
    private static final String FEATURE_USE = "use"; //$NON-NLS-1$
    private static final String FEATURE_COMMON = "common"; //$NON-NLS-1$
    private static final String FEATURE_EXTENDED_TOOLTIP = "extendedTooltip"; //$NON-NLS-1$
    private static final String FEATURE_CONTEXT_MENU = "contextMenu"; //$NON-NLS-1$
    private static final String FEATURE_MD_FORM = "mdForm"; //$NON-NLS-1$
    private static final String FEATURE_GROUP = "group"; //$NON-NLS-1$
    private static final String FEATURE_COMMAND_INTERFACE = "commandInterface"; //$NON-NLS-1$
    private static final String FEATURE_NAVIGATION_PANEL = "navigationPanel"; //$NON-NLS-1$
    private static final String FEATURE_COMMAND_BAR = "commandBar"; //$NON-NLS-1$
    private static final String FEATURE_BASE_FORM = "baseForm"; //$NON-NLS-1$
    private static final String FEATURE_EXTENSION_FORM = "extensionForm"; //$NON-NLS-1$
    private static final String FEATURE_ADOPTED = "adopted"; //$NON-NLS-1$
    private static final int DEFAULT_EXT_FORM_OBJECT_ID = 1_000_000;
    /** {@code FormChildrenGroup.VERTICAL} - the designer default children grouping before 8.5.1. */
    private static final String LITERAL_VERTICAL = "Vertical"; //$NON-NLS-1$
    /** The {@code Auto} enum literal/name ({@code FormChildrenGroup.AUTO}, {@code ShowTitle851.AUTO}). */
    private static final String LITERAL_AUTO = "Auto"; //$NON-NLS-1$

    // Concrete form-model classifier names (resolved on the form EPackage).
    private static final String ECLASS_FORM_GROUP = "FormGroup"; //$NON-NLS-1$
    /** The ABSTRACT base of every group-like form item ({@code FormGroup} / {@code AutoCommandBar} /
     * {@code ContextMenu} / the two actions panels) - what the {@code Group} kind token denotes. */
    private static final String ECLASS_GROUP_BASE = "Group"; //$NON-NLS-1$
    private static final String ECLASS_DECORATION = "Decoration"; //$NON-NLS-1$
    private static final String ECLASS_ABSTRACT_FORM_ATTRIBUTE = "AbstractFormAttribute"; //$NON-NLS-1$
    /** The concrete form-attribute EClass (the base is not exposed by every model). */
    private static final String ECLASS_FORM_ATTRIBUTE = "FormAttribute"; //$NON-NLS-1$
    private static final String ECLASS_FORM_ITEM = "FormItem"; //$NON-NLS-1$
    /** The form-model interface that declares {@code items} (Form, every Group, Table, Addition). */
    private static final String ECLASS_FORM_ITEM_CONTAINER = "FormItemContainer"; //$NON-NLS-1$
    /** The form-model interface that declares {@code handlers} (Form, FormField, Table, every ext-info). */
    private static final String ECLASS_EVENT_HANDLER_CONTAINER = "EventHandlerContainer"; //$NON-NLS-1$
    private static final String ECLASS_FORM_FIELD = "FormField"; //$NON-NLS-1$
    private static final String ECLASS_USUAL_GROUP_EXT_INFO = "UsualGroupExtInfo"; //$NON-NLS-1$
    private static final String ECLASS_LABEL_DECORATION_EXT_INFO = "LabelDecorationExtInfo"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND = "FormCommand"; //$NON-NLS-1$
    private static final String ECLASS_FORM_STANDARD_COMMAND = "FormStandardCommand"; //$NON-NLS-1$

    /** A form PARAMETER - a data member of the form, not an item in its tree (issue #396). */
    private static final String ECLASS_FORM_PARAMETER = "FormParameter"; //$NON-NLS-1$
    private static final String ECLASS_FORM_ATTRIBUTE_COLUMN = "FormAttributeColumn"; //$NON-NLS-1$
    private static final String ECLASS_AUTO_COMMAND_BAR = "AutoCommandBar"; //$NON-NLS-1$
    private static final String ECLASS_CONTEXT_MENU = "ContextMenu"; //$NON-NLS-1$
    private static final String ECLASS_TABLE = "Table"; //$NON-NLS-1$
    /** The concrete table-addition EClass (search string / view status / search control). */
    private static final String ECLASS_ADDITION = "Addition"; //$NON-NLS-1$
    private static final String ECLASS_EXTENDED_TOOLTIP = "ExtendedTooltip"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND_HANDLER_CONTAINER = "FormCommandHandlerContainer"; //$NON-NLS-1$
    private static final String ECLASS_COMMAND_HANDLER = "CommandHandler"; //$NON-NLS-1$
    /**
     * The {@code form:EventHandlerExtension} EClass (subtype of {@code EventHandler}, same EPackage) a
     * configuration EXTENSION uses to intercept a base element's event with a {@code callType}. Resolved
     * reflectively from the form EPackage - no {@code com._1c.g5.v8.dt.form.model} compile import.
     */
    private static final String ECLASS_EVENT_HANDLER_EXTENSION = "EventHandlerExtension"; //$NON-NLS-1$
    /** The {@code callType} EAttribute (EEnum {@code ExtendedMethodCallType}) on EventHandlerExtension. */
    private static final String FEATURE_CALL_TYPE = "callType"; //$NON-NLS-1$
    /** The 1C UI call-type label "Instead" (Вместо) maps to the EMF enum literal "Override". */
    private static final String CALL_TYPE_UI_INSTEAD = "Instead"; //$NON-NLS-1$
    private static final String CALL_TYPE_LITERAL_OVERRIDE = "Override"; //$NON-NLS-1$
    /** Enum literal/name of the method-only call type, never valid for a form EVENT. */
    private static final String CALL_TYPE_NAME_CHANGE_AND_VALIDATE = "CHANGE_AND_VALIDATE"; //$NON-NLS-1$
    private static final String CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE = "ChangeAndValidate"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND_INTERFACE = "FormCommandInterface"; //$NON-NLS-1$
    private static final String ECLASS_FORM_COMMAND_INTERFACE_ITEMS = "FormCommandInterfaceItems"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_USUAL_GROUP = "UsualGroup"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_LABEL = "Label"; //$NON-NLS-1$
    /** Group {@code type} literals whose items are command-bar buttons (CommandBarButton). */
    private static final String TYPE_LITERAL_COMMAND_BAR = "CommandBar"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_BUTTON_GROUP = "ButtonGroup"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_POPUP = "Popup"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_PAGES = "Pages"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_PAGE = "Page"; //$NON-NLS-1$
    private static final String TYPE_LITERAL_COLUMN_GROUP = "ColumnGroup"; //$NON-NLS-1$
    /** The single handler "event" of a form command (its FQN leaf: {@code Command.X.Handler.Action}). */
    private static final String COMMAND_ACTION_EVENT = "Action"; //$NON-NLS-1$
    /** The parent token addressing the form's auto command bar (its {@code ChildItems} in Designer XML). */
    private static final String AUTO_COMMAND_BAR_TOKEN = "AutoCommandBar"; //$NON-NLS-1$
    /** The Designer-XML child-collection token, tolerated (and ignored) at the end of a parent path. */
    private static final String CHILD_ITEMS_TOKEN = "ChildItems"; //$NON-NLS-1$
    /** The owner's owned-form collection feature name (and FQN segment). */
    private static final String KEY_FORMS = "forms"; //$NON-NLS-1$
    /** The horizontal-alignment feature name on a command bar / label-decoration ext info. */
    private static final String KEY_HORIZONTAL_ALIGN = "horizontalAlign"; //$NON-NLS-1$
    /** The event-handlers collection feature name on a form element. */
    private static final String KEY_HANDLERS = "handlers"; //$NON-NLS-1$
    /** The auto-max-width boolean feature name on a visual item / ext info. */
    private static final String KEY_AUTO_MAX_WIDTH = "autoMaxWidth"; //$NON-NLS-1$
    /** The auto-max-height boolean feature name on a visual item / ext info. */
    private static final String KEY_AUTO_MAX_HEIGHT = "autoMaxHeight"; //$NON-NLS-1$
    /** The concrete {@code Button} form-item EClass / platform-type-map key. */
    private static final String ELEM_BUTTON = "Button"; //$NON-NLS-1$
    /** The leading fragment of the "invalid event" error message. */
    private static final String ERR_EVENT_PREFIX = "Event '"; //$NON-NLS-1$
    /** The leading fragment of the "item already exists" error message. */
    private static final String ERR_ITEM_EXISTS = "Form item already exists: "; //$NON-NLS-1$
    /** The legacy managed-form platform type name (swapped with {@code ClientApplicationForm}). */
    private static final String TYPE_MANAGED_FORM = "ManagedForm"; //$NON-NLS-1$

    /** A supported form-element kind, resolved from a (bilingual) FQN kind token. */
    public enum Kind { ATTRIBUTE, COMMAND, GROUP, DECORATION, FIELD, BUTTON, TABLE, COLUMN,
        PARAMETER }

    /** A parsed form-member FQN: the form path (for {@code resolveMdForm}) + the leaf kind/name. */
    public static final class FormMemberRef
    {
        /** The owning form path, normalized to the {@code Type.Object.forms.FormName} /
         * {@code CommonForm.Name} shape that {@code FormStructureReader.resolveMdForm} expects. */
        public final String formPath;
        /** The raw element kind token (English or Russian); resolve via {@link #kindForToken}. */
        public final String kindToken;
        /** The element's programmatic name (for a handler FQN, the EVENT name). */
        public final String name;
        /** For an ITEM-LEVEL handler FQN, the owning item's kind token; {@code null} for a form-level
         * member or handler. */
        public final String itemKindToken;
        /** For an ITEM-LEVEL handler FQN, the owning item's name; {@code null} otherwise. */
        public final String itemName;
        /**
         * For an attribute-COLUMN FQN ({@code ...Attribute.Table.Column.Name}), the owning form
         * attribute's name; {@code null} for every other shape. Deliberately NOT folded into
         * {@code itemName}: {@link #isItemLevel()} means "an event handler on a form item" to half a
         * dozen call sites, and a column is not that (issue #295).
         */
        public final String ownerAttributeName;
        /**
         * The table segments of an additional-column address - every segment between {@code Column} and
         * the column name, as the caller spelled them ({@code [Goods]} for {@code ...Column.Goods.Extra},
         * {@code [Sub, Deep]} for {@code ...Column.Sub.Deep.Extra}); {@code null} for every other shape.
         */
        public final List<String> tablePathSegments;

        /**
         * How many trailing FQN segments {@link #parse} consumed for this member - 2 for a form-level
         * member or handler, 4 for an item-level handler or direct column, 5 or more for an additional column. Carried rather
         * than re-derived: a caller that needs the OWNING FORM cuts this many segments off the
         * address, and re-deriving it from a boolean got the column shape wrong (it is not
         * item-level, yet its tail is 4), which scoped a marker filter to the ATTRIBUTE instead of
         * the form and answered a false all-clear (issue #295 review). Set where the shape is
         * actually decided, so a shape added later cannot forget to declare its length.
         */
        public final int tailSegments;

        FormMemberRef(String formPath, String kindToken, String name, String itemKindToken,
            String itemName, int tailSegments)
        {
            this(formPath, kindToken, name, itemKindToken, itemName, null, tailSegments);
        }

        FormMemberRef(String formPath, String kindToken, String name, String itemKindToken,
            String itemName, String ownerAttributeName, int tailSegments)
        {
            this(formPath, kindToken, name, itemKindToken, itemName, ownerAttributeName, null, tailSegments);
        }

        FormMemberRef(String formPath, String kindToken, String name, String itemKindToken,
            String itemName, String ownerAttributeName, List<String> tablePathSegments, int tailSegments)
        {
            this.formPath = formPath;
            this.kindToken = kindToken;
            this.name = name;
            this.itemKindToken = itemKindToken;
            this.itemName = itemName;
            this.ownerAttributeName = ownerAttributeName;
            this.tablePathSegments = tablePathSegments == null ? null
                : Collections.unmodifiableList(new ArrayList<>(tablePathSegments));
            this.tailSegments = tailSegments;
        }

        /** Whether the FQN addresses an event handler on a form ITEM (vs the form root). */
        public boolean isItemLevel()
        {
            return itemName != null;
        }

        /** Whether the FQN addresses a COLUMN of a form attribute (issue #295). */
        public boolean isAttributeColumn()
        {
            return ownerAttributeName != null;
        }

        /** Whether this column belongs to an additionalColumns entry rather than owner.columns. */
        public boolean isAdditionalColumn()
        {
            return tablePathSegments != null;
        }

        /**
         * The stored {@code tablePath} this additional-column address names: the owning attribute, then
         * every table segment ({@code Object.Goods}, {@code Rows.Sub.Deep}); {@code null} for every other
         * shape.
         */
        public List<String> additionalTablePath()
        {
            if (tablePathSegments == null)
            {
                return null;
            }
            List<String> path = new ArrayList<>();
            path.add(ownerAttributeName);
            path.addAll(tablePathSegments);
            return path;
        }
    }

    private FormElementWriter()
    {
        // utility class
    }

    /**
     * Parses a form-member FQN into its form path + leaf kind/name, or returns {@code null} when the
     * FQN does not address a form member. The recognized shapes are:
     * <ul>
     *   <li>{@code Type.Object.Form.FormName.Kind.Name} (form-level member/handler; the {@code Form}
     *       token may be {@code Form}/{@code Forms}/{@code Форма}/{@code Формы})</li>
     *   <li>{@code CommonForm.FormName.Kind.Name} (a CommonForm IS a form)</li>
     *   <li>{@code Type.Object.Form.FormName.ItemKind.ItemName.Handler.Event} (an event handler on a
     *       form ITEM) and its {@code CommonForm.FormName.ItemKind.ItemName.Handler.Event} variant</li>
     *   <li>{@code Type.Object.Form.FormName.Attribute.AttrName.Column.ColumnName} (a COLUMN of a
     *       collection-typed form attribute) and its {@code CommonForm.} variant - issue #295</li>
     *   <li>{@code ...Form.F.Attribute.Object.Column.Table.Name}: an additional column, every segment
     *       between {@code Column} and the name being its table path ({@code ...Column.Sub.Deep.Name}
     *       for a nested one), also supported on CommonForm</li>
     * </ul>
     * The form-element kind tokens are NOT confused with the mdclass member tokens because a mdclass
     * member FQN never carries a form token at position 2 nor starts with {@code CommonForm} followed
     * by a kind pair.
     */
    public static FormMemberRef parse(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        FormAddress address = FormAddress.ofPrefix(normFqn, 2);
        if (address == null)
        {
            return null;
        }
        String formPath = address.formPath();
        int rem = address.partCount; // index where the kind/name remainder begins
        int tail = p.length - rem;
        if (tail == 2)
        {
            // Form-level member or handler: Kind.Name.
            return new FormMemberRef(formPath, p[rem], p[rem + 1], null, null, tail);
        }
        if (tail == 4 && isHandlerToken(p[rem + 2]))
        {
            // Item-level handler: ItemKind.ItemName.Handler.Event.
            return new FormMemberRef(formPath, p[rem + 2], p[rem + 3], p[rem], p[rem + 1], tail);
        }
        if (tail >= 5 && isColumnToken(p[rem + 2]) && kindForToken(p[rem]) == Kind.ATTRIBUTE)
        {
            // Additional column: Attribute.AttrName.Column.<Table>...<Table>.ColumnName. Every segment
            // between Column and the name is the table path, so a nested entry (Rows.Sub.Deep) is
            // addressable too; the tail length alone tells it from a collection column (tail 4).
            return new FormMemberRef(formPath, p[rem + 2], p[p.length - 1], null, null,
                p[rem + 1], Arrays.asList(p).subList(rem + 3, p.length - 1), tail);
        }
        if (tail == 4 && isColumnToken(p[rem + 2]) && kindForToken(p[rem]) == Kind.ATTRIBUTE)
        {
            // Attribute column: Attribute.AttrName.Column.ColumnName (issue #295). Only an ATTRIBUTE
            // owns columns - a Field/Table column is part of the ITEM tree and is addressed as an item.
            return new FormMemberRef(formPath, p[rem + 2], p[rem + 3], null, null, p[rem + 1], tail);
        }
        return null;
    }

    /**
     * Whether every KIND token in {@code ref} names a form element kind this writer really
     * addresses - the STRICT question, as opposed to what {@link #parse} accepts.
     *
     * <p>{@code parse} is lenient about the leaf on purpose: it accepts any {@code Kind.Name} tail so
     * a caller holds a parsed shape to report on. A caller deciding whether an address could name
     * ANYTHING in ANY configuration needs the strict question instead - {@code Form.ItemForm.Fielld.
     * Code} parses, but {@code Fielld} is a kind nothing has, so no model needs to be read to answer.
     * Asking here keeps the strictness in the class that OWNS the kind catalogue, so a new kind is
     * accepted by both questions at once.</p>
     *
     * @param ref a parsed form-member reference, or {@code null}
     * @return {@code true} when the leaf kind - and, for an item-level handler, the owning item's
     *     kind too - is recognized
     */
    public static boolean addressesKnownKinds(FormMemberRef ref)
    {
        if (ref == null)
        {
            return false;
        }
        boolean leafKnown = kindForToken(ref.kindToken) != null || isHandlerToken(ref.kindToken);
        return ref.isItemLevel() ? leafKnown && kindForToken(ref.itemKindToken) != null : leafKnown;
    }

    /**
     * The FQN a write to {@code owner}'s {@code .mdo} must force-export: the owner itself when it is a
     * top BM object, else the nearest top object containing it ({@code bmGetFqn()} is legal only on a
     * top object). Every form owner today is a top object - top-level types and the external data
     * source Table, Cube and DimensionTable alike (a DimensionTable has its own
     * {@code Cubes/C/DimensionTables/DT/DT.mdo}, which registers its forms) - so this is the owner's own
     * FQN; the climb only keeps a future contained owner from calling {@code bmGetFqn()} illegally (#1149).
     *
     * @param owner the form's owner (may be {@code null})
     * @return the top object's FQN, or {@code null} when none can be named
     */
    public static String exportFqnOf(EObject owner)
    {
        EObject current = owner;
        java.util.Set<EObject> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        while (current != null && visited.add(current))
        {
            if (current instanceof IBmObject && ((IBmObject)current).bmIsTop())
            {
                return ((IBmObject)current).bmGetFqn();
            }
            current = current.eContainer();
        }
        return null;
    }

    /**
     * Builds the canonical owned-form path {@code Type.Object.forms.FormName} — THE shape
     * {@code FormStructureReader.resolveMdForm} / {@code MetadataPathResolver} expect. Single
     * owner of the literal so the parse helpers here and external callers (e.g. the delete
     * tool's form-object branch) cannot drift apart on the {@code .forms.} segment.
     *
     * @param ownerType the owner's TYPE token (e.g. {@code Catalog})
     * @param ownerName the owner object's name
     * @param formName the owned form's name
     * @return the {@code Type.Object.forms.FormName} path
     */
    public static String formPathOf(String ownerType, String ownerName, String formName)
    {
        return ownerType + "." + ownerName + ".forms." + formName; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether {@code token} is a recognized FORM segment of an FQN / form path:
     * {@code Form} / {@code Forms} and their Russian equivalents (singular / plural), case-insensitive.
     * This is THE form-token predicate - every consumer that parses a form path (this writer,
     * {@link MetadataPathResolver}) must share it so a form addressed one way (e.g. created via
     * {@code Catalog.X.Form.Y}) stays addressable everywhere (screenshot / layout snapshot).
     */
    public static boolean isFormToken(String token)
    {
        return isNestedKind(token, "Form"); //$NON-NLS-1$
    }

    /**
     * Whether {@code token} is any spelling the shared alias catalogue publishes for the nested kind
     * whose canonical English name is {@code canonicalEnglish}.
     *
     * <p>THE anti-drift seam for the structural tokens an exact address is parsed with. Each of
     * these predicates used to carry its own list of literals, and the object filter advertises the
     * catalogue - so every spelling the catalogue gained and a predicate did not became an address
     * we document and then refuse: the element resolves by name, the KIND check rejects it, and a
     * node that plainly exists is reported missing. That happened for the visual kinds (plural
     * tokens) and then again for {@code Handler}, which is the same bug in the neighbouring token.
     * Reading the catalogue makes the two impossible to disagree.</p>
     *
     * @param token the FQN segment to test (may be {@code null})
     * @param canonicalEnglish the kind's canonical English spelling
     * @return {@code true} when the catalogue maps {@code token} to that kind
     */
    private static boolean isNestedKind(String token, String canonicalEnglish)
    {
        return FormAddress.isKind(token, canonicalEnglish);
    }

    /**
     * If {@code normFqn} addresses a FORM ITSELF (not a member) - {@code Type.Object.Form(s).FormName}
     * (4 parts, form token at position 2) or {@code CommonForm.FormName} (2 parts) - returns the form
     * path normalized to the {@code Type.Object.forms.FormName} / {@code CommonForm.Name} shape that
     * {@code FormStructureReader.resolveMdForm} expects; otherwise {@code null}. Used to render a
     * form's structure from {@code get_metadata_details}.
     */
    public static String parseFormPath(String normFqn)
    {
        FormAddress address = FormAddress.ofFqn(normFqn);
        return address == null ? null : address.formPath();
    }

    /** A parsed form-OBJECT create FQN: the owner type/name + the new form's Name. */
    public static final class FormObjectRef
    {
        /** Owner metadata TYPE token, as supplied (English or Russian), e.g. {@code Catalog}. */
        public final String ownerType;
        /** Owner metadata object Name, e.g. {@code Products}. */
        public final String ownerName;
        /** Programmatic Name of the form to create, e.g. {@code ItemForm}. */
        public final String formName;
        /** The full owner address of a form owned by a NESTED external data source object; else {@code null}. */
        private final String nestedOwnerFqn;

        FormObjectRef(String ownerType, String ownerName, String formName)
        {
            this(ownerType, ownerName, formName, null);
        }

        FormObjectRef(String ownerType, String ownerName, String formName, String nestedOwnerFqn)
        {
            this.ownerType = ownerType;
            this.ownerName = ownerName;
            this.formName = formName;
            this.nestedOwnerFqn = nestedOwnerFqn;
        }

        /**
         * The owner FQN of the new form: {@code Type.Object}, or the full address of the nested external
         * data source Table / Cube / DimensionTable that owns it.
         */
        public String ownerFqn()
        {
            return nestedOwnerFqn != null ? nestedOwnerFqn : ownerType + "." + ownerName; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** Whether the owner is a nested object of an external data source (not a top-level object). */
        public boolean isNested()
        {
            return nestedOwnerFqn != null;
        }

        /** The internal form path {@code <owner>.forms.<Form>} (the owner has 2, 4 or 6 parts). */
        public String formPath()
        {
            return ownerFqn() + ".forms." + formName; //$NON-NLS-1$
        }
    }

    /**
     * If {@code normFqn} addresses a FORM OBJECT to CREATE on a metadata object -
     * {@code Type.Object.Form(s).FormName} (exactly 4 parts, a form token at position 2) - returns the
     * parsed owner + form name; otherwise {@code null}. This is the create counterpart of
     * {@link #parse} (which addresses a form MEMBER, 6+ parts) and of {@link #parseFormPath} (which
     * resolves an EXISTING form for reading): a 4-part form FQN is neither a member nor a top object, so
     * it is handled by {@code create_metadata}'s dedicated form-object branch.
     * <p>
     * A {@code CommonForm.Name} (2 parts) is NOT returned here: a CommonForm IS a top object and is
     * created through the normal top-level create path.
     */
    public static FormObjectRef parseFormObjectCreate(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if (p.length == 4 && isFormToken(p[2]))
        {
            return new FormObjectRef(p[0], p[1], p[3]);
        }
        return null;
    }

    /**
     * If {@code normFqn} addresses a FORM OBJECT to CREATE on a NESTED object of an external data source -
     * {@code ExternalDataSource.E.Table.T.Form.F}, {@code ExternalDataSource.E.Cube.C.Form.F} (6 parts) or
     * {@code ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F} (8 parts), a form token second from the
     * end and the source token first (either language) - returns the parsed reference whose
     * {@link FormObjectRef#ownerFqn()} is the nested owner's address; otherwise {@code null}. Only the
     * SHAPE is judged here: whether the owner exists and is a Table, Cube or DimensionTable is decided
     * against the model by the create tool, so a wrong owner kind gets a precise refusal.
     * <p>
     * Kept apart from {@link #parseFormObjectCreate}, which the read / delete / modify tools share and
     * which stays the exact 4-part grammar.
     */
    public static FormObjectRef parseNestedFormObjectCreate(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if ((p.length != 6 && p.length != 8) || !isFormToken(p[p.length - 2])
            || !"ExternalDataSource".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0]))) //$NON-NLS-1$
        {
            return null;
        }
        String owner = String.join(".", Arrays.copyOfRange(p, 0, p.length - 2)); //$NON-NLS-1$
        return new FormObjectRef(p[0], p[1], p[p.length - 1], owner);
    }

    /**
     * If {@code normFqn} addresses a form OBJECT owned by a top-level object OR by a nested external
     * data source object ({@code Type.Obj.Form.F}, {@code ...Table.T.Form.F}, {@code ...Cube.C.Form.F},
     * {@code ...Cube.C.DimensionTable.DT.Form.F}), returns the parsed reference; otherwise {@code null}.
     * The "is an owned form root" predicate of the read / modify / delete tools; unlike
     * {@link #parseFormObjectCreate} it also accepts the nested shapes.
     */
    public static FormObjectRef parseOwnedFormObject(String normFqn)
    {
        FormAddress address = FormAddress.ofFqn(normFqn);
        if (address == null || !address.isOwned())
        {
            return null;
        }
        return address.isNested()
            ? new FormObjectRef(address.ownerParts.get(0), address.ownerParts.get(1), address.formName,
                address.ownerFqn())
            : new FormObjectRef(address.ownerParts.get(0), address.ownerParts.get(1), address.formName);
    }

    // Russian kind / form tokens, built from code points so this source stays pure ASCII (the same
    // non-UTF-8 Tycho-build guard the rest of the project uses; no raw Cyrillic literals).
    private static final String RU_ATTRIBUTE = cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442); // rekvizit
    private static final String RU_COMMAND = cp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430); // komanda
    private static final String RU_GROUP = cp(0x0433, 0x0440, 0x0443, 0x043f, 0x043f, 0x0430); // gruppa
    private static final String RU_DECORATION = cp(0x0434, 0x0435, 0x043a, 0x043e, 0x0440, 0x0430, 0x0446, 0x0438, 0x044f); // dekoraciya
    private static final String RU_FIELD = cp(0x043f, 0x043e, 0x043b, 0x0435); // pole
    private static final String RU_BUTTON = cp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0430); // knopka
    private static final String RU_TABLE = cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430); // tablica
    private static final String RU_ATTRIBUTES = cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442, 0x044b); // rekvizity
    private static final String RU_COMMANDS = cp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x044b); // komandy
    private static final String RU_PARAMETER = cp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440); // parametr
    private static final String RU_PARAMETERS = cp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440, 0x044b); // parametry
    private static final String RU_GROUPS = cp(0x0433, 0x0440, 0x0443, 0x043f, 0x043f, 0x044b); // gruppy
    private static final String RU_DECORATIONS = cp(0x0434, 0x0435, 0x043a, 0x043e, 0x0440, 0x0430, 0x0446, 0x0438, 0x0438); // dekoracii
    private static final String RU_FIELDS = cp(0x043f, 0x043e, 0x043b, 0x044f); // polya
    private static final String RU_BUTTONS = cp(0x043a, 0x043d, 0x043e, 0x043f, 0x043a, 0x0438); // knopki
    private static final String RU_TABLES = cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x044b); // tablicy
    private static final String RU_COLUMN = cp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0430); // kolonka
    private static final String RU_COLUMNS = cp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0438); // kolonki
    // The Russian platform NAMES of the value types this writer classifies are not repeated here: the
    // classification is asked of MetadataTypeBuilder, whose bilingual kind maps are the same ones the
    // type builder resolves a spec with (issue #295 review).
    // Unlike the kind tokens above (matched through the lowercasing kindForToken), this one is an
    // event LEAF: it is both matched case-insensitively and EMITTED as a scoping address segment,
    // so it is held in the capitalized spelling EDT renders.
    private static final String RU_ACTION = cp(0x0414, 0x0435, 0x0439, 0x0441, 0x0442, 0x0432, 0x0438, 0x0435); // Dejstvie
    // Auto-child name suffixes, localized by the configuration SCRIPT VARIANT the way the designer's
    // FormObjectDefaultNameProvider localizes them (RasshirennayaPodskazka / KontekstnoeMenyu).
    private static final String RU_SUFFIX_EXTENDED_TOOLTIP = cp(0x0420, 0x0430, 0x0441, 0x0448,
        0x0438, 0x0440, 0x0435, 0x043d, 0x043d, 0x0430, 0x044f, 0x041f, 0x043e, 0x0434, 0x0441,
        0x043a, 0x0430, 0x0437, 0x043a, 0x0430);
    private static final String RU_SUFFIX_CONTEXT_MENU = cp(0x041a, 0x043e, 0x043d, 0x0442, 0x0435,
        0x043a, 0x0441, 0x0442, 0x043d, 0x043e, 0x0435, 0x041c, 0x0435, 0x043d, 0x044e);
    private static final String SUFFIX_EXTENDED_TOOLTIP = "ExtendedTooltip"; //$NON-NLS-1$
    private static final String SUFFIX_CONTEXT_MENU = "ContextMenu"; //$NON-NLS-1$
    /** ru "КоманднаяПанель" - the script-variant suffix for a table's own command bar name. */
    private static final String RU_SUFFIX_COMMAND_BAR = cp(0x041a, 0x043e, 0x043c, 0x0430, 0x043d,
        0x0434, 0x043d, 0x0430, 0x044f, 0x041f, 0x0430, 0x043d, 0x0435, 0x043b, 0x044c);
    private static final String SUFFIX_COMMAND_BAR = "CommandBar"; //$NON-NLS-1$
    // The three table additions: like the command bar and LineNumber, their auto-name suffix is
    // localized per script variant by the designer (verified against EDT's ru report_variant.form
    // template: СтрокаПоиска / СостояниеПросмотра / УправлениеПоиском).
    private static final String SUFFIX_SEARCH_STRING = "SearchString"; //$NON-NLS-1$
    private static final String SUFFIX_VIEW_STATUS = "ViewStatus"; //$NON-NLS-1$
    private static final String SUFFIX_SEARCH_CONTROL = "SearchControl"; //$NON-NLS-1$
    /** ru "СтрокаПоиска" - the script-variant suffix for a table's search-string addition name. */
    private static final String RU_SUFFIX_SEARCH_STRING = cp(0x0421, 0x0442, 0x0440, 0x043e, 0x043a,
        0x0430, 0x041f, 0x043e, 0x0438, 0x0441, 0x043a, 0x0430);
    /** ru "СостояниеПросмотра" - the script-variant suffix for a table's view-status addition name. */
    private static final String RU_SUFFIX_VIEW_STATUS = cp(0x0421, 0x043e, 0x0441, 0x0442, 0x043e,
        0x044f, 0x043d, 0x0438, 0x0435, 0x041f, 0x0440, 0x043e, 0x0441, 0x043c, 0x043e, 0x0442, 0x0440,
        0x0430);
    /** ru "УправлениеПоиском" - the script-variant suffix for a table's search-control addition name. */
    private static final String RU_SUFFIX_SEARCH_CONTROL = cp(0x0423, 0x043f, 0x0440, 0x0430, 0x0432,
        0x043b, 0x0435, 0x043d, 0x0438, 0x0435, 0x041f, 0x043e, 0x0438, 0x0441, 0x043a, 0x043e, 0x043c);
    /** The standard tabular-section row-number attribute name, English / Russian script variant. */
    private static final String EN_LINE_NUMBER = "LineNumber"; //$NON-NLS-1$
    private static final String RU_LINE_NUMBER = cp(0x041d, 0x043e, 0x043c, 0x0435, 0x0440, 0x0421,
        0x0442, 0x0440, 0x043e, 0x043a, 0x0438); // NomerStroki
    /** ru "Объект" - the main object-form attribute Name in a Russian script variant (== "Object"). */
    private static final String RU_MAIN_ATTRIBUTE_NAME = cp(0x041e, 0x0431, 0x044a, 0x0435, 0x043a,
        0x0442); // Obyekt
    // The standard-attribute programmatic names the EDT "New form" wizard binds by default. They are
    // bilingual: in a Russian script variant the standard attributes carry the Russian programmatic
    // name (a dotted dataPath segment IS the programmatic name), so the generated dataPath matches the
    // owner's actual sub-attribute (e.g. "Объект.Номер" vs "Object.Number"). Issue #208.
    private static final String EN_DOCUMENT_NUMBER = "Number"; //$NON-NLS-1$
    private static final String RU_DOCUMENT_NUMBER = cp(0x041d, 0x043e, 0x043c, 0x0435, 0x0440); // Nomer
    private static final String EN_DOCUMENT_DATE = "Date"; //$NON-NLS-1$
    private static final String RU_DOCUMENT_DATE = cp(0x0414, 0x0430, 0x0442, 0x0430); // Data
    private static final String EN_CATALOG_CODE = "Code"; //$NON-NLS-1$
    private static final String RU_CATALOG_CODE = cp(0x041a, 0x043e, 0x0434); // Kod
    private static final String EN_CATALOG_DESCRIPTION = "Description"; //$NON-NLS-1$
    private static final String RU_CATALOG_DESCRIPTION =
        cp(0x041d, 0x0430, 0x0438, 0x043c, 0x0435, 0x043d, 0x043e, 0x0432, 0x0430, 0x043d, 0x0438, 0x0435); // Naimenovanie

    /**
     * Whether a kind token addresses an attribute COLUMN (English or Russian, case-insensitive) - the
     * leaf of a {@code ...Attribute.Table.Column.Name} FQN (issue #295).
     *
     * @param token the raw kind token from the FQN
     * @return {@code true} for Column / Columns / kolonka / kolonki
     */
    public static boolean isColumnToken(String token)
    {
        // Answered by the SAME token table every other kind is resolved through, not by a private
        // list of literals - the anti-drift seam #342 introduced for exactly this class of predicate
        // (a spelling the catalogue gained and a predicate did not became an address the tool
        // documents and then refuses).
        return kindForToken(token) == Kind.COLUMN;
    }

    /**
     * The addressing error for a Column FQN that names no owning attribute, or {@code null} when the
     * ref is well-formed. A bare {@code ...Form.F.Column.Name} resolves to nothing, and the generic
     * "member not found" wording would not tell the caller what the right shape is (issue #295).
     *
     * @param ref the parsed form-member ref
     * @return the actionable addressing error, or {@code null} when the ref is fine
     */
    public static String columnAddressingError(FormMemberRef ref)
    {
        if (ref == null || ref.isAttributeColumn())
        {
            return null;
        }
        if (kindForToken(ref.itemKindToken) == Kind.COLUMN)
        {
            // An ITEM-LEVEL handler whose owning item is addressed as a Column
            // ('...Form.F.Column.Price.Handler.OnChange'). The leaf kind is Handler, so the check
            // below would pass, and resolveHandlerContainer treats every non-Command item token as a
            // visual-item lookup BY NAME - the handler would be created, rebound or deleted on a
            // same-named visual item. Attribute columns are not form items and carry no events at
            // all, so this address is refused outright (issue #295 review).
            return "An attribute column has no event handlers: a column is form DATA, not a visual " //$NON-NLS-1$
                + "item. '" + ref.itemName + "' here would be looked up among the form's items, " //$NON-NLS-1$ //$NON-NLS-2$
                + "which is not what a column address means. Bind the handler to the ITEM that " //$NON-NLS-1$
                + "displays the column (a Field or a Table), e.g. " //$NON-NLS-1$
                + "'...Form.FormName.Field.<ItemName>.Handler." + ref.name + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (kindForToken(ref.kindToken) != Kind.COLUMN)
        {
            return null;
        }
        return "A column belongs to a collection form attribute, so it is addressed on its owner: " //$NON-NLS-1$
            + "'...Form.FormName.Attribute.<AttributeName>.Column." + ref.name + "'. A bare 'Column." //$NON-NLS-1$ //$NON-NLS-2$
            + ref.name + "' names no attribute."; //$NON-NLS-1$
    }

    /**
     * The names of {@code member}'s attribute COLUMNS, or an empty list when it is not a form
     * attribute or owns none. Used to refuse a retype that would strand them (issue #295).
     *
     * @param member the form member to inspect
     * @return the column names in model order, never {@code null}
     */
    public static List<String> attributeColumnNames(EObject member)
    {
        List<String> names = new ArrayList<>();
        if (member == null || !(member.eClass().getEStructuralFeature(FEATURE_COLUMNS) instanceof EReference))
        {
            return names;
        }
        for (EObject column : referenceList(member, FEATURE_COLUMNS))
        {
            names.add(stringFeature(column, FEATURE_NAME));
        }
        return names;
    }

    /**
     * The names of the form ITEMS that bind THROUGH {@code attribute} into a sub-name it does not own
     * as a column - the elements a retype to a collection would leave pointing at nothing.
     *
     * <p>The mirror of {@link #attributeColumnNames}: that one answers "what would this retype strand
     * BELOW the attribute", this one "what already points INTO it". Once the attribute holds rows, a
     * dotted path under it addresses a COLUMN - which is why {@code createField} refuses to build one
     * for a name that is not a column; an item that predates the retype must not be left in the exact
     * shape the creator forbids (issue #295 review).</p>
     *
     * <p>Scans the PERSISTED descendants only. What this guard exists to prevent is a dangling
     * binding in the SAVED form, and a path that only a computed containment leads to cannot become
     * one: in this metamodel those containments are {@code transient}, so the element is never
     * written to {@code Form.form} and is recomputed after any edit. Refusing on such a match would
     * be worse than useless - the caller is told to delete or re-point an element that
     * {@code findFormItem} no longer addresses at all, an error they cannot act on. (The exact rule,
     * and why {@code derived} alone would not have justified this, is on
     * {@link PersistedContents#of}.) Issue #350.</p>
     *
     * @param attribute the form attribute about to be retyped
     * @return the offending item names, empty when nothing binds below it
     */
    public static List<String> itemsBoundBelowAttribute(EObject attribute)
    {
        List<String> broken = new ArrayList<>();
        List<String> prefix = ownDataPath(attribute);
        if (prefix.isEmpty())
        {
            return broken;
        }
        // The nearest ancestor that IS the content form - not eContainer() and not the EMF root.
        // eContainer() is the owning ATTRIBUTE for a column, so the scan found nothing and passed
        // every column retype; getRootContainer climbs PAST the content form (a Form is contained by
        // its BasicForm) into the owner, so the scan reached the owner's OTHER forms and a field named
        // 'Rows.Price' on a neighbouring form refused a retype here. Both were this guard, in
        // opposite directions (issue #295 review).
        EObject formModel = contentFormOf(attribute);
        if (formModel == null)
        {
            return broken;
        }
        List<String> columns = attributeColumnNames(attribute);
        // PersistedContents.descendants, not eAllContents and not a hand-rolled recursion: it keeps
        // everything the old walk gave here - EVERY descendant regardless of EClass (a dataPath can
        // sit on an unnamed property holder, so a form-item filter would lose real matches),
        // depth-first in metamodel order, no depth budget that could silently stop before the item
        // that would have blocked the retype, and no StackOverflowError on a pathological tree - and
        // drops only the computed branches, which cannot hold an authored binding.
        for (EObject item : PersistedContents.descendants(formModel))
        {
            String[] segments = dataPathSegments(item);
            if (segments.length > prefix.size() && startsWithIgnoreCase(segments, prefix)
                && !containsIgnoreCase(columns, segments[prefix.size()]))
            {
                broken.add(stringFeature(item, FEATURE_NAME));
            }
        }
        return broken;
    }

    /**
     * The names of the form items bound to {@code attribute} ITSELF (a one-segment data path) that
     * need it to hold ROWS - today the tables. Retyping the attribute to a scalar leaves such a table
     * bound to something that no longer has rows, which is exactly the shape
     * {@link #createTable} refuses to build: without this the tool was stricter about CREATING a form
     * than about editing one into the same state (issue #295 review).
     *
     * <p>Scans the PERSISTED descendants only, for the reason spelled out on
     * {@link #itemsBoundBelowAttribute}: a computed table is not an authored binding, so skipping it
     * cannot leave a stranded one in the saved form (issue #350).</p>
     *
     * @param attribute the form attribute about to be retyped
     * @return the offending item names, empty when nothing needs its rows
     */
    public static List<String> rowConsumersBoundToAttribute(EObject attribute)
    {
        List<String> consumers = new ArrayList<>();
        // The member's OWN address, not its bare name: 'Rows' for a top-level attribute, but
        // 'Rows.Price' for a column. Matching the leaf name against a one-segment path made a COLUMN
        // named Price answer for a table bound to a same-named top-level attribute - a false refusal
        // of a legitimate retype (issue #295 review). The same address builder the below-scan uses.
        List<String> ownPath = ownDataPath(attribute);
        EObject formModel = attribute == null ? null : contentFormOf(attribute);
        if (ownPath.isEmpty() || formModel == null)
        {
            return consumers;
        }
        // The EClass test below picks the MATCHES; the walk itself must still descend through
        // everything (a table lives inside groups), so it filters by persistence, never by type.
        for (EObject item : PersistedContents.descendants(formModel))
        {
            String[] segments = dataPathSegments(item);
            // EQUAL to the address, not merely starting with it: a table bound BELOW the member does
            // not consume the member's own rows.
            if (segments.length == ownPath.size() && startsWithIgnoreCase(segments, ownPath)
                && ECLASS_TABLE.equals(item.eClass().getName()))
            {
                consumers.add(stringFeature(item, FEATURE_NAME));
            }
        }
        return consumers;
    }

    /**
     * The CONTENT form {@code member} lives in: the nearest ancestor that owns both the {@code items}
     * tree and the {@code attributes} list. A group owns {@code items} but no attributes, and the
     * form's own container (its {@code BasicForm}, the owner object, the configuration) owns neither -
     * so this stops at exactly one level, and a scan started here cannot reach a sibling form.
     *
     * @param member a form attribute or one of its columns
     * @return the content form, or {@code null} when the member is detached
     */
    private static EObject contentFormOf(EObject member)
    {
        for (EObject candidate = member.eContainer(); candidate != null;
            candidate = candidate.eContainer())
        {
            if (candidate.eClass().getEStructuralFeature(FEATURE_ITEMS) instanceof EReference
                && candidate.eClass().getEStructuralFeature(FEATURE_ATTRIBUTES) instanceof EReference)
            {
                return candidate;
            }
        }
        return null;
    }

    /**
     * The data-path PREFIX that addresses {@code member} itself: {@code [Rows]} for a form attribute,
     * {@code [Rows, Price]} for one of its columns. An item is bound "below" the member when its path
     * starts with this prefix and carries at least one more segment - matching on the leaf name alone
     * would never fire for a column, whose name sits at the second segment.
     *
     * @param member a form attribute or one of its columns
     * @return the prefix segments, empty when the member is unnamed
     */
    private static List<String> ownDataPath(EObject member)
    {
        List<String> path = new ArrayList<>();
        String name = member == null ? null : stringFeature(member, FEATURE_NAME);
        if (name == null || name.isEmpty())
        {
            return path;
        }
        EObject owner = member.eContainer();
        String ownerName = owner == null ? null : stringFeature(owner, FEATURE_NAME);
        // A column's owner is the attribute that holds it in `columns`; a form root has no name.
        if (ownerName != null && !ownerName.isEmpty()
            && owner.eClass().getEStructuralFeature(FEATURE_COLUMNS) instanceof EReference)
        {
            path.add(ownerName);
        }
        path.add(name);
        return path;
    }

    /** Whether {@code segments} starts with {@code prefix}, compared the way {@code findByName} resolves. */
    private static boolean startsWithIgnoreCase(String[] segments, List<String> prefix)
    {
        for (int i = 0; i < prefix.size(); i++)
        {
            if (!prefix.get(i).equalsIgnoreCase(segments[i]))
            {
                return false;
            }
        }
        return true;
    }

    /** Whether {@code names} holds {@code candidate}, compared the way {@code findByName} resolves. */
    private static boolean containsIgnoreCase(List<String> names, String candidate)
    {
        for (String name : names)
        {
            if (name != null && name.equalsIgnoreCase(candidate))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The dot-split segments of an item's bound {@code dataPath}, or an empty array when unbound.
     * Reads the path through {@link #segmentsOf} so the two callers that ask this question of an
     * ITEM and the ones that ask it of a {@code DataPath} cannot drift apart on what a segment is.
     */
    private static String[] dataPathSegments(EObject item)
    {
        List<String> segments = segmentsOf(singleReference(item, "dataPath")); //$NON-NLS-1$
        return segments.toArray(new String[0]);
    }

    /** Whether a kind token addresses an event Handler (English or Russian, case-insensitive). */
    public static boolean isHandlerToken(String token)
    {
        return isNestedKind(token, "Handler"); //$NON-NLS-1$
    }

    /**
     * The FQN kind tokens accepted for each {@link Kind}: the English spelling(s) and the Russian
     * one, all lowercase (the form {@link #kindForToken} normalizes its input to). THE single source
     * of both the lookup and {@link #tokensForKind}, so what is accepted and what is exported cannot
     * drift apart.
     */
    private static final Map<Kind, List<String>> KIND_TOKENS;

    /** Reverse index of {@link #KIND_TOKENS}: lowercase token -&gt; the kind it addresses. */
    private static final Map<String, Kind> KIND_BY_TOKEN;

    static
    {
        Map<Kind, List<String>> tokens = new EnumMap<>(Kind.class);
        // Singular AND plural, in BOTH languages. The bilingual alias catalogue this addressing is
        // advertised through (MetadataTypeUtils' nested kinds) accepts all four spellings of every
        // form kind, so accepting fewer here made the tool reject an address it documents:
        // '...Form.ItemForm.Fields.Price' resolved the element by name and was then rejected on its
        // KIND, sending a real field to objectsNotFound. MetadataTypeUtilsTest pins the two
        // catalogues against each other in BOTH directions so they cannot drift again.
        tokens.put(Kind.ATTRIBUTE, tokenList("attribute", FEATURE_ATTRIBUTES, //$NON-NLS-1$
            RU_ATTRIBUTE, RU_ATTRIBUTES));
        tokens.put(Kind.COMMAND, tokenList("command", "commands", RU_COMMAND, RU_COMMANDS)); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.put(Kind.GROUP, tokenList(FEATURE_GROUP, "groups", RU_GROUP, RU_GROUPS)); //$NON-NLS-1$
        tokens.put(Kind.DECORATION, tokenList("decoration", "decorations", //$NON-NLS-1$ //$NON-NLS-2$
            RU_DECORATION, RU_DECORATIONS));
        tokens.put(Kind.FIELD, tokenList("field", "fields", RU_FIELD, RU_FIELDS)); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.put(Kind.BUTTON, tokenList("button", "buttons", RU_BUTTON, RU_BUTTONS)); //$NON-NLS-1$ //$NON-NLS-2$
        tokens.put(Kind.TABLE, tokenList("table", "tables", RU_TABLE, RU_TABLES)); //$NON-NLS-1$ //$NON-NLS-2$
        // A COLUMN is a DATA kind, not a visual one - it is the leaf of '...Attribute.T.Column.C'
        // (issue #295) - but it is addressed by the same token grammar, so it belongs in the same
        // table rather than in a predicate of its own (issue #295 review / #342 merge).
        tokens.put(Kind.COLUMN, tokenList("column", FEATURE_COLUMNS, RU_COLUMN, RU_COLUMNS)); //$NON-NLS-1$
        // A PARAMETER is the form's other NON-item data member, alongside attributes and
        // commands: it lives in the form's own parameters containment, never in the items tree
        // (issue #396).
        tokens.put(Kind.PARAMETER, tokenList("parameter", FEATURE_PARAMETERS, //$NON-NLS-1$
            RU_PARAMETER, RU_PARAMETERS));
        Map<String, Kind> byToken = new HashMap<>();
        for (Map.Entry<Kind, List<String>> entry : tokens.entrySet())
        {
            for (String token : entry.getValue())
            {
                byToken.put(token, entry.getKey());
            }
        }
        KIND_TOKENS = Collections.unmodifiableMap(tokens);
        KIND_BY_TOKEN = Collections.unmodifiableMap(byToken);
    }

    /** One kind's accepted tokens, lowercased and made immutable. */
    private static List<String> tokenList(String... tokens)
    {
        List<String> lower = new ArrayList<>(tokens.length);
        for (String token : tokens)
        {
            lower.add(token.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableList(lower);
    }

    /**
     * Resolves a form-member FQN kind token (English or Russian, case-insensitive) to a {@link Kind},
     * or {@code null} if it is not a supported form-element kind.
     */
    public static Kind kindForToken(String token)
    {
        // Locale.ROOT, not the default locale: under a Turkish/Azeri locale the default lowercasing
        // turns the 'I' of 'FIELD' into a DOTLESS lowercase i, which matches no catalogue key.
        // That used to be harmless (an unknown token still fell through to the by-name item
        // search); since the kind became decisive it would REJECT a valid address (issue #343).
        return token == null ? null : KIND_BY_TOKEN.get(token.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * The FQN kind tokens this writer accepts for {@code kind} - every spelling
     * {@link #kindForToken} resolves to it, English and Russian, lowercase.
     *
     * <p>Exported so a consistency test can walk {@link Kind#values()} and assert the bilingual
     * coverage of EVERY kind against {@code MetadataTypeUtils}' nested-kind alias catalogue (the one
     * the marker-location filter translates a form address with). A hand-written list of kinds
     * cannot notice a kind added later; walking the enum can.</p>
     *
     * @param kind the kind, may be {@code null}
     * @return the accepted tokens (never {@code null}; empty for an unknown kind)
     */
    public static List<String> tokensForKind(Kind kind)
    {
        List<String> tokens = kind == null ? null : KIND_TOKENS.get(kind);
        return tokens == null ? Collections.<String> emptyList() : tokens;
    }

    /** Builds a string from BMP code points (keeps this source pure ASCII). Delegates to the shared
     * {@link MetadataLanguageUtils#cp}. */
    private static String cp(int... codePoints)
    {
        return MetadataLanguageUtils.cp(codePoints);
    }

    /**
     * Reads the editable form content model from a {@code BasicForm} mdo via {@code getForm()}
     * (reflective). Returns {@code null} if the form has no managed-form content (empty / legacy /
     * not yet built), recognized by the presence of the {@code items} feature.
     *
     * @param txMdForm the transaction-bound {@code BasicForm} EObject
     * @return the editable form content EObject, or {@code null}
     */
    public static EObject getEditableForm(EObject txMdForm)
    {
        try
        {
            Method getForm = txMdForm.getClass().getMethod("getForm"); //$NON-NLS-1$
            Object form = getForm.invoke(txMdForm);
            if (form instanceof EObject
                && ((EObject)form).eClass().getEStructuralFeature(FEATURE_ITEMS) != null)
            {
                return (EObject)form;
            }
        }
        catch (ReflectiveOperationException e)
        {
            // No getForm() / inaccessible - treated as "no editable model".
        }
        return null;
    }

    // ---- shared form write-transaction scaffold ---------------------------------------------------
    //
    // Every form-editing tool repeats the same ~40-line pipeline: resolve the MD-form from a form
    // path, null-check the BM services, capture the bmId, re-fetch the MD-form inside a BM
    // transaction, hop to the editable content form, run the work, then force-export the content
    // form's own FQN (it serializes to Form.form). The scaffold below owns that pipeline ONCE; // NOSONAR explanatory comment, not commented-out code
    // tools supply only the per-call work and their user-visible "form not found" message. Every
    // scaffold-level failure that carries an actionable message is thrown as a
    // FormValidationException with the READY error JSON, so callers surface it verbatim
    // (FormValidationException.jsonOf) from one catch block.

    /** Work executed on the re-fetched editable content form inside a BM WRITE transaction. */
    @FunctionalInterface
    public interface FormWork
    {
        /**
         * @param formModel the transaction-bound editable content form
         * @param tx the active BM write transaction
         */
        void run(EObject formModel, IBmTransaction tx);
    }

    /** Read work executed on the re-fetched editable content form inside a BM READ transaction. */
    @FunctionalInterface
    public interface FormRead<T>
    {
        /**
         * @param formModel the transaction-bound editable content form
         * @param tx the active BM read transaction
         * @return the read result; only native form rename carries its rebindable target outside BM
         */
        T run(EObject formModel, IBmTransaction tx);
    }

    /** Work executed on the re-fetched MD-form ({@code BasicForm}) inside a BM WRITE transaction. */
    @FunctionalInterface
    public interface MdFormWork
    {
        /**
         * @param txMdForm the transaction-bound {@code BasicForm} mdo
         * @param tx the active BM write transaction
         */
        void run(EObject txMdForm, IBmTransaction tx);
    }

    /**
     * A resolved form-edit context: project/model services and the form's stable id. Headless
     * reads and writes re-fetch the form; only windowed callers retain the original native form.
     */
    public static final class FormEditContext
    {
        /** The workspace project owning the form. */
        public final IProject project;
        /** The project's BM model. */
        public final IBmModel bmModel;
        /** Original native form for the windowed path; headless callers carry only its id. */
        public final MdObject mdForm;
        /** The MD-form's bmId, used to re-fetch it inside the transaction. */
        final long mdFormBmId;
        /** The resolved form path (for error messages), or {@code null} for a pre-resolved form. */
        final String formPath;

        FormEditContext(IProject project, IBmModel bmModel, MdObject mdForm, long mdFormBmId,
            String formPath)
        {
            this.project = project;
            this.bmModel = bmModel;
            this.mdForm = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS ? null : mdForm;
            this.mdFormBmId = mdFormBmId;
            this.formPath = formPath;
        }

        public <T> T read(java.util.function.Function<MdObject, T> work)
        {
            return BmTransactions.read(bmModel, "Read editable form identity", (tx, monitor) -> {
                var current = tx.getObjectById(mdFormBmId);
                if (!(current instanceof MdObject form))
                    throw new FormValidationException(ToolResult.error("Form no longer exists; resolve it again.").toJson());
                return work.apply(form);
            });
        }
    }

    /**
     * Resolves the form addressed by {@code formPath} (the {@code Type.Object.forms.FormName} /
     * {@code CommonForm.Name} shape) and the BM services needed to edit it. Every failure is thrown
     * as a {@link FormValidationException} carrying the ready error JSON ({@code formNotFoundMessage}
     * for a missing form), so the caller's single catch block surfaces it verbatim.
     *
     * @param project the workspace project
     * @param config the project configuration
     * @param formPath the form path to resolve
     * @param formNotFoundMessage the user-visible message when the form does not resolve
     * @return the resolved context
     */
    public static FormEditContext resolveForEdit(IProject project, Configuration config,
        String formPath, String formNotFoundMessage)
    {
        return resolveForEdit(project, MetadataScope.ofConfiguration(config), formPath,
            formNotFoundMessage);
    }

    /**
     * The {@link #resolveForEdit(IProject, Configuration, String, String)} variant that resolves the
     * form against whichever ROOT the project has - so a form of an external data processor /
     * report is found in its own project rather than looked for in the base configuration
     * (issue #309).
     *
     * @param project the workspace project
     * @param scope the resolution root of {@code project}
     * @param formPath the form path to resolve
     * @param formNotFoundMessage the user-visible message when the form does not resolve
     * @return the resolved context
     */
    public static FormEditContext resolveForEdit(IProject project, MetadataScope scope,
        String formPath, String formNotFoundMessage)
    {
        FormEditContext context = resolveForEditOrNull(project, scope, formPath);
        if (context == null) throw new FormValidationException(ToolResult.error(formNotFoundMessage).toJson());
        return context;
    }

    /** A missing form is distinct from unavailable services; captures its identity in the resolving read. */
    public static FormEditContext resolveForEditOrNull(IProject project, MetadataScope scope, String formPath)
    {
        return ReadToolExecution.readOnHost(project, "Resolve editable form", () -> {
            MetadataScope current = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                ? ProjectContext.of(project.getName()).resolveMetadataRoot().scope() : scope;
            MdObject mdForm = FormStructureReader.resolveMdForm(current, formPath);
            return mdForm == null ? null : editContext(project, mdForm, formPath);
        });
    }

    /**
     * Builds a {@link FormEditContext} for an ALREADY-RESOLVED MD-form (a caller with its own
     * resolution / error wording, e.g. the owned-form delete). Throws {@link FormValidationException}
     * with the ready error JSON when the BM services are unavailable.
     *
     * @param project the workspace project
     * @param mdForm the resolved MD-form
     * @return the context
     */
    public static FormEditContext editContextFor(IProject project, MdObject mdForm)
    {
        return editContext(project, mdForm, null);
    }

    private static FormEditContext editContext(IProject project, MdObject mdForm, String formPath)
    {
        if (!(mdForm instanceof IBmObject))
        {
            throw new FormValidationException(ToolResult.error("Form is not a BM object").toJson()); //$NON-NLS-1$
        }
        IBmModelManager bmModelManager = Activator.getDefault().getBmModelManager();
        if (bmModelManager == null)
        {
            throw new FormValidationException(
                ToolResult.error("IBmModelManager not available").toJson()); //$NON-NLS-1$
        }
        IBmModel bmModel = BmModelResolver.resolve(project, bmModelManager).getModel();
        if (bmModel == null)
        {
            throw new FormValidationException(ToolResult.error("BM model not available for project: " //$NON-NLS-1$
                + project.getName()).toJson());
        }
        return new FormEditContext(project, bmModel, mdForm, ((IBmObject)mdForm).bmGetId(), formPath);
    }

    /**
     * Runs {@code work} against the editable content form inside ONE BM WRITE transaction, then
     * force-exports the content form's OWN top-object FQN (forms serialize to {@code Form.form}).
     * The MD-form is re-fetched by bmId inside the transaction; a missing editable content model is
     * thrown as a {@link FormValidationException} (rolling the transaction back), so an exception
     * from {@code work} (including a {@code FormValidationException} carrying a ready JSON error)
     * leaves no partial mutation.
     *
     * @param ctx the resolved context (see {@link #resolveForEdit})
     * @param taskName a short BM task name for diagnostics
     * @param work the mutation to run on the content form
     * @return whether the export persisted the change to disk
     */
    public static boolean writeEditableForm(FormEditContext ctx, String taskName, FormWork work)
    {
        return writeEditableForm(ctx, taskName, work, false);
    }

    /**
     * {@link #writeEditableForm(FormEditContext, String, FormWork)}, optionally committed through the
     * model's global editing context ({@link BmTransactions#writeInGlobalContext}) so EDT's own save
     * also deletes the files of the top objects the work detached.
     *
     * @param ctx the resolved context (see {@link #resolveForEdit})
     * @param taskName a short BM task name for diagnostics
     * @param work the mutation to run on the content form
     * @param globalContext {@code true} to commit through the global editing context
     * @return whether the export persisted the change to disk
     */
    public static boolean writeEditableForm(FormEditContext ctx, String taskName, FormWork work,
        boolean globalContext)
    {
        BmTransactions.BmOperation<String> operation = (tx, pm) ->
        {
            EObject formModel = editableFormInTx(ctx, tx);
            work.run(formModel, tx);
            normalizeFormIds(formModel);
            // The content Form is a separate top object serialized to Form.form - export ITS fqn.
            return (formModel instanceof IBmObject) ? ((IBmObject)formModel).bmGetFqn() : null;
        };
        String contentFormFqn = globalContext
            ? BmTransactions.writeInGlobalContext(ctx.bmModel, taskName, operation)
            : BmTransactions.write(ctx.bmModel, taskName, operation);
        // The write is committed at this point whether or not an export can be submitted below, and
        // the export IS skipped when the content form has no FQN to name. Stating the project here
        // is what keeps that branch a write with a known scope instead of a call that says nothing
        // (issue #408); where the submission does happen it records the same project again, which
        // is one entry either way.
        WriteScope.recordWrite(ctx.project);
        boolean exported = contentFormFqn != null && !contentFormFqn.isEmpty()
            && BmTransactions.forceExportToDisk(ctx.project, contentFormFqn);
        if (exported)
        {
            // The BM write + export does NOT refresh an already-open form editor (it keeps rendering its
            // own stale, grey/read-only representation until a clean_project). Rebuild it, best-effort.
            FormEditorRefreshUtils.refreshOpenFormEditorAsync(ctx.project, ctx.formPath);
        }
        return exported;
    }

    /**
     * Runs {@code work} against the editable content form inside ONE BM READ transaction (no
     * mutation, nothing exported). Scaffold failures are thrown like {@link #writeEditableForm}.
     *
     * @param ctx the resolved context (see {@link #resolveForEdit})
     * @param taskName a short BM task name for diagnostics
     * @param work the read to run on the content form
     * @param <T> the read result type
     * @return the read result
     */
    public static <T> T readEditableForm(FormEditContext ctx, String taskName, FormRead<T> work)
    {
        return BmTransactions.read(ctx.bmModel, taskName,
            (tx, pm) -> work.run(editableFormInTx(ctx, tx), tx));
    }

    /**
     * Runs {@code work} against the re-fetched MD-form ({@code BasicForm}) itself inside ONE BM
     * WRITE transaction - the variant for work that mutates the MD-form / its owner rather than the
     * content form (e.g. deleting an owned form). No editable-content check is applied and nothing
     * is exported; the caller exports whichever top object(s) it dirtied.
     *
     * @param ctx the resolved context (see {@link #editContextFor})
     * @param taskName a short BM task name for diagnostics
     * @param work the mutation to run on the MD-form
     */
    public static void writeMdForm(FormEditContext ctx, String taskName, MdFormWork work)
    {
        BmTransactions.<Void>write(ctx.bmModel, taskName, (tx, pm) ->
        {
            work.run(mdFormInTx(ctx, tx), tx);
            return null;
        });
        // AFTER the transaction, not before it: a rollback leaves nothing written, and a scope that
        // had already claimed the project would make the barrier wait for an export of a change
        // that never happened. Stated at all because this writer submits no export of its own - the
        // caller exports the owning .mdo - so the choke point never sees this project (#408).
        WriteScope.recordWrite(ctx.project);
    }

    /** Re-fetches the MD-form inside the transaction, failing clearly when it has gone. */
    private static EObject mdFormInTx(FormEditContext ctx, IBmTransaction tx)
    {
        EObject txMdForm = (EObject)tx.getObjectById(ctx.mdFormBmId);
        if (txMdForm == null)
        {
            throw new IllegalStateException("Form object not found in transaction"); //$NON-NLS-1$
        }
        return txMdForm;
    }

    /** Re-fetches the MD-form and hops to its editable content form, failing on either gap. */
    private static EObject editableFormInTx(FormEditContext ctx, IBmTransaction tx)
    {
        EObject formModel = getEditableForm(mdFormInTx(ctx, tx));
        if (formModel == null)
        {
            throw new FormValidationException(noEditableContentError(ctx.formPath));
        }
        return formModel;
    }

    /** The canonical "no editable content model" error JSON (with the form path when known). */
    private static String noEditableContentError(String formPath)
    {
        String suffix = (formPath != null && !formPath.isEmpty()) ? ": " + formPath : ""; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error("the form has no editable content model (it may be empty, an " //$NON-NLS-1$
            + "ordinary/legacy form, or not yet built)" + suffix).toJson(); //$NON-NLS-1$
    }

    /**
     * Creates a form member of {@code kind} named {@code name} on the editable {@code formModel}.
     * For a visual item (group / decoration) the optional {@code parentName} nests it under an
     * existing item (form root when {@code null}); {@code title} (with its language CODE) is applied
     * when given. Visual items receive the designer's defaults including the auto-children
     * (extended tooltip / context menu) whose name suffixes follow the configuration script variant
     * ({@code russianAutoNames}). Runs INSIDE a BM write transaction on the re-fetched content form.
     *
     * @return {@code null} on success, or a human-readable error message (the caller wraps it in
     *     {@code ToolResult.error}); the created element's concrete EClass name is returned via
     *     {@code createdKind} when non-null.
     */
    public static String createMember(EObject formModel, Kind kind, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String bindTarget, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        return createMember(formModel, kind, name, parentName, bindTarget, titleLanguage, title,
            russianAutoNames, createdKind, null, null);
    }

    /**
     * Creates a member with a separate table token for an additional column; bindTarget stays a
     * binding. A created additional column reports the canonical table path of the entry it landed in
     * through {@code createdTablePath[0]} (when the array is non-null), read from that entry itself.
     */
    public static String createMember(EObject formModel, Kind kind, String name, String parentName, // NOSONAR the out-parameters mirror createdKind
        String bindTarget, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind, String tablePathToken, String[] createdTablePath)
    {
        switch (kind)
        {
            case ATTRIBUTE:
                return createAttribute(formModel, name, titleLanguage, title, createdKind);
            case COLUMN:
                // The owner comes from the address; the table token never aliases a binding.
                return tablePathToken == null
                    ? createColumn(formModel, name, parentName, titleLanguage, title, createdKind)
                    : createAdditionalColumn(formModel, name, parentName, tablePathToken,
                        titleLanguage, title, createdKind, createdTablePath);
            case COMMAND:
                return createCommand(formModel, name, titleLanguage, title, createdKind);
            case PARAMETER:
                return createParameter(formModel, name, title, createdKind);
            case FIELD:
                return createField(formModel, name, parentName, bindTarget, titleLanguage, title,
                    russianAutoNames, createdKind);
            case BUTTON:
                return createButton(formModel, name, parentName, bindTarget, titleLanguage, title,
                    russianAutoNames, createdKind);
            case TABLE:
                // Bare table (the bind slot carries its dataPath). The metadata-aware caller adds the
                // tabular-section columns via createTable(..., columnAttributeNames, ...).
                return createTable(formModel, name, parentName, bindTarget, java.util.Collections.emptyList(),
                    titleLanguage, title, russianAutoNames, createdKind);
            case GROUP:
            case DECORATION:
            default:
                // For a GROUP the bind slot carries the optional explicit group type literal.
                return createItem(formModel, kind, name, parentName, bindTarget, titleLanguage,
                    title, russianAutoNames, createdKind);
        }
    }

    // ---- form-OBJECT creation (the BasicForm mdo + its renderable content Form) ------------------

    /**
     * Creates a managed form OBJECT on {@code owner} inside an active BM write transaction: the
     * MD-form ({@link BasicForm}, added to the owner's {@code forms} collection) AND an empty,
     * renderable content {@code Form}, linked both ways, with the content form registered as a BM top
     * object under the canonical external-property FQN. Mirrors the EDT "New form" wizard.
     * <p>
     * The content form is built by the FORM model factory ({@code formFactory}, the same
     * {@code FormObjectFactory} the wizard uses) so it gets the predefined {@code autoCommandBar} the
     * WYSIWYG layout generator requires - without it {@code HippoGenerator.readElement} ->
     * {@code findHGClass(null)} throws and the form never renders. As a guard against the factory not
     * resolving in this environment (or a future change), the render-critical {@code autoCommandBar}
     * and the standard form-level flags are also applied explicitly here.
     * <p>
     * The content form is attached under {@code ITopObjectFqnGenerator.generateExternalPropertyFqn(
     * mdForm, BASIC_FORM__FORM)} - the SAME FQN EDT's own form infrastructure uses - so the BM
     * namespace assigns it a store and later look-ups resolve; any other FQN leaves it store-less and
     * access fails with "No store … assigned to namespace".
     *
     * @param tx the active BM write transaction
     * @param owner the owner metadata object, re-fetched inside {@code tx}
     * @param formName the programmatic Name of the new form (already validated)
     * @param synonymLanguage the resolved synonym language CODE, or {@code null} when no synonym
     * @param synonym the synonym text, or {@code null}
     * @param comment the comment text to set on the MD-form, or {@code null}
     * @param setAsDefault when {@code true}, registers the form as the owner's default object form
     * @param mdFactory the MD model-object factory (creates the BasicForm)
     * @param formFactory the FORM model-object factory (creates the content Form), may be {@code null}
     * @param fqnGenerator the top-object FQN generator (computes the content form's canonical FQN)
     * @param version the platform version (drives the designer's version-dependent form defaults)
     * @param russianAutoNames whether the configuration script variant is Russian (localizes the
     *     fallback predefined command-bar name, like the designer's default-name provider)
     * @param generateContent when {@code true}, seeds the content form with the main {@code Object}
     *     attribute (type {@code <Type>Object.<Name>} from the owner's produced types, main + savedData)
     *     like the designer's "New form" wizard; otherwise the content form is left empty (today's
     *     behaviour)
     * @param ownerEnglishType the owner's English-singular TYPE token (e.g. {@code Catalog} /
     *     {@code Document}) - the object-form-type GATE for the seed; the value type itself is taken from
     *     {@code owner}'s produced types, not from this token
     * @param objectFields when {@code generateContent} is on, the owner attribute names to render as
     *     bound input fields (dataPath {@code Object.<name>}): {@code null} -> the kind defaults
     *     (Document -> Number/Date, Catalog -> Code/Description, other -> none); a non-empty list ->
     *     exactly those names; an empty list -> none (only the main {@code Object} attribute). Ignored
     *     when {@code generateContent} is off.
     * @return the content form's own top-object FQN (serialized to {@code Form.form}), for force-export
     */
    public static String createForm(IBmTransaction tx, MdObject owner, String formName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String synonymLanguage, String synonym, String comment, boolean setAsDefault,
        IModelObjectFactory mdFactory, IModelObjectFactory formFactory,
        ITopObjectFqnGenerator fqnGenerator, Version version, boolean russianAutoNames,
        boolean generateContent, String ownerEnglishType, List<String> objectFields)
    {
        return createForm(tx, owner, formName, synonymLanguage, synonym, comment, setAsDefault,
            mdFactory, formFactory, fqnGenerator, version, russianAutoNames, generateContent,
            ownerEnglishType, objectFields, FormType.OBJECT, null);
    }

    /** Creates content through the wizard generator while retaining the shared BM attachment/export path. */
    public static String createForm(IBmTransaction tx, MdObject owner, String formName,
        String synonymLanguage, String synonym, String comment, boolean setAsDefault,
        IModelObjectFactory mdFactory, IModelObjectFactory formFactory, ITopObjectFqnGenerator fqnGenerator,
        Version version, boolean russianAutoNames, boolean generateContent, String ownerEnglishType,
        List<String> objectFields, FormType formType,
        BiFunction<MdObject, BasicForm, EObject> generator)
    {
        EStructuralFeature formsFeature = owner.eClass().getEStructuralFeature(KEY_FORMS);
        if (formsFeature == null || !(formsFeature.getEType() instanceof EClass))
        {
            throw new IllegalArgumentException("Object type '" + owner.eClass().getName() //$NON-NLS-1$
                + "' does not support forms."); //$NON-NLS-1$
        }
        if (findOwnedFormByName(owner, formsFeature, formName) != null)
        {
            throw new IllegalStateException("Form already exists: " + formName); //$NON-NLS-1$
        }
        EClass mdFormEClass = (EClass)formsFeature.getEType();

        // (1) The MD-form via the standard MD factory (wizard-equivalent).
        BasicForm mdForm = (BasicForm)mdFactory.create(mdFormEClass, version);
        if (mdForm == null)
        {
            throw new IllegalStateException("Factory returned null for form type: " + mdFormEClass.getName()); //$NON-NLS-1$
        }
        mdForm.setName(formName);
        mdForm.setUuid(UUID.randomUUID());
        if (synonym != null && !synonym.isEmpty() && synonymLanguage != null)
        {
            mdForm.getSynonym().put(synonymLanguage, synonym);
        }
        if (comment != null && !comment.isEmpty())
        {
            mdForm.setComment(comment);
        }

        // Resolve the bound object fields to render: an OMITTED (null) list falls back to the per-kind
        // designer defaults (Document -> Number/Date, Catalog -> Code/Description; other object kinds ->
        // none), an EXPLICIT list (incl. an empty one) is taken verbatim. Resolved here where the owner
        // TYPE token is known. Issue #208.
        List<String> resolvedFields = resolveObjectFields(ownerEnglishType, objectFields, russianAutoNames);

        // Validate an EXPLICIT objectFields list against the owner's bindable sub-attributes (its custom
        // attributes + standard attributes), but only when the seed actually applies (generateContent on
        // an object-form owner): an unknown name is a user error and must be ACTIONABLE rather than
        // silently turned into a field bound to Object.<bogus> with no resolvable target. An OMITTED
        // (null) list is the per-kind designer defaults (always valid standard attributes), so it is not
        // re-validated. Throwing a FormValidationException here (before any eSet on the BM-attached
        // owner / content form) rolls the transaction back with no partial mutation; the caller surfaces
        // the ready JSON verbatim. Issue #208 (round 2 review). Unattended-safe: when the owner's
        // bindable set cannot be determined (empty - e.g. an owner whose attributes have not resolved in
        // this transaction), the rejection is skipped rather than blocking, mirroring the rest of the
        // seed's best-effort, abstract-/null-guarded stance.
        if (objectFields != null && generateContent
            && MetadataTypeBuilder.hasObjectFormMainAttribute(ownerEnglishType))
        {
            String fieldsError = validateObjectFields(owner, resolvedFields);
            if (fieldsError != null)
            {
                throw new FormValidationException(ToolResult.error(fieldsError).toJson());
            }
        }

        // (2) The content form, built by the FORM factory so it gets EDT's default structure
        // (autoCommandBar, command interface, form flags). Falls back to a manual minimal-but-
        // renderable build if the factory is unavailable. When generateContent, the form is seeded with
        // the main Object attribute (type <ownerEnglishType>Object.<ownerName>) like the designer, plus
        // a bound input field per resolved object field (dataPath Object.<name>).
        addToList(owner, KEY_FORMS, mdForm);
        EObject content = generator == null
            ? createContentForm(formFactory, owner, version, russianAutoNames,
                generateContent, ownerEnglishType, resolvedFields)
            : generator.apply(owner, mdForm);

        // (3) Link MD-form <-> content form (both directions, by feature - no typed form API).
        mdForm.eSet(MdClassPackage.Literals.BASIC_FORM__FORM, content);
        setSingleReference(content, FEATURE_MD_FORM, mdForm);

        // (5) Register the content form as a BM top object under the canonical external-property FQN.
        String contentFqn = fqnGenerator.generateExternalPropertyFqn(mdForm,
            MdClassPackage.Literals.BASIC_FORM__FORM);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            throw new IllegalStateException("Could not generate the content-form FQN for: " + formName); //$NON-NLS-1$
        }
        tx.attachTopObject((IBmObject)content, contentFqn);

        // (6) Fill default references / usePurposes as the wizard does.
        mdFactory.fillDefaultReferences(mdForm);

        // (6a) Re-assert the autoCommandBar's id=-1 sentinel as the LAST writer. createContentForm
        // already set it, but the BM integration above (attachTopObject + fillDefaultReferences)
        // resets the bar's id back to the model default (0). A 0-id predefined command bar serializes
        // WITHOUT an <id> element and EDT flags the form with form-invalid-item-id; re-applying it here
        // makes the bar match a designer-built form (<id>-1</id>). See issue #189.
        enforceAutoCommandBarIdSentinel(content);

        // (7) Optionally set as the owner's default object form.
        if (setAsDefault)
        {
            if (formType == FormType.OBJECT)
            {
                setDefaultObjectForm(owner, mdForm);
            }
            else
            {
                FormGenerationSupport.setDefault(owner, mdForm, formType);
            }
        }
        return contentFqn;
    }

    /**
     * Creates and attaches the content {@code Form} of a TOP-LEVEL form object (a {@code CommonForm}),
     * the standalone counterpart of what {@link #createForm} does for a form owned by an object.
     *
     * <p>A {@code CommonForm} is a {@link BasicForm}: it carries the same {@code form} reference to a
     * content {@code Form}, which is what serializes to {@code Form.form} and what every form MEMBER
     * attaches to. Created without it, the form exists only as a descriptor: its content object is
     * never a BM top object, so the first {@code create_metadata} of an attribute/field/command fails
     * with "bmGetFqn may be called on attached BM objects only", and the editor renders it empty.
     *
     * <p>Call INSIDE the create transaction, AFTER the form itself has been attached and added to the
     * configuration collection: the canonical external-property FQN is derived from the form's parent
     * chain. The caller then runs its usual {@code fillDefaultReferences} and finally
     * {@link #enforceContentFormCommandBarId} — the same order {@link #createForm} uses, because the
     * BM integration resets the predefined command bar's id sentinel (issue #189).
     *
     * @param tx the open write transaction
     * @param commonForm the freshly created top-level form object
     * @param formFactory the FORM model-object factory (may be {@code null} — a minimal renderable
     *            form is then built by hand)
     * @param fqnGenerator the top-object FQN generator
     * @param version the platform version
     * @param russianAutoNames whether the configuration script variant is Russian
     * @return the content form's own FQN, to be force-exported with the owner
     */
    public static String createCommonFormContent(IBmTransaction tx, BasicForm commonForm,
        IModelObjectFactory formFactory, ITopObjectFqnGenerator fqnGenerator, Version version,
        boolean russianAutoNames)
    {
        EObject content = createContentForm(formFactory, commonForm, version, russianAutoNames);
        commonForm.eSet(MdClassPackage.Literals.BASIC_FORM__FORM, content);
        setSingleReference(content, FEATURE_MD_FORM, commonForm);
        String contentFqn = fqnGenerator.generateExternalPropertyFqn(commonForm,
            MdClassPackage.Literals.BASIC_FORM__FORM);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            // Undo the reference to the content that will never be attached. The caller rolls the
            // transaction back on this exception, but a BM-attached owner pointing at an unattached
            // object fails the commit with "Failed to persist reference value" - the same trap
            // XdtoWriter hit for the XDTO package content.
            commonForm.eUnset(MdClassPackage.Literals.BASIC_FORM__FORM);
            throw new IllegalStateException("Could not generate the content-form FQN for: " //$NON-NLS-1$
                + commonForm.getName());
        }
        tx.attachTopObject((IBmObject)content, contentFqn);
        return contentFqn;
    }

    /**
     * Re-asserts the predefined command bar's {@code id = -1} sentinel on a top-level form's content,
     * after the caller's {@code fillDefaultReferences} has reset it. A no-op when the form has no
     * content or no command bar. See {@link #enforceAutoCommandBarIdSentinel} (issue #189).
     *
     * @param commonForm the top-level form object
     */
    public static void enforceContentFormCommandBarId(BasicForm commonForm)
    {
        Object content = commonForm.eGet(MdClassPackage.Literals.BASIC_FORM__FORM);
        if (content instanceof EObject)
        {
            enforceAutoCommandBarIdSentinel((EObject)content);
        }
    }

    /**
     * Builds the content {@code Form} with EDT's default structure. Prefers the FORM model factory
     * ({@code FormObjectFactory}) - {@code create(Form, owner, version)} produces exactly what the
     * "New form" wizard builds (predefined {@code autoCommandBar}, command interface, form flags).
     * Falls back to a bare EFactory create when the factory is absent. In both cases the
     * render-critical {@code autoCommandBar} and the standard form-level defaults are applied
     * explicitly afterwards (filling only what the factory left unset), so the form renders whether
     * or not the factory ran.
     * <p>
     * Fully reflective: the {@code Form} EClass is reached through {@link #contentFormEClass()} (the
     * EMF package registry, by nsURI), so no compile-time dependency on
     * {@code com._1c.g5.v8.dt.form.model} is needed. Package-visible for the headless unit test.
     * <p>
     * This overload leaves the form EMPTY (no attributes) - the default {@code create_metadata}
     * behaviour; use {@link #createContentForm(IModelObjectFactory, MdObject, Version, boolean, boolean,
     * String, List)} with {@code generateContent} to also seed the main {@code Object} attribute.
     */
    static EObject createContentForm(IModelObjectFactory formFactory, MdObject owner, Version version,
        boolean russianAutoNames)
    {
        return createContentForm(formFactory, owner, version, russianAutoNames, false, null, null);
    }

    /**
     * The {@code generateContent}-aware build WITHOUT explicit object fields - the seeded form carries
     * only its main {@code Object} attribute (no bound fields). Equivalent to passing {@code null}
     * object fields, which resolves to NO fields here (the per-kind defaults apply only via
     * {@link #createForm}). Kept for the headless unit tests that exercised the pre-#208-round-2 shape.
     */
    static EObject createContentForm(IModelObjectFactory formFactory, MdObject owner, Version version,
        boolean russianAutoNames, boolean generateContent, String ownerEnglishType)
    {
        return createContentForm(formFactory, owner, version, russianAutoNames, generateContent,
            ownerEnglishType, Collections.emptyList());
    }

    /**
     * Builds the content {@code Form} (see {@link #createContentForm(IModelObjectFactory, MdObject,
     * Version, boolean)}) and, when {@code generateContent}, additionally seeds the form's main
     * {@code Object} attribute the way the EDT "New form" wizard does for an object form:
     * <ul>
     * <li>name {@code Object} / {@code Объект} (per {@code russianAutoNames}),</li>
     * <li>value type {@code <Type>Object.<Name>} (e.g. {@code DocumentObject.Invoice}), taken from the
     * {@code owner}'s OWN produced object type ({@code MdClassUtil.getProducedTypes} ->
     * {@code BasicDbObjectTypes.getObjectType}) - left unset when the {@code owner} is {@code null}
     * (headless) or has no produced object type yet (the attribute is still seeded), so this stays
     * unattended-safe,</li>
     * <li>{@code main = true} (it is the form's main data source) and {@code savedData = true}.</li>
     * </ul>
     * The seeding mirrors the proven {@code configureDynamicListQuery} / {@code createAttribute} pattern
     * (reflective {@code valueType} set + the form-attribute id space) and re-runs
     * {@link #normalizeFormAttributeIds} afterwards. Like the empty build it keeps
     * {@link #enforceAutoCommandBarIdSentinel} idempotent; the caller {@link #createForm} re-asserts it
     * LAST after the BM integration (issue #189). Package-visible for the headless unit test.
     *
     * <p>
     * When {@code generateContent} is on, after the main {@code Object} attribute the form is also seeded
     * with one bound {@code InputField} per name in {@code objectFields} (dataPath {@code Object.<name>},
     * via the same {@link #createField} the manual create uses, so each field carries the identical
     * designer defaults + auto-children). The fields land under the form ROOT, after the main attribute.
     *
     * @param generateContent when {@code true}, seeds the main {@code Object} attribute; otherwise the
     *     form is left empty (today's behaviour - byte-stable)
     * @param ownerEnglishType the owner's English-singular TYPE token - the object-form-type GATE (only a
     *     {@code Catalog} / {@code Document} / ... is seeded); may be {@code null}/blank (then no seed).
     *     The value type itself is taken from {@code owner}'s produced types, not from this token.
     * @param objectFields the owner attribute names to render as bound input fields (dataPath
     *     {@code Object.<name>}) when {@code generateContent} is on: a non-empty list -> exactly those
     *     names; an empty / {@code null} list -> no fields (only the main {@code Object} attribute). The
     *     per-kind defaults (Document -> Number/Date, Catalog -> Code/Description) are resolved by
     *     {@link #createForm} BEFORE this point, so here {@code null} means "no fields".
     */
    static EObject createContentForm(IModelObjectFactory formFactory, MdObject owner, Version version, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        boolean russianAutoNames, boolean generateContent, String ownerEnglishType, List<String> objectFields)
    {
        EClass formEClass = contentFormEClass();
        EObject content = null;
        if (formFactory != null)
        {
            content = formFactory.create(formEClass, owner, version);
        }
        if (content == null)
        {
            content = formEClass.getEPackage().getEFactoryInstance().create(formEClass);
        }
        // Guard: the factory may not run in this environment (its injector may be absent), or a future
        // change may stop seeding the command bar. Ensure the render-critical element is present.
        EObject autoCommandBar = singleReference(content, FEATURE_AUTO_COMMAND_BAR);
        if (autoCommandBar == null)
        {
            autoCommandBar = createDefaultAutoCommandBar(content, russianAutoNames);
            setSingleReference(content, FEATURE_AUTO_COMMAND_BAR, autoCommandBar);
        }
        // The FormObjectFactory-built bar does NOT carry the id=-1 sentinel a form's own predefined
        // command bar requires, so EDT validation flags it (form-invalid-item-id). Enforce id=-1 on
        // the bar regardless of who created it (the fallback bar already set it; this is idempotent).
        // NOTE: when this runs as part of createForm, the later BM integration (attachTopObject +
        // fillDefaultReferences) RESETS this id back to 0, so createForm re-applies it as its last
        // step (6a). This set here still matters for the direct (headless / no-BM) callers. Issue #189.
        enforceAutoCommandBarIdSentinel(content);
        applyFormDefaults(content, version);
        // Seed the main Object attribute BEFORE the id normalize so it gets an id in the form-attribute
        // id space, mirroring a designer-built object form. Default false keeps the empty-form behaviour.
        if (generateContent)
        {
            seedMainObjectAttribute(content, russianAutoNames, ownerEnglishType, owner, version);
            // Then the bound object fields (dataPath Object.<name>) under the form root, mirroring the
            // designer wizard's checked attribute list. Each via createField, so it carries the same
            // designer defaults + auto-children as a manually-created field. Only when the main Object
            // attribute is actually present (it gates createField's dotted-path acceptance). Issue #208.
            seedObjectFields(content, russianAutoNames, objectFields);
        }
        normalizeFormIds(content);
        return content;
    }

    /**
     * Seeds one bound {@code InputField} per name in {@code objectFields} on the just-seeded object form,
     * each with dataPath {@code <MainAttr>.<name>} (e.g. {@code Object.Number} / {@code Объект.Номер}),
     * placed under the form ROOT, after the main attribute. A no-op when {@code objectFields} is null /
     * empty or the form has no main object attribute (createField's dotted-path acceptance depends on
     * it). Reuses {@link #createField}, so a seeded field is byte-identical to a manually-created one
     * (same designer defaults + auto-children). The field name defaults to the attribute name. The id
     * normalization the caller runs afterwards assigns the final item ids. Issue #208.
     * <p>
     * Each {@link #createField} result is captured: a non-null return is an error (a name collision -
     * {@link #ERR_ITEM_EXISTS} - or a failed item create) and is NOT silently dropped, otherwise the
     * caller would be misled by a success result while a requested field was skipped. The skipped
     * field names are logged via {@link Activator#logWarning(String)} so the gap is visible (the bound
     * object fields are best-effort here, like the table columns; an EXPLICIT list's names are already
     * validated up-front by {@link #validateObjectFields}, so any collision here is between requested
     * names or with the main attribute). Issue #208 (round 2 review).
     */
    private static void seedObjectFields(EObject content, boolean russianAutoNames, List<String> objectFields)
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
        String mainName = stringFeature(mainAttribute, FEATURE_NAME);
        List<String> skipped = new ArrayList<>();
        for (String fieldName : objectFields)
        {
            if (fieldName == null || fieldName.trim().isEmpty())
            {
                continue;
            }
            String trimmed = fieldName.trim();
            // The field's own name = the attribute name (the designer's default field name). The bound
            // dataPath is "<MainAttr>.<attr>" so it resolves to the object's sub-attribute.
            String fieldError = createField(content, trimmed, null, mainName + "." + trimmed, null, //$NON-NLS-1$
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
                EObject seededField = findItem(content, trimmed);
                if (seededField != null)
                {
                    setEnumFeature(seededField, FEATURE_EDIT_MODE, "EnterOnInput"); //$NON-NLS-1$
                }
            }
        }
        if (!skipped.isEmpty())
        {
            Activator.logWarning("create_metadata form-object seeding skipped bound object field(s) " //$NON-NLS-1$
                + String.join(", ", skipped) + " (name collision or failed item create); the form was " //$NON-NLS-1$ //$NON-NLS-2$
                + "still created without them"); //$NON-NLS-1$
        }
    }

    /**
     * Validates an EXPLICIT {@code objectFields} list against the owner's bindable sub-attributes - its
     * custom attributes ({@code attributes} feature) plus its standard attributes
     * ({@code getStandardAttributes()}, e.g. Number / Date / Code / Description). Returns an actionable
     * error message (naming the first offending value and listing the available names) when a requested
     * field is not a bindable sub-attribute, or {@code null} when every name resolves. A blank entry is
     * tolerated (skipped by {@link #seedObjectFields}). Unattended-safe: when the owner's bindable set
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
        Set<String> available = collectBindableSubAttributeNames(owner);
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
            if (fieldName == null || fieldName.trim().isEmpty())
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
     * Collects the owner's bindable sub-attribute names - the names a generated object form's field can
     * bind to via {@code Object.<name>}: its custom attributes (the {@code attributes} feature) and its
     * standard attributes ({@code getStandardAttributes()}). Fully reflective (by feature name / method),
     * so no extra compile dependency; best-effort (a name source that does not resolve is skipped).
     * Issue #208 (round 2 review).
     */
    private static Set<String> collectBindableSubAttributeNames(EObject owner)
    {
        Set<String> names = new HashSet<>();
        addNamedElementNames(owner, FEATURE_ATTRIBUTES, names);
        addStandardAttributeNames(owner, names);
        // getStandardAttributes() returns an EMPTY list for a FRESH object (the standard attributes are
        // derived data not yet materialized in the create transaction), so back the bindable set with the
        // per-kind standard default attribute names - the same ones resolveObjectFields seeds - in BOTH
        // the English and Russian programmatic forms, so an explicit objectFields name validates for the
        // common kinds regardless of the configuration script variant. Issue #208 (round 2 review).
        String englishType = owner != null ? owner.eClass().getName() : null;
        if ("Document".equals(englishType)) //$NON-NLS-1$
        {
            names.add(EN_DOCUMENT_NUMBER);
            names.add(EN_DOCUMENT_DATE);
            names.add(RU_DOCUMENT_NUMBER);
            names.add(RU_DOCUMENT_DATE);
        }
        else if ("Catalog".equals(englishType)) //$NON-NLS-1$
        {
            names.add(EN_CATALOG_CODE);
            names.add(EN_CATALOG_DESCRIPTION);
            names.add(RU_CATALOG_CODE);
            names.add(RU_CATALOG_DESCRIPTION);
        }
        return names;
    }

    /** Adds the {@code name} of each element of the owner's {@code featureName} list (best-effort). */
    private static void addNamedElementNames(EObject owner, String featureName, Set<String> out)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature == null || !(owner.eGet(feature) instanceof EList<?>))
        {
            return;
        }
        for (Object element : (EList<?>)owner.eGet(feature))
        {
            String name = namedElementName(element);
            if (name != null && !name.isEmpty())
            {
                out.add(name);
            }
        }
    }

    /** Adds the owner's standard-attribute names via the reflective {@code getStandardAttributes()}. */
    private static void addStandardAttributeNames(EObject owner, Set<String> out)
    {
        try
        {
            Method getter = owner.getClass().getMethod("getStandardAttributes"); //$NON-NLS-1$
            Object value = getter.invoke(owner);
            if (value instanceof Iterable<?>)
            {
                for (Object element : (Iterable<?>)value)
                {
                    String name = namedElementName(element);
                    if (name != null && !name.isEmpty())
                    {
                        out.add(name);
                    }
                }
            }
        }
        catch (ReflectiveOperationException e)
        {
            // No getStandardAttributes() on this owner type - the custom attributes alone are the
            // bindable set (best-effort, like the rest of the reflective form writer).
        }
    }

    /** The programmatic {@code name} of a model element, via its {@code name} EStructuralFeature. */
    private static String namedElementName(Object element)
    {
        return element instanceof EObject ? stringFeature((EObject)element, FEATURE_NAME) : null;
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
        for (EObject attr : referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (isMainAttribute(attr))
            {
                return attr;
            }
        }
        return null;
    }

    /**
     * Seeds the form's main {@code Object} attribute the way the designer's object-form wizard does -
     * a near-copy of {@link #createAttribute} / the {@code configureDynamicListQuery} main-attribute
     * path, fully reflective (no {@code form.model} import). A no-op when the owner is not an object-form
     * type (see {@link MetadataTypeBuilder#hasObjectFormMainAttribute}), the form does not expose the
     * {@code attributes} feature, or it already has a main attribute. Package-visible for the headless
     * test.
     * <p>
     * The seeded attribute carries the full flag set a designer object form persists for its predefined
     * {@code Object} attribute: {@code main = true}, {@code savedData = true}, and the presentation flags
     * {@code view.common = true} / {@code edit.common = true} (each an {@code AdjustableBoolean} - "use"),
     * so the generated attribute is byte-identical to the designer's (verified against the committed
     * fixture {@code Catalogs/Catalog/Forms/ItemForm/Form.form}). Issue #208.
     *
     * @param content the content form being built (tx-bound when called from {@link #createForm})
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
        if (!MetadataTypeBuilder.hasObjectFormMainAttribute(ownerEnglishType))
        {
            return;
        }
        if (content.eClass().getEStructuralFeature(FEATURE_ATTRIBUTES) == null
            || hasMainAttribute(content))
        {
            return;
        }
        EObject attr = createFromFeatureType(content, FEATURE_ATTRIBUTES);
        if (attr == null)
        {
            return;
        }
        setStringFeature(attr, FEATURE_NAME, russianAutoNames ? RU_MAIN_ATTRIBUTE_NAME
            : MAIN_ATTRIBUTE_NAME_EN);
        setIntFeature(attr, FEATURE_ID, nextAttributeId(content));
        // The value type is <Type>Object.<Name> (e.g. DocumentObject.Invoice), taken from the owner's OWN
        // produced object type (MdClassUtil.getProducedTypes -> BasicDbObjectTypes.getObjectType). That
        // path never materializes for an object CREATED IN AN EXTENSION project (issue #262) - its
        // derived produced-types data does not carry an object type the same way a base-config object's
        // does - so a null result here falls back to resolving the SAME value type directly BY NAME
        // (objectTypeByName). Left unset only when BOTH paths fail (owner is null / headless, or the
        // platform genuinely has no such type), which is now reported loudly instead of a silent skip.
        String ownerName = (owner instanceof MdObject) ? ((MdObject)owner).getName() : null;
        EObject objectType = MetadataTypeBuilder.objectType(owner);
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
            Activator.logWarning("create_metadata form-object seeding could not resolve the main Object " //$NON-NLS-1$
                + "attribute's value type for owner '" + ownerLabel + "'; the attribute was left untyped"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        setBooleanFeature(attr, FEATURE_MAIN, true);
        setBooleanFeature(attr, FEATURE_SAVED_DATA, true);
        // The designer's predefined Object attribute also carries view/edit = common("use"), so the
        // generated attribute is byte-identical to a designer-built object form (issue #208). These are
        // the same AbstractFormAttribute defaults every other new attribute needs, so they come from the
        // one shared helper rather than a copy that can drift out of step (issue #382).
        applyFormAttributeDefaults(attr);
        addToList(content, FEATURE_ATTRIBUTES, attr);
        // The designer pairs a root ext-info with the main attribute it just seeded (#591).
        syncFormExtInfo(content);
    }

    /**
     * Fallback for {@link MetadataTypeBuilder#objectType(EObject)} when the owner's produced object type
     * has not materialized (issue #262): an object CREATED IN AN EXTENSION project never resolves a
     * produced {@code <Type>Object.<Name>} proxy through {@code MdClassUtil.getProducedTypes} the way a
     * base-configuration object does. Resolves the SAME value type directly BY NAME
     * ({@code <Kind>Object.<Name>}, e.g. {@code DataProcessorObject.MyDataProcessor}) through the
     * platform {@code TYPE_ITEM} provider - the identical by-name mechanism {@link #resolveType} already
     * uses elsewhere in this file to resolve a form element's platform base type ({@code createProxy} +
     * {@code EcoreUtil.resolve} against a live context). {@code owner} doubles as the resolve context (it
     * is tx-bound / resource-set-attached whenever this runs for real); {@code null} is tolerated (the
     * resolve then simply cannot succeed, mirroring {@link MetadataTypeBuilder#objectType}'s own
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
        // A STANDALONE type (external data processor / report) names its object type WITHOUT the
        // "Object" suffix in the DT model - ExternalDataProcessor.<Name>, not
        // ExternalDataProcessorObject.<Name>; only the XML (Designer) export renames it. Appending
        // the suffix there would look up a name the model does not have.
        MetadataTypeUtils.MetadataTypeInfo ownerInfo =
            MetadataTypeUtils.resolve(ownerEnglishType);
        String objectTypeName = ownerInfo != null && ownerInfo.isStandalone()
            ? ownerEnglishType + "." + ownerName : ownerEnglishType + "Object." + ownerName; //$NON-NLS-1$ //$NON-NLS-2$
        EObject resolved = resolveType(provider, owner, objectTypeName);
        if (!(resolved instanceof TypeItem))
        {
            // The platform TYPE_ITEM provider only knows PLATFORM type names - createProxy throws
            // "unknown name" for configuration-produced types, so there is no further fallback here.
            // The real #262 fix lives in MetadataTypeBuilder.objectType (the generic eGet path).
            return null;
        }
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        // getTypes() is a NON-containment reference list, like MetadataTypeBuilder#objectType's own
        // TypeDescription build - the resolved platform Type is SHARED, not detached.
        td.getTypes().add((TypeItem)resolved);
        return td;
    }


    /**
     * Forces the form's predefined {@code autoCommandBar} to carry the {@code id == -1} sentinel - the
     * value a designer-built form persists for its own command bar, keeping it out of the regular
     * element id space. A {@code 0}-id bar serializes WITHOUT an {@code <id>} element and EDT then
     * flags the form with {@code form-invalid-item-id}. Called by {@link #createContentForm} and again
     * by {@link #createForm} after the BM integration (which resets the id to the model default). A
     * no-op when the form has no command bar. Package-visible for the headless test. Issue #189.
     */
    static void enforceAutoCommandBarIdSentinel(EObject content)
    {
        EObject bar = singleReference(content, FEATURE_AUTO_COMMAND_BAR);
        if (bar != null)
        {
            setIntFeature(bar, FEATURE_ID, -1);
        }
    }

    /** The form model EPackage nsURI ({@code com._1c.g5.v8.dt.form.model.FormPackage.eNS_URI}). */
    private static final String FORM_PACKAGE_NS_URI = "http://g5.1c.ru/v8/dt/form"; //$NON-NLS-1$
    /** The mcore EPackage nsURI - holds {@code UndefinedValue} (the table's default rowFilter). */
    private static final String MCORE_PACKAGE_NS_URI = "http://g5.1c.ru/v8/dt/mcore"; //$NON-NLS-1$

    /**
     * The CONCRETE content {@code Form} EClass, reached WITHOUT a form-model import: the form
     * EPackage is resolved from the global EMF package registry by its nsURI
     * ({@code http://g5.1c.ru/v8/dt/form}) and the {@code Form} classifier by name on it. The
     * mdclass metamodel cannot lead here - the {@code BasicForm.form} reference is deliberately
     * typed by the mdclass-own {@code AbstractForm} base, NOT by the form package - so the registry
     * is the one compile-time-free route. Package-visible for the headless unit test.
     *
     * @throws RuntimeException (wrapped into the tool error by the caller) when the form model
     *     package is not available in this platform
     */
    static EClass contentFormEClass()
    {
        EPackage formPkg = EPackage.Registry.INSTANCE.getEPackage(FORM_PACKAGE_NS_URI);
        EClassifier concrete = formPkg != null ? formPkg.getEClassifier("Form") : null; //$NON-NLS-1$
        if (!(concrete instanceof EClass))
        {
            throw new IllegalStateException("The form model EPackage (" + FORM_PACKAGE_NS_URI //$NON-NLS-1$
                + ") is not available in this platform."); //$NON-NLS-1$
        }
        return (EClass)concrete;
    }

    /**
     * Sets the standard default form-level properties a managed form authored in EDT has, mirroring the
     * designer's {@code FormObjectFactory.newForm(owner, version)} INCLUDING its version branches:
     * <ul>
     * <li>always: {@code autoTitle}, {@code autoUrl}, {@code autoFillCheck}, {@code allowFormCustomize},
     * {@code enabled}, {@code showCloseButton} true;</li>
     * <li>version &lt; 8.5.1: {@code group = FormChildrenGroup.VERTICAL} and {@code showTitle = true};
     * version &gt;= 8.5.1: {@code group = FormChildrenGroup.AUTO} and
     * {@code showTitle851 = ShowTitle851.AUTO} (the wizard does NOT set the legacy boolean there);</li>
     * <li>{@code saveWindowSettings = true} only for version &gt; 8.3.22 (the wizard leaves it unset on
     * older compatibility versions);</li>
     * <li>an (empty) {@code FormCommandInterface} holding an empty navigation panel and command bar.</li>
     * </ul>
     * A {@code null} version is treated as the legacy (pre-8.5.1, post-8.3.22) shape, preserving the
     * previous behavior of this writer. Every feature is only filled when the factory did not already
     * set it ({@code eIsSet}), so a form built by the real {@code FormObjectFactory} keeps the factory's
     * version-correct values and this method is the authoritative writer only on the manual fallback.
     * The {@code autoCommandBar} is created separately (it is render-critical); this method does not
     * touch it. Reflective (by feature / classifier name), like every other write in this class.
     */
    private static void applyFormDefaults(EObject form, Version version)
    {
        setBooleanFeatureIfUnset(form, "autoTitle", true); //$NON-NLS-1$
        setBooleanFeatureIfUnset(form, "autoUrl", true); //$NON-NLS-1$
        setBooleanFeatureIfUnset(form, "autoFillCheck", true); //$NON-NLS-1$
        setBooleanFeatureIfUnset(form, "allowFormCustomize", true); //$NON-NLS-1$
        setBooleanFeatureIfUnset(form, FEATURE_ENABLED, true);
        setBooleanFeatureIfUnset(form, "showCloseButton", true); //$NON-NLS-1$
        boolean before851 = version == null || version.isLessThan(Version.V8_5_1);
        if (before851)
        {
            setEnumFeatureIfUnset(form, FEATURE_GROUP, LITERAL_VERTICAL);
            setBooleanFeatureIfUnset(form, "showTitle", true); //$NON-NLS-1$
        }
        else
        {
            setEnumFeatureIfUnset(form, FEATURE_GROUP, LITERAL_AUTO);
            // NOTE: ShowTitle851's EMF literal string is "auto" while its name is "Auto" - the
            // if-unset setter resolves both, case-insensitively.
            setEnumFeatureIfUnset(form, "showTitle851", LITERAL_AUTO); //$NON-NLS-1$
        }
        if (version == null || version.isGreaterThan(Version.V8_3_22))
        {
            setBooleanFeatureIfUnset(form, "saveWindowSettings", true); //$NON-NLS-1$
        }

        if (singleReference(form, FEATURE_COMMAND_INTERFACE) == null)
        {
            EObject commandInterface = createFromClassifier(form, ECLASS_FORM_COMMAND_INTERFACE);
            if (commandInterface != null)
            {
                setSingleReference(commandInterface, FEATURE_NAVIGATION_PANEL,
                    createFromClassifier(form, ECLASS_FORM_COMMAND_INTERFACE_ITEMS));
                setSingleReference(commandInterface, FEATURE_COMMAND_BAR,
                    createFromClassifier(form, ECLASS_FORM_COMMAND_INTERFACE_ITEMS));
                setSingleReference(form, FEATURE_COMMAND_INTERFACE, commandInterface);
            }
        }
    }

    /**
     * Builds the form's predefined automatic command bar, mirroring
     * {@code FormObjectFactory.newAutoCommandBar}: {@code autoFill = true}, {@code horizontalAlign =
     * LEFT}, id {@code -1} (the sentinel EDT persists for a form's own predefined command bar, keeping
     * it out of the regular element id space). The name follows the configuration script variant the
     * way the designer's default-name provider builds it for a predefined item on the form root
     * ({@code FormObjectDefaultNameProvider.getFormDefaultName + getDefaultName(COMMAND_BAR)}):
     * {@code FormCommandBar} for English, {@code ФормаКоманднаяПанель} for Russian.
     *
     * @param formModel any object of the form package (resolves the {@code AutoCommandBar} classifier)
     * @param russianAutoNames whether the configuration script variant is Russian
     * @return the bar, or {@code null} when the classifier does not resolve
     */
    private static EObject createDefaultAutoCommandBar(EObject formModel, boolean russianAutoNames)
    {
        EObject bar = createFromClassifier(formModel, ECLASS_AUTO_COMMAND_BAR);
        if (bar == null)
        {
            return null;
        }
        setBooleanFeature(bar, FEATURE_AUTO_FILL, true);
        setEnumFeature(bar, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
        setIntFeature(bar, FEATURE_ID, -1);
        setStringFeature(bar, FEATURE_NAME,
            russianAutoNames ? RU_FORM_COMMAND_BAR : EN_FORM_COMMAND_BAR);
        return bar;
    }

    /** en "FormCommandBar" - the canonical English predefined-command-bar name. */
    private static final String EN_FORM_COMMAND_BAR = "FormCommandBar"; //$NON-NLS-1$

    /** ru "ФормаКоманднаяПанель" - the canonical Russian predefined-command-bar name (pure-ASCII source). */
    private static final String RU_FORM_COMMAND_BAR = cp(0x0424, 0x043e, 0x0440, 0x043c, 0x0430,
        0x041a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x043d, 0x0430, 0x044f,
        0x041f, 0x0430, 0x043d, 0x0435, 0x043b, 0x044c);

    /**
     * The setter names tried, IN ORDER, to assign the owner's default object form. Most owners
     * (Catalog, Document, ChartOf*, ExchangePlan, BusinessProcess, Task) expose
     * {@code setDefaultObjectForm(...)}; DataProcessor (and Report) instead expose
     * {@code setDefaultForm(...)} - issue #262. Package-visible so the headless unit test can assert
     * against the REAL production order rather than duplicating the literal names.
     */
    static final String[] DEFAULT_FORM_SETTER_NAMES = {"setDefaultObjectForm", "setDefaultForm"}; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Sets the owner's default object form via the first compatible setter found among
     * {@link #DEFAULT_FORM_SETTER_NAMES} (tried in order). Uses reflection because the setter is
     * declared per owner type without a common interface; a missing setter (neither name has a
     * single-parameter overload accepting the created form) is reported clearly, naming every setter
     * name that was tried, rather than failing silently or naming only one.
     */
    private static void setDefaultObjectForm(MdObject owner, BasicForm mdForm)
    {
        Method method = findCompatibleSetter(owner.getClass(), mdForm, DEFAULT_FORM_SETTER_NAMES);
        if (method == null)
        {
            throw new IllegalArgumentException("Owner type '" + owner.eClass().getName() //$NON-NLS-1$
                + "' has no compatible " + describeSetterNames(DEFAULT_FORM_SETTER_NAMES) //$NON-NLS-1$
                + " method; create the form without setAsDefault and assign it manually."); //$NON-NLS-1$
        }
        try
        {
            method.invoke(owner, mdForm);
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException("Failed to set default object form", e); //$NON-NLS-1$
        }
    }

    /**
     * Finds, among {@code target}'s public methods, the first single-parameter setter named one of
     * {@code setterNames} (tried IN ORDER) whose parameter type accepts {@code argInstance} (the same
     * {@code Class.isInstance} compatibility check the original single-name lookup used). Package-visible
     * for the headless unit test - a small fake class exposing just the setter(s), no real
     * MdObject/BasicForm implementation needed.
     *
     * @param target the class to search (the owner's runtime class)
     * @param argInstance the value the found setter will be invoked with (its instance, not merely its
     *     class, so a {@code null} argument can never spuriously match)
     * @param setterNames the setter names to try, in priority order
     * @return the first matching method, or {@code null} when none of {@code setterNames} has a
     *     compatible single-parameter overload
     */
    static Method findCompatibleSetter(Class<?> target, Object argInstance, String... setterNames)
    {
        for (String setterName : setterNames)
        {
            for (Method method : target.getMethods())
            {
                if (!setterName.equals(method.getName()))
                {
                    continue;
                }
                Class<?>[] paramTypes = method.getParameterTypes();
                if (paramTypes.length == 1 && paramTypes[0].isInstance(argInstance))
                {
                    return method;
                }
            }
        }
        return null;
    }

    /**
     * Builds the "every setter name tried" fragment of the missing-setter error, e.g.
     * {@code "setDefaultObjectForm(...) / setDefaultForm(...)"}. Package-visible for the headless unit
     * test.
     *
     * @param setterNames the setter names that were tried, in order
     * @return the joined, human-readable fragment
     */
    static String describeSetterNames(String... setterNames)
    {
        String[] labels = new String[setterNames.length];
        for (int i = 0; i < setterNames.length; i++)
        {
            labels[i] = setterNames[i] + "(...)"; //$NON-NLS-1$
        }
        return String.join(" / ", labels); //$NON-NLS-1$
    }

    /**
     * Finds a form by Name in {@code owner}'s {@code forms} collection (case-insensitive), or
     * {@code null} when the owner holds no such form (or supports no forms at all). The public
     * duplicate probe for the form-object create path, so the tool can honor
     * {@code expectedNotExists} with the same precondition semantics as every other create.
     *
     * @param owner the owner metadata object
     * @param formName the programmatic form Name to look for
     * @return the owned MD-form, or {@code null}
     */
    public static EObject findOwnedForm(MdObject owner, String formName)
    {
        EStructuralFeature formsFeature = owner.eClass().getEStructuralFeature(KEY_FORMS);
        if (formsFeature == null)
        {
            return null;
        }
        return findOwnedFormByName(owner, formsFeature, formName);
    }

    /** Finds a form by Name in the owner's {@code forms} collection (case-insensitive), or null. */
    private static EObject findOwnedFormByName(EObject owner, EStructuralFeature formsFeature, String name)
    {
        Object value = owner.eGet(formsFeature);
        if (value instanceof EList<?>)
        {
            for (Object form : (EList<?>)value)
            {
                if (form instanceof MdObject && name.equalsIgnoreCase(((MdObject)form).getName()))
                {
                    return (EObject)form;
                }
            }
        }
        return null;
    }

    private static String createAttribute(EObject formModel, String name, String titleLanguage,
        String title, String[] createdKind)
    {
        if (findByName(referenceList(formModel, FEATURE_ATTRIBUTES), name) != null)
        {
            return "Form attribute already exists: " + name; //$NON-NLS-1$
        }
        EObject attr = createFromFeatureType(formModel, FEATURE_ATTRIBUTES);
        if (attr == null)
        {
            throw modelLacks("Cannot create a form attribute for this form model."); //$NON-NLS-1$
        }
        setStringFeature(attr, FEATURE_NAME, name);
        setIntFeature(attr, FEATURE_ID, nextAttributeId(formModel));
        setDefaultValueType(attr);
        applyFormAttributeDefaults(attr);
        applyTitle(attr, titleLanguage, title);
        addToList(formModel, FEATURE_ATTRIBUTES, attr);
        recordKind(attr, createdKind);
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
    private static String createParameter(EObject formModel, String name, String title,
        String[] createdKind)
    {
        if (title != null && !title.isEmpty())
        {
            // Silently dropping it would report a success that did not happen: a FormParameter
            // has no title feature at all, and applyTitle no-ops on a missing feature.
            return "A form parameter has no title: the platform type carries name / valueType / " //$NON-NLS-1$
                + "keyParameter / comment only. Use 'comment' for a human note, or drop 'title'."; //$NON-NLS-1$
        }
        if (findFormParameter(formModel, name) != null)
        {
            return "Form parameter already exists: " + name; //$NON-NLS-1$
        }
        EObject parameter = createFromFeatureType(formModel, FEATURE_PARAMETERS);
        if (parameter == null)
        {
            throw modelLacks("Cannot create a form parameter for this form model."); //$NON-NLS-1$
        }
        setStringFeature(parameter, FEATURE_NAME, name);
        setDefaultValueType(parameter);
        addToList(formModel, FEATURE_PARAMETERS, parameter);
        recordKind(parameter, createdKind);
        return null;
    }

    /**
     * Creates a COLUMN on a collection-typed form attribute ({@code ValueTable} / {@code ValueTree}),
     * fully reflectively. The column is a {@code FormAttributeColumn}: it has no own features, only the
     * {@code AbstractFormAttribute} ones (name / id / valueType / title), so this mirrors
     * {@link #createAttribute} except that it instantiates from the OWNER's {@code columns} feature and
     * allocates the id from the FORM-WIDE attribute id space attributes and columns share. Its type is
     * then set with {@code modify_metadata}, like an attribute's. Issue #295.
     *
     * @param formModel the tx-bound form model
     * @param name the new column's programmatic name
     * @param ownerAttributeName the name of the form attribute the column belongs to
     * @param titleLanguage the language code for {@code title}, or {@code null}
     * @param title the optional column title
     * @param createdKind out-parameter: the created EClass name
     * @return {@code null} on success, or an actionable error
     */
    private static String createColumn(EObject formModel, String name, String ownerAttributeName,
        String titleLanguage, String title, String[] createdKind)
    {
        if (ownerAttributeName == null || ownerAttributeName.isEmpty())
        {
            return "A column FQN must name its owning form attribute: " //$NON-NLS-1$
                + "'...Form.FormName.Attribute.AttrName.Column.ColumnName'."; //$NON-NLS-1$
        }
        EObject owner = findFormAttribute(formModel, ownerAttributeName);
        if (owner == null)
        {
            return "Form attribute not found: " + ownerAttributeName //$NON-NLS-1$
                + ". Create it first, then add its columns."; //$NON-NLS-1$
        }
        if (!hasCollectionValueType(owner))
        {
            return "Form attribute '" + ownerAttributeName + "' is not a collection, so it cannot " //$NON-NLS-1$ //$NON-NLS-2$
                + "hold columns. Set its type first: modify_metadata with " //$NON-NLS-1$
                + "{name:'type', value:{types:[{kind:'ValueTable'}]}} (or ValueTree)."; //$NON-NLS-1$
        }
        if (findByName(referenceList(owner, FEATURE_COLUMNS), name) != null)
        {
            return "Form attribute column already exists: " + ownerAttributeName + '.' + name; //$NON-NLS-1$
        }
        return addAttributeColumn(formModel, owner, name, titleLanguage, title, createdKind);
    }

    private static String addAttributeColumn(EObject formModel, EObject container, String name,
        String titleLanguage, String title, String[] createdKind)
    {
        EObject column = createFromFeatureType(container, FEATURE_COLUMNS);
        if (column == null)
        {
            throw modelLacks("Cannot create an attribute column for this form model."); //$NON-NLS-1$
        }
        setStringFeature(column, FEATURE_NAME, name);
        setIntFeature(column, FEATURE_ID, nextAttributeId(formModel));
        setDefaultValueType(column);
        applyFormAttributeDefaults(column);
        applyTitle(column, titleLanguage, title);
        addToList(container, FEATURE_COLUMNS, column);
        recordKind(column, createdKind);
        return null;
    }

    private static String createAdditionalColumn(EObject formModel, String name, String ownerName, // NOSONAR mirrors createMember
        String tableToken, String titleLanguage, String title, String[] createdKind, String[] createdTablePath)
    {
        EObject owner = findFormAttribute(formModel, ownerName);
        if (owner == null)
        {
            return "Form attribute not found: " + ownerName + ". Create it first, then add its columns."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasCollectionValueType(owner))
        {
            return "Form attribute '" + ownerName + "' is an in-memory collection (" //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", valueTypeNames(owner)) + "); its columns are addressed as '...Attribute." //$NON-NLS-1$ //$NON-NLS-2$
                + ownerName + ".Column.<Name>'."; //$NON-NLS-1$
        }
        if (isDynamicListAttribute(owner))
        {
            return "Form attribute '" + ownerName + "' is a dynamic list; its columns come from the query."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        AdditionalColumnTable table = additionalColumnTables.resolve(formModel, stringFeature(owner, FEATURE_NAME),
            List.of(tableToken));
        if (table.error != null)
        {
            return table.error;
        }
        EObject entry = additionalColumnEntry(owner, table.segments);
        if (findByName(referenceList(entry, FEATURE_COLUMNS), name) != null || containsName(table.childNames, name))
        {
            return additionalColumnClash(name, table.segments);
        }
        if (entry == null)
        {
            entry = createFromFeatureType(owner, FEATURE_ADDITIONAL_COLUMNS);
            if (entry == null)
            {
                throw modelLacks("Cannot create additional columns for this form model."); //$NON-NLS-1$
            }
            // A NEW entry takes EDT's canonical spelling. A reused entry, even a case variant, keeps its
            // stored path: its bound items' dataPaths are keyed on it, EDT compares PathKey exactly, and a
            // rewrite here would detach them without rewriting their paths (issue #737 review).
            entry.eSet(entry.eClass().getEStructuralFeature(FEATURE_TABLE_PATH), newDataPath(formModel, table.segments));
            addToList(owner, FEATURE_ADDITIONAL_COLUMNS, entry);
        }
        String error = addAttributeColumn(formModel, entry, name, titleLanguage, title, createdKind);
        if (error == null && createdTablePath != null)
        {
            createdTablePath[0] = tablePathOfEntry(entry);
        }
        return error;
    }

    private static boolean containsName(List<String> names, String name)
    {
        return names.stream().anyMatch(candidate -> candidate != null && candidate.equalsIgnoreCase(name));
    }

    private static String additionalColumnClash(String name, List<String> path)
    {
        return "Form attribute column already exists or conflicts with a table property: '" + name //$NON-NLS-1$
            + "' under '" + String.join(".", path) + "'. Pick a different name."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Canonical stored table path of an already-resolved additional column, copied out of the model;
     * {@code null} when the column is null or does not sit in an additional-column entry.
     */
    public static String tablePathOfAdditionalColumn(EObject column)
    {
        return column == null || column.eContainer() == null ? null : tablePathOfEntry(column.eContainer());
    }

    private static String tablePathOfEntry(EObject entry)
    {
        EObject tablePath = singleReference(entry, FEATURE_TABLE_PATH);
        return tablePath == null ? null : String.join(".", segmentsOf(tablePath)); //$NON-NLS-1$
    }

    /** The same EDT table-child name check used by creation and form rename. */
    public static String additionalColumnNameError(EObject formModel, FormMemberRef ref, String newName)
    {
        if (!ref.isAdditionalColumn() || ref.name.equalsIgnoreCase(newName))
        {
            return null;
        }
        EObject owner = findFormAttribute(formModel, ref.ownerAttributeName);
        if (owner == null)
        {
            return "Form attribute not found: " + ref.ownerAttributeName; //$NON-NLS-1$
        }
        AdditionalColumnTable table = additionalColumnTables.resolve(formModel, stringFeature(owner, FEATURE_NAME),
            ref.tablePathSegments);
        return table.error != null ? table.error
            : containsName(table.childNames, newName) ? additionalColumnClash(newName, table.segments) : null;
    }

    /** A deliberate "EDT's derived data is still being built" signal: refused as retryable, never logged. */
    private static final class ModelNotReady extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        ModelNotReady()
        {
            super(null, null, false, false);
        }
    }

    private static AdditionalColumnTable resolveAdditionalColumnTable(EObject formModel, String ownerName,
        List<String> tableSegments)
    {
        String path = ownerName + '.' + String.join(".", tableSegments); //$NON-NLS-1$
        try
        {
            if (!(formModel instanceof Form))
            {
                throw new IllegalStateException("the form model is not EDT's Form: " //$NON-NLS-1$
                    + (formModel == null ? null : formModel.eClass().getName()));
            }
            EObject ownerAttribute = findFormAttribute(formModel, ownerName);
            if (ownerAttribute == null)
            {
                return refusal("Form attribute not found: " + ownerName); //$NON-NLS-1$
            }
            if (valueTypeNames(ownerAttribute).isEmpty())
            {
                // An attribute with no declared type has no data tree below it, and never will: the
                // tree is derived from the type. Telling the caller to retry would loop forever.
                return refusal("Form attribute '" + ownerName + "' has no value type, so it shows no " //$NON-NLS-1$ //$NON-NLS-2$
                    + "tabular section yet. Give the attribute an object type first (modify_metadata " //$NON-NLS-1$
                    + "property 'type'), then add the column."); //$NON-NLS-1$
            }
            IDataSourceInfoAssociationService sources = dataSourcesSource.get();
            if (sources == null)
            {
                return serviceUnavailable(path, "data source"); //$NON-NLS-1$
            }
            PropertyInfo owner = sources.findPropertyInfo((Form)formModel,
                (AbstractDataPath)newDataPath(formModel, List.of(ownerName)));
            // Only a MISSING tree is a readiness delay. A built tree may be empty - an object type with
            // no attributes and no tabular sections has nothing below it - and no retry changes that.
            if (owner == null || owner.getPropertyInfos() == null)
            {
                throw new ModelNotReady();
            }
            // Each table segment is resolved below the one before it, so a nested entry (Rows.Sub.Deep)
            // is reached as well as a tabular section right under the attribute.
            List<String> canonical = new ArrayList<>();
            canonical.add(ownerName);
            PropertyInfo parent = owner;
            PropertyInfo info = null;
            for (int i = 0; i < tableSegments.size(); i++)
            {
                String token = tableSegments.get(i);
                List<String> lookup = new ArrayList<>(canonical);
                lookup.add(token);
                info = sources.findPropertyInfo((Form)formModel, (AbstractDataPath)newDataPath(formModel, lookup));
                if (info == null)
                {
                    // EDT path keys may be case-sensitive, so a case variant is found here. An alias (the
                    // Russian name) is found too, but only so that the refusal below can name the table.
                    info = childNamed(parent, token);
                }
                if (info == null)
                {
                    List<String> tables = new ArrayList<>();
                    for (PropertyInfo child : parent.getPropertyInfos())
                    {
                        if (PropertyInfoUtil.isTable(child))
                        {
                            tables.add(child.getName());
                        }
                    }
                    return refusal("No such table '" + token + (i == 0 //$NON-NLS-1$
                        ? "' on form attribute '" + ownerName : "' under '" + String.join(".", canonical)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + "'; available tables: " //$NON-NLS-1$
                        + (tables.isEmpty() ? "(none)" : String.join(", ", tables)) + '.'); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (info.getName() == null)
                {
                    throw new ModelNotReady();
                }
                if (!info.getName().equalsIgnoreCase(token))
                {
                    // One grammar everywhere: every other tool resolves a table segment by its programmatic
                    // name (ignoring case), so an alias accepted here would create a column no later address
                    // could reach.
                    List<String> corrected = new ArrayList<>(canonical.subList(1, canonical.size()));
                    corrected.add(info.getName());
                    corrected.addAll(tableSegments.subList(i + 1, tableSegments.size()));
                    return refusal("Address the table of form attribute '" + ownerName + "' by its name '" //$NON-NLS-1$ //$NON-NLS-2$
                        + info.getName() + "', not '" + token + "': '...Attribute." + ownerName + ".Column." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + String.join(".", corrected) + ".<Name>'."); //$NON-NLS-1$ //$NON-NLS-2$
                }
                canonical.add(info.getName());
                if (i < tableSegments.size() - 1)
                {
                    if (info.getPropertyInfos() == null)
                    {
                        throw new ModelNotReady();
                    }
                    parent = info;
                }
            }
            FormAttributeManagementService management = attributeManagementSource.get();
            if (management == null)
            {
                return serviceUnavailable(path, "form-attribute management"); //$NON-NLS-1$
            }
            if (info == null || !management.isSupportingColumn(info) || !additionalColumnSource(info))
            {
                return refusal("Table path '" + path //$NON-NLS-1$
                    + "' does not support additional columns in EDT. Choose a supported object tabular section."); //$NON-NLS-1$
            }
            if (info.getPropertyInfos() == null)
            {
                throw new ModelNotReady();
            }
            List<String> names = new ArrayList<>();
            for (PropertyInfo child : info.getPropertyInfos())
            {
                names.add(child.getName());
                names.add(child.getNameRu());
            }
            return new AdditionalColumnTable(canonical, names, null);
        }
        catch (ModelNotReady notReady)
        {
            return refusal("Cannot resolve additional-column table '" //$NON-NLS-1$
                + path + "': EDT's form model is not ready; retry when the model is ready."); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            // Not a readiness delay: a platform API change or a defect. Logged, and not worded as a retry.
            Activator.logError("Failed to resolve the additional-column table " + path, e); //$NON-NLS-1$
            return refusal("Cannot resolve additional-column table '" + path + "': EDT failed (" //$NON-NLS-1$ //$NON-NLS-2$
                + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()) //$NON-NLS-1$ //$NON-NLS-2$
                + "). This is not a model-not-ready delay, so retrying will not help; see the EDT log."); //$NON-NLS-1$
        }
    }

    private static AdditionalColumnTable refusal(String error)
    {
        return new AdditionalColumnTable(List.of(), List.of(), error);
    }

    /** The child of {@code parent} named {@code token} in any case, by its English or Russian name. */
    private static PropertyInfo childNamed(PropertyInfo parent, String token)
    {
        for (PropertyInfo child : parent.getPropertyInfos())
        {
            if (containsName(Arrays.asList(child.getName(), child.getNameRu()), token))
            {
                return child;
            }
        }
        return null;
    }

    private static AdditionalColumnTable serviceUnavailable(String path, String service)
    {
        return refusal("Cannot resolve additional-column table '" + path + "': EDT's " + service //$NON-NLS-1$ //$NON-NLS-2$
            + " service is unavailable in this EDT, so retrying will not help; see the EDT log."); //$NON-NLS-1$
    }

    /** Mirrors addAttributeColumn's additional-container arm, after EDT's complete support predicate. */
    private static boolean additionalColumnSource(PropertyInfo info)
    {
        Object source = info.getSource();
        if (source == null || source instanceof FormAttributeColumn || source instanceof BasicTabularSection
            || source instanceof DataProcessorAttribute || source instanceof AccumulationRegister
            || source instanceof AccountingRegister || source instanceof CalculationRegister)
        {
            return true;
        }
        return source instanceof DbViewFieldTableDef
            && ((DbViewFieldTableDef)source).getMdObject() instanceof ChartOfCalculationTypes;
    }

    /**
     * What a table's {@code dataPath} addresses. The cases are NAMED, exhaustive and mutually
     * exclusive, and every one of them is handled explicitly - so a path can never "fall through"
     * into the next case's behaviour. Three review findings in a row came from exactly that: a new
     * case bolted onto a chain of ifs, where an earlier arm silently won (issue #295 review).
     */
    private enum TableBinding
    {
        /** A ValueTable / ValueTree form attribute: the table shows ITS columns. */
        COLLECTION_ATTRIBUTE,
        /** A dynamic-list attribute: EDT auto-fills the query fields, the model knows no columns. */
        DYNAMIC_LIST_ATTRIBUTE,
        /** A platform collection resolved by EDT, with explicitly authored field columns. */
        PLATFORM_COLLECTION,
        /** A form attribute that is neither - it has no rows, so no table can bind to it. */
        SCALAR_ATTRIBUTE,
        /** A bare name that is no form attribute at all. */
        UNKNOWN_ATTRIBUTE,
        /** A dotted path into the metadata: the tabular section the caller resolved columns for. */
        TABULAR_SECTION,
        /**
         * A dotted path INTO a form attribute that owns rows itself ({@code Rows.Price}) - a table
         * binds to the collection, never to one of its columns.
         */
        NESTED_IN_ATTRIBUTE
    }

    /**
     * Classifies a table's {@code dataPath} by the NATURE of what it names - not by a chain of
     * refusals. A dotted path addresses metadata or a platform row source; a bare name addresses
     * a form attribute, and then the attribute's own shape decides.
     *
     * @param formModel the tx-bound form model
     * @param dataPath the table's data path
     * @return the binding, never {@code null}
     */
    private static TableBinding tableBindingOf(EObject formModel, String dataPath)
    {
        int dot = dataPath.indexOf('.');
        if (dot > 0)
        {
            // A collection/list head's sub-names are columns, not row sources. Other non-main
            // heads are decided by EDT's data tree in planDataPath: a metadata tabular section
            // keeps its original binding, while a platform collection has no generated columns.
            EObject head = findByName(referenceList(formModel, FEATURE_ATTRIBUTES),
                dataPath.substring(0, dot));
            if (head != null && (hasCollectionValueType(head) || isDynamicListAttribute(head)
                || hasTerminalValueType(head)))
            {
                return TableBinding.NESTED_IN_ATTRIBUTE;
            }
            return head != null && !isMainAttribute(head) ? TableBinding.PLATFORM_COLLECTION
                : TableBinding.TABULAR_SECTION;
        }
        EObject attribute = findByName(referenceList(formModel, FEATURE_ATTRIBUTES), dataPath);
        if (attribute == null)
        {
            return TableBinding.UNKNOWN_ATTRIBUTE;
        }
        if (hasCollectionValueType(attribute))
        {
            return TableBinding.COLLECTION_ATTRIBUTE;
        }
        return isDynamicListAttribute(attribute) ? TableBinding.DYNAMIC_LIST_ATTRIBUTE
            : TableBinding.SCALAR_ATTRIBUTE;
    }

    /**
     * The refusal for a {@code dataPath} no table can bind to, or {@code null} when the binding is
     * buildable. Answered BEFORE anything is created, so a refused table leaves no trace: the
     * scalar-attribute case used to fall into the tabular-section branch and report SUCCESS while
     * writing a table whose only column addressed a {@code <Attr>.LineNumber} that does not exist
     * (issue #295 review).
     *
     * @param binding the classified binding
     * @param dataPath the table's data path, for the message
     * @return an actionable refusal, or {@code null}
     */
    private static String tableBindingError(TableBinding binding, String dataPath)
    {
        if (binding == TableBinding.SCALAR_ATTRIBUTE)
        {
            return "Form attribute '" + dataPath + "' is neither a collection nor a dynamic list, so " //$NON-NLS-1$ //$NON-NLS-2$
                + "a table has no rows to show for it. Set its type first with modify_metadata " //$NON-NLS-1$
                + "({name:'type', value:{types:[{kind:'ValueTable'}]}}, or ValueTree), or bind the " //$NON-NLS-1$
                + "table to a tabular section with a dotted dataPath (e.g. 'Object.Goods')."; //$NON-NLS-1$
        }
        if (binding == TableBinding.UNKNOWN_ATTRIBUTE)
        {
            return "Form attribute '" + dataPath + "' not found - create it and give it a collection " //$NON-NLS-1$ //$NON-NLS-2$
                + "type (ValueTable / ValueTree) first, or bind the table to a tabular section with a " //$NON-NLS-1$
                + "dotted dataPath (e.g. 'Object.Goods')."; //$NON-NLS-1$
        }
        if (binding == TableBinding.NESTED_IN_ATTRIBUTE)
        {
            String head = dataPath.substring(0, dataPath.indexOf('.'));
            return "'" + dataPath + "' addresses something INSIDE the form attribute '" + head //$NON-NLS-1$ //$NON-NLS-2$
                + "', but a table binds to the row source itself: use {name:'dataPath', value:'" //$NON-NLS-1$
                + head + "'}. Its columns are generated from the attribute (or, for a dynamic list, " //$NON-NLS-1$
                + "added as fields with a dotted dataPath)."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Whether the form attribute's value type is an IN-MEMORY collection - the only shape that owns
     * columns. Read reflectively off the {@code valueType -> types -> name} chain and classified by
     * {@link MetadataTypeBuilder#isCollectionKind}, the same bilingual map the type builder resolves a
     * collection spec with, so an attribute whose type is unset (a fresh attribute) or terminal answers
     * {@code false}. Issue #295.
     *
     * @param attribute the form attribute to inspect
     * @return {@code true} when a ValueTable / ValueTree is among its types
     */
    private static boolean hasCollectionValueType(EObject attribute)
    {
        for (String typeName : valueTypeNames(attribute))
        {
            if (MetadataTypeBuilder.isCollectionKind(typeName))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the attribute's value type is TERMINAL - every declared type owns no addressable member,
     * so a dotted path through it names nothing. This is the half of "not an object-typed attribute"
     * that IS decidable in the form model: an object-typed attribute
     * ({@code DocumentObject.SalesOrder}) does have tabular sections, and a form may bind a table to
     * one of them through a NON-main attribute - so the test is "is it provably memberless", never
     * "is it the main attribute" (issue #295 review).
     *
     * <p>Terminality is asked of {@link MetadataTypeBuilder#isMemberlessType}, the place that decides
     * which platform types this tool builds at all, so the two cannot disagree. Asking it here by name
     * instead left the check behind the builder: it knew the four primitives while the builder had
     * grown ValueStorage and UUID, and a path past a UUID column was accepted because the column
     * existed (issue #295 review).</p>
     *
     * @param attribute the form attribute (or column) to inspect
     * @return {@code true} only when it declares at least one type and every one of them is memberless
     */
    private static boolean hasTerminalValueType(EObject attribute)
    {
        return nestedAddressingOf(attribute) == NestedAddressing.NO_MEMBERS;
    }

    /**
     * What a dotted data path may address BELOW a form member. The outcomes are NAMED, exhaustive and
     * mutually exclusive, because the subject is three-valued while the guard that asked it used to be
     * two-valued: it split "terminal, refuse" from "not terminal, pass", and everything not terminal
     * fell into "pass" - including a value whose members exist in principle but have nowhere in this
     * model to be declared (issue #295 review). Each outcome is answered explicitly by
     * {@link #nestedAddressingError}, so no case can fall through into another's behaviour.
     */
    enum NestedAddressing
    {
        /**
         * Every declared type is memberless (String / Number / Boolean / Date / UUID / ValueStorage):
         * there is nothing for a tail to resolve against, whatever the model offers.
         */
        NO_MEMBERS,
        /**
         * The members the declared types imply are COLUMNS, and this member's EClass owns no
         * {@code columns} containment to hold them. A {@code FormAttributeColumn} is exactly that: the
         * form metamodel puts {@code columns} on {@code FormAttribute} only, so a column of collection
         * type holds a nested table whose columns can never be declared - and therefore never
         * addressed. The value is rich; the address space under it is empty.
         */
        MEMBERS_HAVE_NO_HOME,
        /**
         * At least one declared type could carry the tail - a reference (its members live in the
         * metadata this writer cannot read), a collection on a member that DOES own columns, or a type
         * not yet set at all. Unknown counts as addressable on purpose: refusing here would break the
         * legitimate {@code Rows.Product.Description}.
         */
        MEMBERS_OUTSIDE_THIS_MODEL
    }

    /**
     * Classifies what a dotted tail could address below {@code member}, by asking the MODEL two
     * separate questions per declared type - does the type carry members at all, and does this member
     * have somewhere to put them - instead of the single "is it terminal" the guard used to ask.
     *
     * <p>A member answers {@link NestedAddressing#MEMBERS_OUTSIDE_THIS_MODEL} as soon as ONE declared
     * type could carry the tail, so a composite {@code {CatalogRef.X, ValueTable}} stays addressable
     * through its reference half - the refusals below fire only when EVERY declared type is provably
     * dead, which is the same "refuse only what is provably impossible" bar the rest of this validation
     * keeps.</p>
     *
     * @param member the form attribute or column the path would continue past
     * @return the outcome, never {@code null}
     */
    static NestedAddressing nestedAddressingOf(EObject member)
    {
        List<String> typeNames = valueTypeNames(member);
        if (typeNames.isEmpty())
        {
            return NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL;
        }
        // Asked of the metamodel, not of the member's class NAME: whoever gains a `columns`
        // containment gains an address space under it, and this follows without an edit here.
        boolean ownsColumns =
            member.eClass().getEStructuralFeature(FEATURE_COLUMNS) instanceof EReference;
        boolean everyTypeMemberless = true;
        for (String typeName : typeNames)
        {
            if (MetadataTypeBuilder.isMemberlessType(typeName))
            {
                continue;
            }
            everyTypeMemberless = false;
            if (carriesMembersOutsideThisModel(typeName) || ownsColumns)
            {
                return NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL;
            }
        }
        return everyTypeMemberless ? NestedAddressing.NO_MEMBERS : NestedAddressing.MEMBERS_HAVE_NO_HOME;
    }

    /**
     * Whether {@code typeName} carries members this writer cannot enumerate - a reference (its members
     * live in the metadata), or a type it cannot identify at all. Such a type can resolve a dotted
     * tail on its own, whatever the OTHER types in a composite can or cannot do.
     *
     * @param typeName a resolved platform type name or a spec {@code kind}, either language
     * @return {@code true} when a tail below it may still resolve
     */
    private static boolean carriesMembersOutsideThisModel(String typeName)
    {
        return !MetadataTypeBuilder.isMemberlessType(typeName)
            && !MetadataTypeBuilder.isCollectionKind(typeName);
    }

    /**
     * Whether ANY of {@code typeNames} carries members outside this model - the composite question,
     * and the reason a guard must not decide on "a collection is mentioned".
     *
     * <p>A value typed {@code {ValueTable, CatalogRef.Products}} resolves {@code Rows.Product.
     * Description} through its REFERENCE half, which is why {@link #createField} accepts that path;
     * a retype guard that fired on the mere presence of a collection kind refused the very shape the
     * creator builds (issue #295 review). This is the same per-type rule
     * {@link #nestedAddressingOf} applies, exported so both sides of "may a tail survive here" get
     * one answer.</p>
     *
     * @param typeNames the resolved type names, or the requested spec kinds, in any order
     * @return {@code true} when at least one of them could carry a nested member
     */
    public static boolean carriesMembersOutsideThisModel(List<String> typeNames)
    {
        for (String typeName : typeNames)
        {
            if (carriesMembersOutsideThisModel(typeName))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The refusal for a path that continues past a column it can never resolve through, or
     * {@code null} when the continuation is addressable. Every {@link NestedAddressing} constant is
     * answered here explicitly - an unhandled one raises rather than silently reading as "allowed",
     * which is what a two-valued rule did to the third case.
     *
     * @param addressing what the column's value can be addressed through
     * @param attrName the whole requested data path, for the message
     * @param headAttr the head form attribute's name
     * @param columnName the column the path continues past
     * @return an actionable refusal, or {@code null} to allow the path
     */
    static String nestedAddressingError(NestedAddressing addressing, String attrName, String headAttr,
        String columnName)
    {
        switch (addressing)
        {
            case NO_MEMBERS:
                return "'" + attrName + "' continues past the column '" + columnName //$NON-NLS-1$ //$NON-NLS-2$
                    + "', but that column's type has no nested members. " //$NON-NLS-1$
                    + "Bind the field to the column itself ({name:'dataPath', value:'" + headAttr //$NON-NLS-1$
                    + "." + columnName + "'})."; //$NON-NLS-1$ //$NON-NLS-2$
            case MEMBERS_HAVE_NO_HOME:
                return "'" + attrName + "' continues past the column '" + columnName //$NON-NLS-1$ //$NON-NLS-2$
                    + "', which holds an in-memory collection - but only a form ATTRIBUTE owns " //$NON-NLS-1$
                    + "columns, a column owns none, so nothing can be declared (or addressed) under " //$NON-NLS-1$
                    + "it. Bind the field to the column itself ({name:'dataPath', value:'" + headAttr //$NON-NLS-1$
                    + "." + columnName + "'}), or give the nested table its own form attribute " //$NON-NLS-1$ //$NON-NLS-2$
                    + "('...Attribute.<Name>' with a ValueTable type) and bind to ITS column."; //$NON-NLS-1$
            case MEMBERS_OUTSIDE_THIS_MODEL:
                return null;
            default:
                throw new IllegalStateException("unhandled nested addressing: " + addressing); //$NON-NLS-1$
        }
    }

    /**
     * The RESOLVED platform type names of the member's {@code valueType}, in whichever language the
     * platform answers, or an EMPTY list when it declares no value type at all. One reader for both
     * questions asked of a value type, so "is it a collection" and "is it terminal" can never be
     * answered off different chains.
     *
     * <p>A declared type that is not a {@code TypeItem} contributes an EMPTY name rather than being
     * skipped: it is a type the reader cannot identify, which must count as "not memberless" for the
     * caller that requires EVERY type to answer, and as "not a collection" for the one that requires
     * any.</p>
     *
     * @param member the form attribute or column to read
     * @return one entry per declared type, never {@code null} entries
     */
    private static List<String> valueTypeNames(EObject member)
    {
        List<String> names = new ArrayList<>();
        EStructuralFeature feature = member.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        if (feature == null || !(member.eGet(feature) instanceof EObject))
        {
            return names;
        }
        for (EObject type : referenceList((EObject)member.eGet(feature), "types")) //$NON-NLS-1$
        {
            if (!(type instanceof TypeItem))
            {
                names.add(""); //$NON-NLS-1$
                continue;
            }
            // The types of an attribute just retyped through MCP are platform PROXIES created by
            // IEObjectProvider, whose raw EMF `name` feature can still be null - reading it directly
            // would call a perfectly good ValueTable attribute "not a collection". McoreUtil is the
            // proxy-aware accessor the rest of the code uses for exactly this.
            String typeName = McoreUtil.getTypeName((TypeItem)type);
            if (typeName == null || typeName.isEmpty())
            {
                typeName = McoreUtil.getTypeNameRu((TypeItem)type);
            }
            names.add(typeName == null ? "" : typeName); //$NON-NLS-1$
        }
        return names;
    }

    /**
     * Configures the form {@code attribute} as a <b>dynamic list with a custom query</b>, fully
     * reflectively (no compile dependency on the form model). If the attribute is not already a dynamic
     * list it is turned into one: a {@code DynamicListExtInfo} is created, the {@code DynamicList} value
     * type is set, {@code autoFillAvailableFields} is turned on (so the platform derives the available
     * fields from the query - no DCS {@code <fields>} block is authored), and the attribute is marked as
     * the form's main attribute when the form has none yet. Then {@code queryText} and/or
     * {@code customQuery} are applied to the ext-info. A non-null {@code queryText} implies
     * {@code customQuery=true} unless {@code customQuery} is given explicitly. Runs inside the BM write
     * transaction opened by the caller (the {@code attribute} is the tx-bound member).
     *
     * @param formModel the tx-bound content form
     * @param attribute the form attribute to configure (must be a {@code FormAttribute})
     * @param queryText the custom query text, or {@code null} to leave it unchanged
     * @param customQuery the explicit custom-query flag, or {@code null} to default it from
     *            {@code queryText}
     * @param mainTableFqn the FQN of the object whose main table the list reads from (its
     *            {@code DbViewDef} is set as the list's {@code mainTable}), or {@code null} to leave it
     *            unchanged
     * @param config the configuration, to resolve {@code mainTableFqn}
     * @param version the platform version (to build the {@code DynamicList} value type)
     * @return the feature names actually set (for the success payload), in apply order
     */
    public static List<String> configureDynamicListQuery(EObject formModel, EObject attribute,
        String queryText, Boolean customQuery, String mainTableFqn, Configuration config, Version version)
    {
        List<String> applied = new ArrayList<>();

        EObject extInfo = singleReference(attribute, FEATURE_EXT_INFO);
        boolean alreadyDynamicList = isDynamicListAttribute(attribute);
        if (!alreadyDynamicList && queryText == null && mainTableFqn == null)
        {
            // Converting a plain attribute to a dynamic list needs a query or a main table, so a bare
            // 'customQuery' toggle on a not-yet-dynamic-list attribute would create an incomplete list.
            // Require the query text (or main table) up front. (Toggling 'customQuery' on an EXISTING
            // dynamic list keeps its stored query, so it is allowed.)
            throw new FormValidationException(ToolResult.error(
                "To create a dynamic list, provide a 'queryText' (the custom query), e.g. " //$NON-NLS-1$
                + "{name:'queryText', value:'SELECT Ref, Description AS Description FROM " //$NON-NLS-1$
                + "Catalog.Products'}. 'customQuery' alone only toggles an attribute that is already a " //$NON-NLS-1$
                + "dynamic list.").toJson()); //$NON-NLS-1$
        }
        boolean promotedToMain = false;
        if (!alreadyDynamicList)
        {
            boolean hadMainAttribute = hasMainAttribute(formModel);
            extInfo = convertPlainAttributeToDynamicList(formModel, attribute, version, applied);
            promotedToMain = !hadMainAttribute && isMainAttribute(attribute);
        }

        boolean effectiveCustomQuery = customQuery != null ? customQuery.booleanValue() : queryText != null;
        if (queryText != null)
        {
            setStringFeature(extInfo, FEATURE_QUERY_TEXT, queryText);
            applied.add(FEATURE_QUERY_TEXT);
        }
        if (customQuery != null || queryText != null)
        {
            setBooleanFeature(extInfo, FEATURE_CUSTOM_QUERY, effectiveCustomQuery);
            applied.add(FEATURE_CUSTOM_QUERY);
            if (effectiveCustomQuery)
            {
                // A custom query without auto-filled fields trips the platform field-binding checks; keep
                // auto-fill on whenever the query is custom so EDT derives the available fields.
                setBooleanFeature(extInfo, FEATURE_AUTO_FILL_AVAILABLE_FIELDS, true);
            }
        }
        if (mainTableFqn != null)
        {
            applyMainTable(extInfo, config, mainTableFqn, applied);
        }
        // This branch sets main itself, outside the property loop that syncs the form root - so it
        // asks here, but ONLY when it actually promoted the attribute. A query edit on a list that
        // was already dynamic writes no main flag, and the root node is not its business.
        if (promotedToMain)
        {
            syncFormExtInfo(formModel);
        }
        return applied;
    }

    /**
     * Turns a plain form attribute into a dynamic list: creates the {@code DynamicListExtInfo}, sets the
     * {@code DynamicList} value type, turns on {@code autoFillAvailableFields} and {@code dynamicDataRead}
     * (mirroring the designer's new-list defaults), and marks the attribute as the form's main one when the
     * form has none yet. Appends {@code "dynamicList"} to {@code applied} and returns the new ext-info.
     */
    private static EObject convertPlainAttributeToDynamicList(EObject formModel, EObject attribute,
        Version version, List<String> applied)
    {
        setExtInfoClassifier(formModel, attribute, ECLASS_DYNAMIC_LIST_EXT_INFO);
        EObject extInfo = singleReference(attribute, FEATURE_EXT_INFO);
        if (extInfo == null)
        {
            // Defence in depth: the caller answers this from dynamicListUnsupportedError BEFORE the
            // consent gate, so reaching it here means the metamodel changed under the transaction.
            throw new IllegalStateException(ERR_NO_DYNAMIC_LIST_CLASSIFIER);
        }
        EObject dynamicListType = MetadataTypeBuilder.dynamicListType(version);
        EStructuralFeature valueTypeFeature = attribute.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        if (dynamicListType == null || !(valueTypeFeature instanceof EReference))
        {
            // Refuse rather than half-convert: the ext-info classifier is already set, so returning
            // here would leave an attribute that carries a DynamicListExtInfo while its value type is
            // still the old one. The caller answers this from dynamicListTypeUnavailableError BEFORE
            // the consent gate; reaching it here rolls the transaction back (issue #295 review).
            throw new FormValidationException(dynamicListTypeUnavailableJson());
        }
        attribute.eSet(valueTypeFeature, dynamicListType);
        setBooleanFeature(extInfo, FEATURE_AUTO_FILL_AVAILABLE_FIELDS, true);
        // The designer turns on "dynamic data reading" for a new dynamic list (the model default is
        // false); mirror it so an MCP-created list matches a designer-created one.
        setBooleanFeature(extInfo, FEATURE_DYNAMIC_DATA_READ, true);
        if (!hasMainAttribute(formModel))
        {
            setBooleanFeature(attribute, FEATURE_MAIN, true);
        }
        applied.add("dynamicList"); //$NON-NLS-1$
        return extInfo;
    }

    // ---- the form-attribute <extInfo> that its VALUE TYPE decides -------------------------------
    //
    // Nine platform value types do not stand alone on a form attribute: each pairs with a concrete
    // FormAttributeExtInfo whose absence leaves the attribute half-built (issue #369). The pairing
    // below is a faithful copy of the platform's own ExtInfoManagementService.createAttributeExtInfo,
    // keyed by EClass NAME so this bundle still needs no compile-time form-model dependency.

    /** The {@code ValueListExtInfo} classifier - the only pairing that also seeds a nested type. */
    private static final String ECLASS_VALUE_LIST_EXT_INFO = "ValueListExtInfo"; //$NON-NLS-1$

    /** {@code ValueListExtInfo}'s own type feature: the type of the list's ITEMS. */
    private static final String FEATURE_ITEM_VALUE_TYPE = "itemValueType"; //$NON-NLS-1$

    /**
     * A form attribute's value-type CATEGORY &rarr; the concrete {@code FormAttributeExtInfo} classifier
     * the platform pairs with it, copied from {@code ExtInfoManagementService.createAttributeExtInfo}.
     * A category not listed here takes NO ext-info (a String / reference / composite attribute), which
     * is why the sync CLEARS a stale one rather than leaving it: the platform does the same.
     */
    private static final Map<String, String> ATTRIBUTE_EXT_INFO_BY_TYPE_CATEGORY =
        buildAttributeExtInfoMap();

    private static Map<String, String> buildAttributeExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put("DynamicList", ECLASS_DYNAMIC_LIST_EXT_INFO); //$NON-NLS-1$
        m.put("ValueList", ECLASS_VALUE_LIST_EXT_INFO); //$NON-NLS-1$
        m.put("Planner", "PlannerExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SpreadsheetDocument", "SpreadsheetDocumentExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("Chart", "ChartExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("Dendrogram", "DendrogramExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GanttChart", "GanttChartExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GeographicalSchema", "GeographicalSchemaExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // The platform TYPE is spelled GraphicalSchema, its ext-info EClass GraphicalScheme. Not a
        // typo on either side - the two spellings really do differ in the platform model.
        m.put("GraphicalSchema", "GraphicalSchemeExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(m);
    }

    /**
     * The classifier the platform pairs with this attribute's value type, or {@code null} when the
     * attribute takes none - which also covers a MULTI-typed attribute, whose category cannot be
     * read at all.
     */
    public static String attributeExtInfoClassifierNameFor(EObject attribute)
    {
        return ATTRIBUTE_EXT_INFO_BY_TYPE_CATEGORY.get(singleValueTypeCategory(attribute));
    }

    /**
     * Brings the form attribute's {@code <extInfo>} in line with the value type it now carries - the
     * step that turns a bare {@code valueType} set into the attribute the designer would have written
     * (issue #369). Mirrors {@code ExtInfoManagementService.setExtInfo(tx, attribute, type, version)}:
     * a SINGLE-typed attribute whose type category is one of the nine gets that category's ext-info,
     * anything else gets none, and an ext-info of the wrong EClass is replaced (a composite or
     * re-typed attribute must not keep the previous type's ext-info).
     *
     * <p>Only the ext-info OBJECT is written. The platform additionally attaches a nested BM top object
     * for seven of the nine (the Chart / GanttChart / Dendrogram / Planner / SpreadsheetDocument /
     * GeographicalSchema / GraphicalScheme the ext-info points at), but that object is BM-only: the
     * designer's own {@code .form} serializes those ext-infos EMPTY (verified against production
     * configurations), and EDT materializes the nested object lazily when the element is first edited.
     * Writing it here would add nothing to the file and would need four more model factories.</p>
     *
     * <p>A {@code FormAttributeColumn} carries a {@code valueType} but no {@code extInfo} feature, so
     * it is a no-op there - the caller may pass any form member.</p>
     *
     * @param formModel the editable content form (owns the form EPackage the classifier is created from)
     * @param attribute the form member whose value type has just been set, re-fetched inside the tx
     * @return the EClass name of the ext-info now on the attribute, or {@code null} when it carries none
     */
    public static String syncAttributeExtInfo(EObject formModel, EObject attribute)
    {
        EStructuralFeature extInfoFeature = attribute.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(extInfoFeature instanceof EReference) || extInfoFeature.isMany())
        {
            return null;
        }
        String classifier = ATTRIBUTE_EXT_INFO_BY_TYPE_CATEGORY.get(singleValueTypeCategory(attribute));
        EObject current = singleReference(attribute, FEATURE_EXT_INFO);
        if (classifier == null)
        {
            if (current != null)
            {
                attribute.eSet(extInfoFeature, null);
            }
            return null;
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            return classifier;
        }
        EObject created = replaceExtInfoClassifier(formModel, attribute, extInfoFeature, classifier);
        if (created == null)
        {
            return null;
        }
        if (ECLASS_VALUE_LIST_EXT_INFO.equals(classifier))
        {
            // The designer writes <itemValueType/> - an EMPTY TypeDescription, i.e. "items of any
            // type". Seeding it keeps the file byte-shaped like a designer-authored one and gives
            // modify_metadata a live holder to set the item type on later.
            ensureEmptyTypeDescription(created);
        }
        return created.eClass().getName();
    }

    /**
     * The MAIN attribute's value-type CATEGORY &rarr; the concrete {@code FormExtInfo} classifier the
     * platform pairs with the form ROOT. A category not listed here normally leaves the form without
     * a root ext-info; importer-only ambiguity is named alongside the map.
     *
     * <p>The platform decides this in THREE places that do not agree:
     * {@code ExtInfoManagementService.createFormExtInfo} (the main-attribute checkbox), the form
     * generators ({@code ItemFormContainGenerator} and its siblings, at form creation) and
     * {@code FormExtInfoXmlPartReader} (designer-XML import). This map is their UNION, because a
     * form on disk carries whichever of them wrote it - the DT load path re-derives nothing - and a
     * narrower map would delete a node a different writer legitimately produced. Chart-of-accounts
     * object forms are the case that proves it: only the generator and the importer map them.</p>
     */
    private static final Map<String, String> FORM_EXT_INFO_BY_TYPE_CATEGORY = buildFormExtInfoMap();

    // Deliberately absent: SpreadsheetDocument may still receive an importer node, while
    // InformationRegisterManager has no pairing from any writer.
    private static final Set<String> FORM_EXT_INFO_CATEGORIES_WITH_POSSIBLE_WRITER_NODE =
        Set.of("SpreadsheetDocument"); //$NON-NLS-1$

    private static Map<String, String> buildFormExtInfoMap()
    {
        Map<String, String> m = new HashMap<>();
        m.put("BusinessProcessObject", "BusinessProcesFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CatalogObject", "CatalogFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ChartOfCharacteristicTypesObject", //$NON-NLS-1$
            "ChartOfCharacteristicTypesFormExtInfo"); //$NON-NLS-1$
        m.put("ConstantsSet", "ConstantsFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("DocumentObject", "DocumentFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceCubeDimensionTableObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExchangePlanObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("DataProcessorObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("DynamicList", "DynamicListFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("InformationRegisterRecordManager", //$NON-NLS-1$
            "InformationRegisterManagerFormExtInfo"); //$NON-NLS-1$
        m.put("RecalculationRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("CalculationRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("InformationRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("AccountingRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("SequenceRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("AccumulationRegisterRecordSet", ECLASS_RECORD_SET_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ReportObject", "ReportFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("DataCompositionSettingsComposer", "SettingsComposerFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TaskObject", "TaskFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceTableObject", "TableObjectFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceTableRecordManager", "TableRecordFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalDataSourceCubeRecordManager", "CubeRecordFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // Kinds only the GENERATORS and the designer-XML importer produce; createFormExtInfo has no
        // case for them and would clear a correct node.
        m.put("ChartOfAccountsObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ChartOfCalculationTypesObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalDataProcessor", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalDataProcessorObject", ECLASS_OBJECT_FORM_EXT_INFO); //$NON-NLS-1$
        m.put("ExternalReport", "ReportFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ExternalReportObject", "ReportFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        // ... and one only the record-set generator produces, for a cube.
        m.put("ExternalDataSourceCubeRecordSet", "CubeRecordSetFormExtInfo"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(m);
    }

    private static final String ECLASS_OBJECT_FORM_EXT_INFO = "ObjectFormExtInfo"; //$NON-NLS-1$
    private static final String ECLASS_RECORD_SET_FORM_EXT_INFO = "RecordSetFormExtInfo"; //$NON-NLS-1$

    /**
     * Gives the form ROOT the ext-info its MAIN attribute calls for, mirroring the platform pair
     * {@code ExtInfoManagementService.setExtInfo(Form, FormAttribute, Version)} and
     * {@code resetExtInfo(Form, Version)}.
     *
     * <p>That node is what publishes a form's write and read events: without it a record form
     * refuses {@code BeforeWriteAtServer} outright, and no MCP property can supply it (issue #591).
     * The platform reaches the question from exactly ONE place - a write of the main-attribute flag
     * ({@code FormAttributeService.setMainAttribute}) - and answers it from the model alone: no main
     * attribute, or a category that maps to no kind, and the node is cleared, because
     * {@code isNeedUpdateExtInfo} returns true precisely when the new kind is {@code null}.</p>
     *
     * @param formModel the editable content form, re-fetched inside the tx
     * @return the EClass name of the ext-info now on the form root, or {@code null} when it carries none
     */
    public static String syncFormExtInfo(EObject formModel)
    {
        EStructuralFeature extInfoFeature = formModel.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(extInfoFeature instanceof EReference) || extInfoFeature.isMany())
        {
            return null;
        }
        EObject current = singleReference(formModel, FEATURE_EXT_INFO);
        // The kind the main attribute calls for: none when the form has no main attribute at all
        // (the platform's resetExtInfo) or when its category maps to nothing.
        String classifier = hasMainAttribute(formModel)
            ? FORM_EXT_INFO_BY_TYPE_CATEGORY.get(mainAttributeCategory(formModel)) : null;
        if (classifier == null)
        {
            if (current != null)
            {
                formModel.eSet(extInfoFeature, null);
            }
            return null;
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            return classifier;
        }
        EObject created =
            replaceExtInfoClassifier(formModel, formModel, extInfoFeature, classifier);
        if (created == null)
        {
            return null;
        }
        // A CHANGE of kind is not a reason to lose what the old node held - above all the event
        // handlers bound inside it.
        copySameFeatures(current, created);
        return created.eClass().getName();
    }

    /**
     * Brings a table's ext-info in line with its data-path pairing. An unreadable path preserves the
     * node; a readable pairing replaces or clears it exactly as the platform does.
     *
     * @param formModel the editable content form owning {@code table}
     * @param table the table whose data path has just been built
     * @return the EClass name of the ext-info now on the table, or {@code null} when it carries none
     */
    public static String syncTableExtInfo(EObject formModel, EObject table)
    {
        EStructuralFeature extInfoFeature = table.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(extInfoFeature instanceof EReference) || extInfoFeature.isMany())
        {
            return null;
        }
        EObject current = singleReference(table, FEATURE_EXT_INFO);
        ExtInfoRequirement requirement = extInfoRequirement(formModel, table);
        if (!requirement.readable())
        {
            return current == null ? null : current.eClass().getName();
        }
        String classifier = requirement.classifier();
        if (classifier == null)
        {
            if (current != null)
            {
                table.eSet(extInfoFeature, null);
            }
            return null;
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            return classifier;
        }
        EObject created = replaceExtInfoClassifier(formModel, table, extInfoFeature, classifier);
        return created == null ? null : created.eClass().getName();
    }

    /**
     * The type CATEGORY of the form's MAIN attribute, or {@code null} when the form has no main
     * attribute or its type is not single.
     *
     * <p>This is the one value {@link #syncFormExtInfo(EObject)} keys on. It is the FIRST main
     * attribute in list order, exactly what {@code FormUtil.getMainAttribute} answers; a form
     * carrying TWO of them is a state the platform reports as an error rather than resolves, so
     * {@link #demoteOtherMainAttributes(EObject, EObject)} keeps it from arising.</p>
     *
     * @param formModel the editable content form, on the tx-bound model
     * @return the category, or {@code null}
     */
    public static String mainAttributeCategory(EObject formModel)
    {
        for (EObject attr : referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (isMainAttribute(attr))
            {
                return singleValueTypeCategory(attr);
            }
        }
        return null;
    }

    /**
     * Whether writing {@code main} on this attribute would DELETE event handlers: the form root
     * carries an ext-info with bindings inside, and the kind it would be left with is none.
     *
     * <p>Following the platform ({@code resetExtInfo} clears the node unconditionally) costs
     * nothing when the node is empty or merely changes kind - a kind change carries the handlers
     * over. This is the one shape where it destroys something the caller did not name, so it is
     * the one the consent gate is asked about.</p>
     *
     * @param formModel the editable content form, on the tx-bound model
     * @param attribute the attribute whose main flag the request writes
     * @param mainAfter the value the request writes into that flag
     * @param categoryAfter the attribute's type category AFTER the batch - the same batch may
     *            retype it, and the model still holds the old one when this is asked
     * @param demotesOthers whether the batch takes the flag off every OTHER attribute, which it
     *            does as soon as it flags this one main at any point
     * @return {@code true} when the write would take bound handlers with the node
     */
    public static boolean clearsBoundFormExtInfo(EObject formModel, EObject attribute, // NOSONAR the decision needs all four; a parameter object would not make it clearer
        boolean mainAfter, String categoryAfter, boolean demotesOthers)
    {
        EObject current = singleReference(formModel, FEATURE_EXT_INFO);
        if (current == null || referenceList(current, KEY_HANDLERS).isEmpty())
        {
            return false;
        }
        if (mainAfter)
        {
            return !pairsWithACreatableKind(formModel, categoryAfter);
        }
        // With the others demoted the form is left with no main attribute at all, whatever it
        // carried before the batch.
        EObject deciding = demotesOthers ? null : otherMainAttribute(formModel, attribute);
        return deciding == null
            || !pairsWithACreatableKind(formModel, singleValueTypeCategory(deciding));
    }

    /**
     * Whether a category pairs with an ext-info kind THIS form model can actually create. The map
     * alone is not enough: on a platform whose form EPackage has no such EClass,
     * {@code replaceExtInfoClassifier} clears the slot rather than leave a stale node, so the
     * handlers go the same way as for a category that pairs with nothing.
     */
    private static boolean pairsWithACreatableKind(EObject formModel, String category)
    {
        String classifier = FORM_EXT_INFO_BY_TYPE_CATEGORY.get(category);
        return classifier != null && formEClass(formModel, classifier) != null;
    }

    /** The form's main attribute other than the given one, or {@code null} when there is none. */
    private static EObject otherMainAttribute(EObject formModel, EObject excluded)
    {
        for (EObject attr : referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (attr != excluded && isMainAttribute(attr))
            {
                return attr;
            }
        }
        return null;
    }

    /**
     * Clears {@code main} on every OTHER attribute of the form, mirroring
     * {@code FormAttributeService.setMainAttribute}, which demotes the previous main before it
     * flags the new one. A form may hold one main attribute or none - the platform reports two as
     * an error ({@code FormValidator.isMainFormAttributeOneOrNone}).
     *
     * <p>Called when the batch flags the attribute main AT ANY POINT, not when it is left main: a
     * batch of {@code [main=true, main=false]} promotes it and takes it back, and the platform's
     * two calls would have demoted the previous main on the way through.</p>
     *
     * @param formModel the editable content form, on the tx-bound model
     * @param promoted the attribute the batch flagged main
     * @return the names of the demoted attributes in list order, empty when there were none
     */
    public static List<String> demoteOtherMainAttributes(EObject formModel, EObject promoted)
    {
        List<EObject> attributes = referenceList(formModel, FEATURE_ATTRIBUTES);
        // Only a member of the form's OWN attribute list can be its main one: that is the list
        // FormUtil.getMainAttribute reads, so a flag on a nested column decides nothing.
        if (promoted == null || !attributes.contains(promoted))
        {
            return List.of();
        }
        List<String> demoted = new ArrayList<>();
        for (EObject attr : attributes)
        {
            if (attr == promoted || !isMainAttribute(attr))
            {
                continue;
            }
            setBooleanFeature(attr, FEATURE_MAIN, false);
            demoted.add(stringFeature(attr, FEATURE_NAME));
        }
        return demoted;
    }

    /** The features {@code ExtInfoManagementService} refuses to carry over. */
    private static final Set<String> EXT_INFO_FEATURES_NOT_CARRIED_OVER =
        Set.of("orientation"); //$NON-NLS-1$

    /**
     * Carries the old ext-info's data over to the new one, mirroring
     * {@code ExtInfoManagementService.copyDataOfSameFeatures}: every feature the two kinds share by
     * NAME and TYPE, that the old one actually set, minus the ones the platform skips.
     *
     * <p>For a form ROOT that is what keeps the event handlers bound inside the node when its KIND
     * changes - promoting a different main attribute must not silently discard them.</p>
     */
    private static void copySameFeatures(EObject source, EObject destination)
    {
        if (source == null || destination == null)
        {
            return;
        }
        EClass destinationClass = destination.eClass();
        for (EStructuralFeature feature : source.eClass().getEAllStructuralFeatures())
        {
            EStructuralFeature target = destinationClass.getEStructuralFeature(feature.getName());
            if (target == null || !feature.getEType().equals(target.getEType())
                || !source.eIsSet(feature)
                || EXT_INFO_FEATURES_NOT_CARRIED_OVER.contains(feature.getName()))
            {
                continue;
            }
            Object value = source.eGet(feature);
            // A containment list is COPIED before it is handed over: setting it moves the elements
            // out of the source, and the source list is what is being read.
            destination.eSet(target, value instanceof List<?> ? new ArrayList<>((List<?>)value) : value);
        }
    }

    /**
     * The English type CATEGORY of a SINGLE-typed member's value type (the name up to the first dot,
     * e.g. {@code CatalogRef} of {@code CatalogRef.Goods}), or {@code null} when the member declares no
     * type or more than one. Single-typed is the platform's own precondition: a composite attribute
     * takes no ext-info ({@code createAttributeExtInfo} returns null unless {@code types.size() == 1}).
     * The name is read through {@link McoreUtil#getTypeName}, which answers the ENGLISH name for a
     * platform PROXY as well as for a resolved type - so an attribute typed with the Russian spelling
     * classifies identically.
     */
    /**
     * The type CATEGORY a form member is typed with, or {@code null} when its type is not single.
     * The read-only counterpart of {@link #typeCategoryOf(Object)} for a member that already
     * carries its type.
     *
     * @param member the form member, on the tx-bound model
     * @return the category, or {@code null}
     */
    public static String valueTypeCategoryOf(EObject member)
    {
        return member == null ? null : singleValueTypeCategory(member);
    }

    /**
     * The category of a member's SINGLE value type ({@code DynamicList}, {@code String}, the head of
     * a qualified name), or {@code null} when the member does not carry exactly one type - which is
     * the difference between "this type takes no ext-info" and "the type cannot be read at all".
     *
     * @param member the form attribute or column to read
     * @return the type category, or {@code null} when the value type is absent or not single
     */
    public static String singleValueTypeCategory(EObject member)
    {
        EStructuralFeature feature = member.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        return feature == null ? null : typeCategoryOf(member.eGet(feature));
    }

    /**
     * The type CATEGORY a value-type description names - the part before the first dot - or
     * {@code null} when it does not name exactly one type.
     *
     * <p>Asked of the DESCRIPTION rather than of the member on purpose: a caller deciding what a
     * batch will leave behind holds the type it is about to write, not a model that has it yet.</p>
     *
     * @param valueType the {@code TypeDescription}, or anything else (answered {@code null})
     * @return the category, or {@code null}
     */
    public static String typeCategoryOf(Object valueType)
    {
        if (!(valueType instanceof EObject))
        {
            return null;
        }
        List<EObject> types = referenceList((EObject)valueType, "types"); //$NON-NLS-1$
        if (types.size() != 1 || !(types.get(0) instanceof TypeItem))
        {
            return null;
        }
        String name = McoreUtil.getTypeName((TypeItem)types.get(0));
        if (name == null || name.isEmpty())
        {
            return null;
        }
        int dot = name.indexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    /** Gives {@code holder}'s {@code itemValueType} a fresh empty {@code TypeDescription} if it has none. */
    private static void ensureEmptyTypeDescription(EObject holder)
    {
        EStructuralFeature feature = holder.eClass().getEStructuralFeature(FEATURE_ITEM_VALUE_TYPE);
        if (!(feature instanceof EReference) || holder.eGet(feature) instanceof EObject)
        {
            return;
        }
        holder.eSet(feature, McoreFactory.eINSTANCE.createTypeDescription());
    }

    /**
     * Resolves {@code mainTableFqn} to its {@code DbViewDef} and sets it as the dynamic list's
     * {@code mainTable} reference, appending {@code "mainTable"} to {@code applied}. Throws a
     * {@link FormValidationException} when the FQN cannot be resolved.
     */
    private static void applyMainTable(EObject extInfo, Configuration config, String mainTableFqn,
        List<String> applied)
    {
        EObject mainTable = resolveMainTableDbView(config, mainTableFqn);
        if (mainTable == null)
        {
            throw new FormValidationException(mainTableNotResolvedJson(mainTableFqn));
        }
        EStructuralFeature mainTableFeature = extInfo.eClass().getEStructuralFeature(FEATURE_MAIN_TABLE);
        if (mainTableFeature instanceof EReference)
        {
            extInfo.eSet(mainTableFeature, mainTable);
            applied.add(FEATURE_MAIN_TABLE);
        }
    }

    /**
     * The main-table refusal for {@code mainTableFqn}, or {@code null} when it resolves (or when no
     * main table was requested). Lets a caller answer an unresolvable FQN BEFORE it asks the consent
     * gate: {@link #applyMainTable} raises the very same wording from inside the write callback, which
     * is too late - a destructive prompt would be shown for a write that can never be applied, and a
     * denial would come back instead of this error (issue #295 review). Single owner of the wording;
     * must run inside a BM transaction, like the resolution it wraps.
     *
     * @param config the configuration to resolve against
     * @param mainTableFqn the requested main-table FQN, or {@code null} / empty when none was asked for
     * @return a ready JSON error, or {@code null} when nothing is wrong
     */
    public static String mainTableResolutionError(Configuration config, String mainTableFqn)
    {
        if (mainTableFqn == null || mainTableFqn.isEmpty()
            || resolveMainTableDbView(config, mainTableFqn) != null)
        {
            return null;
        }
        return mainTableNotResolvedJson(mainTableFqn);
    }

    /**
     * The refusal for a form model whose metamodel has no {@code DynamicListExtInfo} classifier, or
     * {@code null} when it has one. A pure metamodel lookup (nothing is created), so a caller can
     * answer it BEFORE the consent gate: {@link #convertPlainAttributeToDynamicList} otherwise raises
     * the same condition from inside the write, which is too late - it is decided by the form model,
     * never by the user's answer to a destructive prompt (issue #295 review).
     *
     * @param formModel the tx-bound form model
     * @return a ready JSON error, or {@code null} when a dynamic list can be built here
     */
    public static String dynamicListUnsupportedError(EObject formModel)
    {
        return formEClass(formModel, ECLASS_DYNAMIC_LIST_EXT_INFO) != null ? null
            : ToolResult.error(ERR_NO_DYNAMIC_LIST_CLASSIFIER).toJson();
    }

    /** Single wording: the form metamodel cannot represent a dynamic list at all. */
    private static final String ERR_NO_DYNAMIC_LIST_CLASSIFIER =
        "The form model does not expose a DynamicListExtInfo classifier."; //$NON-NLS-1$

    /**
     * The refusal for a platform version whose {@code DynamicList} value type cannot be built, or
     * {@code null} when it can. The conversion would otherwise set the ext-info classifier and then
     * fail on the value type - and it fails identically whatever the user answers, so the caller runs
     * this BEFORE the consent gate. {@link #convertPlainAttributeToDynamicList} raises the same
     * wording from inside the write (issue #295 review).
     *
     * @param version the platform version the type is built for, may be {@code null}
     * @return a ready JSON error, or {@code null} when the type resolves
     */
    public static String dynamicListTypeUnavailableError(Version version)
    {
        try
        {
            return MetadataTypeBuilder.dynamicListType(version) != null ? null
                : dynamicListTypeUnavailableJson();
        }
        catch (RuntimeException e) // NOSONAR createProxy THROWS for a name the provider does not know
        {
            // Documented behaviour of the platform provider (issue #262): an unknown type name raises
            // instead of answering null. A probe that propagated it would replace the deterministic
            // refusal with a generic failure - the very masking this pre-check exists to prevent.
            return dynamicListTypeUnavailableJson();
        }
    }

    /** Single wording of an unbuildable DynamicList value type, as a ready JSON error. */
    private static String dynamicListTypeUnavailableJson()
    {
        return ToolResult.error(
            "Cannot build the DynamicList value type for this platform version, so the attribute " //$NON-NLS-1$
                + "would be left half-converted (a dynamic-list ext-info on its old type). Nothing " //$NON-NLS-1$
                + "was changed.").toJson(); //$NON-NLS-1$
    }

    /** The single wording of an unresolvable dynamic-list main table, as a ready JSON error. */
    private static String mainTableNotResolvedJson(String mainTableFqn)
    {
        return ToolResult.error(
            "Cannot resolve the main table '" + mainTableFqn + "'. Pass the FQN of the object " //$NON-NLS-1$ //$NON-NLS-2$
                + "the list reads from, e.g. 'Catalog.Products' or 'Document.Order'.").toJson(); //$NON-NLS-1$
    }

    /**
     * Whether the form attribute is ALREADY a dynamic list. Public so a caller can tell a query
     * update on an existing list from a RETYPE of a plain (or collection-typed) attribute, which is
     * destructive and must be consented to first (issue #295 review). Call on the tx-bound model.
     *
     * @param attribute the form attribute to inspect
     * @return {@code true} when it already carries a dynamic-list ext-info
     */
    public static boolean isDynamicListAttribute(EObject attribute)
    {
        EObject extInfo = singleReference(attribute, FEATURE_EXT_INFO);
        return extInfo != null && ECLASS_DYNAMIC_LIST_EXT_INFO.equals(extInfo.eClass().getName());
    }

    /**
     * Whether a form member is flagged as the form's main data source ({@code main = true}).
     * Answers {@code false} for anything without that flag, an item or a column included.
     *
     * @param attribute the form member to inspect, on the tx-bound model
     * @return {@code true} only for the attribute the form reads its data through
     */
    public static boolean isMainAttribute(EObject attribute)
    {
        EStructuralFeature mainFeature = attribute.eClass().getEStructuralFeature(FEATURE_MAIN);
        return mainFeature != null && Boolean.TRUE.equals(attribute.eGet(mainFeature));
    }

    /**
     * Resolves an object FQN (e.g. {@code "Document.Order"}) to the {@code DbViewDef} of its MAIN table -
     * the value a dynamic list's {@code mainTable} reference holds. Reflective (no compile dependency on
     * the dbview model): {@code MdObject.dbViewDefs} -> the typed {@code *DbViewDefs} container ->
     * {@code mainView}. Returns {@code null} when the object, its db-view container, or the main view
     * cannot be resolved (e.g. derived data not yet computed). Must run inside the BM transaction so the
     * resolved DbViewDef is the project's canonical one.
     */
    private static EObject resolveMainTableDbView(Configuration config, String fqn)
    {
        if (config == null)
        {
            return null;
        }
        MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(config, fqn);
        if (node == null || node.object == null)
        {
            return null;
        }
        EObject md = node.object;
        EStructuralFeature dbViewDefsFeature = md.eClass().getEStructuralFeature("dbViewDefs"); //$NON-NLS-1$
        if (dbViewDefsFeature == null || !(md.eGet(dbViewDefsFeature) instanceof EObject))
        {
            return null;
        }
        EObject dbViewDefs = (EObject)md.eGet(dbViewDefsFeature);
        EStructuralFeature mainViewFeature = dbViewDefs.eClass().getEStructuralFeature("mainView"); //$NON-NLS-1$
        if (mainViewFeature == null)
        {
            return null;
        }
        Object mainView = dbViewDefs.eGet(mainViewFeature);
        return mainView instanceof EObject ? (EObject)mainView : null;
    }

    /** Whether the form already has an attribute flagged as its main data source. */
    private static boolean hasMainAttribute(EObject formModel)
    {
        for (EObject attr : referenceList(formModel, FEATURE_ATTRIBUTES))
        {
            if (isMainAttribute(attr))
            {
                return true;
            }
        }
        return false;
    }

    private static String createCommand(EObject formModel, String name, String titleLanguage,
        String title, String[] createdKind)
    {
        if (findByName(referenceList(formModel, FEATURE_FORM_COMMANDS), name) != null)
        {
            return "Form command already exists: " + name; //$NON-NLS-1$
        }
        EObject cmd = createFromFeatureType(formModel, FEATURE_FORM_COMMANDS);
        if (cmd == null)
        {
            throw modelLacks("Cannot create a form command for this form model."); //$NON-NLS-1$
        }
        setStringFeature(cmd, FEATURE_NAME, name);
        setIntFeature(cmd, FEATURE_ID, nextCommandId(formModel));
        // The platform factory's defaults: use=AdjustableBoolean(common) and currentRowUse=Auto -
        // without them the exported command is unusable.
        setAdjustableBooleanFeature(cmd, FEATURE_USE);
        setEnumFeature(cmd, "currentRowUse", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        applyTitle(cmd, titleLanguage, title);
        addToList(formModel, FEATURE_FORM_COMMANDS, cmd);
        recordKind(cmd, createdKind);
        return null;
    }

    private static String createItem(EObject formModel, Kind kind, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String groupTypeLiteral, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        if (findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = containerFor(formModel, parentName);
        if (container == null)
        {
            return parentNotFound(parentName);
        }
        String invalid = validatePlacement(kind, container, parentName);
        if (invalid != null)
        {
            return invalid;
        }
        String classifier = kind == Kind.GROUP ? ECLASS_FORM_GROUP : ECLASS_DECORATION;
        EObject item = createFromClassifier(formModel, classifier);
        if (item == null)
        {
            throw modelLacks("Cannot create a form " + classifier + " for this form model."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // An explicit group type ({name:'type', value:'Popup'}) is validated against the model's
        // ManagedFormGroupType literals (case-insensitive); the container default applies otherwise.
        String requestedType = null;
        if (kind == Kind.GROUP && groupTypeLiteral != null && !groupTypeLiteral.isEmpty())
        {
            requestedType = resolveEnumLiteral(item, FEATURE_TYPE, groupTypeLiteral);
            if (requestedType == null)
            {
                return "Unknown group type '" + groupTypeLiteral + "'. Allowed group types: " //$NON-NLS-1$ //$NON-NLS-2$
                    + enumLiteralsOf(item, FEATURE_TYPE) + "."; //$NON-NLS-1$
            }
        }
        setStringFeature(item, FEATURE_NAME, name);
        applyVisibleDefaults(item);
        setIntFeature(item, FEATURE_ID, nextItemId(formModel));
        if (kind == Kind.DECORATION)
        {
            setBooleanFeature(item, KEY_AUTO_MAX_WIDTH, true);
            setBooleanFeature(item, KEY_AUTO_MAX_HEIGHT, true);
        }
        initManagedItem(formModel, item, kind, container, requestedType);
        applyTitle(item, titleLanguage, title);
        addToList(container, FEATURE_ITEMS, item);
        // The designer's auto-children: a decoration carries a context menu + an extended tooltip,
        // a group only the tooltip (FormObjectFactory.newDecoration / newFormGroup).
        addAutoChildren(formModel, item, kind == Kind.DECORATION, russianAutoNames);
        recordKind(item, createdKind);
        return null;
    }

    // ---- move / reorder -------------------------------------------------------------------------

    /** Position spec prefixes (the integer / {@code first} / {@code last} forms have no prefix). */
    private static final String POS_FIRST = "first"; //$NON-NLS-1$
    private static final String POS_LAST = "last"; //$NON-NLS-1$
    private static final String POS_BEFORE = "before:"; //$NON-NLS-1$
    private static final String POS_AFTER = "after:"; //$NON-NLS-1$

    /**
     * Moves an EXISTING visual form item under a new parent container (the form root for a blank
     * {@code parentName}, the auto command bar for the {@code AutoCommandBar} token, a named item
     * otherwise), appending it at the end - the position-less variant of
     * {@link #moveItem(EObject, EObject, String, String, String)}.
     *
     * @return {@code null} on success, or a human-readable error message
     */
    public static String moveItem(EObject formModel, EObject item, String parentName)
    {
        return moveItem(formModel, item, parentName, null, null);
    }

    /**
     * Moves an EXISTING visual form item under a new parent container and/or to a new position among
     * the destination's children. The parent resolves like a create ({@code containerFor}): the form
     * root for a blank {@code parentName} OR the form's own name ({@code formName}), the auto command
     * bar for the {@code AutoCommandBar} token, a named container otherwise - with the same placement
     * validation a create applies. A button's type is re-derived when it crosses a command-bar
     * boundary (CommandBarButton &harr; UsualButton). The designer's auto-children (tooltips /
     * context menus / command bars) are not movable. The {@code position} spec ({@code first} /
     * {@code last} / {@code before:&lt;name&gt;} / {@code after:&lt;name&gt;} / a 0-based FINAL
     * integer index, see {@link #resolveMovePosition}) picks the insertion index; {@code null}
     * appends at the end. Must run inside a BM write transaction on the tx-bound form model.
     *
     * @return {@code null} on success, or a human-readable error message (a malformed position spec
     *     THROWS a {@code RuntimeException} carrying the user-facing message instead)
     */
    public static String moveItem(EObject formModel, EObject item, String parentName, String position,
        String formName)
    {
        boolean toRoot = parentName == null || parentName.isEmpty()
            || (formName != null && parentName.equalsIgnoreCase(formName));
        EObject container = toRoot ? formModel : containerFor(formModel, parentName);
        if (container == null)
        {
            return parentNotFound(parentName);
        }
        return moveItemInto(formModel, item, container,
            toRoot ? "the form root" : parentName, position); //$NON-NLS-1$
    }

    /**
     * Resolves the moved item BY NAME - rejecting an AMBIGUOUS name (more than one match anywhere in
     * the form-item tree) instead of silently moving the first match - then delegates to the
     * container-resolving move. This is the {@code modify_metadata} entry point and implements its
     * 'parent' contract: {@code null} keeps the CURRENT container (a pure reorder); blank or the
     * form's own name means the form ROOT; anything else resolves like a create parent (a group /
     * table / {@code AutoCommandBar} / ...).
     *
     * @param formModel the editable form content model (tx-bound)
     * @param itemName the programmatic name of the item to move
     * @param targetParent the destination container name; blank or equal to {@code formName} means
     *     the form root; {@code null} keeps the item in its current container (reorder in place)
     * @param position the destination position spec, or {@code null} to append at the end
     * @param formName the MD-form Name (matching it as {@code targetParent} means the form root)
     * @return a human-readable description of where the item ended up (e.g. {@code "group 'Main' at
     *     index 1"})
     * @throws RuntimeException with a user-facing message on any rejection (the calling write lambda
     *     rolls back with no partial mutation)
     */
    public static String moveItem(EObject formModel, String itemName, String targetParent,
        String position, String formName)
    {
        EObject item = findUniqueItem(formModel, itemName);
        if (item == null)
        {
            throw Refusals.argument("Form item not found: '" + itemName //$NON-NLS-1$
                + "'. Use get_metadata_details on the form to inspect its items."); //$NON-NLS-1$
        }
        return moveResolvedItem(formModel, item, itemName, targetParent, position, formName);
    }

    /**
     * Moves an ALREADY-RESOLVED form item - the entry point for an FQN-addressed move, whose item must
     * come from {@link #resolveUniqueFormMember} so the address's KIND is verified (issue #343). The
     * by-name {@link #moveItem(EObject, String, String, String, String)} above is the kind-UNCHECKED
     * primitive and must not be used to serve a caller-supplied FQN.
     *
     * @param formModel the editable form content model (tx-bound)
     * @param item the item to move, already resolved on {@code formModel}
     * @param itemName the item's programmatic name (for the error messages)
     * @param targetParent the destination container name; blank or equal to {@code formName} means
     *     the form root; {@code null} keeps the item in its current container (reorder in place)
     * @param position the destination position spec, or {@code null} to append at the end
     * @param formName the MD-form Name (matching it as {@code targetParent} means the form root)
     * @return a human-readable description of where the item ended up
     * @throws RuntimeException with a user-facing message on any rejection
     */
    public static String moveResolvedItem(EObject formModel, EObject item, String itemName,
        String targetParent, String position, String formName) // NOSONAR signature is inherent: the resolved item AND its name are both needed (the name only for the messages)
    {
        String err;
        if (targetParent == null)
        {
            // Reorder in place: the destination is the item's CURRENT container.
            EObject container = item.eContainer();
            if (container == null)
            {
                // Both raises here are refusals from OUR validation, so they are marked and log
                // at INFO without a stack; an unmarked failure keeps its ERROR and its stack.
                throw Refusals.state("Form item '" + itemName //$NON-NLS-1$
                    + "' has no parent container and cannot be moved."); //$NON-NLS-1$
            }
            err = moveItemInto(formModel, item, container, containerLabel(formModel, container),
                position);
        }
        else
        {
            err = moveItem(formModel, item, targetParent, position, formName);
        }
        if (err != null)
        {
            // A refusal: the move core RAISES a model failure (modelLacks) and only RETURNS a
            // caller refusal, so a returned string is always the caller being told no.
            throw Refusals.argument(err);
        }
        return destinationOf(formModel, item);
    }

    /**
     * The shared move core: validates the item and the destination (the designer-parity guards a
     * create applies), resolves the insertion index, performs the containment move and re-derives a
     * button's type. ALL validation precedes the first mutation, so an error leaves the model
     * untouched (and the surrounding BM transaction rolls back clean).
     */
    @SuppressWarnings("unchecked")
    private static String moveItemInto(EObject formModel, EObject item, EObject container, // NOSONAR reflective/form or transport god-method; further extraction deferred (reflective code)
        String parentLabel, String position)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            // Split from the instance check below: OUR constant not resolving is model drift, and
            // folding it into the refusal would report a platform break as the caller's mistake.
            throw modelLacks("The form model does not expose a " + ECLASS_FORM_ITEM //$NON-NLS-1$
                + " classifier."); //$NON-NLS-1$
        }
        if (!((EClass)formItem).isInstance(item))
        {
            return "Only a visual form item (field / button / group / decoration / table) can be " //$NON-NLS-1$
                + "moved; '" + item.eClass().getName() //$NON-NLS-1$
                + "' is not one. Attributes and commands have no visual parent."; //$NON-NLS-1$
        }
        if (item.eContainmentFeature() == null
            || !FEATURE_ITEMS.equals(item.eContainmentFeature().getName()))
        {
            return "'" + stringFeature(item, FEATURE_NAME) + "' is a designer auto-child (" //$NON-NLS-1$ //$NON-NLS-2$
                + item.eClass().getName() + ") and cannot be moved."; //$NON-NLS-1$
        }
        if (container == item)
        {
            return "An item cannot become its own parent."; //$NON-NLS-1$
        }
        for (EObject ancestor = container; ancestor != null; ancestor = ancestor.eContainer())
        {
            if (ancestor == item)
            {
                return "Cannot move '" + stringFeature(item, FEATURE_NAME) //$NON-NLS-1$
                    + "' into its own contained item '" + parentLabel //$NON-NLS-1$
                    + "': an item cannot be moved into itself or its own descendant."; //$NON-NLS-1$
            }
        }
        Kind kind = kindForEClass(item.eClass().getName());
        if (kind != null)
        {
            String invalid = validatePlacement(kind, container, parentLabel);
            if (invalid != null)
            {
                return invalid;
            }
        }
        EStructuralFeature itemsFeature = container.eClass().getEStructuralFeature(FEATURE_ITEMS);
        if (!(itemsFeature instanceof EReference) || !itemsFeature.isMany())
        {
            if (container == formModel || isOrInherits(container.eClass(), ECLASS_FORM_ITEM_CONTAINER))
            {
                // The root and every declared item container always carry the list: the model's shape.
                throw modelLacks("The form model's " + container.eClass().getName() + "." + FEATURE_ITEMS //$NON-NLS-1$ //$NON-NLS-2$
                    + " is not an item list."); //$NON-NLS-1$
            }
            return "The parent '" + parentLabel + "' (" + container.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
                + ") cannot hold nested items."; //$NON-NLS-1$
        }
        EList<EObject> destItems = (EList<EObject>)container.eGet(itemsFeature);
        // Resolve the index BEFORE any mutation (a bad position spec throws and leaves the model
        // untouched). The sibling names EXCLUDE the moved item, so the integer index is the desired
        // FINAL 0-based position in both the reorder-in-place and the cross-container case.
        List<String> destNames = new ArrayList<>(destItems.size());
        for (EObject sibling : destItems)
        {
            if (sibling != item)
            {
                destNames.add(stringFeature(sibling, FEATURE_NAME));
            }
        }
        int index = resolveMovePosition(position, destNames, stringFeature(item, FEATURE_NAME));
        EList<EObject> sourceItems =
            (EList<EObject>)item.eContainer().eGet(item.eContainmentFeature());
        sourceItems.remove(item);
        if (index < 0 || index > destItems.size())
        {
            index = destItems.size();
        }
        destItems.add(index, item);
        if (ELEM_BUTTON.equals(item.eClass().getName()))
        {
            setEnumFeature(item, FEATURE_TYPE,
                isCommandBarContext(container) ? "CommandBarButton" : "UsualButton"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /**
     * Resolves a requested {@code position} into a 0-based insertion index in a destination list whose
     * sibling names are {@code destNames} (already EXCLUDING the moved item). The {@code first} /
     * {@code last} / {@code before:<name>} / {@code after:<name>} forms are name-relative; a plain
     * integer is the desired FINAL index as-is. Pure (no model dependency) so it is unit-testable.
     *
     * @param position the position spec, or {@code null} / blank / {@code last} for the end
     * @param destNames the destination sibling names in order (without the moved item)
     * @param movedName the moved item's name (a {@code before:}/{@code after:} reference to it is rejected)
     * @return the 0-based insertion index
     * @throws RuntimeException with a user-facing message on a malformed spec or unknown sibling
     */
    public static int resolveMovePosition(String position, List<String> destNames, String movedName)
    {
        if (position == null || position.isEmpty() || POS_LAST.equalsIgnoreCase(position))
        {
            return destNames.size();
        }
        if (POS_FIRST.equalsIgnoreCase(position))
        {
            return 0;
        }
        String lower = position.toLowerCase(Locale.ROOT);
        if (lower.startsWith(POS_BEFORE))
        {
            return indexOfSibling(destNames, position.substring(POS_BEFORE.length()).trim(), movedName);
        }
        if (lower.startsWith(POS_AFTER))
        {
            return indexOfSibling(destNames, position.substring(POS_AFTER.length()).trim(), movedName) + 1;
        }
        Integer idx = JsonUtils.parseIntegralInt(position);
        if (idx == null)
        {
            throw Refusals.argument("Invalid position '" + position //$NON-NLS-1$
                + "'. Expected an integer index, 'first', 'last', 'before:<name>' or 'after:<name>'."); //$NON-NLS-1$
        }
        if (idx.intValue() < 0)
        {
            throw Refusals.argument("Invalid position index '" + JsonUtils.canonicalIntegerText(position) //$NON-NLS-1$
                + "': must be zero or positive."); //$NON-NLS-1$
        }
        return idx.intValue();
    }

    /** The 0-based index of {@code sibling} in {@code destNames} (case-insensitive), or throws. */
    private static int indexOfSibling(List<String> destNames, String sibling, String movedName)
    {
        if (sibling.isEmpty())
        {
            throw Refusals.argument("Position reference is missing a sibling name " //$NON-NLS-1$
                + "(use 'before:<name>' or 'after:<name>')."); //$NON-NLS-1$
        }
        if (sibling.equalsIgnoreCase(movedName))
        {
            throw Refusals.argument("Position cannot reference the moved item itself: '" //$NON-NLS-1$
                + sibling + "'."); //$NON-NLS-1$
        }
        for (int i = 0; i < destNames.size(); i++)
        {
            if (sibling.equalsIgnoreCase(destNames.get(i)))
            {
                return i;
            }
        }
        throw Refusals.argument("Sibling '" + sibling //$NON-NLS-1$
            + "' not found in the destination container."); //$NON-NLS-1$
    }

    /** Where the item now lives, for the move result: the container label + the final 0-based index. */
    @SuppressWarnings("unchecked")
    private static String destinationOf(EObject formModel, EObject item)
    {
        EObject container = item.eContainer();
        int index = ((EList<EObject>)container.eGet(item.eContainmentFeature())).indexOf(item);
        return containerLabel(formModel, container) + " at index " + index; //$NON-NLS-1$
    }

    /** "the form root" / "group 'X'" / "'X' (AutoCommandBar)" - the user-facing container label. */
    private static String containerLabel(EObject formModel, EObject container)
    {
        if (container == formModel)
        {
            return "the form root"; //$NON-NLS-1$
        }
        if (ECLASS_FORM_GROUP.equals(container.eClass().getName()))
        {
            return "group '" + stringFeature(container, FEATURE_NAME) + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "'" + stringFeature(container, FEATURE_NAME) + "' (" + container.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$
            + ")"; //$NON-NLS-1$
    }

    /**
     * Finds a form item by name anywhere in the form-item tree (the same persisted-containment walk
     * {@code findItem} uses: items, command bars, context menus, tooltips), REJECTING an ambiguous
     * name (more than one match) with a clear error rather than silently picking the first match.
     * Returns the unique match, or {@code null} when none exists.
     */
    private static EObject findUniqueItem(EObject formModel, String name)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            return null;
        }
        List<EObject> matches = new ArrayList<>();
        collectItemsByName(formModel, name, (EClass)formItem, matches);
        if (matches.size() > 1)
        {
            throw Refusals.argument("Form item name '" + name //$NON-NLS-1$
                + "' is ambiguous (it matches more than one item)."); //$NON-NLS-1$
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    /**
     * Collects every {@code FormItem} in the AUTHORED tree whose name matches (case-insensitive),
     * over the same persisted-containment walk (and for the same reasons) as {@link #findItemIn} -
     * so the ambiguity verdict is passed on exactly the items the by-name search can return.
     */
    private static void collectItemsByName(EObject container, String name, EClass formItem,
        List<EObject> out)
    {
        Deque<EObject> pending = new ArrayDeque<>();
        pushFormItems(container, formItem, pending);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            if (name.equalsIgnoreCase(stringFeature(item, FEATURE_NAME)))
            {
                out.add(item);
            }
            pushFormItems(item, formItem, pending);
        }
    }

    /** The placement-rule {@link Kind} for a concrete item EClass name, or {@code null} when none. */
    private static Kind kindForEClass(String eClassName)
    {
        if (ELEM_BUTTON.equals(eClassName))
        {
            return Kind.BUTTON;
        }
        if (ECLASS_DECORATION.equals(eClassName))
        {
            return Kind.DECORATION;
        }
        return null;
    }

    /** Resolves a requested EEnum literal case-insensitively to its canonical form, or {@code null}. */
    private static String resolveEnumLiteral(EObject owner, String featureName, String requested)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute)
            || !(((EAttribute)feature).getEAttributeType() instanceof EEnum))
        {
            // The platform model's shape, not the caller's literal: raise it, never refuse it.
            throw modelLacks("The form model's " + owner.eClass().getName() + "." + featureName //$NON-NLS-1$ //$NON-NLS-2$
                + " is not an enum attribute."); //$NON-NLS-1$
        }
        for (EEnumLiteral literal : ((EEnum)((EAttribute)feature).getEAttributeType()).getELiterals())
        {
            if (literal.getLiteral().equalsIgnoreCase(requested))
            {
                return literal.getLiteral();
            }
        }
        return null;
    }

    /** A comma-separated list of an EEnum attribute's literals (for the unknown-literal advisory). */
    static String enumLiteralsOf(EObject owner, String featureName)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute)
            || !(((EAttribute)feature).getEAttributeType() instanceof EEnum))
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        for (EEnumLiteral literal : ((EEnum)((EAttribute)feature).getEAttributeType()).getELiterals())
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(literal.getLiteral());
        }
        return sb.toString();
    }

    /** A validated path, containing no live data-tree object or cross-transaction model reference. */
    public static final class DataPathPlan
    {
        private final String path;
        private final TableBinding tableBinding;
        private final String error;

        private DataPathPlan(String path, TableBinding tableBinding, String error)
        {
            this.path = path;
            this.tableBinding = tableBinding;
            this.error = error;
        }

        /** @return an actionable refusal, or null when the path can be applied */
        public String error()
        {
            return error;
        }
    }

    /** The one binding predicate for create and modify; legacy collection/list/object rules stay here. */
    private static DataPathPlan planDataPath(EObject formModel, Kind kind, String path)
    {
        if (path == null || path.isBlank())
        {
            return new DataPathPlan(path, null, kind == Kind.TABLE
                ? "A table needs a 'dataPath' property naming its row source (e.g. 'Object.Goods')." //$NON-NLS-1$
                : "A form field needs a 'dataPath' property naming the form attribute it shows " //$NON-NLS-1$
                    + "(e.g. {name:'dataPath', value:'Price'})."); //$NON-NLS-1$
        }
        List<String> segments = Arrays.asList(path.split("\\.", -1)); //$NON-NLS-1$
        if (segments.stream().anyMatch(String::isBlank))
        {
            return new DataPathPlan(path, null, "dataPath '" + path //$NON-NLS-1$
                + "' has an empty segment. Supply a dot-separated path from a form attribute."); //$NON-NLS-1$
        }
        TableBinding binding = kind == Kind.TABLE ? tableBindingOf(formModel, path) : null;
        String error = kind == Kind.TABLE ? tableBindingError(binding, path) : fieldDataPathError(formModel, path);
        if (error != null)
        {
            return new DataPathPlan(path, binding, error);
        }
        EObject head = findByName(referenceList(formModel, FEATURE_ATTRIBUTES), segments.get(0));
        boolean platformPath = segments.size() > 1 && head != null && !hasCollectionValueType(head)
            && !isDynamicListAttribute(head) && !isMainAttribute(head);
        if (!platformPath)
        {
            return new DataPathPlan(path, binding, null);
        }
        if (!(formModel instanceof Form))
        {
            return new DataPathPlan(path, binding, "Cannot resolve dataPath '" + path //$NON-NLS-1$
                + "': EDT's form model is not ready. A nested path outside a dynamic list, collection " //$NON-NLS-1$
                + "or main object attribute needs EDT's data tree; retry when the model is ready."); //$NON-NLS-1$
        }
        return platformDataPath((Form)formModel, kind, path, segments);
    }

    private static DataPathPlan platformDataPath(Form form, Kind kind, String path, List<String> segments)
    {
        try
        {
            IDataSourceInfoAssociationService dataSources = dataSourcesSource.get();
            if (dataSources == null)
            {
                throw new IllegalStateException("service unavailable"); //$NON-NLS-1$
            }
            DataPath query = FormFactory.eINSTANCE.createDataPath();
            query.getSegments().addAll(segments);
            PropertyInfo info = dataSources.findPropertyInfo(form, query);
            if (info == null)
            {
                DataPath prefix = FormFactory.eINSTANCE.createDataPath();
                for (String segment : segments)
                {
                    prefix.getSegments().add(segment);
                    if (dataSources.findPropertyInfo(form, prefix) == null)
                    {
                        return new DataPathPlan(path, null, "dataPath '" + path //$NON-NLS-1$
                            + "' does not resolve in EDT's data tree; first unresolved segment '" //$NON-NLS-1$
                            + segment + "'. Choose a path offered by EDT for this form attribute."); //$NON-NLS-1$
                    }
                }
                throw new IllegalStateException("the data tree changed while resolving the path"); //$NON-NLS-1$
            }
            if (kind == Kind.TABLE && !PropertyInfoUtil.isTable(info))
            {
                return new DataPathPlan(path, null, "dataPath '" + path //$NON-NLS-1$
                    + "' resolves in EDT, but is not a table row source. Bind the table to a collection " //$NON-NLS-1$
                    + "and add its properties as Fields under that table."); //$NON-NLS-1$
            }
            AbstractDataPath english = info.getDataPath(ScriptVariant.ENGLISH);
            if (english == null || english.getSegments().size() != segments.size())
            {
                throw new IllegalStateException("EDT did not provide the path's English segments"); //$NON-NLS-1$
            }
            List<String> canonical = withRequestedIndices(english.getSegments(), segments);
            TableBinding binding = kind == Kind.TABLE
                ? (info.getSource() instanceof BasicTabularSection ? TableBinding.TABULAR_SECTION
                    : TableBinding.PLATFORM_COLLECTION) : null;
            return new DataPathPlan(String.join(".", canonical), binding, null); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            throw modelLacks("Cannot resolve dataPath '" + path //$NON-NLS-1$
                + "': EDT's IDataSourceInfoAssociationService or form data tree is not ready. " //$NON-NLS-1$
                + "Retry when the form model and service are ready. " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * The English segments EDT resolved, with each requested row-index suffix kept: PropertyInfo
     * builds names without runtime indices ({@code ConditionalAppearance[0]}).
     */
    static List<String> withRequestedIndices(List<String> english, List<String> requested)
    {
        List<String> canonical = new ArrayList<>(english);
        for (int i = 0; i < requested.size() && i < canonical.size(); i++)
        {
            int bracket = requested.get(i).indexOf('[');
            if (bracket >= 0)
            {
                canonical.set(i, canonical.get(i) + requested.get(i).substring(bracket));
            }
        }
        return canonical;
    }

    /** Validate a Field/Table rebind inside the same transaction that will apply it. */
    public static DataPathPlan planDataPathChange(EObject formModel, EObject item, String path)
    {
        Kind kind = addressableKind(item);
        if (kind != Kind.FIELD && kind != Kind.TABLE)
        {
            return new DataPathPlan(path, null, "'dataPath' is assignable only on a Field/Table FQN. " //$NON-NLS-1$
                + "Use get_metadata_details to find the field or table to rebind."); //$NON-NLS-1$
        }
        DataPathPlan plan = planDataPath(formModel, kind, path);
        if (plan.error != null || kind != Kind.TABLE
            || sameDataPath(singleReference(item, "dataPath"), Arrays.asList(plan.path.split("\\.")))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return plan;
        }
        if (!referenceList(item, FEATURE_ITEMS).isEmpty())
        {
            return new DataPathPlan(path, null, "Table '" + FormStructureReader.nameOf(item) //$NON-NLS-1$
                + "' has existing columns/items. Remove them with delete_metadata first, then set " //$NON-NLS-1$
                + "its dataPath; each old column would otherwise keep its previous binding."); //$NON-NLS-1$
        }
        if (singleReference(item, FEATURE_EXT_INFO) != null)
        {
            return new DataPathPlan(path, null, "Table '" + FormStructureReader.nameOf(item) //$NON-NLS-1$
                + "' has binding-specific extInfo. Delete it with delete_metadata and recreate it " //$NON-NLS-1$
                + "with create_metadata using the new dataPath so its binding configuration is rebuilt."); //$NON-NLS-1$
        }
        return plan;
    }

    /** Apply a plan in the write transaction; preserve dynamic-list UseAlways registration. */
    public static void applyDataPathChange(EObject formModel, EObject item, DataPathPlan plan)
    {
        if (plan.error != null)
        {
            throw new IllegalArgumentException(plan.error);
        }
        List<String> previous = new ArrayList<>(segmentsOf(singleReference(item, "dataPath"))); //$NON-NLS-1$
        buildDataPath(formModel, item, plan.path);
        // Same pruning as removeFormMember: the old path's UseAlways registration goes once no
        // authored item is bound to it any more.
        removeUnusedDynamicListUseAlwaysPath(formModel, previous);
        if (addressableKind(item) == Kind.TABLE)
        {
            syncTableExtInfo(formModel, item);
        }
    }

    /** Form-local field rules, shared by the binding planner and therefore by create and modify. */
    private static String fieldDataPathError(EObject formModel, String attrName)
    {
        // The field binds to a form attribute by name. A DOTTED path binds to a SUB-attribute of the
        // head form attribute, and WHICH head it is decides what the tail may name:
        //   - a COLLECTION attribute (ValueTable / ValueTree, e.g. "Rows.Price"): the tail must name // NOSONAR explanatory prose, not commented-out code
        //     one of ITS columns - the only sub-name such an attribute has, so it is checkable here, // NOSONAR explanatory prose, not commented-out code
        //     and so is what may follow that column (see NestedAddressing); // NOSONAR explanatory prose, not commented-out code
        //   - a dynamic-list attribute (e.g. "List.Number"): the tail is one of its query fields // NOSONAR explanatory prose, not commented-out code
        //     (auto-filled by EDT - not a model attribute), so it is NOT checkable here; // NOSONAR explanatory prose, not commented-out code
        //   - the form's MAIN object attribute (e.g. "Object.Number"): the tail is a sub-attribute of // NOSONAR explanatory prose, not commented-out code
        //     the object TYPE, likewise outside this model. // NOSONAR explanatory prose, not commented-out code
        // The collection case is decided FIRST and on its own: it used to hang off "neither a list nor
        // main", so a collection attribute that also carried main=true (a generated Object attribute
        // retyped to ValueTable) took the main shortcut and had its columns validated by nobody - any
        // tail was accepted and the field bound to nothing (issue #295 review).
        int dot = attrName.indexOf('.');
        String headAttr = dot > 0 ? attrName.substring(0, dot) : attrName;
        EObject boundAttribute = findByName(referenceList(formModel, FEATURE_ATTRIBUTES), headAttr);
        if (boundAttribute == null)
        {
            return "Form attribute '" + headAttr + "' not found - create it first, then bind the field " //$NON-NLS-1$ //$NON-NLS-2$
                + "to it (so the data path resolves)."; //$NON-NLS-1$
        }
        if (dot > 0)
        {
            // Only the FIRST tail segment is checked - it is the column. Anything deeper walks INTO
            // that column's own type ('Rows.Product.Description' through a reference column), which
            // this model cannot resolve; taking the whole tail as one column name refused those paths
            // outright (issue #295 review).
            String tail = attrName.substring(dot + 1);
            int nextDot = tail.indexOf('.');
            String columnName = nextDot > 0 ? tail.substring(0, nextDot) : tail;
            if (hasCollectionValueType(boundAttribute))
            {
                EObject column = findByName(referenceList(boundAttribute, FEATURE_COLUMNS), columnName);
                // A path that CONTINUES past the column ('Rows.Price.Amount') walks into the column's
                // own type, and what it may find there is THREE-valued, not two - which is why the
                // decision is delegated to NestedAddressing rather than to one predicate here:
                //   - the type carries no members at all (String, UUID, ...): nothing to resolve; // NOSONAR explanatory prose, not commented-out code
                //   - the type is an in-memory COLLECTION: its members would be columns, and the form // NOSONAR explanatory prose, not commented-out code
                //     metamodel gives a COLUMN no `columns` of its own, so they can never be declared; // NOSONAR explanatory prose, not commented-out code
                //   - anything else (a reference, a composite carrying one, a not-yet-typed column): // NOSONAR explanatory prose, not commented-out code
                //     its members live in metadata this writer cannot read, so the path is allowed. // NOSONAR explanatory prose, not commented-out code
                // Reading "not terminal" as "allowed" collapsed the middle case into the last one and
                // accepted 'Rows.Nested.Price' whenever the column existed (issue #295 review).
                if (column != null && nextDot > 0)
                {
                    String nestedErr = nestedAddressingError(nestedAddressingOf(column), attrName,
                        headAttr, columnName);
                    if (nestedErr != null)
                    {
                        return nestedErr;
                    }
                }
                if (column == null)
                {
                    return "Form attribute '" + headAttr + "' has no column '" + columnName //$NON-NLS-1$ //$NON-NLS-2$
                        + "'. Create it first with create_metadata on '...Attribute." + headAttr //$NON-NLS-1$
                        + ".Column." + columnName + "', then bind the field to it."; //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
        }
        return null;
    }

    /** A FormField bound to a form attribute via its dataPath (a generic InputField the user can refine). */
    private static String createField(EObject formModel, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String attrName, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        DataPathPlan pathPlan = planDataPath(formModel, Kind.FIELD, attrName);
        if (pathPlan.error != null)
        {
            return pathPlan.error;
        }
        attrName = pathPlan.path;
        if (findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = containerFor(formModel, parentName);
        if (container == null)
        {
            return parentNotFound(parentName);
        }
        EObject item = createFromClassifier(formModel, ECLASS_FORM_FIELD);
        if (item == null)
        {
            throw modelLacks("Cannot create a form field for this form model."); //$NON-NLS-1$
        }
        setStringFeature(item, FEATURE_NAME, name);
        applyVisibleDefaults(item);
        setIntFeature(item, FEATURE_ID, nextItemId(formModel));
        // dataPath: a contained DataPath whose segments are the DOT-SPLIT parts of attrName, so the
        // validator resolves it segment by segment - a plain attribute ("Price" -> ["Price"]) and a
        // dynamic-list column ("List.Number" -> ["List", "Number"]) alike. A single dotted segment
        // would be read as one object name and flagged form-data-path. (objects is transient - the
        // form's derived data recomputes it.)
        buildDataPath(formModel, item, attrName);
        // Pure-model default field type (InputField + a fresh InputFieldExtInfo), as the platform's
        // own factory does before the value type is known.
        setEnumFeature(item, FEATURE_TYPE, "InputField"); //$NON-NLS-1$
        setExtInfoClassifier(formModel, item, ECLASS_INPUT_FIELD_EXT_INFO);
        // The designer's new-field defaults (FormObjectFactory.newFormField / newInputFieldExtInfo); // NOSONAR explanatory comment, not commented-out code
        // the booleans default to false in the model, so without them a created field renders with
        // no table header/footer, no wrap and a read-only text box. 'Auto'-valued enums are the
        // model defaults (literal 0) and stay unset, like the XMI omits them.
        setBooleanFeature(item, "showInHeader", true); //$NON-NLS-1$
        setBooleanFeature(item, "showInFooter", true); //$NON-NLS-1$
        setEnumFeature(item, "headerHorizontalAlign", "Left"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, FEATURE_EDIT_MODE, "Enter"); //$NON-NLS-1$
        EObject extInfo = singleReference(item, FEATURE_EXT_INFO);
        if (extInfo != null)
        {
            setBooleanFeature(extInfo, KEY_AUTO_MAX_WIDTH, true);
            setBooleanFeature(extInfo, KEY_AUTO_MAX_HEIGHT, true);
            setBooleanFeature(extInfo, "wrap", true); //$NON-NLS-1$
            setBooleanFeature(extInfo, "chooseType", true); //$NON-NLS-1$
            setBooleanFeature(extInfo, "typeDomainEnabled", true); //$NON-NLS-1$
            setBooleanFeature(extInfo, "textEdit", true); //$NON-NLS-1$
        }
        applyTitle(item, titleLanguage, title);
        addToList(container, FEATURE_ITEMS, item);
        // A field carries both designer auto-children (context menu + extended tooltip).
        addAutoChildren(formModel, item, true, russianAutoNames);
        recordKind(item, createdKind);
        return null;
    }

    /**
     * Creates a {@code form:Table} bound to a tabular section, mirroring what the designer builds when
     * a tabular section is dropped on a form: the Table (dataPath {@code Object.<TabularSection>}), its
     * own command bar / context menu / extended tooltip, the table scalar defaults, and one column per
     * given tabular-section attribute (plus the standard {@code LineNumber} column). The column names
     * come from the metadata-aware caller (the form model alone cannot enumerate them); an empty list
     * yields a column-less table the caller can fill later.
     *
     * @param dataPath the tabular-section data path, e.g. {@code Object.Goods}
     * @param columnAttributeNames the tabular-section attribute names to materialize as input columns
     * @return {@code null} on success, or a human-readable error message
     */
    public static String createTable(EObject formModel, String name, String parentName, String dataPath, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        List<String> columnAttributeNames, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        DataPathPlan pathPlan = planDataPath(formModel, Kind.TABLE, dataPath);
        if (pathPlan.error != null)
        {
            return pathPlan.error;
        }
        dataPath = pathPlan.path;
        TableBinding binding = pathPlan.tableBinding;
        if (findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = containerFor(formModel, parentName);
        if (container == null)
        {
            return parentNotFound(parentName);
        }
        EObject table = createFromClassifier(formModel, ECLASS_TABLE);
        if (table == null)
        {
            throw modelLacks("Cannot create a form table for this form model."); //$NON-NLS-1$
        }
        setStringFeature(table, FEATURE_NAME, name);
        applyVisibleDefaults(table);
        setIntFeature(table, FEATURE_ID, nextItemId(formModel));
        buildDataPath(formModel, table, dataPath);
        syncTableExtInfo(formModel, table);
        setEnumFeature(table, "titleLocation", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        applyTableDefaults(table);
        setUndefinedRowFilter(table);
        // The designer's table carries a title = its own name (hidden by titleLocation=None); use the
        // caller's explicit title when given, otherwise default to the table name. BOTH go under
        // titleLanguage: deriving the locale from the SCRIPT VARIANT instead ("ru"/"en") wrote the
        // generated title under a code the configuration may not declare - e.g. "en" in an en_CA-only
        // configuration - where nothing ever displays it (issue #298). The caller resolves that
        // locale from the configuration and passes it here even when it supplies no title.
        applyTitle(table, titleLanguage, title != null && !title.isEmpty() ? title : name);
        addToList(container, FEATURE_ITEMS, table);
        // The table's own command bar carries a NORMAL id (only the form-root bar uses the -1 sentinel).
        addTableAutoCommandBar(formModel, table, russianAutoNames);
        // The designer auto-children every visual item carries: a context menu + an extended tooltip.
        addAutoChildren(formModel, table, true, russianAutoNames);
        // The three table "additions" the designer adds: a search string, a view status and a search
        // control (each with its own auto-children + extInfo, sourced from the table).
        addTableAddition(formModel, table, FEATURE_SEARCH_STRING_ADDITION,
            russianAutoNames ? RU_SUFFIX_SEARCH_STRING : SUFFIX_SEARCH_STRING, null,
            "SearchStringAdditionExtInfo", russianAutoNames); //$NON-NLS-1$
        addTableAddition(formModel, table, FEATURE_VIEW_STATUS_ADDITION,
            russianAutoNames ? RU_SUFFIX_VIEW_STATUS : SUFFIX_VIEW_STATUS,
            "ViewStatusAddition", "ViewStatusAdditionExtInfo", russianAutoNames); //$NON-NLS-1$ //$NON-NLS-2$
        addTableAddition(formModel, table, FEATURE_SEARCH_CONTROL_ADDITION,
            russianAutoNames ? RU_SUFFIX_SEARCH_CONTROL : SUFFIX_SEARCH_CONTROL,
            "SearchControlAddition", "SearchControlAdditionExtInfo", russianAutoNames); //$NON-NLS-1$ //$NON-NLS-2$
        // Auto-columns, dispatched on the SAME named binding the refusal above used - every case is
        // handled, so none can inherit another's behaviour.
        switch (binding)
        {
            case COLLECTION_ATTRIBUTE:
                // The columns come from the ATTRIBUTE itself: the form model knows them and the
                // metadata-aware caller cannot, since no tabular section stands behind such a table.
                // No LineNumber either - an in-memory collection has no such field, so the path would
                // resolve to nothing (issue #295).
                for (EObject column : referenceList(
                    findByName(referenceList(formModel, FEATURE_ATTRIBUTES), dataPath), FEATURE_COLUMNS))
                {
                    String columnName = stringFeature(column, FEATURE_NAME);
                    if (columnName != null && !columnName.isEmpty())
                    {
                        buildColumnField(formModel, table, name + columnName,
                            dataPath + "." + columnName, russianAutoNames); //$NON-NLS-1$
                    }
                }
                break;
            case PLATFORM_COLLECTION:
                // EDT owns these columns; the caller adds each desired one as a Field under the table.
                break;
            case DYNAMIC_LIST_ATTRIBUTE:
                // A dynamic list's columns are its QUERY fields, which EDT auto-fills - the form model
                // knows none of them, and a list has no LineNumber field either. So the table is
                // created empty and the caller outputs the fields it wants with a dotted dataPath
                // ('List.Ref'). Generating a LineNumber here wrote a column addressing nothing.
                break;
            case TABULAR_SECTION:
            default:
                // The designer's tabular-section table: the standard LineNumber column, then one input
                // column per TS attribute the metadata-aware caller resolved.
                String lineNumber = russianAutoNames ? RU_LINE_NUMBER : EN_LINE_NUMBER;
                buildColumnField(formModel, table, name + lineNumber, dataPath + "." + lineNumber, //$NON-NLS-1$
                    russianAutoNames);
                if (columnAttributeNames != null)
                {
                    for (String attr : columnAttributeNames)
                    {
                        buildColumnField(formModel, table, name + attr, dataPath + "." + attr, //$NON-NLS-1$
                            russianAutoNames);
                    }
                }
                break;
        }
        recordKind(table, createdKind);
        return null;
    }

    /**
     * Sets a contained {@code DataPath} whose {@code segments} are the dot-split parts of
     * {@code pathString} (e.g. {@code Object.Goods.Product} -> three segments). The validator resolves
     * the path segment by segment (the {@code Object} attribute -> its type -> the {@code Goods}
     * tabular section -> {@code Product}); a single dotted segment would be read as one object name and
     * flagged {@code form-data-path}. The on-disk serializer re-joins the segments with dots, so this
     * stays byte-identical to a designer-built path.
     */
    private static void buildDataPath(EObject formModel, EObject item, String pathString)
    {
        EStructuralFeature dpFeat = item.eClass().getEStructuralFeature("dataPath"); //$NON-NLS-1$
        if (dpFeat instanceof EReference)
        {
            EObject dataPath = newDataPath(formModel, Arrays.asList(pathString.split("\\."))); //$NON-NLS-1$
            if (dataPath != null)
            {
                item.eSet(dpFeat, dataPath);
                registerDynamicListUseAlwaysPath(formModel, dataPath);
            }
        }
    }

    /** Shared segment builder for item bindings and additional-column table paths. */
    @SuppressWarnings("unchecked")
    static EObject newDataPath(EObject formModel, List<String> segments)
    {
        EObject dataPath = createFromClassifier(formModel, "DataPath"); //$NON-NLS-1$
        if (dataPath != null)
        {
            EStructuralFeature feature = dataPath.eClass().getEStructuralFeature("segments"); //$NON-NLS-1$
            if (feature != null && dataPath.eGet(feature) instanceof EList<?>)
            {
                EList<String> target = (EList<String>)dataPath.eGet(feature);
                segments.stream().filter(segment -> !segment.isEmpty()).forEach(target::add);
            }
        }
        return dataPath;
    }

    /**
     * Registers a copy of a dynamic-list column path on its root form attribute. Dynamic-list
     * columns default to unchecked UseAlways, so the platform represents UseAlways=true by putting
     * the path in {@code notDefaultUseAlwaysAttributes}. The item and registration deliberately keep
     * the same caller-supplied segment spelling.
     */
    @SuppressWarnings("unchecked")
    private static void registerDynamicListUseAlwaysPath(EObject formModel, EObject dataPath)
    {
        List<String> segments = segmentsOf(dataPath);
        if (segments.size() < 2)
        {
            return;
        }
        EObject attribute = findByName(referenceList(formModel, FEATURE_ATTRIBUTES), segments.get(0));
        if (attribute == null || !isDynamicListAttribute(attribute))
        {
            return;
        }
        EStructuralFeature registrationsFeature =
            attribute.eClass().getEStructuralFeature(FEATURE_NOT_DEFAULT_USE_ALWAYS_ATTRIBUTES);
        if (!(registrationsFeature instanceof EReference) || !registrationsFeature.isMany()
            || !(attribute.eGet(registrationsFeature) instanceof EList<?>))
        {
            return;
        }
        EList<EObject> registrations = (EList<EObject>)attribute.eGet(registrationsFeature);
        for (EObject registered : registrations)
        {
            if (sameDataPath(registered, segments))
            {
                return;
            }
        }
        registrations.add(EcoreUtil.copy(dataPath));
    }

    /** The string segments stored on a DataPath, copied out so they survive containment changes. */
    @SuppressWarnings("unchecked")
    private static List<String> segmentsOf(EObject dataPath)
    {
        if (dataPath == null)
        {
            return Collections.emptyList();
        }
        EStructuralFeature segmentsFeature = dataPath.eClass().getEStructuralFeature("segments"); //$NON-NLS-1$
        if (segmentsFeature == null || !(dataPath.eGet(segmentsFeature) instanceof List<?>))
        {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        for (Object segment : (List<Object>)dataPath.eGet(segmentsFeature))
        {
            if (segment instanceof String)
            {
                result.add((String)segment);
            }
        }
        return result;
    }

    /** Address equality is case-insensitive; persisted EDT PathKey values still need canonical spelling. */
    private static boolean sameDataPath(EObject dataPath, List<String> expectedSegments)
    {
        List<String> actualSegments = segmentsOf(dataPath);
        if (actualSegments.size() != expectedSegments.size())
        {
            return false;
        }
        for (int i = 0; i < actualSegments.size(); i++)
        {
            if (!actualSegments.get(i).equalsIgnoreCase(expectedSegments.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Removes a resolved form member and prunes any dynamic-list UseAlways registrations that only
     * the removed item subtree referenced. This is the symmetric delete path for registrations made
     * by {@link #buildDataPath}; paths still referenced by another authored item are retained.
     *
     * @param formModel the editable form content model
     * @param target the resolved member to remove
     */
    public static void removeFormMember(EObject formModel, EObject target)
    {
        List<List<String>> removedPaths = itemDataPaths(target);
        EcoreUtil.remove(target);
        for (List<String> path : removedPaths)
        {
            removeUnusedDynamicListUseAlwaysPath(formModel, path);
        }
    }

    /** Collects the bound paths on a target FormItem and every authored FormItem below it. */
    private static List<List<String>> itemDataPaths(EObject target)
    {
        EClassifier formItem = target != null && target.eClass().getEPackage() != null
            ? target.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM) : null;
        if (!(formItem instanceof EClass) || !((EClass)formItem).isInstance(target))
        {
            return Collections.emptyList();
        }
        List<List<String>> paths = new ArrayList<>();
        Deque<EObject> pending = new ArrayDeque<>();
        pending.push(target);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            List<String> path = segmentsOf(singleReference(item, "dataPath")); //$NON-NLS-1$
            if (path.size() >= 2 && !containsDataPath(paths, path))
            {
                paths.add(path);
            }
            pushFormItems(item, (EClass)formItem, pending);
        }
        return paths;
    }

    private static boolean containsDataPath(List<List<String>> paths, List<String> expected)
    {
        for (List<String> path : paths)
        {
            if (sameSegments(path, expected))
            {
                return true;
            }
        }
        return false;
    }

    private static boolean sameSegments(List<String> actual, List<String> expected)
    {
        if (actual.size() != expected.size())
        {
            return false;
        }
        for (int i = 0; i < actual.size(); i++)
        {
            if (!actual.get(i).equalsIgnoreCase(expected.get(i)))
            {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static void removeUnusedDynamicListUseAlwaysPath(EObject formModel, List<String> path)
    {
        EObject attribute = path.size() >= 2
            ? findByName(referenceList(formModel, FEATURE_ATTRIBUTES), path.get(0)) : null;
        if (attribute == null || !isDynamicListAttribute(attribute) || formReferencesDataPath(formModel, path))
        {
            return;
        }
        EStructuralFeature registrationsFeature =
            attribute.eClass().getEStructuralFeature(FEATURE_NOT_DEFAULT_USE_ALWAYS_ATTRIBUTES);
        if (!(registrationsFeature instanceof EReference) || !registrationsFeature.isMany()
            || !(attribute.eGet(registrationsFeature) instanceof EList<?>))
        {
            return;
        }
        EList<EObject> registrations = (EList<EObject>)attribute.eGet(registrationsFeature);
        for (int i = registrations.size() - 1; i >= 0; i--)
        {
            if (sameDataPath(registrations.get(i), path))
            {
                registrations.remove(i);
            }
        }
    }

    /** Whether any remaining authored form item references the path. */
    private static boolean formReferencesDataPath(EObject formModel, List<String> path)
    {
        return itemBoundTo(formModel, path) != null;
    }

    /**
     * The first authored form item bound to {@code path} in any language of its binding (see
     * {@link #bindsAnySpelling}).
     *
     * @param formModel the form content model
     * @param path the data path segments
     * @return the item, or {@code null} when no item is bound to the path
     */
    public static EObject itemBoundTo(EObject formModel, List<String> path)
    {
        List<List<String>> spellings = Collections.singletonList(path);
        return itemBoundTo(formModel, dataPath -> bindsAnySpelling(dataPath, spellings));
    }

    /**
     * Whether an ITEM's binding names one of {@code spellings}: a legacy multi-language path in every
     * language it stores, not only the active one; segments compare case-insensitively. A stored
     * use-always registration is read by its active language instead, as EDT reads it.
     *
     * @param dataPath the item's data path object, may be {@code null}
     * @param spellings the path's spellings
     * @return whether the binding names the path
     */
    @SuppressWarnings("unchecked")
    public static boolean bindsAnySpelling(EObject dataPath, List<List<String>> spellings)
    {
        if (dataPath == null)
        {
            return false;
        }
        EStructuralFeature languages = dataPath.eClass().getEStructuralFeature("paths"); //$NON-NLS-1$
        if (languages instanceof EReference && languages.isMany() && dataPath.eGet(languages) instanceof List<?>)
        {
            for (Object language : (List<Object>)dataPath.eGet(languages))
            {
                if (language instanceof EObject && bindsAnySpelling((EObject)language, spellings))
                {
                    return true;
                }
            }
            return false;
        }
        for (List<String> spelling : spellings)
        {
            if (sameDataPath(dataPath, spelling))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The first authored form item whose {@code dataPath} satisfies {@code boundTo}.
     *
     * @param formModel the form content model
     * @param boundTo tests an item's data path object (never {@code null})
     * @return the item, or {@code null} when no item's path qualifies
     */
    public static EObject itemBoundTo(EObject formModel, Predicate<EObject> boundTo)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            return null;
        }
        Deque<EObject> pending = new ArrayDeque<>();
        pushFormItems(formModel, (EClass)formItem, pending);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            EObject dataPath = singleReference(item, "dataPath"); //$NON-NLS-1$
            if (dataPath != null && boundTo.test(dataPath))
            {
                return item;
            }
            pushFormItems(item, (EClass)formItem, pending);
        }
        return null;
    }

    /**
     * Builds one table column: an {@code InputField} {@code FormField} bound to {@code columnDataPath},
     * with the designer column defaults ({@code InputFieldExtInfo} + flags) and the auto-children, added
     * to the table. The designer makes every tabular-section column - including the row-number column -
     * an input field.
     */
    private static void buildColumnField(EObject formModel, EObject table, String name,
        String columnDataPath, boolean russianAutoNames)
    {
        EObject column = createFromClassifier(formModel, ECLASS_FORM_FIELD);
        if (column == null)
        {
            return;
        }
        setStringFeature(column, FEATURE_NAME, uniqueChildName(formModel, name, "")); //$NON-NLS-1$
        applyVisibleDefaults(column);
        setIntFeature(column, FEATURE_ID, nextItemId(formModel));
        buildDataPath(formModel, column, columnDataPath);
        setEnumFeature(column, FEATURE_TYPE, "InputField"); //$NON-NLS-1$
        setBooleanFeature(column, "showInHeader", true); //$NON-NLS-1$
        setBooleanFeature(column, "showInFooter", true); //$NON-NLS-1$
        setEnumFeature(column, "headerHorizontalAlign", "Left"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(column, FEATURE_EDIT_MODE, "EnterOnInput"); //$NON-NLS-1$
        setExtInfoClassifier(formModel, column, ECLASS_INPUT_FIELD_EXT_INFO);
        EObject extInfo = singleReference(column, FEATURE_EXT_INFO);
        if (extInfo != null)
        {
            setBooleanFeature(extInfo, KEY_AUTO_MAX_WIDTH, true);
            setBooleanFeature(extInfo, KEY_AUTO_MAX_HEIGHT, true);
            setBooleanFeature(extInfo, "wrap", true); //$NON-NLS-1$
            setBooleanFeature(extInfo, "chooseType", true); //$NON-NLS-1$
            setBooleanFeature(extInfo, "typeDomainEnabled", true); //$NON-NLS-1$
            setBooleanFeature(extInfo, "textEdit", true); //$NON-NLS-1$
        }
        addToList(table, FEATURE_ITEMS, column);
        addAutoChildren(formModel, column, true, russianAutoNames);
    }

    /** The table's own predefined command bar: a NORMAL id, autoFill, left align, script-variant named. */
    private static void addTableAutoCommandBar(EObject formModel, EObject table, boolean russianAutoNames)
    {
        EStructuralFeature barFeat = table.eClass().getEStructuralFeature(FEATURE_AUTO_COMMAND_BAR);
        EObject bar = createFromClassifier(formModel, ECLASS_AUTO_COMMAND_BAR);
        if (bar == null || !(barFeat instanceof EReference) || barFeat.isMany())
        {
            return;
        }
        setStringFeature(bar, FEATURE_NAME, uniqueChildName(formModel, stringFeature(table, FEATURE_NAME),
            russianAutoNames ? RU_SUFFIX_COMMAND_BAR : SUFFIX_COMMAND_BAR));
        setBooleanFeature(bar, FEATURE_AUTO_FILL, true);
        setEnumFeature(bar, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
        table.eSet(barFeat, bar);
        setIntFeature(bar, FEATURE_ID, nextItemId(formModel));
    }

    /**
     * Adds one table "addition" (a {@code searchStringAddition} / {@code viewStatusAddition} /
     * {@code searchControlAddition} - the search box, view-status line and search control the designer
     * puts on a table). Named {@code <table><suffix>}, sourced from the table, carries its own extInfo
     * and the auto-children (extended tooltip + context menu). A no-op when the feature is absent.
     */
    private static void addTableAddition(EObject formModel, EObject table, String featureName,
        String suffix, String typeLiteral, String extInfoClassifier, boolean russianAutoNames)
    {
        EStructuralFeature feat = table.eClass().getEStructuralFeature(featureName);
        if (!(feat instanceof EReference) || feat.isMany() || !(feat.getEType() instanceof EClass))
        {
            return;
        }
        EObject addition = createFromClassifier(formModel, feat.getEType().getName());
        if (addition == null)
        {
            return;
        }
        // The table additions (search string / view status / search control) must be ENABLED to render
        // active rather than grey/read-only. The designer keeps these additions at visible=false /
        // userVisible=null (they are table chrome, shown regardless of 'visible') but enabled=true; the MCP
        // build path otherwise leaves enabled at its un-set default (false), which is exactly the grey
        // symptom. Set ONLY enabled here, so the rest of the addition matches the designer byte-for-byte.
        setBooleanFeature(addition, FEATURE_ENABLED, true);
        String tableName = stringFeature(table, FEATURE_NAME);
        setStringFeature(addition, FEATURE_NAME, uniqueChildName(formModel, tableName, suffix));
        if (typeLiteral != null)
        {
            setEnumFeature(addition, FEATURE_TYPE, typeLiteral);
        }
        // 'source' is an AdditionSource reference - the table the addition searches (serialized as the
        // table name); the Table itself is the source.
        EStructuralFeature srcFeat = addition.eClass().getEStructuralFeature(FEATURE_SOURCE);
        if (srcFeat instanceof EReference)
        {
            addition.eSet(srcFeat, table);
        }
        setExtInfoClassifier(formModel, addition, extInfoClassifier);
        EObject extInfo = singleReference(addition, FEATURE_EXT_INFO);
        if (extInfo != null)
        {
            setBooleanFeature(extInfo, KEY_AUTO_MAX_WIDTH, true);
        }
        table.eSet(feat, addition);
        setIntFeature(addition, FEATURE_ID, nextItemId(formModel));
        addAutoChildren(formModel, addition, true, russianAutoNames);
    }

    /** The designer's table scalar defaults (FormObjectFactory.newTable): selection, lines, scrollbars. */
    private static void applyTableDefaults(EObject table)
    {
        setBooleanFeature(table, "changeRowSet", true); //$NON-NLS-1$
        setBooleanFeature(table, "changeRowOrder", true); //$NON-NLS-1$
        setBooleanFeature(table, KEY_AUTO_MAX_WIDTH, true);
        setBooleanFeature(table, KEY_AUTO_MAX_HEIGHT, true);
        setBooleanFeature(table, "autoMaxRowsCount", true); //$NON-NLS-1$
        setEnumFeature(table, "selectionMode", "MultiRow"); //$NON-NLS-1$ //$NON-NLS-2$
        setBooleanFeature(table, "header", true); //$NON-NLS-1$
        setIntFeature(table, "headerHeight", 1); //$NON-NLS-1$
        setIntFeature(table, "footerHeight", 1); //$NON-NLS-1$
        setEnumFeature(table, "horizontalScrollBar", "AutoUse"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(table, "verticalScrollBar", "AutoUse"); //$NON-NLS-1$ //$NON-NLS-2$
        setBooleanFeature(table, "horizontalLines", true); //$NON-NLS-1$
        setBooleanFeature(table, "verticalLines", true); //$NON-NLS-1$
        setEnumFeature(table, "representation", "HierarchicalList"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(table, "searchOnInput", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(table, "initialListView", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setBooleanFeature(table, "horizontalStretch", true); //$NON-NLS-1$
        setBooleanFeature(table, "verticalStretch", true); //$NON-NLS-1$
        setEnumFeature(table, "fileDragMode", "AsFileRef"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Sets the table's {@code rowFilter} to an mcore {@code UndefinedValue} - the explicit "no filter"
     * the designer serializes ({@code <rowFilter xsi:type="core:UndefinedValue"/>}). The classifier is
     * resolved from the mcore package by nsURI (no compile-time mcore dependency). No-op when the
     * feature or package is unavailable.
     */
    private static void setUndefinedRowFilter(EObject table)
    {
        EStructuralFeature feat = table.eClass().getEStructuralFeature("rowFilter"); //$NON-NLS-1$
        if (!(feat instanceof EReference))
        {
            return;
        }
        EPackage mcore = EPackage.Registry.INSTANCE.getEPackage(MCORE_PACKAGE_NS_URI);
        EClassifier undefined = mcore != null ? mcore.getEClassifier("UndefinedValue") : null; //$NON-NLS-1$
        if (undefined instanceof EClass)
        {
            table.eSet(feat, mcore.getEFactoryInstance().create((EClass)undefined));
        }
    }

    /** A Button bound to a custom or platform-standard form command. */
    private static String createButton(EObject formModel, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String cmdName, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        if (cmdName == null || cmdName.isEmpty())
        {
            return "A form button needs a 'command' property naming the form command it runs " //$NON-NLS-1$
                + "(e.g. {name:'command', value:'Refresh'})."; //$NON-NLS-1$
        }
        if (findItem(formModel, name) != null)
        {
            return ERR_ITEM_EXISTS + name;
        }
        EObject container = containerFor(formModel, parentName);
        if (container == null)
        {
            return parentNotFound(parentName);
        }
        String invalid = validatePlacement(Kind.BUTTON, container, parentName);
        if (invalid != null)
        {
            return invalid;
        }
        String ambiguous = formPrefixAmbiguity(formModel, container, cmdName);
        if (ambiguous != null)
        {
            return ambiguous;
        }
        EObject command = resolveButtonCommand(formModel, container, cmdName);
        if (command == null)
        {
            return buttonCommandNotFound(formModel, container, cmdName);
        }
        EObject item = createFromClassifier(formModel, ELEM_BUTTON);
        if (item == null)
        {
            throw modelLacks("Cannot create a form button for this form model."); //$NON-NLS-1$
        }
        setStringFeature(item, FEATURE_NAME, name);
        applyVisibleDefaults(item);
        setIntFeature(item, FEATURE_ID, nextItemId(formModel));
        // The button type depends on the container (the platform allows ONLY CommandBarButton /
        // CommandBarHyperlink inside a command bar, context menu, button group or popup) - mirror
        // FormItemTypeInformationService.getDefaultButtonType. Buttons have no extInfo.
        setEnumFeature(item, FEATURE_TYPE,
            isCommandBarContext(container) ? "CommandBarButton" : "UsualButton"); //$NON-NLS-1$ //$NON-NLS-2$
        EStructuralFeature cmdFeat = item.eClass().getEStructuralFeature("commandName"); //$NON-NLS-1$
        if (cmdFeat instanceof EReference)
        {
            item.eSet(cmdFeat, command);
        }
        // The platform factory's remaining new-button defaults (FormObjectFactory.newButton); without
        // them the exported button diverges from a designer-created one (e.g. AutoMaxWidth=false).
        setBooleanFeature(item, KEY_AUTO_MAX_WIDTH, true);
        setBooleanFeature(item, KEY_AUTO_MAX_HEIGHT, true);
        setBooleanFeature(item, "commandUniqueness", true); //$NON-NLS-1$
        setEnumFeature(item, "representation", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, "shape", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, "shapeRepresentation", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, "pictureLocation", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, "representationInContextMenu", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, "locationInCommandBar", "Auto"); //$NON-NLS-1$ //$NON-NLS-2$
        setEnumFeature(item, "placementArea", "UserCmds"); //$NON-NLS-1$ //$NON-NLS-2$
        applyTitle(item, titleLanguage, title);
        addToList(container, FEATURE_ITEMS, item);
        // A button carries only the extended-tooltip auto-child (FormObjectFactory.newButton).
        addAutoChildren(formModel, item, false, russianAutoNames);
        recordKind(item, createdKind);
        return null;
    }

    /**
     * Rejects an item-kind / parent-container combination the designer forbids, mirroring the
     * platform's {@code FormItemTypeInformationService} predicates ({@code isNotSupportedButtonContext}
     * / {@code isContextNotSupportDecoration}). Returns {@code null} when the placement is allowed.
     */
    private static String validatePlacement(Kind kind, EObject container, String parentName)
    {
        String containerClass = container.eClass().getName();
        if (kind == Kind.BUTTON
            && (ECLASS_TABLE.equals(containerClass)
                || isGroupOfTypeLiteral(container, TYPE_LITERAL_PAGES, TYPE_LITERAL_COLUMN_GROUP)))
        {
            return "A button cannot be placed in '" + parentName + "' (" + containerClass //$NON-NLS-1$ //$NON-NLS-2$
                + "): the platform does not allow buttons in tables, pages groups or column groups. " //$NON-NLS-1$
                + "Use the form root, a usual/popup group, or 'AutoCommandBar'."; //$NON-NLS-1$
        }
        if (kind == Kind.DECORATION
            && (ECLASS_TABLE.equals(containerClass) || ECLASS_AUTO_COMMAND_BAR.equals(containerClass)
                || ECLASS_CONTEXT_MENU.equals(containerClass)
                || isGroupOfTypeLiteral(container, TYPE_LITERAL_COMMAND_BAR, TYPE_LITERAL_POPUP,
                    TYPE_LITERAL_PAGES, TYPE_LITERAL_BUTTON_GROUP, TYPE_LITERAL_COLUMN_GROUP)))
        {
            return "A decoration cannot be placed in '" + parentName + "' (" + containerClass //$NON-NLS-1$ //$NON-NLS-2$
                + "): tables, command bars, context menus and popup/pages/button/column groups " //$NON-NLS-1$
                + "cannot hold decorations. Use the form root or a usual group."; //$NON-NLS-1$
        }
        return null;
    }

    /** Whether {@code container} is a FormGroup whose {@code type} matches one of the literals. */
    private static boolean isGroupOfTypeLiteral(EObject container, String... literals)
    {
        if (!ECLASS_FORM_GROUP.equals(container.eClass().getName()))
        {
            return false;
        }
        String groupType = enumLiteralOf(container, FEATURE_TYPE);
        for (String literal : literals)
        {
            if (literal.equals(groupType))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Attaches the designer's auto-children to a freshly created (and already container-attached)
     * visual item: an {@code ExtendedTooltip} (a Label-typed decoration) and - for fields and
     * decorations - a {@code ContextMenu}. Their names are the item name + the script-variant
     * localized suffix (unique-ified against the form-wide namespace) and their ids come from the
     * same form-wide allocator, the way {@code FormObjectFactory}/{@code FormItemManagementService}
     * build them. Best-effort: an absent feature/classifier is skipped.
     */
    private static void addAutoChildren(EObject formModel, EObject item, boolean withContextMenu,
        boolean russianAutoNames)
    {
        String base = stringFeature(item, FEATURE_NAME);
        if (base == null)
        {
            return;
        }
        if (withContextMenu)
        {
            EStructuralFeature menuFeat = item.eClass().getEStructuralFeature(FEATURE_CONTEXT_MENU);
            EObject menu = createFromClassifier(formModel, ECLASS_CONTEXT_MENU);
            if (menu != null && menuFeat instanceof EReference && !menuFeat.isMany())
            {
                setStringFeature(menu, FEATURE_NAME, uniqueChildName(formModel, base,
                    russianAutoNames ? RU_SUFFIX_CONTEXT_MENU : SUFFIX_CONTEXT_MENU));
                setBooleanFeature(menu, FEATURE_AUTO_FILL, true);
                item.eSet(menuFeat, menu);
                setIntFeature(menu, FEATURE_ID, nextItemId(formModel));
            }
        }
        EStructuralFeature tooltipFeat = item.eClass().getEStructuralFeature(FEATURE_EXTENDED_TOOLTIP);
        EObject tooltip = createFromClassifier(formModel, ECLASS_EXTENDED_TOOLTIP);
        if (tooltip != null && tooltipFeat instanceof EReference && !tooltipFeat.isMany())
        {
            setStringFeature(tooltip, FEATURE_NAME, uniqueChildName(formModel, base,
                russianAutoNames ? RU_SUFFIX_EXTENDED_TOOLTIP : SUFFIX_EXTENDED_TOOLTIP));
            setEnumFeature(tooltip, FEATURE_TYPE, TYPE_LITERAL_LABEL);
            setBooleanFeature(tooltip, KEY_AUTO_MAX_WIDTH, true);
            setBooleanFeature(tooltip, KEY_AUTO_MAX_HEIGHT, true);
            setExtInfoClassifier(formModel, tooltip, ECLASS_LABEL_DECORATION_EXT_INFO);
            EObject tooltipExtInfo = singleReference(tooltip, FEATURE_EXT_INFO);
            if (tooltipExtInfo != null)
            {
                setEnumFeature(tooltipExtInfo, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
            }
            item.eSet(tooltipFeat, tooltip);
            setIntFeature(tooltip, FEATURE_ID, nextItemId(formModel));
        }
    }

    /** {@code base + suffix}, unique-ified against the form-wide item namespace with a counter. */
    private static String uniqueChildName(EObject formModel, String base, String suffix)
    {
        String candidate = base + suffix;
        int counter = 1;
        while (findItem(formModel, candidate) != null)
        {
            candidate = base + suffix + counter++;
        }
        return candidate;
    }

    /**
     * Whether {@code container}'s child buttons are command-bar buttons: an auto command bar, a
     * context menu, or a group typed CommandBar / ButtonGroup / Popup (the platform's
     * {@code isCommandBarButtonSupport}).
     */
    private static boolean isCommandBarContext(EObject container)
    {
        String eClassName = container.eClass().getName();
        if (ECLASS_AUTO_COMMAND_BAR.equals(eClassName) || ECLASS_CONTEXT_MENU.equals(eClassName))
        {
            return true;
        }
        if (ECLASS_FORM_GROUP.equals(eClassName))
        {
            String groupType = enumLiteralOf(container, FEATURE_TYPE);
            return TYPE_LITERAL_COMMAND_BAR.equals(groupType)
                || TYPE_LITERAL_BUTTON_GROUP.equals(groupType)
                || TYPE_LITERAL_POPUP.equals(groupType);
        }
        return false;
    }

    /**
     * Sets the new-item defaults every visual form item shares with the platform factory: visible AND
     * enabled (the {@code enabled} EAttribute defaults to {@code false} in the model, so a created item
     * would otherwise export as {@code <Enabled>false</Enabled>} and render disabled in the client),
     * plus the {@code userVisible} AdjustableBoolean the model requires.
     */
    private static void applyVisibleDefaults(EObject item)
    {
        setBooleanFeature(item, FEATURE_VISIBLE, true);
        setBooleanFeature(item, FEATURE_ENABLED, true);
        setAdjustableBooleanFeature(item, FEATURE_USER_VISIBLE);
    }

    /**
     * Resolves the parent container for a new visual item: the form root for a blank parent, the
     * form's (or a named item's, e.g. a table's) auto command bar for the {@code AutoCommandBar}
     * token, the named item otherwise, or {@code null} if not found. A dotted parent path
     * ({@code Form.X.AutoCommandBar.ChildItems}) is tolerated: item names cannot contain dots, so only
     * the trailing segments matter (the Designer-XML {@code ChildItems} collection token is ignored).
     */
    private static EObject containerFor(EObject formModel, String parentName)
    {
        if (parentName == null || parentName.isEmpty())
        {
            return formModel;
        }
        String[] segments = parentName.split("\\."); //$NON-NLS-1$
        int last = segments.length - 1;
        if (last > 0 && CHILD_ITEMS_TOKEN.equalsIgnoreCase(segments[last]))
        {
            last--;
        }
        String token = segments[last];
        if (AUTO_COMMAND_BAR_TOKEN.equalsIgnoreCase(token))
        {
            // A path carrying a form token before the owner segment ('Form.X.AutoCommandBar',
            // 'Catalog.O.Form.F.AutoCommandBar') ALWAYS addresses the FORM's bar - there the
            // preceding segment is the form name, which may coincide with an item name. Only
            // 'MyTable.AutoCommandBar' (no form token) probes the named item's own bar, falling
            // back to the form's bar when the item has none.
            boolean formPathPrefix = last > 1 && isFormToken(segments[last - 2]);
            EObject owner = (last > 0 && !formPathPrefix)
                ? findItem(formModel, segments[last - 1]) : null;
            EObject bar = owner != null ? singleReference(owner, FEATURE_AUTO_COMMAND_BAR) : null;
            if (bar == null)
            {
                bar = singleReference(formModel, FEATURE_AUTO_COMMAND_BAR);
            }
            if (bar != null)
            {
                return bar;
            }
        }
        return findItem(formModel, token);
    }

    private static String parentNotFound(String parentName)
    {
        return "Parent form item not found: " + parentName //$NON-NLS-1$
            + ". Use an existing item's name (see the form structure via get_metadata_details), " //$NON-NLS-1$
            + "'AutoCommandBar' for the form's command bar, or omit 'parent' to add at the form root."; //$NON-NLS-1$
    }

    /** Attaches a fresh extInfo of the named concrete classifier to an item (best-effort). */
    private static void setExtInfoClassifier(EObject formModel, EObject item, String classifier)
    {
        EStructuralFeature feature = item.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        // A null classifier means "this type pairs with no extInfo" (a ContextMenu / AutoCommandBar /
        // Navigator group): leave the slot alone rather than resolving a classifier called null.
        if (classifier == null || !(feature instanceof EReference))
        {
            return;
        }
        EClass extInfoClass = formEClass(formModel, classifier);
        if (extInfoClass != null && extInfoClass.getEPackage() != null)
        {
            item.eSet(feature, extInfoClass.getEPackage().getEFactoryInstance().create(extInfoClass));
        }
    }

    // ---- general extInfo access (the layout/style properties nested under <extInfo>) --------------
    //
    // A form element's layout / style properties (a UsualGroup's grouping + united / showLeftMargin /
    // throughAlign / representation, a field's input options, ...) do not live on the element itself but
    // on its nested extInfo EObject. The two helpers below are the ONE general, fully reflective path
    // that both the read listing (get_metadata_details) and the write path (modify_metadata) share so a
    // property that lives under <extInfo> is resolved / created for ANY element kind, not just groups.

    /**
     * Resolves the CONCRETE {@code extInfo} EClass of a form {@code element} for READ-ONLY listing (no
     * instantiation, no mutation). When the element already carries an {@code extInfo} instance its own
     * EClass is returned - the fully general path that works for ANY element kind (field, decoration,
     * table, ...), since those carry their extInfo from creation. When the slot is empty the concrete
     * class is derived from the element's kind: a {@code FormGroup}'s matches its {@code type} literal
     * (the {@code FormObjectFactory} pairs, via {@link #groupExtInfoClassifierFor}). Returns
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
        EObject existing = singleReference(element, FEATURE_EXT_INFO);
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
                EClass derived = formEClass(element, classifierName);
                if (derived != null)
                {
                    return derived;
                }
            }
            return existing.eClass();
        }
        return classifierName != null ? formEClass(element, classifierName) : null;
    }

    /**
     * The form {@code element}'s LIVE nested {@code extInfo} instance, read reflectively from the
     * single-valued {@code extInfo} reference, or {@code null} when the element has no {@code extInfo}
     * feature (e.g. an mdclass object) or the slot is empty. The READ-ONLY counterpart of
     * {@link #ensureExtInfo} - no instantiation, no mutation: {@code get_metadata_details} uses it to
     * render the extInfo layout props' CURRENT values off the live instance (the same single-valued
     * {@code extInfo} read the reuse branch of {@link #resolveExtInfoEClass} and
     * {@code ModifyMetadataTool.extInfoOf} perform). Fully reflective.
     *
     * @param element the form element to inspect
     * @return the element's live extInfo instance, or {@code null}
     */
    public static EObject extInfoInstance(EObject element)
    {
        return element == null ? null : singleReference(element, FEATURE_EXT_INFO);
    }

    /**
     * The concrete extInfo classifier NAME a form ITEM's current {@code type} literal implies, or
     * {@code null} when the item's kind has no {@code type}-driven pairing (a Table, whose extInfo
     * follows its dataPath) or its type pairs with no extInfo at all (a ContextMenu / AutoCommandBar /
     * Navigator / ... group, and a {@code None} field).
     *
     * <p>THE single source of the item pairing, faithful to the platform's own
     * {@code ExtInfoManagementService.createFieldExtInfo / createDecorationExtInfo / createGroupExtInfo
     * / createAdditionExtInfo}. It answers two questions at once: which class to CREATE for an empty
     * slot ({@link #resolveExtInfoEClass}), and which class a live instance must be REPLACED by when
     * the type changed under it ({@link #syncItemExtInfo}).</p>
     */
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
        return isOrInherits(eClass, ECLASS_FORM_GROUP) || isOrInherits(eClass, ECLASS_FORM_FIELD)
            || isOrInherits(eClass, ECLASS_DECORATION) || isOrInherits(eClass, ECLASS_ADDITION);
    }

    private static String extInfoClassifierNameFor(EObject element)
    {
        EClass eClass = element.eClass();
        String typeLiteral = enumLiteralOf(element, FEATURE_TYPE);
        if (isOrInherits(eClass, ECLASS_EXTENDED_TOOLTIP))
        {
            // A tooltip is pinned to the label node whatever its type says: the platform's own
            // check overrides the type switch with a plain "is it an ExtendedTooltip", and pins the
            // type to Label separately. Reading the type here would demand a picture node for a
            // tooltip the platform rejects for its TYPE, and call a correct node stale.
            return ECLASS_LABEL_DECORATION_EXT_INFO;
        }
        if (isOrInherits(eClass, ECLASS_FORM_GROUP))
        {
            // EMF answers ButtonGroup for an unset type (the first literal of
            // ManagedFormGroupType), so this fallback is reached only by a model whose group has no
            // type feature at all - there the plain-group shape is the honest guess.
            return groupExtInfoClassifierFor(typeLiteral != null ? typeLiteral : TYPE_LITERAL_USUAL_GROUP);
        }
        if (isOrInherits(eClass, ECLASS_FORM_FIELD))
        {
            return FIELD_EXT_INFO_BY_TYPE.get(typeLiteral);
        }
        if (isOrInherits(eClass, ECLASS_DECORATION))
        {
            return DECORATION_EXT_INFO_BY_TYPE.get(typeLiteral);
        }
        if (isOrInherits(eClass, ECLASS_ADDITION))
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

    /**
     * Brings a form ITEM's {@code <extInfo>} in line with the {@code type} it now carries - the item
     * twin of {@link #syncAttributeExtInfo}, mirroring the platform's
     * {@code ExtInfoManagementService.setExtInfo(item, type, version)}. A {@code type} is a
     * CLASSIFIER, not a cosmetic flag: a Picture decoration needs a {@code PictureDecorationExtInfo}, a
     * CheckBoxField a {@code CheckBoxFieldExtInfo}. Leaving the previous type's ext-info behind is the
     * silent inconsistency this closes - the item read back as its new type while its nested holder
     * still described the old one, and every extInfo property then resolved against the wrong EClass.
     *
     * <p>Three outcomes, exactly as the platform has them: the paired class is CREATED when the slot is
     * empty, REPLACED when a live instance is of another class, and CLEARED when the new type pairs
     * with none (a ContextMenu / AutoCommandBar / Navigator / RowActionsPanel /
     * SelectedItemsActionsPanel group). Unlike {@link #ensureExtInfo} - which never clobbers, because
     * its callers only mean to reach INTO the holder - this one is authoritative about the class,
     * because the type just changed.</p>
     *
     * <p>A kind change CARRIES THE OLD NODE'S DATA OVER, exactly as the form ROOT twin
     * {@link #syncFormExtInfo} does and as the platform's {@code copyDataOfSameFeatures} does:
     * every concrete {@code ExtInfo} is an {@code EventHandlerContainer}, so the events an item's
     * ext-info type publishes bind INSIDE that node ({@code createHandler} puts them there), and a
     * bare replacement would destroy every one of them - including the ones the new kind still
     * publishes. Only a type that pairs with NO node has nowhere to carry them to; those are named
     * back through {@code lostHandlers} rather than disappearing silently (issue #601).</p>
     *
     * <p>This method never DROPS a subscription. Deciding which events the item no longer publishes
     * is {@link #dropUnpublishedItemHandlers}, run ONCE on the kind the whole batch leaves - applied
     * per change, {@code [type=LabelField, type=InputField]} would drop, at the intermediate kind,
     * the very subscriptions the final kind publishes.</p>
     *
     * @param formModel the editable content form (owns the form EPackage the classifier comes from)
     * @param item the form item whose {@code type} has just been set, re-fetched inside the tx
     * @param lostHandlers collects the bindings that went with a node this change could not carry
     *            over, as {@code "Event (Procedure)"}; may be {@code null}
     * @return the EClass name of the ext-info now on the item, or {@code null} when it carries none
     */
    public static String syncItemExtInfo(EObject formModel, EObject item,
        List<String> lostHandlers)
    {
        return syncItemExtInfo(formModel, item, lostHandlers, null);
    }

    /**
     * {@link #syncItemExtInfo(EObject, EObject, List)} that also reports the size defaults it had to
     * set. A field ext-info EDT validates as "greater than zero" (an HTML / spreadsheet / chart ...
     * field) is created bare by the factory, so its sizes are raised to what EDT's own
     * {@code FormObjectFactory} sets ({@link FormFieldExtInfoDefaults}); a value carried over from the
     * old node is kept.
     *
     * @param initializedDefaults collects {@code feature=value} for every default set; may be {@code null}
     */
    public static String syncItemExtInfo(EObject formModel, EObject item,
        List<String> lostHandlers, List<String> initializedDefaults)
    {
        EStructuralFeature feature = item.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        String classifier = extInfoClassifierNameFor(item);
        EObject current = singleReference(item, FEATURE_EXT_INFO);
        if (classifier == null)
        {
            // A kind with no type-driven pairing (a Table) must keep what it has; a TYPE that pairs
            // with none must lose it. Only the latter has a type literal to have decided that.
            if (current != null && enumLiteralOf(item, FEATURE_TYPE) != null)
            {
                collectBoundHandlers(current, lostHandlers);
                item.eSet(feature, null);
                return null;
            }
            return current == null ? null : current.eClass().getName();
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            // The node did not change, so neither did anything bound inside it.
            return classifier;
        }
        EObject created = replaceExtInfoClassifier(formModel, item, feature, classifier);
        if (created == null)
        {
            // The pairing could not be created, so the slot was cleared: the old node is gone and
            // there is nothing to carry its bindings into.
            collectBoundHandlers(current, lostHandlers);
            return null;
        }
        // A CHANGE of kind is not a reason to lose what the old node held - above all the event
        // handlers bound inside it. The same call syncFormExtInfo makes for the form root.
        copySameFeatures(current, created);
        List<String> defaults = FormFieldExtInfoDefaults.apply(created);
        if (initializedDefaults != null)
        {
            initializedDefaults.addAll(defaults);
        }
        return created.eClass().getName();
    }

    /**
     * Names every binding in {@code container} into {@code out} - used where a node is dropped and
     * its bindings go with it, so the caller can report what it took rather than lose it silently.
     */
    private static void collectBoundHandlers(EObject container, List<String> out)
    {
        if (container == null || out == null)
        {
            return;
        }
        for (EObject handler : referenceList(container, KEY_HANDLERS))
        {
            String label = describeHandler(handler);
            if (label != null)
            {
                out.add(label);
            }
        }
    }

    /**
     * Drops the item's handlers for events its kind does not publish, reading the published set off
     * the item as it stands NOW - so the caller runs this once, after the whole batch.
     *
     * <p>A set that cannot be established ("cannot tell", or a union that did not fully resolve)
     * removes nothing - the carry-over above has already kept every binding. A set established as
     * EMPTY is the new kind publishing nothing, so every named binding goes.</p>
     *
     * @param item the form item whose kind the batch has finished writing
     * @param version the platform version the published events are resolved for
     * @return the dropped bindings as {@code "Event (Procedure)"}
     */
    public static List<String> dropUnpublishedItemHandlers(EObject item, Version version)
    {
        return removeHandlersForUnpublishedEvents(item, publishedEventSpellings(item, version));
    }

    /**
     * Removes from {@code item}'s {@code handlers} every binding whose event is absent from
     * {@code publishedSpellings}, naming each as {@code "Event (Procedure)"} (the event alone when
     * the procedure cannot be read). The decision taken as DATA, so it is provable without a
     * platform type registry.
     *
     * <p>Two things are deliberately KEPT, because neither is evidence that the new kind stopped
     * publishing the event: a binding whose event names nothing readable, and every binding at all
     * when the published set is unknown ({@code null}; see {@link #dropUnpublishedItemHandlers}).</p>
     *
     * @param item the form item, after its ext-info was re-paired
     * @param publishedSpellings every spelling the new kind publishes, lower-cased; {@code null}
     *            when it cannot be established, empty when the kind publishes nothing
     * @return the dropped bindings, in the order they were bound
     */
    static List<String> removeHandlersForUnpublishedEvents(EObject item,
        Set<String> publishedSpellings)
    {
        List<String> removed = new ArrayList<>();
        if (publishedSpellings == null)
        {
            return removed;
        }
        for (EObject container : handlerContainersOf(item))
        {
            removed.addAll(removeUnpublishedFrom(container, publishedSpellings));
        }
        return removed;
    }

    /**
     * The objects an item's bindings can live in: its OWN {@code handlers} list and its ext-info's.
     * Both, never one: a {@code FormField}'s own list carries the events its BASE type publishes
     * while everything its ext-info type publishes binds INSIDE the node ({@code createHandler}
     * routes to {@code matched.owner}, and every concrete {@code ExtInfo} is an
     * {@code EventHandlerContainer}). Reading only the item answers about the smaller half - and
     * for a Group / Decoration / Addition, which are NOT {@code EventHandlerContainer}s at all,
     * about nothing.
     */
    private static List<EObject> handlerContainersOf(EObject item)
    {
        List<EObject> containers = new ArrayList<>(2);
        if (holdsHandlerList(item))
        {
            containers.add(item);
        }
        EObject ext = singleReference(item, FEATURE_EXT_INFO);
        if (ext != null && holdsHandlerList(ext))
        {
            containers.add(ext);
        }
        return containers;
    }

    /** Removes the bindings of {@code container} whose event is absent from the published set. */
    private static List<String> removeUnpublishedFrom(EObject container,
        Set<String> publishedSpellings)
    {
        List<String> removed = new ArrayList<>();
        List<EObject> doomed = new ArrayList<>();
        for (EObject handler : referenceList(container, KEY_HANDLERS))
        {
            List<String> spellings = eventSpellings(singleReference(handler, FEATURE_EVENT));
            if (spellings.isEmpty() || publishesAnyOf(publishedSpellings, spellings))
            {
                continue;
            }
            doomed.add(handler);
            removed.add(describeHandler(handler));
        }
        if (!doomed.isEmpty())
        {
            referenceList(container, KEY_HANDLERS).removeAll(doomed);
        }
        return removed;
    }

    /**
     * How a binding is named back to the caller: {@code "Event (Procedure)"}, or whichever half is
     * readable on its own, or {@code null} when neither is - there is nothing to report then.
     */
    private static String describeHandler(EObject handler)
    {
        List<String> spellings = eventSpellings(singleReference(handler, FEATURE_EVENT));
        String event = spellings.isEmpty() ? "" : spellings.get(0); //$NON-NLS-1$
        String procedure = stringFeature(handler, FEATURE_NAME);
        if (procedure == null || procedure.isEmpty())
        {
            return event.isEmpty() ? null : event;
        }
        return event.isEmpty() ? procedure : event + " (" + procedure + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The event handlers bound to a form element, read-only: for a form command the procedures of its Action (a single handler or an extension's handlers list), for every
     * other element the handlers of its own list and of its ext-info's. Call on the tx-bound form model.
     *
     * @param element the form item or command, may be {@code null}
     * @return the bindings as {@code {event, procedure}} pairs (the first spelling of the event, the procedure
     *         name); empty when there are none or the element binds no handlers
     */
    public static List<String[]> boundHandlers(EObject element)
    {
        List<String[]> bound = new ArrayList<>();
        if (element == null)
        {
            return bound;
        }
        if (ECLASS_FORM_COMMAND.equals(element.eClass().getName()))
        {
            // Both action shapes: a single handler, or an extension's handlers list.
            for (String procedure : FormStructureReader.actionHandlerNames(element))
            {
                if (procedure != null && !procedure.isEmpty())
                {
                    bound.add(new String[] { COMMAND_ACTION_EVENT, procedure });
                }
            }
            return bound;
        }
        List<EObject> holders = new ArrayList<>();
        holders.add(element);
        EObject ext = singleReference(element, FEATURE_EXT_INFO);
        if (ext != null)
        {
            holders.add(ext);
        }
        for (EObject holder : holders)
        {
            if (!holdsHandlerList(holder))
            {
                continue;
            }
            for (EObject handler : referenceList(holder, KEY_HANDLERS))
            {
                List<String> spellings = eventSpellings(singleReference(handler, FEATURE_EVENT));
                String procedure = stringFeature(handler, FEATURE_NAME);
                if (procedure != null && !procedure.isEmpty())
                {
                    bound.add(new String[] { spellings.isEmpty() ? "" : spellings.get(0), procedure }); //$NON-NLS-1$
                }
            }
        }
        return bound;
    }

    /** Whether any spelling of the bound event is one the element still publishes. */
    private static boolean publishesAnyOf(Set<String> publishedSpellings, List<String> spellings)
    {
        for (String spelling : spellings)
        {
            if (publishedSpellings.contains(spelling.toLowerCase(Locale.ROOT)))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Every spelling - English and Russian, lower-cased - of the events {@code container} publishes,
     * or {@code null} when the set cannot be established. Both spellings are collected because the
     * bound event carries both and a handler written in either language is the same subscription.
     *
     * <p>Same guards as {@link #availableEventNames}, for the same reason: an element whose ext-info
     * pairing is unreadable, or a union that did not fully resolve, answers nothing.</p>
     */
    private static Set<String> publishedEventSpellings(EObject container, Version version)
    {
        if (!publishesKnownEventSet(container))
        {
            return null;
        }
        EventUnion union = availableEvents(container, version);
        if (!union.complete())
        {
            return null;
        }
        Set<String> spellings = new HashSet<>();
        for (AvailableEvent available : union.events())
        {
            for (String spelling : eventSpellings(available.event))
            {
                spellings.add(spelling.toLowerCase(Locale.ROOT));
            }
        }
        return spellings;
    }

    /**
     * Swaps {@code element}'s {@code extInfo} to a fresh instance of {@code classifier}, and never
     * leaves the PREVIOUS type's holder behind.
     *
     * <p>{@link #setExtInfoClassifier} is best-effort: on a platform version whose form EPackage does
     * not know the classifier it does nothing at all. Reading the slot back after it would then answer
     * the STALE ext-info - the one describing the type the element no longer has - and the caller would
     * report that class as if it were the new pairing, persisting a value-type/ext-info mismatch under
     * a success. So the result is VERIFIED against the requested classifier, and a slot that could not
     * be re-created is CLEARED: no ext-info is what the platform itself produces for a pairing it
     * cannot make, and it is the only answer here that does not lie.</p>
     *
     * @param formModel the editable content form (owns the form EPackage the classifier comes from)
     * @param element the form member whose ext-info is being re-paired
     * @param extInfoFeature the member's resolved single-valued {@code extInfo} reference
     * @param classifier the concrete ext-info EClass name the new type pairs with (never {@code null})
     * @return the fresh ext-info of {@code classifier}, or {@code null} when it could not be created
     */
    private static EObject replaceExtInfoClassifier(EObject formModel, EObject element,
        EStructuralFeature extInfoFeature, String classifier)
    {
        setExtInfoClassifier(formModel, element, classifier);
        EObject created = singleReference(element, FEATURE_EXT_INFO);
        if (created != null && classifier.equals(created.eClass().getName()))
        {
            return created;
        }
        if (created != null)
        {
            element.eSet(extInfoFeature, null);
        }
        return null;
    }

    /**
     * Ensures the form {@code element} carries its concrete {@code extInfo} EObject and returns it,
     * creating one only when the slot is empty. IDEMPOTENT: an existing extInfo is REUSED verbatim (a
     * 2nd call returns the SAME instance, its already-set layout properties are never reset) - the
     * resolve-then-create path never runs over a populated slot, so it cannot clobber an existing
     * extInfo. Returns {@code null} when the element has no {@code extInfo} feature (a no-op, e.g. an
     * mdclass object) or the concrete extInfo class cannot be resolved / instantiated (kept
     * unattended-safe).
     *
     * <p>Fully reflective: the concrete extInfo EClass is resolved via {@link #resolveExtInfoEClass}
     * on the element's own EPackage and instantiated through that package's factory - no
     * {@code com._1c.g5.v8.dt.form.model} import, no {@code IModelObjectFactory} / Guice. The
     * {@code formModel} identifies the owning content form (bounding {@code element} to a single form
     * context, and kept for symmetry with the other form-write helpers).</p>
     *
     * @param formModel the editable content form owning {@code element}
     * @param element the form element whose extInfo is ensured
     * @return the element's (existing or freshly created) extInfo EObject, or {@code null}
     */
    public static EObject ensureExtInfo(EObject formModel, EObject element) // NOSONAR formModel bounds the element to a content-form context and keeps the write-helper signature symmetry
    {
        return ensureExtInfo(formModel, element, null);
    }

    /**
     * {@link #ensureExtInfo(EObject, EObject)} that also reports the size defaults a freshly created
     * ext-info was given ({@link FormFieldExtInfoDefaults}, issue #1050): a field typed
     * {@code HTMLDocumentField} whose slot is empty or holds a stale class would otherwise get a bare
     * node with width = height = 0, and writing only one of the two leaves the other at zero. A value
     * the caller writes afterwards overrides the default. An existing, matching ext-info is reused
     * untouched.
     *
     * @param initializedDefaults collects {@code feature=value} for every default set; may be {@code null}
     */
    public static EObject ensureExtInfo(EObject formModel, EObject element, // NOSONAR formModel bounds the element to a content-form context and keeps the write-helper signature symmetry
        List<String> initializedDefaults)
    {
        EStructuralFeature feature = element.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        EObject existing = singleReference(element, FEATURE_EXT_INFO);
        // resolveExtInfoEClass is type-authoritative: for a form group whose `type` was changed it
        // returns the NEW type's extInfo class (not the stale live instance's), so a matching extInfo is
        // REUSED verbatim (never clobbered) while a STALE one (class != the type-derived class) is
        // recreated below - closing the #235-review gap where a separate `type` change left the old-type
        // extInfo in place for the next call to reuse.
        EClass extInfoClass = resolveExtInfoEClass(element);
        if (existing != null
            && (extInfoClass == null || existing.eClass().getName().equals(extInfoClass.getName())))
        {
            return existing;
        }
        if (extInfoClass == null || extInfoClass.isAbstract() || extInfoClass.getEPackage() == null)
        {
            return existing; // stale/empty but no better class resolvable - keep what is there (may be null)
        }
        EObject created = extInfoClass.getEPackage().getEFactoryInstance().create(extInfoClass);
        element.eSet(feature, created); // fills an empty slot or replaces a stale (type-mismatched) holder
        // What the stale holder already set (a positive size above all) is carried over BEFORE the
        // defaults, exactly as syncItemExtInfo does, so only the still-missing values are defaulted.
        copySameFeatures(existing, created);
        List<String> defaults = FormFieldExtInfoDefaults.apply(created);
        if (initializedDefaults != null)
        {
            initializedDefaults.addAll(defaults);
        }
        return created;
    }

    // ---- event handlers -------------------------------------------------------------------------

    /**
     * Convenience overload binding a BASE event {@code Handler} (no call type). Equivalent to
     * {@link #createHandler(EObject, String, String, Version, String, String, String[])} with a
     * {@code null} call type. Preserved for the existing callers/tests that bind plain handlers.
     */
    public static String createHandler(EObject container, String eventName, String procName,
        Version version, String langCode, String[] createdKind)
    {
        return createHandler(container, eventName, procName, version, langCode, null, createdKind);
    }

    /**
     * {@link #createHandler(EObject, String, String, Version, String, String, String[], String)} for a
     * caller that does not know the handler's FQN: a refused duplicate then names "this same handler
     * FQN" as the address of the route that changes the existing binding.
     */
    public static String createHandler(EObject container, String eventName, String procName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        Version version, String langCode, String callType, String[] createdKind)
    {
        return createHandler(container, eventName, procName, version, langCode, callType, createdKind,
            null);
    }

    /**
     * Binds an event {@code Handler} to {@code container} (the form itself or a form item): resolves
     * the requested {@code eventName} against the element's AVAILABLE events; on no match returns an
     * error LISTING the available events localized to {@code langCode} (the user-required advisory).
     * The {@code procName} is the BSL handler procedure name (defaults to the event name when blank).
     *
     * <p>When {@code callType} is non-blank this binds an EXTENSION handler ({@code
     * form:EventHandlerExtension} with a {@code <callType>}) instead of a base {@code EventHandler} -
     * how a configuration EXTENSION intercepts a base element's event Before / After / Instead (the 1C
     * UI label "Instead" / "Вместо" is the EMF enum literal {@code Override}). The extension handler
     * COEXISTS with the base element's own handler for the same event (the point of interception); only
     * another extension handler with the SAME call type is a duplicate. {@code ChangeAndValidate} is a
     * method-only call type and is rejected for a form event. A blank {@code callType} reproduces the
     * base-handler behavior exactly (one handler per event).
     *
     * <p>A refused DUPLICATE (a command's existing action, an event already bound) names what is bound
     * and the route that changes it on {@code handlerFqn} - the address the caller sent - so the caller
     * does not have to discover the binding before it can change it (issue #628).</p>
     *
     * <p>This writes only the {@code .form} model; the BSL handler procedure itself (like the base
     * path) is left to {@code write_module_source}.
     *
     * @param version the platform version (to resolve the element's platform Type and its events)
     * @param callType {@code null}/blank for a base handler; otherwise Before | After | Instead
     * @param handlerFqn the handler FQN the caller addressed, or {@code null} when unknown (a duplicate
     *     then names "this same handler FQN")
     * @return {@code null} on success, or a human-readable error message
     */
    public static String createHandler(EObject container, String eventName, String procName, // NOSONAR reflective/form or transport god-method; further extraction deferred (reflective code)
        Version version, String langCode, String callType, String[] createdKind, String handlerFqn)
    {
        final boolean extension = callType != null && !callType.trim().isEmpty();
        if (ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            if (extension)
            {
                return "Call-type interception is not supported for a form command action; " //$NON-NLS-1$
                    + "callType applies to a form ITEM event."; //$NON-NLS-1$
            }
            return createCommandAction(container, eventName, procName, createdKind, handlerFqn);
        }
        // A form ROOT always holds handlers, so there the missing list is the model's shape.
        if ("Form".equals(container.eClass().getName()) && !holdsHandlerList(container)) //$NON-NLS-1$
        {
            throw modelLacks("The form model's Form." + KEY_HANDLERS + " is not a handler list."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!bindsHandlers(container))
        {
            raiseIfDeclaredHandlerContainer(container);
            return "The form element '" + container.eClass().getName() //$NON-NLS-1$
                + "' cannot hold event handlers."; //$NON-NLS-1$
        }
        EventUnion union = availableEvents(container, version);
        List<AvailableEvent> events = union.events();
        // A negative answer is the caller's only when the union is whole: every mapped type resolved
        // and the element carries the ext-info its kind requires (an unreadable requirement is no proof).
        ExtInfoRequirement required = extInfoRequirement(container);
        EObject ext = singleReference(container, FEATURE_EXT_INFO);
        boolean extInfoMismatch = required.readable()
            && !Objects.equals(required.classifier(), ext == null ? null : ext.eClass().getName());
        boolean wholeUnion = union.complete() && !extInfoMismatch;
        if (events.isEmpty())
        {
            if (!wholeUnion)
            {
                throw modelLacks("Could not resolve the available events for this form element."); //$NON-NLS-1$
            }
            // Every type resolved and none publishes an event: the caller picked an element without any.
            return "The form element '" + container.eClass().getName() //$NON-NLS-1$
                + "' publishes no events, so no handler can be bound to it."; //$NON-NLS-1$
        }
        AvailableEvent matched = null;
        for (AvailableEvent candidate : events)
        {
            if (eventName.equalsIgnoreCase(eventNameOf(candidate.event, false))
                || eventName.equalsIgnoreCase(eventNameOf(candidate.event, true)))
            {
                matched = candidate;
                break;
            }
        }
        if (matched == null)
        {
            if (!wholeUnion)
            {
                // The event may be published by the half that did not resolve: not the caller's fault.
                throw modelLacks("Could not resolve every available event for this form element, so '" //$NON-NLS-1$
                    + eventName + "' cannot be judged."); //$NON-NLS-1$
            }
            boolean ru = "ru".equals(langCode); //$NON-NLS-1$
            StringBuilder sb = new StringBuilder();
            for (AvailableEvent candidate : events)
            {
                EObject ev = candidate.event;
                String n = eventNameOf(ev, ru);
                if (n == null || n.isEmpty())
                {
                    n = eventNameOf(ev, !ru);
                }
                if (n != null && !n.isEmpty())
                {
                    if (sb.length() > 0)
                    {
                        sb.append(", "); //$NON-NLS-1$
                    }
                    sb.append(n);
                }
            }
            return ERR_EVENT_PREFIX + eventName + "' is not valid for " + container.eClass().getName() //$NON-NLS-1$
                + ". Available events: " + sb; //$NON-NLS-1$
        }
        // The binding goes where the event is published from: the element, or its extInfo when that
        // is the handler container (a record form's write/read events, #592).
        EStructuralFeature ownerHandlersFeat =
            matched.owner.eClass().getEStructuralFeature(KEY_HANDLERS);
        return bindEventHandler(matched.owner, ownerHandlersFeat, matched.event, eventName, procName,
            callType, createdKind, handlerFqn);
    }

    /**
     * {@link #bindEventHandler(EObject, EStructuralFeature, EObject, String, String, String, String[], String)}
     * without the handler's FQN: a refused duplicate then names "this same handler FQN" as the
     * address of its route. Package-visible for the headless unit test.
     */
    static String bindEventHandler(EObject container, EStructuralFeature handlersFeat, EObject matched, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String eventName, String procName, String callType, String[] createdKind)
    {
        return bindEventHandler(container, handlersFeat, matched, eventName, procName, callType,
            createdKind, null);
    }

    /**
     * Binds the already-resolved {@code matched} event to {@code container}: creates a base
     * {@code EventHandler} or, when {@code callType} is non-blank, a {@code form:EventHandlerExtension}
     * carrying that call type; sets {@code name}/{@code event}[/{@code callType}]; and appends it to the
     * {@code handlers} list. Duplicate rule: the base path keeps one handler per event; an extension
     * handler COEXISTS with the base handler and with other-call-type extension handlers, so only a
     * same-(event, callType) extension handler is a real duplicate. A wrong call type fails loudly (the
     * extension handler is never produced with an unset {@code callType}). Reflective throughout - no
     * {@code com._1c.g5.v8.dt.form.model} import. Package-visible for the headless unit test (the
     * model-dependent event resolution above is exercised by the e2e suite / live verification).
     *
     * @param handlerFqn the handler FQN the caller addressed, or {@code null}: a refused base
     *     duplicate names it as the address of the route that changes the binding (issue #628)
     * @return {@code null} on success, or a human-readable error message
     */
    static String bindEventHandler(EObject container, EStructuralFeature handlersFeat, EObject matched, // NOSONAR reflective/form or transport god-method; further extraction deferred (reflective code)
        String eventName, String procName, String callType, String[] createdKind, String handlerFqn)
    {
        final boolean extension = callType != null && !callType.trim().isEmpty();
        EClass baseEhType = ((EReference)handlersFeat).getEReferenceType();
        if (baseEhType == null || baseEhType.getEPackage() == null)
        {
            throw modelLacks("Cannot create an event handler for this form model."); //$NON-NLS-1$
        }
        // Resolve the extension type and call-type literal UP FRONT - a wrong literal must fail loudly,
        // never silently produce an extension handler whose callType is left unset.
        EClass ehType = baseEhType;
        EEnumLiteral callTypeLiteral = null;
        if (extension)
        {
            EClassifier extClassifier =
                baseEhType.getEPackage().getEClassifier(ECLASS_EVENT_HANDLER_EXTENSION);
            if (!(extClassifier instanceof EClass))
            {
                throw modelLacks("This form model has no '" + ECLASS_EVENT_HANDLER_EXTENSION //$NON-NLS-1$
                    + "' type; extension event interception is not available here."); //$NON-NLS-1$
            }
            ehType = (EClass)extClassifier;
            callTypeLiteral = resolveEventCallType(ehType, callType);
            if (callTypeLiteral == null)
            {
                return "Invalid callType '" + callType + "' for a form event. Use Before, After or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Instead (ChangeAndValidate is for method interception, not events)."; //$NON-NLS-1$
            }
        }
        // Duplicate guard. Base path keeps the original "one BASE handler per event" rule. Extension
        // path lets the extension handler COEXIST with the base handler and with other-call-type // NOSONAR explanatory comment, not commented-out code
        // extension handlers; only a same-(event, callType) EventHandlerExtension is a real duplicate.
        List<String> matchedSpellings = eventSpellings(matched);
        for (EObject existing : handlersAroundContainer(container))
        {
            if (!boundToSameEvent(existing, matched, matchedSpellings))
            {
                continue;
            }
            boolean existingIsExtension =
                ECLASS_EVENT_HANDLER_EXTENSION.equals(existing.eClass().getName());
            if (!extension)
            {
                // Coexistence works in BOTH orders: an extension handler intercepts the base one,
                // so finding it says nothing about whether the base handler is already there.
                if (existingIsExtension)
                {
                    continue;
                }
                return eventHandlerExistsRefusal(container, existing, eventName, handlerFqn);
            }
            if (existingIsExtension && callTypeLiteral.getName().equals(callTypeNameOf(existing)))
            {
                return "An extension event handler for '" + eventName + "' with call type '" //$NON-NLS-1$ //$NON-NLS-2$
                    + callType + "' already exists on this element."; //$NON-NLS-1$
            }
        }
        EObject handler = ehType.getEPackage().getEFactoryInstance().create(ehType);
        setStringFeature(handler, FEATURE_NAME, (procName == null || procName.isEmpty()) ? eventName : procName);
        EStructuralFeature eventFeat = ehType.getEStructuralFeature(FEATURE_EVENT);
        if (eventFeat != null)
        {
            handler.eSet(eventFeat, matched);
        }
        if (extension)
        {
            EStructuralFeature ctFeat = handler.eClass().getEStructuralFeature(FEATURE_CALL_TYPE);
            if (ctFeat == null)
            {
                throw modelLacks("The form model's EventHandlerExtension has no 'callType' attribute."); //$NON-NLS-1$
            }
            handler.eSet(ctFeat, callTypeLiteral.getInstance());
        }
        addToList(container, KEY_HANDLERS, handler);
        recordKind(handler, createdKind);
        return null;
    }

    /**
     * The refusal for a second plain binding of an element / form event (issue #628): it names the
     * procedure the event is already bound to and the route that changes it on {@code handlerFqn} -
     * modify_metadata with a {@code procedure} property rebinds it, delete_metadata removes it.
     *
     * <p>Both routes resolve a handler FQN to the FIRST binding of its event around the element
     * ({@link #findFormHandler}), interception handlers included. The route is therefore named only
     * when that first binding IS this handler; when an extension's interception of the same event
     * comes first, the route would change the wrong binding, so only the procedure is named.</p>
     *
     * @param container the handler-list owner the binding was attempted on (the element or its
     *     ext-info)
     * @param existing the base handler already bound to the event
     * @param eventName the event leaf the caller addressed
     * @param handlerFqn the handler FQN the caller sent, or {@code null}
     * @return the refusal text
     */
    private static String eventHandlerExistsRefusal(EObject container, EObject existing, String eventName,
        String handlerFqn)
    {
        String bound = "An event handler for '" + eventName + "' already exists on this element: it is " //$NON-NLS-1$ //$NON-NLS-2$
            + "bound to " + boundProcedurePhrase(stringFeature(existing, FEATURE_NAME)); //$NON-NLS-1$
        if (findFormHandler(handlerAddressOwner(container), eventName) != existing)
        {
            return bound + "."; //$NON-NLS-1$
        }
        return bound + ". create_metadata binds only an event the element does not handle yet - to " //$NON-NLS-1$
            + "bind the event to another procedure, call modify_metadata on " //$NON-NLS-1$
            + handlerRouteAddress(handlerFqn) + " with a 'procedure' property; to remove the binding, " //$NON-NLS-1$
            + "call delete_metadata on it."; //$NON-NLS-1$
    }

    /**
     * The element a handler FQN names when the binding list is {@code container}: the container
     * itself, or - for a list held inside an ext-info (issues #592, #651) - the element that ext-info
     * belongs to, which is what {@link #resolveHandlerContainer} hands the rebind and delete paths.
     */
    private static EObject handlerAddressOwner(EObject container)
    {
        EObject parent = container.eContainer();
        return parent != null && singleReference(parent, FEATURE_EXT_INFO) == container ? parent
            : container;
    }

    /** The route's address in a duplicate refusal: the FQN the caller sent, or a pointer back to it. */
    private static String handlerRouteAddress(String handlerFqn)
    {
        return handlerFqn == null || handlerFqn.isBlank() ? "this same handler FQN" //$NON-NLS-1$
            : "'" + handlerFqn + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** What a binding is bound to: "procedure 'P'", or the plain fact that it names no procedure. */
    private static String boundProcedurePhrase(String procedure)
    {
        return procedure == null || procedure.isEmpty() ? "a handler with no procedure name" //$NON-NLS-1$
            : "procedure '" + procedure + "'"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Resolves a user-facing form-event call type (Before | After | Instead) to the {@code
     * EventHandlerExtension.callType} EEnum literal. The 1C UI label "Instead" (Вместо) maps to the EMF
     * literal {@code Override}. Matching is case-insensitive against the literal OR the name. The
     * method-only {@code ChangeAndValidate} and any unknown token resolve to {@code null} (the caller
     * then errors loudly). No {@code com._1c.g5.v8.dt.form.model} import - all reflective.
     * Package-visible for the headless unit test.
     */
    static EEnumLiteral resolveEventCallType(EClass eventHandlerExtType, String token)
    {
        EStructuralFeature feature = eventHandlerExtType.getEStructuralFeature(FEATURE_CALL_TYPE);
        EClassifier type = feature instanceof EAttribute ? ((EAttribute)feature).getEAttributeType() : null;
        if (!(type instanceof EEnum))
        {
            // The platform model's shape, not the caller's token: raise it, never refuse it.
            throw modelLacks("The form model's " + eventHandlerExtType.getName() + "." + FEATURE_CALL_TYPE //$NON-NLS-1$ //$NON-NLS-2$
                + " is not an enum attribute."); //$NON-NLS-1$
        }
        String want = token.trim();
        if (CALL_TYPE_UI_INSTEAD.equalsIgnoreCase(want))
        {
            want = CALL_TYPE_LITERAL_OVERRIDE; // 1C UI label -> EMF enum literal
        }
        // A form EVENT never accepts the method-only call type, even if addressed by literal or name.
        if (CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE.equalsIgnoreCase(want)
            || CALL_TYPE_NAME_CHANGE_AND_VALIDATE.equalsIgnoreCase(want))
        {
            return null;
        }
        for (EEnumLiteral lit : ((EEnum)type).getELiterals())
        {
            // Defense in depth: never hand back the method-only literal even if it were addressed
            // directly. The EEnum literal/name is "ChangeAndValidate" (not the Java constant name), so
            // compare against the literal form, case-insensitively.
            if (CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE.equalsIgnoreCase(lit.getName())
                || CALL_TYPE_LITERAL_CHANGE_AND_VALIDATE.equalsIgnoreCase(lit.getLiteral()))
            {
                continue;
            }
            if (want.equalsIgnoreCase(lit.getLiteral()) || want.equalsIgnoreCase(lit.getName()))
            {
                return lit;
            }
        }
        return null;
    }

    /** The {@code callType} EEnum literal NAME currently set on an EventHandlerExtension, or null. */
    private static String callTypeNameOf(EObject handler)
    {
        EStructuralFeature ctFeat = handler.eClass().getEStructuralFeature(FEATURE_CALL_TYPE);
        Object value = ctFeat != null ? handler.eGet(ctFeat) : null;
        return value instanceof Enumerator ? ((Enumerator)value).getName() : null;
    }

    /**
     * Binds the ACTION handler of a form command ({@code ...Command.X.Handler.Action}): a command has
     * no platform events, only the single {@code action} containment, so the "event" leaf must be
     * {@code Action} (or its Russian equivalent). Builds the same
     * {@code FormCommandHandlerContainer}/{@code CommandHandler} pair the platform's
     * {@code ModelUtils.setCommandHandler} builds; the BSL procedure name defaults to the COMMAND name
     * (the EDT UI's suggestion), not the event name. A command has ONE action: a second bind is
     * refused by {@link #commandActionExistsRefusal}, which names what is bound and how to change it.
     */
    private static String createCommandAction(EObject command, String eventName, String procName,
        String[] createdKind, String handlerFqn)
    {
        if (!isActionToken(eventName))
        {
            return ERR_EVENT_PREFIX + eventName + "' is not valid for a form command" //$NON-NLS-1$
                + ". Available events: " + COMMAND_ACTION_EVENT; //$NON-NLS-1$
        }
        EStructuralFeature actionFeat = command.eClass().getEStructuralFeature(FEATURE_ACTION);
        if (!(actionFeat instanceof EReference))
        {
            throw modelLacks("This form model does not support a command action handler."); //$NON-NLS-1$
        }
        if (command.eGet(actionFeat) != null)
        {
            return commandActionExistsRefusal(command, handlerFqn);
        }
        EObject container = createFromClassifier(command, ECLASS_FORM_COMMAND_HANDLER_CONTAINER);
        EObject handler = createFromClassifier(command, ECLASS_COMMAND_HANDLER);
        EStructuralFeature handlerFeat =
            container != null ? container.eClass().getEStructuralFeature(FEATURE_HANDLER) : null;
        if (handler == null || !(handlerFeat instanceof EReference))
        {
            throw modelLacks("Cannot create a command action handler for this form model."); //$NON-NLS-1$
        }
        String proc = (procName == null || procName.isEmpty())
            ? stringFeature(command, FEATURE_NAME) : procName;
        setStringFeature(handler, FEATURE_NAME, proc);
        container.eSet(handlerFeat, handler);
        command.eSet(actionFeat, container);
        recordKind(handler, createdKind);
        return null;
    }

    /**
     * The refusal for a second create of a form command's action (issue #628). The reporter met an
     * action it did not know was there and could see neither what it was bound to nor how to change
     * it, so the text names the command, what its action is bound to - read by
     * {@link FormStructureReader#actionHandlerOf}, the very text the Commands table's "Action handler"
     * column shows - and the route that changes it. The route follows the action's SHAPE, because
     * only one shape can be rebound:
     * <ul>
     * <li>a single {@code handler} ({@code FormCommandHandlerContainer}) is rebound by modify_metadata
     * on the same handler FQN with a {@code procedure} property ({@link #rebindHandler} renames it),
     * or removed by delete_metadata;</li>
     * <li>a {@code handlers} list ({@code FormExtensionCommandHandlerContainer} - an extension's
     * interception) cannot be rebound, which {@link #rebindHandler} says too, so only the removal of
     * the whole action is named;</li>
     * <li>an action holding neither - a {@code FormCommandHandlerContainer} whose optional
     * {@code handler} is unset - has no procedure to rebind. delete_metadata removes an action of ANY
     * shape on this address ({@link #findFormHandler} hands it the action itself), after which the
     * same create binds a fresh one, so that pair is the route named.</li>
     * </ul>
     * Package-visible for the headless unit test.
     *
     * @param command the form command whose action already exists
     * @param handlerFqn the handler FQN the caller sent, or {@code null} - the route then points at
     *     "this same handler FQN"
     * @return the refusal text
     */
    static String commandActionExistsRefusal(EObject command, String handlerFqn)
    {
        String commandName = stringFeature(command, FEATURE_NAME);
        String exists = "The action of form command '" + (commandName == null ? "" : commandName) //$NON-NLS-1$ //$NON-NLS-2$
            + "' already exists"; //$NON-NLS-1$
        EObject action = singleReference(command, FEATURE_ACTION);
        if (action == null)
        {
            return exists + "."; //$NON-NLS-1$
        }
        String bound = FormStructureReader.actionHandlerOf(command);
        if (singleReference(action, FEATURE_HANDLER) != null)
        {
            return exists + ": it is bound to " + boundProcedurePhrase(bound) //$NON-NLS-1$
                + ". create_metadata binds only an action the command does not have yet - to bind the " //$NON-NLS-1$
                + "command to another procedure, call modify_metadata on " + handlerRouteAddress(handlerFqn) //$NON-NLS-1$
                + " with a 'procedure' property; to remove the binding, call delete_metadata on it."; //$NON-NLS-1$
        }
        if (holdsHandlerList(action))
        {
            return exists + ": it holds " + (bound.isEmpty() //$NON-NLS-1$
                ? "an empty extension interception handler list" //$NON-NLS-1$
                : "the extension interception handlers '" + bound + "'") //$NON-NLS-1$ //$NON-NLS-2$
                + ". modify_metadata cannot rebind interception handlers; to remove the whole action, " //$NON-NLS-1$
                + "call delete_metadata on " + handlerRouteAddress(handlerFqn) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return exists + " but holds no single handler, so there is no procedure to rebind on it: " //$NON-NLS-1$
            + "remove it with delete_metadata on " + handlerRouteAddress(handlerFqn) //$NON-NLS-1$
            + ", then repeat this create_metadata call."; //$NON-NLS-1$
    }

    /**
     * Why an EXISTING command action that carries no single handler cannot be rebound (issue #628).
     * Its create is refused while the action exists, so the "bind it first with create_metadata"
     * advice a missing action gets would loop here. delete_metadata on the same handler FQN removes
     * an action of ANY shape ({@link #findFormHandler} hands it the action itself), so that is the
     * route named: for an extension's interception list the removal of the whole action; for an
     * action that holds no handler at all the removal followed by a fresh create_metadata bind.
     *
     * @param command the form command
     * @param action its existing action, which holds no single {@code handler}
     * @return the refusal text
     */
    private static String commandActionNotRebindable(EObject command, EObject action)
    {
        if (holdsHandlerList(action))
        {
            String bound = FormStructureReader.actionHandlerOf(command);
            return "This command's action holds extension interception handlers" //$NON-NLS-1$
                + (bound.isEmpty() ? "" : " ('" + bound + "')") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; modify_metadata cannot rebind them - remove the action with delete_metadata on " //$NON-NLS-1$
                + "this FQN."; //$NON-NLS-1$
        }
        return "This command's action exists but holds no single handler, so modify_metadata has no " //$NON-NLS-1$
            + "procedure to rebind on it - remove the action with delete_metadata on this FQN, then " //$NON-NLS-1$
            + "bind it with create_metadata on this FQN."; //$NON-NLS-1$
    }

    /**
     * Whether the handler FQN leaf addresses a command's Action (English or Russian). Public because
     * modify_metadata refuses the same spellings as PROPERTY names on a form command and routes them
     * to this handler member instead (issue #628): one definition of the action's spellings.
     *
     * @param eventName the leaf (or property name) to test, may be {@code null}
     * @return {@code true} for {@code Action} (any case) or its Russian spelling
     */
    public static boolean isActionToken(String eventName)
    {
        return COMMAND_ACTION_EVENT.equalsIgnoreCase(eventName)
            || (eventName != null && RU_ACTION.equalsIgnoreCase(eventName.trim()));
    }

    /**
     * Resolves the element an ITEM-LEVEL handler FQN attaches to on the tx-bound form model: the named
     * form COMMAND for a {@code Command} kind token ({@code ...Command.X.Handler.Action}), the named
     * form ITEM otherwise; the form root for a form-level ref. Returns {@code null} when the named
     * owner does not exist.
     *
     * <p>The OWNER's kind is part of the resolution, exactly as it is for the leaf in
     * {@link #resolveFormMember}: the item lookup goes by NAME, so an owner of a foreign kind
     * ({@code Button.} for a FIELD) or a misspelt one ({@code Fielld.}) would otherwise bind, rebind
     * or delete the handler on the element that merely bears the name (issue #343).</p>
     */
    public static EObject resolveHandlerContainer(EObject formModel, FormMemberRef ref)
    {
        if (!ref.isItemLevel())
        {
            return formModel;
        }
        if (kindForToken(ref.itemKindToken) == Kind.COMMAND)
        {
            return findFormCommand(formModel, ref.itemName);
        }
        EObject item = findFormItem(formModel, ref.itemName);
        return matchesKindToken(item, ref.itemKindToken) ? item : null;
    }


    private static String eventNameOf(EObject event, boolean russian)
    {
        return stringFeature(event, russian ? FEATURE_NAME_RU : FEATURE_NAME);
    }

    /**
     * What ext-info an element requires: a classifier, none, or a pairing that cannot be read here.
     */
    public record ExtInfoRequirement(boolean readable, String classifier)
    {
        /** A readable pairing that requires no ext-info node. */
        public static final ExtInfoRequirement NONE = new ExtInfoRequirement(true, null);

        /** A pairing that cannot be derived from this model. */
        public static final ExtInfoRequirement UNREADABLE = new ExtInfoRequirement(false, null);

        public ExtInfoRequirement
        {
            if (!readable && classifier != null)
            {
                throw new IllegalArgumentException(
                    "An unreadable ext-info requirement cannot carry a classifier."); //$NON-NLS-1$
            }
        }

        /** A readable requirement; {@code null} means {@link #NONE}. */
        public static ExtInfoRequirement of(String classifier)
        {
            return classifier == null ? NONE : new ExtInfoRequirement(true, classifier);
        }
    }

    /**
     * The ext-info {@code element} requires, resolving its content form from containment and keeping
     * readable-none distinct from unreadable.
     *
     * @param element the form root or item to inspect
     * @return its three-valued ext-info requirement
     */
    public static ExtInfoRequirement extInfoRequirement(EObject element)
    {
        EObject formModel = element == null ? null : contentFormOf(element);
        return extInfoRequirement(formModel, element);
    }

    /**
     * The ext-info {@code element} requires when its content-form root is already known.
     *
     * <p>A Table's dotted path ends at a metadata leaf this model does not resolve, and the platform
     * decides from that leaf, so its requirement cannot be read here.</p>
     *
     * <p>For a single-segment Table path, a multi-typed attribute requires no node: the platform
     * likewise answers null unless the value type holds exactly one type.</p>
     *
     * @param formModel the content form owning {@code element}, or {@code null} when unavailable
     * @param element the form root or item to inspect
     * @return its three-valued ext-info requirement
     */
    public static ExtInfoRequirement extInfoRequirement(EObject formModel, EObject element)
    {
        if (element == null)
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        if (element.eClass().getEStructuralFeature(FEATURE_ATTRIBUTES) != null)
        {
            if (!hasMainAttribute(element))
            {
                return ExtInfoRequirement.NONE;
            }
            String category = mainAttributeCategory(element);
            if (category == null
                || FORM_EXT_INFO_CATEGORIES_WITH_POSSIBLE_WRITER_NODE.contains(category))
            {
                return ExtInfoRequirement.UNREADABLE;
            }
            return ExtInfoRequirement.of(FORM_EXT_INFO_BY_TYPE_CATEGORY.get(category));
        }
        if (ECLASS_TABLE.equals(element.eClass().getName()))
        {
            String dataPath = String.join(".", dataPathSegments(element)); //$NON-NLS-1$
            if (dataPath.isEmpty())
            {
                return ExtInfoRequirement.UNREADABLE;
            }
            if (dataPath.indexOf('.') >= 0)
            {
                return ExtInfoRequirement.UNREADABLE;
            }
            if (formModel == null)
            {
                return ExtInfoRequirement.UNREADABLE;
            }
            EObject attribute = findFormAttribute(formModel, dataPath);
            if (attribute == null)
            {
                return ExtInfoRequirement.UNREADABLE;
            }
            String category = singleValueTypeCategory(attribute);
            return "DynamicList".equals(category) //$NON-NLS-1$
                ? ExtInfoRequirement.of("DynamicListTableExtInfo") //$NON-NLS-1$
                : ExtInfoRequirement.NONE;
        }
        if (element.eClass().getEStructuralFeature(FEATURE_EXT_INFO) == null)
        {
            return ExtInfoRequirement.NONE;
        }
        return kindDecidesExtInfo(element)
            ? ExtInfoRequirement.of(extInfoClassifierNameFor(element))
            : ExtInfoRequirement.UNREADABLE;
    }

    /**
     * Whether the event union {@link #availableEvents} builds for {@code element} is the WHOLE set
     * the platform publishes: its ext-info pairing must be readable and exactly the node it carries.
     *
     * <p>Map membership is deliberately not a condition. {@link #PLATFORM_TYPE_BY_ECLASS} is the
     * platform's own map, and its lookup is keyed by exact EClass, so a miss on either side is the
     * platform answering "no type, no events", not a gap in our knowledge.</p>
     *
     * <p>This cannot create a false accusation: a whole union with no mapped type produces an empty
     * name list, and {@link #availableEventNames} also rejects an incompletely resolved union. The
     * caller never accuses from any empty list.</p>
     */
    static boolean publishesKnownEventSet(EObject element)
    {
        ExtInfoRequirement required = extInfoRequirement(element);
        if (!required.readable())
        {
            return false;
        }
        EObject ext = singleReference(element, FEATURE_EXT_INFO);
        return Objects.equals(required.classifier(), ext == null ? null : ext.eClass().getName());
    }

    /**
     * The English event names the platform publishes for {@code container}. Empty means "publishes
     * nothing", "cannot tell", or "the union could not be fully resolved"; none may accuse.
     */
    public static List<String> availableEventNames(EObject container, Version version)
    {
        if (!publishesKnownEventSet(container))
        {
            return Collections.emptyList();
        }
        EventUnion union = availableEvents(container, version);
        if (!union.complete())
        {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<>();
        for (AvailableEvent available : union.events())
        {
            String name = eventNameOf(available.event, false);
            if (name != null && !name.isEmpty())
            {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The available platform events for a form element (the form root OR a form item), replicating
     * {@code FormItemInformationService.getAllowedEvents}'s pure-model logic (no form-service
     * dependency): the union of the events of the element's platform BASE type and, when present, its
     * {@code extInfo} SUB-type. The base/ext type name comes from {@link #PLATFORM_TYPE_BY_ECLASS}
     * (the same mapping the platform's {@code BASE_TYPES_OF_FORM_ITEMS_AND_EXT} holds); each name is
     * resolved to its {@code Type} via {@link IEObjectProvider} and its {@code events} collected.
     * <p>Unioning the ext-info type matters for items: e.g. an input field's {@code OnChange} lives on
     * {@code FormFieldExtensionForATextBox} (its {@code InputFieldExtInfo}), not on the bare
     * {@code FormField} base type.</p>
     *
     * <p>Each event is paired with the object that OWNS its handler list. For an item that is the
     * item itself, but a form root's {@code extInfo} is an {@code EventHandlerContainer} of its own
     * and the events it publishes bind INSIDE it - that is where EDT puts a record form's
     * {@code BeforeWriteAtServer} (issue #592, and {@code EventHandlerCollectionModel} does the same
     * split). Item ext-infos hold handler lists too, so an ext-info event binds inside the ext-info -
     * for a Group or a Decoration, which hold no list of their own, that is the only place.</p>
     *
     * <p>The union is incomplete when a non-null mapped type cannot be resolved. Validators then
     * receive no union, while writer callers retain the successfully resolved events.</p>
     */
    private static EventUnion availableEvents(EObject element, Version version)
    {
        if (version == null)
        {
            return new EventUnion(Collections.emptyList(), false);
        }
        IEObjectProvider provider =
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version);
        if (provider == null)
        {
            return new EventUnion(Collections.emptyList(), false);
        }
        // Like EDT's EventHandlerCollectionModel, the element's own type offers events only when the
        // element can hold their bindings; a Group's or a Decoration's events come from its ext-info.
        List<EObject> base = new ArrayList<>();
        boolean complete = !holdsHandlerList(element) || addTypeEvents(provider, element,
            PLATFORM_TYPE_BY_ECLASS.get(element.eClass().getName()), base);
        List<AvailableEvent> events = new ArrayList<>();
        for (EObject event : base)
        {
            events.add(new AvailableEvent(event, element));
        }
        EObject ext = singleReference(element, FEATURE_EXT_INFO);
        if (ext == null)
        {
            return new EventUnion(events, complete);
        }
        List<EObject> extEvents = new ArrayList<>();
        complete &= addTypeEvents(provider, element,
            PLATFORM_TYPE_BY_ECLASS.get(ext.eClass().getName()), extEvents);
        EObject extOwner = holdsHandlerList(ext) ? ext : element;
        for (EObject event : extEvents)
        {
            events.add(new AvailableEvent(event, extOwner));
        }
        return new EventUnion(events, complete);
    }

    /** The successfully resolved events and whether every non-null mapped type resolved. */
    private record EventUnion(List<AvailableEvent> events, boolean complete)
    {
    }

    /** An available form event and the object whose {@code handlers} list its binding belongs in. */
    private static final class AvailableEvent
    {
        final EObject event;
        final EObject owner;

        AvailableEvent(EObject event, EObject owner)
        {
            this.event = event;
            this.owner = owner;
        }
    }

    /** Whether the object carries a {@code handlers} COLLECTION of its own. */
    private static boolean holdsHandlerList(EObject object)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(KEY_HANDLERS);
        return feature instanceof EReference && feature.isMany();
    }

    /**
     * Whether handlers can be bound around {@code element}: in its own list, or in its ext-info's. A
     * Group or a Decoration holds none itself; its events bind inside its ext-info (issue #651).
     */
    static boolean bindsHandlers(EObject element)
    {
        if (holdsHandlerList(element))
        {
            return true;
        }
        EObject ext = singleReference(element, FEATURE_EXT_INFO);
        return ext != null && holdsHandlerList(ext);
    }

    /**
     * Where {@link #bindsHandlers} said no: a declared handler container (element or ext-info) without
     * its list is the model's shape and raises; otherwise the caller's refusal stands.
     */
    private static void raiseIfDeclaredHandlerContainer(EObject element)
    {
        EObject declared = declaresHandlers(element) ? element : null;
        EObject ext = declared == null ? singleReference(element, FEATURE_EXT_INFO) : null;
        if (ext != null && declaresHandlers(ext))
        {
            declared = ext;
        }
        if (declared != null)
        {
            throw modelLacks("The form model's " + declared.eClass().getName() + "." + KEY_HANDLERS //$NON-NLS-1$ //$NON-NLS-2$
                + " is not a handler list."); //$NON-NLS-1$
        }
    }

    /** Whether the form model declares {@code object}'s class a holder of {@code handlers}. */
    private static boolean declaresHandlers(EObject object)
    {
        return "Form".equals(object.eClass().getName()) //$NON-NLS-1$
            || isOrInherits(object.eClass(), ECLASS_EVENT_HANDLER_CONTAINER);
    }

    /**
     * Every handler bound around {@code container}: its own list plus the other half of the
     * root/{@code extInfo} pair, whichever side was handed in.
     *
     * <p>One event has ONE binding, but the two lists are separate objects, so a lookup or a
     * duplicate check that reads only one of them answers about half the form. That is how a second
     * handler was appended to the root for an event already bound inside the extInfo (issue #592),
     * and why a binding EDT wrote there could not be addressed at all.</p>
     */
    private static List<EObject> handlersAroundContainer(EObject container)
    {
        List<EObject> own = referenceList(container, KEY_HANDLERS);
        EObject sibling = null;
        EObject ext = singleReference(container, FEATURE_EXT_INFO);
        if (ext != null && holdsHandlerList(ext))
        {
            sibling = ext;
        }
        else
        {
            EObject parent = container.eContainer();
            if (parent != null && singleReference(parent, FEATURE_EXT_INFO) == container
                && holdsHandlerList(parent))
            {
                sibling = parent;
            }
        }
        if (sibling == null)
        {
            return own;
        }
        List<EObject> all = new ArrayList<>(own);
        all.addAll(referenceList(sibling, KEY_HANDLERS));
        return all;
    }

    /** Resolves a mapped type and appends its events; null means the platform publishes no type. */
    @SuppressWarnings("unchecked")
    private static boolean addTypeEvents(IEObjectProvider provider, EObject context, String typeName,
        List<EObject> accumulator)
    {
        if (typeName == null)
        {
            return true;
        }
        EObject type = resolveTypeName(provider, context, typeName);
        if (type == null)
        {
            return false;
        }
        EStructuralFeature eventsFeat = type.eClass().getEStructuralFeature("events"); //$NON-NLS-1$
        Object value = eventsFeat != null ? type.eGet(eventsFeat) : null;
        if (!(value instanceof List<?>))
        {
            return false; // a resolved type without an events list is the model's shape, not "none"
        }
        accumulator.addAll((List<EObject>)value);
        return true;
    }

    /**
     * Resolves a platform type by name, swapping {@code ManagedForm} &harr; {@code ClientApplication
     * Form} the way the platform does (the managed form's type is {@code ClientApplicationForm} on
     * modern platforms and {@code ManagedForm} on legacy ones).
     */
    private static EObject resolveTypeName(IEObjectProvider provider, EObject context, String typeName)
    {
        if (typeName == null)
        {
            return null;
        }
        EObject type = resolveType(provider, context, typeName);
        if (type == null && TYPE_MANAGED_FORM.equals(typeName))
        {
            type = resolveType(provider, context, "ClientApplicationForm"); //$NON-NLS-1$
        }
        else if (type == null && "ClientApplicationForm".equals(typeName)) //$NON-NLS-1$
        {
            type = resolveType(provider, context, TYPE_MANAGED_FORM);
        }
        return type;
    }

    private static EObject resolveType(IEObjectProvider provider, EObject context, String typeName)
    {
        try
        {
            // createProxy THROWS for a name the provider does not know (it does not return null), so
            // an unknown legacy/modern type name must not abort the lookup - we try the alternative.
            EObject proxy = provider.createProxy(typeName);
            if (proxy == null)
            {
                return null;
            }
            EObject resolved = EcoreUtil.resolve(proxy, context);
            return (resolved == null || resolved.eIsProxy()) ? null : resolved;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Form-element / ext-info EClass name &rarr; platform base-type name, a faithful copy of
     * {@code FormItemInformationService.BASE_TYPES_OF_FORM_ITEMS_AND_EXT} (keyed by EClass NAME so this
     * bundle needs no compile-time form-model dependency). The events of an element are the union over
     * its base EClass and its current {@code extInfo} EClass.
     */
    private static final Map<String, String> PLATFORM_TYPE_BY_ECLASS = buildPlatformTypeMap();

    private static Map<String, String> buildPlatformTypeMap()
    {
        Map<String, String> m = new HashMap<>();
        // Element base types.
        m.put("Form", TYPE_MANAGED_FORM); // modern: ClientApplicationForm (resolveTypeName swaps) //$NON-NLS-1$
        m.put(ECLASS_TABLE, "FormTable"); //$NON-NLS-1$
        m.put(ECLASS_DECORATION, "FormDecoration"); //$NON-NLS-1$
        m.put(ECLASS_FORM_FIELD, ECLASS_FORM_FIELD);
        m.put(ELEM_BUTTON, "FormButton"); //$NON-NLS-1$
        m.put(ECLASS_FORM_GROUP, ECLASS_FORM_GROUP);
        m.put("Addition", "FormItemAddition"); //$NON-NLS-1$ //$NON-NLS-2$
        // Form ext-infos.
        m.put("CatalogFormExtInfo", "ManagedFormExtensionForCatalogs"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("DocumentFormExtInfo", "ManagedFormExtensionForDocuments"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ChartOfCharacteristicTypesFormExtInfo", //$NON-NLS-1$
            "ManagedFormExtensionForChartOfCharacteristicsTypes"); //$NON-NLS-1$
        m.put("ReportFormExtInfo", "ManagedFormExtensionForReports"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ConstantsFormExtInfo", "ManagedFormExtensionForConstants"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("InformationRegisterManagerFormExtInfo", //$NON-NLS-1$
            "ManagedFormExtensionForInformationRegisterRecords"); //$NON-NLS-1$
        m.put("BusinessProcesFormExtInfo", "ManagedFormExtensionForBusinessProcesses"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TaskFormExtInfo", "ManagedFormExtensionForTasks"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SettingsComposerFormExtInfo", "ManagedFormExtensionForSettingsComposer"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("RecordSetFormExtInfo", "ManagedFormExtensionForRecordSet"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ObjectFormExtInfo", "ManagedFormExtensionForObjects"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TableObjectFormExtInfo", "ManagedFormExtensionForExternalDataSourceTableObject"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TableRecordFormExtInfo", "ManagedFormExtensionForExternalDataSourceTableRecord"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CubeRecordFormExtInfo", "ManagedFormExtensionForExternalDataSourceCubeRecord"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CubeRecordSetFormExtInfo", "ManagedFormExtensionForExternalDataSourceCubeRecordSet"); //$NON-NLS-1$ //$NON-NLS-2$
        // Table / decoration ext-infos.
        m.put("DynamicListTableExtInfo", "FormTableExtensionForDynamicList"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put(ECLASS_LABEL_DECORATION_EXT_INFO, "FormDecorationExtensionForALabel"); //$NON-NLS-1$
        m.put("PictureDecorationExtInfo", "FormDecorationExtensionForAPicture"); //$NON-NLS-1$ //$NON-NLS-2$
        // Field ext-infos.
        m.put("LabelFieldExtInfo", "FormFieldExtensionForALabelField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put(ECLASS_INPUT_FIELD_EXT_INFO, "FormFieldExtensionForATextBox"); //$NON-NLS-1$
        m.put("CheckBoxFieldExtInfo", "FormFieldExtensionForACheckBoxField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ImageFieldExtInfo", "FormFieldExtensionForAPictureField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("RadioButtonsFieldExtInfo", "FormFieldExtensionForARadioButtonField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SpreadSheetDocFieldExtInfo", "FormFieldExtensionForASpreadsheetDocumentField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TextDocFieldExtInfo", "FormFieldExtensionForATextDocument"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CalendarFieldExtInfo", "FormFieldExtensionForACalendarField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ProgressBarFieldExtInfo", "FormFieldExtensionForAProgressBarField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("TrackBarFieldExtInfo", "FormFieldExtensionForATrackBarField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ChartFieldExtInfo", "FormFieldExtensionForAChartField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GanttChartFieldExtInfo", "FormFieldExtensionForAGanttChartField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("DendrogramFieldExtInfo", "FormFieldExtensionForADendrogramField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("FlowchartFieldExtInfo", "FormFieldExtensionForAGraphicalSchemaField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("HtmlFieldExtInfo", "FormExtensionForAHTMLDocumentField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("GeographicalMapFieldExtInfo", "FormFieldExtensionForAGeographicalSchemaField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("FormattedDocFieldExtInfo", "FormFieldExtensionForAFormattedDocument"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PDFDocumentFieldExtInfo", "FormExtensionForAPDFDocumentField"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PlannerFieldExtInfo", "FormFieldExtensionForAPlanner"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PeriodFieldExtInfo", "FormFieldExtensionForAPeriodField"); //$NON-NLS-1$ //$NON-NLS-2$
        // Group ext-infos.
        m.put("ColumnGroupExtInfo", "FormGroupExtensionForAGroupOfColumns"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PagesGroupExtInfo", "FormGroupExtensionForPages"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PageGroupExtInfo", "FormGroupExtensionForAPage"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("PopupGroupExtInfo", "FormGroupExtensionForAPopup"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("CommandBarExtInfo", "FormGroupExtensionForACommandBar"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put(ECLASS_USUAL_GROUP_EXT_INFO, "FormGroupExtensionForAUsualGroup"); //$NON-NLS-1$
        // Addition ext-infos.
        m.put("SearchStringAdditionExtInfo", "FormItemAdditionExtensionForSearchString"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("ViewStatusAdditionExtInfo", "FormItemAdditionExtensionForViewStatus"); //$NON-NLS-1$ //$NON-NLS-2$
        m.put("SearchControlAdditionExtInfo", "FormItemAdditionExtensionForSearchControl"); //$NON-NLS-1$ //$NON-NLS-2$
        return Collections.unmodifiableMap(m);
    }

    // ---- element factories (reflective, via the form EPackage) ----------------------------------

    /**
     * The form metamodel does not expose a classifier or feature this writer needs: one of OUR OWN
     * constants failed to resolve against the form EPackage. That is PLATFORM DRIFT, never caller
     * input, so it is raised UNMARKED and keeps its ERROR and its stack.
     * <p>
     * Raised rather than returned on purpose. These writers answer a caller REFUSAL with a message
     * string, and the calling tool marks whatever string comes back as a refusal; a model failure
     * travelling that same channel would be demoted along with them, which is the swallowed
     * API-change class a green suite hides. Raising separates the two at the point of detection
     * instead of guessing later from the text. The wording is unchanged, so the caller still sees
     * the same message via {@code unwrapCauseMessage}.
     *
     * @param message the existing wording
     * @return the exception to throw
     */
    private static IllegalStateException modelLacks(String message)
    {
        return new IllegalStateException(message);
    }

    /** Creates an instance of a mono-typed collection's element EType (attributes / formCommands). */
    private static EObject createFromFeatureType(EObject formModel, String featureName)
    {
        EStructuralFeature feature = formModel.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference))
        {
            return null;
        }
        EClass type = ((EReference)feature).getEReferenceType();
        if (type == null || type.getEPackage() == null)
        {
            return null;
        }
        return type.getEPackage().getEFactoryInstance().create(type);
    }

    /** Creates an instance of a concrete form classifier (FormGroup / Decoration) by name. */
    private static EObject createFromClassifier(EObject formModel, String classifierName)
    {
        EClass itemClass = formEClass(formModel, classifierName);
        if (itemClass == null || itemClass.getEPackage() == null)
        {
            return null;
        }
        return itemClass.getEPackage().getEFactoryInstance().create(itemClass);
    }

    /** Sets the attribute's valueType to a fresh empty TypeDescription (the form default type). */
    private static void setDefaultValueType(EObject attribute)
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
     * Sets the managed item's type enum + a default extInfo, the way FormObjectFactory does. A
     * GROUP's type is the validated explicit {@code requestedGroupType} when given, otherwise it is
     * derived from the container (the platform's {@code getDefaultGroupType}): a Popup submenu
     * inside command bars / popups / button groups, a Page inside a Pages group, a ColumnGroup
     * inside tables and column groups, a UsualGroup elsewhere.
     */
    private static void initManagedItem(EObject formModel, EObject item, Kind kind, EObject container,
        String requestedGroupType)
    {
        String typeLiteral;
        if (kind == Kind.GROUP)
        {
            typeLiteral = requestedGroupType != null ? requestedGroupType
                : defaultGroupTypeFor(container);
        }
        else
        {
            typeLiteral = TYPE_LITERAL_LABEL;
        }
        String extInfoClassifier = kind == Kind.GROUP
            ? groupExtInfoClassifierFor(typeLiteral) : ECLASS_LABEL_DECORATION_EXT_INFO;
        setEnumFeature(item, FEATURE_TYPE, typeLiteral);
        setExtInfoClassifier(formModel, item, extInfoClassifier);
        if (kind == Kind.DECORATION)
        {
            // The factory's label decoration default (newLabelDecorationExtInfo).
            EObject extInfo = singleReference(item, FEATURE_EXT_INFO);
            if (extInfo != null)
            {
                setEnumFeature(extInfo, KEY_HORIZONTAL_ALIGN, "Left"); //$NON-NLS-1$
            }
        }
    }

    /** The platform's default group type literal for a container ({@code getDefaultGroupType}). */
    private static String defaultGroupTypeFor(EObject container)
    {
        if (isCommandBarContext(container))
        {
            return TYPE_LITERAL_POPUP;
        }
        if (isGroupOfTypeLiteral(container, TYPE_LITERAL_PAGES))
        {
            return TYPE_LITERAL_PAGE;
        }
        if (ECLASS_TABLE.equals(container.eClass().getName())
            || isGroupOfTypeLiteral(container, TYPE_LITERAL_COLUMN_GROUP))
        {
            return TYPE_LITERAL_COLUMN_GROUP;
        }
        return TYPE_LITERAL_USUAL_GROUP;
    }

    /**
     * The concrete extInfo EClass name matching a group type literal (FormObjectFactory's pairs), or
     * {@code null} for the five group types the platform pairs with NO extInfo at all - ContextMenu,
     * AutoCommandBar, Navigator, RowActionsPanel, SelectedItemsActionsPanel ({@code
     * ExtInfoManagementService.createGroupExtInfo} has no case for them). They must answer null rather
     * than fall into the UsualGroup default: {@link #syncItemExtInfo} would otherwise hand a
     * ContextMenu a {@code UsualGroupExtInfo} it must not carry.
     * <p>UsualGroup stays the default for an UNSET / unrecognized literal - a group with no type is a
     * usual group, which is what the create path relies on.
     */
    private static String groupExtInfoClassifierFor(String groupTypeLiteral)
    {
        switch (groupTypeLiteral)
        {
            case TYPE_LITERAL_POPUP:
                return "PopupGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_PAGE:
                return "PageGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_PAGES:
                return "PagesGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_COLUMN_GROUP:
                return "ColumnGroupExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_COMMAND_BAR:
                return "CommandBarExtInfo"; //$NON-NLS-1$
            case TYPE_LITERAL_BUTTON_GROUP:
                return "ButtonGroupExtInfo"; //$NON-NLS-1$
            case "ContextMenu": //$NON-NLS-1$
            case "AutoCommandBar": //$NON-NLS-1$
            case "Navigator": //$NON-NLS-1$
            case "RowActionsPanel": //$NON-NLS-1$
            case "SelectedItemsActionsPanel": //$NON-NLS-1$
                return null;
            default:
                return ECLASS_USUAL_GROUP_EXT_INFO;
        }
    }

    private static EClass formEClass(EObject formModel, String classifierName)
    {
        EPackage pkg = formModel.eClass().getEPackage();
        if (pkg == null)
        {
            return null;
        }
        EClassifier classifier = pkg.getEClassifier(classifierName);
        return (classifier instanceof EClass) ? (EClass)classifier : null;
    }

    // ---- form id allocation and repair ----------------------------------------------------------
    //
    // Three independent axes govern these passes.
    //
    // 1. ALLOCATION is WIDE; repair targets are NARROW. FormIdentifierService.getMaxId (bundle
    //    com._1c.g5.v8.dt.form) scans EcoreUtil.getAllContents(form, true), including transient
    //    containments, and filters for FormItem / AbstractFormAttribute / FormCommand. The max* scans
    //    below mirror that walk. Repair targets stay inside PersistedContents: InvalidItemIdCheck and
    //    FormComparisonParticipant.checkUniqueItemIds use FormItemIterator, while the platform's
    //    command and attribute repairs address their persisted named features. In particular,
    //    layouter-only AutoCommandBar, SelectedItemsActionsPanel and RowActionsPanel instances reserve
    //    item ids but are not repair targets. No transient containment reaches an
    //    AbstractFormAttribute or FormCommand in the form metamodel, so their wide ceilings and narrow
    //    targets currently produce the same maxima while retaining allocator parity.
    //
    // 2. Writes are OWN-ONLY on a merged extension form. Adopted/base-owned objects remain in their
    //    repair scope and reserve their ids, but only an object whose nearest adoption-state holder is
    //    unset may be renumbered.
    //
    // 3. UNIQUENESS SCOPE follows FormComparisonParticipant. Items are form-wide through
    //    checkUniqueItemIds, and commands occupy the single Form.formCommands list. Attribute repair
    //    is split by checkUniqueAttributeIds into three independent list kinds:
    //    Form.attributes (setUniqueAttributeIds), each FormAttribute.columns list
    //    (setUniqueAttributeColumnsIds), and each FormAttributeAdditionalColumns.columns list
    //    (setUniqueAttributeAdditionalColumnsIds). Its getNamedElementsToChangeIds examines only
    //    eContainer.eGet(collectionFeature), so equal attribute ids in different lists are valid.
    //    Replacement allocation remains wide, and one running maximum is shared across those scopes.

    /**
     * The next free form-attribute id = max existing {@code AbstractFormAttribute} id across the whole
     * form + 1. This is a separate EDT id space from {@code FormItem.id}.
     */
    private static int nextAttributeId(EObject formModel)
    {
        EClass attributeClass = formEClass(formModel, ECLASS_ABSTRACT_FORM_ATTRIBUTE);
        if (attributeClass == null)
        {
            return 1;
        }
        int max = maxAttributeIdForAllocation(formModel, attributeClass);
        EObject extensionForm = liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, maxAttributeIdForAllocation(extensionForm, attributeClass));
        }
        return max + 1;
    }

    private static int maxAttributeIdForAllocation(EObject formModel, EClass attributeClass)
    {
        int max = maxAttributeId(formModel, attributeClass);
        if (hasExtensionPeer(formModel) && max < DEFAULT_EXT_FORM_OBJECT_ID)
        {
            return DEFAULT_EXT_FORM_OBJECT_ID;
        }
        return max;
    }

    /**
     * The next free form-command id = max existing {@code FormCommand} id across the whole form + 1.
     * This is a separate EDT id space from both {@code FormItem.id} and
     * {@code AbstractFormAttribute.id}.
     */
    private static int nextCommandId(EObject formModel)
    {
        EClass commandClass = formEClass(formModel, ECLASS_FORM_COMMAND);
        if (commandClass == null)
        {
            return 1;
        }
        int max = maxCommandIdForAllocation(formModel, commandClass);
        EObject extensionForm = liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, maxCommandIdForAllocation(extensionForm, commandClass));
        }
        return max + 1;
    }

    private static int maxCommandIdForAllocation(EObject formModel, EClass commandClass)
    {
        int max = maxCommandId(formModel, commandClass);
        if (hasExtensionPeer(formModel) && max < DEFAULT_EXT_FORM_OBJECT_ID)
        {
            return DEFAULT_EXT_FORM_OBJECT_ID;
        }
        return max;
    }

    /**
     * WIDE on purpose - question 1 of the block comment above: {@code eAllContents()} mirrors the
     * platform's own {@code FormIdentifierService.getMaxId}, which scans
     * {@code EcoreUtil.getAllContents(form, true)}.
     *
     * <p>For the command space this is PARITY rather than a measurable difference: the inferred
     * {@code FormStandardCommand} is not a {@code FormCommand} and carries no {@code id}, and no
     * other transient containment reaches one, so a narrowed scan would return the same number on
     * any form the shipped metamodel can produce. It stays wide so that all three id spaces answer
     * "which ids are taken" exactly as the platform does.</p>
     */
    private static int maxCommandId(EObject formModel, EClass commandClass)
    {
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (commandClass.isInstance(obj))
            {
                max = Math.max(max, intFeature(obj, FEATURE_ID));
            }
        }
        return max;
    }

    /** WIDE on purpose - see {@link #maxCommandId} and the block comment above. */
    private static int maxAttributeId(EObject formModel, EClass attributeClass)
    {
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (attributeClass.isInstance(obj))
            {
                max = Math.max(max, intFeature(obj, FEATURE_ID));
            }
        }
        return max;
    }

    private static boolean hasExtensionPeer(EObject formModel)
    {
        return liveReference(formModel, FEATURE_BASE_FORM) != null
            || liveReference(formModel, FEATURE_EXTENSION_FORM) != null;
    }

    /**
     * Reserves, in {@code seen}, the ids of every candidate this pass may not rewrite, BEFORE the
     * renumbering loop runs. Non-zero item ids follow EDT's
     * {@code FormIdentifierService.hasValidId(FormItem)} rule. Reserving negative ids is inert for
     * attributes and commands, whose passes still keep and allocate only positive ids.
     * <p>
     * Without it the outcome would depend on containment order: an own object visited before the
     * adopted object holding the same id would claim that id and keep it, leaving the collision the
     * pass exists to remove - and the adopted twin can never be moved out of the way. Reserving
     * first makes "an own id avoids every adopted id" hold whichever comes first in the model.
     *
     * @param candidates the pass's candidates, in model order
     * @param seen the id set the renumbering loop allocates around
     */
    private static void reserveAdoptedIds(List<EObject> candidates, Set<Integer> seen)
    {
        for (EObject candidate : candidates)
        {
            int id = intFeature(candidate, FEATURE_ID);
            if (id != 0 && !isFormObjectRenumberable(candidate))
            {
                seen.add(Integer.valueOf(id));
            }
        }
    }

    /**
     * Returns whether id normalization may write to {@code object}. The nearest container (self
     * included) exposing the nullable {@code adopted} feature owns the adoption state; this lets an
     * attribute column inherit the state of its containing attribute without assuming a concrete
     * form-model type. A missing feature preserves the non-extension behaviour.
     *
     * <p>Writing a replacement id into an adopted object marks it changed and materializes merged
     * base-form content into the extension delta, corrupting {@code Form.form} (issue #514).</p>
     */
    private static boolean isFormObjectRenumberable(EObject object)
    {
        for (EObject holder = object; holder != null; holder = holder.eContainer())
        {
            EStructuralFeature adopted = holder.eClass().getEStructuralFeature(FEATURE_ADOPTED);
            if (adopted != null)
            {
                return holder.eGet(adopted) == null;
            }
        }
        return true;
    }

    private static EObject liveReference(EObject owner, String featureName)
    {
        EObject reference = singleReference(owner, featureName);
        return reference != null && !reference.eIsProxy() ? reference : null;
    }

    /**
     * The next free form-item id = max existing {@code FormItem} id across the whole form + 1.
     * WIDE on purpose - see {@link #maxCommandId} and the block comment above. This is the one id
     * space where the computed branches actually carry ids: the layouter's {@code AutoCommandBar},
     * {@code SelectedItemsActionsPanel} and {@code RowActionsPanel} are {@code FormItem}s reachable
     * only through transient containments, and the platform counts them as taken.
     */
    private static int nextItemId(EObject formModel)
    {
        EClassifier formItem = formModel.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        boolean filter = formItem instanceof EClass;
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (filter && !((EClass)formItem).isInstance(obj))
            {
                continue;
            }
            EStructuralFeature idFeature = obj.eClass().getEStructuralFeature(FEATURE_ID);
            if (idFeature != null && obj.eGet(idFeature) instanceof Integer)
            {
                max = Math.max(max, ((Integer)obj.eGet(idFeature)).intValue());
            }
        }
        return max + 1;
    }

    /**
     * Runs the three id repairs, then drops EDT's cached id counters (BM properties) on the form and
     * its live base/extension peer, which share the attribute and command id space, so the designer's
     * next allocation rescans them (issue #723). Package-visible for the unit test.
     */
    static void normalizeFormIds(EObject formModel)
    {
        normalizeFormAttributeIds(formModel);
        normalizeFormItemIds(formModel);
        normalizeFormCommandIds(formModel);
        for (EObject form : new EObject[] { formModel, liveReference(formModel, FEATURE_EXTENSION_FORM),
            liveReference(formModel, FEATURE_BASE_FORM) })
        {
            if (form instanceof IBmObject)
            {
                FormIdentifierService.INSTANCE.clearCaches((IBmObject)form);
            }
        }
    }

    /**
     * Repairs {@code AbstractFormAttribute.id} uniqueness in the platform's independent per-list
     * scopes: the form's {@code attributes}, each attribute's {@code columns}, and each
     * {@code FormAttributeAdditionalColumns.columns}. The designer allocates replacements from one
     * form-wide attribute id space, independent from {@code FormItem.id}, so the wide allocation
     * ceiling and running maximum are shared by every scope.
     *
     * <p>Targets are reached reflectively through persisted named containments only. Each scope gets
     * its own {@code seen} set and reserves its adopted ids before considering own objects.</p>
     * Package-visible for the headless unit test.
     */
    static void normalizeFormAttributeIds(EObject formModel)
    {
        EClass attributeClass = formEClass(formModel, ECLASS_ABSTRACT_FORM_ATTRIBUTE);
        if (attributeClass == null)
        {
            return;
        }

        int max = maxAttributeIdForAllocation(formModel, attributeClass);
        EObject extensionForm = liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, maxAttributeIdForAllocation(extensionForm, attributeClass));
        }
        List<EObject> attributes = persistedAttributeIdScope(formModel, FEATURE_ATTRIBUTES,
            attributeClass);
        max = normalizeFormAttributeIdScope(attributes, max);
        for (EObject attribute : attributes)
        {
            max = normalizeFormAttributeIdScope(
                persistedAttributeIdScope(attribute, FEATURE_COLUMNS, attributeClass), max);
            for (EObject additionalColumns :
                persistedContainmentList(attribute, FEATURE_ADDITIONAL_COLUMNS))
            {
                max = normalizeFormAttributeIdScope(
                    persistedAttributeIdScope(additionalColumns, FEATURE_COLUMNS, attributeClass),
                    max);
            }
        }
    }

    private static int normalizeFormAttributeIdScope(List<EObject> attributes, int max)
    {
        Set<Integer> seen = new HashSet<>();
        reserveAdoptedIds(attributes, seen);
        for (EObject attribute : attributes)
        {
            int id = intFeature(attribute, FEATURE_ID);
            if (id > 0 && seen.add(Integer.valueOf(id)))
            {
                continue;
            }
            if (!isFormObjectRenumberable(attribute))
            {
                continue;
            }
            do
            {
                max++;
            }
            while (max <= 0 || seen.contains(Integer.valueOf(max)));
            setIntFeature(attribute, FEATURE_ID, max);
            seen.add(Integer.valueOf(max));
        }
        return max;
    }

    private static List<EObject> persistedAttributeIdScope(EObject owner, String featureName,
        EClass attributeClass)
    {
        List<EObject> attributes = new ArrayList<>();
        for (EObject child : persistedContainmentList(owner, featureName))
        {
            if (attributeClass.isInstance(child))
            {
                attributes.add(child);
            }
        }
        return attributes;
    }

    /**
     * Returns one persisted containment list by reflective feature name. A missing, computed,
     * transient, non-containment or single-valued feature contributes no list and is never read.
     */
    private static List<EObject> persistedContainmentList(EObject owner, String featureName)
    {
        List<EObject> result = new ArrayList<>();
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || !feature.isMany() || !((EReference)feature).isContainment()
            || feature.isDerived() || feature.isTransient())
        {
            return result;
        }
        for (EObject child : PersistedContents.of(owner))
        {
            if (child.eContainingFeature() == feature)
            {
                result.add(child);
            }
        }
        return result;
    }

    /**
     * Repairs the form-wide {@code FormCommand.id} invariant before validation/export sees the model.
     * The designer allocates these ids through {@code getNextCommandId}; commands have their own id
     * space, independent from form items and form attributes.
     *
     * <p>The ceiling is read WIDE and the repair targets are collected NARROW - see the block
     * comment above. The platform repairs command ids by addressing
     * {@code FormPackage.Literals.FORM__FORM_COMMANDS} outright. The inferred
     * {@code FormStandardCommand} behind the transient {@code FormStandardCommandSource.commands}
     * is NOT a {@code FormCommand} - it extends {@code Command} directly and declares no {@code id}
     * - so it never entered this loop even before the narrowing; this is parity with the platform
     * rather than a change in the numbers produced.</p>
     * Package-visible for the headless unit test.
     */
    static void normalizeFormCommandIds(EObject formModel)
    {
        EClass commandClass = formEClass(formModel, ECLASS_FORM_COMMAND);
        if (commandClass == null)
        {
            return;
        }

        List<EObject> commands = new ArrayList<>();
        int max = maxCommandIdForAllocation(formModel, commandClass);
        EObject extensionForm = liveReference(formModel, FEATURE_EXTENSION_FORM);
        if (extensionForm != null)
        {
            max = Math.max(max, maxCommandIdForAllocation(extensionForm, commandClass));
        }
        for (EObject obj : PersistedContents.descendants(formModel))
        {
            if (!commandClass.isInstance(obj))
            {
                continue;
            }
            commands.add(obj);
        }

        Set<Integer> seen = new HashSet<>();
        reserveAdoptedIds(commands, seen);
        for (EObject command : commands)
        {
            int id = intFeature(command, FEATURE_ID);
            if (id > 0 && seen.add(Integer.valueOf(id)))
            {
                continue;
            }
            if (!isFormObjectRenumberable(command))
            {
                continue;
            }
            do
            {
                max++;
            }
            while (max <= 0 || seen.contains(Integer.valueOf(max)));
            setIntFeature(command, FEATURE_ID, max);
            seen.add(Integer.valueOf(max));
        }
    }

    /**
     * Repairs the form-wide {@code FormItem.id} invariant before validation/export sees the model.
     * The form root's predefined {@code autoCommandBar} has the platform sentinel {@code -1}; every
     * other PERSISTED form item, including designer auto-children such as {@code contextMenu} and
     * {@code extendedTooltip}, keeps any unique non-zero id, matching EDT's
     * {@code FormIdentifierService.hasValidId(FormItem)} rule used by {@code InvalidItemIdCheck}.
     * Zero and duplicate ids receive a new positive id in that same form-wide space. Items that
     * exist only behind a computed containment are left exactly as the layouter made them - they are
     * counted when the ceiling is computed, but never rewritten.
     *
     * <p>This is the pair where the wide/narrow split is observable, so the two jobs run as two
     * separate passes - see the block comment above. The ceiling comes from a WIDE pass, because the
     * layouter's {@code AutoCommandBar}, {@code SelectedItemsActionsPanel} and
     * {@code RowActionsPanel} are {@code FormItem}s that hold real ids behind transient
     * containments and the platform counts them as taken. The repair targets come from a NARROW
     * pass, because the platform's own validation and repair paths (its {@code form-invalid-item-id}
     * diagnostic and its merge-time {@code checkUniqueItemIds}) judge and rewrite only what
     * {@code FormItemIterator} yields, and that follows persisted children only. Renumbering a computed item would write into an object that
     * is never serialized, and - worse - on an id collision between a layouter item and an authored
     * one it would let visit order decide which of the two keeps its id.
     *
     * <p>The form root's own {@code autoCommandBar} is a PERSISTED containment, so it stays visible
     * to the narrow pass and keeps its {@code -1} sentinel. The sentinel still passes through the
     * shared integer setter when the root is adopted; its equality guard avoids dirtying a bar that
     * already holds {@code -1}.</p>
     * Package-visible for the headless unit test.
     */
    static void normalizeFormItemIds(EObject formModel)
    {
        EPackage pkg = formModel.eClass().getEPackage();
        EClassifier formItem = pkg != null ? pkg.getEClassifier(ECLASS_FORM_ITEM) : null;
        if (!(formItem instanceof EClass))
        {
            return;
        }

        EClass formItemClass = (EClass)formItem;
        EObject rootAutoCommandBar = singleReference(formModel, FEATURE_AUTO_COMMAND_BAR);
        int max = maxItemId(formModel, formItemClass, rootAutoCommandBar);
        List<EObject> items = new ArrayList<>();
        for (EObject obj : PersistedContents.descendants(formModel))
        {
            if (formItemClass.isInstance(obj))
            {
                items.add(obj);
            }
        }

        Set<Integer> seen = new HashSet<>();
        if (rootAutoCommandBar != null && formItemClass.isInstance(rootAutoCommandBar))
        {
            setIntFeature(rootAutoCommandBar, FEATURE_ID, -1);
            seen.add(Integer.valueOf(-1));
        }
        reserveAdoptedIds(items, seen);

        for (EObject item : items)
        {
            max = assignItemId(item, rootAutoCommandBar, seen, max);
        }
    }

    /**
     * The highest {@code FormItem.id} anywhere in the LIVE form - the ceiling
     * {@link #normalizeFormItemIds} numbers up from. WIDE on purpose: this answers "which ids are
     * taken", which the platform decides over the whole live model
     * ({@code FormIdentifierService.getMaxId} scans {@code EcoreUtil.getAllContents(form, true)}),
     * so the layouter items behind transient containments must be counted here even though they are
     * never eligible for renumbering.
     *
     * <p>{@code rootAutoCommandBar} is excluded because it carries the platform sentinel
     * {@code -1} rather than an allocated id.</p>
     *
     * @param formModel the form root to scan
     * @param formItemClass the resolved {@code FormItem} EClass
     * @param rootAutoCommandBar the form root's own command bar, or {@code null}
     * @return the highest id found, or {@code 0} when the form holds no numbered item
     */
    private static int maxItemId(EObject formModel, EClass formItemClass, EObject rootAutoCommandBar)
    {
        int max = 0;
        for (TreeIterator<EObject> it = formModel.eAllContents(); it.hasNext();)
        {
            EObject obj = it.next();
            if (formItemClass.isInstance(obj) && obj != rootAutoCommandBar)
            {
                max = Math.max(max, intFeature(obj, FEATURE_ID));
            }
        }
        return max;
    }

    /**
     * Keeps a unique non-zero id, as EDT's {@code FormIdentifierService.hasValidId(FormItem)} does,
     * or assigns {@code item} a new positive id unique within {@code seen}. Skips the form root's
     * {@code autoCommandBar}, which keeps the platform sentinel {@code -1}, then advances and returns
     * the running {@code max}. Early-returns keep the per-item
     * logic free of loop {@code continue}s.
     */
    private static int assignItemId(EObject item, EObject rootAutoCommandBar, Set<Integer> seen, int max)
    {
        if (item == rootAutoCommandBar)
        {
            return max;
        }
        int id = intFeature(item, FEATURE_ID);
        if (id != 0 && seen.add(Integer.valueOf(id)))
        {
            return max;
        }
        if (!isFormObjectRenumberable(item))
        {
            return max;
        }
        do
        {
            max++;
        }
        while (max <= 0 || seen.contains(Integer.valueOf(max)));
        setIntFeature(item, FEATURE_ID, max);
        seen.add(Integer.valueOf(max));
        return max;
    }

    // ---- reflective helpers ---------------------------------------------------------------------

    /** Writes the title for a language CODE into the object's {@code title} EMap (never the name). */
    private static void applyTitle(EObject object, String languageCode, String title)
    {
        if (languageCode == null || title == null || title.isEmpty())
        {
            return;
        }
        EStructuralFeature feature = object.eClass().getEStructuralFeature(FEATURE_TITLE);
        if (feature == null)
        {
            return;
        }
        Object value = object.eGet(feature);
        if (value instanceof EMap<?, ?>)
        {
            @SuppressWarnings("unchecked")
            EMap<String, String> map = (EMap<String, String>)value;
            map.put(languageCode, title);
        }
    }

    /**
     * Finds a form item by its (form-wide unique) programmatic name anywhere in the {@code items}
     * tree, or {@code null}. Used to resolve the owner of an item-level event handler. Must be called
     * on the transaction-bound form model.
     */
    public static EObject findFormItem(EObject formModel, String name)
    {
        return findItem(formModel, name);
    }

    /**
     * Finds a form item by name like {@link #findFormItem}, but REJECTS an ambiguous name (more than
     * one match anywhere in the form-item tree) by throwing a {@code RuntimeException} with a
     * user-facing message instead of silently returning the first match. The strict resolver for
     * write paths that mutate the named item (e.g. re-pointing a button's command). Returns the
     * unique match, or {@code null} when none exists. Call on the tx-bound form model.
     */
    public static EObject findUniqueFormItem(EObject formModel, String name)
    {
        return findUniqueItem(formModel, name);
    }

    /** Finds a form ATTRIBUTE by programmatic name, or {@code null}. Call on the tx-bound form model. */
    public static EObject findFormAttribute(EObject formModel, String name)
    {
        return findByName(referenceList(formModel, FEATURE_ATTRIBUTES), name);
    }

    /** Finds a form COMMAND by programmatic name, or {@code null}. Call on the tx-bound form model. */
    public static EObject findFormCommand(EObject formModel, String name)
    {
        return findByName(referenceList(formModel, FEATURE_FORM_COMMANDS), name);
    }

    /**
     * Whether {@code member} is a form PARAMETER.
     *
     * <p>Asked by the retype guards that are about DATA BINDING - orphaned columns, tables
     * bound to a collection attribute. Those identify their subject by its data path, which is
     * built from the NAME alone, and a parameter shares no namespace with an attribute: a
     * parameter named {@code Rows} therefore answered for the ATTRIBUTE {@code Rows} and its
     * bound table, refusing a perfectly legal retype with a message about a different member
     * (issue #396 review). Nothing binds to a parameter by data path, so those guards simply do
     * not apply to one.</p>
     *
     * @param member the resolved form member, may be {@code null}
     * @return {@code true} for a FormParameter
     */
    public static boolean isFormParameter(EObject member)
    {
        return member != null && isOrInherits(member.eClass(), ECLASS_FORM_PARAMETER);
    }

    /**
     * Finds a form PARAMETER by programmatic name, or {@code null}. Call on the tx-bound form
     * model. A parameter lives in the form's own {@code parameters} containment, so - like an
     * attribute and a command, and unlike every visual kind - it is never found in the items tree.
     *
     * @param formModel the tx-bound form content model
     * @param name the programmatic name
     * @return the parameter, or {@code null}
     */
    public static EObject findFormParameter(EObject formModel, String name)
    {
        return findByName(referenceList(formModel, FEATURE_PARAMETERS), name);
    }

    /**
     * Finds a COLUMN of a collection-typed form attribute by programmatic name, or {@code null}.
     * A column lives in its owner's own {@code columns} namespace - not the form-wide item tree - so
     * a name check for a column has to be made here rather than against the items (issue #381).
     *
     * @param attribute the OWNING form attribute, tx-bound
     * @param name the column's programmatic name
     * @return the column, or {@code null} when the attribute has no such column
     */
    public static EObject findColumn(EObject attribute, String name)
    {
        return findByName(referenceList(attribute, FEATURE_COLUMNS), name);
    }

    private static EObject additionalColumnEntry(EObject owner, List<String> segments)
    {
        for (EObject entry : referenceList(owner, FEATURE_ADDITIONAL_COLUMNS))
        {
            if (sameDataPath(singleReference(entry, FEATURE_TABLE_PATH), segments))
            {
                return entry;
            }
        }
        return null;
    }

    /** Finds a name in the addressed direct/additional column namespace. */
    public static EObject findColumn(EObject formModel, FormMemberRef ref, String name)
    {
        return findByName(columnSiblingsOf(formModel, ref), name);
    }

    /** The addressed column namespace, empty when the owner or additional-column entry is absent. */
    public static EList<EObject> columnSiblingsOf(EObject formModel, FormMemberRef ref)
    {
        EObject owner = findFormAttribute(formModel, ref.ownerAttributeName);
        EObject container = ref.isAdditionalColumn()
            ? additionalColumnEntry(owner, ref.additionalTablePath()) : owner;
        return referenceList(container, FEATURE_COLUMNS);
    }

    /** Advice for an additional-column miss, read while the form is tx-bound. */
    public static String additionalColumnAdvice(EObject formModel, FormMemberRef ref)
    {
        EObject owner = findFormAttribute(formModel, ref.ownerAttributeName);
        if (owner == null)
        {
            return ": form attribute '" + ref.ownerAttributeName + "' does not exist"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasCollectionValueType(owner))
        {
            return ": attribute '" + stringFeature(owner, FEATURE_NAME) + "' is an in-memory collection (" //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", valueTypeNames(owner)) + "); its columns are addressed as '...Attribute." //$NON-NLS-1$ //$NON-NLS-2$
                + stringFeature(owner, FEATURE_NAME) + ".Column.<Name>'"; //$NON-NLS-1$
        }
        List<String> paths = new ArrayList<>();
        for (EObject entry : referenceList(owner, FEATURE_ADDITIONAL_COLUMNS))
        {
            paths.add(Objects.toString(tablePathOfEntry(entry), "")); //$NON-NLS-1$
        }
        return ": attribute '" + stringFeature(owner, FEATURE_NAME) + "' has no additional column '" + ref.name //$NON-NLS-1$ //$NON-NLS-2$
            + "' under '" + stringFeature(owner, FEATURE_NAME) + '.' + String.join(".", ref.tablePathSegments) //$NON-NLS-1$ //$NON-NLS-2$
            + "'; its additional-column paths are: " + (paths.isEmpty() ? "(none)" : String.join(", ", paths)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** Ref-aware advice keeps an additional-column miss within its own namespace. */
    public static String kindMismatchAdvice(EObject formModel, FormMemberRef ref, String normFqn)
    {
        return ref.isAdditionalColumn() ? additionalColumnAdvice(formModel, ref)
            : kindMismatchAdvice(formModel, ref.kindToken, ref.name, normFqn);
    }

    /**
     * Resolves a form member EObject from a parsed member ref on the tx-bound form model: ATTRIBUTE
     * &rarr; the attributes list, COMMAND &rarr; the formCommands list, anything else (Field / Button /
     * Group / Decoration / Table / ...) &rarr; the items tree by name. Returns {@code null} if no such
     * member exists. A handler ref is NOT a member - resolve it via {@link #findFormHandler} on the
     * appropriate container.
     *
     * <p>The KIND is part of the resolution, not a hint: the items tree is searched by NAME (names are
     * form-wide unique across kinds), so the match is accepted only when its concrete EClass really
     * denotes the requested kind ({@link #matchesKindToken}). A foreign kind
     * ({@code ...Form.F.Button.Price} for a FIELD named {@code Price}) and a misspelt one
     * ({@code Fielld.Price}) therefore resolve to {@code null} instead of silently addressing the
     * element that happens to bear the name - which sent {@code delete_metadata} at the wrong element
     * (issue #343). {@link #kindMismatchAdvice} turns that {@code null} into an error that names the
     * kind the element actually has.</p>
     */
    public static EObject resolveFormMember(EObject formModel, FormMemberRef ref)
    {
        Kind kind = kindForToken(ref.kindToken);
        if (ref.isAttributeColumn())
        {
            return findByName(columnSiblingsOf(formModel, ref), ref.name);
        }
        if (kind == Kind.COLUMN)
        {
            // A bare 'Column.Name' names no owner, so it addresses nothing. Falling through would
            // reach findFormItem and silently hit a VISUAL ITEM of the same name - the caller would
            // then edit or delete the wrong element (issue #295).
            return null;
        }
        if (kind == Kind.ATTRIBUTE)
        {
            // The attributes / formCommands containments are kind-scoped by construction: nothing of
            // another kind can be found in them, so no extra check is needed (nor possible - the
            // AbstractFormAttribute / FormCommand EClasses carry no addressable item kind).
            return findFormAttribute(formModel, ref.name);
        }
        if (kind == Kind.COMMAND)
        {
            return findFormCommand(formModel, ref.name);
        }
        if (kind == Kind.PARAMETER)
        {
            // Kind-scoped by construction, like attributes and commands (issue #396).
            return findFormParameter(formModel, ref.name);
        }
        EObject item = findFormItem(formModel, ref.name);
        return matchesKindToken(item, ref.kindToken) ? item : null;
    }

    /**
     * {@link #resolveFormMember} with the STRICT item lookup: an AMBIGUOUS name (several items bearing
     * it anywhere in the form-item tree) is rejected with a {@code RuntimeException} instead of
     * silently returning the first match. THE entry point for a write path that mutates the addressed
     * item structurally (a move, a button's command re-point) - it applies the same kind check, so
     * those paths cannot end up resolving by name alone (issue #343).
     *
     * @param formModel the tx-bound form content model
     * @param ref the parsed member reference
     * @return the resolved member, or {@code null} when none of that name AND kind exists
     */
    public static EObject resolveUniqueFormMember(EObject formModel, FormMemberRef ref)
    {
        Kind kind = kindForToken(ref.kindToken);
        if (kind == Kind.ATTRIBUTE)
        {
            return findFormAttribute(formModel, ref.name);
        }
        if (kind == Kind.COMMAND)
        {
            return findFormCommand(formModel, ref.name);
        }
        if (kind == Kind.PARAMETER)
        {
            return findFormParameter(formModel, ref.name);
        }
        EObject item = findUniqueItem(formModel, ref.name);
        return matchesKindToken(item, ref.kindToken) ? item : null;
    }

    /**
     * Whether {@code element} really is of the KIND that {@code kindToken} names.
     *
     * <p>The item lookup behind a form address finds an item by NAME alone, so without this check a
     * foreign kind ({@code Button.} for a FIELD) or a misspelt one ({@code Fielld.}) passes as
     * resolved. Used by {@link #resolveFormMember} for the leaf and by
     * {@link #resolveHandlerContainer} for the OWNER of an item-level handler address
     * ({@code ...Form.F.Button.Price.Handler.OnChange}).</p>
     *
     * @param element the resolved form element, may be {@code null}
     * @param kindToken the kind token the address named, may be {@code null}
     * @return {@code true} only when the element's EClass denotes exactly the named kind (see
     *     {@link #addressableKindOf}); {@code false} for a wrong or unrecognized token, and for an
     *     EClass no token denotes at all
     */
    public static boolean matchesKindToken(EObject element, String kindToken)
    {
        if (element == null)
        {
            return false;
        }
        Kind requested = kindForToken(kindToken);
        if (requested == null)
        {
            // An unrecognized kind token addresses nothing: it cannot be the kind of anything.
            return false;
        }
        // An EClass NO token denotes matches NO token either. Accepting "any recognized token" for it
        // looked like a harmless way to keep such an element reachable, but a token that addresses an
        // element it does not describe is the whole defect of issue #343: it let
        // '...Button.<a table Addition>' through to EcoreUtil.remove, deleting an element under a kind
        // it plainly is not. Reachability is not worth a destructive wrong-kind address.
        return addressableKindOf(element.eClass()) == requested;
    }

    /**
     * The {@link Kind} whose token addresses an element of this form-model EClass, or {@code null} for
     * an EClass no kind token denotes. Distinct from {@link #kindForEClass}, which is deliberately
     * limited to the kinds that carry PLACEMENT rules.
     *
     * <p>A kind token denotes an EClass and addresses that EClass AND its subclasses - which is what
     * gives the designer's own children a supported address without a token of their own. The
     * {@code FormItem} hierarchy of the form model (identical on 2025.2 and 2026.1) is:</p>
     * <pre>
     * FormItem
     *   Group (abstract)    -&gt; FormGroup, ContextMenu, AutoCommandBar,
     *                          SelectedItemsActionsPanel, RowActionsPanel  =&gt; token Group
     *   DataItem (abstract) -&gt; Button                                      =&gt; token Button
     *                          FormField                                   =&gt; token Field
     *                          Table                                       =&gt; token Table
     *   Decoration          -&gt; Decoration, ExtendedTooltip                 =&gt; token Decoration
     *   Addition                                                           =&gt; NO token
     * AbstractFormAttribute -&gt; FormAttribute                               =&gt; token Attribute
     *                          FormAttributeColumn                         =&gt; token Column
     * </pre>
     * <p>{@code DataItem} is deliberately NOT used: three different tokens denote its subclasses, so
     * widening to it would let {@code Button.} address a FIELD again - the very bug of issue #343.
     * {@code Group} and {@code Decoration} are each denoted by exactly one token, so every element
     * under them has ONE supported address: {@code ...Group.FormCommandBar} for an auto command bar,
     * {@code ...Decoration.PriceExtendedTooltip} for an extended tooltip.</p>
     *
     * <p>{@code Addition} (a table's search-string / view-status / search-control addition) is the one
     * class no token denotes: it inherits from {@code FormItem} directly, and the platform gives it its
     * own base type too ({@code FormItemAddition}, see {@link #PLATFORM_TYPE_BY_ECLASS}). No FQN
     * addresses it: {@link #matchesKindToken} matches a tokenless class against NO token. Accepting
     * any recognized one to keep it reachable was the same defect one level down - it let
     * {@code ...Button.<addition>} through to the delete path. An addition is created and removed
     * with its table, so nothing needs to address it on its own.</p>
     *
     * <p>ORDERING MATTERS, and one pair is load-bearing: {@code FormAttributeColumn} INHERITS
     * {@code AbstractFormAttribute}, so the COLUMN arm has to be asked FIRST or a column classifies
     * as an ATTRIBUTE and an existing {@code ...Attribute.T.Column.C} reads as unresolved (issue
     * #295). Same rule as the {@code Group} base above: most specific first.</p>
     *
     * @param eClass the EClass of a resolved form element, may be {@code null}
     * @return the addressing kind, or {@code null} when no kind token denotes this EClass
     */
    public static Kind addressableKind(EObject element)
    {
        return element == null ? null : addressableKindOf(element.eClass());
    }

    private static Kind addressableKindOf(EClass eClass)
    {
        if (eClass == null)
        {
            return null;
        }
        if (isOrInherits(eClass, ELEM_BUTTON))        {
            return Kind.BUTTON;
        }
        if (isOrInherits(eClass, ECLASS_FORM_FIELD))
        {
            return Kind.FIELD;
        }
        if (isOrInherits(eClass, ECLASS_TABLE))
        {
            return Kind.TABLE;
        }
        if (isOrInherits(eClass, ECLASS_DECORATION))
        {
            return Kind.DECORATION;
        }
        // The abstract Group base first, so every group-like designer child maps to the SAME token as
        // the FormGroup the writer creates; the concrete class is the fallback for a model that does
        // not expose the base.
        if (isOrInherits(eClass, ECLASS_GROUP_BASE) || isOrInherits(eClass, ECLASS_FORM_GROUP))
        {
            return Kind.GROUP;
        }
        // The two NON-item members. They are not in the items tree - the resolvers reach them through
        // their own containment and never ask this - but a caller holding an already-resolved member
        // does ask (the marker filter's exact check), and answering "no kind" for a FormCommand would
        // make a correct '...Command.Print' address look unresolved.
        if (isOrInherits(eClass, ECLASS_FORM_COMMAND))
        {
            return Kind.COMMAND;
        }
        if (isOrInherits(eClass, ECLASS_FORM_PARAMETER))
        {
            return Kind.PARAMETER;
        }
        // A COLUMN is a DATA member and IS addressable ('...Attribute.T.Column.C', issue #295).
        // It MUST be asked before the attribute base it inherits: classify it as ATTRIBUTE and an
        // existing column reads as unresolved. Most specific first - the same rule as the Group base.
        if (isOrInherits(eClass, ECLASS_FORM_ATTRIBUTE_COLUMN))
        {
            return Kind.COLUMN;
        }
        if (isOrInherits(eClass, ECLASS_ABSTRACT_FORM_ATTRIBUTE)
            || isOrInherits(eClass, ECLASS_FORM_ATTRIBUTE))
        {
            return Kind.ATTRIBUTE;
        }
        return null;
    }

    /**
     * Whether {@code eClass} IS the named form EClass or inherits from it. Matched by NAME so this
     * stays reflective (no compile dependency on {@code com._1c.g5.v8.dt.form.model}).
     */
    static boolean isOrInherits(EClass eClass, String eClassName)
    {
        if (eClassName.equals(eClass.getName()))
        {
            return true;
        }
        for (EClass superType : eClass.getEAllSuperTypes())
        {
            if (eClassName.equals(superType.getName()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The actionable tail for an address that {@link #resolveFormMember} /
     * {@link #resolveHandlerContainer} refused: when the form DOES hold a member of that name under a
     * different kind, it names the kind the element actually has and spells the corrected address, so
     * "not found" cannot read as a lie about an element the caller can see in
     * {@code get_metadata_details}. Falls back to naming the unrecognized kind token. Call on the
     * tx-bound form model (it re-reads the model).
     *
     * @param formModel the tx-bound form content model
     * @param kindToken the kind token the address named
     * @param name the member name the address named
     * @param normFqn the whole normalized FQN, used to spell the corrected address; when {@code null}
     *     (or when its segments do not carry the pair) only the {@code Kind.Name} tail is spelled
     * @return the tail to append to the "not found" message, starting with a separator, or an EMPTY
     *     string when there is nothing to add (no same-named member, or the token is fine)
     */
    public static String kindMismatchAdvice(EObject formModel, String kindToken, String name,
        String normFqn)
    {
        return kindMismatchAdvice(formModel, kindToken, name, normFqn, false);
    }

    /**
     * The same advice for the OWNER segment of an ITEM-LEVEL handler address
     * ({@code ...Form.F.<ItemKind>.<Item>.Handler.<Event>}): it retargets the OWNER pair, not the
     * leaf, and never suggests {@code Attribute} - a handler attaches to a form ITEM or a form
     * COMMAND, so pointing at an attribute would hand back an address that cannot resolve either.
     *
     * @param formModel the tx-bound form content model
     * @param ref the parsed handler reference (its {@code itemKindToken} / {@code itemName} are used)
     * @param normFqn the whole normalized FQN
     * @param version the platform version whose type publishes an element's events: a corrected
     *     address is quoted only when the corrected OWNER really accepts the address's event, and
     *     only the platform can answer that
     * @return the tail to append, or an EMPTY string when there is nothing to add
     */
    public static String handlerOwnerKindMismatchAdvice(EObject formModel, FormMemberRef ref,
        String normFqn, Version version)
    {
        if (ref == null || !ref.isItemLevel())
        {
            return ""; //$NON-NLS-1$
        }
        return kindMismatchAdvice(formModel, ref.itemKindToken, ref.itemName, normFqn, true, version);
    }

    private static String kindMismatchAdvice(EObject formModel, String kindToken, String name,
        String normFqn, boolean ownerPosition)
    {
        return kindMismatchAdvice(formModel, kindToken, name, normFqn, ownerPosition, null);
    }

    private static String kindMismatchAdvice(EObject formModel, String kindToken, String name, // NOSONAR signature is inherent: the model, the pair to judge, the whole address, the position and the platform version all vary independently
        String normFqn, boolean ownerPosition, Version version)
    {
        Kind requested = kindForToken(kindToken);
        // The member the caller NAMED wins over the first namespace that happens to hold the
        // name. Attributes, commands and parameters have INDEPENDENT namespaces, so one name can
        // denote two members; answering about the other one is a true sentence about the wrong
        // thing ('...Parameter.Rows.Handler.X' explained the ATTRIBUTE Rows). Only these three are
        // asked - the visual kinds share the one item tree, where actualKindOf is already exact.
        Kind named = ownNamespaceMemberOf(formModel, requested, name) == null ? null : requested;
        Kind actual = named != null ? named : actualKindOf(formModel, name);
        if (actual == Kind.ATTRIBUTE && ownerPosition)
        {
            // Honest, and NOT a corrected address: an attribute has no handlers containment, so
            // '...Attribute.<name>.Handler.<event>' would be just as unresolvable.
            return " - there IS a form ATTRIBUTE with this name, but an event handler attaches to a " //$NON-NLS-1$
                + "form ITEM or a form COMMAND, never to an attribute."; //$NON-NLS-1$
        }
        if (actual == Kind.PARAMETER && ownerPosition)
        {
            // Same shape, same honesty: a FormParameter has name / valueType / keyParameter /
            // comment and no handlers containment at all. Without this the owner lookup falls
            // through to the ITEMS tree and reports an existing parameter as a missing item
            // (issue #396 review).
            return " - there IS a form PARAMETER with this name, but an event handler attaches " //$NON-NLS-1$
                + "to a form ITEM or a form COMMAND; a parameter carries no events."; //$NON-NLS-1$
        }
        EObject tokenless = actual == null ? findFormItem(formModel, name) : null;
        if (tokenless != null)
        {
            // The element exists but NO kind token denotes its class. Naming a token here would be
            // inventing one; name the CLASS instead, from the model, so a form-model class added by a
            // later platform version is described as itself rather than as a table addition.
            String eClassName = tokenless.eClass().getName();
            String what = ECLASS_ADDITION.equals(eClassName)
                ? "a table addition (search string / view status / search control), which is created " //$NON-NLS-1$
                    + "and removed together with its table" //$NON-NLS-1$
                : "a " + eClassName; //$NON-NLS-1$
            return " - there IS an element with this name, but it is " + what //$NON-NLS-1$
                + ", and no kind token addresses it."; //$NON-NLS-1$
        }
        if (actual != null && actual != requested)
        {
            String correct = englishTokenOf(actual);
            String candidate =
                retargetedCandidate(normFqn, kindToken, name, correct, ownerPosition, actual);
            String corrected = candidate == null ? null
                : acceptedAddress(formModel, candidate, ownerPosition, version);
            // Quote a whole address ONLY when this writer would really act on it. A candidate that
            // existed and was refused was refused by the OWNER, over its event - say that, without
            // naming any event: which events an element carries is the platform's answer, not ours.
            return " - there IS an element with this name, but it is " //$NON-NLS-1$
                + (actual == Kind.ATTRIBUTE ? "an " : "a ") + correct //$NON-NLS-1$ //$NON-NLS-2$
                + (corrected == null
                    ? ". Address it with the '" + correct + "' kind" //$NON-NLS-1$ //$NON-NLS-2$
                        + noAddressReason(candidate != null && ownerPosition, correct)
                    : ". Use '" + corrected + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (requested == null)
        {
            return " - '" + kindToken + "' is not a form element kind. Use one of: Attribute / " //$NON-NLS-1$ //$NON-NLS-2$
                + "Command / Parameter / Field / Button / Group / Decoration / Table."; //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    /**
     * The corrected address to quote back - and it must RESOLVE, not merely carry the right kind. A
     * form COMMAND owns exactly one handler slot, its Action, so retargeting only the kind of
     * {@code ...Button.Refresh.Handler.OnChange} would hand back {@code ...Command.Refresh.Handler.
     * OnChange}, which {@link #findFormHandler} rejects for a command. The event leaf is corrected
     * with it.
     */
    private static String retargetedCandidate(String normFqn, String kindToken, // NOSONAR signature is inherent: the address, the pair to replace, the position and the actual kind all vary independently
        String name, String correct, boolean ownerPosition, Kind actual)
    {
        String retargeted = retargetKindSegment(normFqn, kindToken, name, correct, ownerPosition);
        if (retargeted == null)
        {
            // The FQN did not carry the pair where its shape says it must, so there is NO whole
            // address to correct. Returning a '<Kind>.<Name>' tail here would be worse than nothing:
            // parse() rejects it, and the Action rewrite below would mistake the element NAME for an
            // event leaf. The caller names the kind instead of quoting a fake address.
            return null;
        }
        String corrected = retargeted;
        if (ownerPosition && actual == Kind.COMMAND)
        {
            int lastDot = retargeted.lastIndexOf('.');
            corrected = lastDot < 0 ? retargeted
                : retargeted.substring(0, lastDot + 1) + COMMAND_ACTION_EVENT;
        }
        return corrected;
    }

    /**
     * The candidate address, or {@code null} when this writer would NOT act on it. Asking
     * {@code parse()} alone answers "does the string parse", not "will the address work" - and the
     * addresses we hand out are COMBINATIONS, where only the second question matters. Both branches
     * put it to the same code that would judge the retried call.
     */
    private static String acceptedAddress(EObject formModel, String candidate, boolean ownerPosition,
        Version version)
    {
        return ownerPosition ? correctedHandlerAddress(formModel, candidate, version)
            : addressOfResolvedMember(formModel, candidate);
    }

    /** The corrected MEMBER address, or {@code null} when it would not resolve to a member. */
    private static String addressOfResolvedMember(EObject formModel, String corrected)
    {
        FormMemberRef ref = parse(corrected);
        return ref == null || resolveFormMember(formModel, ref) == null ? null : corrected;
    }

    /**
     * The corrected HANDLER address, or {@code null} when the retried call would still fail. The
     * owner must resolve, and the event leaf must fit that owner: {@link #findFormHandler} gives a
     * form COMMAND a single {@code Action} slot and every other container its {@code handlers}
     * feature, so {@code Action} belongs to a command and to nothing else. Correcting only the OWNER
     * kind of {@code ...Command.Price.Handler.Action} (where {@code Price} is a FIELD) would hand
     * back {@code ...Field.Price.Handler.Action} - right about the kind, impossible about the event.
     */
    private static String correctedHandlerAddress(EObject formModel, String corrected,
        Version version)
    {
        FormMemberRef ref = parse(corrected);
        EObject owner = ref == null ? null : resolveHandlerContainer(formModel, ref);
        return owner != null && ownerAcceptsHandlerLeaf(owner, ref.name, version) ? corrected : null;
    }

    /**
     * Whether {@code owner} would really accept a handler addressed at {@code leaf} - asked of the
     * MODEL, mirroring {@link #createHandler}'s own acceptance, so a suggested address cannot promise
     * what the retried call will refuse.
     *
     * <p>The two branches are chosen STRUCTURALLY, not from a list of names. A container that carries
     * a {@code handlers} COLLECTION takes the events its platform type publishes - so the question is
     * put to {@link #availableEvents}, exactly as {@code createHandler} puts it, and whatever the
     * platform says is the answer. A container without that collection carries a single, anonymous
     * handler slot instead (a form command's {@code action} containment); the MODEL gives that slot no
     * event name, so an FQN has to spell it with the action token. That one name is the spelling of a
     * model slot - the same one {@code createCommandAction} accepts - not a membership test against a
     * remembered list of events.</p>
     *
     * @param owner the resolved handler container
     * @param leaf the event name the address ends with
     * @param version the platform version whose type publishes the events; {@code null} makes the
     *     events unknowable, and an unknowable event is not advertised
     * @return {@code true} only when this owner really takes a handler for this leaf
     */
    private static boolean ownerAcceptsHandlerLeaf(EObject owner, String leaf, Version version)
    {
        if (!bindsHandlers(owner))
        {
            return owner.eClass().getEStructuralFeature(FEATURE_ACTION) != null && isActionToken(leaf);
        }
        for (AvailableEvent candidate : availableEvents(owner, version).events())
        {
            EObject event = candidate.event;
            if (leaf.equalsIgnoreCase(eventNameOf(event, false))
                || leaf.equalsIgnoreCase(eventNameOf(event, true)))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The clause that replaces a corrected address when there is none to quote: it must say something
     * TRUE about why. The only statically decidable mismatch is the {@code Action} leaf, which is a
     * form command's own event and which no other kind of element carries.
     */
    private static String noAddressReason(boolean leafRefused, String correct)
    {
        return leafRefused
            ? ", and with an event that kind carries - the one in this address is not among " //$NON-NLS-1$
                + "the events a " + correct + " publishes." //$NON-NLS-1$
            : "."; //$NON-NLS-1$
    }

    /**
     * The kind a member of this name actually has on the form - the items tree first (its names are
     * form-wide unique), then the attributes and formCommands containments - or {@code null} when no
     * member bears the name or its EClass carries no addressable kind.
     */
    private static Kind actualKindOf(EObject formModel, String name)
    {
        if (formModel == null || name == null)
        {
            return null;
        }
        EObject item = findFormItem(formModel, name);
        if (item != null)
        {
            return addressableKindOf(item.eClass());
        }
        if (findFormAttribute(formModel, name) != null)
        {
            return Kind.ATTRIBUTE;
        }
        if (findFormCommand(formModel, name) != null)
        {
            return Kind.COMMAND;
        }
        return findFormParameter(formModel, name) != null ? Kind.PARAMETER : null;
    }

    /**
     * The member of exactly {@code kind} bearing {@code name}, for the three kinds that own a
     * containment of their own ({@code attributes} / {@code formCommands} / {@code parameters}),
     * or {@code null} for any other kind - the visual ones all live in the single items tree.
     */
    private static EObject ownNamespaceMemberOf(EObject formModel, Kind kind, String name)
    {
        if (kind == Kind.ATTRIBUTE)
        {
            return findFormAttribute(formModel, name);
        }
        if (kind == Kind.COMMAND)
        {
            return findFormCommand(formModel, name);
        }
        if (kind == Kind.PARAMETER)
        {
            return findFormParameter(formModel, name);
        }
        return null;
    }

    /** The canonical English FQN token for a kind (what the corrected address is spelled with). */
    private static String englishTokenOf(Kind kind)
    {
        switch (kind)
        {
            case ATTRIBUTE:
                return "Attribute"; //$NON-NLS-1$
            case COMMAND:
                return "Command"; //$NON-NLS-1$
            case GROUP:
                return "Group"; //$NON-NLS-1$
            case DECORATION:
                return "Decoration"; //$NON-NLS-1$
            case FIELD:
                return "Field"; //$NON-NLS-1$
            case BUTTON:
                return "Button"; //$NON-NLS-1$
            case PARAMETER:
                return "Parameter"; //$NON-NLS-1$
            default:
                return "Table"; //$NON-NLS-1$
        }
    }

    /**
     * The FQN with its {@code <kindToken>.<name>} pair re-spelled to {@code <correct>.<name>} - the
     * corrected address to quote back. The pair's position is DERIVED from the address shape, never
     * searched for: the LEAF pair is the last two segments, the OWNER pair of an item-level handler
     * address ({@code ...Button.Price.Handler.OnChange}) the two before {@code Handler.<Event>}. A
     * search would pick the wrong pair whenever the same {@code Kind.Name} spelling occurs twice in
     * one FQN (an item named after an event).
     *
     * @return the whole corrected FQN, or {@code null} when the FQN is absent or does not carry the
     *     pair where the shape says it must - the caller then quotes the {@code <correct>.<name>} tail
     *     instead of treating a partial string as an address
     */
    private static String retargetKindSegment(String normFqn, String kindToken, String name,
        String correct, boolean ownerPosition)
    {
        if (normFqn == null || kindToken == null || name == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        int kindAt = p.length - (ownerPosition ? 4 : 2);
        if (kindAt < 0 || !kindToken.equalsIgnoreCase(p[kindAt]) || !name.equalsIgnoreCase(p[kindAt + 1]))
        {
            return null;
        }
        p[kindAt] = correct;
        return String.join(".", p); //$NON-NLS-1$
    }

    /**
     * Whether {@code member} - the element {@link #resolveFormMember} returned for {@code ref} -
     * really is of the KIND the FQN asked for. The ref-level form of {@link #matchesKindToken}, and
     * the SAME verdict: there is one strict answer to "does this address name this element", shared
     * by the write tools and by the exact marker filter.
     *
     * <p>Since issue #343 {@link #resolveFormMember} applies this check ITSELF - a foreign kind
     * ({@code ...Form.F.Button.Price} for the FIELD {@code Price}) and an unrecognized one
     * ({@code Fielld.Price}) resolve to {@code null} rather than to whatever bears the name. Asking
     * again here is therefore a re-statement, not a second gate: it is kept for a caller that holds
     * an already-resolved member and a ref, and must decide without re-resolving.</p>
     *
     * @param member the resolved member, may be {@code null}
     * @param ref the parsed member reference {@code member} was resolved from, may be {@code null}
     * @return {@code true} only when the member exists and its EClass denotes exactly the requested
     *     kind (see {@link #addressableKindOf}: a token denotes an EClass and addresses its
     *     subclasses, so an {@code AutoCommandBar} answers to {@code Group}); {@code false} for a
     *     wrong or unrecognized kind token, and for a class no token denotes at all
     */
    public static boolean matchesRequestedKind(EObject member, FormMemberRef ref)
    {
        return ref != null && matchesKindToken(member, ref.kindToken);
    }

    /**
     * Finds the event handler bound to {@code eventName} (English or Russian, case-insensitive) on
     * {@code container} (the form root or a form item), or {@code null}. Used to delete a handler by
     * the event its FQN names. Call on the tx-bound form model.
     */
    public static EObject findFormHandler(EObject container, String eventName)
    {
        if (ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            // A command's single handler slot: its contained action (removing it clears the binding).
            if (!isActionToken(eventName))
            {
                return null;
            }
            return singleReference(container, FEATURE_ACTION);
        }
        if (!bindsHandlers(container))
        {
            return null;
        }
        EObject listOwner = holdsHandlerList(container) ? container
            : singleReference(container, FEATURE_EXT_INFO);
        EStructuralFeature handlersFeat = listOwner.eClass().getEStructuralFeature(KEY_HANDLERS);
        EClass ehType = ((EReference)handlersFeat).getEReferenceType();
        EStructuralFeature evFeat = ehType != null ? ehType.getEStructuralFeature(FEATURE_EVENT) : null;
        for (EObject handler : handlersAroundContainer(container))
        {
            Object ev = evFeat != null ? handler.eGet(evFeat) : null;
            if (ev instanceof EObject
                && (eventName.equalsIgnoreCase(stringFeature((EObject)ev, FEATURE_NAME))
                    || eventName.equalsIgnoreCase(stringFeature((EObject)ev, FEATURE_NAME_RU))))
            {
                return handler;
            }
        }
        return null;
    }

    /**
     * The event-name spellings of an event handler: the English {@code name} and the Russian
     * {@code nameRu} of the {@code event} it is bound to, blanks and duplicates dropped, English
     * first.
     *
     * <p>{@link #findFormHandler} matches EITHER spelling, so the token a caller searched with says
     * nothing about the one the model (and anything rendered from it) actually carries. A caller that
     * must name the matched event afterwards - e.g. to scope a marker query by the address EDT really
     * renders - has to ask the handler instead of reusing its own input. A handler slot with no
     * {@code event} reference (a form COMMAND's Action) yields an empty list.</p>
     *
     * <p>Reflective, so no compile-time form-model dependency. Call on the tx-bound form model.</p>
     *
     * @param handler the event handler, may be {@code null}
     * @return the event's spellings (never {@code null}; possibly empty)
     */
    public static List<String> eventNameSpellings(EObject handler)
    {
        if (handler == null)
        {
            return new ArrayList<>(2);
        }
        EStructuralFeature eventFeat = handler.eClass().getEStructuralFeature(FEATURE_EVENT);
        Object event = eventFeat instanceof EReference ? handler.eGet(eventFeat) : null;
        return event instanceof EObject ? eventSpellings((EObject)event) : new ArrayList<>(2);
    }

    /**
     * Whether an existing handler is bound to the SAME event as the one being written. Object
     * identity is not enough: a change of ext-info kind carries the handlers over to the new node
     * ({@code copyDataOfSameFeatures}), and they keep pointing at the PREVIOUS platform type's event
     * object while a fresh resolution answers with the new type's - two objects, one event, and a
     * duplicate the identity test would wave through.
     */
    private static boolean boundToSameEvent(EObject handler, EObject event, List<String> spellings)
    {
        EStructuralFeature eventFeat = handler.eClass().getEStructuralFeature(FEATURE_EVENT);
        Object bound = eventFeat instanceof EReference ? handler.eGet(eventFeat) : null;
        if (bound == event)
        {
            return true;
        }
        if (!(bound instanceof EObject) || spellings.isEmpty())
        {
            return false;
        }
        for (String spelling : eventSpellings((EObject)bound))
        {
            if (spellings.contains(spelling))
            {
                return true;
            }
        }
        return false;
    }

    /** Both spellings an event answers to, English first; empty when it names itself neither way. */
    private static List<String> eventSpellings(EObject event)
    {
        List<String> names = new ArrayList<>(2);
        if (event == null)
        {
            return names;
        }
        for (String feature : new String[] {FEATURE_NAME, FEATURE_NAME_RU})
        {
            String name = stringFeature(event, feature);
            if (name != null && !name.isEmpty() && !names.contains(name))
            {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The event-leaf spellings the ADDRESS of a resolved handler can be written with - i.e. the
     * spellings a marker location for that handler may end in.
     *
     * <p>For the form root or a form ITEM this is the bound event's own
     * {@link #eventNameSpellings}. A form COMMAND, however, carries no platform event at all - its
     * single handler slot IS the {@code action} containment - so that list would be empty and a
     * caller scoping by it would be left with nothing but the spelling it happened to type. The
     * command's leaf is a FIXED token instead: {@link #findFormHandler} accepts the English
     * {@code Action} and its Russian equivalent alike, so BOTH are returned and an address written
     * in either language still scopes a project rendered in the other.</p>
     *
     * <p>The command is recognized by the resolved container's own EClass - the same criterion
     * {@link #findFormHandler} branches on, and the one a {@code Command} kind token is routed to by
     * {@link #resolveHandlerContainer}.</p>
     *
     * <p>Reflective, so no compile-time form-model dependency. Call on the tx-bound form model.</p>
     *
     * @param container the resolved handler container (the form root, a form item or a form command),
     *     may be {@code null}
     * @param handler the matched handler slot, may be {@code null}
     * @return the spellings, English first, without duplicates (never {@code null})
     */
    public static List<String> handlerEventSpellings(EObject container, EObject handler)
    {
        if (container != null && ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            return Arrays.asList(COMMAND_ACTION_EVENT, RU_ACTION);
        }
        return eventNameSpellings(handler);
    }

    // ---- rebind: change an EXISTING handler's procedure / a button's command --------------------

    /**
     * Re-points an EXISTING event handler on {@code container} (the form root, a form item or a form
     * COMMAND) to a different BSL procedure. For an item / the form root it finds the handler bound
     * to {@code eventName} (English or Russian, case-insensitive) and overwrites its procedure
     * {@code name}; for a form command ({@code ...Command.X.Handler.Action}) the single Action's
     * contained {@code CommandHandler} is renamed. Does NOT bind a new event (that is
     * {@code create_metadata} via {@link #createHandler}); a missing handler is reported so the caller
     * can steer the user to create it - except a command action that EXISTS without a single handler
     * (an extension's interception list, or an action holding no handler at all), which create_metadata
     * would refuse, so its refusal names the removal first (issue #628). Reflective, so no
     * compile-time form-model dependency. Call on the tx-bound form model.
     *
     * @param container the form root, the owning form item or the form command (already resolved on
     *     the tx-bound model, see {@link #resolveHandlerContainer})
     * @param eventName the event whose handler to rebind (e.g. {@code OnChange}, or {@code Action}
     *     for a command)
     * @param procName the new BSL handler procedure name (must be non-blank)
     * @return {@code null} on success, or a human-readable error message
     */
    public static String rebindHandler(EObject container, String eventName, String procName)
    {
        if (ECLASS_FORM_COMMAND.equals(container.eClass().getName()))
        {
            // A command's single handler "event" is its Action: rename the CommandHandler inside the
            // action containment (the pair createCommandAction builds).
            if (procName == null || procName.isEmpty())
            {
                return "Provide the new handler procedure name in the 'procedure' property " //$NON-NLS-1$
                    + "(e.g. {name:'procedure', value:'PriceOnChange'})."; //$NON-NLS-1$
            }
            if (!isActionToken(eventName))
            {
                return ERR_EVENT_PREFIX + eventName + "' is not valid for a form command" //$NON-NLS-1$
                    + ". Available events: " + COMMAND_ACTION_EVENT; //$NON-NLS-1$
            }
            EObject action = singleReference(container, FEATURE_ACTION);
            EObject handler = action != null ? singleReference(action, FEATURE_HANDLER) : null;
            if (handler == null)
            {
                // Only a MISSING action is bound "first" by create_metadata; an existing one that
                // holds no single handler would be refused there as existing - a loop (issue #628).
                return action == null
                    ? "No event handler for '" + eventName + "' exists on this element to rebind. " //$NON-NLS-1$ //$NON-NLS-2$
                        + "Use create_metadata on the handler FQN to bind it first." //$NON-NLS-1$
                    : commandActionNotRebindable(container, action);
            }
            setStringFeature(handler, FEATURE_NAME, procName);
            return null;
        }
        if (!bindsHandlers(container))
        {
            raiseIfDeclaredHandlerContainer(container);
            return "The form element '" + container.eClass().getName() //$NON-NLS-1$
                + "' cannot hold event handlers."; //$NON-NLS-1$
        }
        if (procName == null || procName.isEmpty())
        {
            return "Provide the new handler procedure name in the 'procedure' property " //$NON-NLS-1$
                + "(e.g. {name:'procedure', value:'PriceOnChange'})."; //$NON-NLS-1$
        }
        EObject handler = findFormHandler(container, eventName);
        if (handler == null)
        {
            return "No event handler for '" + eventName + "' exists on this element to rebind. Use " //$NON-NLS-1$ //$NON-NLS-2$
                + "create_metadata on the handler FQN to bind it first."; //$NON-NLS-1$
        }
        setStringFeature(handler, FEATURE_NAME, procName);
        return null;
    }

    /**
     * Re-points an EXISTING button at a different custom or platform-standard form command. Custom
     * {@code FormCommand}s win over inferred {@code FormStandardCommand}s for an unqualified name;
     * standard commands are read explicitly from the transient {@code commands} feature of the
     * button's owning Table/FormField and the form root. Reflective, so no compile-time form-model
     * dependency. Call on the tx-bound form model.
     *
     * @param formModel the editable form content model (tx-bound)
     * @param button the button form item (already resolved on the tx-bound model)
     * @param commandName the name of the existing form command to point the button at
     * @return {@code null} on success, or a human-readable error message
     */
    public static String rebindButtonCommand(EObject formModel, EObject button, String commandName)
    {
        EStructuralFeature cmdFeat = button.eClass().getEStructuralFeature("commandName"); //$NON-NLS-1$
        if (!(cmdFeat instanceof EReference))
        {
            if (isOrInherits(button.eClass(), ELEM_BUTTON))
            {
                // A Button always refers its command: a missing reference is the model's shape.
                throw modelLacks("The form model's " + button.eClass().getName() //$NON-NLS-1$
                    + ".commandName is not a reference."); //$NON-NLS-1$
            }
            return "The form item '" + button.eClass().getName() //$NON-NLS-1$
                + "' has no 'commandName' reference; only a Button runs a form command."; //$NON-NLS-1$
        }
        if (commandName == null || commandName.isEmpty())
        {
            return "Provide the form command to point the button at in the 'command' property " //$NON-NLS-1$
                + "(e.g. {name:'command', value:'Refresh'})."; //$NON-NLS-1$
        }
        String ambiguous = formPrefixAmbiguity(formModel, button, commandName);
        if (ambiguous != null)
        {
            return ambiguous;
        }
        EObject command = resolveButtonCommand(formModel, button, commandName);
        if (command == null)
        {
            return buttonCommandNotFound(formModel, button, commandName);
        }
        button.eSet(cmdFeat, command);
        return null;
    }

    /**
     * Custom-first command resolution shared by button creation and rebinding. Accepted spellings:
     * the bare form-command name, {@code Form.Command.<Name>} (what EDT stores in
     * {@code <commandName>}), the full form-command FQN of THIS form, and the standard-command
     * addresses with or without a leading {@code Form.}. The full FQN of ANOTHER form never resolves.
     */
    private static EObject resolveButtonCommand(EObject formModel, EObject buttonOrContainer,
        String commandName)
    {
        EObject custom = findByName(referenceList(formModel, FEATURE_FORM_COMMANDS), commandName);
        if (custom != null)
        {
            return custom;
        }

        String[] parts = commandName.split("\\.", -1); //$NON-NLS-1$
        String localName = ownFormCommandName(formModel, parts);
        if (localName != null)
        {
            return findByName(referenceList(formModel, FEATURE_FORM_COMMANDS), localName);
        }
        if (formCommandAddress(parts) != null)
        {
            // The full FQN of a command of another form (or of an unverifiable one): never the local
            // command of the same name.
            return null;
        }

        if (parts.length > 2 && isFormToken(parts[0]))
        {
            // Form.StandardCommand.<Name> / Form.Item.<Item>.StandardCommand.<Name>: the documented
            // Form.-prefixed meaning wins; the legacy reading (an item literally named "Form") only
            // when the prefixed one does not resolve. Both resolving differently is refused earlier by
            // formPrefixAmbiguity.
            String stripped = commandName.substring(parts[0].length() + 1);
            EObject prefixed = resolveStandardCommand(formModel, buttonOrContainer, stripped,
                stripped.split("\\.", -1)); //$NON-NLS-1$
            return prefixed != null ? prefixed
                : resolveStandardCommand(formModel, buttonOrContainer, commandName, parts);
        }
        return resolveStandardCommand(formModel, buttonOrContainer, commandName, parts);
    }

    /**
     * Refusal text when a {@code Form.}-prefixed standard-command address has two different
     * resolutions (the form-root meaning and the legacy {@code <Item>.StandardCommand.<Name>} reading
     * with an item named {@code Form}); {@code null} otherwise.
     */
    private static String formPrefixAmbiguity(EObject formModel, EObject buttonOrContainer,
        String commandName)
    {
        if (commandName == null)
        {
            return null;
        }
        String[] parts = commandName.split("\\.", -1); //$NON-NLS-1$
        if (parts.length <= 2 || !isFormToken(parts[0]))
        {
            return null;
        }
        String stripped = commandName.substring(parts[0].length() + 1);
        EObject prefixed = resolveStandardCommand(formModel, buttonOrContainer, stripped,
            stripped.split("\\.", -1)); //$NON-NLS-1$
        EObject legacy = resolveStandardCommand(formModel, buttonOrContainer, commandName, parts);
        if (prefixed == null || legacy == null || prefixed == legacy)
        {
            return null;
        }
        return "Button command '" + commandName + "' is ambiguous: it reads both as '" + stripped //$NON-NLS-1$ //$NON-NLS-2$
            + "' (the form's own standard command) and as a standard command of the form item named '" //$NON-NLS-1$
            + parts[0] + "'. Use '" + stripped + "' for the form command or 'Item." + commandName //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' for the item command."; //$NON-NLS-1$
    }

    private static EObject resolveStandardCommand(EObject formModel, EObject buttonOrContainer,
        String commandName, String[] parts)
    {
        if (parts.length == 2 && "StandardCommand".equalsIgnoreCase(parts[0])) //$NON-NLS-1$
        {
            return findStandardCommand(formModel, parts[1]);
        }

        EObject itemSource = owningItemStandardCommandSource(formModel, buttonOrContainer);
        if (parts.length == 4 && "Item".equalsIgnoreCase(parts[0]) //$NON-NLS-1$
            && "StandardCommand".equalsIgnoreCase(parts[2])) //$NON-NLS-1$
        {
            return standardCommandFromNamedSource(formModel, parts[1], parts[3]);
        }
        if (parts.length == 3 && "StandardCommand".equalsIgnoreCase(parts[1])) //$NON-NLS-1$
        {
            return standardCommandFromNamedSource(formModel, parts[0], parts[2]);
        }

        EObject itemCommand = findStandardCommand(itemSource, commandName);
        return itemCommand != null ? itemCommand : findStandardCommand(formModel, commandName);
    }

    /**
     * The command Name when {@code parts} is {@code Form.Command.<Name>} or the full command FQN of
     * THIS form ({@code <Type>.<Object>.Form.<Form>.Command.<Name>}, {@code CommonForm.<Form>.Command.<Name>}
     * or the nested {@code ExternalDataSource.<E>.Table.<T>.Form.<F>.Command.<Name>} and its Cube /
     * DimensionTable variants, English or Russian tokens); otherwise {@code null}.
     */
    private static String ownFormCommandName(EObject formModel, String[] parts)
    {
        if (parts.length == 3 && isFormToken(parts[0]) && isNestedKind(parts[1], "Command")) //$NON-NLS-1$
        {
            return parts[2];
        }
        FormAddress named = formCommandAddress(parts);
        if (named == null)
        {
            return null;
        }
        String[] own = ownFormAddress(formModel);
        String[] given = canonicalFormAddress(named);
        if (own == null || own.length != given.length)
        {
            return null;
        }
        // Tokens are canonical English on both sides; Names compare case-insensitively.
        for (int i = 0; i < own.length; i++)
        {
            if (!own[i].equalsIgnoreCase(given[i]))
            {
                return null;
            }
        }
        return parts[parts.length - 1];
    }

    /**
     * The form address of {@code <form address>.Command.<Name>} (parsed by the shared
     * {@link FormAddress}), or {@code null} when {@code parts} is not shaped like a form-command FQN.
     */
    private static FormAddress formCommandAddress(String[] parts)
    {
        if (parts.length < 4 || !isNestedKind(parts[parts.length - 2], "Command")) //$NON-NLS-1$
        {
            return null;
        }
        // Parse only the form-address part: FormAddress splits without keeping trailing empty segments,
        // so a command FQN ending in a dot must not shift the segment count.
        FormAddress address = FormAddress.ofPrefix(
            String.join(".", Arrays.copyOf(parts, parts.length - 2)), 0); //$NON-NLS-1$
        return address != null && address.partCount == parts.length - 2 ? address : null;
    }

    /**
     * {@code [Type, Name, ..., FormName]} of a parsed address with canonical English structure tokens:
     * {@code [Catalog, Products, F]}, {@code [CommonForm, F]} or the nested owner chain plus the form
     * name ({@code [ExternalDataSource, E, Table, T, F]}).
     */
    private static String[] canonicalFormAddress(FormAddress address)
    {
        if (!address.isOwned())
        {
            return new String[] {"CommonForm", address.formName}; //$NON-NLS-1$
        }
        List<String> owner = address.ownerParts;
        String[] result = new String[owner.size() + 1];
        for (int i = 0; i < owner.size(); i++)
        {
            String token = owner.get(i);
            if (i % 2 == 1)
            {
                result[i] = token;
            }
            else if (i == 0)
            {
                result[i] = MetadataTypeUtils.toEnglishSingular(token);
            }
            else
            {
                MetadataTypeUtils.NestedKindInfo info = MetadataTypeUtils.resolveNestedKind(token.trim());
                result[i] = info != null ? info.getEnglish() : token;
            }
        }
        result[owner.size()] = address.formName;
        return result;
    }

    /**
     * The identity of the form being edited as {@code [OwnerEnglishType, OwnerName, FormName]},
     * {@code [CommonForm, FormName]} or, for a form of an external data source Table / Cube /
     * DimensionTable, the full owner chain plus the form name
     * ({@code [ExternalDataSource, E, Table, T, FormName]}); read from the content form's
     * {@code mdForm} link (or its container); {@code null} when it cannot be determined.
     */
    private static String[] ownFormAddress(EObject formModel)
    {
        EObject mdForm = null;
        EStructuralFeature link = formModel.eClass().getEStructuralFeature(FEATURE_MD_FORM);
        if (link instanceof EReference && !link.isMany())
        {
            mdForm = (EObject)formModel.eGet(link);
        }
        if (mdForm == null)
        {
            mdForm = formModel.eContainer();
        }
        String formName = mdForm != null ? stringFeature(mdForm, FEATURE_NAME) : null;
        if (formName == null || formName.isEmpty())
        {
            return null;
        }
        if ("CommonForm".equals(mdForm.eClass().getName())) //$NON-NLS-1$
        {
            // A top-level form: its container (the Configuration) is not an owner object.
            return new String[] {"CommonForm", formName}; //$NON-NLS-1$
        }
        EObject owner = mdForm.eContainer();
        String ownerName = owner != null ? stringFeature(owner, FEATURE_NAME) : null;
        if (owner == null || ownerName == null || ownerName.isEmpty())
        {
            return null;
        }
        String nestedKind = FormGenerationSupport.nestedOwnerKind(owner);
        if (nestedKind == null)
        {
            return new String[] {owner.eClass().getName(), ownerName, formName};
        }
        return nestedOwnFormAddress(owner, nestedKind, ownerName, formName);
    }

    /** The own address of a form owned by an external data source Table / Cube / DimensionTable. */
    private static String[] nestedOwnFormAddress(EObject owner, String kind, String ownerName, String formName)
    {
        // Tables, Cubes and DimensionTables are top objects of their own .mdo: the owner chain is the
        // parentDataSource / parentCube reference, not containment.
        EObject parent = singleReference(owner, "DimensionTable".equals(kind) ? "parentCube" : "parentDataSource"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<String> chain = new ArrayList<>();
        if ("DimensionTable".equals(kind)) //$NON-NLS-1$
        {
            String cubeName = parent != null && "Cube".equals(parent.eClass().getName()) //$NON-NLS-1$
                ? stringFeature(parent, FEATURE_NAME) : null;
            if (cubeName == null || cubeName.isEmpty())
            {
                return null;
            }
            chain.add("Cube"); //$NON-NLS-1$
            chain.add(cubeName);
            parent = singleReference(parent, "parentDataSource"); //$NON-NLS-1$
        }
        String edsName = parent != null && "ExternalDataSource".equals(parent.eClass().getName()) //$NON-NLS-1$
            ? stringFeature(parent, FEATURE_NAME) : null;
        if (edsName == null || edsName.isEmpty())
        {
            return null;
        }
        List<String> result = new ArrayList<>();
        result.add("ExternalDataSource"); //$NON-NLS-1$
        result.add(edsName);
        if ("DimensionTable".equals(kind)) //$NON-NLS-1$
        {
            result.addAll(chain);
        }
        result.add(kind);
        result.add(ownerName);
        result.add(formName);
        return result.toArray(new String[0]);
    }

    /** The nearest Table/FormField ancestor whose standard commands are relevant to the button. */
    private static EObject owningItemStandardCommandSource(EObject formModel, EObject object)
    {
        for (EObject current = object; current != null && current != formModel; current = current.eContainer())
        {
            String className = current.eClass().getName();
            if (ECLASS_TABLE.equals(className) || ECLASS_FORM_FIELD.equals(className))
            {
                return current;
            }
        }
        return null;
    }

    /**
     * Resolves {@code Item.<name>.StandardCommand.<command>}: the standard command of the form item
     * NAMED by the address, found anywhere in the form.
     * <p>
     * Deliberately not restricted to the button's own ancestor. Naming a source explicitly is what
     * the qualified spelling is FOR - a button placed in a group beside a table still binds that
     * table's {@code AddFilterItem}, which is the shape the designer produces. The unqualified
     * spelling is the one that means "my own source".
     *
     * @param formModel the form the button belongs to
     * @param sourceName the named form item that owns the standard command
     * @param commandName the standard command's English or Russian name
     * @return the resolved command, or {@code null} when the item or the command does not exist
     */
    private static EObject standardCommandFromNamedSource(EObject formModel, String sourceName,
        String commandName)
    {
        EObject source = findFormItem(formModel, sourceName);
        return source != null ? findStandardCommand(source, commandName) : null;
    }

    /** Reads, but never mutates, one source's inferred standard commands. */
    private static EObject findStandardCommand(EObject source, String commandName)
    {
        if (source == null || commandName == null)
        {
            return null;
        }
        for (EObject command : referenceList(source, FEATURE_STANDARD_COMMANDS))
        {
            if (ECLASS_FORM_STANDARD_COMMAND.equals(command.eClass().getName())
                && (commandName.equalsIgnoreCase(stringFeature(command, FEATURE_NAME))
                    || commandName.equalsIgnoreCase(stringFeature(command, FEATURE_NAME_RU))))
            {
                return command;
            }
        }
        return null;
    }

    /** Maximum number of the form's own commands named in a missing-command error. */
    private static final int MAX_LISTED_FORM_COMMANDS = 20;

    /**
     * Missing-command error: the form's own commands, the standard commands actually visible from this
     * button and the accepted value formats. A foreign-form FQN gets its own message, and the advice to
     * create a command is given only when no form command of that name exists.
     */
    private static String buttonCommandNotFound(EObject formModel, EObject buttonOrContainer,
        String commandName)
    {
        String[] parts = commandName.split("\\.", -1); //$NON-NLS-1$
        if (formCommandAddress(parts) != null && ownFormCommandName(formModel, parts) == null)
        {
            String[] own = ownFormAddress(formModel);
            String named = commandName.substring(0, commandName.length() - parts[parts.length - 1].length() - 1);
            return "Button command '" + commandName + "' addresses a command of '" + named //$NON-NLS-1$ //$NON-NLS-2$
                + "', which is not the form being edited" //$NON-NLS-1$
                + (own == null ? " (the form's own address could not be determined)" : "") //$NON-NLS-1$ //$NON-NLS-2$
                + ". A button runs a command of its own form: pass the bare name or " //$NON-NLS-1$
                + "'Form.Command.<Name>'" //$NON-NLS-1$
                + (own != null && own.length >= 3
                    ? " (or '" + String.join(".", Arrays.copyOf(own, own.length - 1)) + ".Form." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + own[own.length - 1] + ".Command.<Name>')" : "") //$NON-NLS-1$ //$NON-NLS-2$
                + ". Form commands: " + formCommandNames(formModel) + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String leaf = parts[parts.length - 1];
        // The "pass the bare name" hint is only right for bare-dotted / Form.Command.* shapes; a
        // StandardCommand address that failed to resolve names a STANDARD command, and steering it to
        // a same-named custom command would silently pick a different one.
        boolean leafIsFormCommand = !hasStandardCommandSegment(parts)
            && findByName(referenceList(formModel, FEATURE_FORM_COMMANDS), leaf) != null;
        EObject itemSource = owningItemStandardCommandSource(formModel, buttonOrContainer);
        List<String> available = new ArrayList<>();
        appendAvailableStandardCommands(available, itemSource, false);
        appendAvailableStandardCommands(available, formModel, true);
        return "Button command '" + commandName + "' not found. Form commands: " //$NON-NLS-1$ //$NON-NLS-2$
            + formCommandNames(formModel) + ". Available standard commands: " //$NON-NLS-1$
            + (available.isEmpty() ? "(none)" : String.join(", ", available)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Accepted formats: a form command as '<Name>' or 'Form.Command.<Name>' or this form's full Command FQN; a standard " //$NON-NLS-1$
            + "command by its English or Russian name, qualified as 'StandardCommand.<Name>' or " //$NON-NLS-1$
            + "'Item.<ItemName>.StandardCommand.<Name>' (a leading 'Form.' is optional). " //$NON-NLS-1$
            + (leafIsFormCommand
                ? "A form command named '" + leaf + "' exists on this form: pass '" + leaf //$NON-NLS-1$ //$NON-NLS-2$
                    + "' or 'Form.Command." + leaf + "'." //$NON-NLS-1$ //$NON-NLS-2$
                : "To use a new command, create it first with create_metadata on the form's " //$NON-NLS-1$
                    + "Command FQN."); //$NON-NLS-1$
    }

    private static boolean hasStandardCommandSegment(String[] parts)
    {
        for (String part : parts)
        {
            if ("StandardCommand".equalsIgnoreCase(part)) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The form-level spelling stored for the button's command ({@code Form.Command.<Name>}) when it
     * points at a custom form command, else {@code null} (a standard command keeps the caller's spelling).
     */
    public static String storedCustomCommandRef(EObject formModel, EObject button)
    {
        EStructuralFeature cmdFeat = button.eClass().getEStructuralFeature("commandName"); //$NON-NLS-1$
        if (!(cmdFeat instanceof EReference) || cmdFeat.isMany())
        {
            return null;
        }
        Object target = button.eGet(cmdFeat);
        if (target instanceof EObject && referenceList(formModel, FEATURE_FORM_COMMANDS).contains(target))
        {
            return "Form.Command." + stringFeature((EObject)target, FEATURE_NAME); //$NON-NLS-1$
        }
        return null;
    }

    /** The form's own command names (the format to pass), bounded; {@code (none)} when it has none. */
    private static String formCommandNames(EObject formModel)
    {
        List<String> names = new ArrayList<>();
        for (EObject command : referenceList(formModel, FEATURE_FORM_COMMANDS))
        {
            String name = stringFeature(command, FEATURE_NAME);
            if (name != null && !name.isEmpty())
            {
                names.add(name);
            }
        }
        if (names.isEmpty())
        {
            return "(none)"; //$NON-NLS-1$
        }
        if (names.size() <= MAX_LISTED_FORM_COMMANDS)
        {
            return String.join(", ", names); //$NON-NLS-1$
        }
        return String.join(", ", names.subList(0, MAX_LISTED_FORM_COMMANDS)) + " (+" //$NON-NLS-1$ //$NON-NLS-2$
            + (names.size() - MAX_LISTED_FORM_COMMANDS) + " more)"; //$NON-NLS-1$
    }

    private static void appendAvailableStandardCommands(List<String> available, EObject source,
        boolean formRoot)
    {
        if (source == null)
        {
            return;
        }
        String sourceName = stringFeature(source, FEATURE_NAME);
        String prefix = formRoot ? "StandardCommand." //$NON-NLS-1$
            : "Item." + sourceName + ".StandardCommand."; //$NON-NLS-1$ //$NON-NLS-2$
        for (EObject command : referenceList(source, FEATURE_STANDARD_COMMANDS))
        {
            if (!ECLASS_FORM_STANDARD_COMMAND.equals(command.eClass().getName()))
            {
                continue;
            }
            String name = stringFeature(command, FEATURE_NAME);
            String nameRu = stringFeature(command, FEATURE_NAME_RU);
            String displayName = name != null && !name.isEmpty() ? name : nameRu;
            if (displayName == null || displayName.isEmpty())
            {
                continue;
            }
            StringBuilder entry = new StringBuilder(prefix).append(displayName);
            if (nameRu != null && !nameRu.isEmpty() && !nameRu.equalsIgnoreCase(displayName))
            {
                entry.append(" (Russian: ").append(nameRu).append(')'); //$NON-NLS-1$
            }
            available.add(entry.toString());
        }
    }

    /**
     * Depth-first search of the AUTHORED {@code FormItem} tree for an item by its (form-wide unique)
     * programmatic name. Walks every PERSISTED containment that holds form items - the {@code items}
     * tree, the {@code autoCommandBar} (form- and table-level), context menus, extended tooltips, the
     * table additions - by filtering {@link PersistedContents} to {@code FormItem} instances.
     *
     * <p>Deliberately NOT {@code eContents()}: that list evaluates the derived and transient
     * containments too, and in this metamodel they are computations, not empty slots. Measured on an
     * EDT 2026.2 catalog item form, the computed containments across the whole item tree handed back
     * 24 objects - the BSL {@code ContextDef}, the 22 inferred standard commands, the global
     * command-source marker - and not one of them was a {@code FormItem}.</p>
     *
     * <p>That is one form, not a proof. What makes the narrowing safe in general is PERSISTENCE: a
     * form write lands in {@code Form.form}, so an element the model does not persist - the
     * layouter-only {@code topCommandBar} / {@code bottomCommandBar} / {@code fABCommandBar} and the
     * {@code SelectedItemsActionsPanel} / {@code RowActionsPanel} pair, should EDT ever fill them -
     * is one no caller could have created and no edit could keep. Resolving such an element would
     * only make a vanishing write look successful (issue #350).</p>
     *
     * <p>Traversal is an explicit stack, not recursion - a {@code StackOverflowError} is an
     * {@link Error} no {@code catch (Exception)} above would stop. It carries NO node budget on
     * purpose: a truncated search would answer "not found" for an item that exists, and the callers
     * turn that into a duplicate name or a wrong-target edit.</p>
     */
    private static EObject findItem(EObject root, String name)
    {
        EClassifier formItem = root.eClass().getEPackage().getEClassifier(ECLASS_FORM_ITEM);
        if (!(formItem instanceof EClass))
        {
            return null;
        }
        return findItemIn(root, name, (EClass)formItem);
    }

    private static EObject findItemIn(EObject container, String name, EClass formItem)
    {
        Deque<EObject> pending = new ArrayDeque<>();
        pushFormItems(container, formItem, pending);
        while (!pending.isEmpty())
        {
            EObject item = pending.pop();
            if (name.equalsIgnoreCase(stringFeature(item, FEATURE_NAME)))
            {
                return item;
            }
            pushFormItems(item, formItem, pending);
        }
        return null;
    }

    /**
     * Pushes the {@code FormItem}s among {@code parent}'s PERSISTED children so they pop in metamodel
     * order, keeping the walks above depth-first, left to right. The single place both form-item
     * searches learn what a child is, so they cannot drift apart.
     *
     * @param parent the object whose containments to follow
     * @param formItem the {@code FormItem} EClass of the form instance's own EPackage
     * @param pending the traversal stack
     */
    private static void pushFormItems(EObject parent, EClass formItem, Deque<EObject> pending)
    {
        List<EObject> children = PersistedContents.of(parent);
        for (int i = children.size() - 1; i >= 0; i--)
        {
            EObject child = children.get(i);
            if (formItem.isInstance(child))
            {
                pending.push(child);
            }
        }
    }

    private static EObject findByName(EList<EObject> list, String name)
    {
        for (EObject e : list)
        {
            if (name.equalsIgnoreCase(stringFeature(e, FEATURE_NAME)))
            {
                return e;
            }
        }
        return null;
    }

    /** The value of a single-valued EReference, or {@code null} when absent/unset/not a reference. */
    private static EObject singleReference(EObject owner, String featureName)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        Object value = owner.eGet(feature);
        return value instanceof EObject ? (EObject)value : null;
    }

    /** Sets a single-valued EReference by feature name; a no-op when the feature is absent / not a
     * single-valued reference or {@code value} is {@code null} (best-effort, like the other setters). */
    private static void setSingleReference(EObject owner, String featureName, EObject value)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature instanceof EReference && !feature.isMany() && value != null)
        {
            owner.eSet(feature, value);
        }
    }

    /** The literal of a set EEnum attribute (e.g. a group's {@code type}), or {@code null}. */
    private static String enumLiteralOf(EObject owner, String featureName)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute)
            || !(((EAttribute)feature).getEAttributeType() instanceof EEnum))
        {
            return null;
        }
        Object value = owner.eGet(feature);
        if (value instanceof Enumerator)
        {
            return ((Enumerator)value).getLiteral();
        }
        return value != null ? value.toString() : null;
    }

    /**
     * Fills a contained {@code AdjustableBoolean} feature ({@code userVisible} on a visual item,
     * {@code use} on a command, {@code view} / {@code edit} on a form attribute) with an instance whose
     * {@code common} flag is set - what the platform factory's {@code newAdjustableBoolean} produces.
     * A no-op when the feature is absent.
     * <p>
     * When the declared reference type is ABSTRACT (the {@code AdjustableBoolean} EReference type may be
     * abstract on a live stand - the EFactory cannot instantiate it directly), a CONCRETE instantiable
     * subtype is resolved from the type's own EPackage and instantiated instead, so the feature is set
     * rather than silently dropped (which would lose the designer-exact {@code view}/{@code edit} flags
     * on the seeded object attribute - issue #208 round 2). Only when no concrete subtype is available
     * (the genuinely un-instantiable case) is the feature left unset, staying unattended-safe.
     */
    private static void setAdjustableBooleanFeature(EObject owner, String featureName)
    {
        setAdjustableBooleanFeature(owner, featureName, true);
    }

    /**
     * The {@link #setAdjustableBooleanFeature(EObject, String)} variant that writes an explicit
     * {@code common} value, so {@code modify_metadata} can turn an {@code AdjustableBoolean} feature
     * OFF as well as on (issue #382).
     * <p>
     * An ALREADY PRESENT instance is reused and only its {@code common} flag is rewritten. Replacing it
     * with a fresh one would silently drop the sibling {@code for} list - the per-role / per-functional
     * option overrides the designer writes next to {@code common} - turning a flag edit into a quiet
     * loss of adjustment data. A new instance is created only when the feature is genuinely unset.
     *
     * @param owner the object carrying the feature
     * @param featureName the {@code AdjustableBoolean} feature's name
     * @param common the value for the nested {@code common} flag
     * @return {@code true} when the feature was written, {@code false} when it is absent or its type
     *     cannot be instantiated (both left untouched, unattended-safe)
     */
    public static boolean setAdjustableBooleanFeature(EObject owner, String featureName, boolean common)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return false;
        }
        Object existing = owner.eGet(feature);
        if (existing instanceof EObject)
        {
            // Reuse: keep the sibling 'for' overrides, rewrite only the common flag.
            setBooleanFeature((EObject)existing, FEATURE_COMMON, common);
            return true;
        }
        EClass declared = ((EReference)feature).getEReferenceType();
        if (declared == null || declared.getEPackage() == null)
        {
            return false;
        }
        EClass concrete = declared.isAbstract() ? concreteSubtype(declared) : declared;
        if (concrete == null)
        {
            return false;
        }
        EObject adjustable = concrete.getEPackage().getEFactoryInstance().create(concrete);
        setBooleanFeature(adjustable, FEATURE_COMMON, common);
        owner.eSet(feature, adjustable);
        return true;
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
    private static void applyFormAttributeDefaults(EObject attribute)
    {
        setAdjustableBooleanFeature(attribute, FEATURE_VIEW);
        setAdjustableBooleanFeature(attribute, FEATURE_EDIT);
    }

    /**
     * Resolves a CONCRETE, instantiable EClass assignable to {@code abstractType} from that type's own
     * EPackage - the substitute the EFactory can create when the declared type is abstract. Returns the
     * first concrete subtype found, or {@code null} when the package declares none. Used to set an
     * {@code AdjustableBoolean} feature whose declared type is abstract at runtime. Issue #208 (round 2).
     */
    private static EClass concreteSubtype(EClass abstractType)
    {
        for (EClassifier classifier : abstractType.getEPackage().getEClassifiers())
        {
            if (classifier instanceof EClass)
            {
                EClass candidate = (EClass)classifier;
                if (!candidate.isAbstract() && !candidate.isInterface()
                    && abstractType.isSuperTypeOf(candidate))
                {
                    return candidate;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static EList<EObject> referenceList(EObject owner, String featureName)
    {
        if (owner == null)
        {
            return org.eclipse.emf.common.util.ECollections.emptyEList();
        }
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature != null)
        {
            Object value = owner.eGet(feature);
            if (value instanceof EList<?>)
            {
                return (EList<EObject>)value;
            }
        }
        return org.eclipse.emf.common.util.ECollections.emptyEList();
    }

    @SuppressWarnings("unchecked")
    private static void addToList(EObject container, String featureName, EObject element)
    {
        EStructuralFeature feature = container.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || !feature.isMany())
        {
            throw new IllegalArgumentException("Form feature '" + featureName + "' is not a list"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ((EList<EObject>)container.eGet(feature)).add(element);
    }

    private static void recordKind(EObject element, String[] createdKind)
    {
        if (createdKind != null && createdKind.length > 0)
        {
            createdKind[0] = element.eClass().getName();
        }
    }

    private static String stringFeature(EObject object, String featureName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        Object value = feature != null ? object.eGet(feature) : null;
        return value instanceof String ? (String)value : null;
    }

    private static int intFeature(EObject object, String featureName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        Object value = feature != null ? object.eGet(feature) : null;
        return value instanceof Integer ? ((Integer)value).intValue() : 0;
    }

    private static void setStringFeature(EObject object, String featureName, String value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null)
        {
            object.eSet(feature, value);
        }
    }

    private static void setBooleanFeature(EObject object, String featureName, boolean value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null)
        {
            object.eSet(feature, Boolean.valueOf(value));
        }
    }

    /**
     * Sets an int feature, skipping the write when the feature already holds that value.
     * <p>
     * The guard is not an optimization: an {@code eSet} with an equal value still marks the object
     * changed, and on an ADOPTED object that is enough to materialize the extension's merged delta
     * into its {@code Form.form} (issue #514). {@link #normalizeFormItemIds} re-stamps the form
     * root's {@code autoCommandBar} sentinel on every single form edit, so without this every write
     * to an adopted form dirtied its root.
     * <p>
     * Deliberately NOT applied to the sibling string / boolean / enum setters. Their call sites
     * write designer-exact defaults ({@code AdjustableBoolean.common == false} is the whole payload
     * of the issue #382 fix), and EMF omits a default-valued feature that was never set - so
     * skipping an equal write there would silently stop serializing the value. Every {@code int}
     * call site here writes an allocated id or the {@code -1} sentinel, never a default.
     */
    private static void setIntFeature(EObject object, String featureName, int value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null && !Integer.valueOf(value).equals(object.eGet(feature)))
        {
            object.eSet(feature, Integer.valueOf(value));
        }
    }

    private static void setEnumFeature(EObject object, String featureName, String literal)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute))
        {
            return;
        }
        EClassifier type = ((EAttribute)feature).getEAttributeType();
        if (!(type instanceof EEnum))
        {
            return;
        }
        EEnumLiteral enumLiteral = ((EEnum)type).getEEnumLiteralByLiteral(literal);
        if (enumLiteral != null)
        {
            object.eSet(feature, enumLiteral.getInstance());
        }
    }

    /**
     * Sets a boolean feature only when the factory (or anyone else) has not already set it
     * ({@code eIsSet}); used by {@link #applyFormDefaults} so the real {@code FormObjectFactory}'s
     * version-correct values are never clobbered. A no-op when the feature is absent.
     */
    private static void setBooleanFeatureIfUnset(EObject object, String featureName, boolean value)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (feature != null && !object.eIsSet(feature))
        {
            object.eSet(feature, Boolean.valueOf(value));
        }
    }

    /**
     * Sets an EEnum feature only when it is not already set ({@code eIsSet}), resolving the requested
     * value against the literal string OR the literal name, case-insensitively. The resilient
     * resolution matters for form-model enums whose literal differs from the name (e.g.
     * {@code ShowTitle851.AUTO} has name {@code "Auto"} but literal {@code "auto"}). A no-op when the
     * feature is absent, not an EEnum, or the value resolves to no literal.
     */
    private static void setEnumFeatureIfUnset(EObject object, String featureName, String literalOrName)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EAttribute) || object.eIsSet(feature))
        {
            return;
        }
        EClassifier type = ((EAttribute)feature).getEAttributeType();
        if (!(type instanceof EEnum))
        {
            return;
        }
        for (EEnumLiteral enumLiteral : ((EEnum)type).getELiterals())
        {
            if (literalOrName.equalsIgnoreCase(enumLiteral.getLiteral())
                || literalOrName.equalsIgnoreCase(enumLiteral.getName()))
            {
                object.eSet(feature, enumLiteral.getInstance());
                return;
            }
        }
    }
}
