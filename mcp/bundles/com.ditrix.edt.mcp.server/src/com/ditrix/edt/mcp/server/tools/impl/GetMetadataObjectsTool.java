/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress.Kind;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com.ditrix.edt.mcp.server.utils.ExecutingToolCall;
import com.ditrix.edt.mcp.server.utils.ReferenceSearchBound;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTextSearch;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;

/**
 * Tool to get list of metadata objects from 1C configuration.
 * Returns Name, Synonym, Type for each metadata object.
 */
public class GetMetadataObjectsTool implements IMcpTool
{
    public static final String NAME = "get_metadata_objects"; //$NON-NLS-1$
    
    /** Special metadata type that lists every configuration collection. */
    private static final String TYPE_ALL = "all"; //$NON-NLS-1$

    /** The two categories only an EXTERNAL-OBJECTS project can answer (issue #309). */
    private static final String TYPE_EXTERNAL_DATA_PROCESSORS = "externaldataprocessors"; //$NON-NLS-1$
    private static final String TYPE_EXTERNAL_REPORTS = "externalreports"; //$NON-NLS-1$

    /** The English singular type token behind {@link #TYPE_EXTERNAL_DATA_PROCESSORS}. */
    private static final String TOKEN_EXTERNAL_DATA_PROCESSOR = "ExternalDataProcessor"; //$NON-NLS-1$
    /** The English singular type token behind {@link #TYPE_EXTERNAL_REPORTS}. */
    private static final String TOKEN_EXTERNAL_REPORT = "ExternalReport"; //$NON-NLS-1$


    private static final String LIMIT = "limit"; //$NON-NLS-1$

    /** Paging: how many matching objects to skip before the first row of this page. */
    private static final String OFFSET = "offset"; //$NON-NLS-1$

    private static final String NAME_FILTER = "nameFilter"; //$NON-NLS-1$
    private static final String TEXT_FILTER = "textFilter"; //$NON-NLS-1$

    /** The two deliberately separate filtering contracts exposed by this tool. */
    enum FilterMode
    {
        NAME,
        PREFIX,
        TEXT
    }

    @Override
    public String getName()
    {
        return NAME;
    }
    
    @Override
    public String getDescription()
    {
        return "Discover metadata objects available in a 1C configuration. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_metadata_objects')."; //$NON-NLS-1$
    }
    
    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project name (required)", true) //$NON-NLS-1$
            .stringProperty("metadataType", //$NON-NLS-1$
                "Type filter (case-insensitive), default 'all'. Accepts 'all' or any standard metadata " + //$NON-NLS-1$
                "type name (the FQN token), English or Russian, singular or plural ('ScheduledJob', " + //$NON-NLS-1$
                "'httpServices', '\u041E\u0431\u0449\u0430\u044F\u0424\u043E\u0440\u043C\u0430', " + //$NON-NLS-1$
                "'\u041E\u0431\u0449\u0438\u0435\u0424\u043E\u0440\u043C\u044B'). Single value only - not an array. " + //$NON-NLS-1$
                "In an EXTERNAL-OBJECTS project the vocabulary is " + //$NON-NLS-1$
                "all / externalDataProcessors / externalReports instead - that project holds its " + //$NON-NLS-1$
                "own roots, not a configuration.") //$NON-NLS-1$
            .stringProperty(NAME_FILTER,
                "Case-insensitive substring matched against Name only (not Synonym)") //$NON-NLS-1$
            .stringProperty(TEXT_FILTER,
                "Case-insensitive Name or localized Synonym. Combine with nameFilter only in searchMembers mode.")
            .enumProperty("nameMatch", "Match nameFilter as a substring (default) or prefix", "contains", "prefix")
            .enumProperty("origin", "Filter by owner origin (default all)", TYPE_ALL, "own", "adopted")
            .booleanProperty("searchMembers",
                "Search names, comments, synonyms and form titles by textFilter. Optional nameFilter narrows owners. All languages unless specified.")
            .booleanProperty("includeFormItems",
                "With searchMembers, open form models for titles and items (default true). Set false for faster metadata-only searches.")
            .integerProperty(LIMIT,
                "Max rows (default from preferences: 100, max 1000)") //$NON-NLS-1$
            .integerProperty(OFFSET,
                "Skip this many matching objects - the next page; default 0") //$NON-NLS-1$
            .stringProperty("language", //$NON-NLS-1$
                "Synonym language code, e.g. 'en'/'ru' (default: configuration default)") //$NON-NLS-1$
            .build();
    }
    
    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.MARKDOWN;
    }
    
    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        if (projectName != null && !projectName.isEmpty())
        {
            return "metadata-" + projectName.toLowerCase(Locale.ROOT) + ".md"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return "metadata-objects.md"; //$NON-NLS-1$
    }
    
    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String metadataType = JsonUtils.extractStringArgument(params, "metadataType"); //$NON-NLS-1$
        String nameFilter = JsonUtils.extractStringArgument(params, NAME_FILTER);
        String textFilter = JsonUtils.extractStringArgument(params, TEXT_FILTER);
        String language = JsonUtils.extractStringArgument(params, "language"); //$NON-NLS-1$

        // Validate required parameter
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }

        boolean members = JsonUtils.extractBooleanArgument(params, "searchMembers", false);
        boolean includeFormItems = JsonUtils.extractBooleanArgument(params, "includeFormItems", true);
        if (!members && params.containsKey("includeFormItems"))
        {
            return ToolResult.error("includeFormItems requires searchMembers=true and a nonblank textFilter."
                + " Omit includeFormItems for an object listing.").toJson();
        }
        if (!members && hasFilter(nameFilter) && hasFilter(textFilter))
        {
            return ToolResult.error("Use either nameFilter or textFilter, not both. Received " //$NON-NLS-1$
                + "nameFilter='" + nameFilter + "' and " //$NON-NLS-1$ //$NON-NLS-2$
                + "textFilter='" + textFilter + "'. " //$NON-NLS-1$ //$NON-NLS-2$
                + "nameFilter matches only the programmatic Name; textFilter matches Name or " //$NON-NLS-1$
                + "Synonym in the effective language selected by language.").toJson(); //$NON-NLS-1$
        }

        String nameMatch = JsonUtils.extractStringArgument(params, "nameMatch");
        String origin = JsonUtils.extractStringArgument(params, "origin");
        boolean prefix = "prefix".equals(nameMatch);
        if (nameMatch != null && !prefix && !"contains".equals(nameMatch))
        {
            return ToolResult.error("Unknown nameMatch '" + nameMatch + "'. Use contains or prefix.").toJson();
        }
        if (prefix && !hasFilter(nameFilter))
        {
            return ToolResult.error("nameMatch=prefix requires nameFilter. Supply a Name prefix.").toJson();
        }
        if (origin != null && !List.of(TYPE_ALL, "own", "adopted").contains(origin))
        {
            return ToolResult.error("Unknown origin '" + origin + "'. Use all, own or adopted.").toJson();
        }
        if (members && (textFilter == null || textFilter.isBlank()))
        {
            return ToolResult.error("searchMembers=true requires a nonblank textFilter. Pass the text to find.").toJson();
        }

        // Set defaults
        if (metadataType == null || metadataType.isEmpty())
        {
            metadataType = TYPE_ALL;
        }
        // Note: language will be resolved from configuration default if null/empty

        int defaultLimit = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, LIMIT, 100);
        int limit = JsonUtils.extractIntArgument(params, LIMIT, defaultLimit);
        limit = Pagination.clampLimit(limit, 1000);
        final int offset = Math.max(0, JsonUtils.extractIntArgument(params, OFFSET, 0));

        final String mdType = metadataType;
        final boolean useTextFilter = !members && hasFilter(textFilter);
        final String filter = useTextFilter ? textFilter : nameFilter;
        final FilterMode filterMode = useTextFilter ? FilterMode.TEXT : prefix ? FilterMode.PREFIX : FilterMode.NAME;
        final int maxResults = limit;
        final String lang = language; // null means use config default

        // The NPE EDT raises while it restarts the project context (after clean_project or a
        // reload) is recognised and retried once by dispatchReadTool; the mapping below handles
        // every other failure. NOT e.getMessage(): an NPE has none, so the caller would be handed
        // "Unknown error" - PlatformFailures walks the cause chain and any IStatus children for
        // something that names the failure.
        return ReadToolExecution.dispatchReadToolOnCaller(projectName, "Error getting metadata objects",
            () -> {
                PageWindow page = new PageWindow(offset, maxResults, origin, null);
                int through = members ? (int)Math.min(Integer.MAX_VALUE, (long)offset + maxResults) : Integer.MAX_VALUE;
                page.bound = scanBound(through);
                if (members)
                {
                    page.search = new MetadataTextSearch(textFilter, lang, includeFormItems, page::stopped);
                }
                return ReadToolExecution.read(projectName, NAME,
                    () -> getMetadataObjectsInternal(projectName, mdType, filter, filterMode, page, lang));
            },
            e -> ToolResult.error(
                "Could not list metadata objects: " + PlatformFailures.describe(e) //$NON-NLS-1$
                + ". If this followed a clean_project or a project reload, EDT may still be " //$NON-NLS-1$
                + "restarting the project context - retry once it reports ready.").toJson()); //$NON-NLS-1$
    }
    
    ReferenceSearchBound scanBound(int limit)
    {
        return ReferenceSearchBound.of(limit, 10_000L, System::nanoTime, ExecutingToolCall.captureCancellation());
    }

    /**
     * Reads metadata under the caller's BM boundary.
     */
    private String getMetadataObjectsInternal(String projectName, String metadataType,
        String filter, FilterMode filterMode, PageWindow page, String language)
    {
        // Resolve the project and its configuration
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveMetadataRoot(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        IProject project = resolved.project();
        Configuration config = resolved.configuration();
        MetadataScope scope = resolved.scope();

        // Determine language CODE for synonyms (the synonym map is keyed by code,
        // e.g. "ru"/"en", not by the Language object's name). May be null when the
        // project declares no languages; getSynonymForLanguage tolerates that.
        String effectiveLanguage = scope.resolveLanguageCode(language);

        // An EXTERNAL-OBJECTS project answers about its OWN roots. Its "configuration" is the
        // linked BASE one, so listing that here answered with a different project's objects
        // (issue #309): the external data processors / reports the caller asked for were absent
        // and unrelated configuration objects took their place.
        if (scope.isExternalObjects())
        {
            return externalObjectsOutput(projectName, scope, metadataType, filter, filterMode,
                page, effectiveLanguage);
        }

        // Normalize the caller's bilingual type spelling to the canonical English FQN token.
        String normalizedType = normalizeMetadataType(metadataType);
        if (normalizedType == null)
        {
            String standalone = standaloneTypeRefusal(scope, metadataType);
            if (standalone != null)
            {
                return standalone;
            }
            return unknownMetadataType(metadataType);
        }

        // An object's ORIGIN (core vs extension-adopted vs extension-own) is only
        // meaningful for an EXTENSION project, where adopted base objects are listed
        // alongside the extension's own. Resolve the project type once and surface an
        // Origin column only then; a base configuration keeps its original columns.
        String moduleScope = ExtensionOriginUtils.moduleScope(project);

        page.extension = !moduleScope.isEmpty();
        int total = collectConfiguration(config, normalizedType, page, filter, filterMode, effectiveLanguage);
        confirmModuleFiles(page.rows, path -> project.getFile(path).exists());

        // Show the caller's original filter spelling in the Filter line.
        return formatOutput(projectName, page, total, effectiveLanguage, metadataType,
            !moduleScope.isEmpty(), false, moduleScope);
    }

    /**
     * Collects one PAGE of a configuration listing - every collection for {@code all}, one for a
     * type - and returns how many objects match in total, across every page.
     *
     * <p>Package-private so the cost of a listing can be pinned without a workbench (issue #932).</p>
     *
     * @param config the configuration
     * @param normalizedType {@link #TYPE_ALL} or a canonical English singular type token
     * @param page the window to fill
     * @param filter the caller's substring, or {@code null}
     * @param filterMode whether the substring matches Name only or Name / effective Synonym
     * @param language the resolved synonym language code (may be {@code null})
     * @return the number of matching objects
     */
    int collectConfiguration(Configuration config, String normalizedType, PageWindow page,
        String filter, FilterMode filterMode, String language)
    {
        if (!TYPE_ALL.equals(normalizedType))
        {
            return collectMetadataObjects(config, MetadataTypeUtils.resolve(normalizedType), page,
                filter, filterMode, language);
        }
        int total = 0;
        for (MetadataTypeUtils.MetadataTypeInfo info : MetadataTypeUtils.MetadataTypeInfo.values())
        {
            if (page.stopped())
            {
                break;
            }
            if (!info.isStandalone())
            {
                total += collectMetadataObjects(config, info, page, filter, filterMode, language);
            }
        }
        return total;
    }

    /**
     * Lists the OWN root objects of an external-objects project: its external data processors
     * and reports, which are standalone BM top objects rather than entries in a Configuration
     * collection (issue #309).
     *
     * <p>A configuration category (catalogs, documents, ...) asked of such a project is refused
     * with the reason, not answered with the linked base configuration's objects: the caller
     * asked about THIS project, and quietly answering about another one is what made the bug
     * invisible.</p>
     *
     * @param projectName the project the caller named
     * @param scope the external-objects resolution root
     * @param metadataType the caller's raw type filter
     * @param filter the caller's case-insensitive substring, or {@code null}
     * @param filterMode whether the substring matches Name only or Name / effective Synonym
     * @param page the window to fill
     * @param language the resolved synonym language code (may be {@code null})
     * @return the Markdown listing, or a JSON error for a type this project cannot hold
     */
    private String externalObjectsOutput(String projectName, MetadataScope scope, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String metadataType, String filter, FilterMode filterMode, PageWindow page, String language)
    {
        String category = normalizeExternalMetadataType(metadataType);
        if (category == null)
        {
            return ToolResult.error("Unknown metadata type for an external-objects project: " //$NON-NLS-1$
                + metadataType + ". Supported (case-insensitive): all, externalDataProcessors, " //$NON-NLS-1$
                + "externalReports - or the type name itself (ExternalDataProcessor / " //$NON-NLS-1$
                + "ExternalReport, English or Russian)." + scope.addressingHint(metadataType + ".x")) //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }

        int total = 0;
        if (!page.stopped() && (TYPE_ALL.equals(category) || TYPE_EXTERNAL_DATA_PROCESSORS.equals(category)))
        {
            total += collectExternalObjects(scope, TOKEN_EXTERNAL_DATA_PROCESSOR, page,
                filter, filterMode, language);
        }
        if (!page.stopped() && (TYPE_ALL.equals(category) || TYPE_EXTERNAL_REPORTS.equals(category)))
        {
            total += collectExternalObjects(scope, TOKEN_EXTERNAL_REPORT, page, filter,
                filterMode, language);
        }
        // An external-objects project holds no adopted objects, so it has no Origin column.
        confirmModuleFiles(page.rows, path -> scope.project().getFile(path).exists());
        return formatOutput(projectName, page, total, language, metadataType, false, true, "");
    }

    /**
     * The {@link #normalizeMetadataType} twin for an external-objects project: only {@code all}
     * and the two external categories exist there. Accepts the category token and the bilingual
     * type name alike, through the SAME shared resolver.
     *
     * Package-private so it can be unit-tested directly: like {@link #normalizeMetadataType} it
     * touches neither the workbench nor a live model.
     *
     * @param metadataType raw filter value as supplied by the caller
     * @return {@link #TYPE_ALL} / {@link #TYPE_EXTERNAL_DATA_PROCESSORS} /
     *     {@link #TYPE_EXTERNAL_REPORTS}, or {@code null} if not recognized here
     */
    String normalizeExternalMetadataType(String metadataType)
    {
        if (metadataType == null || metadataType.isEmpty())
        {
            return null;
        }
        String lower = metadataType.toLowerCase(Locale.ROOT);
        if (TYPE_ALL.equals(lower) || TYPE_EXTERNAL_DATA_PROCESSORS.equals(lower)
            || TYPE_EXTERNAL_REPORTS.equals(lower))
        {
            return lower;
        }
        MetadataTypeUtils.MetadataTypeInfo info = MetadataTypeUtils.resolve(metadataType);
        if (info == null)
        {
            return null;
        }
        if (TOKEN_EXTERNAL_DATA_PROCESSOR.equals(info.getEnglishSingular()))
        {
            return TYPE_EXTERNAL_DATA_PROCESSORS;
        }
        if (TOKEN_EXTERNAL_REPORT.equals(info.getEnglishSingular()))
        {
            return TYPE_EXTERNAL_REPORTS;
        }
        return null;
    }

    /**
     * Appends the external objects of one TYPE, honouring the selected substring filter.
     */
    private int collectExternalObjects(MetadataScope scope, String typeToken, PageWindow page,
        String filter, FilterMode filterMode, String language)
    {
        return collectPage(scope.objects(typeToken), page, filter, filterMode, language,
            object -> externalRow(object, typeToken));
    }

    /** The row of an external data processor / report: it carries an object module and no manager one. */
    MetadataInfo externalRow(MdObject object, String typeToken)
    {
        return createMetadataInfo(object, typeToken);
    }

    /**
     * The refusal for an external-objects TYPE asked of a project that is not one - the mirror of
     * the check {@link #externalObjectsOutput} makes in the other direction (issue #309).
     *
     * @param scope the project's resolution root
     * @param metadataType the caller's raw type filter
     * @return the ready JSON error, or {@code null} when the value is not a standalone type
     */
    private static String standaloneTypeRefusal(MetadataScope scope, String metadataType)
    {
        MetadataTypeUtils.MetadataTypeInfo info = MetadataTypeUtils.resolve(metadataType);
        if (info == null || !info.isStandalone())
        {
            return null;
        }
        return ToolResult.error("Metadata type '" + info.getEnglishSingular() //$NON-NLS-1$
            + "' is not part of a configuration." //$NON-NLS-1$
            + scope.addressingHint(info.getEnglishSingular() + ".x")).toJson(); //$NON-NLS-1$
    }

    /**
     * Normalizes a configuration {@code metadataType} filter through the shared bilingual
     * resolver. {@code all} is handled first as the one special value; every configuration
     * member resolves to its canonical English singular FQN token. Standalone external objects
     * deliberately return {@code null} so {@link #standaloneTypeRefusal(MetadataScope, String)}
     * can explain the project boundary.
     *
     * <p>Package-private so the string-only normalization can be unit-tested without a live
     * workbench or configuration.</p>
     *
     * @param metadataType raw filter value as supplied by the caller
     * @return {@link #TYPE_ALL}, a canonical English singular type token, or {@code null}
     */
    String normalizeMetadataType(String metadataType)
    {
        if (TYPE_ALL.equalsIgnoreCase(metadataType))
        {
            return TYPE_ALL;
        }

        MetadataTypeUtils.MetadataTypeInfo typeInfo = MetadataTypeUtils.resolve(metadataType);
        if (typeInfo == null || typeInfo.isStandalone())
        {
            return null;
        }
        return typeInfo.getEnglishSingular();
    }

    /** Builds the complete configuration-type vocabulary only when an invalid value is reported. */
    private static String unknownMetadataType(String metadataType)
    {
        StringBuilder acceptedTypes = new StringBuilder();
        for (MetadataTypeUtils.MetadataTypeInfo info : MetadataTypeUtils.MetadataTypeInfo.values())
        {
            if (!info.isStandalone())
            {
                if (acceptedTypes.length() > 0)
                {
                    acceptedTypes.append(", "); //$NON-NLS-1$
                }
                acceptedTypes.append(info.getEnglishSingular());
            }
        }

        return ToolResult.error("Unknown metadata type: " + metadataType + ". Accepted values are " //$NON-NLS-1$ //$NON-NLS-2$
            + "'all' or any standard configuration metadata type name (case-insensitive). Each type " //$NON-NLS-1$
            + "below is accepted in English or Russian, singular or plural. Configuration metadata types: " //$NON-NLS-1$
            + acceptedTypes
            + ". See get_tool_guide('get_metadata_objects') for the full parameter list.").toJson(); //$NON-NLS-1$
    }

    /**
     * Formats the output as markdown.
     */
    private String formatOutput(String projectName, PageWindow page, int total, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String language, String metadataType, boolean isExtensionProject, boolean externalObjects, String scope)
    {
        StringBuilder sb = new StringBuilder();
        List<MetadataInfo> objects = page.rows;

        // The heading names WHAT was listed: an external-objects project holds no configuration,
        // and calling its roots "Configuration Metadata" is the same confusion issue #309 was.
        sb.append(externalObjects ? "## External Objects: " : "## Configuration Metadata: ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(projectName).append("\n\n"); //$NON-NLS-1$

        int shown = objects.size();
        boolean members = page.search != null;

        if (!TYPE_ALL.equalsIgnoreCase(metadataType))
        {
            sb.append("**Filter:** ").append(metadataType).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean incomplete = page.bound.isStopped() || (members && page.search.unavailableCount() > 0);
        if (incomplete)
        {
            String reason = switch (page.bound.stopReason())
            {
                case LIMIT -> "page limit reached";
                case TIME_BUDGET -> "time budget exhausted";
                case CANCELLED -> "cancelled";
                case NONE -> "some models could not be searched";
            };
            sb.append("**Incomplete:** ").append(reason).append(". ").append(page.checked)
                .append(" top-level objects fully checked");
            if (members)
            {
                sb.append(". Form models opened: ").append(page.search.openedForms());
            }
            sb.append(". The total is unknown. Narrow with metadataType or nameFilter");
            if (members)
            {
                sb.append(", or set includeFormItems=false to skip form contents");
            }
            sb.append(".\n");
        }
        if (members && page.search.unavailableObjects() > 0)
        {
            sb.append("**Incomplete:** unavailable or cyclic metadata references: ")
                .append(page.search.unavailableObjects()).append('\n');
        }
        if (members && page.search.unavailableForms() > 0)
        {
            sb.append("**Incomplete:** unavailable form models: ").append(page.search.unavailableForms()).append('\n');
        }
        sb.append(incomplete ? "**Found so far:** " : "**Total:** ").append(total).append(members ? " matches" : " objects");
        if (isExtensionProject)
        {
            sb.append(" (adopted ").append(page.adopted).append(", own ").append(total - page.adopted).append(')');
        }
        int noticeStart = sb.length();
        sb.append("\n\n"); //$NON-NLS-1$

        if (incomplete && shown == 0)
        {
            return sb.append("No rows at offset=").append(page.offset)
                .append(" in the part scanned. Retry a narrower search at offset=0.\n").toString();
        }
        if (total == 0)
        {
            sb.append(members ? "No metadata matches found.\n" : "No metadata objects found.\n"); //$NON-NLS-1$
            return sb.toString();
        }
        if (shown == 0)
        {
            sb.append("No rows on this page: offset=").append(page.offset) //$NON-NLS-1$
                .append(" is past the last of the ").append(total) //$NON-NLS-1$
                .append(" matching objects. The first page is offset=0.\n"); //$NON-NLS-1$
            return sb.toString();
        }

        // Table header. Cells are escaped by MarkdownUtils.tableRow, so a
        // synonym or comment containing '|' cannot break the table. The Origin
        // column is appended only for an extension project (see isExtensionProject).
        if (!members)
        {
            sb.append(scope);
        }
        if (members)
        {
            sb.append(MarkdownUtils.tableHeader("FQN", "Matched field"));
        }
        else if (isExtensionProject)
        {
            sb.append(MarkdownUtils.tableHeader(
                "Name", "Synonym", "Comment", "Type", "ObjectModule", "ManagerModule", "Origin")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        }
        else
        {
            sb.append(MarkdownUtils.tableHeader(
                "Name", "Synonym", "Comment", "Type", "ObjectModule", "ManagerModule")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        }

        // Table rows: the window already holds at most `limit` of them.
        int printed = 0;
        for (MetadataInfo info : objects)
        {
            String row = members ? MarkdownUtils.tableRow(info.name, info.type)
                : formatObjectRow(info, language, isExtensionProject);
            if (!Pagination.appendRow(sb, row))
            {
                if (printed == 0)
                {
                    return ToolResult.error("Metadata row at offset=" + page.offset
                        + " exceeds the output budget. Use a narrower filter or searchMembers=true.").toJson();
                }
                break;
            }
            printed++;
        }

        return sb.insert(noticeStart, Pagination.pageNotice(page.offset, printed, total, !incomplete)).toString();
    }

    /**
     * Formats a single metadata object as one markdown table row.
     */
    private String formatObjectRow(MetadataInfo info, String language, boolean isExtensionProject)
    {
        // Get synonym for the specified language
        String displaySynonym = getSynonymForLanguage(info, language);
        String displayComment = info.comment != null ? info.comment : ""; //$NON-NLS-1$
        String objectModule = info.hasObjectModule ? "Yes" : "-"; //$NON-NLS-1$ //$NON-NLS-2$
        String managerModule = info.hasManagerModule ? "Yes" : "-"; //$NON-NLS-1$ //$NON-NLS-2$

        if (isExtensionProject)
        {
            return MarkdownUtils.tableRow(
                info.name,
                displaySynonym,
                displayComment,
                info.type,
                objectModule,
                managerModule,
                ExtensionOriginUtils.originLabel(info.belonging, true));
        }
        return MarkdownUtils.tableRow(
            info.name,
            displaySynonym,
            displayComment,
            info.type,
            objectModule,
            managerModule);
    }
    
    /**
     * Counts one configuration collection and materializes only rows that can be displayed.
     * Package-private so pure model filtering can be unit-tested without the workbench.
     */
    int collectMetadataObjects(Configuration config, MetadataTypeUtils.MetadataTypeInfo typeInfo,
        List<MetadataInfo> objects, String filter, FilterMode filterMode, int limit,
        String language)
    {
        PageWindow page = new PageWindow(0, limit, objects);
        return collectMetadataObjects(config, typeInfo, page, filter, filterMode, language);
    }

    /** One collection into {@code page}; returns how many of its objects match. */
    int collectMetadataObjects(Configuration config, MetadataTypeUtils.MetadataTypeInfo typeInfo,
        PageWindow page, String filter, FilterMode filterMode, String language)
    {
        if (typeInfo == null || page.stopped())
        {
            return 0;
        }
        String type = typeInfo.getEnglishSingular();
        return collectPage(MetadataTypeUtils.getObjects(config, type), page, filter, filterMode,
            language, object -> createMetadataInfo(object, type));
    }

    /**
     * The one paging rule for every collection this tool lists (issue #932).
     *
     * <p>A configuration collection is a list of references to BM top objects, and reading an
     * element resolves it. Without filters or extension totals, the total is the list's
     * size and only the objects that land on this page are read - a far page ({@code offset} 1900
     * of an ERP role list) does not touch the 1,900 roles before it. With a filter every object
     * has to be read to be matched; matches before the window are only counted.</p>
     *
     * <p>An external-objects project's roots arrive already loaded: EDT's
     * {@code IExternalObjectProject.getExternalObjects} reads every root by id
     * ({@code IBmTransaction.getObjectById}) before it returns, and offers no paged read. There the
     * window shortens the answer, not the read.</p>
     *
     * @param found the collection, may be {@code null}
     * @param page the window to fill
     * @param filter the caller's substring, or {@code null}
     * @param filterMode whether the substring matches Name only or Name / effective Synonym
     * @param language the resolved synonym language code (may be {@code null})
     * @param row builds the row of one object on the page
     * @return how many objects of {@code found} match
     */
    private int collectPage(List<? extends MdObject> found, PageWindow page, String filter,
        FilterMode filterMode, String language, Function<MdObject, MetadataInfo> row)
    {
        if (found == null)
        {
            return 0;
        }
        if (!page.extension && "adopted".equals(page.origin))
        {
            return 0;
        }
        if (page.search == null && !hasFilter(filter) && !page.extension)
        {
            int size = found.size();
            int first = Math.min(page.toSkip, size);
            page.toSkip -= first;
            for (int i = first; i < size && page.hasRoom() && !page.stopped(); i++)
            {
                page.rows.add(row.apply(found.get(i)));
                page.checked++;
            }
            return size;
        }
        int before = page.matches;
        for (int n = 0; n < found.size() && !page.stopped(); n++)
        {
            MdObject object = found.get(n);
            boolean adopted = page.extension && ExtensionServices.isAdopted(object);
            boolean excluded = (adopted && "own".equals(page.origin)) || (!adopted && "adopted".equals(page.origin));
            if (!excluded && matches(object, filter, filterMode, language))
            {
                if (page.search != null)
                {
                    int unavailable = page.search.unavailableCount();
                    page.search.search(object, hit -> page.addHit(hit, adopted));
                    if (unavailable != page.search.unavailableCount())
                    {
                        continue;
                    }
                }
                else if (page.include(adopted))
                {
                    page.rows.add(row.apply(object));
                }
            }
            if (page.bound.isStopped())
            {
                break;
            }
            page.checked++;
        }
        return page.matches - before;
    }

    // ========== Helper methods ==========
    
    private MetadataInfo createMetadataInfo(MdObject mdObject, String type)
    {
        MetadataInfo info = new MetadataInfo();
        info.name = mdObject.getName();
        for (Kind kind : BslModuleAddress.kindsOf(mdObject.eClass()))
        {
            EStructuralFeature feature = BslModuleAddress.ownFeature(mdObject.eClass(), kind);
            if (feature != null && mdObject.eGet(feature, false) != null)
            {
                if (kind == Kind.MANAGER_MODULE)
                {
                    info.hasManagerModule = true;
                }
                else
                {
                    info.bodyKind = kind;
                    info.hasObjectModule = true;
                }
            }
        }
        info.type = type;
        info.comment = mdObject.getComment();
        // ORIGIN discriminator: NATIVE vs ADOPTED. Only meaningful when the owning
        // project is an extension; resolved into a label at format time.
        info.belonging = mdObject.getObjectBelonging();
        
        // Get synonyms - getSynonym() returns EMap<String, String> directly
        EMap<String, String> synonym = mdObject.getSynonym();
        if (synonym != null)
        {
            // Copy all language entries
            for (java.util.Map.Entry<String, String> entry : synonym.entrySet())
            {
                if (entry.getKey() != null && entry.getValue() != null)
                {
                    info.synonyms.put(entry.getKey(), entry.getValue());
                }
            }
        }
        
        return info;
    }
    
    /** One filtering decision shared by configuration and external-object collection. */
    boolean matches(MdObject mdObject, String filter, FilterMode filterMode, String language)
    {
        if (filter == null || filter.isEmpty())
        {
            return true;
        }
        String lowerFilter = filter.toLowerCase(Locale.ROOT);
        String name = mdObject == null ? null : mdObject.getName();
        if (filterMode == FilterMode.PREFIX)
        {
            return name != null && name.toLowerCase(Locale.ROOT).startsWith(lowerFilter);
        }
        if (name != null && name.toLowerCase(Locale.ROOT).contains(lowerFilter))
        {
            return true;
        }
        if (mdObject == null || filterMode != FilterMode.TEXT)
        {
            return false;
        }
        EMap<String, String> synonyms = mdObject.getSynonym();
        String synonym = MetadataLanguageUtils.getSynonymForLanguage(
            synonyms == null ? null : synonyms.map(), language);
        return synonym.toLowerCase(Locale.ROOT).contains(lowerFilter);
    }

    private static boolean hasFilter(String filter)
    {
        return filter != null && !filter.isEmpty();
    }
    
    // Check only this page's module references. EDT can allocate them before the source exists.
    static void confirmModuleFiles(List<MetadataInfo> rows, java.util.function.Predicate<String> exists)
    {
        for (MetadataInfo info : rows)
        {
            info.hasObjectModule = info.hasObjectModule && hasFile(info, info.bodyKind, exists);
            info.hasManagerModule = info.hasManagerModule && hasFile(info, Kind.MANAGER_MODULE, exists);
        }
    }

    private static boolean hasFile(MetadataInfo info, Kind kind, java.util.function.Predicate<String> exists)
    {
        if (info.name == null || info.name.isBlank())
        {
            return false;
        }
        String path = BslModuleAddress.sourcePathOf(List.of(info.type, info.name), kind);
        return path != null && BslModuleFiles.modulePathProblem(path, "fqn") == null
            && exists.test(BslModuleUtils.SOURCE_FOLDER + "/" + path);
    }

    /**
     * Gets synonym for the specified language with fallback.
     */
    private String getSynonymForLanguage(MetadataInfo info, String language)
    {
        // info.synonyms is keyed by language CODE; delegate to the shared resolver.
        return MetadataLanguageUtils.getSynonymForLanguage(info.synonyms, language);
    }
    
    /**
     * One page of a listing: the matching objects to skip first ({@code offset}), the rows the
     * page may hold ({@code limit}), and the rows collected so far. Filled across collections, so
     * an {@code all} page spans type boundaries.
     */
    static final class PageWindow
    {
        final int offset;
        final int limit;
        final List<MetadataInfo> rows;
        int toSkip;
        boolean extension;
        int adopted;
        int matches;
        int checked;
        ReferenceSearchBound bound = ReferenceSearchBound.unbounded();
        String origin;
        MetadataTextSearch search;

        PageWindow(int offset, int limit, String origin, MetadataTextSearch search)
        {
            this(offset, limit);
            this.origin = origin;
            this.search = search;
        }

        boolean stopped()
        {
            return bound.shouldStop(matches);
        }

        boolean include(boolean fromBase)
        {
            matches++;
            bound.recordCollected(matches);
            if (fromBase)
            {
                adopted++;
            }
            if (toSkip > 0)
            {
                toSkip--;
                return false;
            }
            return hasRoom();
        }

        void addHit(MetadataTextSearch.Hit hit, boolean fromBase)
        {
            if (include(fromBase))
            {
                MetadataInfo info = new MetadataInfo();
                info.name = hit.fqn();
                info.type = hit.field();
                rows.add(info);
            }
        }

        PageWindow(int offset, int limit)
        {
            this(offset, limit, new ArrayList<>());
        }

        PageWindow(int offset, int limit, List<MetadataInfo> rows)
        {
            this.offset = Math.max(0, offset);
            this.limit = limit;
            this.rows = rows;
            this.toSkip = this.offset;
        }

        boolean hasRoom()
        {
            return rows.size() < limit;
        }
    }

    /**
     * Holds metadata object information.
     */
    static class MetadataInfo
    {
        String name;
        java.util.Map<String, String> synonyms = new java.util.HashMap<>();
        String comment;
        String type;
        Kind bodyKind;
        boolean hasObjectModule;
        boolean hasManagerModule;
        ObjectBelonging belonging;
    }
}
