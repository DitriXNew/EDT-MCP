/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.EnumSet;
import java.util.Set;

/**
 * Which files a full-text search reads: the {@code objects} / {@code objectFqns} variants matched through
 * {@link ObjectScopeFilter} against each file's {@link SearchHit} (a module as {@code <fqn>.<moduleType>}, a template
 * by its FQN), and an optional set of module kinds. A file outside the metadata tree passes only an empty scope; a
 * template passes no module-kind filter.
 */
public final class SearchScope
{
    /** No filter: every file is read. */
    public static final SearchScope ALL = new SearchScope(Set.of(), false, Set.of(), false);

    /** Selects no file: an exact scope that resolved nothing in this project. */
    public static final SearchScope NONE = new SearchScope(Set.of(), false, Set.of(), true);

    private final Set<String> variants;
    private final boolean exact;
    private final Set<BslModuleAddress.Kind> kinds;
    private final boolean selectsNothing;

    private SearchScope(Set<String> variants, boolean exact, Set<BslModuleAddress.Kind> kinds, boolean selectsNothing)
    {
        this.variants = variants;
        this.exact = exact;
        this.kinds = kinds;
        this.selectsNothing = selectsNothing;
    }

    /**
     * @param variants the variants of {@link ObjectScopeFilter#variants}; empty for no object filter
     * @param exact whether they are full addresses (segment-boundary matching)
     * @param kinds the module kinds to read; empty for every kind
     * @return the scope
     */
    public static SearchScope of(Set<String> variants, boolean exact, Set<BslModuleAddress.Kind> kinds)
    {
        return new SearchScope(Set.copyOf(variants), exact,
            kinds.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(kinds)), false);
    }

    /** @return whether the scope reads every file */
    public boolean isEmpty()
    {
        return !selectsNothing && variants.isEmpty() && kinds.isEmpty();
    }

    /**
     * @param hit the file's name
     * @return whether the file is read
     */
    public boolean keeps(SearchHit hit)
    {
        if (selectsNothing)
        {
            return false;
        }
        if (!kinds.isEmpty())
        {
            ModuleAddressAnswer module = hit.module();
            if (module == null || module.outsideMetadata() || !kinds.contains(module.address().kind()))
            {
                return false;
            }
        }
        if (variants.isEmpty())
        {
            return true;
        }
        return hit.isTemplate() ? ObjectScopeFilter.matches(variants, hit.fqn(), exact)
            : ObjectScopeFilter.matches(variants, hit.module(), exact);
    }
}
