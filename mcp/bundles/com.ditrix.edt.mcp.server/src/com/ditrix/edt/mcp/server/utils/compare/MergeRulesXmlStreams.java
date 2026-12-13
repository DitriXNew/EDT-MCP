/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Configures hardened StAX input and owns parser diagnostics and cleanup. */
final class MergeRulesXmlStreams
{
    private MergeRulesXmlStreams()
    {
    }

    static XMLInputFactory newSecureFactory()
    {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        // Harden against XXE / entity-expansion, as JUnitXmlParser does for its DOM parser.
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        return factory;
    }

    static String notXml(XMLStreamException e)
    {
        return "The merge-settings file could not be parsed as XML: " //$NON-NLS-1$
            + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
    }

    static void closeQuietly(XMLStreamReader reader)
    {
        try
        {
            reader.close();
        }
        catch (XMLStreamException e)
        {
            // Nothing actionable: the content has already been read (or failed to parse).
        }
    }
}
