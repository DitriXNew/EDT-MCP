/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;

import org.w3c.dom.Attr;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** Namespace-aware element names, text and attributes for XML round-trip checks. */
final class DcsXmlElements
{
    private DcsXmlElements() { }

    private static final Pattern LEADING_QNAME = Pattern.compile(
        "^([A-Za-z_][A-Za-z0-9_.-]*):(\\S.*)$"); //$NON-NLS-1$
    static List<String> canonicalAttributes(Element element)
    {
        List<String> result = new ArrayList<>();
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++)
        {
            Attr attribute = (Attr)attributes.item(i);
            if (!XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attribute.getNamespaceURI()))
            {
                result.add(expandedName(attribute) + "=" //$NON-NLS-1$
                    + semanticText(attribute.getValue(), element));
            }
        }
        Collections.sort(result);
        return result;
    }

    static Attr counterpart(Element element, Attr attribute)
    {
        return attribute.getNamespaceURI() == null ? element.getAttributeNode(attribute.getName())
            : element.getAttributeNodeNS(attribute.getNamespaceURI(), localName(attribute));
    }

    static boolean newlyNil(Element expected, Element actual)
    {
        Attr expectedNil = expected.getAttributeNodeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI,
            "nil"); //$NON-NLS-1$
        Attr actualNil = actual.getAttributeNodeNS(XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI,
            "nil"); //$NON-NLS-1$
        return expectedNil == null && actualNil != null
            && ("true".equals(actualNil.getValue()) || "1".equals(actualNil.getValue())); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String directText(Element element)
    {
        StringBuilder value = new StringBuilder();
        NodeList children = element.getChildNodes();
        boolean hasElementChild = hasElementChild(children);
        for (int i = 0; i < children.getLength(); i++)
        {
            Node child = children.item(i);
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE)
            {
                String text = child.getNodeValue();
                if (hasElementChild && text.trim().isEmpty()) continue;
                value.append(text);
            }
        }
        return normalizedText(value.toString(), element);
    }

    private static String normalizedText(String raw, Element element)
    {
        // EDT pretty-prints attribute-free empty containers as <x>\n\t\t</x>.
        // Attributes (in particular xsi:type on scalar values) make whitespace significant.
        if (canonicalAttributes(element).isEmpty() && raw.trim().isEmpty()
            && (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0)) raw = ""; //$NON-NLS-1$
        return semanticText(raw, element);
    }

    private static boolean hasElementChild(NodeList children)
    {
        for (int i = 0; i < children.getLength(); i++)
        {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE)
            {
                return true;
            }
        }
        return false;
    }

    /** Canonicalizes a leading QName against this document's own in-scope namespace bindings. */
    static String semanticText(String raw, Element context)
    {
        String value = raw == null ? "" : raw; //$NON-NLS-1$
        Matcher qname = LEADING_QNAME.matcher(value);
        if (!qname.matches()) return value;
        String uri = context.lookupNamespaceURI(qname.group(1));
        return uri == null ? value : "{" + uri + "}:" + qname.group(2); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static boolean sameName(Node left, Node right)
    {
        return expandedName(left).equals(expandedName(right));
    }

    static String expandedName(Node node)
    {
        String uri = node.getNamespaceURI() == null ? "" : node.getNamespaceURI(); //$NON-NLS-1$
        return "{" + uri + "}" + localName(node); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String localName(Node node)
    {
        return node.getLocalName() == null ? node.getNodeName() : node.getLocalName();
    }
}
