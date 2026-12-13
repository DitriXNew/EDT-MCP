/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.NEW_LINE;

import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument.Element;

/** Writes element content and layout without changing the text of mixed nodes. */
final class MergeRulesXmlWriter
{
    private MergeRulesXmlWriter()
    {
    }

    private static final String INDENT = "  "; //$NON-NLS-1$

    /**
     * Writes one element.
     * <p>
     * An element that holds CONTENT character data (see
     * {@code separateLayoutFromContent}) is written INLINE: its runs go out exactly as
     * they are held and its child elements get no line of their own, because any newline or
     * indentation inserted between a run and the child beside it would land INSIDE the element's
     * character data and change the value the next reader parses. Everything else gets the
     * canonical layout, generated from the depth.
     *
     * @param out the buffer
     * @param element the element to write
     * @param depth nesting depth, used for the canonical indentation
     * @param inline whether this element sits inside another element's character data, and so may
     *            neither indent itself nor end its own line
     */
    static void writeElement(StringBuilder out, Element element, int depth, boolean inline)
    {
        if (!inline)
        {
            indent(out, depth);
        }
        out.append('<').append(element.tag());
        for (Map.Entry<String, String> attribute : element.attributes().entrySet())
        {
            out.append(' ').append(attribute.getKey()).append("=\"") //$NON-NLS-1$
                .append(escapeAttribute(attribute.getValue())).append('"');
        }
        List<Element> content = element.children();
        if (content.isEmpty())
        {
            out.append("/>"); //$NON-NLS-1$
            endLine(out, inline);
            return;
        }
        out.append('>');
        if (isMixed(content))
        {
            for (Element child : content)
            {
                writeNode(out, child, depth + 1, true);
            }
            closeTag(out, element, inline);
            return;
        }
        if (content.get(0).isText())
        {
            // The element's whole content is its value: it goes back on the one line it came from.
            for (Element child : content)
            {
                out.append(escapeCharacterData(child.textValue()));
            }
            closeTag(out, element, inline);
            return;
        }
        out.append(NEW_LINE);
        for (Element child : content)
        {
            writeNode(out, child, depth + 1, false);
        }
        indent(out, depth);
        closeTag(out, element, inline);
    }

    /**
     * Writes one node of any kind.
     * <p>
     * <b>A comment and a processing instruction go back VERBATIM, unescaped.</b> Nothing else
     * would be correct: XML forbids {@code --} inside a comment and {@code ?>} inside a
     * processing instruction, so a parser cannot report a body this method would have to escape,
     * and escaping one anyway would rewrite payload the codec promises to carry through
     * unchanged. The only nodes this codec ever creates of these two kinds are the ones its own
     * reader produced, which is where that guarantee comes from - a node built by hand out of
     * text that spells a delimiter would produce a document no reader accepts, and is not a shape
     * this codec offers a way to reach.
     *
     * @param out the buffer
     * @param node the node to write
     * @param depth nesting depth, used for the canonical indentation
     * @param inline whether the node sits inside another element's character data, and so may
     *            neither indent itself nor end its own line
     */
    static void writeNode(StringBuilder out, Element node, int depth, boolean inline)
    {
        if (node.isText())
        {
            out.append(escapeCharacterData(node.textValue()));
            return;
        }
        if (node.isComment())
        {
            if (!inline)
            {
                indent(out, depth);
            }
            out.append("<!--").append(node.textValue()).append("-->"); //$NON-NLS-1$ //$NON-NLS-2$
            endLine(out, inline);
            return;
        }
        if (node.isProcessingInstruction())
        {
            if (!inline)
            {
                indent(out, depth);
            }
            out.append("<?").append(node.target()); //$NON-NLS-1$
            String data = node.textValue();
            if (data != null && !data.isEmpty())
            {
                // The separator is a single space, and it is REGENERATED rather than preserved:
                // the parser reports the data with the separator already consumed, so how many
                // spaces the file spelled is not knowable from what was read.
                out.append(' ').append(data);
            }
            out.append("?>"); //$NON-NLS-1$
            endLine(out, inline);
            return;
        }
        writeElement(out, node, depth, inline);
    }

    /**
     * Whether these children are mixed content - character data AND a node beside it.
     * <p>
     * A comment and a processing instruction count on the same side as a child element: they too
     * sit INSIDE the character data, so laying them out on lines of their own would insert
     * newlines and indentation into a value the next reader parses.
     *
     * @param content one element's children
     * @return {@code true} when both kinds are present
     */
    private static boolean isMixed(List<Element> content)
    {
        boolean text = false;
        boolean laidOut = false;
        for (Element child : content)
        {
            text |= child.isText();
            laidOut |= !child.isText();
        }
        return text && laidOut;
    }

    private static void closeTag(StringBuilder out, Element element, boolean inline)
    {
        out.append("</").append(element.tag()).append('>'); //$NON-NLS-1$
        endLine(out, inline);
    }

    private static void endLine(StringBuilder out, boolean inline)
    {
        if (!inline)
        {
            out.append(NEW_LINE);
        }
    }

    private static void indent(StringBuilder out, int depth)
    {
        for (int i = 0; i < depth; i++)
        {
            out.append(INDENT);
        }
    }

    /**
     * Escapes a run of character data.
     * <p>
     * A carriage return is escaped instead of being written as itself. XML normalises line ends
     * (spec 2.11) BEFORE a parser reports any character data, so a literal CR in the file comes
     * back as LF - a value this codec promises to keep verbatim would silently change on the next
     * read, and a second rewrite would then differ from the first. A CR is in the model only
     * because the file spelled it {@code &#13;}, and that is how it goes back.
     *
     * @param value the character data
     * @return the escaped text
     */
    private static String escapeCharacterData(String value)
    {
        return escapeText(value).replace("\r", "&#13;"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String escapeText(String value)
    {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    }

    private static String escapeAttribute(String value)
    {
        return escapeText(value == null ? "" : value).replace("\"", "&quot;") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .replace("\n", "&#10;").replace("\r", "&#13;").replace("\t", "&#9;"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    }
}
