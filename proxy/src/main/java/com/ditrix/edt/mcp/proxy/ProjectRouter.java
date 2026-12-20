/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.proxy;

import java.util.List;

import com.google.gson.JsonObject;

/**
 * Decides where one {@code tools/call} request goes: a specific backend (scoped by the
 * {@code projectName}/{@code project} and optional {@code workspace}), the {@code list_projects} fan-out, the
 * proxy's own router tools, or an actionable error.
 * <p>
 * The hot-plug path lives here: a project MISS triggers ONE synchronous registry rescan
 * before failing — the AI agent may have just started that EDT instance, and the periodic
 * refresh must not be the only way to notice it.
 * <p>
 * Other JSON-RPC methods ({@code initialize}, {@code tools/list}, ...) are handled by
 * {@code McpProxyHandler} directly and never reach these rules.
 */
public final class ProjectRouter
{
    /** Proxy-served status tool: reports backends, projects, duplicates, scan range. */
    public static final String TOOL_ROUTER_STATUS = "router_status"; //$NON-NLS-1$

    /** Proxy-served refresh tool: forces a rescan, then reports the status payload. */
    public static final String TOOL_ROUTER_REFRESH = "router_refresh"; //$NON-NLS-1$

    /** The one fanned-out tool: every backend's projects merged into a single response. */
    public static final String TOOL_LIST_PROJECTS = "list_projects"; //$NON-NLS-1$

    private final BackendRegistry registry;

    /**
     * Creates a router over the given registry.
     *
     * @param registry the backend registry providing the routing snapshot
     */
    public ProjectRouter(BackendRegistry registry)
    {
        this.registry = registry;
    }

    /**
     * Extracts the project scope from a {@code tools/call} request:
     * {@code params.arguments.projectName}, else {@code params.arguments.project},
     * else {@code null}. A blank value counts as absent.
     *
     * @param requestJson the parsed JSON-RPC request; may be {@code null}
     * @return the project name, or {@code null} when the call is unscoped
     */
    public static String extractProjectArg(JsonObject requestJson)
    {
        JsonObject arguments = WorkspaceRouting.arguments(requestJson);
        if (arguments == null)
        {
            return null;
        }
        String name = Json.str(arguments, "projectName"); //$NON-NLS-1$
        if (name == null || name.isBlank())
        {
            name = Json.str(arguments, "project"); //$NON-NLS-1$
        }
        return name == null || name.isBlank() ? null : name;
    }

    /**
     * The tool a {@code tools/call} names: {@code params.name}.
     *
     * @param requestJson the parsed JSON-RPC request; may be {@code null}
     * @return the tool name, or {@code null} when there is none
     */
    static String toolName(JsonObject requestJson)
    {
        return Json.str(Json.obj(requestJson, McpWire.KEY_PARAMS), McpWire.KEY_NAME);
    }

    /**
     * Routes one request. Rules (for {@code tools/call}):
     * <ul>
     * <li>{@code router_status} / {@code router_refresh} — the proxy answers itself;</li>
     * <li>{@code list_projects} — fan out to every live backend and merge;</li>
     * <li>a project argument that maps to exactly one backend — that backend, unless the projects of another
     *     live backend are unknown (it did not answer the project listing, its list was cut by the output size
     *     cap, or its plugin gives no machine list): it may hold that project too, and the call is refused unless
     *     it names its workspace;</li>
     * <li>a project served by several backends — an error naming the ports;</li>
     * <li>an unknown project — ONE on-miss rescan (hot-plug), then re-lookup; still
     *     unknown — an actionable error;</li>
     * <li>no project argument — the first live backend, one that did not answer its last project listing
     *     last; zero live — an error naming the scan range.</li>
     * </ul>
     * A non-{@code tools/call} method skips the tool rules and routes like an unscoped call.
     *
     * @param method the JSON-RPC method of the request
     * @param requestJson the parsed request; may be {@code null} for a malformed body
     * @return the routing decision; never {@code null}
     */
    public RouteResult route(String method, JsonObject requestJson)
    {
        if (McpWire.METHOD_TOOLS_CALL.equals(method))
        {
            String selectorError = WorkspaceRouting.argumentError(requestJson);
            if (selectorError != null)
            {
                return RouteResult.error(selectorError);
            }
            String workspace = WorkspaceRouting.workspace(WorkspaceRouting.arguments(requestJson));
            String toolName = toolName(requestJson);
            if (TOOL_ROUTER_STATUS.equals(toolName) || TOOL_ROUTER_REFRESH.equals(toolName))
            {
                return RouteResult.self();
            }
            if (TOOL_LIST_PROJECTS.equals(toolName))
            {
                if (workspace != null)
                {
                    // The listing goes to the backend selected here: selecting again later, from another
                    // snapshot, could list a workspace this selection would have refused as ambiguous.
                    RouteResult selected = routeScoped(null, workspace);
                    return selected.kind == RouteResult.Kind.ERROR ? selected : RouteResult.fanOut(selected.backend);
                }
                return RouteResult.fanOut();
            }
            String project = extractProjectArg(requestJson);
            if (project != null || workspace != null)
            {
                return routeScoped(project, workspace);
            }
        }
        return routeUnscoped();
    }

    RouteResult stateless(JsonObject request, String workspace)
    {
        if (McpWire.METHOD_TOOLS_CALL.equals(Json.str(request, McpWire.KEY_METHOD)))
        {
            String error = WorkspaceRouting.argumentError(request);
            String selector = WorkspaceRouting.workspace(WorkspaceRouting.arguments(request));
            if (error != null || selector != null && workspace != null && !workspace.equals(selector))
            {
                return RouteResult.error("Use a single matching workspace id in Edt-Workspace and arguments.workspace.");
            }
            if (selector != null) { workspace = selector; }
            String project = extractProjectArg(request);
            if (project != null) { return routeScoped(project, workspace); }
        }
        if (workspace != null) { return routeScoped(null, workspace); }
        var views = registry.backendViews();
        if (views.size() == 1) { return RouteResult.selected(views.get(0)); }
        return RouteResult.error("Expected one EDT. Select Edt-Workspace from "
            + views.stream().map(v -> Backend.label(v.backend().getPort()) + " workspace=" + v.workspace()
                + " projects=" + v.projects()).toList() + ".");
    }

    /**
     * Routes a project-scoped call, rescanning ONCE on a miss (the hot-plug path) - unless the proxy stops.
     */
    private RouteResult routeScoped(String project, String workspace)
    {
        RouteResult known = lookup(registry.backendViews(), project, workspace);
        if (known != null)
        {
            return known;
        }
        if (registry.stopping())
        {
            return stopped();
        }
        // On-miss rescan: the AI agent may have just started the EDT instance that
        // serves this project — notice it NOW instead of waiting for the periodic refresh.
        registry.refresh();
        // One read after the rescan: the decision and the error that explains it describe the same snapshot.
        List<BackendRegistry.BackendView> views = registry.backendViews();
        RouteResult rescanned = lookup(views, project, workspace);
        if (rescanned != null)
        {
            return rescanned;
        }
        if (registry.stopping())
        {
            // Marked while it rescanned: that scan noticed nothing.
            return stopped();
        }
        return RouteResult.refused((project == null ? "No running EDT instance matches" //$NON-NLS-1$
            : NO_EDT_SERVES_PROJECT + " '" + project + "'") //$NON-NLS-1$ //$NON-NLS-2$
            + (workspace == null ? "" : " in workspace '" + workspace + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Live EDTs: " + describeLiveBackends(views) //$NON-NLS-1$
            + describeUnknownBackends(views)
            + describeAuthenticationFailures(views)
            + (workspace == null ? "" : ". Pass a workspace id " + WorkspaceRouting.WHERE_TO_COPY //$NON-NLS-1$ //$NON-NLS-2$
                + "; update plugins that report no workspace"), //$NON-NLS-1$
            true, WAIT_FOR_EDT);
    }

    /** A route miss once the proxy stops: no EDT is noticed by it, so the stop's answer, not one to wait for an EDT. */
    private static RouteResult stopped()
    {
        return RouteResult.error(McpWire.notSent(Backend.PROXY_STOPPING, true));
    }

    /** What a routing refusal says of a project no running EDT serves, before the project's name. */
    static final String NO_EDT_SERVES_PROJECT = "No running EDT instance serves project"; //$NON-NLS-1$

    /**
     * What to do when no running EDT can take a call yet, or one whose projects are unknown may still be starting:
     * the same advice wherever waiting may help.
     */
    static final String WAIT_FOR_EDT = "If you just started EDT it may still be initializing: " //$NON-NLS-1$
        + McpWire.RETRY_SAME_CALL_LATER + " Or call " + TOOL_ROUTER_REFRESH + "."; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * A clause naming the live backends whose projects are unknown, each with why, or {@code ""} when every live
     * backend's projects are known: a routing failure must say why a project cannot be found there, and
     * "projects: none" would be wrong for them.
     *
     * @return the clause to append to a routing error, possibly empty
     */
    private static String describeUnknownBackends(List<BackendRegistry.BackendView> views)
    {
        String unknown = whyProjectsUnknown(views);
        return unknown.isEmpty() ? "" : ". NOTE: the projects of these EDT instances are unknown: " + unknown; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The sentences of the backends, among one read, whose projects are unknown, joined; {@code ""} for none. */
    private static String whyProjectsUnknown(List<BackendRegistry.BackendView> views)
    {
        return String.join("; ", views.stream().filter(view -> view.unknown() != null) //$NON-NLS-1$
            .map(view -> view.unknown().sentence(view.backend().getPort())).toList());
    }

    private static String describeAuthenticationFailures(List<BackendRegistry.BackendView> views)
    {
        StringBuilder note = new StringBuilder();
        for (BackendRegistry.BackendView view : views)
        {
            String error = view.backend().authenticationError();
            if (error != null)
            {
                note.append(". ").append(error);
            }
        }
        return note.toString();
    }

    /**
     * Looks the project up in the current snapshot: the duplicate error wins over the
     * owner route (a duplicated project is "known" too, but must not be routed silently).
     *
     * @param views the views of one {@link BackendRegistry#backendViews()} read: who holds the project and whose
     *            projects are unknown must come from the same snapshot, or a refresh in between could route a call
     *            that neither snapshot permits
     * @return the decision, or {@code null} when the project is unknown
     */
    private static RouteResult lookup(List<BackendRegistry.BackendView> views, String project, String workspace)
    {
        List<BackendRegistry.BackendView> candidates = BackendRegistry.holding(views, project, workspace);
        if (candidates.size() > 1)
        {
            return RouteResult.refused("Project/workspace '" + (project == null ? workspace : project) //$NON-NLS-1$
                + "' is served by more than one EDT instance (ports " //$NON-NLS-1$
                + joinPorts(BackendRegistry.portsOf(candidates)) + "). Routing is ambiguous", false, //$NON-NLS-1$
                "Set a workspace id " + WorkspaceRouting.WHERE_TO_COPY + ": " //$NON-NLS-1$ //$NON-NLS-2$
                + candidates.stream().map(view -> Backend.label(view.backend().getPort()) + " workspace=" //$NON-NLS-1$
                    + (view.workspace() == null ? "<unavailable; update this EDT-MCP plugin>" //$NON-NLS-1$
                        : view.workspace())).toList()
                + ". If copies share a workspace id, close the duplicate EDT and call " + TOOL_ROUTER_REFRESH + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (candidates.isEmpty())
        {
            return null;
        }
        List<BackendRegistry.BackendView> unknown = views.stream().filter(view -> !view.projectsKnown()).toList();
        if (workspace == null && !unknown.isEmpty())
        {
            // One EDT is known to hold the project, and another did not say what it holds. Routing on what is
            // known would send a write to the wrong workspace whenever the silent one holds that project too.
            int known = candidates.get(0).backend().getPort();
            // Waiting is offered only when it may help for every one of them: one that stays as it is blocks the call.
            boolean waitingMayHelp = unknown.stream().allMatch(view -> view.unknown().silent());
            return RouteResult.refused("Project '" + project + "' is served by the " + Backend.label(known) //$NON-NLS-1$ //$NON-NLS-2$
                + ", but the projects of another live EDT are unknown: " + whyProjectsUnknown(unknown) //$NON-NLS-1$
                + ". The proxy cannot tell whether it holds a project of that name too", waitingMayHelp, //$NON-NLS-1$
                "Name the workspace with its id " + WorkspaceRouting.WHERE_TO_COPY //$NON-NLS-1$
                + " to select the EDT yourself." + (waitingMayHelp ? " " + WAIT_FOR_EDT : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return RouteResult.selected(candidates.get(0));
    }

    /**
     * Routes an unscoped call: the first (lowest-port) live backend that answered its last project listing, else
     * the first live one, or the zero-backend error naming the scan range.
     */
    private RouteResult routeUnscoped()
    {
        // One that did not answer its last project listing may not answer this either: it is the last choice.
        java.util.Optional<BackendRegistry.BackendView> first = registry.backendViews().stream()
            .min(java.util.Comparator.comparing(view -> view.listing() == BackendRegistry.Listing.UNANSWERED));
        if (first.isPresent())
        {
            return RouteResult.backend(first.get().backend());
        }
        ProxyConfig cfg = registry.getConfig();
        return RouteResult.refused(FanOut.MSG_NO_BACKENDS + ". Scanned ports " + cfg.scanFrom + "-" + cfg.scanTo //$NON-NLS-1$ //$NON-NLS-2$
            + " and found none alive", true, "Start an EDT instance with the EDT-MCP plugin enabled. " + WAIT_FOR_EDT); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Renders the live backends with their projects for error texts, e.g.
     * {@code :8765 (projects: Alpha, Beta); :8766 (projects: none)}, or {@code none}. A backend that did not
     * answer the project listing shows {@code projects: unknown}.
     */
    private static String describeLiveBackends(List<BackendRegistry.BackendView> views)
    {
        if (views.isEmpty())
        {
            return "none"; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        for (BackendRegistry.BackendView view : views)
        {
            if (sb.length() > 0)
            {
                sb.append("; "); //$NON-NLS-1$
            }
            sb.append(':').append(view.backend().getPort()).append(" (projects: "); //$NON-NLS-1$
            sb.append(!view.projectsKnown() ? "unknown" //$NON-NLS-1$
                : view.projects().isEmpty() ? "none" : String.join(", ", view.projects())); //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(')');
        }
        return sb.toString();
    }

    private static String joinPorts(List<Integer> ports)
    {
        StringBuilder sb = new StringBuilder();
        for (Integer port : ports)
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(port);
        }
        return sb.toString();
    }

    /**
     * One routing decision: where the request goes, or why it cannot go anywhere.
     */
    public static final class RouteResult
    {
        /** The kinds of routing decision. */
        public enum Kind
        {
            /** Forward the raw request to {@link RouteResult#backend}. */
            BACKEND,
            /** Fan {@code list_projects} out to every live backend and merge. */
            FAN_OUT_LIST_PROJECTS,
            /** The proxy answers itself (router_status / router_refresh). */
            PROXY_SELF,
            /** No route; {@link RouteResult#message} explains what to do. */
            ERROR
        }

        /** The decision kind; never {@code null}. */
        public final Kind kind;

        /**
         * The target backend: always set for {@link Kind#BACKEND}; for {@link Kind#FAN_OUT_LIST_PROJECTS} the one
         * backend a {@code workspace} selected, or {@code null} to list every live backend.
         */
        public final Backend backend;

        /** The text of an {@link #error(String)} decision; {@code null} otherwise. */
        final String workspace;
        private final String errorText;

        /** Why routing kept the request from every EDT, for a {@link #refused} decision; {@code null} otherwise. */
        private final String why;
        private final boolean retryMayHelp;
        private final String advice;

        private RouteResult(Kind kind, Backend backend, String errorText)
        {
            this(kind, backend, errorText, null, false, null);
        }

        private RouteResult(Kind kind, Backend backend, String errorText, String why, boolean retryMayHelp,
            String advice)
        {
            this(kind, backend, errorText, why, retryMayHelp, advice, null);
        }

        private static RouteResult selected(BackendRegistry.BackendView view)
        {
            return new RouteResult(Kind.BACKEND, view.backend(), null, null, false, null, view.workspace());
        }

        private RouteResult(Kind kind, Backend backend, String errorText, String why, boolean retryMayHelp,
            String advice, String workspace)
        {
            this.workspace = workspace;
            this.kind = kind;
            this.backend = backend;
            this.errorText = errorText;
            this.why = why;
            this.retryMayHelp = retryMayHelp;
            this.advice = advice;
        }

        /**
         * @param toolCall whether the request is a {@code tools/call}
         * @return the error text for that request, non-{@code null} only for {@link Kind#ERROR}: a refusal by
         *         routing in the form a request of its method gets ({@link McpWire#notSent(String, boolean, boolean)}),
         *         then what to do; that of an {@link #error(String)} decision as it is
         */
        String message(boolean toolCall)
        {
            return why == null ? errorText : McpWire.notSent(why, retryMayHelp, toolCall) + " " + advice; //$NON-NLS-1$
        }

        /**
         * Creates a decision that forwards to one backend.
         *
         * @param b the target backend
         * @return the BACKEND decision
         */
        public static RouteResult backend(Backend b)
        {
            return new RouteResult(Kind.BACKEND, b, null);
        }

        /**
         * Creates the {@code list_projects} fan-out decision.
         *
         * @return the FAN_OUT_LIST_PROJECTS decision
         */
        public static RouteResult fanOut()
        {
            return fanOut(null);
        }

        /**
         * Creates the {@code list_projects} decision for one selected backend.
         *
         * @param only the backend a workspace selected, or {@code null} for every live backend
         * @return the FAN_OUT_LIST_PROJECTS decision
         */
        static RouteResult fanOut(Backend only)
        {
            return new RouteResult(Kind.FAN_OUT_LIST_PROJECTS, only, null);
        }

        /**
         * Creates the proxy-answers-itself decision (router tools).
         *
         * @return the PROXY_SELF decision
         */
        public static RouteResult self()
        {
            return new RouteResult(Kind.PROXY_SELF, null, null);
        }

        /**
         * Creates an error decision with an actionable message.
         *
         * @param msg the error text shown to the client
         * @return the ERROR decision
         */
        public static RouteResult error(String msg)
        {
            return new RouteResult(Kind.ERROR, null, msg);
        }

        /**
         * A call routing keeps from every EDT, in the one form of such an answer ({@link McpWire#notSent}): why, that
         * it was not sent and nothing ran, then what to do.
         *
         * @param why why, a sentence without its final period
         * @param retryMayHelp whether the same call can meet another answer later
         * @param advice what to do, whole sentences
         * @return the decision
         */
        static RouteResult refused(String why, boolean retryMayHelp, String advice)
        {
            return new RouteResult(Kind.ERROR, null, null, why, retryMayHelp, advice);
        }
    }
}
