/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

/** Stable hashing primitives for indexing structural XML signatures. */
final class DcsXmlFingerprint
{
    private DcsXmlFingerprint() { }

    static long hash(long seed, String value)
    {
        long result = seed;
        for (int i = 0; i < value.length(); i++)
        {
            result ^= value.charAt(i);
            result *= 0x100000001b3L;
        }
        return result;
    }

    static long mix(long seed, long value)
    {
        long result = seed ^ value;
        result ^= result >>> 33;
        result *= 0xff51afd7ed558ccdL;
        result ^= result >>> 33;
        result *= 0xc4ceb9fe1a85ec53L;
        return result ^ result >>> 33;
    }
}
