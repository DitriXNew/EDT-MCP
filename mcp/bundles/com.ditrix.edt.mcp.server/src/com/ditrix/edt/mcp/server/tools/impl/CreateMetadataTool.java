/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Locale;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;

import com.ditrix.edt.mcp.server.HostKind;

import com.ditrix.edt.mcp.server.utils.MetadataRegistration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataWriteServices;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.DcsMainSchemaOwner;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExternalObjectRoots;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormGenerationSupport;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.FormValueTypePolicy;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.CreateTarget;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.RoleRightsWriter;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Creates a metadata node addressed by a 1C full-name FQN: a top-level object
 * ({@code Catalog.Products}) or a subordinate member
 * ({@code Catalog.Products.Attribute.Weight}, {@code InformationRegister.Prices.Dimension.Product},
 * {@code Enum.Colors.EnumValue.Red}). Unifies the former {@code create_metadata_object} (top-level)
 * and {@code add_metadata_attribute} (member) tools behind one FQN-addressed surface.
 */
public class CreateMetadataTool extends AbstractMetadataWriteTool
{
    static String describeCreateFailure(String message, String projectName, QueryValidationJobs jobs)
    {
        // Only the top-level Configuration write is diagnosed here. Other writers can lock
        // different resources or scopes; the same-project read job is a candidate, not proof.
        if (message != null && message.contains("failed to lock resource") //$NON-NLS-1$
            && message.contains("\"Configuration\"") && message.contains("for writing")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return message + ValidateQueryTool.activeValidationHint(jobs, projectName);
        }
        return message;
    }

    public static final String NAME = "create_metadata"; //$NON-NLS-1$

    /** Canonical English singular type name for the CommonModule object. */
    private static final String TYPE_COMMON_MODULE = "CommonModule"; //$NON-NLS-1$

    /** Canonical English singular type name for the XDTOPackage object. */
    private static final String TYPE_XDTO_PACKAGE = "XDTOPackage"; //$NON-NLS-1$

    /** Schema / param key: extension event call type. */
    private static final String KEY_CALL_TYPE = "callType"; //$NON-NLS-1$

    /** Schema / param key: stale-intent precondition guard. */
    private static final String KEY_EXPECTED_NOT_EXISTS = "expectedNotExists"; //$NON-NLS-1$

    /** Schema / param key: register the new form as the owner's default form. */
    private static final String KEY_SET_AS_DEFAULT = "setAsDefault"; //$NON-NLS-1$

    /** Schema / param key: generate content for the selected form purpose. */
    private static final String KEY_GENERATE_CONTENT = "generateContent"; //$NON-NLS-1$
    private static final String KEY_FORM_TYPE = "formType"; //$NON-NLS-1$

    /** Schema / param key: the owner attribute names to render as bound fields on a generated form. */
    private static final String KEY_OBJECT_FIELDS = "objectFields"; //$NON-NLS-1$

    /** Schema / param key: CommonModule kind selector. */
    private static final String KEY_COMMON_MODULE_KIND = "commonModuleKind"; //$NON-NLS-1$

    /** Schema / param key: XDTOPackage target namespace. */
    private static final String KEY_TARGET_NAMESPACE = "targetNamespace"; //$NON-NLS-1$

    /** Output key: whether the change was exported to disk. */
    private static final String KEY_PERSISTED = "persisted"; //$NON-NLS-1$

    /** Output key: names of the optional attributes applied (XDTO member create only). */
    private static final String KEY_APPLIED = "applied"; //$NON-NLS-1$

    /** Locales IN USE that still have no value for the localized property just written (#298). */
    private static final String KEY_LOCALES_MISSING = "localesMissing"; //$NON-NLS-1$

    /** Set when the write targets a declared language the configuration's own synonym does not use. */
    private static final String KEY_LOCALE_UNUSED = "localeUnusedInConfiguration"; //$NON-NLS-1$

    /** Property / output key: the synonym display name. */
    private static final String KEY_SYNONYM = "synonym"; //$NON-NLS-1$

    /** Property / output key: the language code. */
    private static final String KEY_LANGUAGE = "language"; //$NON-NLS-1$

    /** Property entry key: the property value. */
    private static final String KEY_VALUE = "value"; //$NON-NLS-1$

    /** Output value: the action a successful create reports. */
    private static final String VAL_CREATED = "created"; //$NON-NLS-1$

    /** Error: required EDT services are not available. */
    private static final String ERR_SERVICES_UNAVAILABLE = "Required EDT services not available"; //$NON-NLS-1$

    /** Error: the service that names a form's content object is unavailable. */
    private static final String ERR_NO_FQN_GENERATOR =
        "ITopObjectFqnGenerator not available (needed to attach the content form under its " //$NON-NLS-1$
            + "canonical FQN)"; //$NON-NLS-1$

    /** Error: the service that registers a role's rights model is unavailable. */
    private static final String ERR_NO_ROLE_FQN_GENERATOR =
        "The role was not created because ITopObjectFqnGenerator is not available. The generator " //$NON-NLS-1$
            + "is needed to register the role's rights model under its canonical FQN; without that " //$NON-NLS-1$
            + "model, the role would be invalid for the configurator and an incremental " //$NON-NLS-1$
            + "configuration load would fail for the whole configuration."; //$NON-NLS-1$

    /** Error prefix: could not resolve the V8 project. */
    private static final String ERR_NO_V8_PROJECT = "Could not resolve V8 project for: "; //$NON-NLS-1$

    /** Error prefix: BM model not available for the project. */
    private static final String ERR_NO_BM_MODEL = "BM model not available for project: "; //$NON-NLS-1$

    /** Error: a properties entry is missing a non-empty name. */
    private static final String ERR_PROPERTY_NEEDS_NAME =
        "Each entry in 'properties' needs a non-empty 'name'."; //$NON-NLS-1$

    /** Error prefix: a property name is not supported. */
    private static final String ERR_PROPERTY_PREFIX = "Property '"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Add a new metadata object or member to a configuration. Autosort places governed objects; ask the user about manual order. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('create_metadata')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .stringProperty("fqn", //$NON-NLS-1$
                "Full-name FQN of the node to create (required). Top object: 'Type.Name' " //$NON-NLS-1$
                + "(e.g. 'Catalog.Products'). Member: 'Type.Name.Kind.Name' " //$NON-NLS-1$
                + "(e.g. 'Catalog.Products.Attribute.Weight'). Nested subsystem: " //$NON-NLS-1$
                + "'Subsystem.<Parent>.Subsystem.<Child>', repeatable to any depth - the parent " //$NON-NLS-1$
                + "chain must already exist. The trailing Name is the new node's " //$NON-NLS-1$
                + "programmatic Name; type / kind tokens may be English or Russian.", true) //$NON-NLS-1$
            .integerProperty("insertPosition",
                "1-based position in the destination collection (1 = first); omit to append; values " //$NON-NLS-1$
                + "outside 1..size+1 are refused. Not for form / XDTO content, predefined data or " //$NON-NLS-1$
                + "standalone external roots.") //$NON-NLS-1$
            .property("properties", //$NON-NLS-1$
                "Properties to apply at creation, as [{name, value, language?}]. Most kinds: only " //$NON-NLS-1$
                + "'synonym' (with a 'language' code) and 'comment'; other names are rejected (use " //$NON-NLS-1$
                + "modify_metadata). A Subsystem, a ScheduledJob, an HTTPService URLTemplate or its Method also " //$NON-NLS-1$
                + "takes what modify_metadata sets on it, e.g. includeInCommandInterface, a job's schedule, a " //$NON-NLS-1$
                + "URLTemplate's 'template', a Method's 'httpMethod' and 'handler'. A Template: 'templateType' = " //$NON-NLS-1$
                + "TextDocument / SpreadsheetDocument / DataCompositionSchema / AddIn / BinaryData (English or Russian). A form content member " //$NON-NLS-1$
                + "('...Form.<F>.<Kind>.<Name>'): 'title' (+ 'language'), 'parent' (the group to nest " //$NON-NLS-1$
                + "under), 'dataPath' / 'attribute' (a Field's / Table's bound attribute), 'command' (a " //$NON-NLS-1$
                + "Button's), 'type' (a Group's kind). An XDTO ObjectType: boolean 'open' / 'abstract' / " //$NON-NLS-1$
                + "'mixed' / 'ordered' / 'sequenced'. An XDTO Property REQUIRES 'type' (an XSD type like " //$NON-NLS-1$
                + "'string', the exact name of an ObjectType in the same package, or {nsUri, name}), " //$NON-NLS-1$
                + "optional 'lowerBound' / 'upperBound' (integers, ObjectType-nested properties only), " //$NON-NLS-1$
                + "'nillable', 'fixed' (true needs 'default'), 'default' (string). A predefined item " //$NON-NLS-1$
                + "('...Predefined.<Item>'): 'description' / 'code'; 'isFolder' / 'parent' on a Catalog or " //$NON-NLS-1$
                + "ChartOfCharacteristicTypes ('parent' also on a ChartOfAccounts); 'valueType' (alias " //$NON-NLS-1$
                + "'type', {types:[...]} like an attribute's 'type') on a ChartOfCharacteristicTypes; " //$NON-NLS-1$
                + "'accountType' / 'offBalance' / 'order' / 'accountingFlags' / 'extDimensionTypes' on a " //$NON-NLS-1$
                + "ChartOfAccounts; 'base' / 'displaced' / 'leading' / 'actionPeriodIsBase' on a " //$NON-NLS-1$
                + "ChartOfCalculationTypes.", MetadataPropertyApplier.PROPERTY_ENTRIES_SCHEMA) //$NON-NLS-1$
            .booleanProperty(KEY_EXPECTED_NOT_EXISTS,
                "Optional stale-intent guard (default false): assert the node does not yet exist for " //$NON-NLS-1$
                + "a sharper precondition error. A real duplicate is always rejected anyway.") //$NON-NLS-1$
            .booleanProperty("normalizeYo", //$NON-NLS-1$
                "Default true: stores 'ё' / 'Ё' as 'е' / 'Е' in the new Name (last FQN segment) and in " //$NON-NLS-1$
                + "any synonym, comment or predefined-item description, so 'Всё' becomes 'Все'; false keeps " //$NON-NLS-1$
                + "'ё'.") //$NON-NLS-1$
            .booleanProperty(KEY_SET_AS_DEFAULT,
                "Default false. Form OBJECT create (FQN 'Type.Object.Form.FormName'): registers the new " //$NON-NLS-1$
                + "form as the owner's default for formType. Report / ExternalReport template create " //$NON-NLS-1$
                + "('Report.R.Template.T'): makes the new template the report's main data composition " //$NON-NLS-1$
                + "schema; templateType then defaults to DataCompositionSchema. Ignored for other create " //$NON-NLS-1$
                + "kinds.") //$NON-NLS-1$
            .enumProperty(KEY_FORM_TYPE,
                "Owned form purpose. Default: LIST for registers, OBJECT for other owners. "
                + "Use RECORD only for an independent InformationRegister. Names do not determine purpose.",
                "OBJECT", "LIST", "CHOICE", "RECORD", "RECORD_SET")
            .booleanProperty(KEY_GENERATE_CONTENT,
                "Owned form create only (FQN 'Type.Object.Form.FormName'). Default false (empty form). "
                + "Generate content for formType; unsupported owner/purpose combinations are rejected. "
                + "LIST, CHOICE, RECORD and RECORD_SET use the EDT New form wizard generator.")
            .stringArrayProperty(KEY_OBJECT_FIELDS,
                "Owned form create with formType=OBJECT and generateContent=true only: the owner attribute names " //$NON-NLS-1$
                + "to render as bound input fields (dataPath 'Object.<name>'), like the designer's " //$NON-NLS-1$
                + "checked attribute list. Omitted -> the kind defaults (documents: Number, Date; " //$NON-NLS-1$
                + "catalogs: Code, Description; other object kinds: none). An explicit non-empty list -> " //$NON-NLS-1$
                + "exactly those names. An empty array [] -> only the main Object attribute (no fields). " //$NON-NLS-1$
                + "Ignored for other create kinds.") //$NON-NLS-1$
            .enumProperty(KEY_CALL_TYPE,
                "Form event handler ONLY (item-level '...Form.F.<ItemKind>.Item.Handler.<Event>' or " //$NON-NLS-1$
                + "form-level '...Form.F.Handler.<Event>'), in a " //$NON-NLS-1$
                + "configuration EXTENSION project. Selects EXTENSION event interception: binds a " //$NON-NLS-1$
                + "form:EventHandlerExtension with this call type instead of a plain base handler, so the " //$NON-NLS-1$
                + "extension reacts Before / After / Instead of the base element's event (works even when " //$NON-NLS-1$
                + "the base element has no handler of its own). Omit for a normal base handler. The BSL " //$NON-NLS-1$
                + "handler procedure itself is added separately via write_module_source. Rejected on a " //$NON-NLS-1$
                + "base configuration or a non-handler FQN.", //$NON-NLS-1$
                "Before", "After", "Instead") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .enumProperty(KEY_COMMON_MODULE_KIND,
                "CommonModule only, create-time only: the module's flag set, one the common-module-type " //$NON-NLS-1$
                + "check accepts; default 'Server'. Combine with serverCall / privileged / " //$NON-NLS-1$
                + "returnValuesReuse.", //$NON-NLS-1$
                CommonModuleKind.SERVER.token(), CommonModuleKind.SERVER_CALL.token(),
                CommonModuleKind.CLIENT_MANAGED.token(), CommonModuleKind.CLIENT_ORDINARY.token(),
                CommonModuleKind.CLIENT_SERVER.token(), CommonModuleKind.GLOBAL.token())
            .booleanProperty("serverCall", //$NON-NLS-1$
                "CommonModule only: true makes a server module callable from the client. Only with the " //$NON-NLS-1$
                + "'Server', 'ServerCall' or 'ClientServer' kind; not with privileged.") //$NON-NLS-1$
            .booleanProperty("privileged", //$NON-NLS-1$
                "CommonModule only: true runs the module with full rights. 'Server' kind only, not with " //$NON-NLS-1$
                + "serverCall or returnValuesReuse.") //$NON-NLS-1$
            .enumProperty("returnValuesReuse", //$NON-NLS-1$
                "CommonModule only: default 'DontUse'; 'DuringSession' (a cached module) only with the " //$NON-NLS-1$
                + "'Server', 'ServerCall', 'ClientManaged' or 'ClientOrdinary' kind; 'DuringRequest' is " //$NON-NLS-1$
                + "refused.", //$NON-NLS-1$
                "DontUse", "DuringRequest", "DuringSession") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .stringProperty(KEY_TARGET_NAMESPACE,
                "XDTOPackage top-object only. URI namespace for the new package; a non-empty " //$NON-NLS-1$
                + "namespace is required for the package to be valid. Defaults to " //$NON-NLS-1$
                + "'http://example.org/<Name>' when omitted. Create-time-only. Ignored for other " //$NON-NLS-1$
                + "types.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return WrittenObjectMarkers.declareOutput(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the node was created", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'created' on success") //$NON-NLS-1$
            .stringProperty("fqn", "Normalized full-name FQN of the created node") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("kind", "EClass of the created node (e.g. 'Catalog', 'CatalogAttribute')") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("name", "Programmatic name of the created node") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("templateFilePath", "Absolute destination for a new AddIn or BinaryData template. After persistence, copy the file there and refresh EDT.") //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty("tablePath", "Table path of the additional-column entry the column landed in (canonical for a new entry, the stored spelling for a reused one)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(KEY_PERSISTED, //$NON-NLS-1$
                "Whether the platform accepted a save task for the change. The tool then waits for the " //$NON-NLS-1$
                    + "export queue to drain before answering, so a success normally means the write has "
                    + "already run - but that establishes the queue is empty, not that the bytes are "
                    + "correct (a platform-side write failure is logged inside EDT), and the wait is "
                    + "skipped where the export state cannot be observed") //$NON-NLS-1$
            .stringArrayProperty(KEY_APPLIED,
                "Names of the optional attributes actually applied (XDTO package member create only)") //$NON-NLS-1$
            .stringProperty(KEY_SYNONYM, "Display name written, when a synonym property was provided") //$NON-NLS-1$
            .stringProperty(KEY_LANGUAGE,
                "Language code the localized value (synonym, or a form element's title) was " //$NON-NLS-1$
                + "written under") //$NON-NLS-1$
            .stringArrayProperty(KEY_LOCALES_MISSING,
                "Language codes the configuration USES (its own synonym is filled in for them) that " //$NON-NLS-1$
                + "still have NO value for the localized property just written; present only when a " //$NON-NLS-1$
                + "localized value was written. A declared language the configuration does not use " //$NON-NLS-1$
                + "is not reported - a multilingual configuration worked on in a single-language " //$NON-NLS-1$
                + "branch must not nag about the others") //$NON-NLS-1$
            .booleanProperty(KEY_LOCALE_UNUSED,
                "Set when the value was written under a language the configuration itself does " //$NON-NLS-1$
                + "not use (its own synonym has no text for that language). NOT an error - the " //$NON-NLS-1$
                + "language IS declared, so the value will display - but a prompt to ASK the " //$NON-NLS-1$
                + "user whether translating into it is really wanted: it may be a " //$NON-NLS-1$
                + "single-language build, or a language this configuration does not support " //$NON-NLS-1$
                + "yet") //$NON-NLS-1$
            .stringArrayProperty("normalized", //$NON-NLS-1$
                "Fields whose value was rewritten by the 'ё'->'е' normalization (when any)") //$NON-NLS-1$
            .stringProperty(KEY_COMMON_MODULE_KIND,
                "Resolved CommonModule kind, when a CommonModule was created") //$NON-NLS-1$
            .stringProperty(KEY_TARGET_NAMESPACE,
                "XDTO namespace written, when an XDTOPackage was created") //$NON-NLS-1$
            .booleanProperty(KEY_SET_AS_DEFAULT,
                "Whether the new form was registered as the owner's default for its purpose " //$NON-NLS-1$
                + "(form-object create), or the new report template became the report's main data " //$NON-NLS-1$
                + "composition schema") //$NON-NLS-1$
            .booleanProperty(KEY_GENERATE_CONTENT,
                "Whether content was generated for the new form's purpose " //$NON-NLS-1$
                + "(form-object create only)") //$NON-NLS-1$
            .stringProperty(KEY_CALL_TYPE,
                "Extension event call type written (Before/After/Instead), when an extension event " //$NON-NLS-1$
                + "handler (form:EventHandlerExtension) was created") //$NON-NLS-1$
            .objectProperty("autosort", MetadataAutoSort.OUTPUT_DESCRIPTION)
            .stringProperty(McpKeys.MESSAGE, "Human-readable confirmation message") //$NON-NLS-1$
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION))
            .build();
    }

    /** Vendor support is checked when the context is resolved (issue #642). */
    @Override
    protected VendorSupportGuard.Intent writeIntent()
    {
        return VendorSupportGuard.Intent.CREATE;
    }

    @Override
    protected boolean reportsWrittenObjectMarkers()
    {
        return true;
    }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        String result = executeCreate(params);
        if (ToolResult.isErrorPayload(result))
        {
            return result;
        }
        try
        {
            JsonObject body = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
            String fqn = resultString(body, "fqn");
            MetadataAutoSort.Notice notice = fqn == null ? null
                : createdAutosortNotice(JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME), fqn);
            return notice == null ? result : notice.annotate(result);
        }
        catch (Exception e)
        {
            return ToolResult.errorAfterMutation("Metadata was created, but its autosort policy could not be reported: "
                + unwrapCauseMessage(e) + ". Inspect the collection with sort_metadata mode=list before retrying.").toJson();
        }
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        if (HostKind.current() != HostKind.HEADLESS
            || ToolResult.isErrorPayload(result)) return result;
        JsonObject body = com.google.gson.JsonParser.parseString(result).getAsJsonObject();
        String fqn = resultString(body, "fqn");
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String[] parts = fqn == null ? new String[0] : fqn.split("\\.");
        if (parts.length != 2 || MetadataTypeUtils.getConfigReferenceName(parts[0]) == null) return result;
        if (!drainEstablished || MetadataRegistration.verify(projectName,
            "src/Configuration/Configuration.mdo", "Configuration", fqn)
            != MetadataRegistration.State.PRESENT)
        {
            return ToolResult.errorAfterMutation("Metadata '" + fqn + "' was created, but Configuration.mdo "
                + "does not confirm its registration on disk. Run resync_to_disk for project '" + projectName
                + "' and inspect the registration before retrying or committing.").put("fqn", fqn).toJson();
        }
        return result;
    }

    protected MetadataAutoSort.Notice createdAutosortNotice(String projectName, String fqn)
    {
        if (!MetadataAutoSort.isInstalled())
        {
            return null;
        }
        ProjectContext ctx = resolveProjectAndScope(projectName, fqn);
        if (ctx.hasError())
        {
            throw new IllegalStateException(ctx.error);
        }
        if (ctx.scope.isExternalObjects())
        {
            return null;
        }
        BmModelResolver.Resolution bm = BmModelResolver.resolve(ctx.project);
        if (!bm.isAvailable())
        {
            throw new IllegalStateException(bm.actionableError(NAME, "Read the created object before retrying."));
        }
        MetadataAutoSort.Settings autosort = MetadataAutoSort.forProject(ctx.project);
        return BmTransactions.read(bm.getModel(), "CreatedMetadataAutosort", (tx, pm) ->
            creationNotice(tx.toTransactionObject(ctx.config), fqn, autosort));
    }

    static MetadataAutoSort.Notice creationNotice(Configuration config, String fqn, MetadataAutoSort.Settings autosort)
    {
        if (MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(config), fqn, false) == null)
        {
            return null;
        }
        var destination = MetadataOrdering.destination(config, fqn);
        EReference ref = destination.collections().get(0);
        return autosort.forCollection(ref).notice(
            MetadataOrdering.collectionAddress(destination.owner(), ref), MetadataAutoSort.CREATED);
    }

    protected String executeCreate(Map<String, String> params)
    {
        String err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn"); //$NON-NLS-1$
        String shapeErr = propertiesShapeRefusal(params);
        if (shapeErr != null)
        {
            return shapeErr;
        }
        boolean expectedNotExists = JsonUtils.extractBooleanArgument(params, KEY_EXPECTED_NOT_EXISTS, false);
        boolean normalizeYo = JsonUtils.extractBooleanArgument(params, "normalizeYo", true); //$NON-NLS-1$
        List<JsonObject> properties = JsonUtils.extractObjectArray(params, "properties"); //$NON-NLS-1$
        String callType = JsonUtils.extractStringArgument(params, KEY_CALL_TYPE);
        String positionText = JsonUtils.extractStringArgument(params, "insertPosition");
        Integer insertPosition = JsonUtils.parseIntegralInt(positionText);
        if (params.containsKey("insertPosition") && insertPosition == null)
        {
            return ToolResult.error("Invalid insertPosition '" + positionText
                + "'; choose a whole 1-based integer or omit insertPosition to append.").toJson();
        }

        // Normalize 'ё'->'е' at the PARSE step, BEFORE identifier validation, so a Name carrying the
        // letter 'ё' (which the 1C standard mdo-ru-name-unallowed-letter rejects) is stored compliant.
        // Only the NAME (the trailing FQN segment) and synonym / comment values are touched here; the
        // type / kind tokens of the FQN are left exactly as supplied.
        MdNameNormalizer.Report normReport = new MdNameNormalizer.Report(normalizeYo);

        // A FQN that addresses a FORM's content (e.g. Catalog.X.Form.F.Command.C) is handled by a
        // dedicated branch: form members live on the editable Form content model (a cross-model hop),
        // not the mdclass tree, and take 'title'/'parent' properties rather than synonym/comment.
        String normFqn = normalizeLeafName(MetadataTypeUtils.normalizeFqn(fqn), normReport);
        if ((JsonUtils.extractBooleanArgument(params, KEY_GENERATE_CONTENT, false)
            || JsonUtils.extractStringArgument(params, KEY_FORM_TYPE) != null)
            && FormElementWriter.parseFormObjectCreate(normFqn) == null
            && FormElementWriter.parseNestedFormObjectCreate(normFqn) == null)
        {
            return ToolResult.error("generateContent=true and formType require an owned form FQN "
                + "('Type.Object.Form.FormName', or for an external data source " //$NON-NLS-1$
                + "'ExternalDataSource.E.Table.T.Form.F' / 'ExternalDataSource.E.Cube.C.Form.F' / " //$NON-NLS-1$
                + "'ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F'); '" + fqn //$NON-NLS-1$
                + "' is not one. Omit these options or create an owned form.").toJson();
        }
        if (insertPosition != null)
        {
            String positionError = validateInsertBeforeWrite(projectName, normFqn, insertPosition);
            if (positionError != null)
            {
                return positionError;
            }
        }
        FormElementWriter.FormMemberRef formRef = FormElementWriter.parse(normFqn);
        // callType is meaningful ONLY for a form event handler FQN; reject it loudly elsewhere rather
        // than silently dropping the interception intent.
        boolean isHandlerFqn = formRef != null && FormElementWriter.isHandlerToken(formRef.kindToken);
        if (callType != null && !callType.trim().isEmpty() && !isHandlerFqn)
        {
            return ToolResult.error("callType applies only to a form EVENT HANDLER FQN " //$NON-NLS-1$
                + "('...Form.F.<ItemKind>.Item.Handler.<Event>' or '...Form.F.Handler.<Event>'). " //$NON-NLS-1$
                + "The FQN '" + fqn + "' is not a form event handler; omit callType.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String formResult;
        try
        {
            formResult = tryDispatchFormFqn(projectName, normFqn, formRef, properties, params,
                normReport, callType);
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            // Two owners of a nested form that differ only in case: a normal tool error (#1149).
            return ToolResult.error(e.getMessage()).toJson();
        }
        if (formResult != null)
        {
            return formResult;
        }

        // A FQN that addresses an XDTO PACKAGE MEMBER (an ObjectType or a Property - issue #183 stream 1)
        // is handled by a dedicated branch: an ObjectType/Property lives on the package's editable
        // xdto.model content (a cross-model hop, the same @ExternalProperty shape a report's DCS uses),
        // not the mdclass tree, and is addressed by its own small FQN grammar (XdtoWriter.parseMemberRef)
        // rather than MetadataNodeResolver (which does not know "ObjectType"/"Property" as mdclass child
        // kinds). Dispatched BEFORE the generic 'properties' parse (synonym/comment only) because an XDTO
        // member's assignable attributes (type/bounds/nillable/flags) are a completely different
        // vocabulary reusing the SAME 'properties' parameter shape.
        XdtoWriter.MemberRef xdtoRef = XdtoWriter.parseMemberRef(normFqn);
        if (xdtoRef != null)
        {
            return createXdtoMember(projectName, normFqn, xdtoRef, properties);
        }

        // A FQN addressing a PREDEFINED item (Catalog/ChartOfCharacteristicTypes.Name.Predefined.Item)
        // is handled by a dedicated branch: the predefined content is a plain EMF containment on the
        // owner (not an mdclass member collection MetadataNodeResolver knows), so it must be parsed
        // and dispatched BEFORE the generic member resolution below (issue #293).
        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(normFqn);
        if (predefinedRef != null)
        {
            return createPredefinedItem(projectName, normFqn, predefinedRef, properties,
                expectedNotExists, normReport);
        }

        // Parse the supported properties (synonym/comment); reject anything else early. The synonym /
        // comment values are 'ё'->'е' normalized through the same report as the Name.
        Props props = new Props();
        props.insertPosition = insertPosition;
        // The owned-form branch above already consumed setAsDefault; here it means "make the new report
        // template the main data composition schema" (issue #919) and stays ignored for other kinds.
        props.setAsDefault = JsonUtils.extractBooleanArgument(params, KEY_SET_AS_DEFAULT, false);
        props.templateTarget = isTemplateFqn(normFqn);
        // A subsystem - top-level or nested, either language - takes modify_metadata's properties at
        // creation (issue #930); every other kind refuses them by name.
        // A top-level ScheduledJob takes them too (issue #1145), and so do an HTTPService URLTemplate and its
        // Method (issue #1207).
        String propErr = parseProperties(properties, props, normReport, takesWriterProperties(normFqn));
        if (propErr != null)
        {
            return propErr;
        }

        ProjectContext lookup = resolveProjectAndScope(projectName, normFqn);
        if (lookup.hasError())
        {
            return lookup.error;
        }
        return prepareWrite(lookup.project, () -> {
            ProjectContext ctx = HostKind.current() == HostKind.HEADLESS
                ? resolveProjectAndScope(projectName, normFqn) : lookup;
            if (ctx.hasError()) return () -> ctx.error;
            IProject project = ctx.project;
            Configuration config = ctx.config;

            // A subsystem's properties beyond synonym / comment are validated by modify_metadata's rules
            // before anything is created, and written in the creating transaction (issue #930).
            String writerErr = prepareWriterChanges(project, ctx.scope, config, projectVersion(project),
                writerClass(normFqn), props, normReport, ExtensionOriginUtils.isExtensionProject(project));
            if (writerErr != null)
            {
                return () -> writerErr;
            }

            // A NESTED subsystem ('Subsystem.Sales.Subsystem.Orders', any depth, either language) takes
            // a dedicated branch, and deliberately NOT the generic member path: 'Subsystem.subsystems'
            // is a plain REFERENCE list, not a containment. A nested subsystem is a BM TOP object with
            // its own .mdo and a 'parentSubsystem' back-reference, so it must be created and ATTACHED
            // like one and only then referenced by its parent. Teaching MetadataNodeResolver the token
            // instead would make it look like an ordinary child everywhere at once - and delete_metadata
            // would then unhook a top object from a reference list without ever detaching it. The
            // recognition still runs through the ONE bilingual token catalogue (SubsystemUtils ->
            // MetadataTypeUtils), so no second list of spellings is introduced here (issue #351).
            String[] subsystemChain = SubsystemUtils.nestedChain(normFqn);
            if (subsystemChain != null)
            {
                return createNestedSubsystem(new NestedSubsystemRequest(project, projectName, config,
                    normFqn, subsystemChain, props, expectedNotExists, normReport));
            }

            // A new ROOT of an external-objects project (issue #658): it joins the project itself, not
            // a Configuration collection, so it bypasses the collection-based create target below.
            EClass externalRoot = externalRootEClass(ctx.scope.isExternalObjects(), normFqn);
            if (externalRoot != null)
            {
                return createExternalRoot(ctx, projectName, normFqn, externalRoot, props, expectedNotExists,
                    normReport);
            }

            CreateTarget target = MetadataNodeResolver.resolveForCreate(ctx.scope, normFqn);
            if (target == null)
            {
                String wrongKind = unsupportedChildKindRefusal(ctx.scope, normFqn);
                if (wrongKind != null)
                {
                    return () -> wrongKind;
                }
                String hint = ctx.scope.addressingHint(normFqn);
                return () -> createTargetNotFound(fqn, hint);
            }
            EClass createClass = target.topLevel
                ? resolveCollectionElementType(config, target.configFeatureName) : target.elementType;
            String compatibilityError = paletteColorCompatibilityError(createClass, config);
            if (compatibilityError != null)
            {
                return () -> compatibilityError;
            }
            if (props.templateType != null
                && (createClass == null || !MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(createClass)))
            {
                return () -> ToolResult.error("templateType applies only to a CommonTemplate or an owned Template; " //$NON-NLS-1$
                    + "use create_metadata with a template FQN.").toJson(); //$NON-NLS-1$
            }
            String mainSchemaError = prepareMainSchema(target.owner, createClass, normFqn, props, project,
                projectVersion(project));
            if (mainSchemaError != null)
            {
                return () -> mainSchemaError;
            }
            if (!isValidIdentifier(target.childName))
            {
                return () -> invalidNameError(target.childName);
            }

            // Resolve the create-time-only, type-specific options (CommonModule flag combination and
            // XDTOPackage namespace) up front so an invalid request fails fast, before any BM work.
            // These only apply to the matching TOP-object type; they are ignored for everything else.
            final TypeSpecific typeSpecific;
            try
            {
                typeSpecific = TypeSpecific.resolve(target, params);
            }
            catch (IllegalArgumentException e)
            {
                return () -> ToolResult.error(e.getMessage()).toJson();
            }

            // Resolve the synonym language now (needs the configuration); only when a synonym was given.
            final String synonymLanguage;
            try
            {
                synonymLanguage = ctx.scope.resolveSynonymLanguage(props.synonym,
                    props.language, "the synonym"); //$NON-NLS-1$
            }
            catch (IllegalArgumentException e)
            {
                return () -> ToolResult.error(e.getMessage()).toJson();
            }

            // Uniform duplicate / stale-intent check for both top-level and members.
            if (MetadataNodeResolver.resolveExisting(ctx.scope, normFqn) != null)
            {
                return () -> duplicateError(normFqn, expectedNotExists);
            }

            // Which declared locales this node still owes a translation for. The node is NEW here (a
            // duplicate was rejected above), so its synonym map starts empty and the only locale it can
            // carry is the one being written - no model read needed. Issue #298.
            List<String> localesMissing = synonymLanguage == null ? null
                : ctx.scope.localesMissing(Collections.singletonList(synonymLanguage));
            // Writing into a language the configuration itself does not use is legal but worth a
            // question: it may be a single-language build, or a language not supported yet.
            boolean localeUnused = ctx.scope.isDeclaredButUnused(synonymLanguage);

            if (isReferencedTopTarget(target))
            {
                return createReferencedTopObject(project, projectName, target, props, synonymLanguage,
                    localesMissing, localeUnused, normReport, ((IBmObject)config).bmGetFqn());
            }
            if (target.topLevel)
            {
                return createTopLevel(new TopLevelRequest(project, config, projectName, target, normFqn,
                    props, synonymLanguage, localesMissing, localeUnused, typeSpecific, normReport));
            }
            return createMember(project, projectName, target, normFqn, props, synonymLanguage,
                localesMissing, localeUnused, normReport);
        });
    }

    /**
     * The "name is not a 1C identifier" refusal. One text, one place: it is the same verdict
     * whichever create branch reaches it.
     *
     * @param name the rejected name
     * @return the ready-to-return JSON error
     */
    /**
     * The root EClass when {@code normFqn} is a two-segment {@code ExternalDataProcessor.<Name>} /
     * {@code ExternalReport.<Name>} addressed at an external-objects project (type token in either
     * language).
     *
     * @param externalObjects whether the project is an external-objects project
     * @param normFqn the normalized FQN
     * @return the root EClass, or {@code null} when this is not a new-root address
     */
    static EClass externalRootEClass(boolean externalObjects, String normFqn)
    {
        if (!externalObjects || normFqn == null)
        {
            return null;
        }
        String[] parts = normFqn.split("\\.", -1); //$NON-NLS-1$
        return parts.length == 2 ? ExternalObjectRoots.rootEClass(parts[0]) : null;
    }

    /**
     * The refusal for a member FQN whose PARENT exists but whose KIND that parent does not have.
     *
     * <p>The generic "cannot resolve a create target" reads as "check your spelling" and sends the
     * caller round the same loop; an {@code ExternalDataProcessor} simply has no {@code commands}
     * collection, and no re-spelling will produce one (issue #309). Naming the kinds the resolved
     * owner really has turns a dead end into the next step - and it is read off the model, so it
     * is right for every type, not just this one.</p>
     *
     * @param scope the resolution root
     * @param normFqn the normalized FQN
     * @return the ready-to-return JSON error, or {@code null} when this is not the failing case
     */
    private static String unsupportedChildKindRefusal(MetadataScope scope, String normFqn)
    {
        String[] parts = normFqn.split("\\."); //$NON-NLS-1$
        if (parts.length < 4 || !MetadataNodeResolver.isValidArity(parts.length))
        {
            return null;
        }
        String ownerFqn = String.join(".", java.util.Arrays.copyOf(parts, parts.length - 2)); //$NON-NLS-1$
        MetadataNodeResolver.MetadataNode owner = MetadataNodeResolver.resolveExisting(scope, ownerFqn);
        if (owner == null || owner.object == null)
        {
            // The parent itself is missing: that is the generic message's case, not this one.
            return null;
        }
        List<String> kinds = MetadataNodeResolver.childKindsFor(owner.object);
        String kindToken = parts[parts.length - 2];
        if (kinds.stream().anyMatch(kind -> MetadataNodeResolver.featureNameForKind(kind)
            .equals(MetadataNodeResolver.featureNameForKind(kindToken))))
        {
            return null;
        }
        return ToolResult.error("'" + owner.object.eClass().getName() + " '" + owner.object.getName() //$NON-NLS-1$ //$NON-NLS-2$
            + "' has no '" + kindToken + "' members. It accepts: " //$NON-NLS-1$ //$NON-NLS-2$
            + (kinds.isEmpty() ? "no member kinds at all" : String.join(", ", kinds)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". A form is addressed separately as '" + ownerFqn + ".Form.<Name>'; see " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details for what this object already has.").toJson(); //$NON-NLS-1$
    }

    /** The actionable fallback for a missing create owner or an unknown target shape. */
    static String createTargetNotFound(String fqn, String addressingHint)
    {
        return ToolResult.error("Cannot resolve a create target for FQN '" + fqn + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Use 'Type.Name' for a top object or 'Type.Name.Kind.Name' for a member " //$NON-NLS-1$
                + "(Kind = Attribute/TabularSection/Dimension/Resource/EnumValue/Command or a " //$NON-NLS-1$
                + "type-specific child such as AccountingFlag/AddressingAttribute/Column or " //$NON-NLS-1$
                + "Table/Field/Function (ExternalDataSource); see " //$NON-NLS-1$
                + "get_tool_guide('create_metadata') for the full list). The parent must already " //$NON-NLS-1$
                + "exist; use get_metadata_objects to check." + addressingHint)
                .toJson();
    }

    private static String invalidNameError(String name)
    {
        return ToolResult.error("Invalid name '" + name + "'. A name must start with " //$NON-NLS-1$ //$NON-NLS-2$
            + "a letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
    }

    /**
     * The duplicate / stale-intent refusal. One text, one place: a caller that hits a duplicate must
     * read the same sentence no matter which create branch found it, and {@code expectedNotExists}
     * must sharpen it identically everywhere.
     *
     * @param normFqn the address that already resolves
     * @param expectedNotExists whether the caller asserted the node does not exist yet
     * @return the ready-to-return JSON error
     */
    private static String duplicateError(String normFqn, boolean expectedNotExists)
    {
        if (expectedNotExists)
        {
            return ToolResult.error("Precondition failed: you set expectedNotExists, but " + normFqn //$NON-NLS-1$
                + " already exists. Your snapshot is stale - re-read with get_metadata_objects, " //$NON-NLS-1$
                + "then update the existing node instead of creating a duplicate.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.error("Node already exists: " + normFqn).toJson(); //$NON-NLS-1$
    }

    /**
     * Dispatches a FORM-targeted FQN to the dedicated form writers, extracted verbatim from
     * {@link #executeOnUiThread}. A 6+-part FQN that is a form member is created as a handler or a
     * plain member; a 4-part {@code Type.Object.Form.FormName} FQN addresses the FORM OBJECT itself
     * (the BasicForm mdo plus a renderable content Form). Returns {@code null} when {@code normFqn}
     * is not a form-targeted FQN, so the caller falls through to mdclass-member creation.
     *
     * @return the form-creation result JSON, or {@code null} when this is not a form FQN
     */
    private String tryDispatchFormFqn(String projectName, String normFqn,
        FormElementWriter.FormMemberRef formRef, List<JsonObject> properties, Map<String, String> params,
        MdNameNormalizer.Report normReport, String callType)
    {
        if (formRef != null)
        {
            // Checked BEFORE the handler/member split: a handler FQN whose owning item is addressed
            // as a Column takes the handler branch, which never sees createFormMember's guard, and
            // would bind the handler to a same-named visual ITEM (issue #295 review).
            String columnErr = FormElementWriter.columnAddressingError(formRef);
            if (columnErr != null)
            {
                return ToolResult.error(columnErr).toJson();
            }
            if (FormElementWriter.isHandlerToken(formRef.kindToken))
            {
                return createFormHandler(projectName, normFqn, formRef, properties, callType);
            }
            return createFormMember(projectName, normFqn, formRef, properties, normReport);
        }

        // A 4-part form FQN (Type.Object.Form.FormName) addresses the FORM OBJECT itself - neither a
        // form member (6+ parts, handled above) nor an mdclass member (Form is not a child-kind token).
        // It creates a working managed form (the BasicForm mdo + a renderable content Form).
        FormElementWriter.FormObjectRef formObjectRef = FormElementWriter.parseFormObjectCreate(normFqn);
        if (formObjectRef != null)
        {
            return createFormObject(projectName, normFqn, formObjectRef, properties, params, normReport);
        }
        // The same form OBJECT on a nested object of an external data source (a Table, a Cube or a cube
        // DimensionTable): a 6- or 8-part address whose owner is resolved through the shared node resolver.
        formObjectRef = FormElementWriter.parseNestedFormObjectCreate(normFqn);
        if (formObjectRef != null)
        {
            return createFormObject(projectName, normFqn, formObjectRef, properties, params, normReport);
        }
        return null;
    }

    // ---- XDTO package member creation (issue #183 stream 1) --------------------------------------
    //
    // An ObjectType / Property lives on the package's lazily-materialized xdto.model content (a
    // cross-model hop, the SAME transient @ExternalProperty shape a report's DCS uses), not the
    // mdclass tree - MetadataNodeResolver cannot see it. The duplicate check runs INSIDE the write
    // transaction (mirrors resolveMemberOwnerInTx's own "Member already exists" check for a generic
    // mdclass member), because the package's content is lazy: only materializing it (inside the tx)
    // proves whether a same-named member already exists on disk.

    /** Groups a successfully created XDTO member's result fields for {@link #xdtoMemberSuccess}. */
    private static final class XdtoCreateResult
    {
        final String eClassName;
        final String name;
        final List<String> applied;

        XdtoCreateResult(String eClassName, String name, List<String> applied)
        {
            this.eClassName = eClassName;
            this.name = name;
            this.applied = applied;
        }
    }

    /**
     * Creates an XDTO PACKAGE MEMBER (an ObjectType or a Property, package-global or nested in an
     * ObjectType) addressed by {@code ref}. Resolves the owning XDTOPackage top object, materializes +
     * attaches its {@code Package} content inside ONE write transaction ({@link XdtoWriter#resolvePackageContent}),
     * appends the new member after asserting no duplicate exists by name, and applies any optional
     * {@code properties} (ObjectType flags, or a Property's REQUIRED {@code type} plus optional
     * bounds/nillable/ref/fixed/default) via {@link XdtoWriter}. Force-exports the owning package's FQN
     * (dual-export with the content's own resource FQN when it is a distinct top object, guarding the
     * #239-class silent-false-success).
     */
    private String createXdtoMember(String projectName, String normFqn, XdtoWriter.MemberRef ref,
        List<JsonObject> properties)
    {
        return prepareWrite(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project(), () -> {
            ProjectContext ctx = resolveProjectAndScope(projectName, normFqn);
            if (ctx.hasError())
            {
                return () -> ctx.error;
            }
            // The leaf name is written verbatim into Package.xdto as an XML name - validate it with the
            // same identifier rule the mdclass member create enforces (a 1C identifier is a safe subset
            // of an XML NCName), or 'ObjectType.123Bad' would succeed yet produce an invalid file.
            String newMemberName = ref.kind == XdtoWriter.Kind.OBJECT_TYPE ? ref.objectTypeName : ref.propertyName;
            if (!isValidIdentifier(newMemberName))
            {
                return () -> ToolResult.error("Invalid XDTO member name '" + newMemberName + "': a name must start " //$NON-NLS-1$ //$NON-NLS-2$
                    + "with a letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
            }
            MetadataNodeResolver.MetadataNode pkgNode =
                MetadataNodeResolver.resolveExistingWithYoFallback(ctx.config, ref.packageFqn).node;
            if (pkgNode == null || !(pkgNode.object instanceof XDTOPackage)
                || !(pkgNode.object instanceof IBmObject))
            {
                return () -> ToolResult.error("XDTOPackage not found: " + ref.packageFqn + ". Create it first " //$NON-NLS-1$ //$NON-NLS-2$
                    + "with create_metadata on 'XDTOPackage.<Name>'.").toJson(); //$NON-NLS-1$
            }
            IBmModelManager bmModelManager = Activator.getDefault().getBmModelManager();
            ITopObjectFqnGenerator fqnGenerator = Activator.getDefault().getTopObjectFqnGenerator();
            if (bmModelManager == null || fqnGenerator == null)
            {
                return () -> ToolResult.error(ERR_SERVICES_UNAVAILABLE).toJson();
            }
            IBmModel bmModel = BmModelResolver.resolve(ctx.project, bmModelManager).getModel();
            if (bmModel == null)
            {
                return () -> ToolResult.error(ERR_NO_BM_MODEL + projectName).toJson();
            }

            final long pkgBmId = ((IBmObject)pkgNode.object).bmGetId();
            final String[] contentFqnHolder = { null };
            final boolean headless = HostKind.current() == HostKind.HEADLESS;
            final String packageName = headless ? ((XDTOPackage)pkgNode.object).getName() : null;
            return () -> {
                XdtoCreateResult result;
                try
                {
                    result = BmTransactions.<XdtoCreateResult> write(bmModel, "CreateXdtoMember", (tx, pm) -> //$NON-NLS-1$
                        createXdtoMemberInTx(tx, pkgBmId, fqnGenerator, ref, properties, contentFqnHolder));
                }
                catch (Exception e)
                {
                    String ready = XdtoWriteException.jsonOf(e);
                    if (ready != null)
                    {
                        return ready;
                    }
                    Activator.logError("Error creating XDTO member", e); //$NON-NLS-1$
                    return ToolResult.error("Failed to create XDTO member: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
                }

                List<String> exportFqns = new java.util.ArrayList<>();
                // Export by the RESOLVED package's canonical FQN: with the yo (ё->е) fallback the
                // caller-typed ref.packageFqn may differ from the stored name, and force-export must
                // target the stored top object (never the caller-supplied spelling).
                String pkgExportFqn = "XDTOPackage." + (headless ? packageName : ((XDTOPackage)pkgNode.object).getName());
                exportFqns.add(pkgExportFqn);
                String contentFqn = contentFqnHolder[0];
                if (contentFqn != null && !contentFqn.equals(pkgExportFqn))
                {
                    exportFqns.add(contentFqn);
                }
                boolean persisted = BmTransactions.forceExportToDisk(ctx.project, exportFqns);
                return xdtoMemberSuccess(normFqn, result, persisted, VAL_CREATED, "Created "); //$NON-NLS-1$
            };
        });
    }

    /**
     * The write-transaction body for {@link #createXdtoMember}: re-fetches the XDTOPackage, materializes
     * its content, records the content's own export FQN (captured by {@link XdtoWriter#resolvePackageContent}
     * itself - NEVER re-derived here via a post-attach {@code bmGetFqn()}, which throws on a just-attached,
     * not-yet-settled object; a live-stand-caught regression) into {@code contentFqnHolder}, then
     * dispatches to the ObjectType / Property creation by {@code ref.kind}. Throws
     * {@link XdtoWriteException} (a ready JSON error) on a resolution / duplicate / validation failure,
     * rolling the whole write back.
     */
    private static XdtoCreateResult createXdtoMemberInTx(IBmTransaction tx, long pkgBmId,
        ITopObjectFqnGenerator fqnGenerator, XdtoWriter.MemberRef ref, List<JsonObject> properties,
        String[] contentFqnHolder)
    {
        Object inTx = tx.getObjectById(pkgBmId);
        if (!(inTx instanceof XDTOPackage))
        {
            throw new XdtoWriteException(ToolResult.error("The XDTO package could not be resolved " //$NON-NLS-1$
                + "inside the transaction.").toJson()); //$NON-NLS-1$
        }
        XDTOPackage txPkg = (XDTOPackage)inTx;
        XdtoWriter.ContentResolution resolved = XdtoWriter.resolvePackageContent(txPkg, tx, fqnGenerator);
        if (resolved.error != null)
        {
            throw new XdtoWriteException(resolved.error);
        }
        Package content = resolved.content;
        contentFqnHolder[0] = resolved.contentFqn;

        if (ref.kind == XdtoWriter.Kind.OBJECT_TYPE)
        {
            return createObjectTypeInTx(content, ref, properties);
        }
        if (ref.kind == XdtoWriter.Kind.PACKAGE_PROPERTY)
        {
            return createPropertyInTx(content.getProperties(), content, ref, properties);
        }
        // OBJECT_TYPE_PROPERTY: the owning ObjectType must already exist (the parent must exist, like
        // every other create_metadata member kind).
        ObjectType owner = XdtoWriter.findObjectType(content, ref.objectTypeName);
        if (owner == null)
        {
            throw new XdtoWriteException(ToolResult.error("ObjectType not found: '" + ref.objectTypeName //$NON-NLS-1$
                + "' in package " + ref.packageFqn + ". Create it first with " //$NON-NLS-1$ //$NON-NLS-2$
                + "'" + ref.packageFqn + ".ObjectType." + ref.objectTypeName + "'.").toJson()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return createPropertyInTx(owner.getProperties(), content, ref, properties);
    }

    private static XdtoCreateResult createObjectTypeInTx(Package content, XdtoWriter.MemberRef ref,
        List<JsonObject> properties)
    {
        // EXACT duplicate check (no yo fallback): with normalizeYo=false a caller may legitimately
        // create a distinct name differing only by yo from an existing one.
        if (XdtoWriter.findObjectTypeExact(content, ref.objectTypeName) != null)
        {
            throw new XdtoWriteException(ToolResult.error("ObjectType already exists: '" + ref.objectTypeName //$NON-NLS-1$
                + "' in package " + ref.packageFqn).toJson()); //$NON-NLS-1$
        }
        // ObjectTypes and local ValueTypes share the package's TYPE namespace (the QName resolver
        // treats both as local type targets), so an ObjectType may not reuse a ValueType's name -
        // the serialized Package.xdto would carry two same-named local types.
        if (XdtoWriter.findValueTypeExact(content, ref.objectTypeName) != null)
        {
            throw new XdtoWriteException(ToolResult.error("A local value type named '" + ref.objectTypeName //$NON-NLS-1$
                + "' already exists in package " + ref.packageFqn //$NON-NLS-1$
                + "; an ObjectType may not reuse a local type name.").toJson()); //$NON-NLS-1$
        }
        ObjectType type = XdtoWriter.createObjectType(content, ref.objectTypeName);
        // The optional flags (open/abstract/mixed/ordered/sequenced) come from the SAME 'properties'
        // array a Property's attributes do - applied here too, else a caller's open=true / etc. is
        // silently dropped (codex review finding #7).
        XdtoWriter.Result applied = XdtoWriter.applyObjectTypeProperties(type, properties);
        if (applied.hasError())
        {
            throw new XdtoWriteException(applied.error);
        }
        return new XdtoCreateResult(type.eClass().getName(), ref.objectTypeName, applied.applied);
    }

    private static XdtoCreateResult createPropertyInTx(EList<Property> owner, Package content,
        XdtoWriter.MemberRef ref, List<JsonObject> properties)
    {
        String name = ref.propertyName;
        // EXACT duplicate check (no yo fallback) - see createObjectTypeInTx.
        if (XdtoWriter.findPropertyExact(owner, name) != null)
        {
            throw new XdtoWriteException(ToolResult.error("Property already exists: '" + name + "' on " //$NON-NLS-1$ //$NON-NLS-2$
                + normFqnOfProperty(ref)).toJson());
        }
        Property property = XdtoWriter.createProperty(owner, name);
        XdtoWriter.Result applied = XdtoWriter.applyPropertyProperties(property, content, properties, true);
        if (applied.hasError())
        {
            throw new XdtoWriteException(applied.error);
        }
        return new XdtoCreateResult(property.eClass().getName(), name, applied.applied);
    }

    /** Describes where a Property member lives, for an actionable duplicate error. */
    private static String normFqnOfProperty(XdtoWriter.MemberRef ref)
    {
        return ref.kind == XdtoWriter.Kind.OBJECT_TYPE_PROPERTY
            ? ref.packageFqn + ".ObjectType." + ref.objectTypeName //$NON-NLS-1$
            : ref.packageFqn;
    }

    /**
     * Builds the success JSON for a created/modified XDTO member: {@code fqn} / {@code kind} /
     * {@code name} / {@code persisted} / {@code applied} (the optional attributes actually set) plus a
     * confirmation message. Shared by {@link #createXdtoMember} (this tool) and reusable verbatim by the
     * modify path's own success builder shape.
     */
    private static String xdtoMemberSuccess(String normFqn, XdtoCreateResult result, boolean persisted,
        String action, String verb)
    {
        return ToolResult.success()
            .put(McpKeys.ACTION, action)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("kind", result.eClassName) //$NON-NLS-1$
            .put("name", result.name) //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted)
            .put(KEY_APPLIED, result.applied)
            .put(McpKeys.MESSAGE, verb + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + (result.applied.isEmpty() ? "" //$NON-NLS-1$
                : " (" + String.join(", ", result.applied) + ")")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .toJson();
    }

    // ---- predefined-item creation (a plain EMF containment on the owner, issue #293) --------------

    /**
     * Creates a PREDEFINED item on a {@code Catalog}, {@code ChartOfCharacteristicTypes},
     * {@code ChartOfCalculationTypes} or {@code ChartOfAccounts} owner, addressed by
     * {@code Type.Owner.Predefined.ItemName}. The owner kind is NOT switched on here: every owner
     * flows through the SAME generic path (parse via {@link PredefinedWriter#parseProperties}, mutate
     * via {@link PredefinedWriter#create}), which admits the supported owners in lockstep with
     * {@link PredefinedWriter#unsupportedOwnerTypeError} - the per-owner property vocabulary and its
     * gating live inside {@link PredefinedWriter}, not in this wiring. Unlike a form object, the
     * predefined content is a plain EMF containment on the owner (verified from {@code MdClass.xcore})
     * - there is no separate top object to attach, so the mutation runs on the OWNER (re-fetched by
     * bmId inside the write transaction) and only the owner's canonical FQN is force-exported.
     */
    private String createPredefinedItem(String projectName, String normFqn,
        PredefinedWriter.PredefinedRef ref, List<JsonObject> properties, boolean expectedNotExists,
        MdNameNormalizer.Report normReport)
    {
        return prepareWrite(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project(), () -> {
            // This tool's normalizeYo contract normalizes 'ё'->'е' in the new node's NAME (the trailing
            // FQN segment) - a predefined item's Name is exactly that, so normalize it here too (with
            // normalizeYo=false the report is a no-op and the 'ё' is kept). The stored Name is thus
            // standard-compliant (mdo-ru-name-unallowed-letter), and later read/modify/delete tolerate
            // the original 'ё' spelling via PredefinedWriter's yo-fallback lookup.
            String itemName = normReport.apply("name", ref.itemName); //$NON-NLS-1$
            if (!isValidIdentifier(itemName))
            {
                return () -> ToolResult.error("Invalid name '" + itemName + "'. A name must start with a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
            }
            String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
            if (ownerTypeErr != null)
            {
                return () -> ToolResult.error(ownerTypeErr).toJson();
            }

            PredefinedWriter.ItemProps props = new PredefinedWriter.ItemProps();
            String propErr = PredefinedWriter.parseProperties(properties, false, props);
            if (propErr != null)
            {
                return () -> propErr;
            }
            // Same normalizeYo policy for the description (free text) and the 'parent' folder reference
            // (a Name the caller supplies, resolved against the already-normalized stored folder Names) -
            // on CREATE only; modify_metadata promises free text stays exactly as supplied.
            if (props.descriptionSet && props.description != null)
            {
                props.description = normReport.apply("description", props.description); //$NON-NLS-1$
            }
            if (props.parentName != null)
            {
                props.parentName = normReport.apply("parent", props.parentName); //$NON-NLS-1$
            }

            ProjectContext ctx = resolveProjectAndScope(projectName, normFqn);
            if (ctx.hasError())
            {
                return () -> ctx.error;
            }
            IProject project = ctx.project;
            Configuration config = ctx.config;

            // Owner resolution uses the yo-fallback (create_metadata itself normalizes 'yo'->'ye' in Names
            // by default), and force-export targets the RESOLVED owner's canonical FQN.
            MetadataNodeResolver.ResolvedNode ownerResolved =
                MetadataNodeResolver.resolveExistingWithYoFallback(config, ref.ownerFqn());
            if (ownerResolved.node == null)
            {
                return () -> ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Use get_metadata_objects to list available objects." //$NON-NLS-1$
                    + MetadataNodeResolver.yoNotFoundHint(ref.ownerFqn())).toJson();
            }
            MdObject owner = ownerResolved.node.object;
            if (!(owner instanceof IBmObject))
            {
                return () -> ToolResult.error("Owner object is not a BM object").toJson(); //$NON-NLS-1$
            }

            BmContext bm = resolveBmContext(project, projectName);
            if (bm.hasError())
            {
                return () -> bm.error;
            }
            // A ChartOfCharacteristicTypes item's valueType is the one per-item property that needs a
            // resolution context (Configuration + platform Version) PredefinedWriter itself cannot reach:
            // it is built via MetadataTypeBuilder, the SAME platform machinery an attribute's type uses.
            // (extDimensionTypes[].characteristicType is NOT a consumer - the writer resolves it by
            // navigating the live model, not against config.) Keep only the scalar context here;
            // the write re-fetches its Configuration before PredefinedWriter#create uses it.
            props.version = bm.version;
            props.isExtensionProject = ExtensionOriginUtils.isExtensionProject(project);

            final long ownerBmId = ((IBmObject)owner).bmGetId();
            final String createItemName = itemName;
            final String[] createdKindHolder = new String[1];
            // The force-export must target the owner's CANONICAL FQN (its own bmGetFqn()), never the
            // caller's spelling (ownerResolved.fqn echoes the input) - a case/spelling variant that
            // still resolves would otherwise export a non-existent FQN and leave the change in memory.
            final String[] canonicalOwnerFqnHolder = new String[1];

            return () -> {
                try
                {
                    BmTransactions.<Void>write(bm.bmModel, "CreatePredefinedItem", (tx, pm) -> //$NON-NLS-1$
                    {
                        EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
                        if (txOwner == null)
                        {
                            throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$
                        }
                        canonicalOwnerFqnHolder[0] = ((IBmObject)txOwner).bmGetFqn();
                        props.config = HostKind.current() == HostKind.HEADLESS
                            ? (Configuration)tx.getTopObjectByFqn("Configuration") : config; //$NON-NLS-1$
                        PredefinedWriter.WriteResult result =
                            PredefinedWriter.create(txOwner, createItemName, props, expectedNotExists);
                        if (result.isError())
                        {
                            // A refusal: the message is OUR validation's, so mark it and keep the log quiet.
                            throw Refusals.state(result.error);
                        }
                        createdKindHolder[0] = result.item.eClass().getName();
                        return null;
                    });
                }
                catch (Exception e)
                {
                    Refusals.log("Error creating predefined item", e); //$NON-NLS-1$
                    return ToolResult.error(unwrapCauseMessage(e)).toJson();
                }

                boolean persisted = BmTransactions.forceExportToDisk(project, canonicalOwnerFqnHolder[0]);
                ToolResult result = ToolResult.success()
                    .put(McpKeys.ACTION, VAL_CREATED)
                    .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
                    .put("kind", createdKindHolder[0]) //$NON-NLS-1$
                    .put("name", itemName) //$NON-NLS-1$
                    .put(KEY_PERSISTED, persisted);
                normReport.addTo(result);
                return result.put(McpKeys.MESSAGE, "Created " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)).toJson(); //$NON-NLS-1$
            };
        });
    }

    private String validateInsertBeforeWrite(String projectName, String fqn, int position)
    {
        ProjectContext ctx = resolveProjectAndScope(projectName, fqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        BmModelResolver.Resolution bm = BmModelResolver.resolve(ctx.project);
        if (!bm.isAvailable())
        {
            return ToolResult.error(bm.actionableError(NAME, "Nothing was changed.")).toJson();
        }
        try
        {
            MetadataAutoSort.Settings autosort = MetadataAutoSort.forProject(ctx.project);
            BmTransactions.read(bm.getModel(), "ValidateMetadataInsertPosition", (tx, pm) -> {
                validateInsertDestination(tx.toTransactionObject(ctx.config), fqn, position, autosort);
                return null;
            });
            return null;
        }
        catch (Exception e)
        {
            String refusal = MetadataAutoSort.refusalJson(e);
            if (refusal != null)
            {
                return refusal;
            }
            return ToolResult.error("Cannot use insertPosition for '" + fqn + "': "
                + unwrapCauseMessage(e) + " Omit insertPosition for external content or fix the metadata collection/index.").toJson();
        }
    }

    static void validateInsertDestination(Configuration config, String fqn, int position, MetadataAutoSort.Settings autosort)
    {
        MetadataOrdering.Level destination = MetadataOrdering.destination(config, fqn);
        EReference ref = destination.collections().get(0);
        MetadataOrdering.validateInsertPosition(position, MetadataOrdering.members(destination.owner(), ref).size());
        autosort.forCollection(ref).requireManualOrder(MetadataOrdering.collectionAddress(destination.owner(), ref));
    }

    // ---- top-level creation (mirrors the former create_metadata_object) -------------------------

    /**
     * Immutable inputs for a top-level object create, grouping the request so
     * {@link #createTopLevel(TopLevelRequest)} takes one holder instead of a long argument list.
     */
    private static final class TopLevelRequest
    {
        final IProject project;
        final Configuration config;
        final String projectName;
        final CreateTarget target;
        final String normFqn;
        final Props props;
        final String synonymLanguage;
        /** Declared locales with no synonym yet; {@code null} when no synonym was written. */
        final List<String> localesMissing;
        /** Whether the synonym went to a declared language the configuration itself does not use. */
        final boolean localeUnused;
        final TypeSpecific typeSpecific;
        final MdNameNormalizer.Report normReport;

        TopLevelRequest(IProject project, Configuration config, String projectName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            CreateTarget target, String normFqn, Props props, String synonymLanguage,
            List<String> localesMissing, boolean localeUnused, TypeSpecific typeSpecific,
            MdNameNormalizer.Report normReport)
        {
            this.localesMissing = localesMissing;
            this.localeUnused = localeUnused;
            this.project = project;
            this.config = config;
            this.projectName = projectName;
            this.target = target;
            this.normFqn = normFqn;
            this.props = props;
            this.synonymLanguage = synonymLanguage;
            this.typeSpecific = typeSpecific;
            this.normReport = normReport;
        }
    }

    /** The EDT factory initializes PaletteColor without checking the configuration's mode. */
    static String paletteColorCompatibilityError(EClass type, Configuration config)
    {
        if (type != MdClassPackage.Literals.PALETTE_COLOR)
        {
            return null;
        }
        boolean extensionMode = usesExtensionCompatibilityMode(config);
        CompatibilityMode mode = extensionMode
            ? config.getConfigurationExtensionCompatibilityMode() : config.getCompatibilityMode();
        if (mode != null && mode.getValue() >= CompatibilityMode.VERSION8_51.getValue())
        {
            return null;
        }
        return ToolResult.error("Cannot create PaletteColor with " //$NON-NLS-1$
            + (extensionMode ? "extension " : "") + "compatibility mode '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (mode == null ? "unknown" : mode.getLiteral()) //$NON-NLS-1$
            + "'. Set the " + (extensionMode ? "extension" : "configuration") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " compatibility mode to 8.5.1 or later in EDT, then retry create_metadata.") //$NON-NLS-1$
            .toJson();
    }

    /** EDT's own rule: an extension root without its own compatibilityMode runs in the extension mode. */
    static boolean usesExtensionCompatibilityMode(Configuration config)
    {
        return config.getObjectBelonging() == ObjectBelonging.ADOPTED
            && !config.eIsSet(MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE);
    }

    private java.util.function.Supplier<String> createTopLevel(TopLevelRequest req)
    {
        // Any configuration top-level type resolved by MetadataTypeUtils is attempted: the EDT
        // model-object factory produces the EDT "New"-wizard default content. A type the factory
        // cannot instantiate fails gracefully below (clean error, no crash) rather than via a
        // hand-maintained allow-list.
        EClass eClass = resolveCollectionElementType(req.config, req.target.configFeatureName);
        if (eClass == null)
        {
            return () -> ToolResult.error("Could not resolve configuration collection '" //$NON-NLS-1$
                + req.target.configFeatureName + "'").toJson(); //$NON-NLS-1$
        }

        BmContext bm = resolveBmContext(req.project, req.projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        if (!(req.config instanceof IBmObject))
        {
            return () -> ToolResult.error("Configuration is not a BM object").toJson(); //$NON-NLS-1$
        }
        final long configBmId = ((IBmObject)req.config).bmGetId();
        final String configFqn = ((IBmObject)req.config).bmGetFqn();
        final String name = req.target.childName;
        final String configFeatureName = req.target.configFeatureName;
        final IModelObjectFactory factory = bm.factory;
        final Version version = bm.version;
        final IV8Project v8Project = bm.v8Project;
        final IEObjectProvider typeProvider = typeProviderFor(eClass, version);
        // Needed to name the external-property content of a CommonForm, of an XDTOPackage and the
        // rights model of a Role (all below); resolved up front like the rest of the BM services
        // this method uses, not inside the transaction.
        final ITopObjectFqnGenerator fqnGenerator = Activator.getDefault().getTopObjectFqnGenerator();
        // The FORM factory + script variant build that content form the same way the owned-form path
        // does (issue #297).
        final IModelObjectFactory formFactory = Activator.getDefault().getFormModelObjectFactory();
        final boolean russianAutoNames = req.config.getScriptVariant() == ScriptVariant.RUSSIAN;
        // For a FORM the generator is mandatory, exactly as on the owned-form path: a form whose
        // content could not be attached under its canonical FQN is precisely the half-created object
        // issue #297 is about, so refuse rather than report success for a form nothing can be added
        // to. A ROLE is the same case for a harder reason (below). The XDTOPackage content stays
        // best-effort by design, so the checks cover these two types only.
        if (fqnGenerator == null && MdClassPackage.Literals.ROLE.isSuperTypeOf(eClass))
        {
            return () -> ToolResult.error(ERR_NO_ROLE_FQN_GENERATOR).toJson();
        }
        if (fqnGenerator == null && MdClassPackage.Literals.BASIC_FORM.isSuperTypeOf(eClass))
        {
            return () -> ToolResult.error(ERR_NO_FQN_GENERATOR).toJson();
        }

        final String[] xdtoContentFqnHolder = { null };
        final String[] formContentFqnHolder = { null };
        final String[] rightsFqnHolder = { null };
        final String[] templateContentFqnHolder = { null };
        return () -> {
            final EClass createdKind;
            final String templateFilePath;
            try (TemplateContentSupport.Context templates = new TemplateContentSupport.Context(req.project))
            {
                createdKind = BmTransactions.<EClass>write(bm.bmModel, "CreateMetadataObject", (tx, pm) -> //$NON-NLS-1$
                {
                    Configuration cfg = (Configuration)tx.getObjectById(configBmId);
                    if (cfg == null)
                    {
                        throw new RuntimeException("Configuration not found in transaction"); //$NON-NLS-1$
                    }
                    EReference destination = (EReference)cfg.eClass().getEStructuralFeature(configFeatureName);
                    MetadataOrdering.validateInsertPosition(req.props.insertPosition,
                        MetadataOrdering.members(cfg, destination).size());
                    MdObject newObject = newTopObject(factory, eClass, v8Project, name, typeProvider);
                    if (newObject == null)
                    {
                        throw new RuntimeException("the EDT factory cannot create a '" + eClass.getName() //$NON-NLS-1$
                            + "' object"); //$NON-NLS-1$
                    }
                    applyScalarProps(newObject, req.props, req.synonymLanguage);
                    // Type-specific defaults applied on top of the factory's default content (sets the
                    // namespace for an XDTOPackage - always non-empty, defaulted when omitted).
                    req.typeSpecific.applyTo(newObject);
                    tx.attachTopObject((IBmObject)newObject, req.normFqn);
                    addToCollection(cfg, configFeatureName, newObject);
                    MetadataOrdering.positionCreated(cfg, destination, newObject, req.props.insertPosition);
                    // A CommonForm is a BasicForm: without its content Form (the file Form.form) the
                    // form is a descriptor only - the content object is never a BM top object, so every
                    // later member create fails with "bmGetFqn may be called on attached BM objects
                    // only" and the editor renders it empty. Seeded HERE, in the creating transaction,
                    // for the same reason the XDTOPackage content is (below): a later, separate
                    // transaction does not durably serialize a freshly materialized external property.
                    // Same order as the owned-form path: attach the content, then fillDefaultReferences,
                    // then re-assert the command bar's id sentinel it resets (issue #189).
                    if (newObject instanceof BasicForm)
                    {
                        formContentFqnHolder[0] = FormElementWriter.createCommonFormContent(tx,
                            (BasicForm)newObject, formFactory, fqnGenerator, version, russianAutoNames);
                    }
                    factory.fillDefaultReferences(newObject);
                    // A subsystem's properties beyond synonym / comment, by modify_metadata's own writer,
                    // after the factory defaults they replace (issue #930); empty for every other kind.
                    MetadataPropertyApplier.applyChanges(newObject, req.props.writerChanges, tx, req.normFqn);
                    if (newObject instanceof BasicTemplate)
                    {
                        templateContentFqnHolder[0] = templates.initialize((BasicTemplate)newObject,
                            req.props.templateType == null ? TemplateType.SPREADSHEET_DOCUMENT : req.props.templateType, tx);
                    }
                    if (formContentFqnHolder[0] != null)
                    {
                        FormElementWriter.enforceContentFormCommandBarId((BasicForm)newObject);
                    }
                    // A role without its rights model is not merely incomplete: the configurator then
                    // refuses to load the WHOLE configuration, and re-saving the role in EDT does not
                    // bring the file back. Attached in the CREATING transaction, like the content below.
                    if (newObject instanceof Role)
                    {
                        rightsFqnHolder[0] =
                            RoleRightsWriter.attachRoleDescription(tx, (Role)newObject, fqnGenerator);
                    }
                    // An XDTOPackage's content (Package.xdto) is a lazy @ExternalProperty; a live-stand
                    // finding showed the platform does NOT durably serialize it when it is first
                    // materialized in a LATER, separate transaction (the first member-edit call) - each
                    // subsequent edit re-materialized an empty content, discarding the previous one.
                    // Materializing it HERE instead, in the SAME transaction that creates and attaches the
                    // owning XDTOPackage, makes Package.xdto exist from creation, so every later member
                    // edit hits the proven-working EXISTING-content path. Best-effort: a resolution
                    // failure here is NOT fatal to the top-object create itself (the content still
                    // materializes lazily on the first member edit, same as before this change) - it is
                    // just not force-exported in THIS commit.
                    if (newObject instanceof XDTOPackage && fqnGenerator != null)
                    {
                        XdtoWriter.ContentResolution resolved =
                            XdtoWriter.resolvePackageContent((XDTOPackage)newObject, tx, fqnGenerator);
                        if (resolved.error == null)
                        {
                            xdtoContentFqnHolder[0] = resolved.contentFqn;
                        }
                    }
                    return newObject.eClass();
                });
                templates.commit();
                templateFilePath = templates.templateFilePath();
            }
            catch (RoleRightsWriter.RoleWriteException e)
            {
                return roleCreationFailure(name, RoleRightsWriter.extractErrorMessage(e));
            }
            catch (Exception e)
            {
                Refusals.log("Error creating metadata object", e); //$NON-NLS-1$
                String message = describeCreateFailure(unwrapCauseMessage(e), req.project.getName(),
                    QueryValidationJobs.shared());
                return ToolResult.error("Failed to create object: " + message).toJson(); //$NON-NLS-1$
            }

            List<String> exportFqns = dirtyFqns(req.normFqn, configFqn);
            String formContentFqn = formContentFqnHolder[0];
            if (formContentFqn != null && !exportFqns.contains(formContentFqn))
            {
                exportFqns.add(formContentFqn);
            }
            String rightsFqn = rightsFqnHolder[0];
            if (rightsFqn != null && !exportFqns.contains(rightsFqn))
            {
                exportFqns.add(rightsFqn);
            }
            String xdtoContentFqn = xdtoContentFqnHolder[0];
            if (xdtoContentFqn != null && !exportFqns.contains(xdtoContentFqn))
            {
                exportFqns.add(xdtoContentFqn);
            }
            if (templateContentFqnHolder[0] != null)
            {
                exportFqns.add(templateContentFqnHolder[0]);
            }
            for (MetadataPropertyApplier.PreparedChange change : req.props.writerChanges)
            {
                String written = change.exportFqn();
                if (written != null && !exportFqns.contains(written))
                {
                    exportFqns.add(written);
                }
            }
            boolean persisted = BmTransactions.forceExportToDisk(req.project, exportFqns);
            return success(new SuccessInfo(req.normFqn, createdKind, name, persisted, req.props,
                req.synonymLanguage, req.localesMissing, req.localeUnused, req.typeSpecific,
                req.normReport), templateFilePath);
        };
    }

    /** Adds the rolled-back create context without nesting the writer's error JSON. */
    static String roleCreationFailure(String roleName, String writerMessage)
    {
        return ToolResult.error("Role '" + roleName + "' was not created. " + writerMessage).toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The inputs of a NESTED-subsystem create, grouped so {@link #createNestedSubsystem} takes one
     * holder instead of a long argument list (the same shape {@link TopLevelRequest} has).
     */
    private static final class NestedSubsystemRequest
    {
        final IProject project;
        final String projectName;
        final Configuration config;
        /** The address EXACTLY as requested (type-normalized); the well-formedness check needs the
         * raw text, which the trimmed {@link #chain} no longer carries. */
        final String normFqn;
        /** The parsed subsystem chain; the last entry is the node to create. */
        final String[] chain;
        final Props props;
        final boolean expectedNotExists;
        final MdNameNormalizer.Report normReport;

        NestedSubsystemRequest(IProject project, String projectName, Configuration config, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String normFqn, String[] chain, Props props, boolean expectedNotExists,
            MdNameNormalizer.Report normReport)
        {
            this.project = project;
            this.projectName = projectName;
            this.config = config;
            this.normFqn = normFqn;
            this.chain = chain;
            this.props = props;
            this.expectedNotExists = expectedNotExists;
            this.normReport = normReport;
        }
    }

    /**
     * Creates a subsystem NESTED under another subsystem ({@code Subsystem.Sales.Subsystem.Orders},
     * at any depth).
     *
     * <p>Structurally this is a TOP-object create, not a member create, even though the address has
     * a member's shape: {@code Subsystem.subsystems} is a reference list rather than a containment,
     * and EDT stores every nested subsystem in its own {@code .mdo} under
     * {@code Subsystems/<Parent>/Subsystems/<Child>/} with a {@code parentSubsystem} back-reference.
     * So the new object is created by the EDT factory, {@code attachTopObject}-ed under the chain
     * FQN and only THEN referenced by its parent - the same order {@link #createTopLevel} uses for a
     * configuration-level object.</p>
     *
     * <p>The attach FQN is derived from the PARENT's own {@code bmGetFqn()} inside the transaction,
     * never from the requested address: only the parent knows the stored spelling and casing of
     * every ancestor, and the requested address may carry Russian type tokens at any position
     * ({@code normalizeFqn} canonicalizes the leading token only).</p>
     *
     * @param req the grouped create inputs
     * @return the create-result JSON (success or a ready-to-return error)
     */
    private java.util.function.Supplier<String> createNestedSubsystem(NestedSubsystemRequest req)
    {
        // FIRST, before anything reads the parsed chain: the chain is built from TRIMMED segments and
        // survives a stray trailing separator, so an address that reads differently from a well-formed
        // one would otherwise be acted on AS the well-formed one - ' Child ' stored as 'Child',
        // '...Child.' created as '...Child'. The identifier check below cannot see either, because by
        // then the name is already the trimmed one.
        String malformed = SubsystemUtils.malformedSegmentError(req.normFqn);
        if (malformed != null)
        {
            return () -> ToolResult.error(malformed).toJson();
        }
        final String name = req.chain[req.chain.length - 1];
        if (!isValidIdentifier(name))
        {
            return () -> invalidNameError(name);
        }

        int parentDepth = req.chain.length - 1;
        Subsystem parent = SubsystemUtils.resolveByPath(req.config, req.chain, parentDepth);
        if (parent == null)
        {
            String parentFqn = SubsystemUtils.chainFqn(req.chain, parentDepth);
            return () -> ToolResult.error("Parent subsystem not found: " + parentFqn //$NON-NLS-1$
                + ". A nested subsystem is created under an EXISTING parent, so create '" //$NON-NLS-1$
                + parentFqn + "' first (or fix the spelling). Use list_subsystems to see the " //$NON-NLS-1$
                + "subsystem tree." + MetadataNodeResolver.yoNotFoundHint(parentFqn)).toJson(); //$NON-NLS-1$
        }
        String requestedFqn = SubsystemUtils.chainFqn(req.chain, req.chain.length);
        if (SubsystemUtils.resolveByPath(req.config, req.chain, req.chain.length) != null)
        {
            return () -> duplicateError(requestedFqn, req.expectedNotExists);
        }

        final String synonymLanguage;
        try
        {
            synonymLanguage = MetadataLanguageUtils.resolveSynonymLanguage(req.config, req.props.synonym,
                req.props.language, "the synonym"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return () -> ToolResult.error(e.getMessage()).toJson();
        }

        BmContext bm = resolveBmContext(req.project, req.projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        if (!(parent instanceof IBmObject))
        {
            return () -> ToolResult.error("Parent subsystem is not a BM object").toJson(); //$NON-NLS-1$
        }

        final long parentBmId = ((IBmObject)parent).bmGetId();
        final IModelObjectFactory factory = bm.factory;
        final Version version = bm.version;
        final IV8Project v8Project = bm.v8Project;
        final Props props = req.props;
        // The chain FQN's type token is the metamodel's own name for the class - the spelling EDT
        // serializes into 'parentSubsystem' - so the canonical address is read off the metamodel
        // rather than spelled out again here.
        final EClass eClass = MdClassPackage.Literals.SUBSYSTEM;
        final String[] createdFqnHolder = { null };
        final String[] parentFqnHolder = { null };
        final boolean headless = HostKind.current() == HostKind.HEADLESS;
        final List<String> missingSnapshot = !headless || synonymLanguage == null ? null
            : MetadataLanguageUtils.localesMissing(req.config, Collections.singletonList(synonymLanguage));
        final boolean unusedSnapshot = headless && MetadataLanguageUtils.isDeclaredButUnused(req.config, synonymLanguage);
        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreateNestedSubsystem", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject txParent = (EObject)tx.getObjectById(parentBmId);
                    if (!(txParent instanceof Subsystem))
                    {
                        throw new RuntimeException("Parent subsystem not found in transaction"); //$NON-NLS-1$
                    }
                    Subsystem owner = (Subsystem)txParent;
                    MetadataOrdering.validateInsertPosition(props.insertPosition, owner.getSubsystems().size());
                    String ownerFqn = ((IBmObject)owner).bmGetFqn();
                    Object created = newTopObject(factory, eClass, v8Project, name,
                        typeProviderFor(eClass, version));
                    if (!(created instanceof Subsystem))
                    {
                        throw new RuntimeException("the EDT factory cannot create a '" + eClass.getName() //$NON-NLS-1$
                            + "' object"); //$NON-NLS-1$
                    }
                    Subsystem newObject = (Subsystem)created;
                    applyScalarProps(newObject, props, synonymLanguage);
                    String childFqn = ownerFqn + "." + eClass.getName() + "." + name; //$NON-NLS-1$ //$NON-NLS-2$
                    tx.attachTopObject((IBmObject)newObject, childFqn);
                    // BOTH directions are written: the parent's 'subsystems' list and the child's
                    // 'parentSubsystem'. They are two independent references (not an EMF eOpposite
                    // pair), and EDT serializes BOTH - the parent lists the child by name, the child
                    // names its parent by FQN - so setting only one leaves a half-linked pair on disk.
                    owner.getSubsystems().add(newObject);
                    if (props.insertPosition != null)
                    {
                        owner.getSubsystems().move(props.insertPosition - 1, newObject);
                    }
                    newObject.setParentSubsystem(owner);
                    factory.fillDefaultReferences(newObject);
                    // The properties beyond synonym / comment, by modify_metadata's own writer, after the
                    // factory defaults they replace (issue #930).
                    MetadataPropertyApplier.applyChanges(newObject, props.writerChanges, tx, childFqn);
                    parentFqnHolder[0] = ownerFqn;
                    createdFqnHolder[0] = childFqn;
                    return null;
                });
            }
            catch (Exception e)
            {
                Activator.logError("Error creating nested subsystem", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create object: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
            }

            // The PARENT .mdo has to be written too: it is what registers the child in its <subsystems>.
            // No Configuration.mdo here - a nested subsystem is not listed at configuration level.
            boolean persisted = BmTransactions.forceExportToDisk(req.project,
                Arrays.asList(createdFqnHolder[0], parentFqnHolder[0]));
            List<String> localesMissing = headless ? missingSnapshot : synonymLanguage == null ? null
                : MetadataLanguageUtils.localesMissing(req.config, Collections.singletonList(synonymLanguage));
            boolean localeUnused = headless ? unusedSnapshot
                : MetadataLanguageUtils.isDeclaredButUnused(req.config, synonymLanguage);
            return success(new SuccessInfo(createdFqnHolder[0], eClass, name, persisted, props,
                synonymLanguage, localesMissing,
                localeUnused, null, req.normReport));
        };
    }

    /**
     * Resolves the EClass of the configuration containment collection named {@code featureName},
     * or {@code null} when the feature is absent or not an EClass-typed collection. Side-effect-free.
     */
    private static EClass resolveCollectionElementType(Configuration config, String featureName)
    {
        EStructuralFeature collection = config.eClass().getEStructuralFeature(featureName);
        if (collection == null || !(collection.getEType() instanceof EClass))
        {
            return null;
        }
        return (EClass)collection.getEType();
    }

    /**
     * Creates a detached TOP object through the project-aware factory overload, so the platform type
     * initializer sees the project and applies its project-dependent defaults (issue #644). Names
     * it and gives a top object that must carry a value type but got none from the factory the
     * designer's default ({@link #ensureMandatoryType}). A SessionParameter has no platform
     * initializer; EDT's New Session Parameter wizard gives it a variable {@code String(10)}.
     *
     * @return the new object, or {@code null} when the factory declines the type
     * @throws IllegalStateException when the object must carry a value type and the default cannot be
     *     built (no type provider); the caller's write transaction then rolls back
     */
    static MdObject newTopObject(IModelObjectFactory factory, EClass eClass, IV8Project v8Project,
        String name, IEObjectProvider typeProvider)
    {
        MdObject created = factory.create(eClass, v8Project);
        if (created == null)
        {
            return null;
        }
        created.setName(name);
        ensureMandatoryType(created, typeProvider);
        return created;
    }

    /**
     * Creates a new ROOT ({@code ExternalDataProcessor} / {@code ExternalReport}) in an existing
     * external-objects project, the way EDT's "New" wizard does: the project-aware factory builds
     * the default content, the root is attached under its standalone FQN, and the project picks it
     * up from the attach event. There is no Configuration here, so only the root's own file is
     * exported.
     *
     * @param ctx the resolved external-objects project
     * @param normFqn the normalized two-segment FQN
     * @param eClass the root EClass the FQN's type token names
     * @return the create-result JSON (success or a ready-to-return error)
     */
    private java.util.function.Supplier<String> createExternalRoot(ProjectContext ctx, String projectName, String normFqn, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        EClass eClass, Props props, boolean expectedNotExists, MdNameNormalizer.Report normReport)
    {
        final String name = normFqn.substring(normFqn.indexOf('.') + 1);
        if (!isValidIdentifier(name))
        {
            return () -> invalidNameError(name);
        }
        String clash = externalRootNameClash(ctx.scope.allExternalObjects(), eClass, name, normFqn,
            projectName, expectedNotExists);
        if (clash != null)
        {
            return () -> clash;
        }

        final String synonymLanguage;
        try
        {
            synonymLanguage = ctx.scope.resolveSynonymLanguage(props.synonym, props.language,
                "the synonym"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return () -> ToolResult.error(e.getMessage()).toJson();
        }

        BmContext bm = resolveBmContext(ctx.project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        final IModelObjectFactory factory = bm.factory;
        final IV8Project v8Project = bm.v8Project;
        final String rootFqn = eClass.getName() + "." + name; //$NON-NLS-1$
        List<String> preparedMissing = HostKind.current() == HostKind.HEADLESS && synonymLanguage != null
            ? ctx.scope.localesMissing(Collections.singletonList(synonymLanguage)) : null;
        boolean preparedUnused = HostKind.current() == HostKind.HEADLESS && ctx.scope.isDeclaredButUnused(synonymLanguage);
        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreateExternalObjectRoot", (tx, pm) -> //$NON-NLS-1$
                {
                    // Re-checked under the write lock: the project's root registry above may lag a commit
                    // (EDT 2026.1 updates it asynchronously), and the attach only rejects the exact FQN.
                    String taken = takenRootFqn(tx, name);
                    if (taken != null)
                    {
                        throw new RootNameTakenException(taken);
                    }
                    MdObject root = ExternalObjectRoots.newRoot(factory, eClass, name, v8Project);
                    if (root == null)
                    {
                        throw new RuntimeException("the EDT factory cannot create a '" + eClass.getName() //$NON-NLS-1$
                            + "' object"); //$NON-NLS-1$
                    }
                    applyScalarProps(root, props, synonymLanguage);
                    tx.attachTopObject((IBmObject)root, rootFqn);
                    factory.fillDefaultReferences(root);
                    return null;
                });
            }
            catch (Exception e)
            {
                for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause())
                {
                    if (t instanceof RootNameTakenException)
                    {
                        return rootClashError(((RootNameTakenException)t).takenFqn, eClass, normFqn,
                            projectName, expectedNotExists);
                    }
                }
                Activator.logError("Error creating external object root", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create object: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
            }

            boolean persisted = BmTransactions.forceExportToDisk(ctx.project, Collections.singletonList(rootFqn));
            List<String> localesMissing = synonymLanguage == null ? null
                : HostKind.current() == HostKind.HEADLESS ? preparedMissing
                    : ctx.scope.localesMissing(Collections.singletonList(synonymLanguage));
            return success(new SuccessInfo(rootFqn, eClass, name, persisted, props, synonymLanguage,
                localesMissing, HostKind.current() == HostKind.HEADLESS ? preparedUnused
                    : ctx.scope.isDeclaredButUnused(synonymLanguage), null, normReport));
        };
    }

    /**
     * The refusal when {@code name} is already taken by a root of the project. EDT's own wizard
     * forbids a name any root already has, whatever its type and case, so this does too.
     *
     * @param roots the project's current roots
     * @return the ready-to-return JSON error, or {@code null} when the name is free
     */
    static String externalRootNameClash(java.util.Collection<? extends MdObject> roots, EClass eClass,
        String name, String normFqn, String projectName, boolean expectedNotExists)
    {
        for (MdObject existing : roots)
        {
            if (existing != null && name.equalsIgnoreCase(existing.getName()))
            {
                return rootClashError(existing.eClass().getName() + "." + existing.getName(), eClass, //$NON-NLS-1$
                    normFqn, projectName, expectedNotExists);
            }
        }
        return null;
    }

    /**
     * The committed root top object already holding {@code name} (either root type, any case), read
     * from the write transaction itself so the check and the attach are atomic.
     *
     * @return that root's FQN, or {@code null} when the name is free
     */
    static String takenRootFqn(IBmTransaction tx, String name)
    {
        for (EClass rootType : new EClass[] { MdClassPackage.Literals.EXTERNAL_DATA_PROCESSOR,
            MdClassPackage.Literals.EXTERNAL_REPORT })
        {
            java.util.Iterator<IBmObject> hits =
                tx.getTopObjectsByFqnIgnoreCase(rootType.getName() + "." + name); //$NON-NLS-1$
            if (hits != null && hits.hasNext())
            {
                IBmObject hit = hits.next();
                String fqn = hit == null ? null : hit.bmGetFqn();
                return fqn != null ? fqn : rootType.getName() + "." + name; //$NON-NLS-1$
            }
        }
        return null;
    }

    /** The name-clash refusal for an existing root {@code existingFqn} ({@code Type.Name}). */
    private static String rootClashError(String existingFqn, EClass eClass, String normFqn,
        String projectName, boolean expectedNotExists)
    {
        if (existingFqn.startsWith(eClass.getName() + ".")) //$NON-NLS-1$
        {
            return duplicateError(normFqn, expectedNotExists);
        }
        return ToolResult.error("Project '" + projectName + "' already has " + existingFqn //$NON-NLS-1$ //$NON-NLS-2$
            + ": the roots of one external-objects project need distinct names whatever their " //$NON-NLS-1$
            + "type. Choose another name for the new " + eClass.getName() + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Carries a root-name clash found inside the write transaction out of the BM task. */
    private static final class RootNameTakenException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;
        final String takenFqn;

        RootNameTakenException(String takenFqn)
        {
            super("An external-objects root named like the new one already exists: " + takenFqn); //$NON-NLS-1$
            this.takenFqn = takenFqn;
        }
    }

    /**
     * Builds the force-export dirty list for a top-object create: the new object's FQN plus the
     * configuration FQN (which registers the object) when present. Side-effect-free.
     */
    private static List<String> dirtyFqns(String normFqn, String configFqn)
    {
        java.util.List<String> dirty = new java.util.ArrayList<>();
        dirty.add(normFqn);
        if (configFqn != null && !configFqn.isEmpty())
        {
            dirty.add(configFqn);
        }
        return dirty;
    }

    /** Dispatch seam: a non-containment collection must attach a new BM top before linking it. */
    static boolean isReferencedTopTarget(CreateTarget target)
    {
        return !target.topLevel && ReferencedTopObjects.isReferencedTopCollection(target.feature);
    }

    /** Create and attach a separate file, then register it with its owner in both directions. */
    private java.util.function.Supplier<String> createReferencedTopObject(IProject project, String projectName, CreateTarget target, // NOSONAR signature is inherent / public-or-test-contract
        Props props, String synonymLanguage, List<String> localesMissing, boolean localeUnused,
        MdNameNormalizer.Report normReport, String configFqn)
    {
        if (!(target.owner instanceof IBmObject))
        {
            return () -> ToolResult.error("Owner is not a BM object").toJson(); //$NON-NLS-1$
        }
        BmContext bm = resolveBmContext(project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        final long ownerBmId = ((IBmObject)target.owner).bmGetId();
        final String[] childFqn = { null };
        final String[] parentFqn = { null };
        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreateReferencedTopObject", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject owner = (EObject)tx.getObjectById(ownerBmId);
                    if (!(owner instanceof IBmObject))
                    {
                        throw new IllegalStateException("Owner object not found in transaction"); //$NON-NLS-1$
                    }
                    if (childByName(owner, target.feature, target.childName) != null)
                    {
                        throw new IllegalStateException("Member already exists: " + target.childName); //$NON-NLS-1$
                    }
                    String ownerFqn = ((IBmObject)owner).bmGetFqn();
                    MetadataOrdering.validateInsertPosition(props.insertPosition,
                        MetadataOrdering.members(owner, target.feature).size());
                    MdObject child = newTopObject(bm.factory, target.elementType, bm.v8Project,
                        target.childName, typeProviderFor(target.elementType, bm.version));
                    if (child == null)
                    {
                        throw new IllegalStateException("The EDT factory cannot create a '" //$NON-NLS-1$
                            + target.elementType.getName() + "' object"); //$NON-NLS-1$
                    }
                    applyScalarProps(child, props, synonymLanguage);
                    String attached = ReferencedTopObjects.attachFqn(ownerFqn, child.eClass(), target.childName);
                    ReferencedTopObjects.attachAndLink(tx, owner, target.feature, child, attached, bm.factory);
                    MetadataOrdering.positionCreated(owner, target.feature, child, props.insertPosition);
                    childFqn[0] = attached;
                    parentFqn[0] = ownerFqn;
                    return null;
                });
            }
            catch (Exception e)
            {
                Activator.logError("Error creating referenced top object", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create object: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
            }
            List<String> exportFqns = dirtyFqns(childFqn[0], configFqn);
            exportFqns.add(parentFqn[0]);
            boolean persisted = BmTransactions.forceExportToDisk(project, exportFqns);
            return success(new SuccessInfo(childFqn[0], target.elementType, target.childName, persisted, props,
                synonymLanguage, localesMissing, localeUnused, null, normReport));
        };
    }

    // ---- member creation (mirrors the former add_metadata_attribute, generalized) ---------------

    private java.util.function.Supplier<String> createMember(IProject project, String projectName, CreateTarget target, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String normFqn, Props props, String synonymLanguage, List<String> localesMissing,
        boolean localeUnused, MdNameNormalizer.Report normReport)
    {
        // Members are created inside a write transaction. Only TOP objects are re-fetchable by
        // bmId, so we re-fetch the TOP object and re-navigate to the leaf's owner BY NAME inside the
        // transaction - this is what lets a member of a NESTED object (e.g. a tabular-section
        // attribute) be created, not just a direct member of the top object.
        if (!(target.topObject instanceof IBmObject))
        {
            return () -> ToolResult.error("Top object is not a BM object").toJson(); //$NON-NLS-1$
        }
        BmContext bm = resolveBmContext(project, projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }

        final long topBmId = ((IBmObject)target.topObject).bmGetId();
        final String[] parts = normFqn.split("\\."); //$NON-NLS-1$
        final EStructuralFeature feature = target.feature;
        final EClass elementType = target.elementType;
        final String name = target.childName;
        // The walk starts at the root, but a referenced Table owns its members' file.
        final String[] fileOwnerFqn = { null };
        final String[] createdFqn = { normFqn };
        final IModelObjectFactory factory = bm.factory;
        final Version version = bm.version;

        final String[] templateContentFqn = { null };
        return () -> {
            final EClass createdKind;
            final String templateFilePath;
            try (TemplateContentSupport.Context templates = new TemplateContentSupport.Context(project))
            {
                createdKind = BmTransactions.<EClass>write(bm.bmModel, "CreateMetadataMember", (tx, pm) -> //$NON-NLS-1$
                {
                    EObject owner = resolveMemberOwnerInTx(tx, topBmId, parts, feature, name);
                    MetadataOrdering.validateInsertPosition(props.insertPosition,
                        MetadataOrdering.members(owner, (EReference)feature).size());
                    MemberChildSpec spec =
                        new MemberChildSpec(factory, elementType, owner, version, name, props,
                            synonymLanguage, feature);
                    MdObject child = createMemberChild(spec);
                    MetadataOrdering.positionCreated(owner, (EReference)feature, child, props.insertPosition);
                    MetadataPropertyApplier.applyChanges(child, props.writerChanges, tx, normFqn);
                    fileOwnerFqn[0] = ReferencedTopObjects.fileOwnerFqn(owner);
                    if ("ExternalDataSource".equals(parts[0])) //$NON-NLS-1$
                    {
                        String canonical = MetadataNodeResolver.resolvableAddressOf(child);
                        if (canonical != null)
                        {
                            createdFqn[0] = canonical;
                        }
                    }
                    if (child instanceof BasicTemplate)
                    {
                        templateContentFqn[0] = templates.initialize((BasicTemplate)child,
                            props.templateType == null ? TemplateType.SPREADSHEET_DOCUMENT : props.templateType, tx);
                    }
                    return child.eClass();
                });
                templates.commit();
                templateFilePath = templates.templateFilePath();
            }
            catch (Exception e)
            {
                Refusals.log("Error creating metadata member", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create member: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
            }

            boolean persisted = BmTransactions.forceExportToDisk(project, templateContentFqn[0] == null
                ? List.of(fileOwnerFqn[0]) : List.of(fileOwnerFqn[0], templateContentFqn[0]));
            return success(new SuccessInfo(createdFqn[0], createdKind, name, persisted, props, synonymLanguage,
                localesMissing, localeUnused, null, normReport), templateFilePath);
        };
    }

    /**
     * Re-fetches the member's TOP object by {@code topBmId} inside the transaction and re-navigates
     * to the leaf's owner BY NAME (per the FQN {@code parts}), then asserts the new member does not
     * already exist on {@code feature}. Returns the resolved owner. Runs inside the write
     * transaction; performs no mutation.
     *
     * @throws RuntimeException if the top object or owner cannot be re-resolved, or the member exists
     */
    private static EObject resolveMemberOwnerInTx(IBmTransaction tx, long topBmId, String[] parts,
        EStructuralFeature feature, String name)
    {
        EObject top = (EObject)tx.getObjectById(topBmId);
        if (top == null)
        {
            throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
        }
        EObject owner = MetadataNodeResolver.resolveOwnerInTx(top, parts);
        if (owner == null)
        {
            throw new RuntimeException("Could not re-navigate to the owner inside the transaction"); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
        }
        if (childByName(owner, feature, name) != null)
        {
            throw new RuntimeException("Member already exists: " + name); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
        }
        return owner;
    }

    /**
     * Immutable inputs for building one member child inside the write transaction, grouping the
     * arguments so the child-creation helpers stay within the parameter limit.
     */
    static final class MemberChildSpec
    {
        final IModelObjectFactory factory;
        final EClass elementType;
        final EObject owner;
        final Version version;
        final String name;
        final Props props;
        final String synonymLanguage;
        final EStructuralFeature feature;
        /** The platform type provider a member left without its mandatory type is defaulted with. */
        final IEObjectProvider typeProvider;

        /**
         * The spec the write transaction builds: the type provider is the platform's one for the
         * project's version, looked up only for a member with a value type
         * ({@link CreateMetadataTool#typeProviderFor}).
         */
        MemberChildSpec(IModelObjectFactory factory, EClass elementType, EObject owner, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version, String name, Props props, String synonymLanguage,
            EStructuralFeature feature)
        {
            this(factory, elementType, owner, version, name, props, synonymLanguage, feature,
                typeProviderFor(elementType, version));
        }

        /** A spec with an explicit type provider (the headless tests pass a mocked one). */
        MemberChildSpec(IModelObjectFactory factory, EClass elementType, EObject owner, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version, String name, Props props, String synonymLanguage,
            EStructuralFeature feature, IEObjectProvider typeProvider)
        {
            this.factory = factory;
            this.elementType = elementType;
            this.owner = owner;
            this.version = version;
            this.name = name;
            this.props = props;
            this.synonymLanguage = synonymLanguage;
            this.feature = feature;
            this.typeProvider = typeProvider;
        }
    }

    /**
     * Creates and attaches one member child to its (tx-fetched) owner, dispatching to the
     * factory-initialized or the plain construction path ({@link #isFactoryInitializedChild}).
     * Performs the irreversible BM mutation; runs inside the write transaction at the same point the
     * inline code did.
     *
     * @return the created child
     */
    static MdObject createMemberChild(MemberChildSpec spec)
    {
        // prepareMainSchema judged an adopted report's main-DCS state in the preparation read; it can become None
        // before this transaction, and EDT's .mdo writer would then drop the reference (issue #919). Recheck the
        // transaction-local owner before anything is created, so a refusal rolls back a clean no-op.
        if (spec.props.setAsDefault && MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(spec.elementType))
        {
            AdoptedPropertyRouter.requireStillWritten(spec.owner, DcsMainSchemaOwner.feature(spec.owner), null, null);
        }
        return isFactoryInitializedChild(spec.elementType) ? createFactoryInitializedChild(spec)
            : createPlainChild(spec);
    }

    /**
     * Factory-initialized member path (Form / Template / Recalculation, and every member with a value
     * type): the parent-aware factory hands the member to its OWNER's type initializer, which wires
     * the designer defaults - a Recalculation's produced types, an attribute's or a dimension's type
     * and input flags. A bare create is the fallback when the factory declines, and a member left
     * without its mandatory type gets the per-kind default ({@link #ensureMandatoryType}). Explicit
     * synonym / comment are applied after the factory, so they win. Performs the BM mutation inside
     * the write transaction.
     *
     * @return the created and attached child
     */
    private static MdObject createFactoryInitializedChild(MemberChildSpec spec)
    {
        MdObject child = (MdObject)spec.factory.create(spec.elementType, spec.owner, spec.version);
        if (child == null)
        {
            child = (MdObject)EcoreUtil.create(spec.elementType);
        }
        child.setName(spec.name);
        if (child.getUuid() == null)
        {
            child.setUuid(UUID.randomUUID());
        }
        // The factory does not default a template's type; set the platform default.
        if (child instanceof BasicTemplate && ((BasicTemplate)child).getTemplateType() == null)
        {
            ((BasicTemplate)child).setTemplateType(TemplateType.SPREADSHEET_DOCUMENT);
        }
        ensureMandatoryType(child, spec.typeProvider);
        applyScalarProps(child, spec.props, spec.synonymLanguage);
        addToFeature(spec.owner, spec.feature, child);
        // setAsDefault was validated by prepareMainSchema (issue #919): the report now points at its new DCS.
        if (spec.props.setAsDefault && child instanceof BasicTemplate)
        {
            DcsMainSchemaOwner.setMain(spec.owner, (BasicTemplate)child);
        }
        spec.factory.fillDefaultReferences(child);
        return child;
    }

    /**
     * Plain member path (EnumValue, Command, TabularSection, ...: the members with no value type): a
     * bare {@code EcoreUtil.create}, named, given a UUID and attached. Performs the BM mutation inside
     * the write transaction.
     *
     * @return the created and attached child
     */
    private static MdObject createPlainChild(MemberChildSpec spec)
    {
        MdObject child = (MdObject)EcoreUtil.create(spec.elementType);
        child.setName(spec.name);
        child.setUuid(UUID.randomUUID());
        applyScalarProps(child, spec.props, spec.synonymLanguage);
        addToFeature(spec.owner, spec.feature, child);
        return child;
    }

    // ---- form-content member creation (the cross-model hop into the editable Form) ---------------

    /**
     * Creates a member of a form's CONTENT model (a form attribute / command / visual item) addressed
     * by a form FQN. Forms are a separate top object reached from the {@code BasicForm} mdo via
     * {@code getForm()}; the mutation runs on the re-fetched content form inside a write transaction
     * and the content form's OWN FQN is force-exported (it serializes to {@code Form.form}). The
     * success message comes from {@link #formMemberSuccessMessage}: a created COMMAND is told it has
     * no action yet, and how to bind one.
     */
    private String createFormMember(String projectName, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        FormElementWriter.Kind kind = FormElementWriter.kindForToken(ref.kindToken);
        if (kind == null)
        {
            return ToolResult.error("Unsupported form element kind '" + ref.kindToken + "' in '" //$NON-NLS-1$ //$NON-NLS-2$
                + normFqn + "'. Supported form kinds: Attribute, Command, Parameter, Group, " //$NON-NLS-1$
                + "Decoration, Field, Button, Table, Column ('...Attribute.AttrName.Column.ColName' " //$NON-NLS-1$
                + "or '...Attribute.AttrName.Column.TabularSection.ColName') and Handler for events.") //$NON-NLS-1$
                .toJson();
        }
        if (!isValidIdentifier(ref.name))
        {
            return ToolResult.error("Invalid name '" + ref.name + "'. A name must start with a letter " //$NON-NLS-1$ //$NON-NLS-2$
                + "or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
        }

        FormMemberProps fmProps = new FormMemberProps();
        String propErr = parseFormMemberProperties(properties, kind, normReport, fmProps);
        if (propErr != null)
        {
            return propErr;
        }

        ProjectContext ctx = resolveProjectAndScope(projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        IProject project = ctx.project;
        MetadataScope scope = ctx.scope;

        final FormElementWriter.Kind fKind = kind;
        final String[] createdTablePath = new String[1];
        // A COLUMN's owner is named by the FQN itself ('...Attribute.AttrName.Column.ColName'), so it
        // takes the parent slot; every other kind nests via the optional `parent` property (#295).
        final String parent = ref.isAttributeColumn() ? ref.ownerAttributeName : fmProps.parentName;
        final String bind = fmProps.bindTarget;
        final String titleText = fmProps.titleVal;
        // The designer's auto-children (extended tooltip / context menu) get script-variant
        // localized name suffixes, like FormObjectDefaultNameProvider.
        final boolean russianAutoNames = readPreparation(project, () -> preparationScope(ctx).scriptVariant() == ScriptVariant.RUSSIAN);
        final String[] createdKind = new String[1];

        // Resolved BEFORE the write (it needs only the configuration) so the success payload can
        // echo the locale actually used and the ones still missing a translation. Issue #298.
        final String titleLanguage;
        try
        {
            titleLanguage = readPreparation(project, () -> preparationScope(ctx).resolveSynonymLanguage(fmProps.titleVal,
                fmProps.titleLang, "the title")); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        // A Table with no explicit title still gets a GENERATED one (its own name, the way the
        // designer builds it), so a locale is needed even when the caller supplied no title: the
        // configuration's own default rather than a code guessed from the script variant (#298).
        // A configuration that declares NO language at all still gets its generated title - under
        // the script-variant locale, exactly as before this change. Losing the title outright would
        // be a regression, and a language-less configuration offers nothing better to key it by.
        String resolvedTitleLanguage = readPreparation(project, () -> preparationScope(ctx).defaultLanguageCode());
        if (resolvedTitleLanguage == null)
        {
            resolvedTitleLanguage = russianAutoNames ? "ru" : "en"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        final String writeTitleLanguage = titleLanguage != null ? titleLanguage : resolvedTitleLanguage;

        final boolean persisted;
        // The form as the model resolved it: its names, not the caller's spelling, locate its module.
        final MdObject editedForm;
        final FormElementWriter.FormEditContext editedFormContext;
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project, scope,
                ref.formPath, "Form not found for '" + normFqn + "'. Address a form as " //$NON-NLS-1$ //$NON-NLS-2$
                    + "'Type.Object.Form.FormName' or 'CommonForm.FormName'; check with " //$NON-NLS-1$
                    + "get_metadata_objects and get_metadata_details." //$NON-NLS-1$
                    + readPreparation(project, () -> preparationScope(ctx).addressingHint(ref.formPath)));
            editedForm = fctx.mdForm;
            editedFormContext = fctx;

            // A Table auto-generates one column per tabular-section attribute; the column names come
            // from the metadata owner (the form model alone cannot enumerate them), resolved here.
            final List<String> tableColumns = fKind == FormElementWriter.Kind.TABLE
                ? readPreparation(project, () -> resolveTabularSectionColumns(preparationScope(ctx), ref.formPath, bind)) : null;
            persisted = FormElementWriter.writeEditableForm(fctx, "CreateFormMember", //$NON-NLS-1$
                (formModel, tx) ->
                {
                    String err = writeFormMember(formModel, ref, fKind, parent, bind, tableColumns,
                        titleLanguage, writeTitleLanguage, titleText, russianAutoNames, createdKind,
                        createdTablePath);
                    if (err != null)
                    {
                        // A refusal. The writers RAISE a model/platform failure (modelLacks) and
                        // only RETURN caller refusals, so what arrives here is always the latter.
                        throw Refusals.state(err);
                    }
                });
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Refusals.log("Error creating form member", e); //$NON-NLS-1$
            return ToolResult.error("Failed to create form element: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
        }

        ToolResult formResult = formMemberResult(normFqn,
            createdKind[0] != null ? createdKind[0] : fKind.name(), ref.name, persisted, createdTablePath[0]);
        // The locale a title actually landed under: the caller's when it supplied one, otherwise the
        // resolved fallback for a TABLE, which always gets a GENERATED title (its own name). Any other
        // kind without a title writes nothing localized, so it reports nothing.
        String writtenTitleLanguage = titleLanguage != null ? titleLanguage
            : (fKind == FormElementWriter.Kind.TABLE ? writeTitleLanguage : null);
        if (writtenTitleLanguage != null)
        {
            // The element is NEW, so its title map carries exactly the locale just written; the rest
            // of the declared locales are what the caller still owes a translation for (#298).
            formResult.put(KEY_LANGUAGE, writtenTitleLanguage).put(KEY_LOCALES_MISSING,
                readPreparation(project, () -> preparationScope(ctx).localesMissing(Collections.singletonList(writtenTitleLanguage))));
            if (readPreparation(project, () -> preparationScope(ctx).isDeclaredButUnused(writtenTitleLanguage)))
            {
                formResult.put(KEY_LOCALE_UNUSED, true);
            }
        }
        normReport.addTo(formResult);
        // A created COMMAND has no action yet: the message says so and quotes the address that binds
        // it, after a look into the form module for a method of the command's name (issue #628).
        return formResult.put(McpKeys.MESSAGE,
            HostKind.current() == HostKind.HEADLESS
                ? editedFormContext.read(form -> formMemberSuccessMessage(project, fKind, normFqn, ref, form))
                : formMemberSuccessMessage(project, fKind, normFqn, ref, editedForm)).toJson();
    }

    /**
     * Writes one form member into the tx-bound form model. This is the one place the parsed address's
     * table token reaches the writer; it never travels in the binding slot. A created additional column
     * reports the table path of the entry it landed in through {@code createdTablePath[0]} (issue #737).
     * Creation takes ONE table segment: a nested table path is read, modified, renamed and deleted by its
     * full address, but not created here.
     */
    static String writeFormMember(EObject formModel, FormElementWriter.FormMemberRef ref, // NOSONAR the out-parameters mirror the writer's
        FormElementWriter.Kind kind, String parent, String bind, List<String> tableColumns, String titleLanguage,
        String writeTitleLanguage, String titleText, boolean russianAutoNames, String[] createdKind,
        String[] createdTablePath)
    {
        if (kind == FormElementWriter.Kind.TABLE)
        {
            return FormElementWriter.createTable(formModel, ref.name, parent, bind, tableColumns,
                writeTitleLanguage, titleText, russianAutoNames, createdKind);
        }
        List<String> tableSegments = ref.tablePathSegments;
        if (tableSegments != null && tableSegments.size() > 1)
        {
            return "Nested table path '" + String.join(".", ref.additionalTablePath()) //$NON-NLS-1$ //$NON-NLS-2$
                + "': nested tables are not created by this tool. Create an additional column under a " //$NON-NLS-1$
                + "tabular section directly below the attribute ('...Attribute." + ref.ownerAttributeName //$NON-NLS-1$
                + ".Column.<TabularSection>.<Name>'); a nested column that already exists can be read, " //$NON-NLS-1$
                + "modified, renamed and deleted by its full address."; //$NON-NLS-1$
        }
        return FormElementWriter.createMember(formModel, kind, ref.name, parent, bind, titleLanguage, titleText,
            russianAutoNames, createdKind, tableSegments == null ? null : tableSegments.get(0), createdTablePath);
    }

    /** The common part of a created form member's response; {@code tablePath} only for an additional column. */
    static ToolResult formMemberResult(String normFqn, String kind, String name, boolean persisted,
        String tablePath)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("kind", kind) //$NON-NLS-1$
            .put("name", name) //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted);
        if (tablePath != null)
        {
            result.put("tablePath", tablePath); //$NON-NLS-1$
        }
        return result;
    }

    // ---- a created form command's unbound action (issue #628) ------------------------------------

    /**
     * The success message of a created form member. A COMMAND's message says the command has no
     * action yet, after a look into the module of the form it was created on; every other kind keeps
     * {@code Created <fqn>} and reads no file.
     *
     * <p>Creating a command never binds its action - only {@code ...Command.C.Handler.Action} does - so
     * a created command is a button that does nothing until that second call. Told just "Created", an
     * agent wired dead buttons, even on a form whose module already held the procedure it meant. The
     * module is read best-effort and outside any BM transaction (it is a workspace file): a read that
     * fails costs the message its precision, never the create its success.</p>
     *
     * @param project the project the form was edited in; ITS module is read - for an adopted form, the
     *     extension's own copy, never the base configuration's
     * @param kind the created member's kind
     * @param fqn the address the member was created on, echoed back
     * @param ref the parsed address: the form path and the member name
     * @param mdForm the edited form as the model resolved it, or {@code null}
     * @return the message for the success payload
     */
    static String formMemberSuccessMessage(IProject project, FormElementWriter.Kind kind, String fqn,
        FormElementWriter.FormMemberRef ref, MdObject mdForm)
    {
        FormModuleLook look = kind == FormElementWriter.Kind.COMMAND
            ? lookIntoFormModule(project, ref.formPath, mdForm, ref.name) : FormModuleLook.NOTHING;
        return formMemberCreatedMessage(kind, fqn, ref.name, look);
    }

    /**
     * The text of {@link #formMemberSuccessMessage}. For a COMMAND it says the action is missing and
     * quotes the address that binds it, exactly as the caller can pass it back, together with what the
     * form module holds under the command's name.
     *
     * <p>Every route BINDS before a procedure is written, because the other order costs warnings: a
     * bind to a procedure that already exists changes only the form, EDT does not re-check the form
     * module then, and the procedure keeps its {@code module-unused-method} and
     * {@code module-structure-form-event-regions} warnings until the form's owner is revalidated
     * (issue #628, item 3). So, for what the module holds under the name:</p>
     * <ul>
     * <li>nothing (or there is no module, or it could not be read): bind the action, then write the
     * procedure the binding names - the command's own name by default. When a line of the module is a
     * shape the text scan cannot read, a procedure of that name may be hiding there, and the append
     * that would add one checks no names, so the advice to write it says so;</li>
     * <li>a PROCEDURE: binding it is the one call left - named the way the module writes it - and, as
     * the procedure came first, the revalidation that brings the module's warnings up to date;</li>
     * <li>a FUNCTION: the generic advice would give the module a second method of that name, so the
     * action is bound to a new name, and a procedure of that name is written afterwards.</li>
     * </ul>
     * Every variant ends a closed sentence: the written object's marker report is appended after it.
     *
     * @param kind the created member's kind
     * @param fqn the address the member was created on
     * @param name the member's name
     * @param look what the look into the form found: the module's method of that name, a line the
     *     scan cannot read, the owner to revalidate; {@link FormModuleLook#NOTHING} when there was
     *     nothing to look at
     * @return the message
     */
    static String formMemberCreatedMessage(FormElementWriter.Kind kind, String fqn, String name,
        FormModuleLook look)
    {
        String created = "Created " + MetadataTypeUtils.toCanonicalEnglishFqn(fqn); //$NON-NLS-1$
        if (kind != FormElementWriter.Kind.COMMAND)
        {
            return created;
        }
        String action = "'" + MetadataTypeUtils.toCanonicalEnglishFqn(fqn) + ".Handler.Action'"; //$NON-NLS-1$ //$NON-NLS-2$
        String unbound = created + ". The command has no action yet, so a button bound to it does nothing"; //$NON-NLS-1$
        BslModuleUtils.TextMethod sameNamed = look != null ? look.sameNamed : null;
        if (sameNamed == null || !sameNamed.found)
        {
            String route = unbound + ": bind the action with create_metadata on " + action //$NON-NLS-1$
                + " (its 'procedure' defaults to the command name '" + name //$NON-NLS-1$
                + "'), then add that procedure with write_module_source"; //$NON-NLS-1$
            String unscanned = look != null ? look.unscanned : null;
            return unscanned == null ? route + "." //$NON-NLS-1$
                : route + " unless the form module already declares it: the module has " + unscanned //$NON-NLS-1$
                    + ", which this look-up cannot read."; //$NON-NLS-1$
        }
        String method = "'" + sameNamed.matchedName + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        if (sameNamed.isFunction)
        {
            return unbound + ". The form module's " + method //$NON-NLS-1$
                + " is a function, and a command's action is a procedure, which cannot share that name: " //$NON-NLS-1$
                + "bind the action with create_metadata on " + action //$NON-NLS-1$
                + " with a new name as 'procedure', then add a procedure of that new name with " //$NON-NLS-1$
                + "write_module_source."; //$NON-NLS-1$
        }
        String owner = look != null ? look.owner : null;
        String revalidated = owner != null ? "'" + owner + "'" : "the object that owns the form"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return unbound + ". The form module already has procedure " + method + ": create_metadata on " //$NON-NLS-1$ //$NON-NLS-2$
            + action + " with procedure " + method + " binds it in one call. Then run revalidate_objects on " //$NON-NLS-1$ //$NON-NLS-2$
            + revalidated + ": EDT does not re-check the form module on that bind, so until then its " //$NON-NLS-1$
            + "module-unused-method and module-structure-form-event-regions warnings on " + method //$NON-NLS-1$
            + " still treat it as unbound."; //$NON-NLS-1$
    }

    /**
     * What a look into a created command's form found: the module's method of the command's name, or -
     * when there was none to see - a line whose shape the text scan cannot read, which could be hiding
     * one; and the object that owns the form, whose revalidation a bind to an existing procedure needs.
     */
    static final class FormModuleLook
    {
        /** No module, an unreadable one, or one that plainly lacks the name - and no owner named. */
        static final FormModuleLook NOTHING = new FormModuleLook(null, null, null);

        /** The module's method of the command's name, or {@code null}. */
        final BslModuleUtils.TextMethod sameNamed;

        /**
         * When no such method was seen: the module line the scan cannot read, as a phrase that
         * completes "the module has ..." and names the line - or {@code null}.
         */
        final String unscanned;

        /** The address of the object that owns the form, as revalidate_objects takes it, or {@code null}. */
        final String owner;

        FormModuleLook(BslModuleUtils.TextMethod sameNamed, String unscanned, String owner)
        {
            this.sameNamed = sameNamed;
            this.unscanned = unscanned;
            this.owner = owner;
        }

        /**
         * This look, for a form the object at {@code ownerAddress} owns.
         *
         * @param ownerAddress the owner's address, or {@code null}
         * @return the look with that owner
         */
        FormModuleLook ownedBy(String ownerAddress)
        {
            return new FormModuleLook(sameNamed, unscanned, ownerAddress);
        }
    }

    /**
     * Looks into the edited form's module for a method named like a just-created command, and names
     * the form's owner. No module, or one that could not be read - logged once as a warning, never
     * thrown - is {@link FormModuleLook#NOTHING}. A workspace file read, so it runs outside any BM
     * transaction; the names the model resolved are read here too, inside the same guard, so a model
     * read that fails after the write costs the message its precision, never the create its answer.
     *
     * <p>A module already on disk that the workspace tree does not show yet - written outside EDT and
     * not refreshed - is read from disk all the same: it is the module EDT will load, and taking it
     * for none would advise writing a procedure it may already declare.</p>
     */
    private static FormModuleLook lookIntoFormModule(IProject project, String formPath, MdObject mdForm,
        String name)
    {
        String modulePath = null;
        try
        {
            modulePath = formModulePath(formPath, mdForm);
            IFile module = project == null || modulePath == null ? null
                : project.getFile(new Path(modulePath));
            if (module == null || !(module.exists() || isOnDisk(module)))
            {
                return FormModuleLook.NOTHING;
            }
            // readFileLines reads from the file system when the workspace cannot serve the file.
            return lookInto(BslModuleUtils.readFileLines(module), name)
                .ownedBy(formOwnerAddress(formPath, mdForm));
        }
        catch (Exception e)
        {
            String where = modulePath != null ? modulePath : formPath;
            Activator.logWarning("create_metadata: could not look for a method named '" + name //$NON-NLS-1$
                + "' in the form module " + where //$NON-NLS-1$
                + ", so the created command's message gives the generic action route: " + e); //$NON-NLS-1$
            return FormModuleLook.NOTHING;
        }
    }

    /** Whether a workspace file the tree does not show is on disk all the same. */
    private static boolean isOnDisk(IFile file)
    {
        IPath location = file.getLocation();
        return location != null && location.toFile().isFile();
    }

    /**
     * What {@code moduleLines} hold under {@code name}: the same-named method, or - when the scan sees
     * none - the first line whose shape it cannot read, since a declaration could be hiding there.
     *
     * @param moduleLines the module's lines, may be {@code null}
     * @param name the name looked for, may be {@code null}
     * @return the look, naming no owner; {@link FormModuleLook#NOTHING} when the module plainly lacks
     *     the name
     */
    static FormModuleLook lookInto(List<String> moduleLines, String name)
    {
        BslModuleUtils.TextMethod sameNamed = sameNamedMethod(moduleLines, name);
        if (sameNamed != null)
        {
            return new FormModuleLook(sameNamed, null, null);
        }
        String unscanned = unscannedLine(moduleLines);
        return unscanned == null ? FormModuleLook.NOTHING : new FormModuleLook(null, unscanned, null);
    }

    /**
     * The first line of {@code moduleLines} whose shape the shared text scan cannot read, as a phrase
     * that completes "the module has ..." - or {@code null} when it reads every line.
     *
     * <p>The scan sees a declaration only where one starts its own line. Legal BSL can put one
     * elsewhere - behind its pragma on the same line, say, or with its name on the next line - and
     * {@link BslModuleUtils#unaddressable} names those shapes. A module holding one cannot be said to
     * lack the command's procedure, and write_module_source's append, which would add it, checks no
     * names.</p>
     *
     * @param moduleLines the module's lines, may be {@code null}
     * @return the phrase, naming the line, or {@code null}
     */
    static String unscannedLine(List<String> moduleLines)
    {
        BslModuleUtils.Unaddressable hidden = moduleLines == null || moduleLines.isEmpty() ? null
            : BslModuleUtils.unaddressable(moduleLines);
        return hidden == null ? null : hidden.what + " (line " + (hidden.line + 1) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The edited form's address in the names the MODEL resolved: {@code {Type, Owner, Form}} for a
     * form an object owns, {@code {CommonForm, Form}} for a common form - or {@code null} when the
     * model cannot give them.
     *
     * <p>The model lookup ignores case and the workspace path does not, so the caller's spelling of the
     * owner and form names ({@code catalog.GOODS.Form.itemform}) would miss the folder EDT wrote
     * ({@code Catalogs/Goods/Forms/ItemForm}). The TYPE token is taken from the path, as given: it only
     * selects the type, which every consumer canonicalizes in either language and any case.</p>
     *
     * @param formPath the parsed form path - {@code Type.Object.forms.Form} or {@code CommonForm.Form}
     * @param mdForm the form as the model resolved it; an owned form is contained by its owner
     * @return the names, or {@code null}
     */
    private static String[] resolvedFormNames(String formPath, MdObject mdForm)
    {
        String formName = mdForm != null ? mdForm.getName() : null;
        if (formPath == null || formName == null || formName.isEmpty())
        {
            return null;
        }
        String[] parts = formPath.split("\\."); //$NON-NLS-1$
        if (parts.length == 2)
        {
            // CommonForm.Name: the common form IS the resolved object.
            return new String[] {parts[0], formName};
        }
        EObject owner = mdForm.eContainer();
        String ownerName = owner instanceof MdObject ? ((MdObject)owner).getName() : null;
        if (parts.length != 4 || ownerName == null || ownerName.isEmpty())
        {
            return null;
        }
        return new String[] {parts[0], ownerName, formName};
    }

    /**
     * The form path {@code <owner>.forms.<Form>} of a form of an external data source Table / Cube /
     * DimensionTable, in the CANONICAL owner address and names the model resolved (never the caller's
     * spelling: the workspace compares paths case-sensitively); {@code null} for any other form.
     */
    private static String nestedFormPath(String formPath, MdObject mdForm)
    {
        FormAddress address = FormAddress.ofPath(formPath);
        if (address == null || !address.isNested() || mdForm == null || mdForm.getName() == null
            || !(mdForm.eContainer() instanceof MdObject))
        {
            return null;
        }
        return MetadataNodeResolver.addressOf((MdObject)mdForm.eContainer()) + ".forms." + mdForm.getName(); //$NON-NLS-1$
    }

    /**
     * Where the module of an edited form lives, relative to the project, built from the names the
     * MODEL resolved (see {@link #resolvedFormNames}) - or {@code null} when it cannot give them.
     *
     * @param formPath the parsed form path - {@code Type.Object.forms.Form} or {@code CommonForm.Form}
     * @param mdForm the form as the model resolved it; an owned form is contained by its owner
     * @return the project-relative module path, or {@code null}
     */
    static String formModulePath(String formPath, MdObject mdForm)
    {
        String nested = nestedFormPath(formPath, mdForm);
        if (nested != null)
        {
            return MetadataPathResolver.resolveFormModulePath(nested);
        }
        String[] names = resolvedFormNames(formPath, mdForm);
        if (names == null)
        {
            return null;
        }
        return MetadataPathResolver.resolveFormModulePath(names.length == 2
            ? names[0] + "." + names[1] //$NON-NLS-1$
            : FormElementWriter.formPathOf(names[0], names[1], names[2]));
    }

    /**
     * The address of the object that owns an edited form, the way revalidate_objects takes it:
     * {@code Type.Owner} for a form an object owns, {@code CommonForm.Name} for a common form - under
     * the English type token and in the names the MODEL resolved, so it is the object's own FQN
     * whatever case and language the caller typed - or {@code null} when the model cannot give them.
     *
     * <p>Revalidating that object is what brings the module's warnings up to date after a bind to a
     * procedure that already exists, which EDT does not re-check (issue #628, item 3).</p>
     *
     * @param formPath the parsed form path - {@code Type.Object.forms.Form} or {@code CommonForm.Form}
     * @param mdForm the form as the model resolved it; an owned form is contained by its owner
     * @return the owner's FQN, or {@code null}
     */
    static String formOwnerAddress(String formPath, MdObject mdForm)
    {
        String nested = nestedFormPath(formPath, mdForm);
        if (nested != null)
        {
            // A form of an external data source Table / Cube is revalidated with its data source.
            String[] owner = nested.split("\\."); //$NON-NLS-1$
            return owner[0] + "." + owner[1]; //$NON-NLS-1$
        }
        String[] names = resolvedFormNames(formPath, mdForm);
        String type = names != null ? MetadataTypeUtils.toEnglishSingular(names[0]) : null;
        return type != null ? type + "." + names[1] : null; //$NON-NLS-1$
    }

    /**
     * The method of {@code moduleLines} named {@code name} - matched ignoring case, as 1C matches
     * identifiers - or {@code null}. The shared text scan takes a declaration only where one STARTS
     * its line, so neither a commented-out declaration ({@code // Procedure Go()}) nor one inside a
     * string literal - whose continuation lines start with {@code |} - is a method of the module; and
     * it compares whole names, so {@code Go2} is not a {@code Go}.
     *
     * @param moduleLines the module's lines, may be {@code null}
     * @param name the name looked for, may be {@code null}
     * @return the method - its name as the module writes it, and whether it is a function - or
     *     {@code null}
     */
    static BslModuleUtils.TextMethod sameNamedMethod(List<String> moduleLines, String name)
    {
        if (moduleLines == null || moduleLines.isEmpty() || name == null || name.isEmpty())
        {
            return null;
        }
        BslModuleUtils.TextMethod method = BslModuleUtils.findMethodViaText(moduleLines, name);
        return method.found ? method : null;
    }

    /**
     * Resolves the attribute names of the tabular section a table's {@code dataPath} addresses, so the
     * table can auto-generate one column per attribute - the way the designer does on a TS drop. Reads
     * the form owner (parsed from {@code formPath} = {@code Type.Object.forms.FormName}) and its tabular
     * section named by the {@code dataPath} tail ({@code Object.<TS>}). Best-effort: returns an empty
     * list when the owner / tabular section cannot be resolved (the table is still created, with just
     * the standard LineNumber column).
     */
    private static List<String> resolveTabularSectionColumns(MetadataScope scope, String formPath,
        String dataPath)
    {
        List<String> columns = new java.util.ArrayList<>();
        if (dataPath == null || dataPath.isEmpty() || formPath == null)
        {
            return columns;
        }
        String[] seg = formPath.split("\\."); //$NON-NLS-1$
        FormAddress address = FormAddress.ofPath(formPath);
        if (seg.length < 2 || (address != null && address.isNested()))
        {
            // Tables of an external data source have no tabular sections to take columns from.
            return columns;
        }
        MdObject owner = scope.findObject(seg[0], seg[1]);
        if (!(owner instanceof EObject))
        {
            return columns;
        }
        int dot = dataPath.indexOf('.');
        String tsName = dot >= 0 ? dataPath.substring(dot + 1) : dataPath;
        EStructuralFeature tsFeat = ((EObject)owner).eClass().getEStructuralFeature("tabularSections"); //$NON-NLS-1$
        if (tsFeat == null || !(((EObject)owner).eGet(tsFeat) instanceof List<?>))
        {
            return columns;
        }
        for (Object ts : (List<?>)((EObject)owner).eGet(tsFeat))
        {
            if (ts instanceof MdObject && tsName.equalsIgnoreCase(((MdObject)ts).getName()))
            {
                collectAttributeNames((EObject)ts, columns);
                break;
            }
        }
        return columns;
    }

    /** Appends the names of {@code ts}'s {@code attributes} to {@code out} (reflective, best-effort). */
    private static void collectAttributeNames(EObject ts, List<String> out)
    {
        EStructuralFeature attrFeat = ts.eClass().getEStructuralFeature("attributes"); //$NON-NLS-1$
        if (attrFeat != null && ts.eGet(attrFeat) instanceof List<?>)
        {
            for (Object attr : (List<?>)ts.eGet(attrFeat))
            {
                if (attr instanceof MdObject)
                {
                    out.add(((MdObject)attr).getName());
                }
            }
        }
    }

    /**
     * The parsed creation-time properties of a form member: the title (+ language), the parent to
     * nest under, and the binding target (a Field's dataPath/attribute, a Button's command, or a
     * Group's kind).
     */
    private static final class FormMemberProps
    {
        String titleVal;
        String titleLang;
        String parentName;
        String bindTarget;
    }

    /**
     * Parses the form-member {@code properties} array into {@code out}, applying the 'ё'->'е'
     * report to the title. Side-effect-free apart from filling {@code out}: returns a JSON error
     * string when a property is malformed, unsupported, or (for {@code type}) used on a non-Group,
     * or {@code null} on success.
     */
    private String parseFormMemberProperties(List<JsonObject> properties, FormElementWriter.Kind kind,
        MdNameNormalizer.Report normReport, FormMemberProps out)
    {
        for (JsonObject prop : properties)
        {
            String pName = asString(prop.get("name")); //$NON-NLS-1$
            if (pName == null || pName.isEmpty())
            {
                return ToolResult.error(ERR_PROPERTY_NEEDS_NAME).toJson();
            }
            if ((kind == FormElementWriter.Kind.PARAMETER || kind == FormElementWriter.Kind.ATTRIBUTE)
                && ("valueType".equalsIgnoreCase(pName) || "type".equalsIgnoreCase(pName))) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return ToolResult.error(FormValueTypePolicy.creationRefusal(prop.get(KEY_VALUE),
                    kind == FormElementWriter.Kind.PARAMETER)).toJson();
            }
            // A COLUMN accepts only a title. Its owner comes from the FQN, it is not a visual item so
            // it nests under nothing, and it binds to nothing - every other property would be parsed,
            // stored and then never applied by createColumn, reporting success for a discarded
            // request. Refused HERE so there is one place to keep right (issue #295 review).
            if (kind == FormElementWriter.Kind.COLUMN && !"title".equalsIgnoreCase(pName)) //$NON-NLS-1$
            {
                return ToolResult.error(ERR_PROPERTY_PREFIX + pName + "' does not apply to an " //$NON-NLS-1$
                    + "attribute column. A column takes only 'title': its owner is the attribute " //$NON-NLS-1$
                    + "named in the FQN, and its data type is set afterwards with modify_metadata.") //$NON-NLS-1$
                    .toJson();
            }
            // A PARAMETER takes NOTHING at creation, for the same reason a column takes only a
            // title: the platform type has exactly name / valueType / keyParameter / comment, it
            // nests under nothing and binds to nothing, so every property here would be parsed,
            // stored and then never applied - a success reported for a discarded request.
            if (kind == FormElementWriter.Kind.PARAMETER)
            {
                return ToolResult.error(ERR_PROPERTY_PREFIX + pName + "' does not apply to a form " //$NON-NLS-1$
                    + "parameter at creation. Create it bare, then set 'valueType' (the same " //$NON-NLS-1$
                    + "{types:[...]} vocabulary an attribute takes), 'keyParameter' or 'comment' " //$NON-NLS-1$
                    + "with modify_metadata. A parameter has no title and no parent.").toJson(); //$NON-NLS-1$
            }
            switch (pName.toLowerCase(Locale.ROOT))
            {
                case "title": //$NON-NLS-1$
                    out.titleVal = normReport.apply("title", asString(prop.get(KEY_VALUE))); //$NON-NLS-1$
                    out.titleLang = asString(prop.get(KEY_LANGUAGE));
                    break;
                case "parent": //$NON-NLS-1$
                    out.parentName = asString(prop.get(KEY_VALUE));
                    break;
                case "type": //$NON-NLS-1$
                    if (kind != FormElementWriter.Kind.GROUP)
                    {
                        return ToolResult.error("Property 'type' is supported at creation only for " //$NON-NLS-1$
                            + "a form Group (the group kind, e.g. Popup or Pages). Set other " //$NON-NLS-1$
                            + "elements' types via modify_metadata.").toJson(); //$NON-NLS-1$
                    }
                    out.bindTarget = asString(prop.get(KEY_VALUE));
                    break;
                case "datapath": //$NON-NLS-1$
                case "attribute": //$NON-NLS-1$
                case "command": //$NON-NLS-1$
                    out.bindTarget = asString(prop.get(KEY_VALUE));
                    break;
                default:
                    return ToolResult.error(ERR_PROPERTY_PREFIX + pName + "' is not supported for a form " //$NON-NLS-1$
                        + "element. This version applies: title (with optional language), parent " //$NON-NLS-1$
                        + "(nest a visual item), dataPath/attribute (a Field's bound attribute), " //$NON-NLS-1$
                        + "command (a Button's bound command), type (a Group's kind). Set other " //$NON-NLS-1$
                        + "properties via modify_metadata.").toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    // ---- form-OBJECT creation (the BasicForm mdo + its renderable content Form) ------------------

    /**
     * Creates a managed form OBJECT addressed by a 4-part form FQN
     * ({@code Type.Object.Form.FormName}): the MD-form ({@code BasicForm}, on the owner's {@code forms}
     * collection) AND a renderable, empty content {@code Form} (serialized to {@code Form.form}), linked
     * both ways. The owner is re-fetched inside a write transaction; the form authoring is delegated to
     * {@link FormElementWriter#createForm} (which seeds the render-critical {@code autoCommandBar} and
     * the form defaults, and attaches the content form under the canonical external-property FQN). Both
     * the content form's own FQN and the owner {@code .mdo} (which registers the form) are force-exported.
     */
    private String createFormObject(String projectName, String normFqn,
        FormElementWriter.FormObjectRef ref, List<JsonObject> properties, Map<String, String> params,
        MdNameNormalizer.Report normReport)
    {
        return prepareWrite(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project(), () -> {
            if (!isValidIdentifier(ref.formName))
            {
                return () -> ToolResult.error("Invalid form name '" + ref.formName + "'. A name must start with " //$NON-NLS-1$ //$NON-NLS-2$
                    + "a letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
            }

            // A form object takes only synonym (with language); parent/title/dataPath are form-MEMBER props.
            Props props = new Props();
            String propErr = parseProperties(properties, props, normReport);
            if (propErr != null)
            {
                return () -> propErr;
            }
            int positionValue = JsonUtils.extractIntArgument(params, "insertPosition", 0);
            Integer insertPosition = params.containsKey("insertPosition") ? positionValue : null;
            boolean setAsDefault = JsonUtils.extractBooleanArgument(params, KEY_SET_AS_DEFAULT, false);
            boolean generateContent = JsonUtils.extractBooleanArgument(params, KEY_GENERATE_CONTENT, false);
            // The bound object fields to seed: null = omitted (-> the kind defaults, resolved downstream
            // where the owner TYPE token is known), an explicit (possibly empty) list = taken verbatim.
            // extractArrayArgument preserves that distinction (null for absent, empty list for []). #208.
            List<String> objectFields = JsonUtils.extractArrayArgument(params, KEY_OBJECT_FIELDS);
            boolean expectedNotExists = JsonUtils.extractBooleanArgument(params, KEY_EXPECTED_NOT_EXISTS, false);

            ProjectContext ctx = resolveProjectAndScope(projectName, normFqn);
            if (ctx.hasError())
            {
                return () -> ctx.error;
            }
            IProject project = ctx.project;
            Configuration config = ctx.config;

            final MdObject owner;
            try
            {
                owner = ref.isNested()
                    ? MetadataNodeResolver.resolveUniqueAddress(ctx.scope, ref.ownerFqn(), false)
                    : ctx.scope.findObject(ref.ownerType, ref.ownerName);
            }
            catch (IllegalArgumentException e)
            {
                return () -> ToolResult.error(e.getMessage()).toJson();
            }
            if (owner == null)
            {
                return () -> ToolResult.error("Owner object not found: " + ref.ownerFqn() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                    + (ref.isNested()
                        ? "External data source members cannot be listed by get_metadata_objects; use " //$NON-NLS-1$
                            + "get_metadata_details on the data source to see its tables and cubes." //$NON-NLS-1$
                        : "Use get_metadata_objects to list available objects.") //$NON-NLS-1$
                    + ctx.scope.addressingHint(ref.ownerFqn())).toJson();
            }
            if (ref.isNested() && FormGenerationSupport.nestedOwnerKind(owner) == null)
            {
                return () -> ToolResult.error("An external data source form is owned by a Table, a Cube or a cube " //$NON-NLS-1$
                    + "DimensionTable; '" + ref.ownerFqn() + "' is not one of them. Use " //$NON-NLS-1$ //$NON-NLS-2$
                    + "'ExternalDataSource.<Source>.Table.<T>.Form.<F>', '...Cube.<C>.Form.<F>' or " //$NON-NLS-1$
                    + "'...Cube.<C>.DimensionTable.<DT>.Form.<F>'.").toJson(); //$NON-NLS-1$
            }
            if (!(owner instanceof IBmObject))
            {
                return () -> ToolResult.error("Owner object is not a BM object").toJson(); //$NON-NLS-1$
            }

            String existsErr = checkFormObjectNotExists(owner, ref.formName, normFqn, expectedNotExists);
            if (existsErr != null)
            {
                return () -> existsErr;
            }

            // Resolve the synonym language now (needs the configuration); only when a synonym was given.
            final String synonymLanguage;
            try
            {
                synonymLanguage = ctx.scope.resolveSynonymLanguage(props.synonym,
                    props.language, "the synonym"); //$NON-NLS-1$
            }
            catch (IllegalArgumentException e)
            {
                return () -> ToolResult.error(e.getMessage()).toJson();
            }

            FormObjectServices svc = resolveFormObjectServices(project, projectName);
            if (svc.hasError())
            {
                return () -> svc.error;
            }

            final long ownerBmId = ((IBmObject)owner).bmGetId();
            final String ownerFqn = FormElementWriter.exportFqnOf(owner);
            final String formName = ref.formName;
            final String synonym = props.synonym;
            final String comment = props.comment;
            final boolean fSetAsDefault = setAsDefault;
            // The main Object attribute's value type is '<EnglishType>Object.<Name>' (e.g.
            // DocumentObject.Invoice); resolve the owner type token to its canonical English singular so the
            // token matches regardless of the FQN's (bilingual) type spelling.
            final boolean nestedOwner = ref.isNested();
            final String ownerEnglishType = nestedOwner ? FormGenerationSupport.nestedOwnerKind(owner)
                : MetadataTypeUtils.toEnglishSingular(ref.ownerType);
            final boolean fGenerateContent = generateContent;
            final String requestedFormType = JsonUtils.extractStringArgument(params, KEY_FORM_TYPE);
            // The bound object fields ride along to createForm, which resolves an omitted (null) list to the
            // per-kind defaults; ignored downstream when the seed itself does not apply. #208.
            final List<String> fObjectFields = objectFields;
            // The fallback predefined command-bar name follows the project's script variant, like
            // the designer's default-name provider (FormObjectDefaultNameProvider).
            final boolean russianAutoNames = ctx.scope.scriptVariant() == ScriptVariant.RUSSIAN;

            final boolean headless = HostKind.current() == HostKind.HEADLESS;
            final String defaultLanguageCode = headless ? ctx.scope.resolveLanguageCode(null) : null;
            final List<String> missingSnapshot = !headless || synonymLanguage == null ? null
                : ctx.scope.localesMissing(Collections.singletonList(synonymLanguage));
            final boolean unusedSnapshot = headless && ctx.scope.isDeclaredButUnused(synonymLanguage);
            return () -> {
                final String contentFormFqn;
                try
                {
                    contentFormFqn = BmTransactions.<String>write(svc.bmModel, "CreateFormObject", (tx, pm) -> //$NON-NLS-1$
                    {
                        EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
                        if (!(txOwner instanceof MdObject))
                        {
                            throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$
                        }
                        FormType formType = nestedOwner
                            ? FormGenerationSupport.resolveNestedType(requestedFormType, (MdObject)txOwner)
                            : FormGenerationSupport.resolveType(requestedFormType, ownerEnglishType);
                        if (nestedOwner)
                        {
                            FormGenerationSupport.validateNested((MdObject)txOwner, formType, fSetAsDefault,
                                fObjectFields);
                        }
                        else
                        {
                            FormGenerationSupport.validate((MdObject)txOwner, ownerEnglishType, formType,
                                fGenerateContent, fSetAsDefault, fObjectFields);
                        }
                        // The designer wizard generates every kind of a nested owner, the object form included.
                        boolean wizardContent = fGenerateContent && (nestedOwner || formType != FormType.OBJECT);
                        EReference destination = (EReference)txOwner.eClass().getEStructuralFeature("forms");
                        MetadataOrdering.validateInsertPosition(insertPosition,
                            MetadataOrdering.members(txOwner, destination).size());
                        String contentFqn = FormElementWriter.createForm(tx, (MdObject)txOwner, formName, synonymLanguage,
                            synonym, comment, fSetAsDefault, svc.mdFactory, svc.formFactory, svc.fqnGenerator,
                            svc.version, russianAutoNames,
                            fGenerateContent && !nestedOwner && formType == FormType.OBJECT,
                            ownerEnglishType, fObjectFields, formType,
                            wizardContent
                                ? (formOwner, mdForm) -> FormGenerationSupport.generate(formOwner, mdForm, formType,
                                    svc.v8Project, headless ? defaultLanguageCode : ctx.scope.resolveLanguageCode(null)) : null);
                        MetadataOrdering.positionCreated(txOwner, destination,
                            (MdObject)FormElementWriter.findOwnedForm((MdObject)txOwner, formName), insertPosition);
                        return contentFqn;
                    });
                }
                catch (Exception e)
                {
                    // A FormValidationException carries a READY actionable JSON error (e.g. an unknown
                    // objectFields name listing the available sub-attributes - issue #208 round 2); surface it
                    // verbatim, like the form-member / form-handler handlers, instead of the generic wrap.
                    String ready = FormValidationException.jsonOf(e);
                    if (ready != null)
                    {
                        return ready;
                    }
                    Activator.logError("Error creating form object", e); //$NON-NLS-1$
                    return ToolResult.error("Failed to create form: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
                }

                // Persist BOTH the content form's own Form.form (its FQN, generated inside the tx) and the owner
                // .mdo (which registers the new form in its <forms> and, when setAsDefault, the default-form ref).
                List<String> dirty = formObjectDirtyFqns(contentFormFqn, ownerFqn);
                // Nothing dirty means no submission, and a skipped submission is not a call that wrote
                // nowhere - the form was created. Stated so the scope is the project, not silence (#408).
                WriteScope.recordWrite(project);
                boolean persisted = !dirty.isEmpty() && BmTransactions.forceExportToDisk(project, dirty);

                // The form is NEW, so its synonym map carries exactly the locale just written (issue #298).
                return buildFormObjectResult(normFqn, formName, persisted, setAsDefault,
                    generateContent, props, synonymLanguage,
                    headless ? missingSnapshot : synonymLanguage == null ? null
                        : ctx.scope.localesMissing(Collections.singletonList(synonymLanguage)),
                    headless ? unusedSnapshot : ctx.scope.isDeclaredButUnused(synonymLanguage), normReport);
            };
        });
    }

    /**
     * Applies the duplicate / stale-intent precondition for a form OBJECT create (a 4-part form FQN
     * resolves on the owner's forms collection). Side-effect-free: returns a JSON error string when
     * the form already exists (a sharper message when {@code expectedNotExists}), or {@code null}
     * when it does not.
     */
    private static String checkFormObjectNotExists(MdObject owner, String formName, String normFqn,
        boolean expectedNotExists)
    {
        if (FormElementWriter.findOwnedForm(owner, formName) == null)
        {
            return null;
        }
        if (expectedNotExists)
        {
            return ToolResult.error("Precondition failed: you set expectedNotExists, but " + normFqn //$NON-NLS-1$
                + " already exists. Your snapshot is stale - re-read with get_metadata_objects, " //$NON-NLS-1$
                + "then update the existing node instead of creating a duplicate.").toJson(); //$NON-NLS-1$
        }
        return ToolResult.error("Node already exists: " + normFqn).toJson(); //$NON-NLS-1$
    }

    /**
     * The EDT services a form OBJECT create needs (the mdclass and form model-object factories, the
     * top-object FQN generator, the BM model and the platform version), or a ready-to-return JSON
     * error when any required service is unavailable.
     */
    private static final class FormObjectServices
    {
        IModelObjectFactory mdFactory;
        IModelObjectFactory formFactory;
        ITopObjectFqnGenerator fqnGenerator;
        IBmModel bmModel;
        Version version;
        IV8Project v8Project;
        /** Non-null when resolution failed: a JSON error to return verbatim. */
        String error;

        boolean hasError()
        {
            return error != null;
        }
    }

    /**
     * Resolves the services needed to create a form OBJECT for {@code project} (named
     * {@code projectName} for error messages), or returns a holder carrying a JSON error when any
     * required service is unavailable. Side-effect-free.
     */
    private static FormObjectServices resolveFormObjectServices(IProject project, String projectName)
    {
        FormObjectServices svc = new FormObjectServices();
        MetadataWriteServices shared = MetadataWriteServices.resolve(project);
        svc.formFactory = Activator.getDefault().getFormModelObjectFactory();
        svc.fqnGenerator = Activator.getDefault().getTopObjectFqnGenerator();
        if (shared.failure == MetadataWriteServices.Failure.SERVICES_UNAVAILABLE)
        {
            svc.error = ToolResult.error(ERR_SERVICES_UNAVAILABLE).toJson();
            return svc;
        }
        if (svc.fqnGenerator == null)
        {
            svc.error = ToolResult.error(ERR_NO_FQN_GENERATOR).toJson();
            return svc;
        }
        if (shared.error != null)
        {
            svc.error = ToolResult.error((shared.failure == MetadataWriteServices.Failure.PROJECT_UNAVAILABLE
                ? ERR_NO_V8_PROJECT : ERR_NO_BM_MODEL) + projectName).toJson();
            return svc;
        }
        svc.mdFactory = shared.factory;
        svc.version = shared.version;
        svc.v8Project = shared.v8Project;
        svc.bmModel = shared.model;
        return svc;
    }

    /**
     * Builds the force-export dirty list for a form OBJECT create: the content form's own Form.form
     * (its FQN, generated inside the tx) and the owner .mdo (which registers the form), each when
     * present. Side-effect-free.
     */
    private static List<String> formObjectDirtyFqns(String contentFormFqn, String ownerFqn)
    {
        java.util.List<String> dirty = new java.util.ArrayList<>();
        if (contentFormFqn != null && !contentFormFqn.isEmpty())
        {
            dirty.add(contentFormFqn);
        }
        if (ownerFqn != null && !ownerFqn.isEmpty())
        {
            dirty.add(ownerFqn);
        }
        return dirty;
    }

    /** Builds the success JSON for a created form OBJECT. Side-effect-free: pure formatting. */
    private String buildFormObjectResult(String normFqn, String formName, boolean persisted, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        boolean setAsDefault, boolean generateContent, Props props, String synonymLanguage,
        List<String> localesMissing, boolean localeUnused, MdNameNormalizer.Report normReport)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put("kind", "Form") //$NON-NLS-1$ //$NON-NLS-2$
            .put("name", formName) //$NON-NLS-1$
            .put(KEY_PERSISTED, persisted)
            .put(KEY_SET_AS_DEFAULT, setAsDefault)
            .put(KEY_GENERATE_CONTENT, generateContent);
        if (props.synonym != null && !props.synonym.isEmpty() && synonymLanguage != null)
        {
            result.put(KEY_SYNONYM, props.synonym).put(KEY_LANGUAGE, synonymLanguage);
            if (localesMissing != null)
            {
                result.put(KEY_LOCALES_MISSING, localesMissing);
            }
            if (localeUnused)
            {
                result.put(KEY_LOCALE_UNUSED, true);
            }
        }
        normReport.addTo(result);
        return result.put(McpKeys.MESSAGE, "Created form " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) //$NON-NLS-1$
            + ". Add structure with create_metadata on a form-member FQN " //$NON-NLS-1$
            + "(e.g. " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + ".Attribute.<Name>).").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Binds an event handler to a form root or to a form ITEM (the leaf is the EVENT name; the BSL
     * procedure name comes from a {@code procedure} property, defaulting to the event name). For an
     * item-level FQN ({@code ...Form.F.Field.Item.Handler.Event}) the handler attaches to the named
     * item; a COMMAND-level FQN ({@code ...Command.C.Handler.Action}) binds the command's single
     * Action (its procedure defaults to the COMMAND name). An unknown event is rejected with the
     * list of AVAILABLE events (the union of the element's base type and its extInfo sub-type)
     * localized to the configuration language.
     */
    private String createFormHandler(String projectName, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties, String callType)
    {
        String[] procNameHolder = new String[1];
        String propError = parseHandlerProperties(properties, procNameHolder);
        if (propError != null)
        {
            return propError;
        }
        String procName = procNameHolder[0];

        ProjectContext ctx = resolveProjectAndScope(projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        IProject project = ctx.project;

        final boolean extensionHandler = callType != null && !callType.trim().isEmpty();
        if (extensionHandler && !ExtensionOriginUtils.isExtensionProject(project))
        {
            return ToolResult.error("callType (extension event interception) is only valid in a " //$NON-NLS-1$
                + "configuration EXTENSION project. '" + projectName + "' is a base configuration: " //$NON-NLS-1$ //$NON-NLS-2$
                + "create a plain handler without callType, or target the extension project (and adopt " //$NON-NLS-1$
                + "the form there first via adopt_metadata_object).").toJson(); //$NON-NLS-1$
        }

        IV8ProjectManager v8ProjectManager = Activator.getDefault().getV8ProjectManager();
        IV8Project v8Project = v8ProjectManager != null ? v8ProjectManager.getProject(project) : null;
        final Version version = v8Project != null ? v8Project.getVersion() : null;
        if (version == null)
        {
            return ToolResult.error("Cannot resolve the platform version needed to validate the form " //$NON-NLS-1$
                + "event.").toJson(); //$NON-NLS-1$
        }
        final String langCode = readPreparation(ctx.project, () -> preparationScope(ctx).defaultLanguageCode());

        final String eventName = ref.name;
        final String[] createdKind = new String[1];
        final boolean commandOwner =
            FormElementWriter.kindForToken(ref.itemKindToken) == FormElementWriter.Kind.COMMAND;
        final HandlerWriteSpec spec = new HandlerWriteSpec(ref, eventName, procName, version,
            langCode, callType, commandOwner, createdKind);
        final String formNotFound = handlerFormNotFound(normFqn, extensionHandler);

        final boolean persisted;
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project, ctx.scope,
                ref.formPath, formNotFound);
            persisted = FormElementWriter.writeEditableForm(fctx, "CreateFormHandler", //$NON-NLS-1$
                (formModel, tx) -> writeHandler(formModel, spec, normFqn));
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Refusals.log("Error creating form handler", e); //$NON-NLS-1$
            return ToolResult.error("Failed to create form handler: " + unwrapCauseMessage(e)).toJson(); //$NON-NLS-1$
        }

        return buildHandlerResult(new HandlerResultInfo(ref, normFqn, eventName, procName, callType,
            extensionHandler, createdKind[0], persisted));
    }

    /**
     * Immutable inputs for writing a form event handler inside the write transaction, grouping the
     * arguments so {@link #writeHandler(EObject, HandlerWriteSpec)} stays within the parameter limit.
     */
    private static final class HandlerWriteSpec
    {
        final FormElementWriter.FormMemberRef ref;
        final String eventName;
        final String procName;
        final Version version;
        final String langCode;
        final String callType;
        final boolean commandOwner;
        final String[] createdKind;

        HandlerWriteSpec(FormElementWriter.FormMemberRef ref, String eventName, String procName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            Version version, String langCode, String callType, boolean commandOwner,
            String[] createdKind)
        {
            this.ref = ref;
            this.eventName = eventName;
            this.procName = procName;
            this.version = version;
            this.langCode = langCode;
            this.callType = callType;
            this.commandOwner = commandOwner;
            this.createdKind = createdKind;
        }
    }

    /**
     * Builds the "form not found" advisory for a handler create. For an EXTENSION event handler the
     * most likely cause is that the base form was never adopted, so the message points at
     * adopt_metadata_object. Side-effect-free.
     */
    private static String handlerFormNotFound(String normFqn, boolean extensionHandler)
    {
        String formNotFound = "Form not found for '" + normFqn + "'. Address a form as " //$NON-NLS-1$ //$NON-NLS-2$
            + "'Type.Object.Form.FormName' or 'CommonForm.FormName'."; //$NON-NLS-1$
        if (extensionHandler)
        {
            formNotFound += " If this is a base form, adopt it into the extension first via " //$NON-NLS-1$
                + "adopt_metadata_object."; //$NON-NLS-1$
        }
        return formNotFound;
    }

    /**
     * Resolves the handler's container (form root, the named item, or the form command) on the
     * re-fetched content form and writes the handler. Form-level handlers attach to the form root;
     * item-level handlers ({@code ...Form.F.Field.Item.Handler.Event}) to the named item; a COMMAND
     * ref ({@code ...Form.F.Command.C.Handler.Action}) to the form command. Performs the BM mutation
     * inside the write transaction.
     *
     * <p>The OWNER's kind is part of that resolution (issue #343), so an address naming the wrong kind
     * ({@code ...Button.Price.Handler.OnChange} for a FIELD) no longer binds the handler to the
     * element that merely bears the name; the error then names the kind it actually has.</p>
     *
     * <p>{@code normFqn} also reaches the writer: a refused duplicate (an action or event that is
     * already bound) names the procedure it is bound to and the route that changes it on this very
     * address (issue #628).</p>
     *
     * @throws IllegalStateException if the container is missing or the writer rejects the event
     */
    private static void writeHandler(EObject formModel, HandlerWriteSpec spec, String normFqn)
    {
        EObject container = FormElementWriter.resolveHandlerContainer(formModel, spec.ref);
        if (container == null)
        {
            String advice =
                FormElementWriter.handlerOwnerKindMismatchAdvice(formModel, spec.ref, normFqn,
                    spec.version);
            // With advice the subject is the KIND, so the message names it: nothing of that kind
            // bears the name, even though something else does. Without it, the plain miss stands.
            String kindTail = " (kind '" + spec.ref.itemKindToken + "')"; //$NON-NLS-1$ //$NON-NLS-2$
            // Both raises are refusals built from OUR validation, so they are marked.
            throw Refusals.state(spec.commandOwner
                ? "Form command not found: " + spec.ref.itemName //$NON-NLS-1$
                    + (advice.isEmpty() ? ". Create the command first, then add the handler." //$NON-NLS-1$
                        : kindTail + advice)
                : "Form item not found: " + spec.ref.itemName //$NON-NLS-1$
                    + (advice.isEmpty() ? ". Create the item first, then add the handler." //$NON-NLS-1$
                        : kindTail + advice));
        }
        // The address the caller sent rides along: a refused DUPLICATE names it as the route that
        // changes the existing binding (issue #628).
        String err = FormElementWriter.createHandler(container, spec.eventName, spec.procName,
            spec.version, spec.langCode, spec.callType, spec.createdKind, normFqn);
        if (err != null)
        {
            // A refusal: createHandler RAISES a model/platform failure (modelLacks) and only
            // RETURNS a caller refusal, so a returned string is always the caller being told no.
            throw Refusals.state(err);
        }
    }

    /**
     * Parses the handler {@code properties} array, resolving the optional BSL procedure name from a
     * {@code procedure} / {@code handler} property into {@code procNameHolder[0]}. Side-effect-free:
     * returns a JSON error string when a property is malformed or unsupported, or {@code null} on
     * success (the same error JSON the caller would otherwise have returned inline).
     */
    private String parseHandlerProperties(List<JsonObject> properties, String[] procNameHolder)
    {
        for (JsonObject prop : properties)
        {
            String pName = asString(prop.get("name")); //$NON-NLS-1$
            if (pName == null || pName.isEmpty())
            {
                return ToolResult.error(ERR_PROPERTY_NEEDS_NAME).toJson();
            }
            switch (pName.toLowerCase(Locale.ROOT))
            {
                case "procedure": //$NON-NLS-1$
                case "handler": //$NON-NLS-1$
                    procNameHolder[0] = asString(prop.get(KEY_VALUE));
                    break;
                default:
                    return ToolResult.error(ERR_PROPERTY_PREFIX + pName + "' is not supported for a form " //$NON-NLS-1$
                        + "handler. Use 'procedure' (the BSL handler procedure name; defaults to the " //$NON-NLS-1$
                        + "event name).").toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Immutable description of a created form event handler, grouping the result inputs so
     * {@link #buildHandlerResult(HandlerResultInfo)} takes one holder instead of a long argument
     * list.
     */
    private static final class HandlerResultInfo
    {
        final FormElementWriter.FormMemberRef ref;
        final String normFqn;
        final String eventName;
        final String fProc;
        final String callType;
        final boolean extensionHandler;
        /** The kind reported by the writer ({@code null} =&gt; {@code "EventHandler"}). */
        final String createdKind;
        final boolean persisted;

        HandlerResultInfo(FormElementWriter.FormMemberRef ref, String normFqn, String eventName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String fProc, String callType, boolean extensionHandler, String createdKind,
            boolean persisted)
        {
            this.ref = ref;
            this.normFqn = normFqn;
            this.eventName = eventName;
            this.fProc = fProc;
            this.callType = callType;
            this.extensionHandler = extensionHandler;
            this.createdKind = createdKind;
            this.persisted = persisted;
        }
    }

    /**
     * Builds the success JSON for a created form event handler (location string, message and result
     * fields). Side-effect-free: pure formatting of the already-applied change.
     */
    private String buildHandlerResult(HandlerResultInfo info)
    {
        String location = info.ref.isItemLevel()
            ? MetadataTypeUtils.toCanonicalEnglishFqn(info.ref.formPath) + "." + info.ref.itemName
            : MetadataTypeUtils.toCanonicalEnglishFqn(info.ref.formPath); //$NON-NLS-1$
        String effectiveProc =
            (info.fProc == null || info.fProc.isEmpty()) ? info.eventName : info.fProc;
        String message;
        if (info.extensionHandler)
        {
            message = "Created extension (" + info.callType + ") handler for event '" + info.eventName //$NON-NLS-1$ //$NON-NLS-2$
                + "' on " + location + ". Add the BSL procedure '" + effectiveProc //$NON-NLS-1$ //$NON-NLS-2$
                + "' to the extension form module via write_module_source."; //$NON-NLS-1$
        }
        else
        {
            message = "Created handler for event '" + info.eventName + "' on " + location; //$NON-NLS-1$ //$NON-NLS-2$
        }
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(info.normFqn)) //$NON-NLS-1$
            .put("kind", info.createdKind != null ? info.createdKind : "EventHandler") //$NON-NLS-1$ //$NON-NLS-2$
            .put("name", info.eventName) //$NON-NLS-1$
            .put(KEY_PERSISTED, info.persisted)
            .put(McpKeys.MESSAGE, message);
        if (info.extensionHandler)
        {
            result.put(KEY_CALL_TYPE, info.callType);
        }
        return result.toJson();
    }

    /**
     * A child whose valid default content must be wired by the model-object factory rather than by a
     * bare {@code EcoreUtil.create}: a Recalculation needs its produced types, a Form its form type, a
     * Template its template type, and every member with a value type ({@link #carriesMandatoryType})
     * its type. These are CONTAINED objects - the platform serializes them inline in the owner's
     * {@code .mdo}, like other members (empirically: a Recalculation lands as
     * {@code <recalculations><producedTypes/><name/></...>} inside the register file) - but creating
     * them with {@code EcoreUtil.create} would leave them ill-formed: a register dimension without a
     * type breaks EDT's derived data for the whole register (issue #700). Plain members (EnumValue,
     * Command, TabularSection, ...) are everything else. The classification keys off the platform
     * base types and the metamodel, so it is robust to the concrete owner-specific element subtypes.
     */
    private static boolean isFactoryInitializedChild(EClass elementType)
    {
        return MdClassPackage.Literals.BASIC_FORM.isSuperTypeOf(elementType)
            || MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(elementType)
            || MdClassPackage.Literals.RECALCULATION.isSuperTypeOf(elementType)
            || carriesMandatoryType(elementType);
    }

    /** The name of a member's value-type feature in the metamodel ({@code contains TypeDescription[1] type}). */
    private static final String TYPE_FEATURE = "type"; //$NON-NLS-1$

    /**
     * The member's MANDATORY value-type feature: a required, contained {@code TypeDescription} named
     * {@code type}, or {@code null} when the class has none. Read from the metamodel rather than
     * listed: every {@code BasicFeature} has it (attributes, dimensions, resources, tabular-section
     * and addressing attributes, accounting flags), and so does {@code SequenceDimension}, which is
     * NOT a {@code BasicFeature} ({@code MdClass.xcore}). A command's parameter type is a different,
     * optional feature, so a command does not qualify.
     *
     * @param eClass the member's class
     * @return the type feature, or {@code null}
     */
    static EReference mandatoryTypeFeature(EClass eClass)
    {
        EStructuralFeature feature = eClass.getEStructuralFeature(TYPE_FEATURE);
        if (feature instanceof EReference reference && reference.isContainment() && reference.isRequired()
            && McorePackage.Literals.TYPE_DESCRIPTION.isSuperTypeOf(reference.getEReferenceType()))
        {
            return reference;
        }
        return null;
    }

    /**
     * Whether a member of {@code elementType} must carry a value type ({@link #mandatoryTypeFeature}).
     *
     * @param elementType the member's class
     * @return {@code true} for a member with a mandatory value type
     */
    static boolean carriesMandatoryType(EClass elementType)
    {
        return mandatoryTypeFeature(elementType) != null;
    }

    /**
     * The platform type provider {@link #ensureMandatoryType} defaults a member's type with: the
     * registry's {@code TypeItem} provider for the project's version - the one the owner initializers
     * and {@link MetadataTypeBuilder#build} use - or {@code null} for a member without a value type
     * (it needs none) or an unknown version.
     *
     * @param elementType the member's class
     * @param version the project's platform version (may be {@code null})
     * @return the type provider, or {@code null}
     */
    static IEObjectProvider typeProviderFor(EClass elementType, Version version)
    {
        return carriesMandatoryType(elementType) && version != null
            ? IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version) : null;
    }

    /**
     * Gives an object (a member, or a top object such as a SessionParameter) that must carry a value
     * type, but has none, the designer's default for its kind ({@link #defaultTypeSpec}). This is the
     * fallback for a factory that declined (an
     * initializer's {@code IllegalArgumentException} reaches us as {@code null}) or returned its bare
     * fallback object; a type the owner's initializer did set is kept. Runs inside the write
     * transaction, before the object is attached.
     *
     * @param member the new object
     * @param typeProvider the platform type provider for the project's version (may be {@code null})
     * @throws IllegalStateException when the default type cannot be built - the create is then rolled
     *     back rather than writing an object without its mandatory type
     */
    static void ensureMandatoryType(MdObject member, IEObjectProvider typeProvider)
    {
        EReference typeFeature = mandatoryTypeFeature(member.eClass());
        if (typeFeature == null || member.eGet(typeFeature) != null)
        {
            return;
        }
        // CubeInitializer starts a dimension with an empty type description.
        if (MdClassPackage.Literals.DIMENSION.isSuperTypeOf(member.eClass()))
        {
            member.eSet(typeFeature, McoreFactory.eINSTANCE.createTypeDescription());
            return;
        }
        MetadataTypeBuilder.Result built = MetadataTypeBuilder.buildWithProvider(
            defaultTypeSpec(member.eClass()), typeProvider, null, null, false,
            MetadataTypeBuilder.TypeTarget.METADATA);
        if (built.error != null)
        {
            throw built.asException("Cannot set the default type of the new " + member.eClass().getName() //$NON-NLS-1$
                + " '" + member.getName() + "': " + built.error); //$NON-NLS-1$ //$NON-NLS-2$
        }
        member.eSet(typeFeature, built.typeDescription);
    }

    /** The default length of a string member and the default precision of a numeric resource. */
    private static final int DEFAULT_TYPE_SIZE = 10;

    /**
     * The designer's default value type for a new object of {@code memberClass}, as the
     * {@code create_metadata} type spec ({@code {types:[{kind, ...}]}}). It mirrors EDT's type
     * initializers ({@code com._1c.g5.v8.dt.md.model.*Initializer}): {@code Number(10,0)} for an
     * accumulation, accounting or calculation register resource; {@code Boolean} for a chart of
     * accounts' accounting flag and ext-dimension accounting flag; {@code String(10)} for every other
     * member - attributes, dimensions, an information register's resource, tabular-section and
     * addressing attributes, a sequence's dimension, and a SessionParameter (EDT's New Session
     * Parameter wizard: String, length 10, variable).
     *
     * @param memberClass the member's class
     * @return the type spec
     */
    static JsonObject defaultTypeSpec(EClass memberClass)
    {
        JsonObject item = new JsonObject();
        if (MdClassPackage.Literals.ACCUMULATION_REGISTER_RESOURCE.isSuperTypeOf(memberClass)
            || MdClassPackage.Literals.ACCOUNTING_REGISTER_RESOURCE.isSuperTypeOf(memberClass)
            || MdClassPackage.Literals.CALCULATION_REGISTER_RESOURCE.isSuperTypeOf(memberClass))
        {
            item.addProperty("kind", "Number"); //$NON-NLS-1$ //$NON-NLS-2$
            item.addProperty("precision", DEFAULT_TYPE_SIZE); //$NON-NLS-1$
            item.addProperty("scale", 0); //$NON-NLS-1$
        }
        else if (MdClassPackage.Literals.ACCOUNTING_FLAG.isSuperTypeOf(memberClass)
            || MdClassPackage.Literals.EXT_DIMENSION_ACCOUNTING_FLAG.isSuperTypeOf(memberClass))
        {
            item.addProperty("kind", "Boolean"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            item.addProperty("kind", "String"); //$NON-NLS-1$ //$NON-NLS-2$
            item.addProperty("length", DEFAULT_TYPE_SIZE); //$NON-NLS-1$
        }
        JsonArray types = new JsonArray();
        types.add(item);
        JsonObject spec = new JsonObject();
        spec.add("types", types); //$NON-NLS-1$
        return spec;
    }

    // ---- helpers --------------------------------------------------------------------------------

    /**
     * The EDT services a BM-backed create needs (the model-object factory, the BM model, the platform
     * version), or a ready-to-return JSON error when any is unavailable. Resolved once by
     * {@link #resolveBmContext} so the creation methods stay free of the repeated service-lookup
     * guards.
     */
    private static final class BmContext
    {
        IModelObjectFactory factory;
        IBmModel bmModel;
        Version version;
        /** The project handed to the factory's type initializers (issue #644). */
        IV8Project v8Project;
        /** Non-null when resolution failed: a JSON error to return verbatim. */
        String error;

        boolean hasError()
        {
            return error != null;
        }
    }

    /**
     * Resolves the model-object factory, BM model and platform version for {@code project} (named
     * {@code projectName} for error messages), or returns a holder carrying a JSON error when any
     * service is unavailable. Side-effect-free.
     */
    private static BmContext resolveBmContext(IProject project, String projectName)
    {
        BmContext ctx = new BmContext();
        MetadataWriteServices shared = MetadataWriteServices.resolve(project);
        if (shared.error != null)
        {
            ctx.error = ToolResult.error(switch (shared.failure)
            {
                case SERVICES_UNAVAILABLE -> ERR_SERVICES_UNAVAILABLE;
                case PROJECT_UNAVAILABLE -> ERR_NO_V8_PROJECT + projectName;
                case MODEL_UNAVAILABLE -> ERR_NO_BM_MODEL + projectName;
            }).toJson();
            return ctx;
        }
        ctx.factory = shared.factory;
        ctx.version = shared.version;
        ctx.v8Project = shared.v8Project;
        ctx.bmModel = shared.model;
        return ctx;
    }

    /** The supported, parsed properties. */
    static final class Props
    {
        String synonym;
        String language;
        String comment;
        TemplateType templateType;
        Integer insertPosition;
        /** A new Report / ExternalReport template becomes the report's main data composition schema. */
        boolean setAsDefault;
        /** The create targets a template, so a refused 'type' points at 'templateType'. */
        boolean templateTarget;
        /**
         * The properties of a SUBSYSTEM create beyond synonym / comment, set by modify_metadata's own rules
         * at creation (issue #930); empty for every other kind, which refuses them by name.
         */
        final List<JsonObject> writerProperties = new ArrayList<>();
        /** {@link #writerProperties} as modify_metadata prepared them, applied in the creating transaction. */
        final List<MetadataPropertyApplier.PreparedChange> writerChanges = new ArrayList<>();
    }

    /**
     * The properties a create decides itself, so the {@code properties} of a create never set them: the Name
     * is the address's last segment, the parent is the address's chain, and identity and belonging are the
     * new object's own (issue #930).
     */
    private static final List<EStructuralFeature> CREATE_DECIDES = List.of(MdClassPackage.Literals.MD_OBJECT__NAME,
        MdClassPackage.Literals.MD_OBJECT__UUID, MdClassPackage.Literals.MD_OBJECT__OBJECT_BELONGING,
        MdClassPackage.Literals.MD_OBJECT__EXTENDED_CONFIGURATION_OBJECT, MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS,
        MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM);

    /**
     * The refusal of a {@code properties} argument that is present but not an array of {name, value} objects
     * ({@link JsonUtils#objectArrayShapeError}), or {@code null}: such an argument was read as "no properties",
     * and the object was created without them (issue #930). Package-visible for tests.
     *
     * @param params the raw arguments
     * @return the refusal JSON, or {@code null}
     */
    static String propertiesShapeRefusal(Map<String, String> params)
    {
        String shape = JsonUtils.objectArrayShapeError(params, "properties"); //$NON-NLS-1$
        return shape == null ? null : ToolResult.error(shape + " Nothing was created.").toJson(); //$NON-NLS-1$
    }

    /**
     * Prepares the properties a SUBSYSTEM takes at creation beyond synonym / comment
     * ({@link Props#writerProperties}) by modify_metadata's own rules ({@link ModifyMetadataTool#prepareForCreate}),
     * into {@link Props#writerChanges}, which the creating transaction applies after the factory defaults - so
     * a new subsystem gets, for instance, {@code includeInCommandInterface=false} in the same write that
     * creates it (issue #930). What the create decides itself ({@link #CREATE_DECIDES}) is refused. Runs in
     * the create preparation, before anything is written. Package-visible for tests.
     *
     * @param project the project (may be {@code null} in tests)
     * @param scope its resolution root
     * @param config its configuration
     * @param version its platform version, or {@code null}
     * @param eClass the kind being created
     * @param props the parsed properties; {@link Props#writerChanges} is refilled
     * @param normReport the yo-normalization report of the call
     * @param isExtensionProject whether the project is an extension
     * @return the refusal JSON, or {@code null} when every property validated
     */
    static String prepareWriterChanges(IProject project, MetadataScope scope, Configuration config, Version version, // NOSONAR the modify preparation's context, passed through as is
        EClass eClass, Props props, MdNameNormalizer.Report normReport, boolean isExtensionProject)
    {
        props.writerChanges.clear();
        if (props.writerProperties.isEmpty())
        {
            return null;
        }
        for (JsonObject prop : props.writerProperties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            for (EStructuralFeature decided : CREATE_DECIDES)
            {
                if (decided.getEContainingClass().isSuperTypeOf(eClass) && decided.getName().equalsIgnoreCase(name))
                {
                    return ToolResult.error("Property '" + name + "' cannot be set at creation: create_metadata " //$NON-NLS-1$ //$NON-NLS-2$
                        + "decides it - the Name is the FQN's last segment, a nested subsystem's parent is " //$NON-NLS-1$
                        + "its chain, and the identity and belonging are the new object's own. Remove it. " //$NON-NLS-1$
                        + "Nothing was created.").toJson(); //$NON-NLS-1$
                }
            }
        }
        MdObject prototype = (MdObject)MdClassFactory.eINSTANCE.create(eClass);
        String error = MetadataPropertyApplier.prepareForCreate(project, scope, config, version, prototype,
            props.writerProperties, props.writerChanges, normReport, isExtensionProject);
        if (error != null)
        {
            props.writerChanges.clear();
        }
        return error;
    }

    /**
     * Validates {@code setAsDefault} on a template create (issue #919) before any BM work and implies its
     * type: the new template becomes the main data composition schema of its Report / ExternalReport, as
     * EDT's report DCS wizard does, so it must be a DataCompositionSchema template ({@code templateType}
     * defaults to it). An adopted report keeps its main DCS out of the extension's {@code .mdo} unless the
     * extension marks the property, and that refusal is EDT's own rule ({@link AdoptedPropertyRouter}).
     * Non-template creates ignore {@code setAsDefault}. Runs in the create preparation read.
     *
     * @return the refusal JSON, or {@code null} when the create may proceed
     */
    static String prepareMainSchema(EObject owner, EClass createClass, String normFqn, Props props,
        IProject project, Version version)
    {
        if (!props.setAsDefault || createClass == null
            || !MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(createClass))
        {
            return null;
        }
        if (!DcsMainSchemaOwner.supports(owner))
        {
            return ToolResult.error("setAsDefault on a template makes it the main data composition schema of " //$NON-NLS-1$
                + "its report, so it applies only to 'Report.<Name>.Template.<Template>' or " //$NON-NLS-1$
                + "'ExternalReport.<Name>.Template.<Template>'; '" + normFqn + "' is not one. Omit setAsDefault. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Nothing was created.").toJson(); //$NON-NLS-1$
        }
        if (props.templateType == null)
        {
            props.templateType = TemplateType.DATA_COMPOSITION_SCHEMA;
        }
        else if (props.templateType != TemplateType.DATA_COMPOSITION_SCHEMA)
        {
            return ToolResult.error("setAsDefault makes '" + normFqn + "' the report's main data composition " //$NON-NLS-1$ //$NON-NLS-2$
                + "schema, which must be a DataCompositionSchema template, not " + props.templateType.getLiteral() //$NON-NLS-1$
                + ". Pass templateType DataCompositionSchema (or omit it), or omit setAsDefault. Nothing was " //$NON-NLS-1$
                + "created.").toJson(); //$NON-NLS-1$
        }
        String ownerFqn = normFqn.substring(0, normFqn.lastIndexOf('.', normFqn.lastIndexOf('.') - 1));
        return AdoptedPropertyRouter.refusalIfDropped((MdObject)owner, DcsMainSchemaOwner.feature(owner),
            MetadataTypeUtils.toCanonicalEnglishFqn(ownerFqn), project, version);
    }

    /**
     * Whether a create of {@code fqn} takes modify_metadata's properties: a subsystem, a ScheduledJob, or an
     * HTTPService URLTemplate or its Method.
     */
    static boolean takesWriterProperties(String fqn)
    {
        return writerClass(fqn) != null;
    }

    /**
     * The kind whose modify_metadata rules a create of {@code fqn} takes its properties by, in either language:
     * a subsystem (top-level or nested), a top-level ScheduledJob, an HTTPService URLTemplate
     * ({@code HTTPService.S.URLTemplate.T}) or its Method ({@code HTTPService.S.URLTemplate.T.Method.M});
     * {@code null} for any other address.
     */
    static EClass writerClass(String fqn)
    {
        if (SubsystemUtils.parseSubsystemPath(fqn) != null)
        {
            return MdClassPackage.Literals.SUBSYSTEM;
        }
        if (isScheduledJobFqn(fqn))
        {
            return MdClassPackage.Literals.SCHEDULED_JOB;
        }
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        if (canonical == null)
        {
            return null;
        }
        String[] parts = canonical.split("\\."); //$NON-NLS-1$
        if (parts.length < 4 || !"HTTPService".equals(parts[0]) || !"URLTemplate".equals(parts[2])) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        if (parts.length == 4)
        {
            return MdClassPackage.Literals.URL_TEMPLATE;
        }
        return parts.length == 6 && "Method".equals(parts[4]) ? MdClassPackage.Literals.METHOD : null; //$NON-NLS-1$
    }

    /** Whether {@code fqn} addresses a top-level ScheduledJob, in either language. */
    static boolean isScheduledJobFqn(String fqn)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        if (canonical == null)
        {
            return false;
        }
        String[] parts = canonical.split("\\."); //$NON-NLS-1$
        return parts.length == 2 && "ScheduledJob".equals(parts[0]); //$NON-NLS-1$
    }

    /** The project's platform version best-effort, or {@code null} when EDT cannot tell yet. */
    private static Version projectVersion(IProject project)
    {
        return com.ditrix.edt.mcp.server.utils.ProjectContext.platformVersion(project);
    }

    /**
     * Parses the {@code properties} array into the supported {@link Props}, refusing any other name -
     * the parse of every kind but a subsystem.
     */
    private String parseProperties(List<JsonObject> properties, Props out, MdNameNormalizer.Report normReport)
    {
        return parseProperties(properties, out, normReport, false);
    }

    /**
     * Parses the {@code properties} array into the supported {@link Props}. Returns a JSON error
     * string when a property is malformed or unsupported, or {@code null} on success. With
     * {@code writerAccepted} - a subsystem create - a property create_metadata does not apply itself is
     * kept for modify_metadata's rules ({@link Props#writerProperties}, {@link #prepareWriterChanges});
     * otherwise it is refused by name (issue #930).
     */
    String parseProperties(List<JsonObject> properties, Props out,
        MdNameNormalizer.Report normReport, boolean writerAccepted)
    {
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                return ToolResult.error(ERR_PROPERTY_NEEDS_NAME).toJson();
            }
            String value = asString(prop.get(KEY_VALUE));
            String lower = name.toLowerCase(Locale.ROOT);
            if ((KEY_SYNONYM.equals(lower) || "comment".equals(lower)) && value == null) //$NON-NLS-1$
            {
                // An absent, null, object or array value reads as no text at all, and the object was created
                // without the synonym / comment the call asked for - refused instead (#930 review).
                return ToolResult.error(ERR_PROPERTY_PREFIX + name + "' needs a text value, e.g. {name: '" + name //$NON-NLS-1$
                    + "', value: 'Goods'}; an absent, null, object or array value has no text to write. " //$NON-NLS-1$
                    + "Nothing was created.").toJson(); //$NON-NLS-1$
            }
            switch (lower)
            {
                case KEY_SYNONYM:
                    out.synonym = normReport.apply(KEY_SYNONYM, value);
                    out.language = asString(prop.get(KEY_LANGUAGE));
                    break;
                case "comment": //$NON-NLS-1$
                    out.comment = normReport.apply("comment", value); //$NON-NLS-1$
                    break;
                case "templatetype": //$NON-NLS-1$
                    out.templateType = TemplateContentSupport.resolveType(value);
                    String typeError = TemplateContentSupport.unsupportedTypeError(out.templateType, value);
                    if (typeError != null)
                    {
                        return typeError;
                    }
                    break;
                default:
                    if (writerAccepted)
                    {
                        out.writerProperties.add(prop);
                        break;
                    }
                    return ToolResult.error(ERR_PROPERTY_PREFIX + name + "' is not supported yet in " //$NON-NLS-1$
                        + "create_metadata. This version applies synonym, comment, and templateType on templates. Set other " //$NON-NLS-1$
                        + "properties (including type) via modify_metadata." //$NON-NLS-1$
                        + (out.templateTarget ? templateTypeHint(name) : "")).toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * For a refused 'type': a TEMPLATE's content type is not set afterwards but at creation, through
     * 'templateType' (issue #919: following "set type via modify_metadata" cost a second call).
     */
    static boolean isTemplateFqn(String fqn)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(fqn);
        if (canonical == null)
        {
            return false;
        }
        String[] parts = canonical.split("\\."); //$NON-NLS-1$
        return parts.length >= 2 && ("CommonTemplate".equals(parts[0]) //$NON-NLS-1$
            || "Template".equals(parts[parts.length - 2])); //$NON-NLS-1$
    }

    static String templateTypeHint(String refusedName)
    {
        return "type".equalsIgnoreCase(refusedName) //$NON-NLS-1$
            ? " A template's content type is not 'type': create it with properties:[{name:'templateType', " //$NON-NLS-1$
                + "value:'DataCompositionSchema'}] (or TextDocument / SpreadsheetDocument), and add setAsDefault=true " //$NON-NLS-1$
                + "to make a report template the report's main data composition schema." //$NON-NLS-1$
            : ""; //$NON-NLS-1$
    }

    private static String asString(JsonElement el)
    {
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    /** Applies the synonym (keyed by language CODE) and comment to a freshly created node. */
    private static void applyScalarProps(MdObject obj, Props props, String synonymLanguage)
    {
        if (props.templateType != null)
        {
            if (!(obj instanceof BasicTemplate))
            {
                throw new IllegalArgumentException("templateType applies only to a CommonTemplate or " //$NON-NLS-1$
                    + "an owned Template; use create_metadata with a template FQN."); //$NON-NLS-1$
            }
            ((BasicTemplate)obj).setTemplateType(props.templateType);
        }
        if (props.synonym != null && !props.synonym.isEmpty() && synonymLanguage != null)
        {
            obj.getSynonym().put(synonymLanguage, props.synonym);
        }
        if (props.comment != null && !props.comment.isEmpty())
        {
            obj.setComment(props.comment);
        }
    }

    private static EObject childByName(EObject owner, EStructuralFeature feature, String name)
    {
        Object value = owner.eGet(feature);
        if (value instanceof EList<?>)
        {
            for (Object element : (EList<?>)value)
            {
                if (element instanceof MdObject child && name.equalsIgnoreCase(child.getName()))
                {
                    return child;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void addToFeature(EObject owner, EStructuralFeature feature, EObject child)
    {
        Object value = owner.eGet(feature);
        if (!(value instanceof EList))
        {
            throw new IllegalStateException("Containment feature '" + feature.getName() + "' is not a list"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ((EList<EObject>)value).add(child);
    }

    @SuppressWarnings("unchecked")
    private static void addToCollection(Configuration cfg, String refName, MdObject newObject)
    {
        Object collection = cfg.eGet(cfg.eClass().getEStructuralFeature(refName));
        if (!(collection instanceof EList))
        {
            throw new IllegalStateException("Configuration feature '" + refName + "' is not a list"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ((EList<MdObject>)collection).add(newObject);
    }

    /**
     * Immutable description of a successfully created mdclass node, grouping the success-result
     * inputs so {@link #success(SuccessInfo)} takes one holder instead of a long argument list.
     */
    private static final class SuccessInfo
    {
        final String fqn;
        final EClass kind;
        final String name;
        final boolean persisted;
        final Props props;
        final String synonymLanguage;
        /** Declared locales with no synonym yet; {@code null} when no synonym was written. */
        final List<String> localesMissing;
        /** Whether the synonym went to a declared language the configuration itself does not use. */
        final boolean localeUnused;
        /** Type-specific options to echo back; {@code null} for a member create. */
        final TypeSpecific typeSpecific;
        final MdNameNormalizer.Report normReport;

        SuccessInfo(String fqn, EClass kind, String name, boolean persisted, Props props, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String synonymLanguage, List<String> localesMissing, boolean localeUnused,
            TypeSpecific typeSpecific, MdNameNormalizer.Report normReport)
        {
            this.localesMissing = localesMissing;
            this.localeUnused = localeUnused;
            this.fqn = fqn;
            this.kind = kind;
            this.name = name;
            this.persisted = persisted;
            this.props = props;
            this.synonymLanguage = synonymLanguage;
            this.typeSpecific = typeSpecific;
            this.normReport = normReport;
        }
    }

    private String success(SuccessInfo info)
    {
        return success(info, null);
    }

    private String success(SuccessInfo info, String templateFilePath)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(info.fqn)) //$NON-NLS-1$
            .put("kind", info.kind != null ? info.kind.getName() : null) //$NON-NLS-1$
            .put("name", info.name) //$NON-NLS-1$
            .put(KEY_PERSISTED, info.persisted);
        if (info.props.synonym != null && !info.props.synonym.isEmpty() && info.synonymLanguage != null)
        {
            result.put(KEY_SYNONYM, info.props.synonym).put(KEY_LANGUAGE, info.synonymLanguage);
            if (info.localesMissing != null)
            {
                result.put(KEY_LOCALES_MISSING, info.localesMissing);
            }
            if (info.localeUnused)
            {
                result.put(KEY_LOCALE_UNUSED, true);
            }
        }
        if (info.typeSpecific != null)
        {
            if (info.typeSpecific.commonModuleFlags != null)
            {
                result.put(KEY_COMMON_MODULE_KIND, info.typeSpecific.commonModuleFlags.kind.token());
            }
            if (info.typeSpecific.xdtoNamespace != null)
            {
                result.put(KEY_TARGET_NAMESPACE, info.typeSpecific.xdtoNamespace);
            }
        }
        info.normReport.addTo(result);
        String created = MetadataTypeUtils.toCanonicalEnglishFqn(info.fqn);
        String message = "Created " + created + templateNote(info.kind, info.props, created) //$NON-NLS-1$
            + writerNote(info.props);
        if (templateFilePath != null)
        {
            result.put("templateFilePath", templateFilePath); //$NON-NLS-1$
            message += info.persisted
                ? ". Create missing parent folders, copy the file to templateFilePath without overwriting, then refresh the project in EDT." //$NON-NLS-1$
                : ". Disk export is unconfirmed. Wait for successful export before copying to templateFilePath, then refresh EDT."; //$NON-NLS-1$
        }
        if (info.props.setAsDefault && info.kind != null && MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(info.kind))
        {
            result.put(KEY_SET_AS_DEFAULT, true);
        }
        return result
            .put(McpKeys.MESSAGE, message)
            .toJson();
    }

    /** Names the properties a subsystem create set by modify_metadata's rules (issue #930); empty when none. */
    static String writerNote(Props props)
    {
        List<String> names = new ArrayList<>();
        for (MetadataPropertyApplier.PreparedChange change : props.writerChanges)
        {
            String name = change.feature().getName();
            if (!names.contains(name))
            {
                names.add(name);
            }
        }
        return names.isEmpty() ? "" : "; set " + String.join(", ", names); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Names the content type a new template got - the type is not echoed elsewhere, and an omitted
     * templateType silently means SpreadsheetDocument - and the main-schema assignment (issue #919).
     */
    static String templateNote(EClass kind, Props props, String createdFqn)
    {
        if (kind == null || !MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(kind))
        {
            return ""; //$NON-NLS-1$
        }
        TemplateType type = props.templateType == null ? TemplateType.SPREADSHEET_DOCUMENT : props.templateType;
        String note = " (templateType " + type.getLiteral() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        if (props.setAsDefault)
        {
            String owner = createdFqn.substring(0, createdFqn.lastIndexOf('.', createdFqn.lastIndexOf('.') - 1));
            note += ", set as the main data composition schema of " + owner; //$NON-NLS-1$
        }
        return note;
    }

    /**
     * Normalizes 'ё'->'е' / 'Ё'->'Е' in the LEAF segment of a (normalized) FQN - the trailing
     * segment that becomes the new node's programmatic Name - leaving every preceding segment (the
     * type / kind tokens and the owner Names) untouched. Records the change as the "name" field on the
     * report. For a single-token FQN (malformed, handled downstream) the whole token is the leaf.
     */
    private static String normalizeLeafName(String normFqn, MdNameNormalizer.Report normReport)
    {
        if (normFqn == null || normFqn.isEmpty())
        {
            return normFqn;
        }
        int dot = normFqn.lastIndexOf('.');
        String leaf = dot >= 0 ? normFqn.substring(dot + 1) : normFqn;
        String normalizedLeaf = normReport.apply("name", leaf); //$NON-NLS-1$
        if (leaf.equals(normalizedLeaf))
        {
            return normFqn;
        }
        return dot >= 0 ? normFqn.substring(0, dot + 1) + normalizedLeaf : normalizedLeaf;
    }

    /**
     * Checks that a name is a valid 1C identifier: starts with a letter or underscore, then letters,
     * digits and underscores only. Cyrillic letters are valid.
     */
    private static boolean isValidIdentifier(String name)
    {
        if (name == null || name.isEmpty())
        {
            return false;
        }
        if (!Character.isLetter(name.charAt(0)) && name.charAt(0) != '_')
        {
            return false;
        }
        for (int i = 1; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_')
            {
                return false;
            }
        }
        return true;
    }

    // ---- type-specific, create-time-only options (CommonModule flags / XDTO namespace) ----------

    /**
     * Resolved, create-time-only options that depend on the concrete TOP-object type: a
     * validator-approved CommonModule flag combination and/or an XDTOPackage namespace. Both are
     * applied on top of the EDT factory's default content and are NOT addressable post-hoc through
     * modify_metadata (a CommonModule's flag set cannot be re-derived from a single property; an
     * XDTOPackage needs a non-empty namespace to be valid at all), which is why they are top-level
     * create arguments rather than entries in the {@code properties} array.
     */
    private static final class TypeSpecific
    {
        final CommonModuleFlags commonModuleFlags;
        final String xdtoNamespace;

        private TypeSpecific(CommonModuleFlags commonModuleFlags, String xdtoNamespace)
        {
            this.commonModuleFlags = commonModuleFlags;
            this.xdtoNamespace = xdtoNamespace;
        }

        /** Applies the resolved options to a freshly created top object (no-op for other types). */
        void applyTo(MdObject newObject)
        {
            if (commonModuleFlags != null && newObject instanceof CommonModule)
            {
                commonModuleFlags.applyTo((CommonModule)newObject);
            }
            if (xdtoNamespace != null && newObject instanceof XDTOPackage)
            {
                ((XDTOPackage)newObject).setNamespace(xdtoNamespace);
            }
        }

        /**
         * Resolves the type-specific options from the tool parameters for a TOP-object create. For a
         * member create (or any other top-type) it returns an empty holder; the CommonModule /
         * XDTOPackage modifiers in {@code params} are simply ignored.
         *
         * @param target the resolved create target
         * @param params the tool parameters
         * @return the resolved holder (never null)
         * @throws IllegalArgumentException with a clear English message if a CommonModule
         *             kind/modifier combination is unknown or has no validator-accepted flag set
         */
        static TypeSpecific resolve(CreateTarget target, Map<String, String> params)
        {
            if (target == null || !target.topLevel)
            {
                return new TypeSpecific(null, null);
            }
            if (TYPE_COMMON_MODULE.equals(target.topLevelType))
            {
                return new TypeSpecific(CommonModuleFlags.resolve(params), null);
            }
            if (TYPE_XDTO_PACKAGE.equals(target.topLevelType))
            {
                String requested = JsonUtils.extractStringArgument(params, KEY_TARGET_NAMESPACE);
                String ns = (requested != null && !requested.trim().isEmpty())
                    ? requested.trim()
                    : "http://example.org/" + target.childName; //$NON-NLS-1$
                return new TypeSpecific(null, ns);
            }
            return new TypeSpecific(null, null);
        }
    }

    /**
     * Standards-compliant CommonModule kinds. Each kind corresponds to a flag combination that the
     * EDT {@code common-module-type} validator accepts. The validator compares the eight flag
     * features against a fixed set of canonical combinations and reports a BLOCKER issue when none
     * matches, so the tool must pick exactly one of those combinations rather than an arbitrary
     * subset.
     */
    enum CommonModuleKind
    {
        /** Server-side module (the default): client ordinary + external connection + server. */
        SERVER("Server"), //$NON-NLS-1$
        /** Server module callable from the client (server call). */
        SERVER_CALL("ServerCall"), //$NON-NLS-1$
        /** Managed-application client module. */
        CLIENT_MANAGED("ClientManaged"), //$NON-NLS-1$
        /** Ordinary-application client module. */
        CLIENT_ORDINARY("ClientOrdinary"), //$NON-NLS-1$
        /** Combined client and server module. */
        CLIENT_SERVER("ClientServer"), //$NON-NLS-1$
        /** Global client module (its exports are available without the module prefix). */
        GLOBAL("Global"); //$NON-NLS-1$

        private final String token;

        CommonModuleKind(String token)
        {
            this.token = token;
        }

        String token()
        {
            return token;
        }

        static CommonModuleKind fromToken(String value)
        {
            for (CommonModuleKind k : values())
            {
                if (k.token.equalsIgnoreCase(value))
                {
                    return k;
                }
            }
            return null;
        }

        static String quotedList()
        {
            StringBuilder sb = new StringBuilder();
            for (CommonModuleKind k : values())
            {
                if (sb.length() > 0)
                {
                    sb.append(", "); //$NON-NLS-1$
                }
                sb.append('\'').append(k.token).append('\'');
            }
            return sb.toString();
        }
    }

    /**
     * Resolved, validator-approved flag combination for a new CommonModule. Built from the
     * {@code commonModuleKind} plus the {@code serverCall}, {@code privileged} and
     * {@code returnValuesReuse} modifiers. Every combination produced here is one of the canonical
     * combinations recognized by the {@code common-module-type} check, so a freshly created module
     * never raises that warning.
     */
    static final class CommonModuleFlags
    {
        final CommonModuleKind kind;
        final boolean clientManagedApplication;
        final boolean clientOrdinaryApplication;
        final boolean server;
        final boolean serverCall;
        final boolean externalConnection;
        final boolean global;
        final boolean privileged;
        final ReturnValuesReuse returnValuesReuse;

        /**
         * Immutable bundle of the eight CommonModule flag features, in the canonical order
         * clientManaged, clientOrdinary, server, serverCall, externalConnection, global, privileged,
         * reuse. Groups them into a single value so the {@link CommonModuleFlags} constructor takes
         * one holder instead of a long boolean argument list.
         */
        static final class FlagSet
        {
            final boolean clientManagedApplication;
            final boolean clientOrdinaryApplication;
            final boolean server;
            final boolean serverCall;
            final boolean externalConnection;
            final boolean global;
            final boolean privileged;
            final ReturnValuesReuse returnValuesReuse;

            FlagSet(boolean clientManagedApplication, boolean clientOrdinaryApplication, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                boolean server, boolean serverCall, boolean externalConnection, boolean global,
                boolean privileged, ReturnValuesReuse returnValuesReuse)
            {
                this.clientManagedApplication = clientManagedApplication;
                this.clientOrdinaryApplication = clientOrdinaryApplication;
                this.server = server;
                this.serverCall = serverCall;
                this.externalConnection = externalConnection;
                this.global = global;
                this.privileged = privileged;
                this.returnValuesReuse = returnValuesReuse;
            }
        }

        private CommonModuleFlags(CommonModuleKind kind, FlagSet flags)
        {
            this.kind = kind;
            this.clientManagedApplication = flags.clientManagedApplication;
            this.clientOrdinaryApplication = flags.clientOrdinaryApplication;
            this.server = flags.server;
            this.serverCall = flags.serverCall;
            this.externalConnection = flags.externalConnection;
            this.global = flags.global;
            this.privileged = flags.privileged;
            this.returnValuesReuse = flags.returnValuesReuse;
        }

        void applyTo(CommonModule module)
        {
            module.setClientManagedApplication(clientManagedApplication);
            module.setClientOrdinaryApplication(clientOrdinaryApplication);
            module.setServer(server);
            module.setServerCall(serverCall);
            module.setExternalConnection(externalConnection);
            module.setGlobal(global);
            module.setPrivileged(privileged);
            module.setReturnValuesReuse(returnValuesReuse);
        }

        /**
         * Resolves the flag combination from the tool parameters, validating that the requested
         * kind/modifier combination has a standards-compliant (validator-accepted) flag combination.
         *
         * @param params the tool parameters
         * @return the resolved flags
         * @throws IllegalArgumentException with a clear English message if the requested combination
         *             is unknown or invalid
         */
        static CommonModuleFlags resolve(Map<String, String> params)
        {
            CommonModuleKind kind =
                resolveKind(JsonUtils.extractStringArgument(params, KEY_COMMON_MODULE_KIND));

            boolean serverCall = JsonUtils.extractBooleanArgument(params, "serverCall", false); //$NON-NLS-1$
            boolean privileged = JsonUtils.extractBooleanArgument(params, "privileged", false); //$NON-NLS-1$
            ReturnValuesReuse reuse = parseReuse(JsonUtils.extractStringArgument(params, "returnValuesReuse")); //$NON-NLS-1$

            // ServerCall kind is shorthand for the Server kind + the server-call flag.
            if (kind == CommonModuleKind.SERVER_CALL)
            {
                serverCall = true;
            }

            validateModifiers(kind, serverCall, privileged, reuse);

            boolean cached = reuse == ReturnValuesReuse.DURING_SESSION;
            return toCanonicalFlags(kind, serverCall, privileged, cached);
        }

        /**
         * Resolves the {@code commonModuleKind} token (defaulting to {@code Server} when blank) to
         * its {@link CommonModuleKind}. Side-effect-free.
         *
         * @throws IllegalArgumentException if the token is non-blank but unknown
         */
        private static CommonModuleKind resolveKind(String kindToken)
        {
            if (kindToken == null || kindToken.trim().isEmpty())
            {
                return CommonModuleKind.SERVER;
            }
            CommonModuleKind kind = CommonModuleKind.fromToken(kindToken.trim());
            if (kind == null)
            {
                throw new IllegalArgumentException("Unknown commonModuleKind '" + kindToken //$NON-NLS-1$
                    + "'. Supported: " + CommonModuleKind.quotedList() + "."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return kind;
        }

        /**
         * Cross-flag validation with clear, actionable messages. Rejects modifier/kind combinations
         * that have no standards-compliant (validator-accepted) flag set. Side-effect-free.
         *
         * @throws IllegalArgumentException if the requested combination is invalid
         */
        private static void validateModifiers(CommonModuleKind kind, boolean serverCall,
            boolean privileged, ReturnValuesReuse reuse)
        {
            validateServerCall(kind, serverCall);
            validatePrivileged(kind, serverCall, privileged, reuse);
            validateReuse(kind, reuse);
        }

        /**
         * Rejects {@code serverCall} on a non-server kind. Side-effect-free.
         *
         * @throws IllegalArgumentException if serverCall is set on a kind that is not server-side
         */
        private static void validateServerCall(CommonModuleKind kind, boolean serverCall)
        {
            boolean serverSideKind = kind == CommonModuleKind.SERVER
                || kind == CommonModuleKind.SERVER_CALL
                || kind == CommonModuleKind.CLIENT_SERVER;
            if (serverCall && !serverSideKind)
            {
                // Covers every non-server kind, including 'Global' (a global module is a
                // client module here and can never be a server-call target); the message
                // names the offending kind, with an extra hint for the Global case.
                throw new IllegalArgumentException("serverCall requires a server kind " //$NON-NLS-1$
                    + "('Server', 'ServerCall' or 'ClientServer'); it is not valid for kind '" //$NON-NLS-1$
                    + kind.token() + "'." //$NON-NLS-1$
                    + (kind == CommonModuleKind.GLOBAL
                        ? " A 'Global' module is a client module and cannot be a server-call target." //$NON-NLS-1$
                        : "")); //$NON-NLS-1$
            }
        }

        /**
         * Rejects {@code privileged} unless it is the lone modifier on the {@code Server} kind.
         * Side-effect-free.
         *
         * @throws IllegalArgumentException if privileged is combined with a non-Server kind,
         *             serverCall or returnValuesReuse
         */
        private static void validatePrivileged(CommonModuleKind kind, boolean serverCall,
            boolean privileged, ReturnValuesReuse reuse)
        {
            if (privileged && kind != CommonModuleKind.SERVER)
            {
                throw new IllegalArgumentException("privileged requires the 'Server' kind " //$NON-NLS-1$
                    + "(a privileged server module that is not a server call); it is not valid for kind '" //$NON-NLS-1$
                    + kind.token() + "'."); //$NON-NLS-1$
            }
            if (privileged && serverCall)
            {
                throw new IllegalArgumentException("privileged is not valid together with serverCall."); //$NON-NLS-1$
            }
            if (privileged && reuse != ReturnValuesReuse.DONT_USE)
            {
                throw new IllegalArgumentException("privileged is not valid together with returnValuesReuse."); //$NON-NLS-1$
            }
        }

        /**
         * Rejects a {@code returnValuesReuse} that has no validator-accepted module: only DontUse,
         * or DuringSession on a kind with a cached variant (Server, ServerCall, ClientManaged,
         * ClientOrdinary), is allowed. DuringRequest and reuse on Global/ClientServer have no
         * canonical combo. Side-effect-free.
         *
         * @throws IllegalArgumentException if the reuse/kind combination has no canonical combo
         */
        private static void validateReuse(CommonModuleKind kind, ReturnValuesReuse reuse)
        {
            if (reuse == ReturnValuesReuse.DONT_USE)
            {
                return;
            }
            if (reuse == ReturnValuesReuse.DURING_REQUEST)
            {
                throw new IllegalArgumentException("returnValuesReuse 'DuringRequest' has no " //$NON-NLS-1$
                    + "standards-compliant common-module combination; use 'DuringSession' for a " //$NON-NLS-1$
                    + "cached module, or 'DontUse'."); //$NON-NLS-1$
            }
            boolean reuseKind = kind == CommonModuleKind.SERVER
                || kind == CommonModuleKind.SERVER_CALL
                || kind == CommonModuleKind.CLIENT_MANAGED
                || kind == CommonModuleKind.CLIENT_ORDINARY;
            if (!reuseKind)
            {
                throw new IllegalArgumentException("returnValuesReuse 'DuringSession' is only valid " //$NON-NLS-1$
                    + "for the 'Server', 'ServerCall', 'ClientManaged' or 'ClientOrdinary' kinds; " //$NON-NLS-1$
                    + "it is not valid for kind '" + kind.token() + "'."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }

        /**
         * Maps a validated {@code (kind, modifiers)} combination to its canonical,
         * validator-accepted flag set. Side-effect-free.
         *
         * <p>Flags order: clientManaged, clientOrdinary, server, serverCall, externalConnection,
         * global, privileged, reuse.
         */
        private static CommonModuleFlags toCanonicalFlags(CommonModuleKind kind, boolean serverCall,
            boolean privileged, boolean cached)
        {
            ReturnValuesReuse reuse =
                cached ? ReturnValuesReuse.DURING_SESSION : ReturnValuesReuse.DONT_USE;
            switch (kind)
            {
            case SERVER:
            case SERVER_CALL:
                if (privileged)
                {
                    // SERVER_FULL_ACCESS: server-only, privileged.
                    return new CommonModuleFlags(kind, new FlagSet(false, false, true, false, false,
                        false, true, ReturnValuesReuse.DONT_USE));
                }
                if (serverCall)
                {
                    // SERVER_CALL / SERVER_CALL_CACHED: server + server call, no client flags.
                    return new CommonModuleFlags(kind, new FlagSet(false, false, true, true, false,
                        false, false, reuse));
                }
                // SERVER / SERVER_CACHED: client ordinary + external connection + server.
                return new CommonModuleFlags(kind, new FlagSet(false, true, true, false, true, false,
                    false, reuse));

            case CLIENT_MANAGED:
            case CLIENT_ORDINARY:
                // CLIENT / CLIENT_CACHED: both client flags set (the canonical client module).
                return new CommonModuleFlags(kind, new FlagSet(true, true, false, false, false, false,
                    false, reuse));

            case CLIENT_SERVER:
                // CLIENT_SERVER: both client flags + server + external connection.
                return new CommonModuleFlags(kind, new FlagSet(true, true, true, false, true, false,
                    false, ReturnValuesReuse.DONT_USE));

            case GLOBAL:
                // CLIENT_GLOBAL: both client flags + global.
                return new CommonModuleFlags(kind, new FlagSet(true, true, false, false, false, true,
                    false, ReturnValuesReuse.DONT_USE));

            default:
                throw new IllegalArgumentException("Unsupported commonModuleKind: " + kind.token()); //$NON-NLS-1$
            }
        }

        private static ReturnValuesReuse parseReuse(String value)
        {
            if (value == null || value.trim().isEmpty())
            {
                return ReturnValuesReuse.DONT_USE;
            }
            String normalized = value.trim();
            if ("DontUse".equalsIgnoreCase(normalized)) //$NON-NLS-1$
            {
                return ReturnValuesReuse.DONT_USE;
            }
            if ("DuringRequest".equalsIgnoreCase(normalized)) //$NON-NLS-1$
            {
                return ReturnValuesReuse.DURING_REQUEST;
            }
            if ("DuringSession".equalsIgnoreCase(normalized)) //$NON-NLS-1$
            {
                return ReturnValuesReuse.DURING_SESSION;
            }
            throw new IllegalArgumentException("Unknown returnValuesReuse '" + value //$NON-NLS-1$
                + "'. Supported: 'DontUse', 'DuringRequest', 'DuringSession'."); //$NON-NLS-1$
        }
    }
}
