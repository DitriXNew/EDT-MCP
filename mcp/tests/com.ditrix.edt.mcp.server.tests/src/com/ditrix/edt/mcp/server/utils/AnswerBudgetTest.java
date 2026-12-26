/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** The parts of one answer share its size: small ones whole, large ones cut (#1641). */
public class AnswerBudgetTest
{
    @Test
    public void testSmallPartsAreWholeAndLargeOnesShareTheRest()
    {
        assertArrayEquals(new int[] {45, 10, 45}, AnswerBudget.shares(new int[] {500, 10, 300}, 100));
        assertArrayEquals(new int[] {30, 60, 10}, AnswerBudget.shares(new int[] {30, 500, 10}, 100));
        assertArrayEquals(new int[] {3, 4}, AnswerBudget.shares(new int[] {3, 4}, 100));
        assertArrayEquals(new int[] {50, 50}, AnswerBudget.shares(new int[] {50, 50}, 100));
        assertArrayEquals(new int[] {33, 33, 33}, AnswerBudget.shares(new int[] {100, 100, 100}, 100));
        assertArrayEquals(new int[] {0, 0, 0}, AnswerBudget.shares(new int[] {5, 6, 7}, 2));
        assertArrayEquals(new int[] {0, 0}, AnswerBudget.shares(new int[] {5, 6}, -1));
        assertArrayEquals(new int[0], AnswerBudget.shares(new int[0], 10));
    }

    @Test
    public void testSharesNeverExceedTheBudgetAndWasteLessThanOneCharacterAPart()
    {
        Random random = new Random(1649);
        for (int i = 0; i < 20_000; i++)
        {
            int[] sizes = random.ints(random.nextInt(random.nextInt(20) == 0 ? 500 : 12), 0, 1 + random.nextInt(400)).toArray();
            int budget = random.nextInt(random.nextBoolean() ? 50 : 3000);
            int[] shares = AnswerBudget.shares(sizes, budget);
            int sum = 0;
            int cut = 0;
            int largest = 0;
            for (int j = 0; j < sizes.length; j++)
            {
                assertTrue(shares[j] >= 0 && shares[j] <= sizes[j]);
                sum += shares[j];
                cut += shares[j] < sizes[j] ? 1 : 0;
                largest = Math.max(largest, shares[j]);
            }
            assertTrue(sum + " of " + budget, sum <= budget);
            assertTrue("a part is cut only for lack of room", cut == 0 || budget - sum < cut);
            for (int j = 0; j < sizes.length; j++)
            {
                assertTrue("a cut part gets as much as any other", shares[j] == sizes[j] || shares[j] == largest);
            }
        }
    }

    @Test
    public void testEqualSectionsStayWithinABudgetThatDoesNotDivideByThem()
    {
        for (int sections = 1; sections <= 12; sections++)
        {
            String text = ("## H\n" + "x".repeat(100) + "\n").repeat(sections);
            for (int budget = 0; budget < text.length(); budget++)
            {
                int length = AnswerBudget.fitSections(text, budget).length();
                assertTrue(length + " for " + budget + " of " + sections, length <= budget);
            }
        }
    }

    @Test
    public void testADocumentThatFitsIsTheSameInstance()
    {
        String text = "# A\n\ntext";
        assertSame(text, AnswerBudget.fitSections(text, text.length()));
    }

    @Test
    public void testOnlyTheLargeSectionIsCutAndSaysSo()
    {
        String large = "## Large\n\n" + "| row |\n".repeat(1000);
        String text = "# Head\n\nintro\n\n" + large + "\n### Small\n\nlast row\n";
        String cut = AnswerBudget.fitSections(text, 2000);
        assertTrue("" + cut.length(), cut.length() <= 2000 && cut.length() > 1800);
        assertTrue(cut, cut.startsWith("# Head\n\nintro\n\n## Large\n\n| row |\n"));
        assertTrue(cut, cut.contains("| row |\n\n_(section cut: the first "));
        assertTrue(cut, cut.contains(" of its " + (large.length() + 1) + " characters are shown)_\n"));
        assertTrue(cut, cut.endsWith("### Small\n\nlast row\n"));
    }

    @Test
    public void testManySmallSectionsStayWithinTheBudget()
    {
        String cut = AnswerBudget.fitSections(("## H\n" + "a short line\n".repeat(10)).repeat(1000), 10_000);
        assertTrue("" + cut.length(), cut.length() <= 10_000 && cut.length() > 8_500);
        assertTrue(cut, cut.contains("sections left out"));
    }

    @Test
    public void testNoDocumentOutgrowsItsBudget()
    {
        Random random = new Random(1641);
        for (int i = 0; i < 3000; i++)
        {
            StringBuilder sb = new StringBuilder();
            for (int j = random.nextInt(random.nextInt(10) == 0 ? 200 : 8); j >= 0; j--)
            {
                sb.append("#".repeat(random.nextInt(6))).append(' ').append("h".repeat(random.nextInt(300))).append('\n');
                String fence = "`".repeat(random.nextInt(3) == 0 ? 3 + random.nextInt(60) : 0);
                sb.append(fence).append('\n').append("| line \ud83d\ude00 |\n".repeat(random.nextInt(100)));
                sb.append(random.nextBoolean() ? fence + "\n" : "");
            }
            int budget = random.nextInt(random.nextBoolean() ? 300 : sb.length() + 10);
            String cut = AnswerBudget.fitSections(sb.toString(), budget);
            assertTrue(cut.length() + " for " + budget, cut.length() <= budget);
            assertTrue("a cut says so", cut.contentEquals(sb) || budget < 200 || cut.contains(" cut: ")
                || cut.contains(" left out"));
        }
    }

    @Test
    public void testACutCodeBlockIsClosedAndItsLinesAreNoHeadings()
    {
        String text = "## Query\n\n````\n" + "# not a heading\n```\n".repeat(500) + "````\n\n## After\n\nend\n";
        String cut = AnswerBudget.fitSections(text, 1000);
        assertTrue(cut, cut.length() <= 1000);
        assertEquals("one cut section", cut.indexOf("section cut"), cut.lastIndexOf("section cut"));
        assertTrue(cut, cut.contains("\n````\n\n_(section cut"));
        assertTrue(cut, cut.endsWith("## After\n\nend\n"));
        assertFalse(cut, cut.substring(cut.indexOf("_(section")).contains("not a heading"));
    }
}
