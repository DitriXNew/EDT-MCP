/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The names a platform lookup scanned, and the "not found" banner built from them.
 *
 * <p>It exists because the old banner listed the FIRST 30 names the provider happened to hand out
 * and called them "Available types" - and on a metadata-aware platform those first 30 are exactly
 * the names the lookup could not resolve. An answer that says "Type not found: CatalogObject" and
 * then lists {@code CatalogObject} among the available types sends a caller round a loop of
 * equivalent retries (issue #355). So a name earns its place twice: it is only COLLECTED if the
 * lookup would resolve it, and only PRINTED if it still passes {@link #resolvable} - a real
 * resolution attempt, affordable because it runs on the few dozen names about to be shown rather
 * than on the whole vocabulary. The index also counts everything it saw (a bare "first 30 ... more
 * available" hid the scale) and puts the names CLOSE to what was asked first - a miss is far more
 * often a spelling than a wrong concept.
 *
 * <p>Fed while the single scan over the provider's descriptions runs, so the banner costs no second
 * pass. Pure string logic with no platform dependency, hence unit-testable.
 */
final class PlatformNameIndex
{
    /** How many names the banner lists as a sample of what is available. */
    static final int SAMPLE_LIMIT = 30;

    /**
     * How many candidates are kept for the printed list. Far more than {@link #SAMPLE_LIMIT},
     * because a candidate that fails the resolvability check at render time is dropped and the list
     * has to stay full - and a run of failures at the head of the scan must not be able to exhaust
     * the pool while thousands of good names sit behind it. Names are short strings; holding them
     * costs nothing next to the resolution that {@link PlatformSuggestions#VERIFY_ATTEMPT_LIMIT} actually bounds.
     */
    private static final int CANDIDATE_LIMIT = 2000;

    /**
     * Every character a consumer may read as a line break, not just CR/LF.
     *
     * <p>"Line" has to be taken as widely as the READERS take it. A Java {@code BufferedReader}
     * breaks on CR/LF only, but the banner is parsed elsewhere - the tool's own e2e checks are
     * Python, and {@code str.splitlines()} additionally breaks on VT, FF, the three information
     * separators, NEL and the Unicode line/paragraph separators. Flattening only CR/LF would leave
     * exactly those consumers a working forgery, so the whole {@code splitlines} set is covered.
     * Written as {@code \\uXXXX} escapes deliberately: a raw U+2028 in a Java source file is itself
     * a line terminator to the compiler.
     */
    static final Pattern LINE_BREAK =
        Pattern.compile("[\\r\\n\\u000B\\f\\u001C\\u001D\\u001E\\u0085\\u2028\\u2029]+"); //$NON-NLS-1$

    private final List<String> samples = new ArrayList<>();

    /**
     * The names already counted. The platform genuinely publishes the same name twice - two distinct
     * types can share one Russian name - so without this the total over-reports and one name can eat
     * two suggestion slots.
     */
    private final Set<String> seen = new HashSet<>();

    private final PlatformSuggestions matches;

    private int total;

    /** Why the query failed - see {@link MissReason}. */
    private MissReason missReason = MissReason.UNKNOWN_NAME;

    /**
     * Why a lookup came back empty. The three are NOT interchangeable: each one sends the caller
     * somewhere different, and answering with the wrong one is the class of defect this whole file
     * exists to remove.
     */
    enum MissReason
    {
        /** The platform does not publish this name at all. Offer the vocabulary. */
        UNKNOWN_NAME,
        /**
         * A type SET the platform does publish, which unions other types and declares no members of
         * its own ({@code AnyRef} / {@code ЛюбаяСсылка}). Nothing to render, ever - a retry cannot
         * help, so send the caller to the sets it unions.
         */
        DOCUMENTS_NOTHING,
        /**
         * A type SET that DOES name a documented target, registered in the provider, which still
         * could not be resolved. Nothing is known to be missing from the platform here - the model
         * may simply not be fully loaded - so a retry is a reasonable next step.
         */
        TARGET_UNRESOLVED
    }

    /**
     * An index that trusts what it is fed. For a caller that has no way to re-check a name.
     *
     * @param query the name that was looked up (used to rank the suggestions)
     */
    PlatformNameIndex(String query)
    {
        this(query, null);
    }

    /**
     * @param query the name that was looked up (used to rank the suggestions)
     * @param resolvable the final check applied to each name before it is PRINTED, or {@code null}
     *            to print what was collected
     */
    PlatformNameIndex(String query, Predicate<String> resolvable)
    {
        this.matches = new PlatformSuggestions(query, resolvable);
    }

    /**
     * Records one name the lookup WOULD resolve. Names that resolve to nothing must not be passed:
     * the whole point of the index is that everything it lists is a name a caller can actually ask
     * for.
     *
     * <p>A name carrying a line break is refused HERE, at intake, rather than filtered later. The
     * banner cannot advertise it (see {@link PlatformSuggestions#verified}), so it is not a name that answers - the
     * same category as a type set that documents nothing. Filtering it downstream instead would
     * leave it holding a candidate slot, a suggestion slot, and a place in the total, and worse:
     * a poisoned name matching the query by prefix makes the strong suggestion bucket non-empty,
     * which SUPPRESSES the typo bucket that held the real answer.
     *
     * @param name the resolvable name, ignored when blank
     */
    void accept(String name)
    {
        if (name == null || name.isEmpty() || LINE_BREAK.matcher(name).find()
            || !seen.add(name.toLowerCase(Locale.ROOT)))
        {
            return;
        }
        total++;
        if (samples.size() < CANDIDATE_LIMIT)
        {
            samples.add(name);
        }
        matches.collectSuggestion(name);
    }

    /**
     * Records that the query named a type set the platform documents NOTHING for - it unions other
     * types and declares no members of its own. Such a name is deliberately absent from
     * {@link #accept} (it is not a name that answers), so without this the caller would be told it
     * does not exist at all, which is a different - and wrong - diagnosis.
     */
    void markDocumentsNothing()
    {
        // Never downgrade TARGET_UNRESOLVED: see markTargetUnresolved.
        if (missReason == MissReason.UNKNOWN_NAME)
        {
            missReason = MissReason.DOCUMENTS_NOTHING;
        }
    }

    /**
     * Records that the query named a type set whose documented target IS registered and still could
     * not be resolved. Distinct from {@link #markDocumentsNothing()} on purpose: only one of the two
     * is entitled to tell the caller the platform has nothing to say about this name.
     *
     * <p>It also OVERRIDES a {@code DOCUMENTS_NOTHING} already recorded, in the rare case where one
     * name matched two descriptions and each failed differently. "The platform documents nothing for
     * it" is an assertion about the platform; "we could not reach it" is an admission about us. When
     * one registration demonstrably named a target, the first statement is false, and a false
     * explanation is exactly what this file exists to stop shipping.
     */
    void markTargetUnresolved()
    {
        missReason = MissReason.TARGET_UNRESOLVED;
    }

    /** @return why the lookup failed; {@link MissReason#UNKNOWN_NAME} unless something marked it */
    MissReason missReason()
    {
        return missReason;
    }

    /** @return how many resolvable names the scan saw */
    int total()
    {
        return total;
    }

    /**
     * Builds the soft "not found" banner. It begins with the {@code "Error: "} token that
     * {@link PlatformDocumentationService#isNotFoundBanner} recognises, so the tool can turn it into
     * a real {@code ToolResult.error} while keeping the actionable body.
     *
     * @param subject the not-found phrase incl. trailing separator (e.g. {@code "Type not found: "})
     * @param name the looked-up name, appended after {@code subject}
     * @param itemsLabel the plural noun for the heading (e.g. {@code "types"})
     * @param hint a closing sentence naming the next step, or {@code null} for none
     * @return the rendered banner
     */
    String buildNotFoundBanner(String subject, String name, String itemsLabel, String hint)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("Error: ").append(subject).append(oneLine(name)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        List<String> suggestions = matches.suggestions();
        if (!suggestions.isEmpty())
        {
            sb.append("Did you mean: ").append(String.join(", ", suggestions)).append("?\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        if (total == 0)
        {
            sb.append("(no ").append(itemsLabel).append(" found - provider may be empty)\n"); //$NON-NLS-1$ //$NON-NLS-2$
            return sb.toString();
        }

        List<String> listed = matches.verified(PlatformSuggestions.strided(samples, PlatformSuggestions.VERIFY_ATTEMPT_LIMIT), SAMPLE_LIMIT);
        if (listed.isEmpty())
        {
            // The provider is NOT empty - it published `total` names - but not one of the ones
            // tried could be resolved. Saying "may be empty" here would be a false diagnosis, and
            // dropping the hint would leave the caller with no next step at the moment it needs one
            // most. State what actually happened and still point somewhere.
            sb.append("(").append(total).append(" candidate ").append(itemsLabel) //$NON-NLS-1$ //$NON-NLS-2$
                .append(" were found, but none of the ones checked could be resolved - the " //$NON-NLS-1$
                    + "platform model may not be fully loaded yet)\n"); //$NON-NLS-1$
            if (hint != null && !hint.isEmpty())
            {
                sb.append('\n').append(hint).append('\n');
            }
            return sb.toString();
        }

        // "N of TOTAL" rather than the old "first N ... (more available)": a caller - and an agent
        // in particular - needs to know whether it is looking at a sample of 30 or at everything.
        // TOTAL is the count of names this lookup CONSIDERED - deduplicated, and already without
        // the ones that answer nothing (AnyRef) - not everything the provider publishes, so it is
        // not called "published". Claiming the wider number would be the same kind of small lie
        // this banner exists to remove.
        sb.append("Available ").append(itemsLabel).append(" (").append(listed.size()) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" shown of ").append(total).append(" candidate names, English and Russian; ") //$NON-NLS-1$ //$NON-NLS-2$
            .append("every name listed here resolves):\n"); //$NON-NLS-1$
        for (String item : listed)
        {
            sb.append("- ").append(item).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hint != null && !hint.isEmpty())
        {
            sb.append('\n').append(hint).append('\n');
        }
        return sb.toString();
    }

    /**
     * The looked-up name, flattened to a single line, for echoing back into the banner.
     *
     * <p>The name comes straight from the caller, and the banner is a LINE-STRUCTURED document
     * whose {@code "- "} bullets carry a promise ("every name listed here resolves") that
     * consumers parse. A name containing newlines could therefore forge its own bullet and get a
     * non-resolving name counted under that promise - the tool's own e2e parser reads every
     * {@code "- "} line. Echoing the bad value is worth keeping; letting it choose the shape of
     * the answer is not.
     */
    static String oneLine(String name)
    {
        return name == null ? "" : LINE_BREAK.matcher(name).replaceAll(" ").trim(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    List<String> suggestions()
    {
        return matches.suggestions();
    }
}
