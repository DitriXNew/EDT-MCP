/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreationLifecycle;

import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;

/**
 * Creates a metadata node addressed by a 1C full-name FQN: a top-level object
 * ({@code Catalog.Products}) or a subordinate member
 * ({@code Catalog.Products.Attribute.Weight}, {@code InformationRegister.Prices.Dimension.Product},
 * {@code Enum.Colors.EnumValue.Red}). Unifies the former {@code create_metadata_object} (top-level)
 * and {@code add_metadata_attribute} (member) tools behind one FQN-addressed surface.
 */
public class CreateMetadataTool extends CreateMetadataService
{
    public static final String NAME = CreateMetadataService.TOOL_NAME;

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
            .stringProperty("templateFile", //$NON-NLS-1$
                AllowedRoots.describe("AddIn or BinaryData template create: the file copied in as its content")) //$NON-NLS-1$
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
            .stringProperty("tablePath", "Table path of the additional-column entry the column landed in (canonical for a new entry, the stored spelling for a reused one)") //$NON-NLS-1$ //$NON-NLS-2$
            .booleanProperty(KEY_PERSISTED, //$NON-NLS-1$
                "Whether the platform accepted a save task for the change. The tool then waits for the " //$NON-NLS-1$
                    + "export queue to drain before answering, so a success normally means the write has "
                    + "already run - but that establishes the queue is empty, not that the bytes are "
                    + "correct (a platform-side write failure is logged inside EDT), and the wait is "
                    + "skipped where the export state cannot be observed") //$NON-NLS-1$
            .stringArrayProperty(KEY_APPLIED,
                "Names of the optional attributes actually applied (XDTO package member create only)") //$NON-NLS-1$
            .stringProperty(KEY_SYNONYM, "Synonym written, when it was written in exactly one language") //$NON-NLS-1$
            .stringProperty(KEY_LANGUAGE,
                "Language code the localized value (synonym, or a form element's title) was " //$NON-NLS-1$
                + "written under; absent when synonyms in several languages were written") //$NON-NLS-1$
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
        return CreationLifecycle.afterCreate(params, executeCreate(params), this::createdAutosortNotice);
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        return CreationLifecycle.afterExport(params, result, drainEstablished);
    }

    protected MetadataAutoSort.Notice createdAutosortNotice(String projectName, String fqn)
    {
        return CreationLifecycle.createdAutosortNotice(this, projectName, fqn);
    }
}
