/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.canonicalAttributes;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.directText;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.localName;
import static com.ditrix.edt.mcp.server.utils.DcsXmlElements.sameName;

import java.util.ArrayList;
import java.util.List;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/** Element traversal and paths used in DCS XML comparison diagnostics. */
final class DcsXmlChildPaths
{
    private DcsXmlChildPaths() { }

    static String childPath(List<Element> siblings, int childIndex, String parentPath)
    {
        Element child = siblings.get(childIndex);
        int ordinal = 0;
        int count = 0;
        for (int i = 0; i < siblings.size(); i++)
        {
            if (sameName(child, siblings.get(i)))
            {
                count++;
                if (i == childIndex) ordinal = count;
            }
        }
        return parentPath + "/" + localName(child) //$NON-NLS-1$
            + (count > 1 ? "[" + ordinal + "]" : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static List<Element> childElements(Element parent)
    {
        List<Element> children = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++)
        {
            if (nodes.item(i).getNodeType() == Node.ELEMENT_NODE)
            {
                children.add((Element)nodes.item(i));
            }
        }
        return children;
    }

    /** No attributes (xsi:nil/xsi:type included), child elements or text: nothing EDT could have lost. */
    static boolean contentFree(Element element)
    {
        return canonicalAttributes(element).isEmpty() && childElements(element).isEmpty()
            && directText(element).isEmpty();
    }
}
