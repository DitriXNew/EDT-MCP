/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateNestedSubsystem.NestedSubsystemRequest;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateTopObject.TopLevelRequest;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver.CreateTarget;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.TemplateContentSupport;
import com.google.gson.JsonObject;

/** Resolves existing owners and chooses a collection or external root before the write. */
final class CreationTarget
{
    /** The file a new AddIn or BinaryData template copies in, as {@code <root>/<file>}. */
    static final String KEY_TEMPLATE_FILE = "templateFile"; //$NON-NLS-1$

    private final Session session;

    /**
     * The create call for one metadata node: the raw arguments, the project, the address as typed and
     * normalized, the stale-intent flag and the yo-normalization report.
     */
    record NodeRequest(Map<String, String> params, String projectName, String fqn, String normFqn,
        boolean expectedNotExists, MdNameNormalizer.Report normReport)
    {
    }

    CreationTarget(Session session)
    {
        this.session = session;
    }

    String createMetadataNode(NodeRequest request, Integer insertPosition, List<JsonObject> properties)
    {
        Map<String, String> params = request.params();
        String normFqn = request.normFqn();
        MdNameNormalizer.Report normReport = request.normReport();
        // Parse the supported properties (synonym/comment); reject anything else early. The synonym /
        // comment values are 'ё'->'е' normalized through the same report as the Name.
        Props props = new Props();
        props.insertPosition = insertPosition;
        // The owned-form branch above already consumed setAsDefault; here it means "make the new report
        // template the main data composition schema" (issue #919) and stays ignored for other kinds.
        props.setAsDefault = JsonUtils.extractBooleanArgument(params, KEY_SET_AS_DEFAULT, false);
        props.templateTarget = CreationProperties.isTemplateFqn(normFqn);
        // A subsystem - top-level or nested, either language - takes modify_metadata's properties at
        // creation (issue #930); every other kind refuses them by name.
        // A top-level ScheduledJob takes them too (issue #1145), and so do an HTTPService URLTemplate and its
        // Method (issue #1207).
        String propErr = session.parse(properties, props, normReport, CreationPropertyTargets.takesWriterProperties(normFqn));
        if (propErr != null)
        {
            return propErr;
        }
        String templateFileError = resolveTemplateFile(params, props);
        if (templateFileError != null)
        {
            return templateFileError;
        }

        ResolvedProject lookup = session.resolve(request.projectName(), normFqn);
        if (lookup.hasError())
        {
            return lookup.error;
        }
        return Session.prepare(lookup.project, () -> prepareMetadataNode(lookup, request, props));
    }

    /** Resolves {@code templateFile} for a binary template, before anything is written. */
    private static String resolveTemplateFile(Map<String, String> params, Props props)
    {
        String value = JsonUtils.extractStringArgument(params, KEY_TEMPLATE_FILE);
        if (value == null)
        {
            return null;
        }
        if (props.templateType == null || !TemplateContentSupport.isBinary(props.templateType))
        {
            return ToolResult.error("templateFile applies only with templateType AddIn or BinaryData. Set " //$NON-NLS-1$
                + "templateType to one of them, or drop templateFile.").toJson(); //$NON-NLS-1$
        }
        try
        {
            props.templateFile = AllowedRoots.resolve(value, KEY_TEMPLATE_FILE).path();
        }
        catch (IllegalArgumentException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        if (!Files.isRegularFile(props.templateFile))
        {
            return ToolResult.error("templateFile '" + value + "' is not an existing file. Pass the " //$NON-NLS-1$ //$NON-NLS-2$
                + "'<root>/<file>' of the add-in or binary file to copy in.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private Supplier<String> prepareMetadataNode(ResolvedProject lookup, NodeRequest request, Props props)
    {
        String projectName = request.projectName();
        String normFqn = request.normFqn();
        boolean expectedNotExists = request.expectedNotExists();
        MdNameNormalizer.Report normReport = request.normReport();
        ResolvedProject ctx = HostKind.current() == HostKind.HEADLESS
            ? session.resolve(projectName, normFqn) : lookup;
        if (ctx.hasError()) return () -> ctx.error;
        IProject project = ctx.project;
        Configuration config = ctx.config;

        // A subsystem's properties beyond synonym / comment are validated by modify_metadata's rules
        // before anything is created, and written in the creating transaction (issue #930).
        String writerErr = CreationProperties.prepareWriterChanges(project, ctx.scope, config, CreationModel.projectVersion(project),
            CreationPropertyTargets.writerClass(normFqn), props, normReport, ExtensionOriginUtils.isExtensionProject(project));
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
            return new CreateNestedSubsystem(session).createNestedSubsystem(new NestedSubsystemRequest(project, projectName, config,
                normFqn, subsystemChain, props, expectedNotExists, normReport));
        }

        // A new ROOT of an external-objects project (issue #658): it joins the project itself, not
        // a Configuration collection, so it bypasses the collection-based create target below.
        EClass externalRoot = CreateExternalRoot.externalRootEClass(ctx.scope.isExternalObjects(), normFqn);
        if (externalRoot != null)
        {
            return new CreateExternalRoot(session).createExternalRoot(ctx, projectName, normFqn, externalRoot, props, expectedNotExists,
                normReport);
        }

        return prepareCollectionTarget(ctx, request, props);
    }

    private Supplier<String> prepareCollectionTarget(ResolvedProject ctx, NodeRequest request, Props props)
    {
        String projectName = request.projectName();
        String fqn = request.fqn();
        String normFqn = request.normFqn();
        boolean expectedNotExists = request.expectedNotExists();
        MdNameNormalizer.Report normReport = request.normReport();
        IProject project = ctx.project;
        Configuration config = ctx.config;
        CreateTarget target = MetadataNodeResolver.resolveForCreate(ctx.scope, normFqn);
        if (target == null)
        {
            return unresolvedCreation(ctx.scope, normFqn, fqn);
        }
        String error = validateCreateTarget(ctx, target, normFqn, props);
        if (error != null)
        {
            return () -> error;
        }

        // Resolve the create-time-only, type-specific options (CommonModule flag combination and
        // XDTOPackage namespace) up front so an invalid request fails fast, before any BM work.
        // These only apply to the matching TOP-object type; they are ignored for everything else.
        final TypeSpecific typeSpecific;
        try
        {
            typeSpecific = CreationOptions.resolve(target, request.params());
        }
        catch (IllegalArgumentException e)
        {
            return () -> ToolResult.error(e.getMessage()).toJson();
        }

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

        // Uniform duplicate / stale-intent check for both top-level and members.
        if (MetadataNodeResolver.resolveExisting(ctx.scope, normFqn) != null)
        {
            return () -> CreationNames.duplicateError(normFqn, expectedNotExists);
        }

        // Which declared locales this node still owes a translation for. The node is NEW here (a
        // duplicate was rejected above), so its synonym map starts empty and the only locales it can
        // carry are the ones being written - no model read needed. Issue #298.
        List<String> localesMissing = CreationSynonyms.localesMissing(synonyms, ctx.scope::localesMissing);
        // Writing into a language the configuration itself does not use is legal but worth a
        // question: it may be a single-language build, or a language not supported yet.
        boolean localeUnused = CreationSynonyms.localeUnused(synonyms, ctx.scope::isDeclaredButUnused);

        if (CreateMetadataService.isReferencedTopTarget(target))
        {
            return new CreateMetadataMember(session).createReferencedTopObject(project, projectName, target, props, synonyms,
                localesMissing, localeUnused, normReport, ((IBmObject)config).bmGetFqn());
        }
        if (target.topLevel)
        {
            return new CreateTopObject(session).createTopLevel(new TopLevelRequest(project, config, projectName, target, normFqn,
                props, synonyms, localesMissing, localeUnused, typeSpecific, normReport));
        }
        return new CreateMetadataMember(session).createMember(project, projectName, target, normFqn, props, synonyms,
            localesMissing, localeUnused, normReport);
    }

    private static Supplier<String> unresolvedCreation(MetadataScope scope,
        String normFqn, String fqn)
    {
        String wrongKind = CreateMetadataService.unsupportedChildKindRefusal(scope, normFqn);
        if (wrongKind != null)
        {
            return () -> wrongKind;
        }
        String hint = scope.addressingHint(normFqn);
        return () -> CreateMetadataService.createTargetNotFound(fqn, hint);
    }

    private String validateCreateTarget(ResolvedProject ctx, CreateTarget target, String normFqn, Props props)
    {
        IProject project = ctx.project;
        Configuration config = ctx.config;
        EClass createClass = target.topLevel
            ? CreationModel.resolveCollectionElementType(config, target.configFeatureName) : target.elementType;
        String compatibilityError = CreationCompatibility.paletteColorCompatibilityError(createClass, config);
        if (compatibilityError != null)
        {
            return compatibilityError;
        }
        if (props.templateType != null
            && (createClass == null || !MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(createClass)))
        {
            return ToolResult.error("templateType applies only to a CommonTemplate or an owned Template; " //$NON-NLS-1$
                + "use create_metadata with a template FQN.").toJson(); //$NON-NLS-1$
        }
        String mainSchemaError = CreationPropertyTargets.prepareMainSchema(target.owner, createClass, normFqn, props, project,
            CreationModel.projectVersion(project));
        if (mainSchemaError != null)
        {
            return mainSchemaError;
        }
        if (!CreationNames.isValidIdentifier(target.childName))
        {
            return CreationNames.invalidNameError(target.childName);
        }
        return null;
    }
}
