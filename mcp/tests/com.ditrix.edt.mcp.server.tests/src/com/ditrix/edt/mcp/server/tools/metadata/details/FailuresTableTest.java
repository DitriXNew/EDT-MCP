/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.details;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/** Every failed address is named or counted, whatever room the Errors table has (#1641). */
public class FailuresTableTest
{
    private static final Pattern COUNTED = Pattern.compile("_\\((\\d+) (more )?addresses failed");

    @Test
    public void testReasonsThatDoNotDivideTheRoomKeepEveryAddress()
    {
        List<String[]> failures = failures(1000, 14, "r".repeat(100));
        for (int preferred = 49_000; preferred <= 50_000; preferred += 9)
        {
            String table = FailuresTable.fit(failures, preferred, preferred + 522);
            assertTrue(preferred + ": " + table.length(), table.length() <= preferred);
            assertEquals("room for " + preferred, 1000, named(table));
        }
    }

    @Test
    public void testNoFailureIsLostInAnyRoom()
    {
        Random random = new Random(1649);
        for (int i = 0; i < 2000; i++)
        {
            int count = 1 + random.nextInt(random.nextBoolean() ? 10 : 300);
            List<String[]> failures = failures(count, random.nextInt(80),
                (random.nextBoolean() ? "|r" : "rr").repeat(random.nextInt(150)));
            int most = random.nextInt(random.nextBoolean() ? 400 : 30_000);
            String table = FailuresTable.fit(failures, random.nextInt(most + 1), most);
            Matcher counted = COUNTED.matcher(table);
            assertEquals(table, count, named(table) + (counted.find() ? Integer.parseInt(counted.group(1)) : 0));
            assertTrue(table.length() + " for " + most, table.length() <= Math.max(most, 60));
        }
        assertEquals("", FailuresTable.fit(List.of(), 0, 0));
    }

    private static int named(String table)
    {
        return (int)table.lines().filter(line -> line.startsWith("| Catalog.")).count();
    }

    private static List<String[]> failures(int count, int name, String reason)
    {
        List<String[]> failures = new ArrayList<>();
        for (int i = 0; i < count; i++)
        {
            failures.add(new String[] {"Catalog." + "n".repeat(name) + i, reason});
        }
        return failures;
    }
}
