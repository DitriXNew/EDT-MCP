/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MAX_DOCUMENT_NODES;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesNodeKeys.rejectDuplicateNodeKeys;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlChecks.rejectNamespaceUse;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlChecks.rejectUnwritableXmlVersion;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument.Element;

/** Checks XML structure, version and resource budgets while building the merge settings tree. */
final class MergeRulesXmlReader
{
    private MergeRulesXmlReader()
    {
    }

    /**
     * Deepest element nesting this codec reads.
     * <p>
     * The bound is on the READER because that is the one place that protects every walk of the
     * tree at once. Reading is iterative and would swallow any depth, but three of the walks over
     * what it produces are recursive - the serializer, {@code MergeRulesDocument.rules().decisions()} and
     * its section count - so a deep document does not fail the parse, it fails LATER with a
     * {@code StackOverflowError}. That is an {@link Error}: it is not a malformed-format
     * condition, it cannot honestly be caught as one, and it would abort a rewrite half-way
     * through instead of refusing it. Making one walk iterative would leave the other two, so the
     * depth is refused where it enters.
     * <p>
     * The number is far above any real file and far below what the stack can walk. A
     * merge-settings document is FLAT: the platform's own tree is a root, a feature collection, a
     * top object and its positional children - single digits - and a payload section beside it
     * adds a handful more. Five hundred nested elements is two orders of magnitude past that,
     * while the recursive re-emit it allows is a few hundred frames of one small method, well
     * inside the smallest thread stack any JVM starts with.
     */
    private static final int MAX_ELEMENT_DEPTH = 500;

    static MergeRulesDocument parseXml(XMLStreamReader reader) throws MergeRulesFormatException
    {
        try
        {
            // FIRST, before a single event is pulled: the declaration is the one property of the
            // document that decides what the REST of it is allowed to contain, and a source this
            // codec cannot re-declare is refused without being read at all.
            rejectUnwritableXmlVersion(reader.getVersion());
            ParsedTree tree = readTree(reader);
            return document(tree);
        }
        catch (XMLStreamException e)
        {
            throw new MergeRulesFormatException(MergeRulesXmlStreams.notXml(e), e);
        }
        finally
        {
            MergeRulesXmlStreams.closeQuietly(reader);
        }
    }

    private static MergeRulesDocument document(ParsedTree tree) throws MergeRulesFormatException
    {
        Element rootElement = tree.root;
        if (rootElement == null || !MergeRulesDocument.TAG_SETTINGS.equals(rootElement.tag()))
        {
            throw new MergeRulesFormatException("Not a merge-settings file: the root element is " //$NON-NLS-1$
                + (rootElement == null ? "missing" : "'" + rootElement.tag() + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ", expected '" + MergeRulesDocument.TAG_SETTINGS //$NON-NLS-1$
                + "'. A merge-rules file is the one a comparison saves ('Save merge settings')," //$NON-NLS-1$
                + " not a configuration or a 1C:Enterprise designer settings file."); //$NON-NLS-1$
        }
        String version = rootElement.attribute(MergeRulesDocument.ATTR_FORMAT_VERSION);
        if (!MergeRulesDocument.SUPPORTED_FORMAT_VERSION.equals(version))
        {
            throw new MergeRulesFormatException("Unsupported merge-settings format version: " //$NON-NLS-1$
                + (version == null ? "the '" + MergeRulesDocument.ATTR_FORMAT_VERSION //$NON-NLS-1$
                    + "' attribute is missing" : "'" + version + "'") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ". This tool reads version '" + MergeRulesDocument.SUPPORTED_FORMAT_VERSION //$NON-NLS-1$
                + "', which is also the only version EDT's own reader accepts."); //$NON-NLS-1$
        }
        rejectDuplicateNodeKeys(rootElement);
        return MergeRulesDocument.of(rootElement, tree.prolog, tree.epilog);
    }

    /**
     * Reads the whole document into an element tree, keeping character data, comments and
     * processing instructions IN DOCUMENT ORDER among the child elements and BYTE FOR BYTE.
     * <p>
     * The runs are accumulated in one buffer, but that buffer is FLUSHED INTO THE ELEMENT THAT
     * OWNS IT at every element boundary, which is the difference that matters: a single buffer
     * merely cleared at each boundary loses the run that precedes a child element and re-attaches
     * the run that follows one to the parent as a whole - so a section with mixed content came
     * back with its leading text deleted and its trailing text moved in front of every child. The
     * codec's promise is that a payload block it does not interpret survives a rewrite verbatim,
     * and mixed content is precisely where a payload block puts its text.
     * <p>
     * <b>A comment and a processing instruction are flushed the same way, and BEFORE the node
     * itself is appended</b>: the run that precedes a comment belongs in front of it, so a buffer
     * emptied only at an element boundary would move that text past the comment and reorder the
     * very payload this codec promises to carry through.
     * <p>
     * Every run is kept exactly as read; which of them are LAYOUT is decided per element, once
     * that element is complete, by {@code separateLayoutFromContent}.
     *
     * @param reader the stream reader positioned before the document
     * @return the root element together with whatever stood beside it; the root is {@code null}
     *             for an empty document
     * @throws XMLStreamException when the stream is not well-formed XML
     * @throws MergeRulesFormatException when the document nests deeper than
     *             {@link #MAX_ELEMENT_DEPTH}, or builds more nodes than
     *             {@link MergeRulesCodec#MAX_DOCUMENT_NODES}
     */
    private static ParsedTree readTree(XMLStreamReader reader)
        throws XMLStreamException, MergeRulesFormatException
    {
        ParsedTree tree = new ParsedTree();
        Deque<Element> stack = new ArrayDeque<>();
        StringBuilder pending = new StringBuilder();
        // Charged at every node this loop builds, and this is the only place that builds any - so
        // the plain file, the in-memory string and the zip entry are bounded alike, by
        // construction rather than by each of them remembering to ask.
        NodeBudget budget = new NodeBudget();
        while (reader.hasNext())
        {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT)
            {
                // Whatever has been read so far belongs to the element still open above.
                flushText(stack.peek(), pending, budget);
                openElement(reader, stack, budget, tree);
            }
            else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA)
            {
                pending.append(reader.getText());
            }
            else if (event == XMLStreamConstants.COMMENT)
            {
                flushText(stack.peek(), pending, budget);
                budget.charge("a comment"); //$NON-NLS-1$
                tree.add(stack.peek(), MergeRulesDocument.Content.comment(reader.getText()));
            }
            else if (event == XMLStreamConstants.PROCESSING_INSTRUCTION)
            {
                flushText(stack.peek(), pending, budget);
                budget.charge("a processing instruction"); //$NON-NLS-1$
                tree.add(stack.peek(),
                    MergeRulesDocument.Content.processingInstruction(reader.getPITarget(), reader.getPIData()));
            }
            else if (event == XMLStreamConstants.END_ELEMENT)
            {
                flushText(stack.peek(), pending, budget);
                separateLayoutFromContent(stack.pop());
            }
        }
        return tree;
    }

    private static void openElement(XMLStreamReader reader, Deque<Element> stack, NodeBudget budget,
        ParsedTree tree) throws MergeRulesFormatException
    {
        rejectNamespaceUse(reader);
        if (stack.size() >= MAX_ELEMENT_DEPTH)
        {
            throw new MergeRulesFormatException(tooDeep(reader.getLocalName()));
        }
        budget.charge('<' + reader.getLocalName() + '>');
        Element element = new Element(reader.getLocalName());
        for (int i = 0; i < reader.getAttributeCount(); i++)
        {
            element.attribute(reader.getAttributeLocalName(i), reader.getAttributeValue(i));
        }
        if (stack.isEmpty())
        {
            tree.root = element;
        }
        else
        {
            stack.peek().children().add(element);
        }
        stack.push(element);
    }

    /**
     * The running count of nodes one parse has built, and the bound it may not pass.
     * <p>
     * One object per parse rather than a counter threaded through the loop's helpers: the text
     * runs are created inside {@code flushText}, so a plain {@code int} would have to travel out
     * of it and back, and a node that forgot to travel would be a node nobody charged for.
     */
    private static final class NodeBudget
    {
        private int spent;

        /**
         * Charges one node, before it is built.
         *
         * @param what names the node for the refusal, so the message points at where the count ran
         *     out rather than at the document as a whole
         * @throws MergeRulesFormatException when the document builds more nodes than
         *     {@link MergeRulesCodec#MAX_DOCUMENT_NODES}
         */
        void charge(String what) throws MergeRulesFormatException
        {
            if (spent >= MAX_DOCUMENT_NODES)
            {
                throw new MergeRulesFormatException(tooManyNodes(what));
            }
            spent++;
        }

        /**
         * The refusal for a document that builds more nodes than {@link MergeRulesCodec#MAX_DOCUMENT_NODES}.
         * <p>
         * Worded so it cannot be mistaken for either of its two neighbours: the byte refusal says the
         * SOURCE is too large and the depth refusal says it NESTS too far, while this one says the
         * source is within both and still asks for more objects than the workbench can hold. A caller
         * that read "too large" here would go looking for a big file and find a small one.
         *
         * @param what names the node the count ran out on
         * @return the message
         */
        private static String tooManyNodes(String what)
        {
            return "The merge-settings document builds more than " + MAX_DOCUMENT_NODES //$NON-NLS-1$
                + " nodes (the count ran out at " + what + ") and was not read. This is NOT the size " //$NON-NLS-1$ //$NON-NLS-2$
                + "bound and NOT the nesting bound - the source is inside both. Every element, text " //$NON-NLS-1$
                + "run, comment and processing instruction becomes an object holding a map and a " //$NON-NLS-1$
                + "list, so a document made of very many very small tags costs hundreds of times its " //$NON-NLS-1$
                + "own bytes in the workbench's memory, and reading it would spend EDT's heap rather " //$NON-NLS-1$
                + "than this call's. A merge-settings file EDT saves is nowhere near this: its nodes " //$NON-NLS-1$
                + "carry keys and rules and average some twenty source bytes each. Check what the " //$NON-NLS-1$
                + "file actually holds - a generated or concatenated document is the usual answer - " //$NON-NLS-1$
                + "and point this at the merge-settings document itself."; //$NON-NLS-1$
        }
    }

    /**
     * What one parse produced: the root element and the nodes that stood BESIDE it.
     * <p>
     * The two lists exist because XML puts a comment or a processing instruction outside the root
     * when it stands before or after it, and an element cannot hold a sibling. Which list a node
     * belongs to is decided by whether the root has been seen yet, so the order is the document's
     * own and needs no second pass.
     */
    private static final class ParsedTree
    {
        private Element root;

        private final List<Element> prolog = new ArrayList<>();

        private final List<Element> epilog = new ArrayList<>();

        /**
         * Files one node where the document put it.
         *
         * @param owner the element still open, or {@code null} when the node stands outside the
         *            root
         * @param node the comment or processing instruction
         */
        void add(Element owner, Element node)
        {
            if (owner != null)
            {
                owner.children().add(node);
            }
            else if (root == null)
            {
                prolog.add(node);
            }
            else
            {
                epilog.add(node);
            }
        }
    }

    /**
     * Attaches the character data read so far to the element that owns it, exactly as read.
     *
     * @param owner the element the run belongs to, or {@code null} for text outside the root
     * @param pending the accumulated run, cleared by this call
     * @param budget the parse's node budget, charged only when a node is actually built - a run
     *     outside the root is dropped and costs nothing, and neither does an empty one
     * @throws MergeRulesFormatException when the document builds more nodes than
     *     {@link MergeRulesCodec#MAX_DOCUMENT_NODES}
     */
    private static void flushText(Element owner, StringBuilder pending, NodeBudget budget)
        throws MergeRulesFormatException
    {
        if (pending.length() == 0)
        {
            return;
        }
        String content = pending.toString();
        pending.setLength(0);
        if (owner != null)
        {
            budget.charge("a run of character data"); //$NON-NLS-1$
            owner.children().add(MergeRulesDocument.Content.text(content));
        }
    }

    /**
     * Decides, for one finished element, whether the character data it holds is LAYOUT or
     * CONTENT - and drops it only in the first case.
     * <p>
     * <b>The rule is asked of the ELEMENT, not of the run: an element whose character data is
     * entirely whitespace is laid out, and an element with any non-whitespace character data is
     * mixed content - in which case ALL of its character data is content and is kept byte for
     * byte.</b> Indentation between two child elements is whitespace and nothing else, so a file
     * in the canonical layout loses exactly its layout and gets an identical one back, which is
     * what keeps the round trip byte-identical. As soon as a run says something, the whitespace
     * beside it stops being decoration: in {@code <Payload>Hello <Child/> world</Payload>} the
     * spaces around the child are as much a part of the text as the letters, and trimming them
     * rewrites a payload block this codec promises to carry through verbatim. Deciding run by run
     * cannot express that - the space between two children of a mixed element is whitespace-only
     * and still content - which is why the question is asked once per element.
     * <p>
     * The two cases that keep the behaviour they always had: an element whose whole content is
     * text keeps that text byte for byte even when it is blank (a {@code Properties} entry's value
     * is data), unless the element is STRUCTURAL, where a blank body is only how somebody laid the
     * file out.
     * <p>
     * <b>What the rule cannot tell apart</b> is significant whitespace that is ENTIRELY
     * whitespace - {@code <A> <B/> </A>} where the spaces are meant. XML carries no in-band signal
     * for it other than {@code xml:space="preserve"}, which never reaches this rule: an attribute
     * with a prefix means the document uses a namespace, and such a document is REFUSED at the
     * parse (stated on the class). The merge-settings format has no such element; one that had
     * would need the prefix modelled first, which is what that refusal declines to fake.
     *
     * @param element the element whose children are complete
     */
    private static void separateLayoutFromContent(Element element)
    {
        boolean hasLaidOutChild = false;
        boolean hasContent = false;
        for (Element child : element.children())
        {
            if (child.isText())
            {
                hasContent |= !child.textValue().isBlank();
            }
            else
            {
                // An element, a comment and a processing instruction alike: each of them is a node
                // the canonical layout puts on a line of its own, so the whitespace beside it is
                // the indentation that put it there.
                hasLaidOutChild = true;
            }
        }
        if (!hasLaidOutChild)
        {
            if (!hasContent && isStructural(element))
            {
                element.children().clear();
            }
            return;
        }
        if (!hasContent)
        {
            element.children().removeIf(Element::isText);
        }
    }

    private static String tooDeep(String tag)
    {
        return "The merge-settings document nests elements more than " + MAX_ELEMENT_DEPTH //$NON-NLS-1$
            + " levels deep (at '<" + tag + ">') and was not read. A merge-settings file is FLAT: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "the deepest tree the platform writes is a root, a feature collection, an object and " //$NON-NLS-1$
            + "its positional children, so a document this deep is not one - and every walk over " //$NON-NLS-1$
            + "it re-enters once per level, which would spend the workbench's stack instead of " //$NON-NLS-1$
            + "reporting a problem. Check what the file actually holds and read the section you " //$NON-NLS-1$
            + "mean."; //$NON-NLS-1$
    }

    private static boolean isStructural(Element element)
    {
        return MergeRulesDocument.TAG_NODE.equals(element.tag())
            || MergeRulesDocument.TAG_MERGE_SETTINGS.equals(element.tag())
            || MergeRulesDocument.TAG_SETTINGS.equals(element.tag());
    }
}
