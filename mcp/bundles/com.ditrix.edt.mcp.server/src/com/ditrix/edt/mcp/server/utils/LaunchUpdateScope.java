/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;

/** Extension names and workspace scope of a launch update. */
public final class LaunchUpdateScope
{
    private static final String CONFIGURATION = "configuration"; //$NON-NLS-1$

    private LaunchUpdateScope() { }

    /**
     * Canonical form of an {@code updateScope} value: for scopes that pass
     * {@link #validateUpdateScope}, sharing this string means asking {@link #resolveUpdateScope}
     * for the same preparation. The converse does not hold — two scopes can mean the same
     * preparation and still canonicalise apart; the accepted cases are listed below.
     *
     * <p>Exists so a reuse key can carry the scope without splitting requests that mean the same
     * thing. The scope has a real grammar — {@code null}, {@code ""}, {@code "all"} and
     * {@code " ALL "} are one value; {@code "A"} is {@code "extension:A"}; {@code "A,B"} is
     * {@code "B, A"} — so a raw string in a key would be a FALSE MISS: two identical requests
     * would each start their own run. It lives here, next to the resolver and the validator, and
     * is built on the SAME {@link #parseRequestedExtensionNames} grammar, so the key asks the
     * question of the same function the behaviour asks it of instead of re-deriving the answer.
     *
     * <p>The four output spaces are disjoint by construction ({@code "all"},
     * {@code "configuration"}, {@code "extension:<names>"} with a non-empty suffix, and
     * {@code "raw:<value>"}), so no two differently-behaving scopes can canonicalise together:
     * <ul>
     *   <li>{@code null} / blank / {@code all} (case-insensitive) → {@code "all"};</li>
     *   <li>{@code configuration} (case-insensitive) → {@code "configuration"};</li>
     *   <li>a token list that yields at least one requested name → {@code "extension:"} plus the
     *       SORTED, de-duplicated names. Sorted because {@link #resolveUpdateScope} tests
     *       MEMBERSHIP in that set and takes its ordering from the project list, not from the
     *       scope string; names are compared case-SENSITIVELY there, so they are not lowercased
     *       here either;</li>
     *   <li>a token list that yields no name → {@code "raw:"} plus the trimmed input. That branch
     *       always fails {@link #validateUpdateScope}, and the error quotes the caller's own
     *       string, so scopes that are unusable for DIFFERENT reasons ({@code "extension:"} and
     *       {@code ","}) stay apart instead of one caller receiving the other's message. Two
     *       unusable scopes differing only in surrounding whitespace, or two unknown names in a
     *       different order, still share a key and therefore share one failure: the message then
     *       quotes whichever arrived first. That is error TEXT on input that can never launch,
     *       not a run served to the wrong caller.</li>
     * </ul>
     *
     * <p>Deliberately topology-INDEPENDENT: it does not ask the workspace which extension projects
     * exist. That leaves two accepted false misses — {@code "all"} versus {@code "configuration"}
     * for a configuration with no dependent extensions, and {@code "all"} versus a list naming
     * every extension — each costing one extra run and never a wrong report. The alternative,
     * resolving the scope against the live project graph at key time, would make the key change
     * under the caller's feet between a Pending and its retry.
     *
     * @param updateScope the raw {@code updateScope} parameter value (may be {@code null})
     * @return the canonical form; never {@code null}
     */
    public static String canonicalUpdateScope(String updateScope)
    {
        String scope = updateScope != null ? updateScope.trim() : ""; //$NON-NLS-1$
        if (scope.isEmpty() || "all".equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            return "all"; //$NON-NLS-1$
        }
        if (CONFIGURATION.equalsIgnoreCase(scope))
        {
            return CONFIGURATION;
        }
        List<String> names = new ArrayList<>(parseRequestedExtensionNames(scope));
        if (names.isEmpty())
        {
            return "raw:" + scope; //$NON-NLS-1$
        }
        Collections.sort(names);
        return "extension:" + String.join(",", names); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Resolves which projects the pre-launch recompute+update should cover, from
     * the optional {@code updateScope} tool parameter.
     * <ul>
     *   <li>{@code null} / empty / {@code "all"} (case-insensitive) → the full list
     *       from {@link LaunchExtensionProjects#collectLaunchAndExtensionProjects(IProject)} (launch project
     *       first, then its dependent extensions);</li>
     *   <li>{@code "configuration"} (case-insensitive) → just {@code [launchProject]};</li>
     *   <li>{@code "extension:<Name>"} or a comma-separated list of such tokens →
     *       {@code launchProject} PLUS only the dependent extension projects whose
     *       {@link IExtensionProject#getProject()} name equals a requested
     *       {@code <Name>}. The launch (configuration) project is ALWAYS included,
     *       because an extension cannot reach the infobase without its parent
     *       configuration present.</li>
     * </ul>
     *
     * <p>This resolver itself stays lenient about unknown names (the configuration
     * is still returned) so it never empties the recompute scope; the HARD-ERROR
     * contract for typo'd extension names lives in {@link #validateUpdateScope},
     * which {@link LaunchPreparation#prepareForFreshLaunch} runs FIRST — a silently narrowed scope
     * would skip the recompute of the intended extension and produce the exact
     * stale-green run the {@code updateScope} parameter was built to prevent.
     *
     * <p>Null-safe: a {@code null} {@code launchProject} yields an empty list.
     * The launch (configuration) project is always first in the returned list.
     *
     * @param launchProject the configuration project the launch targets
     * @param updateScope the raw {@code updateScope} parameter value (may be {@code null})
     * @return ordered, de-duplicated project list (configuration first)
     */
    public static List<IProject> resolveUpdateScope(IProject launchProject, String updateScope)
    {
        if (launchProject == null)
        {
            return new ArrayList<>();
        }

        String scope = updateScope != null ? updateScope.trim() : ""; //$NON-NLS-1$
        if (scope.isEmpty() || "all".equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            return LaunchExtensionProjects.collectLaunchAndExtensionProjects(launchProject);
        }
        if (CONFIGURATION.equalsIgnoreCase(scope))
        {
            List<IProject> only = new ArrayList<>();
            only.add(launchProject);
            return only;
        }

        Set<String> requested = parseRequestedExtensionNames(scope);
        return selectedExtensions(launchProject, requested);
    }

    private static List<IProject> selectedExtensions(IProject launchProject, Set<String> requested)
    {
        Set<IProject> projects = new LinkedHashSet<>();
        projects.add(launchProject);
        if (requested.isEmpty())
        {
            // Scope referenced no parseable extension name — degrade to just the
            // configuration (which is always in scope; whether it is recomputed is still the
            // change gate's decision) rather than the full scope.
            // validateUpdateScope reports this as a hard error to callers that
            // go through prepareForFreshLaunch.
            return new ArrayList<>(projects);
        }
        for (IProject project : LaunchExtensionProjects.collectLaunchAndExtensionProjects(launchProject))
        {
            if (project == null || launchProject.equals(project))
            {
                continue;
            }
            if (requested.contains(project.getName()))
            {
                projects.add(project);
            }
        }
        return new ArrayList<>(projects);
    }

    /**
     * Parses the token list of an {@code updateScope} value (anything other than
     * {@code all}/{@code configuration}) into the set of requested extension
     * project names. Shared grammar for {@link #resolveUpdateScope} and
     * {@link #validateUpdateScope}: tokens are comma-separated; each is either
     * {@code extension:<Name>} (case-insensitive prefix) or a bare {@code <Name>}
     * (tolerated as the same intent). A token with an unrecognised
     * {@code <prefix>:} is kept WHOLE so the validator surfaces it as unknown
     * instead of a typo being silently dropped. Blank tokens and an
     * {@code extension:} with an empty name are skipped. Names are collected
     * case-sensitively (project names are case-sensitive on Linux).
     */
    static Set<String> parseRequestedExtensionNames(String scope)
    {
        Set<String> requested = new LinkedHashSet<>();
        if (scope == null)
        {
            return requested;
        }
        for (String token : scope.split(",")) //$NON-NLS-1$ // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            String trimmed = token.trim();
            if (trimmed.isEmpty())
            {
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon >= 0)
            {
                String prefix = trimmed.substring(0, colon).trim();
                String name = trimmed.substring(colon + 1).trim();
                if ("extension".equalsIgnoreCase(prefix)) //$NON-NLS-1$
                {
                    if (!name.isEmpty())
                    {
                        requested.add(name);
                    }
                    continue;
                }
                // Unrecognised "<prefix>:" — keep the whole token so the
                // validator reports it instead of silently dropping a typo.
                requested.add(trimmed);
            }
            else
            {
                requested.add(trimmed);
            }
        }
        return requested;
    }

    /**
     * Validates an {@code updateScope} value against the launch project's actual
     * dependent extension projects. Unknown extension names are a HARD ERROR:
     * silently skipping a typo'd name would narrow the pre-launch recompute and
     * produce the exact stale-green run {@code updateScope} was built to prevent.
     *
     * @param launchProject the configuration project the launch targets
     * @param updateScope the raw {@code updateScope} parameter value (may be {@code null})
     * @return {@code null} when the scope is valid ({@code null}/empty/{@code all}/
     *         {@code configuration} are always valid); otherwise a human-readable
     *         error listing the requested-but-unknown names and the available
     *         extension project names
     */
    public static String validateUpdateScope(IProject launchProject, String updateScope)
    {
        String scope = updateScope != null ? updateScope.trim() : ""; //$NON-NLS-1$
        if (launchProject == null || scope.isEmpty()
            || "all".equalsIgnoreCase(scope) || CONFIGURATION.equalsIgnoreCase(scope)) //$NON-NLS-1$
        {
            return null;
        }
        Set<String> requested = parseRequestedExtensionNames(scope);
        if (requested.isEmpty())
        {
            return "updateScope '" + updateScope + "' contains no usable extension name. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Valid values: 'all', 'configuration', or 'extension:<ProjectName>' " //$NON-NLS-1$
                + "(comma-separate several)."; //$NON-NLS-1$
        }
        return checkAvailableScopes(launchProject, requested);
    }

    private static String checkAvailableScopes(IProject launchProject, Set<String> requested)
    {
        Set<String> available = new LinkedHashSet<>();
        for (IProject candidate : LaunchExtensionProjects.collectLaunchAndExtensionProjects(launchProject))
        {
            if (candidate != null && !launchProject.equals(candidate))
            {
                available.add(candidate.getName());
            }
        }
        List<String> unknown = new ArrayList<>();
        for (String name : requested)
        {
            if (!available.contains(name))
            {
                unknown.add(name);
            }
        }
        if (unknown.isEmpty())
        {
            return null;
        }
        return unknownExtensionNamesError(unknown, available);
    }

    /**
     * Builds the hard-error message for {@link #validateUpdateScope}: lists the
     * requested-but-unknown extension names AND the available extension project
     * names so the caller can fix the typo without another discovery round-trip.
     */
    static String unknownExtensionNamesError(Collection<String> unknownNames,
            Collection<String> availableNames)
    {
        return "updateScope requests unknown extension project name" //$NON-NLS-1$
            + (unknownNames.size() == 1 ? "" : "s") + ": " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + String.join(", ", unknownNames) //$NON-NLS-1$
            + ". Available extension projects for this configuration: " //$NON-NLS-1$
            + (availableNames.isEmpty() ? "<none>" : String.join(", ", availableNames)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Names are case-sensitive; fix the 'extension:<Name>' value, or use " //$NON-NLS-1$
            + "'all' / 'configuration'."; //$NON-NLS-1$
    }
}
