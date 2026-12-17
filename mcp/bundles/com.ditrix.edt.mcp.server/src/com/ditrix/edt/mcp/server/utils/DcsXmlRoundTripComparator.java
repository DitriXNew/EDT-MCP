/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlChildPaths.childElements;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChildPaths.childPath;
import static com.ditrix.edt.mcp.server.utils.DcsXmlChildPaths.contentFree;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.canonicalAttributes;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.directText;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.expandedName;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.localName;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.newlyNil;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.sameName;
import static com.ditrix.edt.mcp.server.utils.DcsXmlFingerprint.hash;
import static com.ditrix.edt.mcp.server.utils.DcsXmlFingerprint.mix;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.w3c.dom.Element;

/**
 * Asymmetric semantic comparison for DCS XML imports. The submitted document must embed into the
 * EDT re-serialization, while elements/attributes/defaults that EDT adds are deliberately ignored.
 * Namespace prefixes, attribute order and inter-element formatting whitespace are not content
 * identities.
 */
public final class DcsXmlRoundTripComparator
{

    /** Caps adversarial repeated-sibling matching inside the model write transaction. */
    private static final long MAX_WORK_UNITS = 20_000_000L;

    private DcsXmlRoundTripComparator()
    {
        // utility class
    }

    /**
     * Returns the first submitted XML path whose content cannot be found in the re-serialization.
     * Extra elements and attributes in {@code serialized} are allowed, except a newly introduced
     * {@code xsi:nil="true"}, which changes the submitted element's value.
     * A content-free element (no attributes, children or text) may be omitted: EDT drops empty
     * containers such as {@code groupItems} or {@code selection}, and it carries nothing to lose.
     *
     * @param submitted caller's complete XML document
     * @param serialized EDT serialization after import
     * @return first missing path, or {@code null} when no submitted content was lost
     * @throws IllegalArgumentException when an input is not well-formed XML or the bounded
     * comparison budget is exceeded
     */
    public static String firstMissingPath(String submitted, String serialized)
    {
        Element expected = DcsXmlDocument.parse(submitted, "submitted").getDocumentElement(); //$NON-NLS-1$
        Element actual = DcsXmlDocument.parse(serialized, "re-serialized").getDocumentElement(); //$NON-NLS-1$
        Comparison comparison = new Comparison();
        if (comparison.matches(expected, actual))
        {
            return null;
        }
        return comparison.firstMissing(expected, actual, "/" + localName(expected)); //$NON-NLS-1$
    }

    private static final class Comparison
    {
        private final IdentityHashMap<Element, NodeInfo> infos = new IdentityHashMap<>();
        private final IdentityHashMap<Element, IdentityHashMap<Element, MatchResult>> results =
            new IdentityHashMap<>();
        private long workUnits;

        boolean matches(Element expected, Element actual)
        {
            IdentityHashMap<Element, MatchResult> actualResults = results.computeIfAbsent(expected,
                ignored -> new IdentityHashMap<>());
            MatchResult cached = actualResults.get(actual);
            if (cached != null)
            {
                return cached.matches;
            }

            consume(1);
            NodeInfo expectedInfo = info(expected);
            NodeInfo actualInfo = info(actual);
            if (!sameName(expected, actual) || DcsXmlDocument.firstAttributeMismatch(expected, actual) != null
                || newlyNil(expected, actual) || !expectedInfo.text.equals(actualInfo.text))
            {
                actualResults.put(actual, MatchResult.NO_MATCH);
                return false;
            }

            // This is the degenerate asymmetric case: the submitted element asserts its own name,
            // attributes and exact direct text, but no descendant content. Once those assertions
            // pass above, every non-nil child EDT materializes is enrichment by definition. Do not
            // send the empty side through descendant fingerprinting or augmentation.
            if (expectedInfo.children.isEmpty())
            {
                int[] actualMatches = new int[actualInfo.children.size()];
                Arrays.fill(actualMatches, -1);
                MatchResult result = new MatchResult(true,
                    new ChildMatching(actualMatches, new boolean[0]));
                actualResults.put(actual, result);
                return true;
            }

            ChildMatching children = new ChildMatcher().matchChildren(expectedInfo.children, actualInfo.children);
            MatchResult result = new MatchResult(children.allExpectedMatched(), children);
            actualResults.put(actual, result);
            return result.matches;
        }

        private final class ChildMatcher
        {
            private ChildMatching matchChildren(List<Element> expected, List<Element> actual)
            {
                int[] actualMatches = new int[actual.size()];
                Arrays.fill(actualMatches, -1);
                boolean[] fixedActual = new boolean[actual.size()];
                boolean[] expectedMatched = new boolean[expected.size()];
                Map<String, Integer> actualNameCounts = nameCounts(actual);
                matchUnique(expected, actual, actualMatches, fixedActual, expectedMatched, actualNameCounts);
                matchExact(expected, actual, actualMatches, fixedActual, expectedMatched);
                matchRemaining(expected, actual, actualMatches, fixedActual, expectedMatched);
                Arrays.fill(expectedMatched, false);
                for (int expectedIndex : actualMatches)
                {
                    if (expectedIndex >= 0) expectedMatched[expectedIndex] = true;
                }
                for (int i = 0; i < expected.size(); i++)
                {
                    Element element = expected.get(i);
                    // EDT's DCS serializer skips empty containers (groupItems, selection, ...).
                    // A surviving counterpart must still pass the normal checks (especially xsi:nil).
                    if (!expectedMatched[i] && !actualNameCounts.containsKey(expandedName(element))
                        && contentFree(element))
                    {
                        expectedMatched[i] = true;
                    }
                }
                return new ChildMatching(actualMatches, expectedMatched);
            }

            private void matchUnique(List<Element> expected, List<Element> actual, int[] actualMatches,
                boolean[] fixedActual, boolean[] expectedMatched, Map<String, Integer> actualNameCounts)
            {
                // A sole same-name sibling has exactly one possible counterpart. Pair it directly,
                // before descendant features are considered; in particular this makes a bare submitted
                // polymorphic item meet the enriched item EDT materializes without depending on a
                // non-empty descendant shortlist.
                Map<String, Integer> expectedNameCounts = nameCounts(expected);
                Map<String, Integer> soleActualByName = new HashMap<>();
                for (int actualIndex = 0; actualIndex < actual.size(); actualIndex++)
                {
                    String name = expandedName(actual.get(actualIndex));
                    if (actualNameCounts.get(name) == 1) soleActualByName.put(name, actualIndex);
                }
                for (int expectedIndex = 0; expectedIndex < expected.size(); expectedIndex++)
                {
                    String name = expandedName(expected.get(expectedIndex));
                    Integer actualIndex = soleActualByName.get(name);
                    if (expectedNameCounts.get(name) == 1 && actualIndex != null
                        && matches(expected.get(expectedIndex), actual.get(actualIndex)))
                    {
                        actualMatches[actualIndex] = expectedIndex;
                        fixedActual[actualIndex] = true;
                        expectedMatched[expectedIndex] = true;
                    }
                }
            }

            private void matchExact(List<Element> expected, List<Element> actual, int[] actualMatches,
                boolean[] fixedActual, boolean[] expectedMatched)
            {
                // Reserve canonical-equivalent subtrees first. Besides being linear for the normal
                // round trip, this prevents a submitted subset from stealing its richer sibling's exact
                // counterpart.
                Map<Fingerprint, ArrayDeque<Integer>> exactActual = new HashMap<>();
                for (int actualIndex = 0; actualIndex < actual.size(); actualIndex++)
                {
                    if (fixedActual[actualIndex]) continue;
                    exactActual.computeIfAbsent(info(actual.get(actualIndex)).fingerprint,
                        ignored -> new ArrayDeque<>()).add(actualIndex);
                }
                for (int expectedIndex = 0; expectedIndex < expected.size(); expectedIndex++)
                {
                    if (expectedMatched[expectedIndex]) continue;
                    ArrayDeque<Integer> candidates = exactActual.get(
                        info(expected.get(expectedIndex)).fingerprint);
                    while (candidates != null && !candidates.isEmpty())
                    {
                        int actualIndex = candidates.removeFirst();
                        if (matches(expected.get(expectedIndex), actual.get(actualIndex))
                            && matches(actual.get(actualIndex), expected.get(expectedIndex)))
                        {
                            actualMatches[actualIndex] = expectedIndex;
                            fixedActual[actualIndex] = true;
                            expectedMatched[expectedIndex] = true;
                            break;
                        }
                    }
                }

            }

            private void matchRemaining(List<Element> expected, List<Element> actual, int[] actualMatches,
                boolean[] fixedActual, boolean[] expectedMatched)
            {
                CandidateIndex candidateIndex = new CandidateIndex(expected, actual, fixedActual);
                List<Integer> remaining = new ArrayList<>();
                for (int expectedIndex = 0; expectedIndex < expected.size(); expectedIndex++)
                {
                    if (!expectedMatched[expectedIndex]) remaining.add(expectedIndex);
                }
                remaining.sort(Comparator
                    .<Integer>comparingInt(index -> info(expected.get(index)).weight).reversed()
                    .thenComparingInt(Integer::intValue));

                for (int expectedIndex : remaining)
                {
                    boolean[] seen = new boolean[actual.size()];
                    augment(expectedIndex, expected, actual, actualMatches, fixedActual, seen,
                        candidateIndex);
                }

            }

            private Map<String, Integer> nameCounts(List<Element> elements)
            {
                Map<String, Integer> result = new HashMap<>();
                for (Element element : elements)
                {
                    result.merge(expandedName(element), 1, Integer::sum);
                }
                return result;
            }

            private boolean augment(int expectedIndex, List<Element> expected, List<Element> actual,
                int[] actualMatches, boolean[] fixedActual, boolean[] seen,
                CandidateIndex candidateIndex)
            {
                List<Integer> preferred = candidateIndex.candidates(expectedIndex);
                if (augmentCandidates(expectedIndex, expected, actual, actualMatches, fixedActual, seen,
                    candidateIndex, preferred))
                {
                    return true;
                }

                // Descendant features are an acceleration hint, not part of the asymmetric contract.
                // Always retain a same-name fallback so an EDT-added child or attribute can never prune
                // the richer counterpart before matches() gets to evaluate it.
                return augmentCandidates(expectedIndex, expected, actual, actualMatches, fixedActual,
                    seen, candidateIndex, candidateIndex.fallbackCandidates(expectedIndex, preferred));
            }

            private boolean augmentCandidates(int expectedIndex, List<Element> expected,
                List<Element> actual, int[] actualMatches, boolean[] fixedActual, boolean[] seen,
                CandidateIndex candidateIndex, List<Integer> candidates)
            {
                Element expectedElement = expected.get(expectedIndex);
                // Claim an available close counterpart before attempting a reassignment chain. This
                // keeps large reordered collections linear when their discriminating values are sparse.
                return matchPass(expectedIndex, expected, actual, actualMatches, fixedActual, seen,
                    candidateIndex, candidates, expectedElement, false)
                    || matchPass(expectedIndex, expected, actual, actualMatches, fixedActual, seen,
                        candidateIndex, candidates, expectedElement, true);
            }

            private boolean matchPass(int expectedIndex, List<Element> expected,
                List<Element> actual, int[] actualMatches, boolean[] fixedActual, boolean[] seen,
                CandidateIndex candidateIndex, List<Integer> candidates, Element expectedElement,
                boolean occupiedPass)
            {
                for (int actualIndex : candidates)
                {
                    boolean occupied = actualMatches[actualIndex] >= 0;
                    if (fixedActual[actualIndex] || seen[actualIndex]
                        || occupiedPass != occupied)
                    {
                        continue;
                    }
                    Element actualElement = actual.get(actualIndex);
                    if (matches(expectedElement, actualElement))
                    {
                        seen[actualIndex] = true;
                        if (!occupied
                            || augment(actualMatches[actualIndex], expected, actual, actualMatches,
                                fixedActual, seen, candidateIndex))
                        {
                            actualMatches[actualIndex] = expectedIndex;
                            return true;
                        }
                    }
                }
                return false;
            }
        }

        String firstMissing(Element expected, Element actual, String path)
        {
            if (!sameName(expected, actual)) return path;

            String attribute = DcsXmlDocument.firstAttributeMismatch(expected, actual);
            if (attribute != null) return path + "/@" + attribute; //$NON-NLS-1$
            if (newlyNil(expected, actual)) return path + "/@nil"; //$NON-NLS-1$
            if (!info(expected).text.equals(info(actual).text)) return path;

            // Feature pruning can identify an impossible pair without evaluating it. Build its
            // child matching now because the diagnostic still needs the closest surviving shape.
            matches(expected, actual);
            MatchResult result = results.get(expected).get(actual);
            ChildMatching matching = result.children;
            List<Element> expectedChildren = info(expected).children;
            List<Element> actualChildren = info(actual).children;
            for (int expectedIndex = 0; expectedIndex < expectedChildren.size(); expectedIndex++)
            {
                if (matching.expectedMatched[expectedIndex]) continue;
                Element missing = expectedChildren.get(expectedIndex);
                String missingPath = childPath(expectedChildren, expectedIndex, path);
                int counterpart = closestUnmatched(missing, actualChildren, matching.actualMatches);
                return counterpart < 0 ? missingPath
                    : firstMissing(missing, actualChildren.get(counterpart), missingPath);
            }
            return path;
        }

        private int closestUnmatched(Element expected, List<Element> actual, int[] actualMatches)
        {
            Set<Long> expectedFeatures = features(expected);
            int bestIndex = -1;
            int bestMissingFeatures = Integer.MAX_VALUE;
            int bestWeightDifference = Integer.MAX_VALUE;
            for (int actualIndex = 0; actualIndex < actual.size(); actualIndex++)
            {
                Element candidate = actual.get(actualIndex);
                if (actualMatches[actualIndex] >= 0 || !sameName(expected, candidate)) continue;
                Set<Long> actualFeatures = features(candidate);
                int missingFeatures = 0;
                for (long feature : expectedFeatures)
                {
                    if (!actualFeatures.contains(feature)) missingFeatures++;
                }
                int weightDifference = Math.abs(info(expected).weight - info(candidate).weight);
                if (missingFeatures < bestMissingFeatures
                    || missingFeatures == bestMissingFeatures
                        && weightDifference < bestWeightDifference)
                {
                    bestIndex = actualIndex;
                    bestMissingFeatures = missingFeatures;
                    bestWeightDifference = weightDifference;
                }
            }
            return bestIndex;
        }

        private NodeInfo info(Element element)
        {
            NodeInfo cached = infos.get(element);
            if (cached != null) return cached;

            consume(1);
            List<Element> children = childElements(element);
            List<String> attributes = canonicalAttributes(element);
            String text = directText(element);
            int weight = 1 + attributes.size() + (text.isEmpty() ? 0 : 1);
            List<Fingerprint> childFingerprints = new ArrayList<>(children.size());
            for (Element child : children)
            {
                NodeInfo childInfo = info(child);
                weight += childInfo.weight;
                childFingerprints.add(childInfo.fingerprint);
            }
            Collections.sort(childFingerprints);

            long first = hash(0xcbf29ce484222325L, expandedName(element));
            long second = hash(0x9e3779b97f4a7c15L, text);
            first = hash(first, text);
            for (String attribute : attributes)
            {
                first = mix(first, attribute.hashCode());
                second = hash(second, attribute);
            }
            for (Fingerprint child : childFingerprints)
            {
                first = mix(first, child.first);
                second = mix(second, child.second);
            }
            Fingerprint fingerprint = new Fingerprint(first, second, weight, children.size(),
                attributes.size());
            NodeInfo result = new NodeInfo(children, text, weight, fingerprint);
            infos.put(element, result);
            return result;
        }

        private Set<Long> features(Element root)
        {
            Set<Long> result = new HashSet<>();
            ArrayDeque<Element> pending = new ArrayDeque<>();
            pending.push(root);
            while (!pending.isEmpty())
            {
                Element element = pending.pop();
                consume(1);
                NodeInfo node = info(element);
                long name = hash(0x84222325cbf29ce4L, expandedName(element));
                result.add(name);
                if (!node.text.isEmpty()) result.add(mix(name, node.text.hashCode()));
                for (String attribute : canonicalAttributes(element))
                {
                    result.add(mix(name, attribute.hashCode()));
                }
                for (Element child : node.children) pending.push(child);
            }
            return result;
        }

        private void consume(long units)
        {
            workUnits += units;
            if (workUnits > MAX_WORK_UNITS)
            {
                throw new IllegalArgumentException("XML comparison exceeded its safe work limit of " //$NON-NLS-1$
                    + MAX_WORK_UNITS + " units"); //$NON-NLS-1$
            }
        }

        private final class CandidateIndex
        {
            private final List<Element> expected;
            private final List<Element> actual;
            private final Map<String, List<Integer>> byName = new HashMap<>();
            private final Map<Long, List<Integer>> byFeature = new HashMap<>();

            CandidateIndex(List<Element> expected, List<Element> actual, boolean[] fixedActual)
            {
                this.expected = expected;
                this.actual = actual;
                for (int actualIndex = 0; actualIndex < actual.size(); actualIndex++)
                {
                    if (fixedActual[actualIndex]) continue;
                    Element candidate = actual.get(actualIndex);
                    byName.computeIfAbsent(expandedName(candidate), ignored -> new ArrayList<>())
                        .add(actualIndex);
                    for (long feature : features(candidate))
                    {
                        byFeature.computeIfAbsent(feature, ignored -> new ArrayList<>())
                            .add(actualIndex);
                    }
                }
            }

            List<Integer> candidates(int expectedIndex)
            {
                Element expectedElement = expected.get(expectedIndex);
                List<Integer> named = byName.get(expandedName(expectedElement));
                if (named == null) return Collections.emptyList();

                List<Integer> result = named;
                for (long feature : features(expectedElement))
                {
                    List<Integer> featured = byFeature.get(feature);
                    if (featured == null)
                    {
                        result = Collections.emptyList();
                        break;
                    }
                    if (featured.size() < result.size()) result = featured;
                }
                return ordered(expectedIndex, expectedElement, result);
            }

            List<Integer> fallbackCandidates(int expectedIndex, List<Integer> preferred)
            {
                Element expectedElement = expected.get(expectedIndex);
                List<Integer> named = byName.get(expandedName(expectedElement));
                if (named == null || named.size() == preferred.size())
                {
                    return Collections.emptyList();
                }

                Set<Integer> selected = new HashSet<>(preferred);
                List<Integer> fallback = new ArrayList<>();
                for (int actualIndex : named)
                {
                    if (!selected.contains(actualIndex)) fallback.add(actualIndex);
                }
                return ordered(expectedIndex, expectedElement, fallback);
            }

            private List<Integer> ordered(int expectedIndex, Element expectedElement,
                List<Integer> source)
            {
                List<Integer> ordered = new ArrayList<>();
                for (int actualIndex : source)
                {
                    if (sameName(expectedElement, actual.get(actualIndex))) ordered.add(actualIndex);
                }
                ordered.sort(Comparator
                    .comparingInt((Integer actualIndex) -> Math.abs(
                        info(expectedElement).weight - info(actual.get(actualIndex)).weight))
                    .thenComparingInt(actualIndex -> Math.abs(expectedIndex - actualIndex)));
                return ordered;
            }
        }
    }

    private static final class NodeInfo
    {
        final List<Element> children;
        final String text;
        final int weight;
        final Fingerprint fingerprint;

        NodeInfo(List<Element> children, String text, int weight, Fingerprint fingerprint)
        {
            this.children = children;
            this.text = text;
            this.weight = weight;
            this.fingerprint = fingerprint;
        }
    }

    private static final class MatchResult
    {
        static final MatchResult NO_MATCH = new MatchResult(false, null);
        final boolean matches;
        final ChildMatching children;

        MatchResult(boolean matches, ChildMatching children)
        {
            this.matches = matches;
            this.children = children;
        }
    }

    private static final class ChildMatching
    {
        final int[] actualMatches;
        final boolean[] expectedMatched;

        ChildMatching(int[] actualMatches, boolean[] expectedMatched)
        {
            this.actualMatches = actualMatches;
            this.expectedMatched = expectedMatched;
        }

        boolean allExpectedMatched()
        {
            for (boolean matched : expectedMatched)
            {
                if (!matched) return false;
            }
            return true;
        }
    }

    private static final class Fingerprint implements Comparable<Fingerprint>
    {
        final long first;
        final long second;
        final int weight;
        final int children;
        final int attributes;

        Fingerprint(long first, long second, int weight, int children, int attributes)
        {
            this.first = first;
            this.second = second;
            this.weight = weight;
            this.children = children;
            this.attributes = attributes;
        }

        @Override
        public int compareTo(Fingerprint other)
        {
            int result = Long.compare(first, other.first);
            return result != 0 ? result : Long.compare(second, other.second);
        }

        @Override
        public int hashCode()
        {
            return Long.hashCode(first) * 31 + Long.hashCode(second);
        }

        @Override
        public boolean equals(Object object)
        {
            if (!(object instanceof Fingerprint)) return false;
            Fingerprint other = (Fingerprint)object;
            return first == other.first && second == other.second && weight == other.weight
                && children == other.children && attributes == other.attributes;
        }
    }
}
