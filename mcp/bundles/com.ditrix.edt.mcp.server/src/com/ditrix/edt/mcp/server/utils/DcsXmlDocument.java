/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.semanticText;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.localName;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.counterpart;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.xml.sax.SAXException;

/** Parses a DCS XML document and compares namespaced attributes. */
final class DcsXmlDocument
{
    private DcsXmlDocument() { }

    static Document parse(String xml, String label)
    {
        if (xml == null)
        {
            throw new IllegalArgumentException("The " + label + " XML is required"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        try
        {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); //$NON-NLS-1$
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false); //$NON-NLS-1$
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); //$NON-NLS-1$
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, ""); //$NON-NLS-1$
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, ""); //$NON-NLS-1$
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(
                xml.getBytes(StandardCharsets.UTF_8)));
        }
        catch (ParserConfigurationException | SAXException | IOException e)
        {
            throw new IllegalArgumentException("Could not parse the " + label + " XML: " //$NON-NLS-1$ //$NON-NLS-2$
                + e.getMessage(), e);
        }
    }

    static String firstAttributeMismatch(Element expected, Element actual)
    {
        NamedNodeMap attributes = expected.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++)
        {
            Attr attribute = (Attr)attributes.item(i);
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attribute.getNamespaceURI()))
            {
                continue;
            }
            Attr counterpart = counterpart(actual, attribute);
            if (counterpart == null
                || !semanticText(attribute.getValue(), expected)
                    .equals(semanticText(counterpart.getValue(), actual)))
            {
                return localName(attribute);
            }
        }
        return null;
    }
}
