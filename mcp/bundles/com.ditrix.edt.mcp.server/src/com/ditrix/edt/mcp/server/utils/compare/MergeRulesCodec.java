/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesArchive.readZip;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesArchive.walkFor;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesFileIdentity.digestOf;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesInput.readAtMost;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesInput.tooLarge;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths.isZip;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlStreams.newSecureFactory;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlStreams.notXml;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlReader.parseXml;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlWriter.writeElement;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesXmlWriter.writeNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.xml.stream.XMLStreamException;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument.Element;

/**
 * Reads and writes EDT's merge-settings file into / out of {@link MergeRulesDocument}.
 * <p>
 * <b>WHICH CONTAINER THE PLATFORM READS DEPENDS ON THE EDT VERSION, and only the zip is read by
 * both.</b> Measured from the bytecode of {@code ComparisonManager.deserializeMergeSettings}: in
 * {@code com._1c.g5.v8.dt.compare} 28.0.1 (EDT 2026.1.2) it opens with the assertion
 * {@code May read merge settings from a xml-file or zip-file} and then branches on the extension;
 * in 29.0.0 (EDT 2026.2.0) the xml branch is GONE - the method opens with
 * {@code Assert.isTrue("zip".equals(FileUtil.getExtension(path)), "Can read merge settings from a zip file")}
 * and the whole class carries no {@code .xml} literal any more. So a {@code .xml} rules file is
 * read by 2026.1 and refused outright by 2026.2, while a {@code .zip} is read by both. READING
 * here accepts either, because either is a file somebody's EDT wrote.
 * <p>
 * <b>Writing a zip needs the comparison's own id, and this codec never invents one.</b> The
 * platform picks the entry whose name (minus its extension) equals
 * {@code <mainProject>_<otherProject>_<ancestorProject>} and merely LOGS A WARNING when no entry
 * matches - a zip whose entry is named anything else is silently ignored by EDT, decisions and
 * all. {@link MergeRulesWriter#writeZip} therefore takes that id as an ARGUMENT: it is knowable only from a live
 * comparison ({@code MergeRulesSnapshot.mergeRulesEntryId}), so a caller that cannot supply it has
 * to write {@code .xml} or refuse - never guess. {@link MergeRulesWriter#write} writes the bare xml document.
 * <p>
 * <b>Writing is canonical and total.</b> The serializer emits every element, attribute and text
 * value the document holds, in the order it holds them, with a fixed layout (UTF-8, LF, two-space
 * indent). Nothing is projected away, so a file written from a parsed file differs from it only
 * in LAYOUT whitespace - and for a file already in this layout, not at all.
 * <p>
 * <b>Layout whitespace and character data are different things, and the line between them is
 * drawn per element:</b> an element whose character data is entirely whitespace is laid out, so
 * that whitespace is regenerated; an element with any non-whitespace character data is mixed
 * content, and then all of its character data - the spaces beside a child element included - is
 * kept byte for byte and written back inline. See
 * {@code separateLayoutFromContent}, which also states the one case the rule cannot tell apart.
 * <p>
 * <b>A comment and a processing instruction are payload too.</b> Both are kept as nodes in
 * document order, beside the text and the child elements, and re-emitted verbatim - a comment is
 * where a human writes down WHY a decision was made, and a rewrite that dropped it would delete
 * exactly the part of the file this codec has no other way to carry. They are kept in the prolog
 * and the epilog as well, where XML puts them outside the root element.
 * <p>
 * Two differences are known and stated rather than implied, because both are invisible to any XML
 * reader: an element with empty content is re-emitted self-closing ({@code <A></A>} becomes
 * {@code <A/>} - the same empty content); and the whitespace between a processing instruction's
 * target and its data is re-emitted as ONE space, because a parser reports the data with that
 * separator already consumed and how many spaces the file spelled is not knowable from what was
 * read.
 * <p>
 * <b>A document that uses an XML namespace is REFUSED, not read.</b> Namespace prefixes are not
 * modelled, and for this format that is not a gap: EDT's own serializer never writes one - it
 * makes no {@code writeNamespace} / {@code setPrefix} call anywhere - and its reader keys on
 * local names, so a prefix can only come from a hand edit, a block pasted in from somewhere else,
 * or a future EDT. What such a file cannot be is CARRIED, and that is why it is refused instead
 * of being read with a stated difference: a namespace declaration is not an attribute, so it is
 * never seen and can never be written back; a prefixed element is read under its local name and
 * comes back stripped; and two attributes that differ only by their prefix share one local name,
 * so the second overwrites the first and a value is deleted outright. Refusing a payload is
 * honest, silently mangling one is not - and the lossless promise on {@link MergeRulesDocument}
 * holds BECAUSE of this refusal. Modelling prefixes is a different job of a different size, and
 * no legitimate file of this format needs it. See {@code rejectNamespaceUse}.
 * <p>
 * <b>A document in which two SIBLING {@code <Node>} elements carry the same {@code Key} is
 * REFUSED too</b>, and for the same reason the namespace case is: it cannot be carried honestly.
 * EDT matches nodes by string equality, so of two siblings under one key only the first is ever
 * found - a rule written to that address updates the first and leaves the second in the file with
 * a rule of its own, and the rewrite then hands back a document that says two different things
 * about one node. The tool already refuses two decisions addressing one node in its own request;
 * this is that same question asked of the file. See {@code rejectDuplicateNodeKeys}.
 * <p>
 * <b>A document that declares an XML version this codec does not write is REFUSED as well</b>, and
 * it is the third member of the same family: what cannot be carried honestly goes back rather than
 * being rewritten into something else. The declaration this class emits is fixed
 * ({@code version="1.0"}), so a source that declared {@code 1.1} would come back declared
 * {@code 1.0} - and that is not a layout difference, it is a different GRAMMAR handed to the next
 * reader. XML 1.1 admits characters 1.0 has no spelling for: measured on this JDK's StAX reader,
 * {@code &#x1;} in text or in an attribute value parses under a {@code 1.1} declaration and yields
 * U+0001, while the same reference under {@code 1.0} is refused outright as "an invalid XML
 * character". Re-emitting that character under a {@code 1.0} declaration therefore produces a file
 * that THIS codec's own {@link #read(Path)} refuses - the tool would report the rules as written
 * and then be unable to read them back, and so would EDT. See {@code rejectUnwritableXmlVersion}.
 */
public final class MergeRulesCodec
{
    /** Extension of the plain-xml form. */
    public static final String XML_EXTENSION = ".xml"; //$NON-NLS-1$

    /** Extension of the zipped form the comparison editor saves. */
    public static final String ZIP_EXTENSION = ".zip"; //$NON-NLS-1$

    private static final String XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"; //$NON-NLS-1$

    static final String NEW_LINE = "\n"; //$NON-NLS-1$

    /**
     * Largest number of bytes this codec reads out of ONE source - a file or a zip entry - before
     * it stops and refuses.
     * <p>
     * The number is a ceiling on damage, not a guess at a real file. A merge-settings file is
     * SPARSE - one {@code Node} line per decision somebody actually made, around a hundred bytes -
     * so even a configuration-wide set of tens of thousands of decisions stays in the low
     * megabytes; the files saved off real comparisons are orders of magnitude under this. What the
     * bound is for is the other direction: whatever is read is parsed by the JVM the workbench
     * itself runs in, into a tree several times the size of its own bytes, so a generated or
     * accidentally bloated source would otherwise exhaust EDT's heap on the way to being parsed,
     * and the IDE - not just this call - would go down.
     * <p>
     * <b>It applies to the plain file exactly as it applies to a zip entry.</b> A zip is the more
     * obvious hazard, because a small archive of compressible bytes expands without bound - but
     * the heap is spent by the PARSE, and a plain {@code .xml} reaches the same parser by the
     * shorter route. Bounding only the zip left the whole defence resting on the caller having
     * chosen the container that is checked.
     * <p>
     * Package-scoped rather than private so the tests can build a document AT the bound instead of
     * restating the number: a test carrying its own copy of it would keep passing if this one moved.
     */
    static final int MAX_DOCUMENT_BYTES = 16 * 1024 * 1024;

    /**
     * Largest number of NODES one parse may build - elements, text runs, comments and processing
     * instructions alike.
     *
     * <h2>Why the byte bound does not already cover this</h2>
     * {@link #MAX_DOCUMENT_BYTES} bounds the SOURCE, and the source is the cheap half. Every node
     * this codec builds is a {@code MergeRulesDocument.Element}, and an {@code Element} owns a
     * {@code LinkedHashMap} and an {@code ArrayList} from the moment it exists, whether or not it
     * ever holds an attribute or a child - so a node costs a couple of hundred bytes of heap
     * against the four its shortest spelling ({@code <a/>}) costs on disk. A document that passes
     * the byte bound while consisting of nothing else builds roughly four million of them, which
     * is a heap cost in the gigabytes: the parse would spend the WORKBENCH'S memory, not this
     * call's, which is the same failure the byte bound exists to prevent and reached by a route it
     * does not watch.
     *
     * <h2>Where the number comes from</h2>
     * It is {@link #MAX_DOCUMENT_BYTES} divided by 16, so the two bounds move together and the
     * rule they express is one rule: <b>an accepted document must average at least sixteen source
     * bytes per node.</b> A real merge-settings file is far denser than that - measured on the
     * saved-file fixture this codec's tests are built from, 855 bytes buy 42 nodes, or 20.4 bytes
     * each, and that is the LAYOUT-heavy count with every indentation run charged as a node of its
     * own. So a document at the byte bound written in this format builds some 824 000 nodes and
     * does not reach the budget, while a document of bare four-byte tags is refused at a quarter of
     * the byte bound - before the tree it would build is several times the size of EDT's heap.
     * <p>
     * <b>It is charged in ONE place</b> - {@code readTree}, which every entry point goes through -
     * so the plain xml file, the in-memory string and the zip entry are bounded by the same count
     * without any of them having to remember to ask. For a zip that count is taken on what the
     * entry EXPANDS to, exactly as the byte bound is, because the parse is charged for the
     * expansion and not for the archive.
     * <p>
     * Package-scoped rather than private so the tests can build a document AT the bound instead of
     * restating the number: a test carrying its own copy of it would keep passing if this one moved.
     */
    static final int MAX_DOCUMENT_NODES = MAX_DOCUMENT_BYTES / 16;

    private MergeRulesCodec()
    {
        // Utility class
    }

    /**
     * Parses merge-settings XML held in memory.
     *
     * @param xml the document text
     * @return the parsed document
     * @throws MergeRulesFormatException when the text is not a {@code Format_version="2.0"}
     *             merge-settings document
     */
    public static MergeRulesDocument parse(String xml) throws MergeRulesFormatException
    {
        try
        {
            return parseXml(newSecureFactory().createXMLStreamReader(new StringReader(xml)));
        }
        catch (XMLStreamException e)
        {
            throw new MergeRulesFormatException(notXml(e), e);
        }
    }

    /**
     * Parses merge-settings XML from a stream. The stream's own encoding declaration is honoured.
     * <p>
     * <b>This entry point is NOT bounded by {@link #MAX_DOCUMENT_BYTES}</b>, and cannot be: a
     * stream has no length, and reading one to find out is the very thing the bound exists to
     * avoid. The bound is applied where a source is opened - {@link #read(Path)} for a file or a
     * zip entry - so a caller who reaches for this method owns the question of how much it is
     * handing over. Every caller inside this codec passes bytes it has already counted.
     *
     * @param in the stream, closed by the caller
     * @return the parsed document
     * @throws MergeRulesFormatException when the stream is not a {@code Format_version="2.0"}
     *             merge-settings document
     */
    public static MergeRulesDocument parse(InputStream in) throws MergeRulesFormatException
    {
        try
        {
            return parseXml(newSecureFactory().createXMLStreamReader(in));
        }
        catch (XMLStreamException e)
        {
            throw new MergeRulesFormatException(notXml(e), e);
        }
    }

    /**
     * Reads a merge-settings file, xml or zip. The returned document records where it came from
     * ({@link MergeRulesDocument.Source#sourceLabel()}), naming the zip entry when there was one - a
     * report must never present "the file" when what was read is one entry out of several.
     *
     * @param file the file to read
     * @return the parsed document
     * @throws IOException when the file cannot be read
     * @throws MergeRulesFormatException when its content is not a merge-settings document, or a
     *             zip does not hold exactly one readable candidate entry
     */
    public static MergeRulesDocument read(Path file) throws IOException, MergeRulesFormatException
    {
        if (isZip(file))
        {
            return readZip(file);
        }
        byte[] content;
        try (InputStream in = Files.newInputStream(file))
        {
            // Read through the same bound as a zip entry, and measured the same way - on the bytes
            // that actually arrive. Files.size() would answer from the directory entry, which is a
            // claim about the file rather than a count of what is being handed to the parser: a
            // file that grows while it is read, a named pipe and a filesystem that reports a size
            // it does not have all defeat it, and the heap is spent by the bytes either way.
            content = readAtMost(in, MAX_DOCUMENT_BYTES);
        }
        if (content == null)
        {
            throw new MergeRulesFormatException(tooLarge("The file '" + file + "' runs", //$NON-NLS-1$ //$NON-NLS-2$
                "Check what it actually holds, and point this at the merge-settings document " //$NON-NLS-1$
                    + "itself.")); //$NON-NLS-1$
        }
        MergeRulesDocument document = parse(new ByteArrayInputStream(content));
        document.source().setSourceLabel(file.toString());
        document.source().setSourceDigest(digestOf(content));
        return document;
    }

    /**
     * Renders a document as canonical merge-settings XML.
     *
     * @param document the document
     * @return the XML text, ending with a newline
     */
    public static String serialize(MergeRulesDocument document)
    {
        StringBuilder out = new StringBuilder(XML_DECLARATION).append(NEW_LINE);
        for (Element node : document.prolog())
        {
            writeNode(out, node, 0, false);
        }
        writeElement(out, document.settings(), 0, false);
        for (Element node : document.epilog())
        {
            writeNode(out, node, 0, false);
        }
        return out.toString();
    }

    /**
     * What the caller has already decided about a file that may be sitting on the target path.
     *
     * <h2>Why the decision is an argument and not a check here</h2>
     * Whether an existing rules file may be replaced is a question about the CALLER'S intent -
     * {@code merge_rules} allows a replacement only when {@code basedOn} names that same file - and
     * this codec cannot answer it. What it can do, and what this enum exists for, is make the
     * decision take effect ATOMICALLY. A caller that answered "there is nothing there" with
     * {@code Files.exists} and then handed the write a move with {@code REPLACE_EXISTING} answered
     * it in two steps, and two concurrent writes both passed the first step and both performed the
     * second: the loser's decisions were destroyed by a call that had promised to refuse exactly
     * that.
     *
     * @see #write(Path, MergeRulesDocument, Target)
     */
    public enum Target
    {
        /**
         * The path must be free, and the write CLAIMS it in the same step that tests it - the
         * create-if-absent the filesystem performs as one indivisible operation. A second writer
         * that gets there first makes this one fail with {@link java.nio.file.FileAlreadyExistsException}
         * instead of overwriting it.
         */
        MUST_NOT_EXIST,
        /**
         * The caller has established that whatever is on the path may be replaced - for
         * {@code merge_rules}, that {@code basedOn} names the very file being written, so the
         * document being written already carries the decisions that file holds.
         */
        MAY_BE_REPLACED
    }

    /**
     * Looks in a zipped merge-rules archive for the entry ONE comparison would restore from, and
     * says what the archive holds instead when there is none.
     *
     * <h2>Why the question exists</h2>
     * A zip of merge settings is not one document but a BAG of them, one per comparison, and EDT
     * restores the single entry that belongs to the comparison being launched. Measured from
     * {@code ComparisonManager.deserializeMergeSettingsFromZipFile} - byte for byte the same
     * method in {@code com._1c.g5.v8.dt.compare} 28.0.1 (EDT 2026.1.2) and 29.0.0 (EDT 2026.2.0):
     * the archive is walked, each entry name is put through
     * {@code com._1c.g5.v8.dt.common.StringUtils.removeExtension} and compared with
     * {@code String.equals} against the comparison's own id, and an archive with NO matching entry
     * produces a logged warning and a {@code null}. The launch then proceeds with no decisions at
     * all - nothing is thrown, and the caller is told nothing. That is the case this lookup exists
     * to turn into an answer.
     *
     * <h2>The matching rule is the platform's, spelled out</h2>
     * {@code removeExtension} keeps the part after the last {@code /} or {@code \} and drops
     * everything from the last {@code .} of THAT part, so {@code saved/A_B_C.xml},
     * {@code A_B_C.zip} and a bare {@code A_B_C} all reduce to {@code A_B_C} - while
     * {@code A_B_C.old.xml} reduces to {@code A_B_C.old} and does not match. The comparison is
     * {@code equals}, so it is CASE-SENSITIVE.
     *
     * <h2>The walk stops at the match, and what it accumulates is bounded</h2>
     * A match SETTLES the question - the answer is a boolean, and no entry after the first match
     * can turn "there is one" into anything else - so the walk returns there and the rest of the
     * archive is never materialised. Nothing is dropped by stopping: the only thing the remaining
     * entries feed is the listing of what the archive holds INSTEAD, which exists for the refusal
     * and which a found lookup therefore has no use for (see {@link ZipEntryLookup}). A duplicate
     * of the entry is not a fact this answer carries either - a lookup asks whether the
     * comparison will find something, and two spellings that both reduce to the id are still
     * something.
     * <p>
     * With no match there is nothing to settle, so the walk runs to the end. It has to: the
     * platform walks every entry, so stopping early would answer "absent" for an archive EDT
     * reads fine, and the refusal's "it holds X instead" is only true of the whole archive.
     * <p>
     * <b>Why there is no {@link MergeRulesArchive#MAX_ZIP_ENTRIES} bound here.</b> That bound refuses what
     * {@link MergeRulesArchive#readZip} RETAINS - a name per entry, kept for every one of them - and this walk
     * retains at most {@link MergeRulesArchive#MAX_LISTED_ZIP_ENTRIES} names however long it runs, so the cost it
     * exists to refuse is already absent. What is left is the per-entry {@code ZipEntry} the
     * enumeration hands out, which is garbage on the next iteration, and a bound could only be
     * charged AFTER {@code ZipFile} has read and validated the whole central directory on open -
     * so it would bound nothing that has not already been paid for. Refusing past a bound would
     * cost something real, though: an archive whose matching entry sits past it would be refused
     * while the platform restores from it, and a false refusal is worse than the silence this
     * lookup exists to remove.
     *
     * @param file the archive to look in
     * @param entryId the id this comparison will look for, already without an extension
     * @return what the archive holds
     * @throws IOException when the archive cannot be opened or read
     */
    public static ZipEntryLookup lookUpEntry(Path file, String entryId) throws IOException
    {
        return walkFor(file, entryId, null).lookup();
    }

    /**
     * Copies the ONE entry a comparison would restore from into a NEW single-entry archive at
     * {@code target}, so a launch reads a file whose size is the size of what it reads.
     *
     * <h2>Why one entry is the whole archive as far as the platform is concerned</h2>
     * Measured from {@code ComparisonManager.deserializeMergeSettingsFromZipFile}
     * ({@code com._1c.g5.v8.dt.compare} 29.0.0, EDT 2026.2.0): it opens {@code new ZipFile(path)},
     * walks {@code entries()}, and at the FIRST entry whose name minus its extension equals the
     * comparison's own id it deserializes THAT entry and returns. No other entry is opened, none is
     * needed, and an archive with no match produces a logged warning and a {@code null}. So an
     * archive holding just that entry, under the entry's own name, answers the platform's lookup
     * exactly as the original did - and the walk here stops at the first match too, which is the
     * same entry the platform would have taken.
     *
     * <h2>What this bounds, and what it does not</h2>
     * The whole-archive copy this replaces was unbounded: a valid archive holding the expected
     * small entry beside a multi-gigabyte unrelated one was duplicated byte for byte before
     * anything was looked up, and neither {@link #MAX_DOCUMENT_BYTES} nor {@link MergeRulesArchive#MAX_ZIP_ENTRIES}
     * covered a raw copy. Now nothing but the addressed entry is read at all, and the entry itself
     * is read through {@link MergeRulesInput#readAtMost} at {@link #MAX_DOCUMENT_BYTES} - the same ceiling this
     * codec puts on a merge-settings document read from anywhere else. There is still no
     * {@link MergeRulesArchive#MAX_ZIP_ENTRIES} bound on the WALK, for the reason {@link #lookUpEntry} states.
     *
     * <h2>The two failures are told apart, and the asymmetry is the point</h2>
     * Reading the SOURCE - opening the archive, inflating the addressed entry - throws
     * {@link IOException}: nothing was established, and a caller who turned that into a refusal
     * would be refusing an archive it never managed to look at. Producing the TARGET does not
     * throw; it answers {@link AddressedEntryCopy#failure()}, because the archive WAS read and what
     * failed is this codec's own promise to hold a copy of it. Callers act on those differently.
     *
     * @param source the archive to copy the entry out of
     * @param entryId the id this comparison will look for, already without an extension
     * @param target the file to write the single-entry archive to; overwritten, never appended to
     * @return what the archive holds, and whether the copy was produced
     * @throws IOException when the archive cannot be opened, or the addressed entry cannot be read
     */
    public static AddressedEntryCopy copyAddressedEntry(Path source, String entryId, Path target)
        throws IOException
    {
        if (target == null)
        {
            throw new IllegalArgumentException("a copy needs somewhere to go"); //$NON-NLS-1$
        }
        return walkFor(source, entryId, target);
    }

    /**
     * What {@link MergeRulesCodec#copyAddressedEntry} found, and whether it could keep it.
     * <p>
     * Two facts that a single boolean would fuse into one: whether the archive HOLDS the entry a
     * comparison would restore from, and whether the private copy of it was produced. The first is
     * about the caller's file and the second is about this process, and a caller acts on them
     * differently - the first refuses the launch as unaddressed, the second refuses it as
     * unverifiable, and neither is "there is nothing to say".
     */
    public static final class AddressedEntryCopy
    {
        private final ZipEntryLookup lookup;

        private final String failure;

        private AddressedEntryCopy(ZipEntryLookup lookup, String failure)
        {
            this.lookup = lookup;
            this.failure = failure;
        }

        /**
         * @param lookup what the archive holds
         * @param failure why the copy was not produced, or {@code null} when it was (or when none
         *     was asked for)
         * @return the outcome
         */
        static AddressedEntryCopy of(ZipEntryLookup lookup, String failure)
        {
            return new AddressedEntryCopy(lookup, failure);
        }

        /** @return what the archive holds - see {@link ZipEntryLookup} */
        public ZipEntryLookup lookup()
        {
            return lookup;
        }

        /**
         * @return why the private copy was not produced, or {@code null} when nothing failed;
         *     always {@code null} when the entry is absent, because then there was nothing to copy
         */
        public String failure()
        {
            return failure;
        }
    }

    /**
     * What {@link MergeRulesCodec#lookUpEntry} saw in one archive.
     * <p>
     * Two facts, kept apart on purpose: whether the entry a comparison will look for is THERE, and
     * what the archive holds if it is not. The second is the only thing that lets a refusal say
     * something a caller can act on - "a zip of somebody else's comparison" and "a zip of the
     * wrong kind entirely" look identical without it.
     * <p>
     * <b>The second fact belongs to the ABSENT answer only, and this class enforces that rather
     * than trusting it.</b> The walk stops at a match, so a found lookup has seen the archive only
     * as far as the entry it was looking for - and a listing of what was walked up to there is not
     * a listing of what the archive holds. Rather than hand out that half-listing as if it were
     * the whole, a found lookup holds no listing at all and {@link #describeContents()} refuses to
     * invent one.
     */
    public static final class ZipEntryLookup
    {
        private final boolean found;

        private final List<String> kept;

        private final int walked;

        private ZipEntryLookup(boolean found, List<String> kept, int walked)
        {
            this.found = found;
            this.kept = kept;
            this.walked = walked;
        }

        /**
         * The answer for an archive the entry was found in, after {@code walked} entries.
         *
         * @param walked how many entries the walk read, the match included
         * @return the lookup
         */
        static ZipEntryLookup found(int walked)
        {
            return new ZipEntryLookup(true, List.of(), walked);
        }

        /**
         * The answer for an archive the entry is not in, which is the whole of it.
         *
         * @param kept the first {@link MergeRulesCodec#MAX_LISTED_ZIP_ENTRIES} names
         * @param walked how many entries the archive holds
         * @return the lookup
         */
        static ZipEntryLookup absent(List<String> kept, int walked)
        {
            return new ZipEntryLookup(false, kept, walked);
        }

        /**
         * @return whether an entry the comparison will pick up is in the archive
         */
        public boolean found()
        {
            return found;
        }

        /**
         * How many entries the walk read before it had the answer: the position of the match when
         * there is one, and the whole archive when there is not.
         * <p>
         * Exposed because it is the one observable difference between a walk that stops at the
         * match and one that runs on past it, and a walk that runs on is what this lookup must
         * not do while a launch waits on it.
         *
         * @return the number of entries read
         */
        public int entriesWalked()
        {
            return walked;
        }

        /**
         * Names what the archive holds, for a refusal that has to say what was there instead.
         * <p>
         * Bounded the same way {@link MergeRulesCodec#listEntries} is bounded, and for the same
         * reason: past {@link MergeRulesCodec#MAX_LISTED_ZIP_ENTRIES} names the rest is COUNTED,
         * so a huge archive costs a sentence rather than a page.
         *
         * @return the entry names, or {@code it is empty} when there are none
         * @throws IllegalStateException when the entry WAS found, because then the walk stopped
         *             at it and no answer about the rest of the archive was ever read
         */
        public String describeContents()
        {
            if (found)
            {
                throw new IllegalStateException(
                    "A found lookup does not describe an archive's contents: the walk stops at " //$NON-NLS-1$
                        + "the match, so what it saw is the entries up to that point and not what " //$NON-NLS-1$
                        + "the archive holds. Ask this only where found() is false."); //$NON-NLS-1$
            }
            if (walked == 0)
            {
                return "it is empty"; //$NON-NLS-1$
            }
            if (walked <= kept.size())
            {
                return String.join(", ", kept); //$NON-NLS-1$
            }
            return String.join(", ", kept) + " and " + (walked - kept.size()) + " more"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * Raised when a file is not a merge-settings document this codec can read. Carries a message
     * naming the value that was found and what to do about it, so a tool can surface it as-is.
     */
    public static final class MergeRulesFormatException extends Exception
    {
        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param message the actionable message
         */
        public MergeRulesFormatException(String message)
        {
            super(message);
        }

        /**
         * Creates the exception.
         *
         * @param message the actionable message
         * @param cause the underlying failure
         */
        public MergeRulesFormatException(String message, Throwable cause)
        {
            super(message, cause);
        }
    }
}
