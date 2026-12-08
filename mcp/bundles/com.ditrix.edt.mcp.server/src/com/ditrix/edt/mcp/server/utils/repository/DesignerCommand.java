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

    private final RepositoryOperation operation;
    private final List<String> arguments = new ArrayList<>();
    private final List<String> options = new ArrayList<>();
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
     * Adds a positional argument right after the command switch, e.g. the output file of the history report.
     *
     * @param value the value
     * @return this command
     */
    public DesignerCommand argument(String value)
    {
        arguments.add(checkedValue(value));
        return this;
    }

    /**
     * @param name an option such as {@code -force}
     * @return this command
     */
    public DesignerCommand option(String name)
    {
        options.add(checkedName(name));
        return this;
    }

    /**
     * @param name an option such as {@code -comment}
     * @param value its value
     * @return this command
     */
    public DesignerCommand option(String name, String value)
    {
        options.add(checkedName(name));
        String checked = checkedValue(value);
        if (checked.startsWith("/")) //$NON-NLS-1$
        {
            // Unquoted, Designer would read it as a switch: a comment "/L" would override /L en.
            throw new IllegalArgumentException("The value of " + name + " starts with '/', which Designer would " //$NON-NLS-1$ //$NON-NLS-2$
                + "read as a switch; pass it without the leading slash."); //$NON-NLS-1$
        }
        options.add(checked);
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
    List<String> parameters(DesignerInfobase infobase, RepositoryCredentials credentials, Path objectList, Path out)
    {
        requireScope();
        List<String> tokens = new ArrayList<>(infobase.parameters());
        tokens.add("/ConfigurationRepositoryF"); //$NON-NLS-1$
        tokens.add(credentials.address());
        tokens.add("/ConfigurationRepositoryN"); //$NON-NLS-1$
        tokens.add(credentials.user());
        if (!credentials.password().isEmpty())
        {
            tokens.add("/ConfigurationRepositoryP"); //$NON-NLS-1$
            tokens.add(credentials.password());
        }
        tokens.add("/L"); //$NON-NLS-1$
        tokens.add("en"); //$NON-NLS-1$
        tokens.addAll(STARTUP_SWITCHES);
        tokens.add("/Out"); //$NON-NLS-1$
        tokens.add(out.toString());
        tokens.add(operation.designerSwitch());
        tokens.addAll(arguments);
        if (objects != null)
        {
            tokens.add("-Objects"); //$NON-NLS-1$
            tokens.add(objectList.toString());
        }
        tokens.addAll(options);
        return tokens;
    }

    /**
     * Renders the parameters as the {@code /@} file: one line, UTF-8 with a BOM, every value that is empty or holds a
     * space or a quote wrapped in quotes with inner quotes doubled.
     */
    static byte[] parameterFile(List<String> tokens)
    {
        StringBuilder line = new StringBuilder();
        for (String token : tokens)
        {
            if (line.length() > 0)
            {
                line.append(' ');
            }
            line.append(quote(token));
        }
        byte[] body = line.toString().getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte)0xEF;
        bytes[1] = (byte)0xBB;
        bytes[2] = (byte)0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);
        return bytes;
    }

    static String quote(String token)
    {
        if (!token.isEmpty() && token.chars().noneMatch(c -> Character.isWhitespace(c) || c == '"'))
        {
            return token;
        }
        return '"' + token.replace("\"", "\"\"") + '"'; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String checkedName(String name)
    {
        if (name == null || !OPTION_NAME.matcher(name).matches()
            || RESERVED_OPTIONS.contains(name.toLowerCase(Locale.ROOT)))
        {
            throw new IllegalArgumentException("'" + name + "' is not an option this command may set: " //$NON-NLS-1$ //$NON-NLS-2$
                + "use a dash and letters (e.g. -force); -Objects is set through the object list."); //$NON-NLS-1$
        }
        return name;
    }

    private static String checkedValue(String value)
    {
        if (value == null)
        {
            throw new IllegalArgumentException("An option value is not set."); //$NON-NLS-1$
        }
        if (value.chars().anyMatch(c -> c < 0x20 || c == 0x7F))
        {
            throw new IllegalArgumentException("An option value holds a line break or another control " //$NON-NLS-1$
                + "character; the parameter file is one line, so remove it."); //$NON-NLS-1$
        }
        return value;
    }

    @Override
    public String toString()
    {
        return "DesignerCommand[" + operation.designerSwitch() //$NON-NLS-1$
            + (objects == null ? (wholeConfiguration ? ", whole configuration" : "") //$NON-NLS-1$ //$NON-NLS-2$
                : ", objects=" + objects.size()) //$NON-NLS-1$
            + "]"; //$NON-NLS-1$
    }
}
