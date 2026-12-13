/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.git;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

import com.ditrix.edt.mcp.server.utils.git.GitCommonDirectory.Fault;
import com.ditrix.edt.mcp.server.utils.git.GitCommonDirectory.FaultException;

/** Resolves the path named by a linked worktree’s commondir file. */
final class GitCommonPath
{
    private GitCommonPath()
    {
    }

    static File resolvePointer(File gitDir, String value) throws FaultException
    {
        File named = checkedName(value);
        File resolved = canonical(named.isAbsolute() ? named : new File(gitDir, value));
        // Not File.isDirectory(), which answers false for "it is not one" AND for "I could not
        // find out" alike - so a directory that exists and cannot be statted would be reported as
        // one that is missing, and an operator sent to look for it. Both still refuse; what changes
        // is which fault they are told about. (Found while making this list the single source - it
        // had been hiding inside NOT_A_DIRECTORY.)
        if (!resolvesToDirectory(resolved, value))
        {
            throw new FaultException(Fault.NOT_A_DIRECTORY);
        }
        return resolved;
    }

    private static File checkedName(String value) throws FaultException
    {
        // BEFORE the ambiguity test, because a pointer can be both and the NUL is the more
        // specific fact about it. Filing it under a Windows-rooting ambiguity would name a fault
        // whose repair is "fix the prefix" for a file whose actual problem is a NUL anywhere in it.
        if (value.indexOf('\0') >= 0)
        {
            throw new FaultException(Fault.PATH_HOLDS_NUL);
        }
        File named = new File(value);
        // Spelled-ness BEFORE rooting, so that WHICH fault fires does not turn on an irrelevant
        // prefix. '\shared<TAB>' is unusable for exactly the reason '../..<TAB>' is, and reporting
        // it as a rooting ambiguity would name the wrong fault and offer the wrong repair - the tab
        // is what has to be removed, not the prefix.
        try
        {
            named.toPath();
        }
        catch (InvalidPathException e)
        {
            throw new FaultException(Fault.UNSPELLABLE_PATH, e);
        }
        if (!named.isAbsolute() && isRooted(value))
        {
            // A spelling this JVM and git do not agree on, so it is refused rather than guessed at.
            // git's is_absolute_path() calls a leading '/' or '\' ABSOLUTE on Windows (rooted on the
            // current drive); File.isAbsolute() calls it relative, because it names no drive. Take
            // the second reading and the pointer resolves UNDERNEATH the git directory - a real,
            // different directory - while git reads the drive-rooted one. If ours happens to exist
            // and be clean, the check approves a repository it never opened: the same fail-open as
            // the lenient decoder, reached by a different route.
            //
            // On a POSIX filesystem this branch is unreachable: there a leading '/' IS absolute to
            // both, File.isAbsolute() is already true, and the ordinary absolute path below handles
            // it. So nothing git itself produces is affected - 'git worktree add' writes '../..'.
            throw new FaultException(Fault.AMBIGUOUS_WINDOWS_ROOT);
        }
        return named;
    }

    /**
     * Whether the resolved pointer names a directory, telling "it is not one" apart from "it could
     * not be looked at" - two faults, and {@link File#isDirectory} answers {@code false} to both.
     * <p>
     * Both still refuse, so this changes no outcome; what it changes is which fault the operator is
     * told about. Reporting a directory that exists but cannot be statted as "what it names is not
     * a directory" would send someone to look for a missing directory that is in fact right there.
     * <p>
     * The {@link File#toPath} conversion is inside the guard on purpose: a value the platform cannot
     * even spell as a path ({@code ../..} with a trailing tab, on Windows) makes it throw
     * {@link InvalidPathException} - unchecked, and it escaped {@link GitCommonDirectory#of} entirely until the
     * {@link Fault} ratchet caught it. Something the operating system will not name is not a
     * directory, so that is the fault it gets.
     *
     * @param resolved where the pointer resolved to
     * @param pointer the pointer's own text, which decides WHICH unspellable-path fault applies
     * @return {@code true} when it is a directory
     * @throws FaultException when it is unreadable, or cannot be named at all
     */
    private static boolean resolvesToDirectory(File resolved, String pointer)
        throws FaultException
    {
        Path path;
        try
        {
            path = resolved.toPath();
        }
        catch (InvalidPathException e)
        {
            // Two different faults arrive here and they are NOT the same trade: git carries on past
            // a NUL (measured) and dies on a trailing tab (measured). One boolean cannot describe
            // both, so the byte itself decides.
            throw new FaultException(unspellableFault(pointer), e);
        }
        try
        {
            return Files.readAttributes(path, BasicFileAttributes.class).isDirectory();
        }
        catch (NoSuchFileException e) // NOSONAR nothing there at all: not a directory, plainly
        {
            throw new FaultException(Fault.NOT_A_DIRECTORY, e);
        }
        catch (IOException e)
        {
            // NOT Fault.UNREADABLE: that one is about the POINTER, and telling an operator their
            // commondir could not be read when the file read perfectly well would send them to the
            // wrong file. (A POSIX ENOTDIR from an intermediate component lands here too, which is
            // why this fault's words say "could not be looked at" rather than naming a cause.)
            throw new FaultException(Fault.TARGET_UNREADABLE, e);
        }
    }

    /**
     * Which fault a path the platform will not accept deserves - the one whose cause is a NUL
     * byte, or the rest.
     *
     * @param value the pointer's content
     * @return {@link Fault#PATH_HOLDS_NUL} when it holds a NUL, {@link Fault#UNSPELLABLE_PATH}
     *         otherwise
     */
    private static Fault unspellableFault(String value)
    {
        return value.indexOf('\0') >= 0 ? Fault.PATH_HOLDS_NUL : Fault.UNSPELLABLE_PATH;
    }

    /**
     * The physical path of a resolved directory - what git uses, and what a relative
     * {@code [include]} in the configuration under it must therefore resolve against.
     * <p>
     * <b>Stated limit.</b> The divergence this exists to prevent is only observable through a
     * symbolic link, and native symbolic links could not be created on the machine this was written
     * on - the shell's {@code ln -s} silently deep-copies there instead, which would have produced a
     * fixture that "confirmed" whatever was asked of it. So the DIVERGENCE is argued from git's
     * source ({@code get_common_dir_noenv} ends in {@code strbuf_add_real_path}) and from JGit's
     * include resolution (relative paths are taken from the config file's lexical parent), not
     * measured end to end. What IS pinned by test is the property that follows: the directory
     * handed back is the physical one, so both sides start from the same base.
     *
     * {@link Path#toRealPath} rather than {@link File#getCanonicalFile}: only the first is the
     * documented real-path operation. The second collapses {@code .} and {@code ..} and normalises
     * case, and is not specified to resolve a symbolic link - so on the very platform this exists
     * for it could have left the symlink spelling in place and the fix would have been a comment.
     *
     * @param resolved where the pointer resolved to
     * @return its physical form
     * @throws FaultException when the target cannot be resolved
     */
    static File canonical(File resolved) throws FaultException
    {
        try
        {
            return resolved.toPath().toRealPath().toFile();
        }
        catch (NoSuchFileException e) // NOSONAR nothing there: not a directory, plainly
        {
            throw new FaultException(Fault.NOT_A_DIRECTORY, e);
        }
        catch (IOException | InvalidPathException e)
        {
            // The POINTER read fine; what it names could not be resolved. UNREADABLE would send the
            // operator to repair a file that is not at fault.
            throw new FaultException(Fault.TARGET_UNREADABLE, e);
        }
    }

    /**
     * Whether {@code value} is a Windows spelling whose ROOT git and {@link File#isAbsolute}
     * disagree about - the spellings that would otherwise resolve underneath the git directory.
     * <p>
     * <b>Windows only, and that is the correction that matters.</b> The first version of this test
     * was platform-INDEPENDENT, and it was a false refusal waiting on the CI: on POSIX a leading
     * backslash is not a separator at all, it is an ORDINARY FILENAME CHARACTER, so
     * {@code \shared} is a perfectly good relative path that git resolves and uses. Refusing it
     * would have taken every {@code remote}, {@code push}, {@code fetch} and {@code pull} off a
     * repository native git is happy with - the same shape as the {@code URL:} prefix that blocked
     * a healthy legacy file before it was measured rather than assumed.
     * <p>
     * A leading {@code /} needs no handling on POSIX either: there it is absolute to BOTH readings,
     * so {@link File#isAbsolute} already said yes and this is never consulted.
     * <p>
     * The drive-RELATIVE form {@code C:foo} is here for the same reason and was arriving by
     * accident before: {@code File.isAbsolute()} calls it relative, so the pointer was joined onto
     * the git directory, and the colon in the middle of the result made {@code toPath()} throw -
     * a refusal, but one that reported the platform could not spell a path git uses perfectly well.
     * Named rather than stumbled into.
     *
     * @param value the pointer's content
     * @return {@code true} when the two readings of it would disagree
     */
    private static boolean isRooted(String value)
    {
        if (File.separatorChar != '\\' || value.isEmpty())
        {
            return false;
        }
        if (value.charAt(0) == '/' || value.charAt(0) == '\\')
        {
            return true;
        }
        // 'C:foo' and the bare 'C:' - an ASCII drive letter, a colon, and NOT a separator after
        // it. ASCII deliberately: Windows drive letters are A-Z, and Character.isLetter would accept
        // a Cyrillic one and label a plainly invalid path as an ambiguity this tool owns. The bare
        // 'C:' is included because it IS the drive's current directory to git - excluding it left it
        // falling through to whatever the platform threw, which is how 'C:foo' used to be handled.
        if (value.length() < 2 || value.charAt(1) != ':')
        {
            return false;
        }
        char drive = value.charAt(0);
        boolean asciiLetter = (drive >= 'a' && drive <= 'z') || (drive >= 'A' && drive <= 'Z');
        return asciiLetter
            && (value.length() == 2 || (value.charAt(2) != '/' && value.charAt(2) != '\\'));
    }
}
