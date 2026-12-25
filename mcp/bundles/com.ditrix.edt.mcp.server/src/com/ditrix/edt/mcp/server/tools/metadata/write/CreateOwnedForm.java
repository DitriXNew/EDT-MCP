/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.OwnedFormServices.FormObjectServices;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormObjectWriter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormGenerationSupport;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonObject;

/** Resolves a form owner, validates its requested purpose and attaches the form content. */
final class CreateOwnedForm
{
    private final Session session;

    CreateOwnedForm(Session session)
    {
        this.session = session;
    }

    /**
     * Creates a managed form OBJECT addressed by a 4-part form FQN
     * ({@code Type.Object.Form.FormName}): the MD-form ({@code BasicForm}, on the owner's {@code forms}
     * collection) AND a renderable, empty content {@code Form} (serialized to {@code Form.form}), linked
     * both ways. The owner is re-fetched inside a write transaction; the form authoring is delegated to
     * {@link FormObjectWriter#createForm} (which seeds the render-critical {@code autoCommandBar} and
     * the form defaults, and attaches the content form under the canonical external-property FQN). Both
     * the content form's own FQN and the owner {@code .mdo} (which registers the form) are force-exported.
     */
    String createFormObject(String projectName, String normFqn,
        FormElementWriter.FormObjectRef ref, List<JsonObject> properties, Map<String, String> params,
        MdNameNormalizer.Report normReport)
    {
        return Session.prepare(com.ditrix.edt.mcp.server.utils.ProjectContext.of(projectName).project(), () ->
            prepareOwnedForm(projectName, normFqn, ref, properties, params, normReport));
    }

    private Supplier<String> prepareOwnedForm(String projectName, String normFqn,
        FormElementWriter.FormObjectRef ref, List<JsonObject> properties, Map<String, String> params,
        MdNameNormalizer.Report normReport)
    {
        if (!CreationNames.isValidIdentifier(ref.formName))
        {
            return () -> ToolResult.error("Invalid form name '" + ref.formName + "'. A name must start with " //$NON-NLS-1$ //$NON-NLS-2$
                + "a letter or underscore and contain only letters, digits and underscores.").toJson(); //$NON-NLS-1$
        }

        // A form object takes only synonym (with language); parent/title/dataPath are form-MEMBER props.
        Props props = new Props();
        String propErr = session.parse(properties, props, normReport);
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
        List<String> objectFields = JsonArrayArguments.extractArrayArgument(params, KEY_OBJECT_FIELDS);
        boolean expectedNotExists = JsonUtils.extractBooleanArgument(params, KEY_EXPECTED_NOT_EXISTS, false);

        ResolvedProject ctx = session.resolve(projectName, normFqn);
        if (ctx.hasError())
        {
            return () -> ctx.error;
        }
        OwnedFormRequest request = new OwnedFormRequest(projectName, normFqn, ref, props, normReport,
            insertPosition, setAsDefault, generateContent, objectFields);
        return resolveFormOwner(ctx, request, params, expectedNotExists);
    }

    private record OwnedFormRequest(String projectName, String normFqn, FormElementWriter.FormObjectRef ref,
        Props props, MdNameNormalizer.Report normReport, Integer insertPosition, boolean setAsDefault,
        boolean generateContent, List<String> objectFields) {}

    private Supplier<String> resolveFormOwner(ResolvedProject ctx, OwnedFormRequest request,
        Map<String, String> params, boolean expectedNotExists)
    {
        FormElementWriter.FormObjectRef ref = request.ref;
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

        String existsErr = checkFormObjectNotExists(owner, ref.formName, request.normFqn, expectedNotExists);
        if (existsErr != null)
        {
            return () -> existsErr;
        }
        return prepareFormWrite(ctx, request, owner, params);
    }

    private Supplier<String> prepareFormWrite(ResolvedProject ctx, OwnedFormRequest request,
        MdObject owner, Map<String, String> params)
    {
        Props props = request.props;
        FormElementWriter.FormObjectRef ref = request.ref;
        IProject project = ctx.project;
        // Resolve every synonym's language now (needs the configuration), before anything is written.
        final Map<String, String> synonyms;
        try
        {
            synonyms = props.synonyms.resolve(ctx.scope::resolveSynonymLanguage);
        }
        catch (IllegalArgumentException e)
        {
            return () -> ToolResult.error(e.getMessage()).toJson();
        }

        FormObjectServices svc = OwnedFormServices.resolveFormObjectServices(project, request.projectName);
        if (svc.hasError())
        {
            return () -> svc.error;
        }

        final long ownerBmId = ((IBmObject)owner).bmGetId();
        final String ownerFqn = FormObjectWriter.exportFqnOf(owner);
        final String formName = ref.formName;
        // The main Object attribute's value type is '<EnglishType>Object.<Name>' (e.g.
        // DocumentObject.Invoice); resolve the owner type token to its canonical English singular so the
        // token matches regardless of the FQN's (bilingual) type spelling.
        final boolean nestedOwner = ref.isNested();
        final String ownerEnglishType = nestedOwner ? FormGenerationSupport.nestedOwnerKind(owner)
            : MetadataTypeUtils.toEnglishSingular(ref.ownerType);
        final String requestedFormType = JsonUtils.extractStringArgument(params, KEY_FORM_TYPE);
        // The fallback predefined command-bar name follows the project's script variant, like
        // the designer's default-name provider (FormObjectDefaultNameProvider).
        final boolean russianAutoNames = ctx.scope.scriptVariant() == ScriptVariant.RUSSIAN;

        final boolean headless = HostKind.current() == HostKind.HEADLESS;
        final String defaultLanguageCode = headless ? ctx.scope.resolveLanguageCode(null) : null;
        final List<String> missingSnapshot = headless ? missingFormLocales(ctx, synonyms) : null;
        final boolean unusedSnapshot = headless && unusedFormLocale(ctx, synonyms);
        OwnedFormWrite write = new OwnedFormWrite(request, svc, ownerBmId, synonyms, nestedOwner,
            ownerEnglishType, requestedFormType, russianAutoNames, headless, defaultLanguageCode);
        return () -> {
            final String contentFormFqn;
            try
            {
                contentFormFqn = BmTransactions.<String>write(svc.bmModel, "CreateFormObject", (tx, pm) -> //$NON-NLS-1$
                    write.create(tx, ctx));
            }
            catch (Exception e)
            {
            return formObjectFailure(e);
            }

            // Persist BOTH the content form's own Form.form (its FQN, generated inside the tx) and the owner
            // .mdo (which registers the new form in its <forms> and, when setAsDefault, the default-form ref).
            List<String> dirty = OwnedFormServices.formObjectDirtyFqns(contentFormFqn, ownerFqn);
            // Nothing dirty means no submission, and a skipped submission is not a call that wrote
            // nowhere - the form was created. Stated so the scope is the project, not silence (#408).
            WriteScope.recordWrite(project);
            boolean persisted = !dirty.isEmpty() && BmTransactions.forceExportToDisk(project, dirty);

            // The form is NEW, so its synonym map carries exactly the locales just written (issue #298).
            return OwnedFormServices.buildFormObjectResult(request.normFqn, formName, persisted, request.setAsDefault,
                request.generateContent, synonyms,
                headless ? missingSnapshot : missingFormLocales(ctx, synonyms),
                headless ? unusedSnapshot : unusedFormLocale(ctx, synonyms), request.normReport);
        };
    }

    private static List<String> missingFormLocales(ResolvedProject ctx, Map<String, String> synonyms)
    {
        return CreationSynonyms.localesMissing(synonyms, ctx.scope::localesMissing);
    }

    private static boolean unusedFormLocale(ResolvedProject ctx, Map<String, String> synonyms)
    {
        return CreationSynonyms.localeUnused(synonyms, ctx.scope::isDeclaredButUnused);
    }

    private static String formObjectFailure(Exception e)
    {
        // A FormValidationException carries a READY actionable JSON error (e.g. an unknown
        // objectFields name listing the available sub-attributes - issue #208 round 2); surface it
        // verbatim, like the form-member / form-handler handlers, instead of the generic wrap.
        String ready = FormValidationException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Log.error("Error creating form object", e); //$NON-NLS-1$
        return ToolResult.error("Failed to create form: " + Session.failure(e)).toJson(); //$NON-NLS-1$
    }

    private record OwnedFormWrite(OwnedFormRequest request, FormObjectServices svc, long ownerBmId,
        Map<String, String> synonyms, boolean nestedOwner, String ownerEnglishType, String requestedFormType,
        boolean russianAutoNames, boolean headless, String defaultLanguageCode)
    {
        String create(IBmTransaction tx, ResolvedProject ctx)
        {
            String formName = request.ref.formName;
            Integer insertPosition = request.insertPosition;
            EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
            if (!(txOwner instanceof MdObject))
            {
                throw new IllegalStateException("Owner object not found in transaction"); //$NON-NLS-1$
            }
            FormType formType = validatedType((MdObject)txOwner);
            // The designer wizard generates every kind of a nested owner, the object form included.
            boolean wizardContent = request.generateContent && (nestedOwner || formType != FormType.OBJECT);
            EReference destination = (EReference)txOwner.eClass().getEStructuralFeature("forms");
            MetadataOrdering.validateInsertPosition(insertPosition,
                MetadataOrdering.members(txOwner, destination).size());
            String contentFqn = FormObjectWriter.createForm(tx, (MdObject)txOwner,
                new FormObjectWriter.NewForm(formName, synonyms, request.props.comment, request.setAsDefault,
                    formType),
                new FormObjectWriter.ModelContext(svc.mdFactory, svc.formFactory, svc.fqnGenerator, svc.version,
                    russianAutoNames),
                new FormObjectWriter.ContentSeed(request.generateContent && !nestedOwner && formType == FormType.OBJECT,
                    ownerEnglishType, request.objectFields),
                wizardContent
                    ? (formOwner, mdForm) -> FormGenerationSupport.generate(formOwner, mdForm, formType,
                        svc.v8Project, generationLanguage(ctx)) : null);
            MetadataOrdering.positionCreated(txOwner, destination,
                (MdObject)FormObjectWriter.findOwnedForm((MdObject)txOwner, formName), insertPosition,
                MetadataAutoSort.forCreation(ctx.project).forCollection(destination));
            return contentFqn;
        }

        /** The language code the wizard generates content in. */
        private String generationLanguage(ResolvedProject ctx)
        {
            return headless ? defaultLanguageCode : ctx.scope.resolveLanguageCode(null);
        }

        private FormType validatedType(MdObject owner)
        {
            FormType formType = nestedOwner
                ? FormGenerationSupport.resolveNestedType(requestedFormType, owner)
                : FormGenerationSupport.resolveType(requestedFormType, ownerEnglishType);
            if (nestedOwner)
            {
                FormGenerationSupport.validateNested(owner, formType, request.setAsDefault,
                    request.objectFields);
            }
            else
            {
                FormGenerationSupport.validate(owner, ownerEnglishType, formType,
                    request.generateContent, request.setAsDefault, request.objectFields);
            }
            return formType;
        }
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
        if (FormObjectWriter.findOwnedForm(owner, formName) == null)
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
}
