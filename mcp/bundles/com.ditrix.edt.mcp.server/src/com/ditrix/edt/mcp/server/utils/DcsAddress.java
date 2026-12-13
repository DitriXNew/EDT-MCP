/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsPointerSegments.escape;
import static com.ditrix.edt.mcp.server.utils.DcsPointerSegments.parseIndex;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable address of a DCS root or one of its nodes. The part before the first {@code #} is the
 * metadata FQN; the optional fragment is an RFC-6901-style pointer whose segments are kept decoded.
 * This class is deliberately independent of EDT, EMF and the workspace.
 */
public final class DcsAddress
{
    private final String rootFqn;
    private final List<String> segments;
    private final DcsPointerSegments selectors;
    private final String canonical;

    DcsAddress(String rootFqn, List<String> segments, List<SegmentKind> segmentKinds)
    {
        this.rootFqn = rootFqn;
        this.segments = Collections.unmodifiableList(new ArrayList<>(segments));
        this.selectors = new DcsPointerSegments(this.segments, segmentKinds);
        this.canonical = render(rootFqn, segments);
    }

    /** Classification of one decoded pointer segment in its address context. */
    enum SegmentKind
    {
        STRUCTURAL,
        NATURAL_KEY,
        INDEX
    }

    /** Stable category for a structured parse failure. */
    public enum FailureCode
    {
        MISSING_ADDRESS,
        MISSING_ROOT,
        ROOT_WHITESPACE,
        INVALID_POINTER,
        EMPTY_SEGMENT,
        INVALID_ESCAPE,
        INVALID_INDEX
    }

    /**
     * Parses {@code raw} without throwing. Check {@link ParseResult#isSuccess()} before reading the
     * address; a failure carries both a stable category and an actionable message.
     *
     * @param raw the root FQN with an optional pointer fragment
     * @return the structured parse outcome
     */
    public static ParseResult parse(String raw)
    {
        return DcsAddressParser.parse(raw);
    }

    /** @return the metadata FQN before the pointer fragment */
    public String rootFqn()
    {
        return rootFqn;
    }

    /** @return the ordered, decoded pointer segments (immutable) */
    public List<String> segments()
    {
        return segments;
    }

    /** @return whether this address has a pointer fragment */
    public boolean hasPointer()
    {
        return !segments.isEmpty();
    }

    /** @return selectors classified using their enclosing DCS collections */
    public DcsPointerSegments selectors()
    {
        return selectors;
    }

    /** @return whether any node in this address is selected by a positional index */
    public boolean isIndexAddressed()
    {
        return selectors.isIndexAddressed();
    }

    /**
     * Tests the lexical form used for a zero-based list index.
     *
     * @param segment a decoded pointer segment
     * @return whether it is an integer in the range {@code 0..Integer.MAX_VALUE}
     */
    public static boolean isZeroBasedIndex(String segment)
    {
        return parseIndex(segment).isPresent();
    }

    /**
     * Renders a canonical address from a root FQN and decoded segments. Each {@code ~} is escaped
     * before each {@code /}, making {@link #parse(String)} round-trip both characters exactly.
     *
     * @param rootFqn the root metadata FQN
     * @param decodedSegments ordered decoded pointer segments
     * @return the canonical address
     */
    public static String render(String rootFqn, List<String> decodedSegments)
    {
        StringBuilder result = new StringBuilder(rootFqn == null ? "" : rootFqn); //$NON-NLS-1$
        if (decodedSegments == null || decodedSegments.isEmpty())
        {
            return result.toString();
        }
        result.append('#');
        for (String segment : decodedSegments)
        {
            result.append('/').append(escape(segment));
        }
        return result.toString();
    }

    /** @return this address in canonical root-plus-pointer form */
    @Override
    public String toString()
    {
        return canonical;
    }

    @Override
    public boolean equals(Object other)
    {
        if (this == other)
        {
            return true;
        }
        if (!(other instanceof DcsAddress))
        {
            return false;
        }
        DcsAddress that = (DcsAddress)other;
        return rootFqn.equals(that.rootFqn) && segments.equals(that.segments);
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(rootFqn, segments);
    }

    /** A structured, non-throwing parse outcome. */
    public static final class ParseResult
    {
        private final DcsAddress address;
        private final ParseFailure failure;

        private ParseResult(DcsAddress address, ParseFailure failure)
        {
            this.address = address;
            this.failure = failure;
        }

        static ParseResult success(DcsAddress address)
        {
            return new ParseResult(address, null);
        }

        static ParseResult failure(ParseFailure failure)
        {
            return new ParseResult(null, failure);
        }

        /** @return whether parsing produced an address */
        public boolean isSuccess()
        {
            return address != null;
        }

        /** @return the parsed address, or {@code null} on failure */
        public DcsAddress address()
        {
            return address;
        }

        /** @return the structured failure, or {@code null} on success */
        public ParseFailure failure()
        {
            return failure;
        }
    }

    /** A categorized parse failure with the offending value and an actionable correction. */
    public static final class ParseFailure
    {
        private final FailureCode code;
        private final String badValue;
        private final String message;

        ParseFailure(FailureCode code, String badValue, String message)
        {
            this.code = code;
            this.badValue = badValue;
            this.message = message;
        }

        /** @return the stable failure category */
        public FailureCode code()
        {
            return code;
        }

        /** @return the bad input or segment, possibly {@code null} for a missing address */
        public String badValue()
        {
            return badValue;
        }

        /** @return an actionable English message naming the bad value and its correction */
        public String message()
        {
            return message;
        }
    }
}
