/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.details.ControlledMismatches.MismatchPage;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataContent.LazyContent;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates;
import com.ditrix.edt.mcp.server.utils.AdoptedReferenceTargets;
import com.ditrix.edt.mcp.server.utils.AdoptedReferenceTargets.AdopterIndex;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.FormStructurePages;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.XdtoStructureReader;

/** Coordinates batch reads and caps the response after collecting failures. */
public final class MetadataDetailsRead
{
    private MetadataDetailsRead()
    {
    }

    static final String NAME = "get_metadata_details"; //$NON-NLS-1$

    /**
     * How the details render: full or assignable view, the synonym language, the Role matrix offset and the
     * window of a form's elements or of XDTO contents.
     *
     * @param full whether to render the full view
     * @param assignable whether to render the assignable view
     * @param language the requested synonym language, or {@code null}
     * @param roleObjectOffset the 0-based object offset of a Role's rights matrix
     * @param limit the page size, or 0 for the default: as many form elements as fit, {@link Pagination#DEFAULT_LIMIT}
     *            XDTO rows
     * @param offset the page offset
     */
    public record ReadOptions(boolean full, boolean assignable, String language, int roleObjectOffset, int limit,
        int offset)
    {
    }

    /**
     * Reads metadata under the caller's BM boundary.
     */
    public static String getMetadataDetailsInternal(String projectName, List<String> objectFqns, ReadOptions options,
        MismatchPage page)
    {
        ProjectContext project = ProjectContext.of(projectName);
        if (!project.exists())
        {
            return ToolResult.error(ProjectContext.notFoundMessage(projectName)).toJson();
        }
        ReadSetup setup = ReadToolExecution.readModel(project.project(), NAME,
            model -> prepareRead(projectName, options, model));
        if (setup.error() != null) { return setup.error(); }
        RenderContext ctx = setup.context();
        if (page != null)
        {
            if (!ctx.isExtensionProject)
            {
                return ToolResult.error("controlledMismatches:true requires an extension project. '"
                    + projectName + "' is not an extension; select one with list_projects.").toJson();
            }
            return BmTransactions.read(ctx.bmModel, NAME, (tx, monitor) -> {
                var version = ProjectContext.platformVersion(ctx.project);
                return ControlledMismatches.renderControlledMismatches(ctx.scope, objectFqns, page,
                    object -> object instanceof Configuration
                        ? AdoptedPropertyStates.stateRows(ctx.project, object)
                        : ControlledMetadataProperties.differences(ctx.project, object, version));
            });
        }
        if (!ctx.isExtensionProject && !ctx.scope.isExternalObjects() && !ctx.assignable)
        {
            ctx.dependencies = ProjectStateChecker.determineSearchDependencies(ctx.project);
        }
        return readAll(projectName, objectFqns, ctx);
    }

    /** Renders every address of the call into one answer under the size cap. */
    static String readAll(String projectName, List<String> objectFqns, RenderContext ctx)
    {
        String head = "# Metadata Details: " + projectName + "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
        // What a form has when it is asked for alone: its pages are split by it in every call.
        int alone = OutputSizeGuard.MAX_CONTENT_CHARS - head.length() - MetadataDetailsView.SECTION_SEPARATOR.length();
        List<String[]> failures = new ArrayList<>();
        List<DetailsAnswer.Part> parts = new ArrayList<>();
        AdopterIndex adopters = ctx.dependencies == null ? null
            : AdoptedReferenceTargets.indexForDetails(ctx.dependencies, objectFqns);
        for (String fqn : objectFqns)
        {
            parts.add(readPart(fqn, failures, ctx.withFormRoom(alone, alone, adopters)));
        }
        return DetailsAnswer.join(head, parts, failures,
            (fqn, room) -> readPart(fqn, new ArrayList<>(), ctx.withFormRoom(alone,
                room - MetadataDetailsView.SECTION_SEPARATOR.length(), adopters)));
    }

    private static DetailsAnswer.Part readPart(String fqn, List<String[]> failures, RenderContext ctx)
    {
        StringBuilder sb = new StringBuilder();
        String readAddress = processFqnWithReadAddress(fqn, sb, failures, ctx);
        return new DetailsAnswer.Part(fqn, sb.toString(), readAddress,
            !ctx.assignable && DetailsAnswer.isPagedAddress(fqn));
    }

    /** The generic guard's fqn/modulePath advice does not match this tool's batch-address contract. */
    public static String capDetailsResult(String text, String xdtoReadAddress)
    {
        return OutputSizeGuard.cap(text, OutputSizeGuard.MAX_CONTENT_CHARS, narrowingAdvice(xdtoReadAddress));
    }

    static String narrowingAdvice(String xdtoReadAddress)
    {
        String advice = "request fewer addresses in 'objectFqns'; for XDTO, lower 'limit' and retry " //$NON-NLS-1$
            + "the same 'offset' before advancing. Read a type's properties or enumerations separately"; //$NON-NLS-1$
        if (xdtoReadAddress != null)
        {
            advice += " with " + XdtoStructureReader.readArguments(xdtoReadAddress) //$NON-NLS-1$
                + " (keep projectName; adjust limit/offset)."; //$NON-NLS-1$
        }
        else
        {
            advice += "."; //$NON-NLS-1$
        }
        return advice;
    }

    private static record ReadSetup(RenderContext context, String error) { }

    private static ReadSetup prepareRead(String projectName, ReadOptions options, IBmModel bmModel)
    {
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveMetadataRoot(projectName);
        if (!resolved.ok())
        {
            return new ReadSetup(null, resolved.errorJson());
        }
        IProject project = resolved.project();

        // Synonyms use language codes; an external-object scope supplies its own default.
        String effectiveLanguage = resolved.scope().resolveLanguageCode(options.language());

        // An object's ORIGIN (core vs extension-adopted vs extension-own) is resolved
        // against the project type, computed once for the whole request.
        boolean isExtensionProject = ExtensionOriginUtils.isExtensionProject(project);

        return new ReadSetup(new RenderContext(project, resolved.scope(), bmModel, effectiveLanguage,
            options.full(), options.assignable(), isExtensionProject, options.roleObjectOffset(), options.limit(),
            options.offset()), null);
    }

    /** Render one FQN inside BM; lazy materialization completes before opening the read task. */
    public static void processFqn(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx)
    {
        processFqnWithReadAddress(fqn, sb, failures, ctx);
    }

    /** Also detaches an exact XDTO follow-up address for the final output guard. */
    public static String processFqnWithReadAddress(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx)
    {
        if (ctx.bmModel == null)
        {
            processFqnRead(fqn, sb, failures, ctx, new LazyContent(null, null, null, null));
            return null;
        }
        LazyContent content = MetadataContent.prepareContent(fqn, ctx);
        BmTransactions.read(ctx.bmModel, NAME, (tx, monitor) -> {
            processFqnRead(fqn, sb, failures, ctx, content);
            return null;
        });
        return content.xdtoReadAddress();
    }

    private static void processFqnRead(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        LazyContent content)
    {
        try
        {
            MetadataDetailsView.processFqnReadUnguarded(fqn, sb, failures, ctx, content);
        }
        catch (MetadataNodeResolver.AmbiguousAddressException e)
        {
            // A form of an external data source Table / Cube resolves its owner by a unique address; two
            // owners differing only in case are a normal tool error, never an escaping exception (#1149).
            failures.add(new String[] { fqn, e.getMessage() });
        }
    }

    /** Per-request scope, captured BM model and detached rendering options. */
    public static final class RenderContext
    {
        /** Workspace project used to obtain the form edit/read scaffold. */
        final IProject project;
        /** The ROOT an FQN resolves against: the configuration, or an external-objects project's roots. */
        final MetadataScope scope;
        final IBmModel bmModel;
        final String effectiveLanguage;
        final boolean full;
        final boolean assignable;
        final boolean isExtensionProject;
        /** 0-based object offset for a Role FQN's paginated rights matrix (ignored in {@code full} mode). */
        final int roleObjectOffset;

        /** The page size of a form's elements or of XDTO contents; 0 for the default. */
        final int limit;
        final int offset;
        /** The characters a form's document has alone in an answer, and in this one. */
        ProjectStateChecker.SearchDependenciesResult dependencies;
        AdopterIndex adopters;
        private int formPageChars = OutputSizeGuard.MAX_CONTENT_CHARS;
        private int formRoom = OutputSizeGuard.MAX_CONTENT_CHARS;

        public RenderContext(IProject project, MetadataScope scope, IBmModel bmModel, // NOSONAR established render contract
            String effectiveLanguage, boolean full, boolean assignable, boolean isExtensionProject,
            int roleObjectOffset)
        {
            this(project, scope, bmModel, effectiveLanguage, full, assignable, isExtensionProject,
                roleObjectOffset, 0, 0);
        }

        public RenderContext(IProject project, MetadataScope scope, IBmModel bmModel, // NOSONAR established render contract
            String effectiveLanguage, boolean full, boolean assignable, boolean isExtensionProject,
            int roleObjectOffset, int limit, int offset)
        {
            this.project = project;
            this.scope = scope;
            this.bmModel = bmModel;
            this.effectiveLanguage = effectiveLanguage;
            this.full = full;
            this.assignable = assignable;
            this.isExtensionProject = isExtensionProject;
            this.roleObjectOffset = roleObjectOffset;
            this.limit = limit;
            this.offset = offset;
        }

        /** The same request with the characters a form may take. */
        RenderContext withFormRoom(int pageChars, int room, AdopterIndex index)
        {
            RenderContext copy = new RenderContext(project, scope, bmModel, effectiveLanguage, full, assignable,
                isExtensionProject, roleObjectOffset, limit, offset);
            copy.adopters = index;
            copy.formPageChars = pageChars;
            copy.formRoom = room;
            return copy;
        }

        FormStructurePages.Page formPage()
        {
            return new FormStructurePages.Page(limit == 0 ? 0 : Pagination.clampLimit(limit, Pagination.MAX_LIMIT),
                Math.max(0, offset), formPageChars, formRoom);
        }
    }
}
