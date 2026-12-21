/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.ExcludedCommandsSupport;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;

/**
 * Sets one or more properties of a metadata node (a top-level object or a member) addressed by a 1C
 * full-name FQN. Every property is VALIDATED before any write: an unknown / non-assignable property
 * is rejected with the list of assignable properties, and an out-of-range value (e.g. an enum value
 * that is not a valid literal) is rejected with the allowed values - so the error is actionable.
 * Replaces the former {@code set_metadata_property} (which set only Comment / Synonym).
 *
 * <p>Renaming is out of scope: setting the {@code name} property is refused with a pointer to
 * {@code rename_metadata_object}, because a Name change must cascade across all references.</p>
 */
public class ModifyMetadataTool extends ModifyMetadataService
{
    public static final String NAME = ModifyMetadataService.TOOL_NAME;

    public ModifyMetadataTool()
    {
        super();
    }

    ModifyMetadataTool(ConsentRequester consentRequester)
    {
        super(consentRequester);
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Set properties of any metadata node, including managed-form roots, items, " //$NON-NLS-1$
            + "attributes, commands, and handlers, and edit a section's command interface. " //$NON-NLS-1$
            + "Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('modify_metadata')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required).", true) //$NON-NLS-1$
            .stringProperty("fqn", //$NON-NLS-1$
                "Full-name FQN of the node to modify (required), e.g. 'Catalog.Products' or " //$NON-NLS-1$
                + "'Catalog.Products.Attribute.Weight'; a managed-form root is " //$NON-NLS-1$
                + "'Catalog.Products.Form.ItemForm' or 'CommonForm.Main'; the configuration root is " //$NON-NLS-1$
                + "'Configuration'. On a form FQN ('Catalog.Products.Form.ItemForm', " //$NON-NLS-1$
                + "'CommonForm.Main'), any property of the form's metadata object keeps the whole call " //$NON-NLS-1$
                + "on its .mdo; only an all-content batch goes to the content root. Type / kind tokens may " //$NON-NLS-1$
                + "be English or Russian; the Name parts are the programmatic Name.", true) //$NON-NLS-1$
            .property("properties", //$NON-NLS-1$
                "Properties to set, as [{name, value, language?}], e.g. {name: 'synonym', value: 'Products', " //$NON-NLS-1$
                    + "language: 'en'} or {name: 'type', value: {types: [{kind: 'String', length: 50}, {kind: 'CatalogRef', " //$NON-NLS-1$
                    + "ref: 'Products'}]}}; 'language' defaults to the configuration's default language. In an extension " //$NON-NLS-1$
                    + "project, {name, state: None|Checked|Extended|Notify} (no value, not mixed with value entries) sets " //$NON-NLS-1$
                    + "the control state of an adopted property of 'Configuration' or of any adopted object; Checked copies " //$NON-NLS-1$
                    + "the base value. Required unless a Role payload (rights / templates / roleProperties) is given.", //$NON-NLS-1$
                MODIFY_PROPERTY_ENTRIES_SCHEMA)
            .property(KEY_RIGHTS,
                "ROLE only: [{object, right, value?, rls?, rlsFields?}]. object = metadata FQN; right = " //$NON-NLS-1$
                + "right name, English or Russian ('Read' / 'Чтение'); value = 'set' (default) / 'unset' / " //$NON-NLS-1$
                + "'provided' (inherited) or a boolean; rls = restriction condition (1C query text); " //$NON-NLS-1$
                + "rlsFields = an array of field-name strings it applies to (omit or [] for the whole " //$NON-NLS-1$
                + "object).", RIGHTS_SCHEMA) //$NON-NLS-1$
            .property(KEY_TEMPLATES,
                "ROLE only: [{op?, name, condition?, fromRole?, fromProject?, fromName?}]; op = add " //$NON-NLS-1$
                + "(default) / edit / delete. For add/edit supply exactly one of condition or fromRole " //$NON-NLS-1$
                + "(Role.Source); fromProject defaults to projectName, fromName to name. Same-text add " //$NON-NLS-1$
                + "is a no-op; different text requires edit.", TEMPLATES_SCHEMA) //$NON-NLS-1$
            .property(KEY_ROLE_PROPERTIES,
                "ROLE only: {setForNewObjects?, setForAttributesByDefault?, " //$NON-NLS-1$
                + "independentRightsOfChildObjects?} booleans; omitted flags are unchanged.", //$NON-NLS-1$
                ROLE_PROPERTIES_SCHEMA)
            .property(KEY_CONTENT,
                "Membership list to change, as [{op?, metadata, use?, autoRecord?}]: the owners of a " //$NON-NLS-1$
                + "CommonAttribute or Catalog, the content of an ExchangePlan or a (nested) Subsystem, the " //$NON-NLS-1$
                + "register records of a Document. op = 'add' (default) / 'remove'; metadata = member FQN, " //$NON-NLS-1$
                + "e.g. 'Catalog.Products'; use = 'Use' (default) / 'DontUse' / 'Auto', CommonAttribute " //$NON-NLS-1$
                + "only; autoRecord = 'Allow' / 'Deny', ExchangePlan only. Re-adding a listed " //$NON-NLS-1$
                + "CommonAttribute owner SETS its use (omitted -> 'Use'), a listed ExchangePlan member its " //$NON-NLS-1$
                + "given autoRecord; re-adding a plain reference is a no-op. Not with 'properties'.", //$NON-NLS-1$
                CONTENT_SCHEMA)
            .property(KEY_COMMANDS,
                "Only for 'Subsystem.<Name>.CommandInterface' or " //$NON-NLS-1$
                + "'Configuration.MainSectionCommandInterface': [{command, visible?, roles?, group?, after? " //$NON-NLS-1$
                + "| before?}], applied in order as one batch. command = command FQN, e.g. " //$NON-NLS-1$
                + "'CommonCommand.Print'; roles = [{role: 'Role.<Name>', visible: true | false | " //$NON-NLS-1$
                + "'default'}]; group = panel group, e.g. 'NavigationPanelImportant' or " //$NON-NLS-1$
                + "'CommandGroup.<Name>'; after / before = a command of that group. get_metadata_details on " //$NON-NLS-1$
                + "the same FQN lists them. Not with other payloads.", COMMANDS_SCHEMA) //$NON-NLS-1$
            .booleanProperty("normalizeYo", //$NON-NLS-1$
                "Default true: stores 'ё' / 'Ё' as 'е' / 'Е' in synonyms, titles and 'comment' (other " //$NON-NLS-1$
                + "strings stay as supplied); false keeps 'ё'.") //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return WrittenObjectMarkers.declareOutput(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the properties were set", true) //$NON-NLS-1$ //$NON-NLS-2$
            .stringProperty(McpKeys.ACTION, "'modified' on success; 'unchanged' when a 'commands' change " //$NON-NLS-1$
                + "requested only what the section already had and nothing was written (an adopted section " //$NON-NLS-1$
                + "whose owner's command interface still had to be marked Extended answers 'modified')") //$NON-NLS-1$
            .stringProperty("fqn", "Normalized FQN of the modified node") //$NON-NLS-1$ //$NON-NLS-2$
            .property(KEY_APPLIED, "Names of the properties that were set (for a Role " //$NON-NLS-1$
                + "rights change this is instead an object {rights, templates, roleProperties} with " //$NON-NLS-1$
                + "the applied counts)", //$NON-NLS-1$
                Map.of("oneOf", List.of( //$NON-NLS-1$
                    Map.of("type", "array", "items", Map.of("type", "string")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                    JsonSchemaBuilder.object()
                        .integerProperty(KEY_RIGHTS, "Applied right values", true) //$NON-NLS-1$
                        .integerProperty(KEY_TEMPLATES, "Applied template operations", true) //$NON-NLS-1$
                        .integerProperty(KEY_ROLE_PROPERTIES, "Applied role properties", true) //$NON-NLS-1$
                        .buildMap())))
            .stringProperty(KEY_LANGUAGE, "Language code a localized property was written under; " //$NON-NLS-1$
                + "present only when this call wrote localized properties under exactly ONE code") //$NON-NLS-1$
            .stringArrayProperty(KEY_LOCALES_MISSING,
                "Language codes the configuration USES - the ones its OWN synonym is filled in for - " //$NON-NLS-1$
                + "that still have NO value for at least one of the localized properties just " //$NON-NLS-1$
                + "written (empty when every such language is translated); present only when a " //$NON-NLS-1$
                + "localized property was written. A declared language the configuration itself does " //$NON-NLS-1$
                + "not use is NOT reported: a multilingual configuration worked on in a " //$NON-NLS-1$
                + "single-language branch must not nag about the others") //$NON-NLS-1$
            .stringArrayProperty(KEY_LOCALES_STALE,
                "Language codes whose value this call did NOT write while it REPLACED the text of " //$NON-NLS-1$
                + "the same property in another language - they still carry the PREVIOUS text, so " //$NON-NLS-1$
                + "they now describe the old state (rename the synonym in 'en' and the 'fr' one " //$NON-NLS-1$
                + "keeps the old name). Reported for every DECLARED language that carries text - " //$NON-NLS-1$
                + "unlike 'localesMissing', which asks whether the configuration USES the language, " //$NON-NLS-1$
                + "because text that already exists is not work being demanded of anyone: it is " //$NON-NLS-1$
                + "there, and this call just made it wrong. Decided per PROPERTY, so a language " //$NON-NLS-1$
                + "written into that same property by this call is not listed. Absent when there " //$NON-NLS-1$
                + "are none") //$NON-NLS-1$
            .booleanProperty(KEY_LOCALE_UNUSED,
                "Set when a value was written under a language the configuration itself does not " //$NON-NLS-1$
                + "use (its own synonym has no text for that language). NOT an error - the language " //$NON-NLS-1$
                + "IS declared, so the value will display - but a prompt to ASK the user whether " //$NON-NLS-1$
                + "translating into it is really wanted: it may be a single-language build, or a " //$NON-NLS-1$
                + "language this configuration does not support yet") //$NON-NLS-1$
            .objectProperty(KEY_CONTENT, "For a membership-list content change: the counts object. A " //$NON-NLS-1$
                + "CommonAttribute / ExchangePlan change reports {added, updated, removed} (members " //$NON-NLS-1$
                + "attached / had their per-entry flag - 'use' / 'autoRecord' - updated / detached); a " //$NON-NLS-1$
                + "Catalog owners / Document register records / Subsystem content change (a plain " //$NON-NLS-1$
                + "reference list, no per-entry flag) reports {added, removed}") //$NON-NLS-1$
            .objectProperty(KEY_COMMANDS, "For a command-interface change: how many commands changed " //$NON-NLS-1$
                + "visibility / group, and how many groups got an explicit order {visibility, placement, " //$NON-NLS-1$
                + "order, mainSection?}; mainSection counts requested membership changes. All zero for " //$NON-NLS-1$
                + "'unchanged'; also given by a committed write whose " //$NON-NLS-1$
                + "read-back failed (mutationCommitted)") //$NON-NLS-1$
            .objectProperty(KEY_STORED, "For a command-interface change: what the section now stores - " //$NON-NLS-1$
                + "{commands: {<command>: {visible: 'default' | {common, roles}, group: 'default' | " //$NON-NLS-1$
                + "<group>}}, order: {<group>: [commands]}}; 'default' means the platform's own value") //$NON-NLS-1$
            .stringProperty(KEY_EXTENSION_STATE, "Only for an adopted section of a configuration extension, in " //$NON-NLS-1$
                + "every answer that is not a refusal ('unchanged' and a committed write whose read-back " //$NON-NLS-1$
                + "failed included): the state of its owner's command interface once the call is done " //$NON-NLS-1$
                + "('Extended')") //$NON-NLS-1$
            .booleanProperty(KEY_STATE_SWITCHED, "Only for an adopted section of a configuration extension, " //$NON-NLS-1$
                + "together with extensionState: whether this call changed that state to Extended (false: " //$NON-NLS-1$
                + "it already was)") //$NON-NLS-1$
            .stringArrayProperty(KEY_UNCHANGED, "For a command-interface change: the commands whose " //$NON-NLS-1$
                + "entries requested what the section already had") //$NON-NLS-1$
            .booleanProperty(KEY_PERSISTED, //$NON-NLS-1$
                "Whether the platform accepted a save task for the change. The tool then waits for the " //$NON-NLS-1$
                    + "export queue to drain before answering, so a success normally means the write has "
                    + "already run - but that establishes the queue is empty, not that the bytes are "
                    + "correct (a platform-side write failure is logged inside EDT), and the wait is "
                    + "skipped where the export state cannot be observed") //$NON-NLS-1$
            .stringArrayProperty("normalized", //$NON-NLS-1$
                "Properties whose value was rewritten by the 'ё'->'е' normalization (when any)") //$NON-NLS-1$
            .stringArrayProperty(ExcludedCommandsSupport.PROPERTY,
                "For an excludedCommands write: the stored exclusion set as canonical English names") //$NON-NLS-1$
            .stringProperty("destination", //$NON-NLS-1$
                "Where a moved form item or predefined item ended up (when 'parent'/'position' moved it), " //$NON-NLS-1$
                + "e.g. \"group 'Main' at index 1\", \"under 'Folder'\"") //$NON-NLS-1$
            .stringArrayProperty(KEY_INITIALIZED_EXT_INFO_DEFAULTS,
                "For a form field retyped to (or an ext-info property written on) a type EDT validates " //$NON-NLS-1$
                + "as 'greater than zero' (HTML / spreadsheet / chart / calendar / bar fields): the " //$NON-NLS-1$
                + "size defaults set on its fresh ext-info, as 'feature=value' (e.g. 'width=50'); " //$NON-NLS-1$
                + "absent when none were needed") //$NON-NLS-1$
            .stringProperty(McpKeys.MESSAGE, "Human-readable confirmation message") //$NON-NLS-1$
            .stringArrayProperty(WriteScope.RESULT_MEMBER, WriteScope.OUTPUT_SCHEMA_DESCRIPTION))
            .build();
    }

    /** Vendor support is checked when the context is resolved (issue #642). */
    @Override
    protected VendorSupportGuard.Intent writeIntent()
    {
        return VendorSupportGuard.Intent.MODIFY;
    }

    @Override
    protected boolean reportsWrittenObjectMarkers()
    {
        return true;
    }

    @Override
    protected String validateRequest(Map<String, String> params)
    {
        if (params.get("template") == null) //$NON-NLS-1$
        {
            return null;
        }
        return ToolResult.error("The 'template' content payload moved to template_content. " //$NON-NLS-1$
            + "Call template_content(method='modify', projectName, fqn, template), " //$NON-NLS-1$
            + "or method='help' for its options. No metadata was changed.").toJson(); //$NON-NLS-1$
    }

    // Re-declared in this package so the tool's same-package tests can call the protected entry points.
    @Override
    protected String executeOnUiThread(Map<String, String> params) // NOSONAR re-declared so same-package tests can call it
    {
        return super.executeOnUiThread(params);
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params) // NOSONAR re-declared so same-package tests can call it
    {
        return super.beforeUiThreadOrError(params);
    }
}
