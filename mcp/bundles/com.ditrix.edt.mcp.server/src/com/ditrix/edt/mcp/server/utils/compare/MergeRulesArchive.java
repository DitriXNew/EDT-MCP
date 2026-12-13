/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MAX_DOCUMENT_BYTES;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.XML_EXTENSION;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.parse;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesFileIdentity.digestOf;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesInput.readAtMost;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesInput.tooLarge;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesReservation.describeFailure;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.AddressedEntryCopy;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.MergeRulesFormatException;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.ZipEntryLookup;

/** Walks a bounded zip archive for a specific entry or identifies the single document to read. */
final class MergeRulesArchive
{
    private MergeRulesArchive()
    {
    }

    /**
     * Largest number of entries {@link #readZip(Path)} walks before it refuses the archive.
     * <p>
     * The third member of one family, and it is bounded for the same reason as the other two:
     * {@link MergeRulesCodec#MAX_DOCUMENT_BYTES} bounds what one entry EXPANDS to and {@link MergeRulesXmlReader#MAX_ELEMENT_DEPTH}
     * bounds what the parse builds out of it, but both of those are spent only once an entry has
     * been CHOSEN - and choosing one walks the whole directory first. So an archive with a huge
     * directory exhausts the workbench's heap in that walk, before a single byte is decompressed
     * and before either existing bound is consulted. A bound that starts after the enumeration is
     * no bound on the enumeration.
     * <p>
     * <b>What this bound saves, stated exactly.</b> {@code ZipFile} has already read the central
     * directory into memory by the time this loop starts, so the CEN itself is not what is being
     * prevented - the JDK charged for that on open, and nothing here can give it back. What the
     * loop adds on top is a materialised {@code ZipEntry} plus a retained name {@code String} per
     * entry, which is a multiple of the CEN rather than a fraction of it, and it is that multiple
     * this bound refuses to pay.
     * <p>
     * The number is far past any real archive. EDT's comparison window saves ONE entry per
     * comparison - {@code '<mainProject>_<otherProject>_<ancestorProject>.xml'} - and this codec
     * already refuses anything that does not resolve to exactly one candidate, so a legitimate
     * source is a single-entry zip. A thousand is three orders of magnitude past that, and the
     * names kept for it are tens of kilobytes rather than the gigabytes an unbounded walk allows.
     */
    private static final int MAX_ZIP_ENTRIES = 1024;

    /**
     * Largest number of entry names the "not exactly one entry" refusal lists.
     * <p>
     * The refusal exists so the caller can see WHAT the archive holds instead of what was
     * expected, and a handful of names does that. Listing all of them does not: the message is
     * built by joining every name, so an archive at {@link #MAX_ZIP_ENTRIES} would answer a
     * one-line question with a message tens of kilobytes long - the same unbounded accumulation
     * the bound above exists to prevent, moved from the walk into the answer. What is left out is
     * COUNTED rather than dropped silently, because a list that simply stops reads as the whole of
     * what is in there.
     */
    static final int MAX_LISTED_ZIP_ENTRIES = 20;

    /**
     * The one walk both public faces above are: the platform's matching rule, applied once.
     *
     * @param file the archive to walk
     * @param entryId the id to match, already without an extension
     * @param target where to copy the matched entry, or {@code null} to answer what is there and
     *     copy nothing
     * @return what the archive holds, and - when a target was given - whether the copy was produced
     * @throws IOException when the archive cannot be opened, or the matched entry cannot be read
     */
    static AddressedEntryCopy walkFor(Path file, String entryId, Path target)
        throws IOException
    {
        try (ZipFile zip = new ZipFile(file.toFile()))
        {
            List<String> kept = new ArrayList<>();
            int walked = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements())
            {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                // Directory entries are counted and compared like any other, because the
                // platform's own walk does not skip them: a lookup that did could answer "absent"
                // where EDT answers "found", and a false refusal is worse than the silence.
                walked++;
                if (MergeRulesPaths.removeExtension(name).equals(entryId))
                {
                    ZipEntryLookup found = ZipEntryLookup.found(walked);
                    return target == null ? AddressedEntryCopy.of(found, null)
                        : copyEntry(zip, entry, target, found);
                }
                if (kept.size() < MAX_LISTED_ZIP_ENTRIES)
                {
                    kept.add(name);
                }
            }
            return AddressedEntryCopy.of(ZipEntryLookup.absent(kept, walked), null);
        }
    }

    /**
     * Writes one entry into a new single-entry archive, under the name it already has.
     * <p>
     * The name is carried over unchanged because it is what the platform matches on: a name that
     * reduced to the id in the source reduces to it here too, whatever directory prefix or
     * extension it wears. The bytes are re-deflated rather than moved across raw - the JDK offers
     * no raw entry copy - which is why the expanded size is what is bounded.
     *
     * @param zip the open source archive
     * @param entry the matched entry
     * @param target the file to write
     * @param found the lookup to report alongside
     * @return the copy's outcome
     * @throws IOException when the entry itself cannot be read - a failure of the SOURCE
     */
    private static AddressedEntryCopy copyEntry(ZipFile zip, ZipEntry entry, Path target,
        ZipEntryLookup found) throws IOException
    {
        byte[] content;
        try (InputStream in = zip.getInputStream(entry))
        {
            content = readAtMost(in, MAX_DOCUMENT_BYTES);
        }
        if (content == null)
        {
            return AddressedEntryCopy.of(found,
                tooLarge("the entry '" + entry.getName() + "' expands", //$NON-NLS-1$ //$NON-NLS-2$
                    "Extract it and check what it actually holds.")); //$NON-NLS-1$
        }
        try
        {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream out = new ZipOutputStream(bytes))
            {
                out.putNextEntry(new ZipEntry(entry.getName()));
                out.write(content);
                out.closeEntry();
            }
            Files.write(target, bytes.toByteArray());
        }
        catch (IOException | RuntimeException e)
        {
            return AddressedEntryCopy.of(found, "the entry '" + entry.getName() //$NON-NLS-1$
                + "' could not be written to a private copy (" + describeFailure(e) + ")."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return AddressedEntryCopy.of(found, null);
    }

    static MergeRulesDocument readZip(Path file) throws IOException, MergeRulesFormatException
    {
        try (ZipFile zip = new ZipFile(file.toFile()))
        {
            List<String> walkedNames = new ArrayList<>();
            ZipEntry entry = selectEntry(zip, walkedNames);
            byte[] content;
            try (InputStream in = zip.getInputStream(entry))
            {
                content = readAtMost(in, MAX_DOCUMENT_BYTES);
            }
            if (content == null)
            {
                throw new MergeRulesFormatException(
                    tooLarge("The zip entry '" + entry.getName() + "' expands", //$NON-NLS-1$ //$NON-NLS-2$
                        "Extract the entry, check what it actually holds, and read it as '.xml'.")); //$NON-NLS-1$
            }
            MergeRulesDocument document = parse(new ByteArrayInputStream(content));
            document.source().setSourceLabel(file + "!" + entry.getName()); //$NON-NLS-1$
            document.source().setSourceEntry(entry.getName());
            document.source().setSourceDigest(digestOf(content));
            // What the archive held BESIDES the entry that was read, carried on the document
            // because this is the only moment it is knowable. An archive of one merge-settings
            // entry beside a notes file reads perfectly well - the candidate is unambiguous - and
            // a caller who then rewrites that same path would have had the notes file replaced by
            // a single-entry archive with nothing said about it. Recorded here; judged by the
            // writer, which is where a replacement is decided.
            //
            // EVERY other entry, and 'walked' rather than 'names': the loop above skips a
            // DIRECTORY entry, and an entry is a directory to ZipEntry when its name ends in
            // '/' - which says nothing about whether it holds bytes. Measured on this JDK:
            // putNextEntry(new ZipEntry("notes/")) followed by write(...) produces an entry that
            // answers isDirectory() == true and hands back its payload. A guard that excluded
            // those would rest on a premise the format does not support, so nothing is excluded
            // here but the entry that was actually read.
            List<String> others = new ArrayList<>(walkedNames);
            others.remove(entry.getName());
            document.source().setUnreadContainerEntries(others);
            // The archive's own COMMENT is destroyed by a rewrite exactly as an entry is - the
            // replacement is a fresh archive and carries none - so it is reported the same way.
            // It is not an entry and does not go in the list; a caller who is told "1 other
            // entry" and finds a comment gone would have been told something false.
            document.source().setContainerCarriedComment(zip.getComment() != null);
            // Metadata carried by the merge-settings entry ITSELF. Unlike a sidecar it is not
            // refused, because this entry is precisely what the caller asked to replace - the
            // rewrite gives it the comparison's own name and the new document as content, so a
            // brand-new entry is the operation rather than a side effect of it. It is still lost,
            // so it is REPORTED: this tool does not let a caller find out afterwards.
            document.source().setReadEntryCarriedMetadata(
                entry.getComment() != null || entry.getExtra() != null);
            return document;
        }
    }

    private static ZipEntry selectEntry(ZipFile zip, List<String> walkedNames) throws MergeRulesFormatException
    {
        List<ZipEntry> candidates = new ArrayList<>();
        List<String> names = new ArrayList<>();
        // Every entry the archive lists, directories included - the list the WRITER is judged
        // against. 'names' below stays what it always was, the entries a merge-settings
        // document could have come out of, because that is what picks the candidate and what
        // the "not exactly one entry" refusal describes. Two different questions, two lists.
        Enumeration<? extends ZipEntry> entries = zip.entries();
        int walked = 0;
        while (entries.hasMoreElements())
        {
            ZipEntry entry = entries.nextElement();
            // Counted BEFORE the directory test, and every entry counts. What has to be
            // bounded is the WALK: an archive of nothing but directory entries would skip the
            // accumulation below and still spin this loop once per entry, so a bound that
            // only counted what is kept would not bound the loop it lives in.
            if (++walked > MAX_ZIP_ENTRIES)
            {
                throw new MergeRulesFormatException(tooManyEntries());
            }
            walkedNames.add(entry.getName());
            if (entry.isDirectory())
            {
                continue;
            }
            names.add(entry.getName());
            if (entry.getName().toLowerCase(Locale.ROOT).endsWith(XML_EXTENSION))
            {
                candidates.add(entry);
            }
        }
        return selectDocument(zip, candidates, names, walkedNames);
    }

    private static ZipEntry selectDocument(ZipFile zip, List<ZipEntry> candidates,
        List<String> names, List<String> walkedNames) throws MergeRulesFormatException
    {
        if (candidates.isEmpty() && names.size() == 1)
        {
            // A single entry with no extension is still unambiguous.
            candidates.add(zip.getEntry(names.get(0)));
        }
        if (candidates.size() != 1)
        {
            // Described from the WHOLE walk, not from the candidates: 'names' drops
            // directory entries, so an archive holding nothing but 'notes/' was reported as
            // "it is empty" - a false statement about the caller's own file, and the more
            // misleading because such an entry can carry bytes.
            throw new MergeRulesFormatException("The zip does not hold exactly one merge-settings entry: " //$NON-NLS-1$
                + (walkedNames.isEmpty() ? "it is empty" : listEntries(walkedNames)) //$NON-NLS-1$
                + ". A comparison saves one entry per comparison, named " //$NON-NLS-1$
                + "'<mainProject>_<otherProject>_<ancestorProject>.xml'; extract the entry you " //$NON-NLS-1$
                + "mean and read it as .xml."); //$NON-NLS-1$
        }
        return candidates.get(0);
    }

    /**
     * The refusal for an archive with more entries than {@link #MAX_ZIP_ENTRIES}.
     * <p>
     * It names no entry at all, and that is the point: the names are exactly what was refused to
     * be accumulated, so quoting them here would spend the memory the refusal exists to save.
     *
     * @return the message
     */
    private static String tooManyEntries()
    {
        return "The zip lists more than " + MAX_ZIP_ENTRIES //$NON-NLS-1$
            + " entries and was not read. A merge-settings archive holds ONE entry - the settings " //$NON-NLS-1$
            + "a comparison saved - so an archive this large is not one, and finding an entry in " //$NON-NLS-1$
            + "it means materialising every entry it lists, which would spend the workbench's " //$NON-NLS-1$
            + "heap before anything was even decompressed. Check what the archive actually " //$NON-NLS-1$
            + "holds, extract the entry you mean, and read it as '.xml'."; //$NON-NLS-1$
    }

    /**
     * Lists entry names for the "not exactly one entry" refusal, keeping at most
     * {@link #MAX_LISTED_ZIP_ENTRIES} of them and COUNTING the rest.
     *
     * @param names every non-directory entry name, in the order the archive lists them
     * @return the names to print
     */
    private static String listEntries(List<String> names)
    {
        if (names.size() <= MAX_LISTED_ZIP_ENTRIES)
        {
            return String.join(", ", names); //$NON-NLS-1$
        }
        return String.join(", ", names.subList(0, MAX_LISTED_ZIP_ENTRIES)) //$NON-NLS-1$
            + " and " + (names.size() - MAX_LISTED_ZIP_ENTRIES) + " more"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
