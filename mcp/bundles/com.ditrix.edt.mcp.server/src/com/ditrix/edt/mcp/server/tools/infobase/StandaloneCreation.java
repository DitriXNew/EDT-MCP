/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationJob.CREATE_TIMEOUT_SECONDS;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.effectiveStandaloneInfobaseName;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.firstNonEmpty;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.hasInfobaseHandle;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.noRuntimeError;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.orEmpty;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.urlToPort;
import static com.ditrix.edt.mcp.server.tools.infobase.StandaloneEndpoint.urlToString;

import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.dt.common.Pair;
import com._1c.g5.v8.dt.platform.services.core.infobases.InfobaseReferences;
import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.CreationOptions;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationReport.ResultContext;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreationServices.StandaloneContext;
import com.ditrix.edt.mcp.server.tools.infobase.StandaloneCreationApi.ServerCreateArgs;
import com.ditrix.edt.mcp.server.utils.InfobaseBindings;
import com.ditrix.edt.mcp.server.utils.InfobaseReferenceFactory;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Creates or registers one standalone server in a background job. */
final class StandaloneCreation
{
    private StandaloneCreation()
    {
    }

    /** Common prefix of a standalone-server create/register failure message. */
    static final String STANDALONE_SERVER_MSG_PREFIX = "Standalone-server "; //$NON-NLS-1$

    /** mode='register' word used in standalone-server failure/timeout messages. */
    static final String VERB_REGISTRATION = "registration"; //$NON-NLS-1$

    /** mode='create' word used in standalone-server failure/timeout messages. */
    static final String VERB_CREATION = "creation"; //$NON-NLS-1$

    /**
     * Port HINT passed to {@code createServerWithInfobase} for a standalone server. For a FILE-backed
     * standalone server EDT does NOT honour a requested port: {@code generateDefaultConfig} uses this
     * value only as the START of a free-port search ({@code allocatePort(8314, ...)}), so the ACTUAL
     * web port is auto-allocated and may differ. The real port is read back from the resolved web URL
     * and reported as {@code port}/{@code webUrl} in the result (verified live on EDT 2025.2: a server
     * created with this hint was published on an auto-allocated port).
     */
    static final int DEFAULT_STANDALONE_SERVER_PORT = 8314;

    /**
     * Creates an autonomous (standalone) server that creates and serves a new file infobase, binds
     * it to the project, and exposes a web URL for HTTP testing.
     *
     * <p>This is a fully separate path from {@link #createInfobase}: instead of the configurator
     * ({@code 1cv8}) it goes through the EDT WST standalone-server layer
     * ({@code IStandaloneServerService.createServerWithInfobase}, resolved reflectively), which shells out to {@code ibcmd}
     * to create the infobase and registers a WST {@code IServer}. The application framework then
     * surfaces an {@code IServerApplication} of type {@link com.ditrix.edt.mcp.server.utils.StandaloneServerSupport#WST_SERVER_APP_TYPE} automatically via
     * the same {@code IApplicationManager.getApplications(project)} read-back we already use.
     *
     * <p><strong>Unattended-safety:</strong> the runtime probe ({@code findRuntime}) fires BEFORE
     * any job so "no runtime" fails in the call itself; the {@code ibcmd} shell-out runs entirely inside a
     * bounded background Job — never on the UI thread, no modal.
     *
     * <p>With {@code register == true} the served file infobase already exists on disk: the WST
     * server registration is performed exactly as for the create path but the database materialization
     * ({@link StandaloneCreationApi#ssMaterializeInfobase}) is SKIPPED (a best-effort {@code setExist(true)} marks the module
     * as existing instead). The presence of a {@code 1Cv8.1CD} at {@code infobaseDir} is validated by
     * {@link InfobaseCreation#execute(Map)} up front (fail fast, before this method) using the same check the plain
     * register path uses.
     *
     * @param projectName the configuration project to bind the new server to
     * @param infobaseDir the infobase / server working directory
     * @param options the display name (auto-generated from the directory if absent), the platform version
     *            mask (may be {@code null}/empty = any), setDefault (set the new server as the project's
     *            default application after creation), register ({@code true} to wrap an EXISTING file
     *            infobase (mode='register'); {@code false} to create and serve a new one (mode='create')) and
     *            the connection credentials to store against the read-back wst-server application (issue
     *            #275; non-empty only when register is {@code true} — {@link InfobaseCreation#execute}
     *            already rejects credentials with mode='create')
     * @param callJob the call's job, which runs everything after the refusals
     * @return the call's answer
     */
    static String createStandaloneServer(String projectName, Path infobaseDir, CreationOptions options,
            InfobaseJob callJob)
    {
        // --- 1-2. Resolve project + services --- (register-path validation ran in execute() already)
        StandaloneContext sctx = InfobaseCreationServices.resolveStandaloneContext(projectName);
        if (sctx.error != null)
        {
            return sctx.error;
        }
        // --- 3. Fail-fast runtime probe ---
        if (!StandaloneCreationApi.ssHasRuntime(sctx.serverService, orEmpty(options.platform())))
        {
            return ToolResult.error(noRuntimeError(options.platform())).toJson();
        }
        IApplicationManager appManager = sctx.appManager;
        return callJob.run(steps -> InfobaseBindings.capture(appManager).run(() -> createStandaloneWithBindings(sctx,
            projectName, infobaseDir, options, () -> steps.commit("Creating or registering the standalone server; " //$NON-NLS-1$
                + "not cancellable any more.")), projectName, options.setDefault(), false)); //$NON-NLS-1$
    }

    /** {@code commit} is asked right before the server is created; {@code false} creates nothing. */
    static String createStandaloneWithBindings(StandaloneContext sctx, String projectName, Path infobaseDir,
            CreationOptions options, BooleanSupplier commit)
    {
        String infobaseName = options.infobaseName();
        String platform = options.platform();
        boolean register = options.register();
        IProject project = sctx.project;
        IApplicationManager appManager = sctx.appManager;
        Object serverService = sctx.serverService;

        final String versionMask = orEmpty(platform);

        // --- 4. Auto-generate the infobase name from the directory if omitted ---
        infobaseName = effectiveStandaloneInfobaseName(infobaseName, infobaseDir, projectName);

        // --- 5. Build the FILE infobase reference for the new IB ---
        InfobaseReference ibRef =
            InfobaseReferences.newFileInfobaseReference(infobaseDir.toAbsolutePath().toString());
        InfobaseReferenceFactory.named(ibRef, infobaseName);

        // --- 6. Defaults for the standalone-server-specific arguments ---
        // EDT does NOT honour a requested port for a FILE-backed standalone server (the FILE branch of
        // generateConfig ignores it; the port is auto-allocated from this hint). We therefore pass a
        // fixed hint and report the ACTUAL port read back from the web URL — see DEFAULT_STANDALONE_SERVER_PORT.
        final int clusterPort = DEFAULT_STANDALONE_SERVER_PORT;
        // Confirmed live: the given infobase directory is reused as the server working/registry dir.
        final String clusterRegistryDirectory = infobaseDir.toAbsolutePath().toString();
        // A non-empty publication path is required by the 7-arg API; for a FILE infobase EDT ignores it
        // (the publication base is hard-coded to "/"), so we derive a sane sanitized value internally.
        final String publicationPath = StandaloneEndpoint.effectivePublicationPath(infobaseName, projectName);

        // --- 7. Run the one-shot create in a bounded background Job (ibcmd shell-out) ---
        final Object finalService = serverService;
        final ServerCreateArgs createArgs = new ServerCreateArgs(versionMask, projectName, ibRef,
            clusterPort, clusterRegistryDirectory, publicationPath);
        final String jobInfobaseName = infobaseName;
        final AtomicReference<Object> jobResult = new AtomicReference<>();
        final AtomicReference<Exception> jobError = new AtomicReference<>();

        Job createJob = new Job("Create standalone server: " + jobInfobaseName) //$NON-NLS-1$
        {
            @Override
            protected org.eclipse.core.runtime.IStatus run(
                    org.eclipse.core.runtime.IProgressMonitor monitor)
            {
                try
                {
                    InfobaseBindings.mutate(monitor, nativeMonitor -> {
                        Object pair = StandaloneCreationApi.ssCreateServerWithInfobase(finalService, createArgs, monitor);
                        // createServerWithInfobase registers the server with the module's create flag = false,
                        // so the served file infobase (1Cv8.1CD) is never physically written.
                        if (pair instanceof Pair)
                        {
                            if (register)
                            {
                                // mode='register': the 1Cv8.1CD already exists on disk (validated up front),
                                // so do NOT materialize a new DB — that would fail / overwrite. Best-effort
                                // mark the module as existing (mirrors the EDT wizard's existing-infobase
                                // branch; a no-op if the API lacks setExist). Never call setCreate(true).
                                markInfobaseExisting(((Pair<?, ?>)pair).getSecond());
                            }
                            else
                            {
                                // mode='create': the server would otherwise fail to start ("Информационная база
                                // не обнаружена"), so materialize the DB now (same step the EDT wizard performs).
                                StandaloneCreationApi.ssMaterializeInfobase(finalService, ((Pair<?, ?>)pair).getFirst(),
                                    ((Pair<?, ?>)pair).getSecond(), monitor);
                            }
                        }
                        jobResult.set(pair);
                    });
                }
                catch (Exception e)
                {
                    jobError.set(e);
                }
                return org.eclipse.core.runtime.Status.OK_STATUS;
            }
        };
        createJob.setUser(false);
        createJob.setSystem(true);
        if (!commit.getAsBoolean())
        {
            return ToolResult.error(McpConstants.NOTHING_RAN).toJson();
        }
        McpJobs.schedule(createJob);

        String waitError = awaitStandaloneJob(createJob, infobaseDir, register);
        if (waitError != null)
        {
            return waitError;
        }

        if (jobError.get() != null)
        {
            Exception ex = jobError.get();
            Log.error("create_infobase: standalone-server creation failed for " //$NON-NLS-1$
                + infobaseDir, ex);
            return ToolResult.error(standaloneJobErrorMessage(ex, infobaseDir, register)).toJson();
        }

        Pair<?, ?> pair = StandaloneEndpoint.asPair(jobResult.get());
        if (!hasInfobaseHandle(pair))
        {
            return ToolResult.error("Standalone-server creation returned no infobase handle.").toJson(); //$NON-NLS-1$
        }

        Log.info("create_infobase: standalone server created at " + infobaseDir); //$NON-NLS-1$

        // Use the name EDT actually assigned to the StandaloneServerInfobase (read back from the create
        // result), NOT the requested name, for the application read-back match and the reported
        // infobaseName. On EDT 2025.2 the name is set verbatim — there is no de-duplication
        // (suggestNewApplicationName does not exist in the 2025.2 platform jars), so this equals the
        // requested name; reading the actual value future-proofs the read-back / applicationId / reported
        // name against any platform that de-duplicates a colliding name. Falls back to the requested name.
        String actualName = StandaloneCreationApi.ssGetInfobaseName(pair.getSecond());
        String effectiveName = firstNonEmpty(actualName, infobaseName);

        // --- 8. Resolve the web URL (best-effort; ssGetInfobaseUrl returns null on any failure) ---
        // The ACTUAL port is read back from the resolved URL (EDT auto-allocates it), not the hint we
        // passed in. When the URL cannot be resolved we report no port rather than echoing a fiction.
        URI url = StandaloneCreationApi.ssGetInfobaseUrl(finalService, pair.getSecond());
        String webUrl = urlToString(url);
        int actualPort = urlToPort(url);

        // --- 9. Read back applications and return ---
        ResultContext rc = new ResultContext(projectName, infobaseDir, effectiveName, appManager, project);
        return MutationMarkers.markErrorAfterMutation(StandaloneCreationReport.buildStandaloneServerResult(rc,
            actualPort, webUrl, options.setDefault(), register, options.credentials()));
    }

    /**
     * Best-effort marks a just-registered {@code StandaloneServerInfobase} module as ALREADY existing
     * for mode='register' — {@code setExist(true)} (mirrors the EDT wizard's existing-infobase branch).
     * Never called with the create-flag setter ({@link StandaloneDatabaseTemplate#ssSetCreateFlag}): the served {@code 1Cv8.1CD}
     * already exists on disk, so no database is materialized. {@code setExist} exists only on EDT
     * 2025.2 — it was REMOVED on 2026.1 with no replacement, so there the reflective {@link StandaloneCreationApi#ssInvoke}
     * call below resolves to a silent no-op (method not found -> returns {@code null}, no exception, no
     * log) and this method degrades to a harmless no-op. Any OTHER reflective failure (e.g. an actual
     * invocation error on 2025.2) is logged and swallowed — the WST server registration already
     * succeeded and must not be failed by a best-effort flag.
     *
     * @param standaloneServerInfobase the module returned by {@link StandaloneCreationApi#ssCreateServerWithInfobase}
     */
    static void markInfobaseExisting(Object standaloneServerInfobase)
    {
        if (standaloneServerInfobase == null)
        {
            return;
        }
        try
        {
            StandaloneCreationApi.ssInvoke(standaloneServerInfobase, "setExist", 1, Boolean.TRUE); //$NON-NLS-1$
        }
        catch (Exception e) // NOSONAR best-effort: the server is registered; the flag is non-fatal
        {
            Log.error("create_infobase: best-effort setExist(true) failed for the " //$NON-NLS-1$
                + "registered standalone server (non-fatal — the server is registered)", e); //$NON-NLS-1$
        }
    }

    /**
     * Builds the "standalone-server creation failed" error message, honestly worded for the mode. For
     * mode='create' it notes the server may have been registered WITHOUT its database; for
     * mode='register' the database already existed (validated up front), so it must NOT suggest the DB
     * may have been created — it points at the existing-infobase wrap instead.
     *
     * @param ex the failure cause
     * @param infobaseDir the served infobase / working directory
     * @param register {@code true} for mode='register', {@code false} for mode='create'
     * @return the error message
     */
    static String standaloneJobErrorMessage(Exception ex, Path infobaseDir, boolean register)
    {
        String prefix = STANDALONE_SERVER_MSG_PREFIX + (register ? VERB_REGISTRATION : VERB_CREATION)
            + " failed: " + ex.getMessage() //$NON-NLS-1$
            + ". Verify that a compatible 1C standalone-server runtime (platform >= 8.3.23) is " //$NON-NLS-1$
            + "registered and that the directory '" + infobaseDir + "' is accessible."; //$NON-NLS-1$ //$NON-NLS-2$
        String tail = register
            ? " The server may have been registered over the existing infobase; if so, use " //$NON-NLS-1$
                + "delete_infobase to remove the server registration (the database is left in place)." //$NON-NLS-1$
            : " The server may have been registered without its database; if so, use delete_infobase " //$NON-NLS-1$
                + "to remove it."; //$NON-NLS-1$
        return prefix + tail;
    }

    /**
     * Joins the standalone-server create Job with the bounded {@link InfobaseCreationJob#CREATE_TIMEOUT_SECONDS} timeout
     * and maps the outcome to the SAME error tool-result JSON the inline code produced: a timeout
     * message (Job cancelled) when it did not finish, or an interrupted message (interrupt flag
     * restored) when the join threw. Returns {@code null} when the Job finished within the budget. The
     * {@code InterruptedException} from {@code join} is handled inline here (not propagated) exactly as
     * before. The wording is register-aware: mode='register' materializes no database, so the timeout
     * must not imply a partial DB was written.
     */
    static String awaitStandaloneJob(Job createJob, Path infobaseDir, boolean register)
    {
        String verb = register ? VERB_REGISTRATION : VERB_CREATION;
        return InfobaseCreationJob.awaitCreationJob(createJob, () -> {
            String process = register ? "The server-registration step may still be running. " //$NON-NLS-1$
                : "The ibcmd process may still be running. "; //$NON-NLS-1$
            return STANDALONE_SERVER_MSG_PREFIX + verb + " timed out after " //$NON-NLS-1$
                + CREATE_TIMEOUT_SECONDS + " seconds. " + process //$NON-NLS-1$
                + "Check the EDT log and the directory '" + infobaseDir + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }, () -> STANDALONE_SERVER_MSG_PREFIX + verb + " was interrupted."); //$NON-NLS-1$
    }
}
