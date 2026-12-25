/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.MetadataCascadeBudget;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;

/** Input keys, timeout preferences and validation for metadata renames. */
public final class RenameOptions
{
    private RenameOptions()
    {
    }

    /**
     * How long the pre-flight waits for the derived-data pipeline to drain before refusing.
     * <p>
     * Sized against what the alternative costs: entering the cascade with the pipeline still busy
     * makes EDT wait for it from INSIDE its own batch session, which took 301 SECONDS on CI. Waiting
     * here is the same wall-clock in the worst case, but it is OUR wait - bounded, logged, and
     * ending in an actionable error instead of a silent block on the wire.
     */
    static final long SETTLE_TIMEOUT_MS = MetadataCascadeBudget.PREFLIGHT_TIMEOUT_MS;

    public static final String NAME = "rename_metadata_object"; //$NON-NLS-1$

    /** Input param: FQN of the metadata object to rename. */
    public static final String KEY_OBJECT_FQN = "objectFqn"; //$NON-NLS-1$

    /** Input param: new programmatic Name for the object. */
    public static final String KEY_NEW_NAME = "newName"; //$NON-NLS-1$
    public static final String KEY_AWAIT_MARKERS = "awaitMarkers"; //$NON-NLS-1$

    /** Input key: bound on the cascade itself, in seconds. */
    public static final String KEY_TIMEOUT = "timeout"; //$NON-NLS-1$

    /**
     * Default bound on the cascade, excluding the separate consent allowance.
     * <p>
     * Sized ABOVE the worst LEGITIMATE case rather than above the healthy one, because a bound that
     * expires on a rename which would have succeeded is the dangerous direction: the work is not
     * stopped by the deadline, so we would report failure and the rename would land anyway. The
     * measured pathological-but-completing case is #320's 301 SECONDS - EDT waiting out its own
     * five-minute derived-data timeout from inside the refactoring's batch session - against 6-8
     * seconds for a healthy rename in the same run. The shared budget clears that case while
     * reserving preflight, consent and transport margins, so a wedged rename answers the client.
     */
    public static final int DEFAULT_RENAME_TIMEOUT_SECONDS = MetadataCascadeBudget.DEFAULT_RENAME_TIMEOUT_SECONDS;

    /**
     * Smallest accepted cascade bound, in seconds. Deliberately far above {@code clean_project}'s
     * 10s floor: a value that cuts a healthy cascade off mid-flight would MANUFACTURE the
     * half-renamed configuration this bound exists to report on.
     */
    public static final int MIN_RENAME_TIMEOUT_SECONDS = 60;

    /** Largest accepted cascade bound, in seconds. */
    public static final int MAX_RENAME_TIMEOUT_SECONDS = MetadataCascadeBudget.MAX_TIMEOUT_SECONDS;

    public static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$
    public static final String KEY_TEXT_OCCURRENCES = "textOccurrences"; //$NON-NLS-1$
    public static final String KEY_MAX_RESULTS = "maxResults"; //$NON-NLS-1$
    public static final String KEY_OFFSET = "offset"; //$NON-NLS-1$
    public static final int DEFAULT_MAX_RESULTS = 20;
    /**
     * Default wait of both phases: the transport-safe maximum the other job tools use. A preview or
     * confirm that finishes within it is answered inline exactly as before the job path existed, so
     * existing callers that read the report from the answer keep working on a slow machine.
     */
    public static final int DEFAULT_WAIT_SECONDS = 45;
    public static final int MAX_WAIT_SECONDS = MetadataCascadeBudget.RENAME_PREVIEW_WAIT_SECONDS;
    /** Resolve the explicit or configured cascade timeout, clamped to the supported range. */
    public static long resolveRenameTimeoutMs(Map<String, String> params)
    {
        int configuredDefault = ToolParameterSettings.getInstance()
            .getParameterValue(NAME, KEY_TIMEOUT, DEFAULT_RENAME_TIMEOUT_SECONDS);
        int seconds = JsonUtils.extractIntArgument(params, KEY_TIMEOUT, configuredDefault);
        return clampTimeoutSeconds(seconds) * 1000L;
    }

    /**
     * Clamps a cascade bound to the accepted range.
     *
     * @param seconds the requested bound in seconds
     * @return the accepted bound in seconds
     */
    public static int clampTimeoutSeconds(int seconds)
    {
        if (seconds < MIN_RENAME_TIMEOUT_SECONDS)
        {
            return MIN_RENAME_TIMEOUT_SECONDS;
        }
        return Math.min(seconds, MAX_RENAME_TIMEOUT_SECONDS);
    }

    static String validate(Map<String, String> params, String objectFqn, String newName, DisableRequest disableRequest,
        boolean confirm, String expectedHash)
    {
        String err = JsonUtils.requireArgument(params, McpKeys.PROJECT_NAME,
            ". Usage: {projectName: 'MyProject', objectFqn: 'Catalog.Products', newName: 'Goods'}"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        err = JsonUtils.requireArgument(params, KEY_OBJECT_FQN,
            ". Examples: 'Catalog.Products', 'Document.SalesOrder.Attribute.Amount', " //$NON-NLS-1$
            + "'Catalog.Products.TabularSection.Prices', " //$NON-NLS-1$
            + "'Catalog.Products.Form.ItemForm.Field.Price'"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        err = JsonUtils.requireArgument(params, KEY_NEW_NAME,
            ". Usage: {projectName: 'MyProject', objectFqn: 'Catalog.Products', newName: 'Goods'}"); //$NON-NLS-1$
        if (err != null)
        {
            return err;
        }
        return validateTarget(objectFqn, newName, disableRequest, confirm, expectedHash);
    }

    static Integer waitSeconds(Map<String, String> params)
    {
        return BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS, DEFAULT_WAIT_SECONDS, MAX_WAIT_SECONDS);
    }

    static RenamePreviewPage page(Map<String, String> params)
    {
        return new RenamePreviewPage(Math.max(0, JsonUtils.extractIntArgument(params, KEY_OFFSET, 0)),
            Math.max(0, JsonUtils.extractIntArgument(params, KEY_MAX_RESULTS, DEFAULT_MAX_RESULTS)));
    }

    /** The requested text policy, the default when the caller names none, or {@code null} for an unknown one. */
    static RenameTextPolicy textPolicy(Map<String, String> params)
    {
        return params.containsKey(KEY_TEXT_OCCURRENCES)
            ? RenameTextPolicy.of(JsonUtils.extractStringArgument(params, KEY_TEXT_OCCURRENCES)) : RenameTextPolicy.DEFAULT;
    }

    static String textPolicyError(Map<String, String> params)
    {
        return ToolResult.error("textOccurrences must be 'qualified', 'include' or 'exclude' (default '" //$NON-NLS-1$
            + RenameTextPolicy.DEFAULT.id() + "'), but was '" //$NON-NLS-1$
            + JsonUtils.extractStringArgument(params, KEY_TEXT_OCCURRENCES) + "'. Nothing was renamed.").toJson(); //$NON-NLS-1$
    }

    private static String validateTarget(String objectFqn, String newName, DisableRequest disableRequest,
        boolean confirm, String expectedHash)
    {

        String memberRefusal = ReferencedTopObjects.memberOperationRefusal(NAME, objectFqn);
        if (memberRefusal != null)
        {
            return ToolResult.error(memberRefusal).toJson();
        }

        // Whether the new name is even an identifier is decided HERE, among the other argument
        // guards - before the settle below. It costs nothing, depends on no project state, and the
        // answer cannot change by waiting; behind the settle it would either be delayed by up to a
        // minute or replaced entirely by a BUILDING refusal, sending the caller off to retry a call
        // that was malformed to begin with. The predicate is the service's, not a second copy.
        String badName = MetadataRenameService.invalidNewNameError(newName);
        if (badName != null)
        {
            return ToolResult.error(badName).toJson();
        }
        // The same holds for an address with an empty or padded segment: it can never resolve, so it is
        // refused here rather than behind the settle or in a preview job slot (the service checks too).
        String malformedAddress = MetadataRenameService.malformedAddressRefusal(MetadataTypeUtils.normalizeFqn(objectFqn));
        if (malformedAddress != null)
        {
            return ToolResult.error(malformedAddress).toJson();
        }

        // Same place and the same reason as the name check above: an entry that cannot be an index
        // under ANY tree is a defect of the REQUEST, and no amount of waiting or project state can
        // turn it into one. Refusing here keeps a configuration-wide cascade from running on a call
        // the caller demonstrably did not mean, and costs the caller only a corrected retry.
        String badIndices = disableRequest.validationError();
        if (badIndices != null)
        {
            return ToolResult.error(badIndices).toJson();
        }

        if (confirm && !disableRequest.isEmpty()
            && (expectedHash == null || expectedHash.isBlank()))
        {
            return ToolResult.error(MetadataRenameService.missingExpectedHashError()).toJson();
        }

        return null;
    }
}
