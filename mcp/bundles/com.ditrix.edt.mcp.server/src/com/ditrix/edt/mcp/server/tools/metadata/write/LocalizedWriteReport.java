/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;

/**
 * Collects what a modify wrote to LOCALIZED properties, so the result can tell the caller which
 * locale was actually used and which declared locales still owe a translation. Issue #298.
 *
 * <p>A locale counts as MISSING when the configuration USES it (its own synonym is filled in
 * for it) and AT LEAST ONE of the localized properties written by this call has no value for it -
 * the caller is told there is work left, without having to re-read the object. The present locales are read from the model right after the changes are applied, so an
 * object that already carried other translations is reported correctly (unlike a create, where
 * the map is necessarily fresh).
 */
final class LocalizedWriteReport
{
    /** Echoes the locale a localized property was actually written under (#298). */
    static final String KEY_LANGUAGE = "language"; //$NON-NLS-1$

    /** Locales IN USE that still have no value for a localized property just written (#298). */
    static final String KEY_LOCALES_MISSING = "localesMissing"; //$NON-NLS-1$

    /** Set when a write targets a declared language the configuration's own synonym does not use. */
    static final String KEY_LOCALE_UNUSED = "localeUnusedInConfiguration"; //$NON-NLS-1$

    /** Locales whose EXISTING text this call did not touch - they now describe the old value. */
    static final String KEY_LOCALES_STALE = "localesStale"; //$NON-NLS-1$

    private final Set<String> languagesUsed = new LinkedHashSet<>();
    private final Set<String> missing = new LinkedHashSet<>();
    /** Per PROPERTY (one receiver's one feature): the locales this call left holding old text. */
    private final Map<String, Set<String>> staleByProperty = new LinkedHashMap<>();
    /** Per PROPERTY: the locales this call actually wrote - the ones that are NOT left behind. */
    private final Map<String, Set<String>> writtenByProperty = new LinkedHashMap<>();
    /** (receiver, feature, language) -> the text that was there BEFORE this call touched it. */
    private final Map<String, String> textBefore = new LinkedHashMap<>();
    /** (receiver, feature, language) -> the text the LAST change in this call writes there. */
    private final Map<String, String> textAfter = new LinkedHashMap<>();
    private boolean wrote;
    private boolean unusedLocale;

    /**
     * Records which of the localized changes will OVERWRITE existing text. Call INSIDE the write
     * transaction, BEFORE the changes are applied.
     * <p>
     * The distinction decides whether the OTHER languages went stale. Overwriting the 'en' text
     * of a property leaves the 'fr' one describing the previous value - that is the case worth
     * reporting. FILLING IN a previously missing 'fr' does not touch 'en' at all: the English
     * text is as current as it was, and calling it stale would be an invented warning.
     *
     * @param target the object the changes are about to be applied to
     * @param changes the prepared changes
     */
    @SuppressWarnings("unchecked")
    void rememberPreState(EObject target, List<PreparedChange> changes)
    {
        for (PreparedChange change : changes)
        {
            if (!change.isLocalized())
            {
                continue;
            }
            Object map = target.eGet(change.feature());
            if (!(map instanceof EMap))
            {
                continue;
            }
            String had = ((EMap<String, String>)map).map().get(change.language());
            String key = preStateKey(target, change);
            // The FIRST pre-state seen for a key is the real "before": a batch may write the
            // same property and language more than once, and the later writes see what the
            // earlier ones left, not what the call started from.
            textBefore.putIfAbsent(key, had == null ? "" : had); //$NON-NLS-1$
            // The LAST write is what the model ends up with, and only the end state can make
            // another language out of date. Writing 'New' and then putting 'Old' back leaves
            // the property exactly as it was, so nothing behind it went stale.
            textAfter.put(key, change.localizedValue == null ? "" : change.localizedValue); //$NON-NLS-1$
        }
    }

    /**
     * Identity of one (receiver, feature, language) triple.
     * <p>
     * The receiver is part of it because a form call writes the same feature name on DIFFERENT
     * objects (a title on the member and one on its extInfo, or on two different items), and the
     * language because that is what a single change writes.
     */
    private static String preStateKey(EObject target, PreparedChange change)
    {
        return propertyKey(target, change) + "/" + change.language(); //$NON-NLS-1$
    }

    /**
     * Whether this call left that (receiver, feature, language) holding DIFFERENT text than it
     * found there. Empty before means there was nothing to make out of date; equal before and
     * after means the value never moved, however many writes passed through it.
     */
    private boolean replaced(String key)
    {
        String before = textBefore.get(key);
        return before != null && !before.isEmpty() && !before.equals(textAfter.get(key));
    }

    /** Identity of one PROPERTY - one receiver's one feature; staleness is decided per property. */
    private static String propertyKey(EObject target, PreparedChange change)
    {
        return System.identityHashCode(target) + "#" + change.feature().getName(); //$NON-NLS-1$
    }

    /**
     * Reads the localized maps of the just-applied changes. Call INSIDE the write transaction,
     * AFTER the changes are applied.
     */
    @SuppressWarnings("unchecked")
    void collectWithLocales(EObject target, List<PreparedChange> changes, List<String> declaredCodes,
        List<String> inUse)
    {
        for (PreparedChange change : changes)
        {
            if (!change.isLocalized())
            {
                continue;
            }
            wrote = true;
            languagesUsed.add(change.language());
            writtenByProperty.computeIfAbsent(propertyKey(target, change), k -> new LinkedHashSet<>())
                .add(change.language());
            unusedLocale |= declaredCodes.contains(change.language())
                && !inUse.contains(change.language());
            Object map = target.eGet(change.feature());
            if (!(map instanceof EMap))
            {
                continue;
            }
            Map<String, String> present = ((EMap<String, String>)map).map();
            collectTranslations(target, change, declaredCodes, inUse, present);
        }
    }

    private void collectTranslations(EObject target, PreparedChange change, List<String> declaredCodes,
        List<String> inUse, Map<String, String> present)
    {
        // MISSING and STALE ask different questions, so they read different sets. Owing a
        // NEW translation is what the in-use rule is about: a language the configuration
        // itself is not named in is one nobody is translating into, and nagging about it
        // is what the rule forbids. Text that is ALREADY THERE is not owed - it exists,
        // and this call just made it describe the old value - so staleness is asked about
        // every DECLARED language: whoever wrote that text is translating into it,
        // whatever the configuration's own synonym says.
        for (String declared : declaredCodes)
        {
            String value = present.get(declared);
            if (value == null || value.isEmpty())
            {
                if (inUse.contains(declared))
                {
                    missing.add(declared);
                }
            }
            else if (!declared.equals(change.language()) && replaced(preStateKey(target, change)))
            {
                // It HAS text, this call did not write it, and the language it DID write
                // already had text of its own: the value CHANGED, so the others now say
                // what the object used to be called. Invisible to a "missing" list - the
                // value is there, it is just the OLD one. (Had this call merely filled in a
                // language that was empty, nothing would have gone stale - see
                // rememberPreState.)
                staleByProperty.computeIfAbsent(propertyKey(target, change),
                    k -> new LinkedHashSet<>()).add(declared);
            }
        }
    }

    /**
     * Appends the report to a result: the locale used (only when this call used exactly ONE -
     * see {@link #singleLanguage()}) and the declared locales still without a translation. A
     * no-op when no localized property was written, so the ABSENCE of both fields is what tells
     * a caller nothing localized was touched.
     */
    void addTo(ToolResult result)
    {
        if (!wrote)
        {
            return;
        }
        String only = singleLanguage();
        if (only != null)
        {
            result.put(KEY_LANGUAGE, only);
        }
        result.put(KEY_LOCALES_MISSING, missing());
        List<String> stillOld = staleLocales();
        if (!stillOld.isEmpty())
        {
            result.put(KEY_LOCALES_STALE, stillOld);
        }
        if (unusedLocale)
        {
            // Legal, but worth a question: the configuration's own synonym has no text for that
            // language, so this may be a single-language build or one that does not support it
            // yet. The caller's agent should ask rather than quietly populate it.
            result.put(KEY_LOCALE_UNUSED, true);
        }
    }

    /**
     * The locales that CARRY TEXT this call did not rewrite - the old wording of a property
     * whose other language just changed.
     * <p>
     * Decided PER PROPERTY. A call that changes {@code title} in en and {@code toolTip} in fr
     * leaves title.fr and toolTip.en behind: excluding every language the call touched anywhere
     * would hide both. Only the property's OWN written locales are excluded, so translating en
     * and fr of the SAME property in one call still leaves neither of them behind.
     *
     * @return the codes, deduplicated across properties, never {@code null}
     */
    List<String> staleLocales()
    {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, Set<String>> entry : staleByProperty.entrySet())
        {
            Set<String> left = new LinkedHashSet<>(entry.getValue());
            left.removeAll(writtenByProperty.getOrDefault(entry.getKey(), Set.of()));
            out.addAll(left);
        }
        return new ArrayList<>(out);
    }

    /**
     * The single locale every localized property was written under, or {@code null} when this
     * call used more than one (echoing one of them would misdescribe the others).
     */
    String singleLanguage()
    {
        return languagesUsed.size() == 1 ? languagesUsed.iterator().next() : null;
    }

    List<String> missing()
    {
        return new ArrayList<>(missing);
    }
}
