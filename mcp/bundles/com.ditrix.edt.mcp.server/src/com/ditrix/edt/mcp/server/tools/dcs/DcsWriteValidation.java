/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsCallBudget.MIN_USEFUL_VALIDATION_MS;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.WrittenObjectMarkers;

/** Reports markers only for objects exported by the completed write. */
final class DcsWriteValidation
{
    private DcsWriteValidation() { }

    /**
     * Adds the validation section to a write that succeeded through its export barrier. A failed or
     * not-confirmed write, and a read, are returned untouched and never wait for validation.
     *
     * @param dispatched the finalized result
     * @param validation what the write committed, or {@code null} when it committed nothing to report
     * @param environment the marker platform seam
     * @param budgetMs the validation budget
     * @return the result, with the section appended when it applies
     */
    static String appendValidation(String dispatched, ValidationScope validation,
        WrittenObjectMarkers.Environment environment, long budgetMs)
    {
        if (validation == null || dispatched == null || ToolResult.isErrorPayload(dispatched))
        {
            return dispatched;
        }
        return dispatched + "\n\n" + validationSection(validation, environment, budgetMs); //$NON-NLS-1$
    }

    /**
     * What one successful write asks EDT to have validated before it answers: the BM top objects its
     * markers are indexed under, and the metadata addresses {@code get_project_errors objectFqns}
     * reads the same markers by later.
     *
     * @param projectName the project the write committed in
     * @param topObjects the top-object FQNs whose markers are this write's schema problems
     * @param recheckObjects the addresses a later {@code get_project_errors objectFqns} call takes
     * @param note an optional sentence on what the slice covers, or {@code null}
     */
    record ValidationScope(String projectName, List<String> topObjects, List<String> recheckObjects, String note)
    {
    }

    /**
     * The metadata address a later {@code get_project_errors objectFqns} call reads this root's markers
     * by, in the caller-facing all-English singular spelling EDT presents markers under ({@code .Form.},
     * {@code .Template.}) rather than the internal {@code Type.Object.forms.Name} path or a plural or
     * Russian token the caller typed. A form root and a dynamic list are named by the PARSED form path,
     * so an address the form parser accepted with a trailing dot still names the form; a dynamic list's
     * markers lie on its form's top object.
     *
     * @param normalizedRootFqn the resolved root
     * @param formPath the parsed form path of a form root or a dynamic list, else {@code null}
     * @return the re-check address
     */
    static String recheckAddress(String normalizedRootFqn, String formPath)
    {
        return MetadataTypeUtils.toCanonicalEnglishFqn(formPath != null ? formPath : normalizedRootFqn);
    }
    /**
     * Waits, within {@code budgetMs}, for EDT to validate the written schema and renders every marker of
     * it through the shared post-write marker report. Never claims "no problems" for a validation that
     * did not finish: an incomplete report says why and names the {@code get_project_errors} re-check.
     *
     * @param validation what the write committed
     * @param environment the marker platform seam
     * @param budgetMs the validation budget
     * @return the Markdown section, starting with {@code **Validation:**}
     */
    static String validationSection(ValidationScope validation, WrittenObjectMarkers.Environment environment,
        long budgetMs)
    {
        if (validation.topObjects().isEmpty())
        {
            return "**Validation:** `none` - this write left no DCS object in the model to validate."; //$NON-NLS-1$
        }
        WrittenObjectMarkers.Report report;
        try
        {
            // The whole collection, its read floors included, ends within budgetMs; a budget too short for it
            // does not wait, and an unawaited validation is reported as such, never as clean.
            long collectMs = WrittenObjectMarkers.collectBudgetWithin(budgetMs);
            report = collectMs < MIN_USEFUL_VALIDATION_MS ? WrittenObjectMarkers.notAwaited(validation.topObjects())
                : WrittenObjectMarkers.collect(environment,
                    Map.of(validation.projectName(), validation.topObjects()), collectMs);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not collect the markers of the written DCS schema: " + e); //$NON-NLS-1$
            report = WrittenObjectMarkers.readFailed(validation.topObjects(), budgetMs);
        }
        StringBuilder section = new StringBuilder(
            WrittenObjectMarkers.markdown(report.withRecheckObjects(validation.recheckObjects())));
        section.append("\n\n**Validated objects:** ") //$NON-NLS-1$
            .append(MarkdownUtils.inlineCode(String.join(", ", validation.topObjects()))); //$NON-NLS-1$
        if (validation.note() != null)
        {
            section.append(' ').append(validation.note());
        }
        return section.toString();
    }

    /**
     * The top objects a committed schema write exports: the resolved owner, and the schema content the
     * write transaction actually wrote. The descriptor's schema content is dropped once the write names
     * its own - a report pointed at another main template meanwhile must not export the former one.
     *
     * @param targets the resolved export targets
     * @param writtenContentFqn the content FQN the write transaction wrote, or {@code null}
     * @return the FQNs, in stable order, without duplicates
     */
    static List<String> schemaWriteExports(List<DcsTargetResolver.ExportTarget> targets, String writtenContentFqn)
    {
        boolean written = writtenContentFqn != null && !writtenContentFqn.isEmpty();
        Set<String> fqns = new LinkedHashSet<>();
        for (DcsTargetResolver.ExportTarget target : targets)
        {
            if (target.fqn() != null && !target.fqn().isEmpty()
                && !(written && target.role() == DcsTargetResolver.ExportRole.DCS_CONTENT))
            {
                fqns.add(target.fqn());
            }
        }
        if (written)
        {
            fqns.add(writtenContentFqn);
        }
        return new ArrayList<>(fqns);
    }

    /**
     * The top objects whose markers a committed dynamic-list write reports: the content form and the list
     * settings the write transaction actually wrote. The descriptor's form content and settings, resolved
     * before the transaction, are dropped - they may name another form object than the one written - and
     * any other resolved top object is kept.
     *
     * @param targets the resolved export targets
     * @param writtenFormFqn the content form the write transaction wrote, or {@code null}
     * @param writtenSettingsFqn the list settings the write transaction wrote, or {@code null}
     * @return the FQNs, in stable order, without duplicates
     */
    static List<String> dynamicListValidationObjects(List<DcsTargetResolver.ExportTarget> targets,
        String writtenFormFqn, String writtenSettingsFqn)
    {
        Set<String> fqns = new LinkedHashSet<>();
        collectOwnerTargets(targets, fqns);
        if (writtenFormFqn != null && !writtenFormFqn.isEmpty()) fqns.add(writtenFormFqn);
        if (writtenSettingsFqn != null && !writtenSettingsFqn.isEmpty()) fqns.add(writtenSettingsFqn);
        return new ArrayList<>(fqns);
    }

    private static void collectOwnerTargets(List<DcsTargetResolver.ExportTarget> targets, Set<String> fqns)
    {
        for (DcsTargetResolver.ExportTarget target : targets)
        {
            if (target.fqn() != null && !target.fqn().isEmpty()
                && target.role() != DcsTargetResolver.ExportRole.FORM_CONTENT
                && target.role() != DcsTargetResolver.ExportRole.DYNAMIC_LIST_SETTINGS)
            {
                fqns.add(target.fqn());
            }
        }
    }
}
