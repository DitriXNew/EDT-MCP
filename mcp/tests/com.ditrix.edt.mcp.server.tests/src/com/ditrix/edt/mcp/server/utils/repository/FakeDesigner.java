/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.ditrix.edt.mcp.server.utils.ExternalProcess;

/**
 * A fake Designer behind {@link DesignerProcessLauncher}: it records the command line, reads the {@code /@} file while
 * the "process" runs (content, permissions, the {@code -Objects} file) and writes a prepared {@code /Out} log.
 */
final class FakeDesigner implements DesignerProcessLauncher
{
    /** What the fake does instead of exiting normally. */
    interface Behaviour
    {
        ExternalProcess.Result run(Path out) throws Exception;
    }

    final AtomicInteger launches = new AtomicInteger();
    volatile List<String> argv;
    volatile byte[] parameterBytes;
    volatile List<String> parameters;
    volatile String parameterPermissions;
    volatile byte[] objectListBytes;
    volatile Path parameterFile;
    volatile Path objectListFile;
    volatile Path outFile;

    private final Behaviour behaviour;

    FakeDesigner(Behaviour behaviour)
    {
        this.behaviour = behaviour;
    }

    /** A Designer that writes this log (or none for {@code null}) and exits with this code. */
    static FakeDesigner exiting(int exitCode, String log)
    {
        return new FakeDesigner(out -> {
            if (log != null)
            {
                byte[] body = log.getBytes(StandardCharsets.UTF_8);
                byte[] bytes = new byte[body.length + 3];
                bytes[0] = (byte)0xEF;
                bytes[1] = (byte)0xBB;
                bytes[2] = (byte)0xBF;
                System.arraycopy(body, 0, bytes, 3, body.length);
                Files.write(out, bytes);
            }
            return new ExternalProcess.Result(exitCode, new byte[0], new byte[0], false);
        });
    }

    @Override
    public ExternalProcess.Result run(List<String> commandLine, long timeoutMs) throws Exception
    {
        launches.incrementAndGet();
        argv = List.copyOf(commandLine);
        parameterFile = Path.of(commandLine.get(3));
        parameterBytes = Files.readAllBytes(parameterFile);
        if (Files.getFileAttributeView(parameterFile, java.nio.file.attribute.PosixFileAttributeView.class) != null)
        {
            parameterPermissions = PosixFilePermissions.toString(
                Files.getPosixFilePermissions(parameterFile, LinkOption.NOFOLLOW_LINKS));
        }
        parameters = tokens(new String(parameterBytes, 3, parameterBytes.length - 3, StandardCharsets.UTF_8));
        int objects = parameters.indexOf("-Objects"); //$NON-NLS-1$
        if (objects >= 0)
        {
            objectListFile = Path.of(parameters.get(objects + 1));
            objectListBytes = Files.readAllBytes(objectListFile);
        }
        outFile = Path.of(parameters.get(parameters.indexOf("/Out") + 1)); //$NON-NLS-1$
        return behaviour.run(outFile);
    }

    /** Splits a parameter line the way the runner quotes it: quoted values, doubled inner quotes. */
    static List<String> tokens(String line)
    {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        while (i < line.length())
        {
            if (line.charAt(i) == ' ')
            {
                i++;
                continue;
            }
            StringBuilder token = new StringBuilder();
            if (line.charAt(i) == '"')
            {
                i++;
                while (i < line.length())
                {
                    char c = line.charAt(i);
                    if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"')
                    {
                        token.append('"');
                        i += 2;
                    }
                    else if (c == '"')
                    {
                        i++;
                        break;
                    }
                    else
                    {
                        token.append(c);
                        i++;
                    }
                }
            }
            else
            {
                while (i < line.length() && line.charAt(i) != ' ')
                {
                    token.append(line.charAt(i++));
                }
            }
            tokens.add(token.toString());
        }
        return tokens;
    }
}
