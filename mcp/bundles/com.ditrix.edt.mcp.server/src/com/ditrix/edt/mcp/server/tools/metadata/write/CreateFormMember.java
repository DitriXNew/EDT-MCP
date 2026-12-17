/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberCreation;
import com.ditrix.edt.mcp.server.utils.FormTableWriter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.google.gson.JsonObject;

/** Creates a form item in the resolved owner and reports its localized title. */
public final class CreateFormMember
{
    private final Session session;

    CreateFormMember(Session session)
    {
        this.session = session;
    }

    /**
     * Creates a member of a form's CONTENT model (a form attribute / command / visual item) addressed
     * by a form FQN. Forms are a separate top object reached from the {@code BasicForm} mdo via
     * {@code getForm()}; the mutation runs on the re-fetched content form inside a write transaction
     * and the content form's OWN FQN is force-exported (it serializes to {@code Form.form}). The
     * success message comes from {@link FormMemberMessage#formMemberSuccessMessage}: a created COMMAND is told it has
     * no action yet, and how to bind one.
     */
    String createFormMember(String projectName, String normFqn,
        FormElementWriter.FormMemberRef ref, List<JsonObject> properties,
        MdNameNormalizer.Report normReport)
    {
        FormElementWriter.Kind kind = FormKindTokens.kindForToken(ref.kindToken);
        if (kind == null)
        {
            return ToolResult.error("Unsupported form element kind '" + ref.kindToken + "' in '" //$NON-NLS-1$ //$NON-NLS-2$
                + normFqn + "'. Supported form kinds: Attribute, Command, Parameter, Group, " //$NON-NLS-1$
                + "Decoration, Field, Button, Table, Column ('...Attribute.AttrName.Column.ColName' " //$NON-NLS-1$
                + "or '...Attribute.AttrName.Column.TabularSection.ColName') and Handler for events.") //$NON-NLS-1$
                .toJson();
        }
        if (!CreationNames.isValidIdentifier(ref.name))
        {
            return ToolResult.error("Invalid name '" + ref.name + "'. A name must start with a letter " //$NON-NLS-1$ //$NON-NLS-2$
                + "or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
        }

        FormMemberProps fmProps = new FormMemberProps();
        String propErr = fmProps.parse(properties, kind, normReport);
        if (propErr != null)
        {
            return propErr;
        }

        ResolvedProject ctx = session.resolve(projectName, normFqn);
        if (ctx.hasError())
        {
            return ctx.error;
        }
        return createResolvedFormMember(ctx, normFqn, ref, kind, fmProps, normReport);
    }

    private String createResolvedFormMember(ResolvedProject ctx, String normFqn, FormElementWriter.FormMemberRef ref,
        FormElementWriter.Kind fKind, FormMemberProps fmProps, MdNameNormalizer.Report normReport)
    {
        IProject project = ctx.project;
        MetadataScope scope = ctx.scope;
        final String[] createdTablePath = new String[1];
        // A COLUMN's owner is named by the FQN itself ('...Attribute.AttrName.Column.ColName'), so it
        // takes the parent slot; every other kind nests via the optional `parent` property (#295).
        final String parent = ref.isAttributeColumn() ? ref.ownerAttributeName : fmProps.parentName;
        final String bind = fmProps.bindTarget;
        final String titleText = fmProps.titleVal;
        // The designer's auto-children (extended tooltip / context menu) get script-variant
        // localized name suffixes, like FormObjectDefaultNameProvider.
        final boolean russianAutoNames = Session.read(project, () -> ctx.freshScope().scriptVariant() == ScriptVariant.RUSSIAN);
        final String[] createdKind = new String[1];

        // Resolved BEFORE the write (it needs only the configuration) so the success payload can
        // echo the locale actually used and the ones still missing a translation. Issue #298.
        final String titleLanguage;
        try
        {
            titleLanguage = Session.read(project, () -> ctx.freshScope().resolveSynonymLanguage(fmProps.titleVal,
                fmProps.titleLang, "the title")); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        final String writeTitleLanguage = formTitleLanguage(ctx, titleLanguage, russianAutoNames);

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
                    + Session.read(project, () -> ctx.freshScope().addressingHint(ref.formPath)));
            editedForm = fctx.mdForm;
            editedFormContext = fctx;

            // A Table auto-generates one column per tabular-section attribute; the column names come
            // from the metadata owner (the form model alone cannot enumerate them), resolved here.
            final List<String> tableColumns = fKind == FormElementWriter.Kind.TABLE
                ? Session.read(project, () -> FormTableColumns.resolve(ctx.freshScope(), ref.formPath, bind)) : null;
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
            return formMemberFailure(e);
        }

        ToolResult formResult = FormMemberMessage.formMemberResult(normFqn,
            createdKind[0] != null ? createdKind[0] : fKind.name(), ref.name, persisted, createdTablePath[0]);
        reportTitleLanguage(ctx, formResult, fKind, titleLanguage, writeTitleLanguage);
        normReport.addTo(formResult);
        // A created COMMAND has no action yet: the message says so and quotes the address that binds
        // it, after a look into the form module for a method of the command's name (issue #628).
        return formResult.put(McpKeys.MESSAGE,
            HostKind.current() == HostKind.HEADLESS
                ? editedFormContext.read(form -> FormMemberMessage.formMemberSuccessMessage(project, fKind, normFqn, ref, form))
                : FormMemberMessage.formMemberSuccessMessage(project, fKind, normFqn, ref, editedForm)).toJson();
    }

    private static String formMemberFailure(Exception e)
    {
        String ready = FormValidationException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Refusals.log("Error creating form member", e); //$NON-NLS-1$
        return ToolResult.error("Failed to create form element: " + Session.failure(e)).toJson(); //$NON-NLS-1$
    }

    private String formTitleLanguage(ResolvedProject ctx, String titleLanguage, boolean russianAutoNames)
    {
        // A Table with no explicit title still gets a GENERATED one (its own name, the way the
        // designer builds it), so a locale is needed even when the caller supplied no title: the
        // configuration's own default rather than a code guessed from the script variant (#298).
        // A configuration that declares NO language at all still gets its generated title - under
        // the script-variant locale, exactly as before this change. Losing the title outright would
        // be a regression, and a language-less configuration offers nothing better to key it by.
        String resolvedTitleLanguage = Session.read(ctx.project, () -> ctx.freshScope().defaultLanguageCode());
        if (resolvedTitleLanguage == null)
        {
            resolvedTitleLanguage = russianAutoNames ? "ru" : "en"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return titleLanguage != null ? titleLanguage : resolvedTitleLanguage;
    }

    private void reportTitleLanguage(ResolvedProject ctx, ToolResult formResult, FormElementWriter.Kind fKind,
        String titleLanguage, String writeTitleLanguage)
    {
        IProject project = ctx.project;
        // The locale a title actually landed under: the caller's when it supplied one, otherwise the
        // resolved fallback for a TABLE, which always gets a GENERATED title (its own name). Any other
        // kind without a title writes nothing localized, so it reports nothing.
        String writtenTitleLanguage;
        if (titleLanguage != null)
        {
            writtenTitleLanguage = titleLanguage;
        }
        else
        {
            writtenTitleLanguage = fKind == FormElementWriter.Kind.TABLE ? writeTitleLanguage : null;
        }
        if (writtenTitleLanguage != null)
        {
            // The element is NEW, so its title map carries exactly the locale just written; the rest
            // of the declared locales are what the caller still owes a translation for (#298).
            formResult.put(KEY_LANGUAGE, writtenTitleLanguage).put(KEY_LOCALES_MISSING,
                Session.read(project, () -> ctx.freshScope().localesMissing(Collections.singletonList(writtenTitleLanguage))));
            if (Session.read(project, () -> ctx.freshScope().isDeclaredButUnused(writtenTitleLanguage)))
            {
                formResult.put(KEY_LOCALE_UNUSED, true);
            }
        }
    }

    /**
     * Writes one form member into the tx-bound form model. This is the one place the parsed address's
     * table token reaches the writer; it never travels in the binding slot. A created additional column
     * reports the table path of the entry it landed in through {@code createdTablePath[0]} (issue #737).
     * Creation takes ONE table segment: a nested table path is read, modified, renamed and deleted by its
     * full address, but not created here.
     */
    public static String writeFormMember(EObject formModel, FormElementWriter.FormMemberRef ref, // NOSONAR the out-parameters mirror the writer's
        FormElementWriter.Kind kind, String parent, String bind, List<String> tableColumns, String titleLanguage,
        String writeTitleLanguage, String titleText, boolean russianAutoNames, String[] createdKind,
        String[] createdTablePath)
    {
        if (kind == FormElementWriter.Kind.TABLE)
        {
            return FormTableWriter.createTable(formModel, ref.name, parent, bind, tableColumns,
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
        return FormMemberCreation.createMember(formModel, kind, ref.name, parent, bind, titleLanguage, titleText,
            russianAutoNames, createdKind, tableSegments == null ? null : tableSegments.get(0), createdTablePath);
    }
}
