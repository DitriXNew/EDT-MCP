/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The one matcher of the {@code objects} / {@code objectFqns} filters over a location: a marker's object
 * presentation, a canonical FQN, or a module named by its answer. Pure string work, safe at the scale of every
 * marker of a configuration.
 *
 * <p>{@code objects} entries are FRAGMENTS whose offset is unknown: they are expanded at both segment offsets
 * ({@link MetadataTypeUtils#getAllFragmentVariants}) and match by case-insensitive substring. {@code objectFqns}
 * entries are full ADDRESSES (already resolved against the model by the caller): they are expanded at the known
 * offset ({@link MetadataTypeUtils#getAllFqnVariants}) and match at a segment boundary - the location equals the
 * address or lies strictly under it. Both expansions cover the Russian and English structural tokens.</p>
 */
public final class ObjectScopeFilter
{
    private ObjectScopeFilter()
    {
    }

    /**
     * The lowercased variants a scan compares against. The single producer: an exact caller gave a full ADDRESS,
     * whose offset is known, so only that parity is expanded; a loose entry is a FRAGMENT, expanded at both.
     *
     * @param entries the requested entries, may be {@code null}
     * @param exactScope whether the entries are full addresses (segment-boundary matching)
     * @return the deduplicated variants; empty means no filter
     */
    public static Set<String> variants(Collection<String> entries, boolean exactScope)
    {
        Set<String> variants = new HashSet<>();
        if (entries != null)
        {
            for (String entry : entries)
            {
                variants.addAll(exactScope ? MetadataTypeUtils.getAllFqnVariants(entry)
                    : MetadataTypeUtils.getAllFragmentVariants(entry));
            }
        }
        return variants;
    }

    /**
     * Whether a location passes the filter. No variants keep everything; an empty location matches nothing.
     *
     * @param variants the variants of {@link #variants}
     * @param location a canonical FQN or a marker's object presentation, may be {@code null}
     * @param exactScope segment-boundary ({@code true}) or substring ({@code false}) matching
     * @return whether the location is kept
     */
    public static boolean matches(Set<String> variants, String location, boolean exactScope)
    {
        if (variants == null || variants.isEmpty())
        {
            return true;
        }
        if (location == null || location.isEmpty())
        {
            return false;
        }
        String lower = location.toLowerCase(Locale.ROOT);
        for (String variant : variants)
        {
            boolean hit = exactScope ? lower.equals(variant) || lower.startsWith(variant + ".") //$NON-NLS-1$
                : lower.contains(variant);
            if (hit)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a module passes the filter, located as {@code <fqn>.<moduleType>} - the spelling EDT's marker
     * location gives a module. A resource outside the metadata tree has no FQN and passes only an empty filter.
     *
     * @param variants the variants of {@link #variants}
     * @param answer the module's answer
     * @param exactScope segment-boundary or substring matching
     * @return whether the module is kept
     */
    public static boolean matches(Set<String> variants, ModuleAddressAnswer answer, boolean exactScope)
    {
        if (variants == null || variants.isEmpty())
        {
            return true;
        }
        return answer != null && !answer.outsideMetadata()
            && matches(variants, answer.fqn() + '.' + answer.moduleType(), exactScope);
    }

    /**
     * {@link #matches(Set, ModuleAddressAnswer, boolean)} for a file by its project-relative path, read by
     * spelling alone ({@link ModuleAddressAnswer#ofPath}).
     *
     * @param variants the variants of {@link #variants}
     * @param projectRelativePath the file's path relative to its project ({@code src/...})
     * @param exactScope segment-boundary or substring matching
     * @return whether the file is kept
     */
    public static boolean matchesPath(Set<String> variants, String projectRelativePath, boolean exactScope)
    {
        if (variants == null || variants.isEmpty())
        {
            return true;
        }
        return projectRelativePath != null && !projectRelativePath.isEmpty()
            && matches(variants, ModuleAddressAnswer.ofPath(projectRelativePath), exactScope);
    }

    /**
     * The marker form of {@link #matches(Set, String, boolean)}: whether an explicit filter excludes a marker
     * whose presentation may not have resolved. A marker whose location could not be resolved cannot be tested,
     * so it is excluded and counted in {@code unresolvedFilteredOut} for the caller's warning.
     *
     * @param variants the variants of {@link #variants}
     * @param presentationResolved whether the marker's presentation was read
     * @param objectPresentation the presentation, when resolved
     * @param unresolvedFilteredOut out-counter of markers excluded for an unknown location
     * @param exactScope segment-boundary or substring matching
     * @return whether the marker is excluded; {@code false} without a filter
     */
    public static boolean excludes(Set<String> variants, boolean presentationResolved, String objectPresentation,
        int[] unresolvedFilteredOut, boolean exactScope)
    {
        if (variants == null || variants.isEmpty())
        {
            return false;
        }
        if (!presentationResolved)
        {
            unresolvedFilteredOut[0]++;
            return true;
        }
        return !matches(variants, objectPresentation, exactScope);
    }
}
