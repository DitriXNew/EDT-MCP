/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.ComparisonErrors.messageOf;
import static com.ditrix.edt.mcp.server.tools.compare.ComparisonGitPaths.gitSidePaths;

import java.util.Collections;

import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.compare.core.CompareMergeProcessBatch;
import com._1c.g5.v8.dt.compare.core.CompareMergeProcessDescriptor;
import com._1c.g5.v8.dt.compare.core.ComparisonProcessHandle;
import com._1c.g5.v8.dt.compare.core.ComparisonProcessSettings;
import com._1c.g5.v8.dt.compare.core.ComparisonScope;
import com._1c.g5.v8.dt.compare.datasource.GitComparisonDataSourceDescriptor;
import com._1c.g5.v8.dt.compare.datasource.V8ProjectComparisonDataSourceDescriptor;
import com._1c.g5.v8.dt.compare.matching.MatchingStrategy;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.Backend;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.ComparisonException;
import com.ditrix.edt.mcp.server.tools.compare.CompareConfigurationsTool.LaunchRequest;
import com.ditrix.edt.mcp.server.tools.compare.ComparisonGitPaths.GitSidePaths;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonFailures;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonScopeBuilder;
import com.ditrix.edt.mcp.server.utils.compare.SlotClaim;
import com.ditrix.edt.mcp.server.utils.compare.SlotHandback.Ending;
import com.ditrix.edt.mcp.server.utils.git.GitRevisionResolver;

/** Builds the EDT comparison batch and transfers the claim to the session registry. */
final class ComparisonLaunch
{
    private ComparisonLaunch()
    {
    }

    /**
     * Registers the comparison under the id its claim was granted, hands the batch to EDT, and
     * rolls the registration back in the way the failure ALLOWS.
     * <p>
     * The registration comes first because the id has to exist before the platform can start
     * anything under it, and that ordering is what makes the rollback a question at all. There are
     * two failures and they are not the same fact:
     * <ul>
     *   <li>{@link ComparisonEngine.ServiceUnavailableException} is the platform's own proof that
     *       the batch never left this process - the facade throws it precisely so that a launch
     *       reaching nothing cannot be mistaken for a quiet success. There is nothing to end, so
     *       the reservation is WITHDRAWN. Sending it through a hand-back instead was wrong twice
     *       over: the hand-back is built for not knowing, and with the service gone it could not
     *       know anything either, so it answered {@link com.ditrix.edt.mcp.server.utils.compare.SlotHandback.Verdict#UNREACHABLE} and
     *       deliberately kept the record - which then named EDT's single slot as taken by a
     *       comparison that had never started, and refused every later launch until the idle TTL
     *       expired.</li>
     *   <li>Any other failure means EDT was REACHED and refused, and what it did with the batch on
     *       the way is not established BY THE THROW. So the platform is asked, through
     *       {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonSessionRegistry#handBackRefusedLaunch}: on the reading where EDT
     *       answers that it is not running this comparison, the refused launch has nothing left to
     *       give back and its reservation is WITHDRAWN; on every reading that establishes nothing -
     *       EDT could not be asked, the hand-back failed, EDT had begun after all - the ordinary
     *       hand-back answer stands and the record is KEPT. A caller who could not ask still keeps
     *       the record; only being told no drops it. Refusing to ask at all is what left a
     *       comparison started from EDT's own interface between the slot check and this line
     *       holding a registration for a launch EDT had rejected, and that registration refused
     *       every later launch until the idle TTL expired.</li>
     * </ul>
     * Package-scoped so the two rollbacks can be driven against a real registry.
     *
     * @param engine the installed facade
     * @param claim the claim this launch holds on EDT's single slot; the session takes its id, so
     *     the comparison a caller quotes is the one the slot was reserved under
     * @param handle the comparison to register
     * @param batch the batch to hand over
     * @return the id the comparison was registered under
     * @throws ComparisonException when the registration or the hand-over failed; the message says
     *     what became of the registration
     */
    static String registerAndHandOver(ComparisonEngine engine, SlotClaim claim,
        ComparisonProcessHandle handle, CompareMergeProcessBatch batch) throws ComparisonException
    {
        String id;
        try
        {
            id = engine.sessions().registration().adoptClaim(claim.comparisonId(), handle, batch);
        }
        catch (IllegalStateException e)
        {
            // Three ways here, and all three mean the same thing to a caller: the bundle was taken
            // down between the facade lookup at the top of start() and this line, or this launch
            // no longer holds the slot it claimed. Reported as a launch that did not happen -
            // which it is, because the registration comes BEFORE the batch reaches EDT and nothing
            // has reached it yet.
            throw new ComparisonException("The comparison was not started: " //$NON-NLS-1$
                + e.getMessage() + " Nothing reached EDT.", e); //$NON-NLS-1$
        }
        try
        {
            engine.start(batch);
        }
        catch (ComparisonEngine.ServiceUnavailableException e)
        {
            // The service went away between the facade lookup and this line. Nothing reached the
            // platform, so nothing is reported as started - this used to return normally and the
            // job went on to publish "Comparison ... started." for a comparison that did not
            // exist - and the reservation is withdrawn rather than handed back.
            throw new ComparisonException(messageOf(ComparisonFailures.serviceUnavailable())
                + ' ' + engine.sessions().withdrawUnstartedLaunch(id).sentence(), e);
        }
        catch (RuntimeException e)
        {
            // EDT was reached and said no. The refusal is the caller's half of the proof; the
            // other half is EDT's own answer about the comparison, which the rollback asks for -
            // see the javadoc above and handBackRefusedLaunch for why a refusal must not be filed
            // under "we do not know".
            throw new ComparisonException("EDT refused to start the comparison: " //$NON-NLS-1$
                + ComparisonFailures.describe(e) + ' '
                + engine.sessions().handBackRefusedLaunch(id, Ending.CLOSED).sentence(), e);
        }
        return id;
    }

    /**
     * Turns the builder's outcome into the object the handle demands.
     * <p>
     * The whole-configuration case has no scope object - and the handle's constructor
     * null-checks its scope, so it cannot simply be passed through. An EMPTY scope is
     * exactly how the engine spells "compare everything", so that is what it becomes here.
     * A FRESH instance, never {@code ComparisonScope.EMPTY_SCOPE}: that shared constant is
     * MUTABLE and the engine extends whatever scope it is handed, which would leave one
     * comparison's additions inside every later comparison in the workbench.
     *
     * @param scoping the builder's outcome, already known to be a success
     * @return the scope to hand to the handle
     */
    static ComparisonScope scopeObject(ComparisonScopeBuilder.Scoping scoping)
    {
        return scoping.isGlobal()
            ? new ComparisonScope(Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList())
            : scoping.scope();
    }

    /**
     * The process settings one launch runs under. Everything in them is fixed except one
     * switch, and that one is decided by the SCOPE.
     *
     * <h2>{@code mergeObjectsContent} is not a "compare more" switch - it is a scope filter</h2>
     * Measured from the bytecode of {@code com._1c.g5.v8.dt.md.compare} - 16.0.0 (EDT 2026.1.2)
     * and 16.0.1 (EDT 2026.2.0), byte for byte the same here:
     * {@code MdCompareUtils.isExcludeObjectsContentFeature} EXCLUDES a feature from the
     * comparison when the setting is on, the feature is not a containment-many collection of
     * {@code MdObject}s, and neither compared object's qualified name is under an entry of
     * {@code handle.getScope(side)}. An empty scope has no entries, so with the setting on a
     * WHOLE-CONFIGURATION comparison drops every plain feature of every object - module text,
     * form and template content, every property - builds no child node for any of them, and
     * reports the top object as {@code identical}. Measured live on one object: an empty scope
     * gave {@code identical} with no children, a scope naming that object gave
     * {@code changed on both sides} with 107.
     *
     * <h2>What else reads the setting was checked, not assumed</h2>
     * Six classes in each version, and none of them argues for pinning it on. Four sites in
     * {@code MdObjectComparisonParticipant} are additionally gated on {@code !isGlobalScope()}
     * and so cannot fire on a global run at all;
     * {@code AbstractMdObjectMatcher.fillOrderChangedFlag} suppresses the order-changed flag
     * for every node not in scope, which on a global run is every node;
     * {@code alwaysRecalculateClassFeatures} and {@code getDefaultMustBeMerged} move merge
     * DEFAULTS, which this plugin never reads and could not act on, since it cannot merge;
     * the sixth is the settings object itself. Turning the setting off for a global comparison
     * adds what the run was asked for and takes nothing away.
     *
     * <h2>It stays ON for a scoped run, and the report says what that costs</h2>
     * That is the case it was written for: the tree still spans the whole configuration, and
     * comparing the content of everything the engine touches would make a two-object request
     * pay for the entire configuration. The price is stated rather than hidden - a scoped
     * report says that a node outside the scope was compared without its content, see
     * {@code ComparisonTreeReport}.
     *
     * @param scope the scope this comparison will run with
     * @return the settings, with no restored merge rules yet
     */
    static ComparisonProcessSettings settingsFor(ComparisonScope scope)
    {
        return ComparisonProcessSettings.builder(MatchingStrategy.UUID_THEN_NAME)
            .mergeObjectsContent(!ComparisonScopeBuilder.isGlobalScope(scope))
            .parseBslModuleStructure(true)
            // No external tool: nobody is at the keyboard to answer the window one would
            // open, and this feature never merges anyway.
            .avoidExternalMergeToolSupport(true)
            .build();
    }

    /**
     * Builds the batch, and stops there: the registration and the hand-over are the returned
     * {@link Prepared}'s job, because they are the half the job has to commit for.
     *
     * @param engine the read-only facade
     * @param request the validated request
     * @param claim the claim this launch holds on EDT's single slot
     * @param other the resolved other revision
     * @param ancestor the resolved ancestor revision
     * @param scope the comparison scope
     * @return the batch and everything it will be started with
     * @throws ComparisonException when the project is not a 1C project or the batch cannot be
     *     built
     */
    static Backend.Prepared prepareLaunch(ComparisonEngine engine, LaunchRequest request,
        SlotClaim claim, GitRevisionResolver.Revision other,
        GitRevisionResolver.Revision ancestor, ComparisonScope scope) throws ComparisonException
    {
        IProject project = ProjectContext.of(request.getProjectName()).project();
        IV8ProjectManager projectManager = EdtAccess.projects().getV8ProjectManager();
        IV8Project v8Project =
            projectManager == null || project == null ? null : projectManager.getProject(project);
        if (v8Project == null)
        {
            throw new ComparisonException("EDT does not report '" + request.getProjectName() //$NON-NLS-1$
                + "' as a 1C project, so it cannot be the main side of a comparison. Use " //$NON-NLS-1$
                + "list_projects to see the projects EDT has loaded."); //$NON-NLS-1$
        }

        GitSidePaths sides = gitSidePaths(request.getProjectName(),
            project.getLocation().toFile().toPath(), other.workTree(), ancestor.workTree());
        ComparisonProcessHandle handle = new ComparisonProcessHandle(
            new V8ProjectComparisonDataSourceDescriptor(v8Project),
            new GitComparisonDataSourceDescriptor(sides.otherWorkTree(), other.commitId(),
                sides.projectPath()),
            new GitComparisonDataSourceDescriptor(sides.ancestorWorkTree(), ancestor.commitId(),
                sides.projectPath()),
            scope);

        ComparisonProcessSettings settings = settingsFor(scope);
        if (request.getMergeRulesFile() != null)
        {
            // Applied BEFORE the launch, which is the whole point of the parameter: the
            // decisions are already in place when the comparison opens, instead of being
            // answered one dialog at a time afterwards.
            //
            // And read HERE rather than in execute(), because the file cannot be judged
            // without the handle: a zip of merge settings is addressed by the three PROJECT
            // NAMES in the descriptors above - any comparison over those same three restores
            // the entry, this run or a later one - and EDT silently applies nothing when the
            // archive holds no entry under them. The facade refuses that case, and
            // this is still ahead of the batch below - nothing has reached EDT, so the claim
            // is withdrawn and the single comparison slot was never taken.
            try
            {
                settings.setRestoredMergeSettings(
                    engine.restoreMergeSettings(handle, request.getMergeRulesFile()));
            }
            catch (RuntimeException e)
            {
                throw new ComparisonException(ComparisonFailures.describe(e), e);
            }
        }

        CompareMergeProcessBatch batch = new CompareMergeProcessBatch(
            new CompareMergeProcessDescriptor(handle, settings));
        // The registration is INSIDE the prepared step and not above it: it has to exist
        // before the platform can start anything under the id, so the two belong to the same
        // committed window - and both of its rollbacks live in registerAndHandOver, which
        // could not run them if the registration had happened somewhere else.
        return () -> registerAndHandOver(engine, claim, handle, batch);
    }
}
