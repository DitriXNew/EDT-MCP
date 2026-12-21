/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.bp.scheme.model.GraphicalScheme;
import com._1c.g5.v8.dt.bp.scheme.model.GraphicalSchemeConnection;
import com._1c.g5.v8.dt.bp.scheme.model.GraphicalSchemeFigure;
import com._1c.g5.v8.dt.bp.scheme.model.GraphicalSchemeItem;
import com._1c.g5.v8.dt.bp.scheme.model.GraphicalSchemeItemType;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.md.MdPlugin;
import com._1c.g5.v8.dt.metadata.mdclass.BusinessProcess;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;
import com.ditrix.edt.mcp.server.utils.routemap.RouteMapReader;
import com.ditrix.edt.mcp.server.utils.routemap.RouteMapRequest;
import com.ditrix.edt.mcp.server.utils.routemap.RouteMapWriter;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Reads and replaces the separate BM top object behind BusinessProcess.flowchart. */
public class BusinessProcessRouteMapTool extends AbstractMetadataWriteTool
{
    private static final String REPLACE = "replace"; //$NON-NLS-1$
    private static final String REMOVE = "remove"; //$NON-NLS-1$
    private static final String POINTS = "points"; //$NON-NLS-1$
    private static final String CONNECTIONS = "connections"; //$NON-NLS-1$
    private static final String LANGUAGE = "language"; //$NON-NLS-1$
    private static final String ROUTE_MAP_FQN = "routeMapFqn"; //$NON-NLS-1$
    private static final String PERSISTED = "persisted"; //$NON-NLS-1$
    private static final String REFRESH_THE_PROJECT_AND_RETRY = "'. Refresh the project and retry."; //$NON-NLS-1$

    public static final String NAME = "business_process_route_map";

    // Items stay open: RouteMapRequest refuses deferred and unknown keys with its own message; the
    // point type and the ports keep the reader's tailored refusals, so they carry no enum or bounds.
    private static final String POINTS_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
        + "\"name\":{\"type\":\"string\"},\"type\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},"
        + "\"x\":{\"type\":\"integer\"},\"y\":{\"type\":\"integer\"},\"width\":{\"type\":\"integer\"},"
        + "\"height\":{\"type\":\"integer\"},\"taskDescription\":{\"type\":\"string\"},"
        + "\"group\":{\"type\":\"boolean\"}},\"required\":[\"name\",\"type\"]}}";

    private static final String CONNECTIONS_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{"
        + "\"from\":{\"type\":\"string\"},\"to\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},"
        + "\"title\":{\"type\":\"string\"},\"fromPort\":{\"type\":\"integer\"},\"toPort\":{\"type\":\"integer\"},"
        + "\"branch\":{\"type\":\"string\",\"enum\":[\"true\",\"false\"]}},\"required\":[\"from\",\"to\"]}}";

    @FunctionalInterface
    interface ConsentRequester
    {
        ConsentDecision request(String tool, ConsentPreview preview);
    }

    private final ConsentRequester consent;

    public BusinessProcessRouteMapTool()
    {
        this((tool, preview) -> DestructiveConsentGate.getInstance().requireConsent(tool, preview));
    }

    BusinessProcessRouteMapTool(ConsentRequester consent)
    {
        this.consent = consent;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Read, replace or remove a BusinessProcess route map. Call action='get' before replacing; "
            + "replace discards all existing items, preserving point identity only for same-named points. "
            + "Replacing a non-empty map and removing an existing map require destructive consent. "
            + "Full parameters and examples: call get_tool_guide('business_process_route_map').";
    }

    @Override
    public ToolAnnotations getAnnotations()
    {
        return ToolAnnotationClassifier.classify(NAME);
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME, "EDT project name.", true)
            .stringProperty("fqn", "BusinessProcess.Name; only the TYPE token may be Russian/English; "
                + "the object name is a programmatic identifier, not a synonym.", true)
            .enumProperty(McpKeys.ACTION, "Operation; replace needs points and connections, even when empty.",
                true, "get", REPLACE, REMOVE)
            .property(POINTS, "Replacement points: {name,type,title?,x?,y?,width?,height?,"
                + "taskDescription?,group?}; omitted sizes use platform defaults.", POINTS_SCHEMA)
            .property(CONNECTIONS, "Replacement connections: {from,to,name?,title?,fromPort?,"
                + "toPort?,branch?}; Condition sources require branch='true' or 'false'.", CONNECTIONS_SCHEMA)
            .stringProperty(LANGUAGE, "Configuration language code for point and connection titles.")
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        JsonObject schema = JsonParser.parseString(WrittenObjectMarkers.declareOutput(JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether the operation succeeded.", true)
            .stringProperty("error", "Actionable refusal on failure.")
            .stringProperty(McpKeys.MESSAGE, "Operation and validation status.")
            .enumProperty(McpKeys.ACTION, "Requested operation.", "get", REPLACE, REMOVE)
            .stringProperty("fqn", "Canonical BusinessProcess FQN.")
            .stringProperty(ROUTE_MAP_FQN, "External-property BM top-object FQN.")
            .stringProperty("file", "Route-map path from EDT's project filesystem service.")
            .booleanProperty("routeMapExists", "Whether the route-map top object exists.")
            .objectProperty("defaults", "Platform sizes per kind [width,height] and default ports.")
            .stringProperty(LANGUAGE, "Resolved title language code, when configured.")
            .booleanProperty(PERSISTED, "Whether replacement export was submitted or removal was confirmed on disk.")
            .stringArrayProperty("writtenProjects", "Projects written by this call."))
            .build()).getAsJsonObject();
        for (String key : List.of(POINTS, CONNECTIONS))
        {
            JsonObject union = JsonParser.parseString("{\"oneOf\":[{\"type\":\"integer\"},"
                + "{\"type\":\"array\",\"items\":{\"type\":\"object\"}}]}").getAsJsonObject();
            union.addProperty("description", "Items for get; written count for replace; discarded count for remove.");
            schema.getAsJsonObject("properties").add(key, union);
        }
        return GsonProvider.toJson(schema);
    }

    private record Inputs(String projectName, String fqn, String action, String language, RouteMapRequest request) { }

    private static Inputs inputs(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String fqn = JsonUtils.extractStringArgument(params, "fqn");
        String action = JsonUtils.extractStringArgument(params, McpKeys.ACTION);
        String points = JsonUtils.extractStringArgument(params, POINTS);
        String connections = JsonUtils.extractStringArgument(params, CONNECTIONS);
        String language = JsonUtils.extractStringArgument(params, LANGUAGE);
        String required = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME, "fqn", McpKeys.ACTION);
        if (required != null)
        {
            throw Refusals.argument(JsonParser.parseString(required).getAsJsonObject()
                .get("error").getAsString());
        }
        if (!List.of("get", REPLACE, REMOVE).contains(action))
        {
            throw Refusals.argument("Unknown action '" + action + "'. Use get, replace or remove.");
        }
        return validateReplacementInputs(projectName, fqn, action, points, connections, language);
    }

    private static Inputs validateReplacementInputs(String projectName, String fqn, String action,
        String points, String connections, String language)
    {
        if (!action.equals(REPLACE) && (points != null || connections != null))
        {
            throw Refusals.argument("Action '" + action + "' does not accept points or connections. "
                + "Use action='replace' to write a route map.");
        }
        return new Inputs(projectName, MetadataTypeUtils.normalizeFqn(fqn), action, language,
            action.equals(REPLACE) ? RouteMapRequest.parse(points, connections) : null);
    }

    @Override
    protected String beforeUiThreadOrError(Map<String, String> params)
    {
        try
        {
            inputs(params);
            return null;
        }
        catch (IllegalArgumentException e)
        {
            return e.getMessage();
        }
    }

    private record Snapshot(long ownerId, String ownerFqn, String schemeFqn, String file,
        String language, GraphicalScheme previous, JsonObject result) { }

    @Override
    protected String executeOnUiThread(Map<String, String> params)
    {
        try
        {
            return executeRouteMap(inputs(params));
        }
        catch (RuntimeException e)
        {
            String refusal = Refusals.messageOf(e);
            if (refusal != null)
            {
                Refusals.log("Error in " + getName(), e); //$NON-NLS-1$
                return ToolResult.error(refusal).toJson();
            }
            throw e;
        }
    }

    private String executeRouteMap(Inputs args)
    {
        ProjectContext ctx = resolveProjectAndScope(args.projectName(), args.fqn());
        if (ctx.hasError())
        {
            return ctx.error;
        }
        EdtAccess.Projects plugin = EdtAccess.projects();
        if (plugin == null || plugin.getBmModelManager() == null || plugin.getTopObjectFqnGenerator() == null
            || MdPlugin.getDefault() == null || MdPlugin.getDefault().getInjector() == null)
        {
            return ToolResult.error("EDT route-map services are unavailable. "
                + "Wait for project initialization, then retry.").toJson();
        }
        IBmModel model = BmModelResolver.resolve(ctx.project, plugin.getBmModelManager()).getModel();
        if (model == null)
        {
            return ToolResult.error("BM model unavailable for '" + args.projectName()
                + REFRESH_THE_PROJECT_AND_RETRY).toJson();
        }
        Snapshot snapshot = BmTransactions.read(model, "ReadBusinessProcessRouteMap",
            (tx, pm) -> readSnapshot(tx, ctx, args));
        if (args.action().equals("get"))
        {
            WriteScope.recordNothingQueued();
            return GsonProvider.toJson(snapshot.result());
        }
        MapPreview preview = mapPreview(snapshot.previous());
        return consentAndWrite(args.action(), snapshot.ownerFqn(), preview,
            () -> writeRouteMap(model, ctx, args, snapshot, preview));
    }

    /** The read transaction's body: resolves the owner, its route map and file, and the answer for get. */
    private static Snapshot readSnapshot(IBmTransaction tx, ProjectContext ctx, Inputs args)
    {
        var currentScope = transactionScope(ctx, tx);
        var node = MetadataNodeResolver.resolveExisting(currentScope, args.fqn());
        BusinessProcess owner = requireBusinessProcess(node == null ? null : node.object,
            node != null && node.topLevel, args.fqn());
        requireSupportedOwner(owner);
        if (!args.action().equals("get"))
        {
            String refusal = VendorSupportGuard.refusalForFqn(currentScope, args.fqn(),
                VendorSupportGuard.Intent.MODIFY);
            if (refusal != null)
            {
                throw Refusals.argument(refusal);
            }
        }
        Content content = readContent(tx, owner, EdtAccess.projects().getTopObjectFqnGenerator());
        String schemeFqn = content.fqn();
        var filesystem = MdPlugin.getDefault().getInjector().getInstance(IProjectFileSystemSupportProvider.class)
            .getProjectFileSystemSupport(ctx.project);
        IPath file = filesystem == null ? null
            : filesystem.getPath(owner, MdClassPackage.Literals.BUSINESS_PROCESS__FLOWCHART);
        if (file == null)
        {
            throw Refusals.state("Cannot resolve the route-map file for '" + args.fqn()
                + REFRESH_THE_PROJECT_AND_RETRY);
        }
        GraphicalScheme existing = content.scheme();
        String language = snapshotLanguage(currentScope, args);
        JsonObject result = RouteMapReader.read(existing, language);
        result.addProperty("success", true);
        result.addProperty(McpKeys.ACTION, args.action());
        result.addProperty("fqn", ((IBmObject)owner).bmGetFqn());
        result.addProperty(ROUTE_MAP_FQN, schemeFqn);
        result.addProperty("file", file.toPortableString());
        if (language != null)
        {
            result.addProperty(LANGUAGE, language);
        }
        return new Snapshot(((IBmObject)owner).bmGetId(), ((IBmObject)owner).bmGetFqn(), schemeFqn,
            file.toPortableString(), language,
            existing == null ? null : EcoreUtil.copy(existing), result);
    }

    /** The language code for the answer; a request with titles needs a declared synonym language. */
    private static String snapshotLanguage(MetadataScope currentScope, Inputs args)
    {
        String language = MetadataLanguageUtils.resolveLanguageCode(currentScope.configuration(), args.language());
        if (args.request() != null)
        {
            boolean titles = args.request().points().stream().anyMatch(point -> point.title() != null)
                || args.request().connections().stream().anyMatch(connection -> connection.title() != null);
            if (titles)
            {
                language = MetadataLanguageUtils.resolveSynonymLanguage(currentScope.configuration(), "title", args.language(),
                    "route-map titles");
            }
        }
        return language;
    }

    /** The write after consent: mutates the route map, then exports it, and returns the answer. */
    private static String writeRouteMap(IBmModel model, ProjectContext ctx, Inputs args, Snapshot snapshot,
        MapPreview preview)
    {
        BmTransactions.BmOperation<Void> mutation = (tx, pm) -> mutateRouteMap(tx, ctx, args, snapshot);
        applyMutation(model, args.action(), mutation);
        boolean persisted = false;
        if (args.action().equals(REMOVE))
        {
            // The global commit deletes detached content; there is no scheme left to export.
            // The owner's flowchart reference is transient, so its .mdo is unchanged.
            WriteScope.recordWrite(ctx.project);
        }
        else
        {
            persisted = BmTransactions.forceExportToDisk(ctx.project, snapshot.schemeFqn());
        }
        return writeResult(args.action(), preview, args.request()).put("fqn", snapshot.ownerFqn())
            .put(ROUTE_MAP_FQN, snapshot.schemeFqn()).put("file", snapshot.file())
            .put(PERSISTED, persisted).toJson();
    }

    /** The write transaction's body: removes or replaces the route map read in {@code snapshot}. */
    private static Void mutateRouteMap(IBmTransaction tx, ProjectContext ctx, Inputs args, Snapshot snapshot)
    {
        BusinessProcess owner = requireBusinessProcess((EObject)tx.getObjectById(snapshot.ownerId()),
            true, snapshot.ownerFqn());
        requireSupportedOwner(owner);
        GraphicalScheme scheme = RouteMapWriter.existing(tx, snapshot.schemeFqn());
        if (!EcoreUtil.equals(snapshot.previous(), scheme))
        {
            throw Refusals.argument("Route map of '" + snapshot.ownerFqn()
                + "' changed during consent. Call action='get' and retry.");
        }
        if (args.action().equals(REMOVE))
        {
            tx.detachTopObject((IBmObject)scheme);
        }
        else
        {
            if (scheme == null)
            {
                var manager = EdtAccess.projects().getV8ProjectManager();
                var project = manager == null ? null : manager.getProject(ctx.project);
                if (project == null)
                {
                    throw Refusals.state("Cannot resolve the runtime version for '"
                        + args.projectName() + REFRESH_THE_PROJECT_AND_RETRY);
                }
                scheme = RouteMapWriter.attach(tx, snapshot.schemeFqn(), project.getVersion());
            }
            RouteMapWriter.replace(scheme, args.request(), snapshot.language(), owner);
        }
        return null;
    }

    record Content(String fqn, GraphicalScheme scheme) { }

    static void applyMutation(IBmModel model, String action, BmTransactions.BmOperation<Void> mutation)
    {
        if (action.equals(REMOVE))
        {
            // As with owned-form deletion, EDT's global commit schedules deletion of
            // detached external content. A plain model.execute commit does not.
            BmTransactions.writeInGlobalContext(model, "RemoveBusinessProcessRouteMap", mutation);
        }
        else
        {
            BmTransactions.write(model, "ReplaceBusinessProcessRouteMap", mutation);
        }
    }

    static Content readContent(IBmTransaction tx, BusinessProcess owner, ITopObjectFqnGenerator generator)
    {
        String schemeFqn = generator.generateExternalPropertyFqn(owner,
            MdClassPackage.Literals.BUSINESS_PROCESS__FLOWCHART);
        return new Content(schemeFqn, RouteMapWriter.existing(tx, schemeFqn));
    }

    record MapPreview(boolean exists, int items, int points, int connections, List<String> names,
        String discardedItems)
    {
        MapPreview(boolean exists, int items, int points, int connections, List<String> names)
        {
            this(exists, items, points, connections, names, points + " points and " + connections + " connections");
        }

        MapPreview
        {
            names = List.copyOf(names);
        }
    }

    /** Maps the detached read snapshot, including items with no point projection. */
    static MapPreview mapPreview(GraphicalScheme previous)
    {
        if (previous == null)
        {
            return new MapPreview(false, 0, 0, 0, List.of());
        }
        int points = 0;
        int connections = 0;
        int decorations = 0;
        Map<String, Integer> otherKinds = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        for (var item : previous.getItems())
        {
            if (item instanceof GraphicalSchemeFigure figure)
            {
                points++;
                if (figure.getItemType() == GraphicalSchemeItemType.DECORATION)
                {
                    decorations++;
                    otherKinds.merge("decoration", 1, Integer::sum);
                }
                if (figure.getName() != null)
                {
                    names.add(figure.getName());
                }
            }
            else if (item instanceof GraphicalSchemeConnection)
            {
                connections++;
            }
            else
            {
                otherKinds.merge(itemKind(item) + " item", 1, Integer::sum);
            }
        }
        return new MapPreview(true, previous.getItems().size(), points, connections, names,
            discardedItems(points - decorations, connections, otherKinds));
    }

    /** A non-figure, non-connection item's kind: its item type literal, else its EClass name. */
    private static String itemKind(GraphicalSchemeItem item)
    {
        return item.getItemType() == null ? item.eClass().getName() : item.getItemType().getLiteral();
    }

    /** The consent's list of discarded items: plain points, connections, then each other kind. */
    private static String discardedItems(int plainPoints, int connections, Map<String, Integer> otherKinds)
    {
        // Keep figure counts for get/remove's projection; consent lists decorations separately.
        List<String> discarded = new ArrayList<>();
        discarded.add(plainPoints + " points");
        discarded.add(connections + " connections");
        otherKinds.forEach((kind, count) -> discarded.add(count + " " + kind + (count == 1 ? "" : "s")));
        return String.join(" and ", discarded);
    }

    /** The count fields describe written items for replace and discarded items for remove. */
    static ToolResult writeResult(String action, MapPreview previous, RouteMapRequest request)
    {
        boolean remove = action.equals(REMOVE);
        return ToolResult.success().put(McpKeys.ACTION, action).put("routeMapExists", !remove)
            .put(POINTS, remove ? previous.points() : request.points().size())
            .put(CONNECTIONS, remove ? previous.connections() : request.connections().size());
    }

    /** One consent decision, outside BM transactions, immediately before any mutation. */
    String consentAndWrite(String action, String fqn, MapPreview previous, Supplier<String> write)
    {
        if (action.equals(REMOVE) && !previous.exists())
        {
            return ToolResult.error("No route map exists on '" + fqn
                + "'. Use action='replace' to create one.").toJson();
        }
        if (action.equals(REMOVE) || previous.items() > 0)
        {
            ConsentPreview preview = new ConsentPreview(
                (action.equals(REMOVE) ? "Remove" : "Replace") + " route map of " + fqn,
                previous.discardedItems() + " are discarded; "
                    + (action.equals(REMOVE)
                        ? "every point identity is discarded, so infobase tasks referring to these points lose them; "
                            + "a later replace creates new identities even for the same names."
                            + ConsentPreview.globalContextEditorNotice("route map")
                        : "infobase tasks keep their point identity only for same-named points"),
                previous.items(),
                previous.names());
            ConsentDecision decision = consent.request(NAME, preview);
            if (decision != ConsentDecision.ALLOW)
            {
                return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
            }
        }
        return write.get();
    }

    static BusinessProcess requireBusinessProcess(EObject object, boolean topLevel, String fqn)
    {
        if (object == null)
        {
            throw Refusals.argument("Metadata object '" + fqn
                + "' not found. Use get_metadata_objects to list BusinessProcess objects.");
        }
        if (!(object instanceof BusinessProcess) || !topLevel)
        {
            throw Refusals.argument("'" + fqn + "' is " + object.eClass().getName()
                + ", not a top-level BusinessProcess. Pass BusinessProcess.Name.");
        }
        return (BusinessProcess)object;
    }

    static void requireSupportedOwner(BusinessProcess owner)
    {
        if (ExtensionServices.isAdopted(owner))
        {
            throw Refusals.argument("Route maps of adopted BusinessProcess objects are deferred "
                + "to a follow-up. Use the EDT route-map editor; an extension-owned BusinessProcess is supported.");
        }
    }

    @Override
    protected String refreshAfterExportAwait(Map<String, String> params, String result, boolean drainEstablished)
    {
        JsonObject success = JsonParser.parseString(result).getAsJsonObject();
        if (!success.has(PERSISTED))
        {
            return result;
        }
        boolean remove = success.has(McpKeys.ACTION) && success.get(McpKeys.ACTION).getAsString().equals(REMOVE);
        if (remove)
        {
            // Observe after the shared barrier: a drained queue alone cannot prove deletion.
            String file = success.has("file") ? success.get("file").getAsString() : null;
            Boolean present = com.ditrix.edt.mcp.server.utils.ProjectContext.fileOnDisk(
                params.get(McpKeys.PROJECT_NAME), file);
            success.addProperty(PERSISTED, Boolean.FALSE.equals(present));
        }
        List<String> slice = remove
            ? List.of(success.get("fqn").getAsString())
            : List.of(success.get("fqn").getAsString(), success.get(ROUTE_MAP_FQN).getAsString());
        WrittenObjectMarkers.Report report = WrittenObjectMarkers.collect(markerEnvironment(),
            Map.of(params.get(McpKeys.PROJECT_NAME), slice), markerDeadlineMs());
        WrittenObjectMarkers.attach(success, report);
        markEmptySchemeSlice(success);
        return GsonProvider.toJson(success);
    }

    /** An empty external-resource slice is not proof of successful validation. */
    static void markEmptySchemeSlice(JsonObject success)
    {
        if (success.has(McpKeys.ACTION) && success.get(McpKeys.ACTION).getAsString().equals(REMOVE))
        {
            return;
        }
        String fqn = success.get(ROUTE_MAP_FQN).getAsString();
        boolean found = false;
        for (var marker : success.getAsJsonArray("markers"))
        {
            JsonObject row = marker.getAsJsonObject();
            found |= row.has("object") && fqn.equals(row.get("object").getAsString());
        }
        if (!found)
        {
            success.addProperty("markersIncomplete", true);
            if (!success.has("markersIncompleteReason"))
            {
                success.addProperty("markersIncompleteReason", "validationUnobservable");
            }
            String message = success.has(McpKeys.MESSAGE) ? success.get(McpKeys.MESSAGE).getAsString() : null;
            success.addProperty(McpKeys.MESSAGE, WrittenObjectMarkers.join(message,
                "No markers were observed for the route-map FQN; "
                    + "validation is incomplete. Re-check with get_project_errors or the EDT route-map editor."));
            if (success.has(WrittenObjectMarkers.KEY_COUNT) && success.get(WrittenObjectMarkers.KEY_COUNT).getAsInt() == 0)
            {
                success.remove(WrittenObjectMarkers.KEY_COUNT);
            }
        }
    }
}
