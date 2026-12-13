/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Collects and verifies bounded prefix, substring and spelling suggestions. */
final class PlatformSuggestions
{
    PlatformSuggestions(String query, Predicate<String> resolvable)
    {
        this.query = query == null ? "" : query.trim(); //$NON-NLS-1$
        this.resolvable = resolvable;
    }

    /**
     * How many candidates may be RESOLVED while filling the printed list. This, not the pool size,
     * is the real cost bound: each attempt loads a platform resource.
     */
    static final int VERIFY_ATTEMPT_LIMIT = PlatformNameIndex.SAMPLE_LIMIT * 4;

    /** How many "did you mean" candidates the banner offers. */
    private static final int SUGGESTION_LIMIT = 8;

    /**
     * How many candidates each suggestion bucket holds. Generous on purpose, and for the same
     * reason {@link PlatformNameIndex#CANDIDATE_LIMIT} is: the pool size is not the cost. At its old value of three
     * times the offered count, a run of unresolvable names sharing the query's prefix filled the
     * bucket outright, and the resolvable prefix match behind them was never even KEPT -
     * {@code suggestions()} was then left holding 24 entries that all failed verification, with no
     * way to reach the good one. Names are short strings; what actually costs anything is
     * {@link #VERIFY_ATTEMPT_LIMIT}, which bounds the RESOLUTIONS however many were retained.
     */
    private static final int SUGGESTION_CANDIDATE_LIMIT = SUGGESTION_LIMIT * 64;

    /** How many single-character edits a name may be from the query and still be offered. */
    private static final int MAX_TYPO_DISTANCE = 2;

    /**
     * The shortest query eligible for typo matching. Within two edits of a four-letter query sits a
     * good part of the vocabulary, so below this the suggestions would be noise, not help.
     */
    private static final int MIN_TYPO_QUERY_LENGTH = 5;

    final String query;

    /**
     * The last word on whether a name really answers a lookup - applied to the handful of names the
     * banner is about to PRINT, never to the whole vocabulary.
     *
     * <p>Cheap structural checks decide what to collect ({@code isDocumentable}), but a check that
     * cannot lie has to actually resolve the name, and resolving thousands of descriptions on the
     * UI thread for one error message is not affordable. Verifying only what is printed costs a few
     * dozen resolutions and makes the printed list PROVABLY usable, which is the whole point: a
     * caller must be able to take any name off this list and query it.
     */
    final Predicate<String> resolvable;

    /** Candidates that START with the query - the likeliest correction, so they are offered first. */
    private final List<String> prefixHits = new ArrayList<>();

    /** Candidates the query contains, or that it qualifies with a dot ({@code CatalogObject.X}). */
    private final List<String> otherHits = new ArrayList<>();

    /**
     * Candidates within {@link #MAX_TYPO_DISTANCE} edits of the query - the last resort, offered only
     * when nothing above matched, so a plain misspelling still gets an answer.
     */
    private final List<String> typoHits = new ArrayList<>();

    /** @return the "did you mean" candidates, best first, capped at {@link #SUGGESTION_LIMIT} */
    List<String> suggestions()
    {
        // The typo bucket is a LAST resort: a name related to the query by substring or qualification
        // is a better guess than one that merely looks similar, and mixing them would bury it.
        //
        // "Last resort" has to be decided on what the strong bucket YIELDS, not on what it contains.
        // Deciding on its raw contents let a single unresolvable name that happens to share the
        // query's prefix suppress the whole typo fallback: query ValueTabel, one broken
        // ValueTabelBroken in the provider, and the resolvable ValueTable never gets offered - the
        // banner drops its "Did you mean" exactly where a misspelling needed one. The second pass
        // costs a verification round only when the first produced nothing at all.
        // Each bucket is strided SEPARATELY and only then concatenated, so the ranking survives:
        // every prefix match still precedes every substring match, while inside a bucket the
        // attempts spread across it instead of piling onto its head. Order WITHIN a bucket carries
        // no meaning (it is provider order), so spreading costs nothing - and it is what stops a
        // contiguous run of unresolvable names from consuming the whole verification budget.
        //
        // Strided by the ATTEMPT budget, not by how many names are offered. Those are different
        // numbers and using the wrong one silently defeats the spread: with SUGGESTION_LIMIT the
        // stride over a 201-name bucket is 26, so the first pass visits 8 entries and the good name
        // at the tail is reached only after ~150 attempts - past the budget, never tried. The
        // stride has to be sized so ONE pass spans the pool within the attempts available.
        //
        // The budget is CAPPED for the first bucket and INHERITED by the second. Ranked first does
        // not mean entitled to everything: 120 unresolvable prefix matches would otherwise consume
        // the whole allowance and a query like `CatalogObject.Currencies` would lose the base-type
        // hint sitting in otherHits - the single most useful suggestion this banner has, dropped
        // because unrelated broken names happened to sort ahead of it. Hence the cap.
        //
        // But a cap on the first must not become a cap on the second. Splitting the budget in two
        // fixed halves protected otherHits from a greedy prefix bucket and then threw away the
        // unused half whenever prefixHits was small or empty - so otherHits could run out of
        // attempts while half the allowance had never been spent by anyone. The second pass gets
        // everything the first did not use: the guarantee is a FLOOR for otherHits, not a ceiling.
        int share = Math.max(1, VERIFY_ATTEMPT_LIMIT / 2);
        Pass prefixPass = verifyPass(strided(prefixHits, share), SUGGESTION_LIMIT, share);
        List<String> best = new ArrayList<>(prefixPass.names);
        if (best.size() < SUGGESTION_LIMIT)
        {
            int left = Math.max(share, VERIFY_ATTEMPT_LIMIT - prefixPass.attempts);
            best.addAll(
                verifyPass(strided(otherHits, left), SUGGESTION_LIMIT - best.size(), left).names);
        }
        return best.isEmpty()
            ? verified(strided(typoHits, VERIFY_ATTEMPT_LIMIT), SUGGESTION_LIMIT) : best;
    }

    /**
     * The sample pool reordered so that a bounded number of attempts SPANS it, instead of walking
     * its head.
     *
     * <p>{@link #VERIFY_ATTEMPT_LIMIT} is a real cost bound - each attempt loads a platform resource
     * on the UI thread - so it cannot simply be raised to "however many the pool holds": that is
     * thousands of loads for one error message. But taking the candidates in provider order spends
     * the whole budget on the first {@code VERIFY_ATTEMPT_LIMIT} entries, and unresolvable entries
     * arrive CLUSTERED - one malformed package, one version-incompatible group, all published
     * together. A single such block at the head then hides every good name behind it and the banner
     * reports that nothing checked could be resolved, while thousands of usable names sat unvisited.
     *
     * <p>Striding by {@code ceil(pool / budget)} makes the FIRST pass visit about {@code budget}
     * entries spread across the entire pool, so the search is never confined to the head and no
     * contiguous block can monopolise it. The later offsets fill in the gaps if the budget allows.
     * Exactly the same number of attempts; only their placement changes.
     *
     * <p>Order is meaningless for this list - it is a sample of what is available - so scattering it
     * costs nothing. It is applied ONLY to the sample: in {@link #suggestions()} the order IS the
     * ranking (best guess first), and scattering that would be a downgrade.
     *
     * @param pool the candidates, in the order the provider published them
     * @param budget how many of them may actually be resolved
     * @return the same names, ordered so a budget-sized prefix spans the pool
     */
    static List<String> strided(List<String> pool, int budget)
    {
        int stride = (pool.size() + Math.max(1, budget) - 1) / Math.max(1, budget);
        if (stride <= 1)
        {
            return pool;
        }
        List<String> spread = new ArrayList<>(pool.size());
        for (int offset = 0; offset < stride; offset++)
        {
            for (int i = offset; i < pool.size(); i += stride)
            {
                spread.add(pool.get(i));
            }
        }
        return spread;
    }

    /**
     * The first {@code limit} names of {@code candidates} that pass {@link #resolvable}. This is the
     * one place a name becomes something the banner will show, so it is the one place the promise
     * "every name here answers a lookup" is kept.
     *
     * <p>A name carrying a line break is DROPPED rather than flattened, and unlike the echoed query
     * that is not a matter of taste. The query is echoed to show the caller what was asked, so
     * flattening it keeps it useful; a listed name is a name the caller is invited to copy and
     * query, so a flattened one would be a different string that no longer resolves - breaking the
     * exact promise the list makes. {@link PlatformNameIndex#accept} already refuses such names, so this is the
     * backstop on the choke point where the promise is actually made, for any future feed.
     */
    List<String> verified(List<String> candidates, int limit)
    {
        return verifyPass(candidates, limit, VERIFY_ATTEMPT_LIMIT).names;
    }

    /** What one verification pass produced, and what it COST - the caller needs both to divide a
     * shared budget without wasting it. */
    private static final class Pass
    {
        final List<String> names;

        final int attempts;

        Pass(List<String> names, int attempts)
        {
            this.names = names;
            this.attempts = attempts;
        }
    }

    /**
     * As {@link #verified(List, int)}, with an explicit ceiling on the RESOLUTIONS this pass may
     * spend. Separate from {@code limit}, which counts results: a caller that verifies two ranked
     * pools in turn has to be able to stop the first from eating the allowance the second needs.
     *
     * @param candidates the names to check, best first
     * @param limit how many verified names to collect
     * @param attemptLimit how many resolutions this pass may attempt
     * @return the names that passed, in the order given
     */
    private Pass verifyPass(List<String> candidates, int limit, int attemptLimit)
    {
        List<String> kept = new ArrayList<>();
        int attempts = 0;
        for (String candidate : candidates)
        {
            if (kept.size() >= limit || attempts >= attemptLimit)
            {
                break;
            }
            if (PlatformNameIndex.LINE_BREAK.matcher(candidate).find())
            {
                continue;
            }
            attempts++;
            if (accepts(candidate))
            {
                kept.add(candidate);
            }
        }
        return new Pass(kept, attempts);
    }

    /**
     * Whether one candidate survives the resolvability check. A candidate that THROWS is simply
     * dropped: the verifier resolves arbitrary provider entries sampled next to the query, and one
     * malformed or version-incompatible description among them must cost that name its place in the
     * list - not abort the whole answer and turn every miss into a failed request.
     */
    private boolean accepts(String candidate)
    {
        if (resolvable == null)
        {
            return true;
        }
        try
        {
            return resolvable.test(candidate);
        }
        catch (RuntimeException | LinkageError e) // NOSONAR one bad entry must not sink the banner
        {
            return false;
        }
    }

    /**
     * Sorts a name into the suggestion buckets when it is close to the query: it starts with the
     * query, contains it, or the query QUALIFIES it - {@code CatalogObject.Currencies} names a
     * concrete metadata type whose documentation lives on {@code CatalogObject}. The qualifying
     * direction demands the dot: a bare substring test let a two-syllable type name like
     * {@code Type} be offered for any query that happened to contain the word.
     */
    void collectSuggestion(String name)
    {
        if (query.isEmpty())
        {
            return;
        }
        String lowerName = name.toLowerCase(Locale.ROOT);
        String lowerQuery = query.toLowerCase(Locale.ROOT);
        rank(name, lowerName, lowerQuery);
    }

    private void rank(String name, String lowerName, String lowerQuery)
    {
        if (lowerName.equals(lowerQuery))
        {
            // The caller is being told this name was NOT found; offering it back would be the very
            // loop this class exists to break.
            return;
        }
        if (lowerName.startsWith(lowerQuery))
        {
            // Each bucket is capped SEPARATELY, and the scan goes on regardless. Stopping the whole
            // collection once the prefix bucket filled was the same mistake as picking the bucket by
            // its raw contents, one step earlier: the weaker buckets are the FALLBACK for when every
            // strong candidate fails verification, and a scan that returned here left them empty for
            // good - 24 unresolvable prefix matches at the head of the provider's output and the
            // banner had no "Did you mean" to give, however many usable names came later. The work
            // this used to skip is two lowercase comparisons; the resolution attempts are what cost
            // anything, and those are bounded elsewhere.
            if (prefixHits.size() < SUGGESTION_CANDIDATE_LIMIT)
            {
                prefixHits.add(name);
            }
        }
        else if ((lowerName.contains(lowerQuery) || lowerQuery.startsWith(lowerName + '.'))
            && otherHits.size() < SUGGESTION_CANDIDATE_LIMIT)
        {
            otherHits.add(name);
        }
        else if (typoHits.size() < SUGGESTION_CANDIDATE_LIMIT && isTypoOf(lowerName, lowerQuery))
        {
            typoHits.add(name);
        }
    }

    /**
     * Whether {@code name} is within {@link #MAX_TYPO_DISTANCE} single-character edits of the query -
     * the misspelling case none of the substring rules catch ({@code ValueTabel} -> {@code ValueTable}
     * shares no useful prefix and contains nothing).
     *
     * <p>Gated on the length difference first, which is the whole reason this is affordable: a name
     * that cannot possibly be within the bound is rejected without any character work, so the scan
     * stays a few string compares per name rather than a matrix per name.
     */
    private static boolean isTypoOf(String name, String query)
    {
        if (Math.abs(name.length() - query.length()) > MAX_TYPO_DISTANCE
            || query.length() < MIN_TYPO_QUERY_LENGTH)
        {
            return false;
        }
        return editDistanceWithin(name, query, MAX_TYPO_DISTANCE);
    }

    /**
     * Bounded Levenshtein: {@code true} when {@code a} and {@code b} are at most {@code max} edits
     * apart. Abandons a row as soon as every cell in it exceeds {@code max}, so a distant pair costs
     * a fraction of the full matrix.
     */
    private static boolean editDistanceWithin(String a, String b, int max)
    {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++)
        {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++)
        {
            current[0] = i;
            int rowBest = current[0];
            for (int j = 1; j <= b.length(); j++)
            {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
                rowBest = Math.min(rowBest, current[j]);
            }
            if (rowBest > max)
            {
                return false;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()] <= max;
    }
}
