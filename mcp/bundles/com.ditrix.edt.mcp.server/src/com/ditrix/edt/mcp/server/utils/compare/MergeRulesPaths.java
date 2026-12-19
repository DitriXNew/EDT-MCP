/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.XML_EXTENSION;
import static com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec.ZIP_EXTENSION;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Resolves symbolic links and recognises supported merge settings file names. */
public final class MergeRulesPaths
{
    private MergeRulesPaths()
    {
    }

    /**
     * Largest number of symbolic links {@link #followSymbolicLink(Path)} walks through before it
     * refuses.
     * <p>
     * A ring is caught by identity and named as a ring; this bound is for the chain that never
     * repeats a path yet never ends either - a link whose destination is reached through another
     * link to a directory grows the path at every hop, so "no path seen twice" does not by itself
     * terminate. Forty is what Linux allows one path resolution ({@code SYMLOOP_MAX} is 8 in
     * POSIX), so a chain this codec refuses is one the operating system would refuse too.
     */
    private static final int MAX_SYMLINK_HOPS = 40;

    /**
     * The file the bytes must actually land on: the target itself, or - when the target is a
     * symbolic link - the file at the END of the chain of links it starts.
     * <p>
     * A DANGLING link is resolved through its own recorded destination rather than through the
     * filesystem, which cannot answer for a file that is not there: the write then creates the
     * file the link points at, which is what following the link means, instead of turning the link
     * into a regular file.
     * <p>
     * <b>The whole chain, one link at a time.</b> A link may name another link, and resolving only
     * the first hop puts the write on the INTERMEDIATE link - which the move then replaces with a
     * regular file, deleting a link nobody asked about and leaving the file at the end of the
     * chain with its old content, while the report says the rules were written. That is the very
     * defect following a link exists to prevent, one remove further along, so the walk continues
     * until it reaches something that is not a link. Each hop resolves a relative destination
     * against THAT hop's own directory, not the original file's.
     *
     * @param file an absolute path
     * @return the path to write, never {@code null}
     * @throws IOException when a link cannot be read, or the chain rings or runs past
     *             {@link #MAX_SYMLINK_HOPS}
     */
    public static Path followSymbolicLink(Path file) throws IOException
    {
        if (!Files.isSymbolicLink(file))
        {
            return file;
        }
        try
        {
            // Resolves the whole chain in one call - and canonicalises it - whenever every hop
            // exists. It cannot answer for a chain that ends in a missing file, or one that rings.
            return file.toRealPath();
        }
        catch (IOException e)
        {
            return walkDanglingChain(file);
        }
    }

    /**
     * Follows a chain of symbolic links by reading each link's recorded destination, stopping at
     * the first hop that is not a link.
     * <p>
     * A path already seen is a RING: it would be followed for ever, and there is no file at the
     * end of it to write, so it is refused rather than resolved. Identity is compared on the
     * NORMALISED path, which is what makes {@code a -> ./a} the same hop as {@code a}; the path
     * carried forward is the un-normalised one, because collapsing {@code ..} across a symlinked
     * directory would name a different file than the link does.
     *
     * @param start the link to start from, absolute
     * @return the first path in the chain that is not a symbolic link
     * @throws IOException when a link cannot be read, or the chain rings or runs too long
     */
    private static Path walkDanglingChain(Path start) throws IOException
    {
        return walkLinkChain(start,
            path -> Files.isSymbolicLink(path) ? Files.readSymbolicLink(path) : null);
    }

    /**
     * The chain walk itself, over any source of link destinations.
     * <p>
     * Package-private, and taking the reader as an argument, so that the ring and the hop bound
     * are provable WITHOUT a filesystem that grants symbolic links: creating one on Windows needs
     * a privilege the build does not have, and a test that is skipped proves nothing about the
     * loop it was written for.
     *
     * <h2>Declared limitation: a relative destination is resolved LEXICALLY</h2>
     * <b>What is not guaranteed.</b> For a DANGLING chain - the only chain that reaches this walk,
     * since a chain whose every hop exists is resolved by {@code Path.toRealPath()} one level up -
     * a hop whose recorded destination is RELATIVE is resolved against {@code current.getParent()}
     * and then {@code normalize()}d. Both steps are string operations. {@code getParent()} returns
     * the parent COMPONENT of the path as written, which is a name for the directory and not the
     * directory itself; {@code normalize()} then collapses {@code ..} before any filesystem lookup
     * happens. Where the containing directory is itself reached through a symbolic link, the
     * operating system would resolve the same destination against the directory the link POINTS
     * AT, and the two answers can name different files. The walk can therefore end on a path the
     * kernel would not have arrived at, and the rules are then written there.
     * <p>
     * <b>When it shows.</b> Only when all three hold at once: the chain is dangling (so
     * {@code toRealPath()} could not answer), a hop's destination is relative, and the directory
     * containing that hop is reached through a symbolic link to somewhere else - or the
     * destination climbs out of it with {@code ..}. The everyday cases are unaffected: an absolute
     * destination never consults the parent, a relative destination inside a real directory
     * resolves identically either way, and a chain that fully exists never gets here.
     * <p>
     * <b>Why it is declared rather than patched.</b> An honest answer requires resolving EVERY
     * containing directory through the filesystem - the walk would have to canonicalise the parent
     * at each hop before joining the destination, and fall back to the lexical form only for the
     * parts of the path that do not exist yet, which is a different algorithm from this loop
     * rather than a stricter version of it. Three rounds of review each removed one lexical
     * assumption from this walk (one link, then the whole chain, then this parent), and each fix
     * exposed the next one, so the family is closed here: the remaining case is named, bounded and
     * left to the caller, who can avoid it entirely by passing the path of the file itself.
     *
     * @param start the path to start from, absolute
     * @param links answers each hop's recorded destination, or {@code null} when the path is not
     *            a link
     * @return the first path in the chain that is not a link; for a relative destination this is
     *             the LEXICALLY resolved path, which can differ from the kernel's answer - see the
     *             declared limitation above
     * @throws IOException when a link cannot be read, or the chain rings or runs past
     *             {@link #MAX_SYMLINK_HOPS}
     */
    static Path walkLinkChain(Path start, LinkReader links) throws IOException
    {
        Set<Path> seen = new LinkedHashSet<>();
        seen.add(start.normalize());
        Path current = start;
        for (int hop = 0; hop < MAX_SYMLINK_HOPS; hop++)
        {
            Path destination = links.destinationOf(current);
            if (destination == null)
            {
                return current;
            }
            // LEXICAL on purpose, and its cost is stated in this method's javadoc: getParent() is
            // the parent component of the path as written, and normalize() collapses '..' before
            // the filesystem ever resolves a directory, so a relative destination under a
            // symlinked parent can name a file the kernel would not have chosen.
            Path base = current.getParent();
            Path next = destination.isAbsolute() || base == null ? destination.toAbsolutePath()
                : base.resolve(destination).toAbsolutePath().normalize();
            if (!seen.add(next.normalize()))
            {
                throw new IOException("Cannot write merge rules to '" + start //$NON-NLS-1$
                    + "': the symbolic links starting there form a ring (" //$NON-NLS-1$
                    + String.join(" -> ", seen.stream().map(Path::toString).toList()) //$NON-NLS-1$ //$NON-NLS-2$
                    + " -> " + next + "), so there is no file at the end of it to write. Repoint " //$NON-NLS-1$ //$NON-NLS-2$
                    + "one of those links at a real file, or name that file directly."); //$NON-NLS-1$
            }
            current = next;
        }
        throw new IOException("Cannot write merge rules to '" + start //$NON-NLS-1$
            + "': it starts a chain of more than " + MAX_SYMLINK_HOPS //$NON-NLS-1$
            + " symbolic links, which is more than the operating system itself resolves. Name the " //$NON-NLS-1$
            + "file you mean directly."); //$NON-NLS-1$
    }

    /**
     * Whether a path names the zipped form, for THIS codec's own reading.
     * <p>
     * Case-INSENSITIVE, and deliberately not the same rule as
     * {@link #hasReadableExtension(Path)}. This one decides how to open a file somebody already
     * has; that one decides whether the PLATFORM will accept the name, and the platform compares
     * the extension with {@code String.equals}. Reading {@code RULES.ZIP} costs nothing and helps
     * a caller who renamed a file; writing one would produce an archive EDT never opens.
     *
     * @param file the path
     * @return {@code true} when the file name ends with {@code .zip}, case-insensitively
     */
    public static boolean isZip(Path file)
    {
        String name = lowerCaseFileName(file);
        return name != null && name.endsWith(ZIP_EXTENSION);
    }

    /**
     * Whether a path's NAME carries an extension SOME supported EDT's merge-settings reader
     * accepts - the wider of the two VERSION rules, and the exact one on spelling.
     * <p>
     * The rule is the platform's, not ours, and it is a rule about the NAME. It is
     * VERSION-DEPENDENT: {@code deserializeMergeSettings} accepts {@code .xml} or {@code .zip} on
     * EDT 2026.1 and {@code .zip} ALONE on 2026.2 (this class's javadoc quotes both assertions).
     * What is answered here is the UNION of the versions, so a pre-flight check built on it
     * refuses only what neither version could ever read; a {@code .xml} it accepts still fails
     * inside a 2026.2 launch, loudly, with the platform's own assertion text.
     * <p>
     * <b>It is CASE-SENSITIVE, because the platform's own test is.</b> 2026.2 asserts
     * {@code "zip".equals(FileUtil.getExtension(path))} and 2026.1 branches on the extension the
     * same way - {@code String.equals}, not {@code equalsIgnoreCase} - so {@code rules.ZIP} is a
     * name neither reader accepts. Answering {@code true} for it here let a write produce a
     * perfectly valid archive the platform then refused, which is a file reported as written and
     * usable while being neither. This is deliberately NARROWER than {@link #isZip(Path)}: that
     * one decides how to open a file we already have, this one decides what the PLATFORM will
     * take, and mixing our reading convenience into the platform's contract is what produced the
     * defect.
     * <p>
     * Answered here, next to the two extensions and the reader that honours them, instead of
     * being spelled out again by every tool that hands the platform a path - a second copy of a
     * rule somebody else owns is a copy that goes out of date silently.
     * <p>
     * Says nothing about whether the file exists, is readable, or holds a merge-settings document:
     * those are separate questions with separate answers, and a caller that means "usable" has to
     * ask all of them.
     *
     * @param file the path
     * @return {@code true} when the file name ends with {@code .xml} or {@code .zip}, spelled in
     *         lower case exactly as the platform's reader compares it
     */
    public static boolean hasReadableExtension(Path file)
    {
        String name = rawFileName(file);
        return name != null && (name.endsWith(XML_EXTENSION) || name.endsWith(ZIP_EXTENSION));
    }

    /**
     * @param file the path
     * @return the lower-cased file name, or {@code null} when the path names none
     */
    private static String lowerCaseFileName(Path file)
    {
        String name = rawFileName(file);
        return name == null ? null : name.toLowerCase(Locale.ROOT);
    }

    /**
     * @param file the path
     * @return the file name exactly as spelled, or {@code null} when the path names none
     */
    private static String rawFileName(Path file)
    {
        if (file == null || file.getFileName() == null)
        {
            return null;
        }
        return file.getFileName().toString();
    }

    /**
     * {@code com._1c.g5.v8.dt.common.StringUtils.removeExtension}, reproduced from its bytecode.
     * <p>
     * Reproduced rather than called: that class is EDT's, this codec is the plugin's own reader
     * and is unit-tested without a workbench. The three steps are the platform's exactly - the
     * separator taken as {@code max(lastIndexOf('/'), lastIndexOf('\\'))}, the base as everything
     * after it, and the extension as everything from the base's LAST {@code .}.
     *
     * @param name a zip entry name
     * @return the name a comparison id is matched against
     */
    public static String removeExtension(String name)
    {
        String base = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        int dot = base.lastIndexOf('.');
        return dot < 0 ? base : base.substring(0, dot);
    }

    /**
     * Answers what a path's symbolic link points at.
     */
    @FunctionalInterface
    interface LinkReader
    {
        /**
         * @param path the path to look at
         * @return the destination recorded in the link, exactly as recorded (so possibly
         *         relative), or {@code null} when the path is not a symbolic link
         * @throws IOException when the link cannot be read
         */
        Path destinationOf(Path path) throws IOException;
    }
}
