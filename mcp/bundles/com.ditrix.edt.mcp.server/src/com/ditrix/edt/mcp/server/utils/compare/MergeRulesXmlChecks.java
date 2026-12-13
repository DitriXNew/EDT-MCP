/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import javax.xml.stream.XMLStreamReader;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;

/** Rejects namespaced documents and XML versions the writer cannot preserve. */
final class MergeRulesXmlChecks
{
    private MergeRulesXmlChecks()
    {
    }

    /**
     * The XML version {@link MergeRulesCodec#XML_DECLARATION} spells, and so the only one this codec can hand
     * back. A source that declares anything else is refused rather than re-declared - see
     * {@link #rejectUnwritableXmlVersion(String)}.
     */
    private static final String WRITABLE_XML_VERSION = "1.0"; //$NON-NLS-1$

    /**
     * Refuses a source whose XML declaration names a version this codec cannot hand back.
     *
     * <h2>Why the DECLARATION is what is judged, and not the characters</h2>
     * The serializer prints one fixed declaration, {@link MergeRulesCodec#XML_DECLARATION}, so every rewrite comes
     * back as XML 1.0 whatever the source said. That is not a layout difference of the kind this
     * class's javadoc allows: the version decides which characters the document may hold at all,
     * so re-declaring it hands the next reader a grammar the file was never checked against.
     * <p>
     * <b>The route by which that goes wrong has exactly one entrance, and this is it.</b> Measured
     * on this JDK's StAX reader, with the same factory settings {@link MergeRulesXmlReader#newSecureFactory()} uses:
     * <ul>
     * <li>{@code &#x1;} in character data or in an attribute value parses under a {@code 1.1}
     * declaration and arrives in the model as U+0001, and the same reference under a {@code 1.0}
     * declaration is refused - {@code Character reference "&#x1" is an invalid XML character} on
     * one reader, {@code Illegal character entity: expansion character (code 0x1} on another; the
     * refusal is the platform's, and so is its wording;</li>
     * <li>a LITERAL U+0001 is refused under BOTH versions, in content and in a comment alike, so a
     * restricted character can only ever enter through a character reference;</li>
     * <li>a declaration of {@code 1.2} never reaches this method - the reader refuses it itself
     * with {@code XML version "1.2" is not supported}.</li>
     * </ul>
     * So refusing the declaration closes the whole family at its single entrance, and no scan of
     * the parsed characters is needed to do it: nothing 1.0 cannot spell can be in a document that
     * declared 1.0, and nothing else is read.
     * <p>
     * <b>A 1.1 source with only ordinary characters is refused too</b>, and that is deliberate
     * rather than collateral. Two reasons, either of which is enough. The rewrite would silently
     * REPLACE the declaration, which is content of the file this codec promises to give back
     * unchanged. And XML 1.1 normalises U+0085 and U+2028 to a line feed where 1.0 does not, so a
     * 1.1 source's line ends come back differently and a rewrite would bake that in under a
     * declaration that never asked for it. Judging the repertoire instead would wave both through
     * while looking stricter.
     * <p>
     * <b>What is NOT refused:</b> a document with no declaration at all. The reader then applies
     * 1.0's rules - {@code getVersion()} answers {@code null} - so the parsed document is one this
     * codec can write, and adding the declaration on the way out is the canonical layout this class
     * has always produced.
     *
     * @param version the version the declaration named, or {@code null} when there was none
     * @throws MergeRulesFormatException when the version is neither absent nor
     *             {@link #WRITABLE_XML_VERSION}
     */
    static void rejectUnwritableXmlVersion(String version) throws MergeRulesFormatException
    {
        if (version == null || WRITABLE_XML_VERSION.equals(version))
        {
            return;
        }
        throw new MergeRulesFormatException(unwritableXmlVersion(version));
    }

    /**
     * Refuses one element that uses an XML namespace, in any of the three shapes it can take.
     * <p>
     * <b>The three shapes are checked separately because a reader reports them separately, and
     * each of them breaks the round trip on its own.</b> A namespace DECLARATION is not an
     * attribute - {@code getAttributeCount()} does not count it - so it is never read and can
     * never be written back; a PREFIXED ELEMENT is reported under its local name, so it comes back
     * with the prefix gone; and a PREFIXED ATTRIBUTE shares its local name with an unprefixed
     * sibling, so the two land on ONE key in the attribute map and the second silently DESTROYS
     * the first. The third is the reason this is a refusal rather than a stated difference: the
     * other two rewrite the file, that one deletes a value out of it.
     * <p>
     * <b>The order is prefix first, declaration last</b>, so the refusal names the thing that is
     * actually in the way rather than the declaration that merely enabled it - and so each of the
     * three checks is reachable on its own, since a prefixed name normally carries its declaration
     * on the very same element. The implicit {@code xml} prefix needs no declaration at all
     * ({@code xml:space="preserve"} beside a plain {@code space} attribute is the collision above
     * with nothing declared anywhere), which is the case only the attribute check can catch.
     *
     * @param reader the stream reader positioned on a START_ELEMENT
     * @throws MergeRulesFormatException when the element carries a prefix, a prefixed attribute or
     *             a namespace declaration
     */
    static void rejectNamespaceUse(XMLStreamReader reader) throws MergeRulesFormatException
    {
        String elementPrefix = reader.getPrefix();
        if (elementPrefix != null && !elementPrefix.isEmpty())
        {
            throw new MergeRulesFormatException(usesNamespace("the element '<" + elementPrefix //$NON-NLS-1$
                + ':' + reader.getLocalName() + ">' is prefixed")); //$NON-NLS-1$
        }
        rejectNamespacedAttributes(reader);
        if (reader.getNamespaceCount() > 0)
        {
            String declaredPrefix = reader.getNamespacePrefix(0);
            String declaration = declaredPrefix == null || declaredPrefix.isEmpty()
                ? "xmlns" : "xmlns:" + declaredPrefix; //$NON-NLS-1$ //$NON-NLS-2$
            throw new MergeRulesFormatException(usesNamespace("'<" + reader.getLocalName() //$NON-NLS-1$
                + ">' declares " + declaration + "=\"" + reader.getNamespaceURI(0) + '"')); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static void rejectNamespacedAttributes(XMLStreamReader reader) throws MergeRulesFormatException
    {
        for (int i = 0; i < reader.getAttributeCount(); i++)
        {
            String attributePrefix = reader.getAttributePrefix(i);
            if (attributePrefix != null && !attributePrefix.isEmpty())
            {
                throw new MergeRulesFormatException(usesNamespace("the attribute '" //$NON-NLS-1$
                    + attributePrefix + ':' + reader.getAttributeLocalName(i) + "' on '<" //$NON-NLS-1$
                    + reader.getLocalName() + ">' is prefixed")); //$NON-NLS-1$
            }
        }
    }

    /**
     * The one refusal every namespace shape ends in, naming what was found and what to do.
     *
     * @param found what the reader saw, phrased as a clause
     * @return the message
     */
    private static String usesNamespace(String found)
    {
        return "The merge-settings document uses an XML namespace (" + found //$NON-NLS-1$
            + ") and was not read. The merge-settings format declares none: EDT's own serializer " //$NON-NLS-1$
            + "never writes a namespace and its reader keys on local names, so a prefix here comes " //$NON-NLS-1$
            + "from a hand edit or a block pasted in from somewhere else. Reading it would not " //$NON-NLS-1$
            + "carry it through: a declaration is not an attribute and cannot be written back, a " //$NON-NLS-1$
            + "prefixed element comes back without its prefix, and two attributes that differ only " //$NON-NLS-1$
            + "by their prefix share one name - the second DESTROYS the first and its value is " //$NON-NLS-1$
            + "gone. Refusing the file is what keeps that payload intact, because a rewrite of it " //$NON-NLS-1$
            + "would not. Save the settings again from EDT's comparison window ('Save merge " //$NON-NLS-1$
            + "settings'), or remove the foreign block from the file, and read it again."; //$NON-NLS-1$
    }

    /**
     * The refusal for a source declaring an XML version this codec cannot write back.
     *
     * @param version the version the declaration named
     * @return the message
     */
    private static String unwritableXmlVersion(String version)
    {
        return "The merge-settings document declares XML version '" + version //$NON-NLS-1$
            + "' and was not read. This tool writes one declaration - '" + WRITABLE_XML_VERSION //$NON-NLS-1$
            + "' - so rewriting the file would hand it back declaring a version it was never " //$NON-NLS-1$
            + "checked against, and that is a different grammar rather than a difference in " //$NON-NLS-1$
            + "layout. XML 1.1 admits characters 1.0 has no spelling for: a '&#x1;' in a value " //$NON-NLS-1$
            + "reads perfectly well under a '1.1' declaration and is an invalid character under a " //$NON-NLS-1$
            + "'1.0' one, so the rewritten file would be one this tool - and EDT - could no " //$NON-NLS-1$
            + "longer read, after reporting the rules as written. 1.1 also folds U+0085 and " //$NON-NLS-1$
            + "U+2028 into line feeds, which 1.0 keeps as themselves. Save the settings again " //$NON-NLS-1$
            + "from EDT's comparison window ('Save merge settings'), which writes '" //$NON-NLS-1$
            + WRITABLE_XML_VERSION + "'; or, if the file really holds nothing but ordinary " //$NON-NLS-1$
            + "characters, change its declaration to '" + WRITABLE_XML_VERSION //$NON-NLS-1$
            + "' yourself and read it again."; //$NON-NLS-1$
    }
}
