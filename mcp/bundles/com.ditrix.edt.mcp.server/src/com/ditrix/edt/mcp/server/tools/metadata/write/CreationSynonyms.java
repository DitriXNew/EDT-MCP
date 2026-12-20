/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.emf.common.util.EMap;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * The {@code synonym} entries of one create, each with its own optional {@code language}. Every entry
 * is written, keyed by its resolved language CODE; a later entry for the same code replaces an earlier
 * one, as {@code modify_metadata} applies them in order (issue #1401).
 */
public final class CreationSynonyms
{
    /** Resolves one entry's language code, or throws the shared actionable refusal. */
    @FunctionalInterface
    public interface LanguageResolver
    {
        String resolve(String value, String explicitLanguage, String subject);
    }

    private final List<String[]> entries = new ArrayList<>();

    /** Adds one parsed {@code synonym} entry: its (normalized) text and its explicit code, or {@code null}. */
    public void add(String value, String explicitLanguage)
    {
        entries.add(new String[] {value, explicitLanguage});
    }

    /** Whether no entry carries text. */
    public boolean isEmpty()
    {
        return entries.stream().allMatch(entry -> entry[0] == null || entry[0].isEmpty());
    }

    /**
     * Resolves every entry before anything is written, so one undeclared code refuses the whole call.
     *
     * @param resolver the scope's or configuration's {@code resolveSynonymLanguage}
     * @return code to text, in first-seen code order; empty when no entry carries text
     * @throws IllegalArgumentException the refusal of the first entry whose code is not declared
     */
    public Map<String, String> resolve(LanguageResolver resolver)
    {
        Map<String, String> byCode = new LinkedHashMap<>();
        for (String[] entry : entries)
        {
            String code = resolver.resolve(entry[0], entry[1], "the synonym"); //$NON-NLS-1$
            if (code != null)
            {
                byCode.put(code, entry[0]);
            }
        }
        return Collections.unmodifiableMap(byCode);
    }

    /** Writes the resolved synonyms into a new object's synonym map; a no-op for {@code null} or empty. */
    public static void writeTo(EMap<String, String> synonym, Map<String, String> resolved)
    {
        if (resolved != null)
        {
            resolved.forEach(synonym::put);
        }
    }

    /** The locales still owed a synonym by a NEW node carrying exactly {@code resolved}, or {@code null} when none was written. */
    static List<String> localesMissing(Map<String, String> resolved, Function<Collection<String>, List<String>> missing)
    {
        return resolved == null || resolved.isEmpty() ? null : missing.apply(resolved.keySet());
    }

    /** Whether any written code is declared but unused by the configuration's own synonym. */
    static boolean localeUnused(Map<String, String> resolved, Predicate<String> declaredButUnused)
    {
        return resolved != null && resolved.keySet().stream().anyMatch(declaredButUnused);
    }

    /**
     * Echoes what was written: {@code synonym} and {@code language} only when exactly one language was
     * written (as modify_metadata reports {@code language}), then {@code localesMissing} and the
     * unused-locale flag. A no-op when no synonym was written.
     */
    static void addTo(ToolResult result, Map<String, String> resolved, List<String> localesMissing,
        boolean localeUnused)
    {
        if (resolved == null || resolved.isEmpty())
        {
            return;
        }
        if (resolved.size() == 1)
        {
            Map.Entry<String, String> only = resolved.entrySet().iterator().next();
            result.put(CreateMetadataService.KEY_SYNONYM, only.getValue())
                .put(CreateMetadataService.KEY_LANGUAGE, only.getKey());
        }
        if (localesMissing != null)
        {
            result.put(CreateMetadataService.KEY_LOCALES_MISSING, localesMissing);
        }
        if (localeUnused)
        {
            result.put(CreateMetadataService.KEY_LOCALE_UNUSED, true);
        }
    }
}
