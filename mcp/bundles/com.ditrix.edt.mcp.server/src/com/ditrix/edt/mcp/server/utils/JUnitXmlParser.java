/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Parses a JUnit XML report file into a {@link JUnitTestResults} model.
 *
 * Supports the standard {@code testsuite}/{@code testcase} layout, including
 * the {@code testsuites} root wrapper. The parser is hardened against XXE,
 * SSRF and entity-expansion attacks.
 */
public final class JUnitXmlParser
{
    private static final String MESSAGE = "message"; //$NON-NLS-1$

    private JUnitXmlParser()
    {
        // utility class
    }

    /**
     * Parses a JUnit XML file. Throws on parse failure.
     */
    public static JUnitTestResults parse(File junitXml) throws Exception
    {
        DocumentBuilder builder = newSecureBuilder();
        Document doc = builder.parse(junitXml);
        return parseDocument(doc);
    }

    /**
     * Parses JUnit XML from an input stream. Useful for unit tests.
     */
    public static JUnitTestResults parse(InputStream in) throws Exception
    {
        DocumentBuilder builder = newSecureBuilder();
        Document doc = builder.parse(in);
        return parseDocument(doc);
    }

    private static JUnitTestResults parseDocument(Document doc)
    {
        doc.getDocumentElement().normalize();

        JUnitTestResults results = new JUnitTestResults();

        NodeList suiteNodes = doc.getElementsByTagName("testsuite"); //$NON-NLS-1$
        for (int i = 0; i < suiteNodes.getLength(); i++)
        {
            Element suite = (Element) suiteNodes.item(i);

            int attrTests = getIntAttr(suite, "tests", 0); //$NON-NLS-1$
            int attrFailures = getIntAttr(suite, "failures", 0); //$NON-NLS-1$
            int attrErrors = getIntAttr(suite, "errors", 0); //$NON-NLS-1$
            int attrSkipped = getIntAttr(suite, "skipped", 0); //$NON-NLS-1$

            // Scan the suite's testcases: record each failure/error/skipped into 'results'
            // and return the fallback node counts {caseCount, failures, errors, skipped} // NOSONAR explanatory comment, not commented-out code
            // for producers that omit or misreport the testsuite attributes.
            int[] nodeCounts = countSuiteCases(suite, results);
            collectSuiteErrors(suite, results);

            // Use the higher of attribute count vs node count to handle producers
            // that omit or misreport testsuite attributes.
            int finalTests = Math.max(attrTests, nodeCounts[0]);
            int finalFailures = Math.max(attrFailures, nodeCounts[1]);
            int finalErrors = Math.max(attrErrors, nodeCounts[2]);
            int finalSkipped = Math.max(attrSkipped, nodeCounts[3]);
            results.addToTotals(finalTests, finalFailures, finalErrors, finalSkipped);
        }

        // Standalone testcases without a wrapping testsuite — count them only.
        if (suiteNodes.getLength() == 0)
        {
            NodeList caseNodes = doc.getElementsByTagName("testcase"); //$NON-NLS-1$
            results.setTotal(caseNodes.getLength());
        }

        return results;
    }

    /**
     * Scans every {@code <testcase>} of a {@code <testsuite>}: records each failure / error / skipped
     * child into {@code results} and returns the per-suite fallback counts
     * {@code {caseCount, failures, errors, skipped}} — the inner testcase loop of {@link #parseDocument},
     * extracted verbatim. The counts let the caller reconcile against the suite-level attributes.
     */
    private static int[] countSuiteCases(Element suite, JUnitTestResults results)
    {
        int nodeFailures = 0;
        int nodeErrors = 0;
        int nodeSkipped = 0;

        NodeList caseNodes = suite.getElementsByTagName("testcase"); //$NON-NLS-1$
        for (int j = 0; j < caseNodes.getLength(); j++)
        {
            Element testCase = (Element) caseNodes.item(j);
            String className = testCase.getAttribute("classname"); //$NON-NLS-1$
            String testName = testCase.getAttribute("name"); //$NON-NLS-1$
            String fullName = (className != null && !className.isEmpty())
                    ? className + "." + testName //$NON-NLS-1$
                    : testName;

            // One verdict per test: a failed assertion makes it failed, otherwise an error makes it broken.
            // Every failure and error message of the test is kept, not only the first.
            NodeList failureNodes = testCase.getElementsByTagName("failure"); //$NON-NLS-1$
            NodeList errorNodes = testCase.getElementsByTagName("error"); //$NON-NLS-1$
            if (failureNodes.getLength() > 0)
            {
                nodeFailures++;
                results.addFailure(caseOf(fullName, failureNodes, errorNodes));
            }
            else if (errorNodes.getLength() > 0)
            {
                nodeErrors++;
                results.addError(caseOf(fullName, errorNodes, failureNodes));
            }

            NodeList skippedNodes = testCase.getElementsByTagName("skipped"); //$NON-NLS-1$
            if (skippedNodes.getLength() > 0)
            {
                nodeSkipped++;
                Element skip = (Element) skippedNodes.item(0);
                results.addSkipped(new JUnitTestResults.TestCase(fullName,
                        skip.getAttribute(MESSAGE),
                        null));
            }
        }
        return new int[] {caseNodes.getLength(), nodeFailures, nodeErrors, nodeSkipped};
    }

    /**
     * One test's outcome from all its {@code <failure>} / {@code <error>} elements: the first
     * {@code primary} element's message and trace, and every other element as its own diagnostic, so
     * the report compacts each trace separately and a frameless error is not cut off as the trailing
     * dump of a framed failure.
     */
    private static JUnitTestResults.TestCase caseOf(String name, NodeList primary, NodeList others)
    {
        Element first = (Element) primary.item(0);
        List<JUnitTestResults.TestCase> more = new ArrayList<>();
        addMore(more, name, primary, 1);
        addMore(more, name, others, 0);
        return new JUnitTestResults.TestCase(name, first.getAttribute(MESSAGE), first.getTextContent(), more);
    }

    private static void addMore(List<JUnitTestResults.TestCase> more, String name, NodeList nodes, int from)
    {
        for (int k = from; k < nodes.getLength(); k++)
        {
            Element element = (Element) nodes.item(k);
            more.add(new JUnitTestResults.TestCase(name, element.getAttribute(MESSAGE), element.getTextContent()));
        }
    }

    /**
     * Records the {@code <failure>} / {@code <error>} elements that sit directly under a
     * {@code <testsuite>}: errors of the suite itself (YAxUnit writes a failed before-all, after-all,
     * before-suite or after-suite hook this way, and skips the suite's tests). They belong to no test
     * case, so the suite's own counts do not include them.
     */
    private static void collectSuiteErrors(Element suite, JUnitTestResults results)
    {
        String suiteName = suite.getAttribute("name"); //$NON-NLS-1$
        for (Node child = suite.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child.getNodeType() != Node.ELEMENT_NODE)
            {
                continue;
            }
            String tag = child.getNodeName();
            if ("error".equals(tag) || "failure".equals(tag)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                Element element = (Element) child;
                results.addSuiteError(new JUnitTestResults.TestCase(
                    suiteName == null || suiteName.isEmpty() ? "(suite)" : suiteName, //$NON-NLS-1$
                    element.getAttribute(MESSAGE), element.getTextContent()));
            }
        }
    }

    private static DocumentBuilder newSecureBuilder() throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        // Harden XML parsing against XXE/SSRF and entity-expansion attacks.
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); //$NON-NLS-1$
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false); //$NON-NLS-1$
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); //$NON-NLS-1$
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false); //$NON-NLS-1$
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); //$NON-NLS-1$
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, ""); //$NON-NLS-1$
        return factory.newDocumentBuilder();
    }

    private static int getIntAttr(Element element, String attr, int defaultValue)
    {
        String value = element.getAttribute(attr);
        if (value == null || value.isEmpty())
        {
            return defaultValue;
        }
        try
        {
            return Integer.parseInt(value);
        }
        catch (NumberFormatException e)
        {
            return defaultValue;
        }
    }
}
