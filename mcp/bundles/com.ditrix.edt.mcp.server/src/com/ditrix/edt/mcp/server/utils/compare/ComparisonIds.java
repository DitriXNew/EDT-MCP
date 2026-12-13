/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import java.security.SecureRandom;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Issues comparison ids with a unique per-registry prefix. */
final class ComparisonIds
{
    /**
     * Draws the per-registry token in {@link #instanceToken}, so that no id this server issues
     * rests on the wall clock.
     * <p>
     * An id leaves this server and comes back on a later request, and it outlives the registry
     * that issued it: a client keeps the {@code comparisonId} from a finished job, the bundle is
     * reinstalled or EDT is restarted, and the id is quoted at a registry whose counter started at
     * one again. With a plain counter that id addressed a DIFFERENT comparison - the caller
     * released, or read the tree of, something it had never heard of. The token is what makes that
     * unrepresentable.
     * <p>
     * <b>Why it is drawn and not derived.</b> The token used to be a counter seeded from the
     * system's wall clock (named in words, because a ratchet in
     * {@code ComparisonSessionRegistryTest} greps this file for the call), and that seeding held
     * only while the clock moved FORWARD. It was an assumption about the machine, and two
     * ordinary events break it: a clock corrected backwards, by NTP or by hand, and a virtual
     * machine resumed from a snapshot.
     * Either one hands the next JVM a seed an earlier JVM already used, so the collision the token
     * exists to rule out becomes reachable again - and the client that quotes an id from a
     * finished job is the one that pays, by addressing somebody else's comparison with it. A drawn
     * token rests on nothing a machine can wind back. The strong source is used rather than the
     * cheap one because the cheap one is itself seeded from the clock.
     */
    private static final SecureRandom TOKEN_SOURCE = new SecureRandom();

    /**
     * The tokens already handed out in this JVM, so the in-JVM half of the guarantee stays
     * ABSOLUTE rather than merely overwhelming.
     * <p>
     * Two live registries sharing a token would issue the same ids from their two counters. "One
     * chance in {@link #TOKEN_SPAN}" is not a statement this class has to make when it can simply
     * look, and the counter it replaces was absolute here - a replacement that is better across
     * JVMs may not be worse within one. One entry is added per registry instance, and a registry
     * is created once per bundle start, so the set is bounded by how often this bundle is started
     * and by nothing a caller can drive.
     */
    private static final Set<String> ISSUED_TOKENS = ConcurrentHashMap.newKeySet();

    /** The smallest value that renders as eight base-36 characters: 36^7. */
    private static final long TOKEN_FLOOR = 78_364_164_096L;

    /** How many values render as exactly eight base-36 characters: 36^8 - 36^7. */
    private static final long TOKEN_SPAN = 2_821_109_907_456L - TOKEN_FLOOR;

    private final AtomicLong idGenerator = new AtomicLong(1);
    private final String instanceToken = mintInstanceToken();

    /**
     * @return the next id, minted for a claim or for a registration - never for both, so no id
     *     this registry has issued is ever issued a second time
     */
    String nextComparisonId()
    {
        // Instance token FIRST, so the varying part a human tracks across a report stays at the
        // end and the ids of one session share a prefix. See TOKEN_SOURCE for what the token
        // rules out.
        return "cmp-" + instanceToken + '-' + idGenerator.getAndIncrement(); //$NON-NLS-1$
    }

    /**
     * Draws the token this registry's ids carry, and records it so that no other registry in this
     * JVM can draw the same one.
     * <p>
     * The value is confined to the range that renders as EXACTLY eight base-36 characters, which
     * is what keeps {@code cmp-<token>-<n>} one shape. An id is read out of a report by a human
     * and quoted into the next call, and a token whose length wandered between one and eight
     * characters would make two ids of the same registry look like ids of two.
     *
     * @return the token: eight characters, digits and lower-case letters only
     */
    private static String mintInstanceToken()
    {
        while (true)
        {
            // floorMod, not %: nextLong() is signed, the remainder of a negative value is
            // negative, and a negative value renders with a leading '-' - a character the id's own
            // grammar does not allow.
            String token = Long.toString(
                TOKEN_FLOOR + Math.floorMod(TOKEN_SOURCE.nextLong(), TOKEN_SPAN), Character.MAX_RADIX);
            if (ISSUED_TOKENS.add(token))
            {
                return token;
            }
        }
    }
}
