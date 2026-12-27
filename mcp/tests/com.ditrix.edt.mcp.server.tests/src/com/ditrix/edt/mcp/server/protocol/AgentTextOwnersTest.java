/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.AgentTextWordings;

/**
 * The plugin's texts about whether a call ran are written in {@link McpConstants} alone ({@link AgentTextWordings}).
 * What else may hold such a word is named phrase by phrase, each with its reason ({@link #EXCLUDED}); only a tool's
 * own advice to fix its input or to ask the user ({@link #TOOL_WORDS}) is left to the tools as a whole.
 */
public class AgentTextOwnersTest
{
    private static final String OWNER = "protocol/McpConstants.java"; //$NON-NLS-1$

    /** The sources of the tools and of their helpers: {@link #TOOL_WORDS} are their own domain. */
    private static final List<String> TOOL_SOURCES = List.of("tools/", "utils/"); //$NON-NLS-1$ //$NON-NLS-2$

    /** The transport's own helpers that live under {@link #TOOL_SOURCES}: they get no {@link #TOOL_WORDS}. */
    private static final Set<String> TRANSPORT_HELPERS = Set.of("host/DaemonThreads.java", "host/Runnables.java", //$NON-NLS-1$ //$NON-NLS-2$
        "host/Log.java", "utils/McpJobs.java", "utils/ExecutingToolCall.java"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * Words a tool's own text uses for its own advice - fix the input, then retry; a step only the user can take. No
     * word of a call's fate is among them: whether the call ran, and when to repeat it, is said by the owner.
     */
    private static final Set<String> TOOL_WORDS = Set.of("then retry", "and retry", "ask the user"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final String MASTER = "master tool text, not taken"; //$NON-NLS-1$
    private static final String OWN = "a process, job or message of the tool's own, not the call"; //$NON-NLS-1$
    private static final String NOT_AN_ANSWER = "a log line or the description of a parameter or result, not an answer"; //$NON-NLS-1$
    private static final String INPUT = "the in-process callTool API's advice to fix its own input, before anything is called"; //$NON-NLS-1$
    private static final String STATE = "the state of EDT, its projects, plugins and servers, or a 1C client, not of the call"; //$NON-NLS-1$
    private static final String POLICY = "what a tool or EDT never runs, whatever the call"; //$NON-NLS-1$
    private static final String TOOL_STEP = "a step inside a tool's operation that may already have changed something, not the operation"; //$NON-NLS-1$

    /** A phrase, as written in the string literals of these sources, that holds such a word for this reason. */
    private record Excluded(String reason, String phrase, List<String> sources) { }

    private static Excluded excluded(String reason, String phrase, String... sources)
    {
        return new Excluded(reason, phrase, List.of(sources));
    }

    /**
     * Every phrase outside the owner that holds such a word; one that a source it names no longer holds fails the guard
     * too.
     */
    private static final List<Excluded> EXCLUDED = List.of(
        // What master's tools say of their own operation - it did not start or finish, nothing was done or changed,
        // retrying is safe, retry the same call - in their own words beside McpConstants.EDT_DID_NOT_START,
        // OPERATION_DID_NOT_FINISH, NOTHING_RAN_RETRY_IS_SAFE and RETRY_SAME_CALL: kept as master wrote them, and no
        // pattern for a new tool (SETTLE).
        excluded(MASTER, "did not start within ", "tools/base/AbstractMetadataWriteTool.java", "utils/ApplicationSupport.java", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "tools/extension/ParentChange.java"), //$NON-NLS-1$
        excluded(MASTER, "did not finish within ", "tools/base/AbstractMetadataWriteTool.java", //$NON-NLS-1$ //$NON-NLS-2$
            "utils/ApplicationSupport.java", "tools/compare/ComparisonJob.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/infobase/StandaloneDeletion.java", "tools/metadata/write/DeleteMetadataDeadline.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/fileexport/FileExportPreparation.java", "utils/BslIndexBuild.java", "tools/rename/RenameOutcome.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "so it read nothing and changed nothing; retrying is safe", "utils/ApplicationSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "did not START within ", "tools/impl/CleanProjectTool.java", "tools/metadata/write/DeleteMetadataDeadline.java", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "tools/rename/RenameOutcome.java"), //$NON-NLS-1$
        excluded(MASTER, "Clean build did not finish within ", "tools/impl/CleanProjectTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Could not start ", "tools/impl/AskWorkmateTool.java", "tools/compare/ComparisonJob.java", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "tools/fileexport/FileExport.java", "tools/impl/ImportProjectFromFileTool.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/rename/RenamePreviewJobs.java", "tools/launch/YaxunitJobSubmission.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/extension/BaseProjectWrite.java", "tools/launch/UpdateDatabaseTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "but project creation did not finish within the wait window.", "tools/impl/CreateProjectTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Nothing was exported; retrying is safe.", "tools/fileexport/FileExportPreparation.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "; retrying is safe.", "tools/fileexport/FileDump.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "The dump did not finish within ", "tools/fileexport/FileDump.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "retry the same call once the project is ready.", "tools/metadata/details/MetadataResolution.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "The clone could not start: ", "tools/git/GitClone.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Session termination did not start: ", "tools/impl/InfobaseSessionsTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "EDT did not finish computing the change points", "tools/rename/RenameOutcome.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "EDT did not start changing the base project of '", "tools/extension/BaseProjectWrite.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "' did not start (", "tools/extension/BaseRecovery.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "EDT did not finish read-back verification", "tools/impl/SetInfobaseCredentialsTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Query validation did not finish in time", "tools/impl/ValidateQueryTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Query validation could not start: ", "tools/impl/ValidateQueryTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Background job could not start because the registry is stopping.", "utils/BackgroundJobs.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "The unattended database update did not start.", "utils/HeadlessInfobaseUpdate.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "clean_project on the project and retry the same call", "utils/RoleRightsWriter.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "the project, then retry the same call.", "utils/RoleRightsWriter.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "comparison was not started", "tools/compare/ComparisonLaunch.java", //$NON-NLS-1$ //$NON-NLS-2$
            "utils/compare/MergeRulesSnapshot.java", "utils/compare/ComparisonSessionRegistry.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "**Not started:** EDT accepted comparison", "tools/compare/ComparisonJob.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "EDT has not started the comparison yet", "tools/compare/ComparisonPolling.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "so the rename preview was not started", "tools/rename/RenamePreviewJobs.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "A new preview of the same rename is not started beside it", "tools/rename/RenamePreviewResponse.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "cascade had not started rewriting the model", "tools/rename/RenameOutcome.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, " was not started: the caller had no time left to wait for it", "utils/ApplicationSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Infobase operation was not started: ", "utils/InfobaseBindings.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Nothing was changed; retry", "tools/git/GitRepositoryCommand.java", "tools/metadata/write/ModifyMetadataService.java", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "tools/git/SetBranchInfobaseTool.java", "tools/extension/BaseProjectWrite.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/impl/SwitchGitBranchTool.java", "utils/BranchContexts.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "Nothing was changed. Retry once list_projects reports the project", //$NON-NLS-1$
            "utils/TypeChangeDefaults.java", "utils/VendorSupportGuard.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "was cancelled before it started", "tools/base/AbstractMetadataWriteTool.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/impl/CleanProjectTool.java", "tools/rename/RenameDeadline.java", //$NON-NLS-1$ //$NON-NLS-2$
            "tools/launch/UpdateDatabaseTool.java"), //$NON-NLS-1$
        excluded(MASTER, "was cancelled before it began", "utils/ApplicationSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, " never ran: it left EDT's background job queue", "utils/ApplicationSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "` and has not begun it in ", "tools/compare/ComparisonJob.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "EDT had accepted the launch but had not begun it", //$NON-NLS-1$
            "utils/compare/ComparisonSessionRegistry.java"), //$NON-NLS-1$
        excluded(MASTER, "never started (EDT's job queue did not run it)", //$NON-NLS-1$
            "tools/fileexport/FileExportPreparation.java", "tools/fileexport/FileDump.java"), //$NON-NLS-1$
        excluded(MASTER, "to disk did not run", "tools/resync/ResyncReport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "the call was interrupted before it started", "tools/extension/ParentChange.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "EDT's job manager did not run it", "tools/extension/ParentChange.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "job timed out before it started", "utils/InfobaseSessionSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "the workspace did not run the write", "tools/impl/WriteModuleSourceTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(MASTER, "' was not run", "utils/DcsTemplateRequest.java"), //$NON-NLS-1$ //$NON-NLS-2$
        // What became of a process, job or message of a tool's own, not of the call that asked for it.
        excluded(OWN, "was stopped before it", "tools/compare/ComparisonJob.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, " did not finish within ", "tools/infobase/InfobaseCreationCredentials.java", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        excluded(OWN, "could not start standalone-server bundle", "tools/infobase/InfobaseCreationServices.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "could not start platform-services.core bundle", "tools/infobase/InfobaseCreationServices.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "standalone server could not start because its network ports", //$NON-NLS-1$
            "tools/fileexport/FileExportPreparation.java", "utils/LaunchPortConflictMessages.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "the form did not finish rendering", "tools/impl/GetFormScreenshotTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "stopping it did not finish", "tools/launch/StandaloneLaunchPublication.java", "utils/StandaloneServerStateRecovery.java"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        excluded(OWN, "' did not finish (", "tools/impl/StandaloneServerTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "This decision was NOT sent by this call", "tools/compare/MergeRuleValidation.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "cancellation handler could not start", "utils/BackgroundJobs.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "did not start a second one", "utils/BackgroundJobs.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "EDT UI did not finish open_editor", "utils/BoundedUiCall.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "Launch Services could not start the hidden 1C app", "utils/clientwindow/MacIsolatedClient.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "when it has reported that it could not start.", "utils/compare/ComparisonFailures.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "refresh after the checkout did not finish", "utils/git/GitCheckoutRefresh.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "an earlier save did not finish in time", "utils/ModuleMarkers.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "restoration start did not finish", "utils/StandaloneServerRestoration.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "could not start the standalone-server bundle", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, " did not start within ", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "starting it did not finish within ", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "so it was not sent", "utils/WorkmatePrompts.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "git was not started", "tools/git/GitClone.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "and was not started by this tool (EDT's UI)", "tools/launch/StartingClientLaunch.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "The server was not started", "tools/impl/StandaloneServerTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "it was NOT started again", "tools/impl/StandaloneServerTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "it was not started again: ", "tools/impl/StandaloneServerTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "' was not started: ", "tools/impl/StandaloneServerTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "' was not run: ", "tools/git/GitRepositoryCommand.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "it never ran (", "utils/StandaloneServerStateRecovery.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, " never ran (", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "the bounded start timed out before it began", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(OWN, "the standalone-server start did not run (", "utils/StandaloneServerSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        // What became of a step taken after the tool's operation had changed something: what the call changed is
        // told beside it.
        excluded(TOOL_STEP, "Recovery was not attempted", "tools/impl/CleanProjectTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, "The rollback was not attempted and will not run later", //$NON-NLS-1$
            "tools/impl/WriteModuleSourceTool.java"), //$NON-NLS-1$
        excluded(TOOL_STEP, "' did not run: ", "tools/impl/CreateGitBranchTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        // A later write of a call whose earlier write committed (#1352).
        excluded(TOOL_STEP, " stopped before its next write: ", "utils/WorkspaceModelWrite.java"), //$NON-NLS-1$ //$NON-NLS-2$
        // The build drain of a test launch's preparation, a step of run_yaxunit_tests (#1352).
        excluded(TOOL_STEP, "did not finish within ", "utils/LaunchBuildPreparation.java", //$NON-NLS-1$ //$NON-NLS-2$
            "utils/LanguageToolJobs.java"), //$NON-NLS-1$
        // Per-object steps of one build: earlier objects may already be stamped and built.
        excluded(TOOL_STEP, "Requested objects not attempted", "tools/impl/BuildExternalObjectsTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, " Not attempted after the failure: ", "tools/impl/BuildExternalObjectsTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, "bounded store operation never ran (", "tools/infobase/InfobaseCreationCredentials.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, "EDT's job scheduler never ran it", "tools/impl/ImportConfigurationFromXmlTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, "was not run: Eclipse automatic build is off", "utils/ModuleMarkers.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, "the rollback must not run on the UI thread; nothing was attempted", //$NON-NLS-1$
            "utils/ModuleRollback.java"), //$NON-NLS-1$
        excluded(TOOL_STEP, "the rollback did not run", "utils/ModuleRollback.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, " never ran", "utils/WrittenObjectMarkers.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(TOOL_STEP, "No tool ran from that text.", "utils/WorkmateConversation.java"), //$NON-NLS-1$ //$NON-NLS-2$
        // What state something EDT runs is in, not what became of the call.
        excluded(STATE, "has not started", "tools/impl/CleanProjectTool.java", "utils/ProjectContext.java", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "utils/StandaloneServerRestoration.java", "utils/StartingLaunches.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "the BSL UI plugin is not started", "tools/doc/PlatformHelpService.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "state: not started yet", "tools/impl/ImportExistingProjectTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "project whose context is not started", "utils/ProjectStateChecker.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "(EDT is still starting), so it cannot run", "utils/BslIndexBuild.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "The standalone server is not running.", "tools/impl/StandaloneServerTool.java", //$NON-NLS-1$ //$NON-NLS-2$
            "utils/InfobaseSessionSupport.java"), //$NON-NLS-1$
        excluded(STATE, "no application (or could not run)", "utils/ApplicationSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "background job was cancelled before it began", "utils/compare/ComparisonFailures.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "' is not running. It either never existed", "utils/compare/ComparisonFailures.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "is not running it, so there was nothing to end", "utils/compare/SlotHandback.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "EDT is not running comparison '", "utils/compare/SlotHandback.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "the processor silently not running", "utils/LaunchOverrides.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "type-change resets cannot run", "utils/TypeChangeDefaults.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(STATE, "EDT-MCP is not running in an active OSGi BundleContext", "utils/WorkmateBundles.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(POLICY, "this tool does not run arbitrary programs", "tools/git/GitCommand.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(POLICY, "a REMOTE thick client it cannot run (", "utils/ConfigurationFileExportSupport.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "(disconnected, server keeps running)", "tools/impl/TerminateLaunchTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "auto-chain disconnected stale Attach launch", "utils/LaunchPreparation.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "The workspace build did not finish within ", "utils/BuildUtils.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "Failed to send error response, client disconnected", "transport/McpHttpHandler.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "The handler note of the rename was not started", "tools/rename/RenameReports.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "the command is NOT run through a shell", "tools/impl/GitTool.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(NOT_AN_ANSWER, "so the deletion was deliberately not attempted", //$NON-NLS-1$
            "tools/impl/DeleteInfobaseTool.java"), //$NON-NLS-1$
        excluded(NOT_AN_ANSWER, ": stopping it did not run (", "utils/StandaloneServerStateRecovery.java"), //$NON-NLS-1$ //$NON-NLS-2$
        excluded(INPUT, " and retry callTool.", "bridge/EdtMcpBridge.java")); //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void noProductionSourceButTheOwnerWordsWhetherACallRan() throws IOException
    {
        Path root = com.ditrix.edt.mcp.server.SourceTree.root();
        Path sources = root.resolve("mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
        Map<String, Set<String>> toolWords = toolWords(sources);
        assertSettled(sift(AgentTextWordings.outsideTheOwner(sources, OWNER, Set.of(), toolWords), EXCLUDED, toolWords));
    }

    /** What the guard tells the author of a text it found. */
    static final String SETTLE = "these texts say whether a call ran outside " + OWNER + ". A fact about the call - " //$NON-NLS-1$ //$NON-NLS-2$
        + "nothing ran, retrying is safe, the outcome is unknown, retry later - is never worded again: take it from " //$NON-NLS-1$
        + OWNER + " or protocol/AgentTexts.java. An operation EDT did not begin is String.format(Locale.ROOT, " //$NON-NLS-1$
        + "McpConstants.EDT_DID_NOT_START, what, why) + \" \" + McpConstants.NOTHING_RAN_RETRY_IS_SAFE, with no row " //$NON-NLS-1$
        + "here. Only a step inside an operation that may already have changed something keeps the tool's own words, " //$NON-NLS-1$
        + "as a phrase of AgentTextOwnersTest.EXCLUDED with the reason TOOL_STEP (" + TOOL_STEP + ")"; //$NON-NLS-1$ //$NON-NLS-2$

    /** Fails with {@link #SETTLE} while a text is found, and while a phrase of the table names a source that lost it. */
    private static void assertSettled(Sifted sifted)
    {
        assertEquals(SETTLE, List.of(), sifted.found());
        assertEquals("no text of these sources holds these phrases any more: drop them", List.of(), sifted.unused()); //$NON-NLS-1$
    }

    @Test
    public void aTextTheGuardFindsIsToldBothWaysToSettleIt()
    {
        AssertionError failure = assertThrows(AssertionError.class, () -> assertSettled(sift(
            List.of("tools/impl/NewTool.java: \"EDT did not start the dump: the project is building.\""), EXCLUDED, Map.of()))); //$NON-NLS-1$
        String message = failure.getMessage();
        assertTrue("an operation EDT did not begin: the owner's template, not a row - " + message, //$NON-NLS-1$
            message.contains("McpConstants.EDT_DID_NOT_START") //$NON-NLS-1$
                && message.contains("McpConstants.NOTHING_RAN_RETRY_IS_SAFE, with no row")); //$NON-NLS-1$
        assertTrue("only a step of an operation: a row of the table, for its own reason - " + message, //$NON-NLS-1$
            message.contains("EXCLUDED with the reason TOOL_STEP") && !message.contains(MASTER)); //$NON-NLS-1$
        assertTrue("whether the call ran: the owner's text - " + message, //$NON-NLS-1$
            message.contains(OWNER) && message.contains("protocol/AgentTexts.java")); //$NON-NLS-1$
    }

    /** Other words for whether a call ran, as sources have written them or may: the list must hold a wording of each. */
    private static final List<String> VARIANTS = List.of("Invalid arguments for 'x'; nothing was run:", //$NON-NLS-1$
        "The call was not started.", "Its outcome unknown, check the project.", "Nothing was changed; retry.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "The export did not run.", "The step was not run.", "The job never ran.", "The dump never started.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "It was never run.", "It was cancelled before it started.", "It was cancelled before it began.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "EDT did not begin it.", "EDT never began it.", "EDT has not begun it.", "Recovery was not attempted.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "The query was not executed.", "It never executed.", "It didn't run.", "It wasn't started.", "It didn't begin.", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "It wasn't executed."); //$NON-NLS-1$

    @Test
    public void everyWordingOfWhetherACallRanIsFound()
    {
        List<String> missed = new ArrayList<>();
        // Each wording of the list, in capitals and split over two literals...
        for (String wording : AgentTextWordings.WORDINGS)
        {
            int half = wording.length() / 2;
            String source = "String a = \"It " + wording.substring(0, half).toUpperCase(Locale.ROOT) + "\" + \"" //$NON-NLS-1$ //$NON-NLS-2$
                + wording.substring(half) + ".\";"; //$NON-NLS-1$
            if (AgentTextWordings.wordings("A.java", source, Set.of()).isEmpty()) //$NON-NLS-1$
            {
                missed.add(wording);
            }
        }
        // ...and each of its variants.
        for (String text : VARIANTS)
        {
            if (AgentTextWordings.wordings("A.java", "String a = \"" + text + "\";", Set.of()).isEmpty()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            {
                missed.add(text);
            }
        }
        assertEquals(List.of(), missed);
    }

    @Test
    public void aWordingJoinedByACharacterLiteralIsFound()
    {
        String source = "String a = \"Nothing\" + ' ' + \"ran.\"; String b = \"Not\" + \" \" + \"sent\";"; //$NON-NLS-1$
        assertEquals(List.of("A.java: \"Nothing ran.\"", "A.java: \"Not sent\""), //$NON-NLS-1$ //$NON-NLS-2$
            AgentTextWordings.wordings("A.java", source, Set.of())); //$NON-NLS-1$
    }

    @Test
    public void aWordingSplitOverLiteralsInParenthesesIsFound()
    {
        String source = "String a = \"Nothing \" + (\"ran.\"); String b = (\"Not\") + \" sent\"; String c = f(\"fine\");"; //$NON-NLS-1$
        assertEquals(List.of("A.java: \"Nothing ran.\"", "A.java: \"Not sent\""), //$NON-NLS-1$ //$NON-NLS-2$
            AgentTextWordings.wordings("A.java", source, Set.of())); //$NON-NLS-1$
    }

    /**
     * What a table of {@link Excluded} phrases leaves of the guard's findings.
     *
     * @param found the findings no phrase of the table accounts for
     * @param unused each phrase of the table, with a source it names, that no text of that source holds
     */
    private record Sifted(List<String> found, List<String> unused) { }

    /**
     * Takes the phrases of the table out of the findings, each only from the sources it names.
     *
     * @param findings the findings, each as "path: literal"
     * @param table the phrases, each with its sources
     * @param toolWords per path, the wordings its own texts may hold
     * @return what is left
     */
    private static Sifted sift(List<String> findings, List<Excluded> table, Map<String, Set<String>> toolWords)
    {
        // The longer of two phrases one holds goes first, so the shorter one is not taken for it.
        List<Excluded> longestFirst = table.stream()
            .sorted(Comparator.comparingInt((Excluded excluded) -> excluded.phrase().length()).reversed()).toList();
        Set<String> used = new HashSet<>();
        List<String> found = new ArrayList<>();
        for (String finding : findings)
        {
            int split = finding.indexOf(": \""); //$NON-NLS-1$
            String source = finding.substring(0, split);
            String rest = finding.substring(split + 3, finding.length() - 1);
            for (Excluded excluded : longestFirst)
            {
                if (excluded.sources().contains(source) && rest.contains(excluded.phrase()))
                {
                    rest = rest.replace(excluded.phrase(), " "); //$NON-NLS-1$
                    used.add(source + ": " + excluded.phrase()); //$NON-NLS-1$
                }
            }
            if (AgentTextWordings.holdsAWording(rest, toolWords.getOrDefault(source, Set.of())))
            {
                found.add(finding);
            }
        }
        return new Sifted(found, table.stream()
            .flatMap(excluded -> excluded.sources().stream().map(source -> source + ": " + excluded.phrase())) //$NON-NLS-1$
            .filter(pair -> !used.contains(pair)).toList());
    }

    /** {@link #TOOL_WORDS} for every source under {@link #TOOL_SOURCES} but the {@link #TRANSPORT_HELPERS}. */
    private static Map<String, Set<String>> toolWords(Path sources) throws IOException
    {
        for (String helper : TRANSPORT_HELPERS)
        {
            if (!Files.isRegularFile(sources.resolve(helper)))
            {
                throw new IllegalStateException("no such transport helper: " + helper); //$NON-NLS-1$
            }
        }
        Map<String, Set<String>> allowed = new HashMap<>();
        try (var files = Files.walk(sources))
        {
            for (Path file : files.filter(Files::isRegularFile).toList())
            {
                String name = sources.relativize(file).toString().replace('\\', '/');
                if (TOOL_SOURCES.stream().anyMatch(name::startsWith) && !TRANSPORT_HELPERS.contains(name))
                {
                    allowed.put(name, TOOL_WORDS);
                }
            }
        }
        return allowed;
    }

    @Test
    public void aWordingSplitOverLiteralsIsFoundAndCommentsAndCharactersAreNot()
    {
        String source = "// nothing ran\nString a = \"Not\" + \" sent\" + x; char q = '\"'; String b = \"fine\";"; //$NON-NLS-1$
        assertEquals(List.of("A.java: \"Not sent\""), AgentTextWordings.wordings("A.java", source, Set.of())); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRetryInAnyCaseInvitesTheCallAgain()
    {
        assertEquals(List.of(true, true, true, false), List.of(AgentTextWordings.invitesARetry(McpConstants.RETRY_SAME_CALL_LATER),
            AgentTextWordings.invitesARetry(McpConstants.NOTHING_RAN_RETRY_IS_SAFE), AgentTextWordings.invitesARetry("then retry"), //$NON-NLS-1$
            AgentTextWordings.invitesARetry(McpConstants.OUTCOME_UNKNOWN_SEE_HISTORY)));
    }

    @Test
    public void aToolsOwnAdviceHidesNoOwnerWordingThatRunsOnFromIt()
    {
        // "then retry" and "and retry" are a tool's own; the owner's "retry the same call" starts inside them.
        String then = "Fix the input, then retry the same call."; //$NON-NLS-1$
        String and = "Fix the input and retry the tool call."; //$NON-NLS-1$
        assertEquals(List.of("A.java: \"" + then + "\""), //$NON-NLS-1$ //$NON-NLS-2$
            AgentTextWordings.wordings("A.java", "String a = \"" + then + "\";", TOOL_WORDS)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<String> findings = List.of("A.java: \"" + then + "\"", "A.java: \"" + and + "\""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(findings, sift(findings, List.of(), Map.of("A.java", TOOL_WORDS)).found()); //$NON-NLS-1$
    }

    @Test
    public void aPhraseNoTextOfOneOfItsSourcesHoldsFailsTheGuardForThatSource()
    {
        Excluded phrase = excluded(MASTER, "did not finish within ", "A.java", "B.java"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Sifted sifted = sift(List.of("A.java: \"It did not finish within 5 s.\""), List.of(phrase), Map.of()); //$NON-NLS-1$
        assertEquals(List.of(), sifted.found());
        assertEquals(List.of("B.java: did not finish within "), sifted.unused()); //$NON-NLS-1$
    }
}
