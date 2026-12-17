/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.utils.ConfigurationFileExportSupport;
import com.ditrix.edt.mcp.server.utils.ExternalProcess;
import com.ditrix.edt.mcp.server.utils.SecretScrubber;

/**
 * Launches one Designer batch command on a configuration repository.
 * <p>
 * The command line is only {@code <1cv8> DESIGNER /@ <file>}: the infobase, its login, the repository address, user
 * and password, {@code /L en}, the startup switches, {@code /Out} and the command itself are in the parameter file.
 * That file, the {@code -Objects} file and the {@code /Out} log are owner-only files in {@link DesignerBatchFiles}'
 * directory and are deleted when the process has exited - after success, failure, time-out, interrupt or an exception
 * alike. An object command without a non-empty list is refused before anything is written or launched. One launch
 * per repository infobase runs at a time ({@link RepositoryOperationLock}). The outcome is read from English messages
 * only ({@link DesignerOutputParser}), and every text that leaves this class - the outcome and the messages of
 * {@link DesignerRunException} - is scrubbed of credentials ({@link SecretScrubber}).
 */
public final class DesignerBatchRunner
{
    private final Path directory;
    private final DesignerProcessLauncher launcher;
    private final RepositoryOperationLock locks;

    /**
     * One launch.
     *
     * @param designer the {@code 1cv8} executable (see {@link #designerExecutable(IProject, InfobaseReference)})
     * @param infobase the infobase bound to the repository
     * @param credentials the repository address, user and password
     * @param command the command
     * @param timeoutMs the time limit of the Designer process
     * @param lockWaitMs how long to wait for another operation on the same infobase
     */
    public record Request(Path designer, DesignerInfobase infobase, RepositoryCredentials credentials,
        DesignerCommand command, long timeoutMs, long lockWaitMs)
    {
        public Request
        {
            if (designer == null || infobase == null || credentials == null || command == null)
            {
                throw new IllegalArgumentException("A Designer launch needs the executable, the infobase, the " //$NON-NLS-1$
                    + "repository credentials and the command."); //$NON-NLS-1$
            }
            if (timeoutMs <= 0)
            {
                throw new IllegalArgumentException("The Designer time limit must be positive."); //$NON-NLS-1$
            }
        }
    }

    /**
     * @param directory the private batch directory
     * @param launcher the process seam
     * @param locks the per-infobase lock
     */
    DesignerBatchRunner(Path directory, DesignerProcessLauncher launcher, RepositoryOperationLock locks)
    {
        this.directory = directory;
        this.launcher = launcher;
        this.locks = locks;
    }

    /**
     * @return the runner of this EDT: the batch directory in the workspace state location, real processes and the
     *     shared per-infobase lock
     * @throws IOException when the state location cannot be resolved
     */
    public static DesignerBatchRunner forWorkspace() throws IOException
    {
        return new DesignerBatchRunner(DesignerBatchFiles.defaultDirectory(), DesignerProcessLauncher.PROCESS,
            RepositoryOperationLock.SHARED);
    }

    /**
     * The thick client of the platform EDT resolves for the project and the repository infobase.
     *
     * @param project the configuration project
     * @param infobase the repository infobase
     * @return the {@code 1cv8} executable
     * @throws Exception when no installed platform fits
     */
    public static Path designerExecutable(IProject project, InfobaseReference infobase) throws Exception
    {
        return ConfigurationFileExportSupport.resolveThickClient(project, infobase).getComponent().getFile()
            .toPath();
    }

    /**
     * @param request the launch
     * @return the outcome; {@link DesignerOutcome.Status#UNKNOWN} whenever the output does not prove the result,
     *     also when Designer was started but its output could not be read
     * @throws IllegalArgumentException when the object scope is missing or empty; nothing was launched
     * @throws RepositoryOperationLock.Busy when another operation held the infobase for the whole wait
     * @throws InterruptedException when interrupted; the process was stopped and the files deleted
     * @throws DesignerRunException when the files cannot be written or the process cannot be started; Designer did
     *     not run. A failure after it ran (waiting, reading or parsing the output) is an UNKNOWN outcome instead
     */
    public DesignerOutcome run(Request request) throws InterruptedException, DesignerRunException
    {
        DesignerCommand command = request.command();
        command.requireScope();
        List<String> secrets = new ArrayList<>(request.credentials().secrets());
        secrets.addAll(request.infobase().secrets());
        SecretScrubber scrubber = new SecretScrubber(secrets);

        try (RepositoryOperationLock.Lease lease = locks.acquire(request.infobase().lockKey(), request.lockWaitMs()))
        {
            String id = DesignerBatchFiles.PREFIX + UUID.randomUUID();
            Path parameterFile = null;
            Path objectList = null;
            Path log = null;
            try
            {
                Path privateDirectory = DesignerBatchFiles.prepare(directory);
                log = privateDirectory.resolve(id + ".out"); //$NON-NLS-1$
                if (command.hasObjectList())
                {
                    objectList = DesignerBatchFiles.create(privateDirectory, id + "-objects.xml", //$NON-NLS-1$
                        command.objectListContent());
                }
                List<DesignerCommand.Parameter> parameters = command.parameters(request.infobase(),
                    request.credentials(), objectList, log);
                requireEnglish(parameters);
                parameterFile = DesignerBatchFiles.create(privateDirectory, id + ".params", //$NON-NLS-1$
                    DesignerCommand.parameterFile(parameters));

                List<String> argv = List.of(request.designer().toString(), "DESIGNER", "/@", //$NON-NLS-1$ //$NON-NLS-2$
                    parameterFile.toString());
                ExternalProcess.Result result = launcher.run(argv, request.timeoutMs());
                // From here Designer has run: whatever fails now says nothing about the repository, so the outcome
                // is UNKNOWN, never a DesignerRunException (which means "Designer did not run").
                return readOutcome(result, log, scrubber);
            }
            catch (DesignerProcessLauncher.StartedButUnreadException e)
            {
                // Only the launch throws this: the process started but could not be awaited or read.
                return DesignerOutputParser.startedButUnread(scrubber.describe(e.getCause()), true);
            }
            catch (InterruptedException e)
            {
                throw e;
            }
            catch (Exception e)
            {
                throw new DesignerRunException("Designer " + command.operation().designerSwitch() //$NON-NLS-1$
                    + " failed: " + scrubber.describe(e), e); //$NON-NLS-1$
            }
            finally
            {
                DesignerBatchFiles.delete(parameterFile);
                DesignerBatchFiles.delete(objectList);
                DesignerBatchFiles.delete(log);
            }
        }
    }

    private static DesignerOutcome readOutcome(ExternalProcess.Result result, Path log, SecretScrubber scrubber)
    {
        try
        {
            DesignerBatchFiles.LogText text = DesignerBatchFiles.readLog(log);
            return DesignerOutputParser.parse(result.exitCode(), result.timedOut(),
                text == null ? null : text.text(), text != null && text.cut(), processOutput(result),
                scrubber);
        }
        catch (Exception e)
        {
            return DesignerOutputParser.startedButUnread(scrubber.describe(e));
        }
    }

    /** The last guard: a launch without {@code /L en} is an implementation error, never a run. */
    static void requireEnglish(List<DesignerCommand.Parameter> parameters)
    {
        for (int i = 0; i + 1 < parameters.size(); i++)
        {
            if (parameters.get(i).equals(DesignerCommand.Parameter.key("/L")) //$NON-NLS-1$
                && parameters.get(i + 1).equals(DesignerCommand.Parameter.value("en"))) //$NON-NLS-1$
            {
                return;
            }
        }
        throw new IllegalStateException("A Designer batch launch must carry /L en."); //$NON-NLS-1$
    }

    private static String processOutput(ExternalProcess.Result result)
    {
        String stdout = result.stdout() == null ? "" : new String(result.stdout(), StandardCharsets.UTF_8); //$NON-NLS-1$
        String stderr = result.stderr() == null ? "" : new String(result.stderr(), StandardCharsets.UTF_8); //$NON-NLS-1$
        return stdout + "\n" + stderr; //$NON-NLS-1$
    }
}
