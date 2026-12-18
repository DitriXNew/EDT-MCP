/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One Designer batch command on a configuration repository. The caller names the operation, its objects and its
 * options; {@link DesignerBatchRunner} adds everything else - the infobase, the repository credentials, {@code /L en},
 * the startup switches and {@code /Out} - and the caller cannot add or remove those.
 * <p>
 * The object scope is checked here, before anything is written or launched: an object command without a non-empty
 * list is refused, since Designer would act on the whole configuration.
 */
public final class DesignerCommand
{
    /** The startup switches every batch launch carries, as EDT's own executor adds them. */
    static final List<String> STARTUP_SWITCHES = List.of("/DisableStartupDialogs", "/DisableStartupMessages", //$NON-NLS-1$ //$NON-NLS-2$
        "/AppAutoCheckVersion-"); //$NON-NLS-1$

    /** An option name: a dash and letters, e.g. {@code -force}, {@code -keepLocked}, {@code -Extension}. */
    private static final Pattern OPTION_NAME = Pattern.compile("-[A-Za-z][A-Za-z0-9]*"); //$NON-NLS-1$

    /** Options the runner owns. */
    private static final Set<String> RESERVED_OPTIONS = Set.of("-objects"); //$NON-NLS-1$

    /** A switch as the code writes it: {@code /L}, {@code -force}, {@code /AppAutoCheckVersion-}. */
    private static final Pattern KEY = Pattern.compile("[/-][A-Za-z][A-Za-z0-9]*-?"); //$NON-NLS-1$

    /**
     * One token of the parameter file: a switch ({@code /F}, {@code -force}), written bare, or a value, always written
     * in quotes.
     *
     * @param text the token
     * @param isValue whether it is a value
     */
    record Parameter(String text, boolean isValue)
    {
        static Parameter key(String text)
        {
            return new Parameter(text, false);
        }

        static Parameter value(String text)
        {
            return new Parameter(text, true);
        }
    }

    private final RepositoryOperation operation;
    private final List<String> arguments = new ArrayList<>();
    private final List<Parameter> options = new ArrayList<>();
    private List<String> objects;
    private boolean wholeConfiguration;
    private boolean includeChildObjects = true;

    private DesignerCommand(RepositoryOperation operation)
    {
        this.operation = operation;
    }

    /**
     * @param operation the repository command
     * @return a command without objects or options
     */
    public static DesignerCommand of(RepositoryOperation operation)
    {
        if (operation == null)
        {
            throw new IllegalArgumentException("The repository operation is not set."); //$NON-NLS-1$
        }
        return new DesignerCommand(operation);
    }

    /**
     * Sets the {@code -Objects} list.
     *
     * @param fqns {@code Type.Name} addresses in either language, or {@code Configuration}
     * @return this command
     * @throws IllegalArgumentException for an empty list, a bad address, or an operation without an object list
     */
    public DesignerCommand objects(Collection<String> fqns)
    {
        if (operation.scope() == RepositoryOperation.Scope.NONE)
        {
            throw new IllegalArgumentException(operation.designerSwitch() + " takes no object list."); //$NON-NLS-1$
        }
        objects = ObjectListFile.canonical(fqns);
        wholeConfiguration = false;
        return this;
    }

    /**
     * @param include whether each top-level object brings its subordinate objects; the root never does
     * @return this command
     */
    public DesignerCommand includeChildObjects(boolean include)
    {
        includeChildObjects = include;
        return this;
    }

    /**
     * Asks for the whole configuration explicitly; only {@link RepositoryOperation#UPDATE} accepts it.
     *
     * @return this command
     */
    public DesignerCommand wholeConfiguration()
    {
        if (operation.scope() != RepositoryOperation.Scope.OBJECTS_OR_WHOLE)
        {
            throw new IllegalArgumentException(operation.designerSwitch()
                + " takes an explicit object list only, never the whole configuration."); //$NON-NLS-1$
        }
        wholeConfiguration = true;
        objects = null;
        return this;
    }

    /**
     * Adds a free-text positional argument right after the command switch. Like an option value, it must not start
     * with {@code /} or {@code -}, which Designer could read as a switch. For a file path use
     * {@link #pathArgument(String)}.
     *
     * @param value the value
     * @return this command
     */
    public DesignerCommand argument(String value)
    {
        arguments.add(checkedText(value, "A command argument")); //$NON-NLS-1$
        return this;
    }

    /**
     * Adds a file path as a positional argument, e.g. the output file of the history report. A path may start with
     * {@code /} (POSIX) and is always written quoted, so the leading-character rule of free text does not apply.
     * <p>
     * NOTE: that a quoted value that starts with {@code /} is read as a value on a real {@code 1cv8} is not yet
     * verified; check it live.
     *
     * @param path the path
     * @return this command
     */
    public DesignerCommand pathArgument(String path)
    {
        arguments.add(checkedValue(path, "A command path argument")); //$NON-NLS-1$
        return this;
    }

    /**
     * @param name an option such as {@code -force}
     * @return this command
     */
    public DesignerCommand option(String name)
    {
        options.add(Parameter.key(checkedName(name)));
        return this;
    }

    /**
     * @param name an option such as {@code -comment}
     * @param value its value
     * @return this command
     */
    public DesignerCommand option(String name, String value)
    {
        checkedName(name);
        String checked = checkedText(value, "The value of " + name); //$NON-NLS-1$
        options.add(Parameter.key(name));
        options.add(Parameter.value(checked));
        return this;
    }

    RepositoryOperation operation()
    {
        return operation;
    }

    /**
     * Checks the scope before launch.
     *
     * @throws IllegalArgumentException when an object command has no list and no explicit whole configuration
     */
    void requireScope()
    {
        if (operation.scope() != RepositoryOperation.Scope.NONE && objects == null && !wholeConfiguration)
        {
            throw new IllegalArgumentException("The object list for " + operation.designerSwitch() //$NON-NLS-1$
                + " is not set. Without -Objects Designer acts on the whole configuration, so Designer was not " //$NON-NLS-1$
                + "launched; name at least one object."); //$NON-NLS-1$
        }
    }

    /** @return whether an {@code -Objects} file goes with the command */
    boolean hasObjectList()
    {
        return objects != null;
    }

    /** @return the {@code -Objects} file content */
    byte[] objectListContent()
    {
        return ObjectListFile.content(objects, includeChildObjects);
    }

    /**
     * The whole parameter list: infobase and login, repository credentials, {@code /L en}, startup switches,
     * {@code /Out}, the command, its arguments, {@code -Objects} and the options.
     */
    List<Parameter> parameters(DesignerInfobase infobase, RepositoryCredentials credentials, Path objectList, Path out)
    {
        requireScope();
        List<Parameter> tokens = new ArrayList<>(infobase.parameters());
        tokens.add(Parameter.key("/ConfigurationRepositoryF")); //$NON-NLS-1$
        tokens.add(Parameter.value(credentials.address()));
        tokens.add(Parameter.key("/ConfigurationRepositoryN")); //$NON-NLS-1$
        tokens.add(Parameter.value(credentials.user()));
        if (!credentials.password().isEmpty())
        {
            tokens.add(Parameter.key("/ConfigurationRepositoryP")); //$NON-NLS-1$
            tokens.add(Parameter.value(credentials.password()));
        }
        tokens.add(Parameter.key("/L")); //$NON-NLS-1$
        tokens.add(Parameter.value("en")); //$NON-NLS-1$
        STARTUP_SWITCHES.forEach(startupSwitch -> tokens.add(Parameter.key(startupSwitch)));
        tokens.add(Parameter.key("/Out")); //$NON-NLS-1$
        tokens.add(Parameter.value(out.toString()));
        tokens.add(Parameter.key(operation.designerSwitch()));
        arguments.forEach(argument -> tokens.add(Parameter.value(argument)));
        if (objects != null)
        {
            tokens.add(Parameter.key("-Objects")); //$NON-NLS-1$
            tokens.add(Parameter.value(objectList.toString()));
        }
        tokens.addAll(options);
        return tokens;
    }

    /**
     * Renders the parameters as the {@code /@} file: one line, UTF-8 with a BOM, switches bare and every value in
     * double quotes. Each value is checked again here, whatever built it: a line break or another control character
     * would start a new parameter line, and a double quote would end the value early - doubling it is how 1C escapes a
     * quote, but that is not yet verified on a real {@code 1cv8}, so a quote is refused rather than escaped. The
     * error names the switch, never the value.
     *
     * @throws IllegalArgumentException for a value that holds a control character or a double quote
     */
    static byte[] parameterFile(List<Parameter> tokens)
    {
        StringBuilder line = new StringBuilder();
        String previousKey = null;
        for (Parameter token : tokens)
        {
            if (line.length() > 0)
            {
                line.append(' ');
            }
            if (token.isValue())
            {
                String what = previousKey == null ? "A Designer parameter value" //$NON-NLS-1$
                    : "The value of " + previousKey; //$NON-NLS-1$
                line.append('"').append(checkedValue(token.text(), what)).append('"');
            }
            else
            {
                if (token.text() == null || !KEY.matcher(token.text()).matches())
                {
                    throw new IllegalStateException("A Designer switch is malformed."); //$NON-NLS-1$
                }
                previousKey = token.text();
                line.append(token.text());
            }
        }
        byte[] body = line.toString().getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte)0xEF;
        bytes[1] = (byte)0xBB;
        bytes[2] = (byte)0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);
        return bytes;
    }

    /**
     * The check every value of the parameter file passes, both where it enters (the credentials, the infobase, the
     * options) and in {@link #parameterFile(List)}.
     *
     * @param value the value
     * @param what what the value is, for the message, e.g. {@code The configuration repository password}; the message
     *     never holds the value itself
     * @return the value
     * @throws IllegalArgumentException when the value is not set, or holds a line break, another control character or
     *     a double quote
     */
    static String checkedValue(String value, String what)
    {
        if (value == null)
        {
            throw new IllegalArgumentException(what + " is not set."); //$NON-NLS-1$
        }
        int i = 0;
        while (i < value.length())
        {
            char c = value.charAt(i);
            if (Character.getType(c) == Character.CONTROL || c == '\u2028' || c == '\u2029')
            {
                throw new IllegalArgumentException(what + " holds a line break or another control character; the " //$NON-NLS-1$
                    + "Designer parameter file is one line, so remove it."); //$NON-NLS-1$
            }
            boolean high = Character.isHighSurrogate(c);
            boolean pair = high && i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1));
            if ((high && !pair) || Character.isLowSurrogate(c))
            {
                throw new IllegalArgumentException(what + " holds an unpaired surrogate character, which cannot be " //$NON-NLS-1$
                    + "written as UTF-8; remove it."); //$NON-NLS-1$
            }
            if (c == '"')
            {
                throw new IllegalArgumentException(what + " holds a double quote, which the Designer parameter file " //$NON-NLS-1$
                    + "cannot carry yet; remove it."); //$NON-NLS-1$
            }
            i += pair ? 2 : 1;
        }
        return value;
    }

    /**
     * The check of a free-text value (a comment, a name, a login): {@link #checkedValue} and no leading {@code /} or
     * {@code -}. Designer could read such a value as a switch - a comment {@code /L} would override {@code /L en} -
     * and the quotes are not proven to prevent that on a real 1cv8, so it is refused. Paths ({@code /F}, {@code /Out},
     * the {@code -Objects} file, the batch directory) are exempt: on POSIX they start with {@code /} and are always
     * quoted; they do not go through this check.
     */
    static String checkedText(String value, String what)
    {
        checkedValue(value, what);
        if (value.startsWith("/") || value.startsWith("-")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            throw new IllegalArgumentException(what + " starts with '/' or '-', which Designer could read as a " //$NON-NLS-1$
                + "switch; pass it without the leading character."); //$NON-NLS-1$
        }
        return value;
    }

    private static String checkedName(String name)
    {
        if (name == null || !OPTION_NAME.matcher(name).matches()
            || RESERVED_OPTIONS.contains(name.toLowerCase(Locale.ROOT)))
        {
            throw new IllegalArgumentException("The option name is not one this command may set: " //$NON-NLS-1$
                + "use a dash and letters (e.g. -force); -Objects is set through the object list."); //$NON-NLS-1$
        }
        return name;
    }

    @Override
    public String toString()
    {
        String whole = wholeConfiguration ? ", whole configuration" : ""; //$NON-NLS-1$ //$NON-NLS-2$
        return "DesignerCommand[" + operation.designerSwitch() //$NON-NLS-1$
            + (objects == null ? whole : ", objects=" + objects.size()) //$NON-NLS-1$
            + "]"; //$NON-NLS-1$
    }
}
