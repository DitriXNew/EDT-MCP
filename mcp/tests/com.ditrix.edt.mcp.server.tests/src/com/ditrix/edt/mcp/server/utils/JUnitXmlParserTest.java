/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

/**
 * Tests for {@link JUnitXmlParser}.
 */
public class JUnitXmlParserTest
{
    private static JUnitTestResults parseXml(String xml) throws Exception
    {
        return JUnitXmlParser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void testAllPassed() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"All\" tests=\"3\" failures=\"0\" errors=\"0\" skipped=\"0\">"
                + "  <testcase classname=\"OM_a\" name=\"t1\"/>"
                + "  <testcase classname=\"OM_a\" name=\"t2\"/>"
                + "  <testcase classname=\"OM_a\" name=\"t3\"/>"
                + "</testsuite>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(3, r.getTotal());
        assertEquals(0, r.getFailures());
        assertEquals(0, r.getErrors());
        assertEquals(0, r.getSkipped());
        assertEquals(3, r.getPassed());
        assertTrue(r.isPassed());
        assertTrue(r.getFailureDetails().isEmpty());
        assertTrue(r.getErrorDetails().isEmpty());
        assertTrue(r.getSkippedDetails().isEmpty());
    }

    @Test
    public void testFailureCapturedWithMessageAndTrace() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"S\" tests=\"1\" failures=\"1\" errors=\"0\" skipped=\"0\">"
                + "  <testcase classname=\"OM_a\" name=\"t1\">"
                + "    <failure message=\"expected 1 got 2\">at line 42\nat line 43</failure>"
                + "  </testcase>"
                + "</testsuite>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(1, r.getTotal());
        assertEquals(1, r.getFailures());
        assertEquals(0, r.getPassed());
        assertFalse(r.isPassed());
        assertEquals(1, r.getFailureDetails().size());
        JUnitTestResults.TestCase tc = r.getFailureDetails().get(0);
        assertEquals("OM_a.t1", tc.name);
        assertEquals("expected 1 got 2", tc.message);
        assertNotNull(tc.trace);
        assertTrue(tc.trace.contains("line 42"));
    }

    @Test
    public void testErrorCaptured() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"S\" tests=\"1\" failures=\"0\" errors=\"1\" skipped=\"0\">"
                + "  <testcase classname=\"OM_a\" name=\"t1\">"
                + "    <error message=\"NullReferenceException\">stack here</error>"
                + "  </testcase>"
                + "</testsuite>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(1, r.getErrors());
        assertEquals(1, r.getErrorDetails().size());
        assertEquals("NullReferenceException", r.getErrorDetails().get(0).message);
        assertFalse(r.isPassed());
    }

    @Test
    public void testSkippedCaptured() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"S\" tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"1\">"
                + "  <testcase classname=\"OM_a\" name=\"t1\">"
                + "    <skipped message=\"not implemented\"/>"
                + "  </testcase>"
                + "</testsuite>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(1, r.getSkipped());
        assertEquals(1, r.getSkippedDetails().size());
        assertEquals("not implemented", r.getSkippedDetails().get(0).message);
        assertTrue("skipped only is still 'passed' (no failures/errors)", r.isPassed());
    }

    @Test
    public void testMultipleTestSuitesAggregated() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuites>"
                + "  <testsuite name=\"A\" tests=\"2\" failures=\"1\" errors=\"0\" skipped=\"0\">"
                + "    <testcase classname=\"OM_a\" name=\"t1\"/>"
                + "    <testcase classname=\"OM_a\" name=\"t2\">"
                + "      <failure message=\"x\">trace</failure>"
                + "    </testcase>"
                + "  </testsuite>"
                + "  <testsuite name=\"B\" tests=\"3\" failures=\"0\" errors=\"1\" skipped=\"1\">"
                + "    <testcase classname=\"OM_b\" name=\"t1\"/>"
                + "    <testcase classname=\"OM_b\" name=\"t2\">"
                + "      <error message=\"err\">trace</error>"
                + "    </testcase>"
                + "    <testcase classname=\"OM_b\" name=\"t3\">"
                + "      <skipped message=\"skip\"/>"
                + "    </testcase>"
                + "  </testsuite>"
                + "</testsuites>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(5, r.getTotal());
        assertEquals(1, r.getFailures());
        assertEquals(1, r.getErrors());
        assertEquals(1, r.getSkipped());
        assertEquals(2, r.getPassed());
        assertFalse(r.isPassed());
    }

    @Test
    public void testStandaloneTestcasesCounted() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<root>"
                + "  <testcase classname=\"OM_a\" name=\"t1\"/>"
                + "  <testcase classname=\"OM_a\" name=\"t2\"/>"
                + "</root>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(2, r.getTotal());
        assertTrue(r.isPassed());
    }

    @Test
    public void testTestcaseWithoutClassname() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"S\" tests=\"1\" failures=\"1\">"
                + "  <testcase name=\"plain\">"
                + "    <failure message=\"oops\">trace</failure>"
                + "  </testcase>"
                + "</testsuite>";

        JUnitTestResults r = parseXml(xml);

        assertEquals("plain", r.getFailureDetails().get(0).name);
    }

    @Test
    public void testDoctypeIsRejected()
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<testsuite name=\"x\" tests=\"0\"/>";

        try
        {
            parseXml(xml);
            fail("expected exception when DOCTYPE is present (XXE protection)");
        }
        catch (Exception expected)
        {
            // ok
        }
    }

    /**
     * YAxUnit writes an error of the suite itself (a failed before-all hook) as a direct child of
     * {@code <testsuite>} and skips the suite's tests: the run is not passed, and the error is kept.
     */
    @Test
    public void testSuiteLevelErrorFailsTheRun() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuites>"
                + "  <testsuite name=\"OM_Orders\" tests=\"2\" failures=\"0\" errors=\"0\" skipped=\"2\">"
                + "    <error message=\"BeforeAllTests: no connection\">suite trace</error>"
                + "    <testcase classname=\"OM_Orders\" name=\"t1\"><skipped message=\"suite failed\"/></testcase>"
                + "    <testcase classname=\"OM_Orders\" name=\"t2\"><skipped message=\"suite failed\"/></testcase>"
                + "  </testsuite>"
                + "</testsuites>";

        JUnitTestResults r = parseXml(xml);

        assertFalse("a suite-level error must fail the run", r.isPassed());
        assertEquals(1, r.getSuiteErrorDetails().size());
        assertEquals("OM_Orders", r.getSuiteErrorDetails().get(0).name);
        assertEquals("BeforeAllTests: no connection", r.getSuiteErrorDetails().get(0).message);
        assertEquals(0, r.getErrors());
        assertEquals(2, r.getSkipped());
        String md = JUnitMarkdownFormatter.format(r);
        assertTrue(md, md.contains("**Result: FAILED**"));
        assertTrue(md, md.contains("## Suite errors"));
        assertTrue(md, md.contains("| Suite errors | 1 |"));
    }

    /**
     * A test with a failed assertion and an error (an open transaction, say) is one failed test, not
     * one failed and one broken, and both messages are kept.
     */
    @Test
    public void testOneVerdictPerTestKeepsEveryMessage() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"S\" tests=\"3\">"
                + "  <testcase classname=\"OM_s\" name=\"t1\"/>"
                + "  <testcase classname=\"OM_s\" name=\"t2\"/>"
                + "  <testcase classname=\"OM_s\" name=\"t3\">"
                + "    <failure message=\"expected 1\">assert trace</failure>"
                + "    <error message=\"transaction left open\">tx trace</error>"
                + "    <error message=\"second error\">more trace</error>"
                + "  </testcase>"
                + "</testsuite>";

        JUnitTestResults r = parseXml(xml);

        assertEquals(1, r.getFailures());
        assertEquals(0, r.getErrors());
        assertEquals(2, r.getPassed());
        JUnitTestResults.TestCase failed = r.getFailureDetails().get(0);
        assertEquals("expected 1", failed.message);
        assertEquals("assert trace", failed.trace);
        assertEquals(2, failed.more.size());
        assertEquals("transaction left open", failed.more.get(0).message);
        assertEquals("tx trace", failed.more.get(0).trace);
        assertEquals("second error", failed.more.get(1).message);
    }

    /**
     * A failure with a 1C stack frame followed by an error with none: each trace is compacted on its
     * own, so the error is not cut off as the trailing dump of the failure's trace.
     */
    @Test
    public void testAFramelessErrorAfterAFramedFailureStaysInTheReport() throws Exception
    {
        String xml = "<?xml version=\"1.0\"?>"
                + "<testsuite name=\"S\" tests=\"1\">"
                + "  <testcase classname=\"OM_s\" name=\"t1\">"
                + "    <failure message=\"expected 1\">{CommonModule.OM_s.Module(12)}:Check();</failure>"
                + "    <error message=\"transaction left open\">open transaction detail</error>"
                + "  </testcase>"
                + "</testsuite>";

        String md = JUnitMarkdownFormatter.format(parseXml(xml));

        assertTrue(md, md.contains("**Also:** transaction left open"));
        assertTrue(md, md.contains("open transaction detail"));
        assertTrue(md, md.contains("{CommonModule.OM_s.Module(12)}:Check();"));
    }
}
