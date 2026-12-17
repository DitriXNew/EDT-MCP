// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.utils.BatchConsentGrant;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Describes the deletes and data type changes for the batch consent dialog. */
final class MetadataBatchConsent
{
    private static final String DESCENDANTS = "descendants"; //$NON-NLS-1$
    private static final String BLOCKING_REFERENCES_COUNT = "blockingReferencesCount"; //$NON-NLS-1$

    private MetadataBatchConsent()
    {
    }

    /**
     * The one consent of a batch (DESIGN-C section 3.6): every delete step with its {@code force} and what its preview
     * counted (items, blocking references), and every modify step, marked when it retypes stored data.
     */
    static ConsentPreview consentPreview(MetadataChangeBatch batch, Map<Integer, String> previews,
        Set<Integer> deleteOfCreated, Set<Integer> deferred)
    {
        List<String> names = new ArrayList<>();
        int deletes = 0;
        int retypes = 0;
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (MetadataChangeBatch.ACTION_DELETE.equals(step.action()))
            {
                deletes++;
                names.add("delete " + String.join(", ", MetadataBatchForms.canonicalTargets(step)) + " (" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + deleteFacts(step, previews.get(step.index()), deleteOfCreated.contains(step.index()),
                        deferred.contains(step.index())) + ")"); //$NON-NLS-1$
            }
            else if (MetadataChangeBatch.ACTION_MODIFY.equals(step.action()))
            {
                boolean retype = retypes(step);
                retypes += retype ? 1 : 0;
                names.add(modificationDescription(batch, step, retype));
            }
        }
        return new ConsentPreview("Apply " + batch.steps().size() + " metadata changes", //$NON-NLS-1$ //$NON-NLS-2$
            "The batch of project " + batch.projectName() + " deletes " + deletes + " target(s)" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + (retypes > 0 ? " and retypes data in " + retypes + " step(s)" : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "; steps run in order and stop at the first failure.", //$NON-NLS-1$
            names.size(), names.size() > 20 ? names.subList(0, 20) : names);
    }

    private static String modificationDescription(MetadataChangeBatch batch, MetadataChangeBatch.Step step, boolean retype)
    {
        return "modify " + String.join(", ", MetadataBatchForms.canonicalTargets(step)) //$NON-NLS-1$ //$NON-NLS-2$
            + (grantFor(batch, step, "", "") == null && batch.hasDelete() //$NON-NLS-1$ //$NON-NLS-2$
                ? " (reaches into a form: asks its own confirmation when it runs)" : "") //$NON-NLS-1$ //$NON-NLS-2$
            + (retype ? " (retype: stored values may be dropped on the next database update)" : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String deleteFacts(MetadataChangeBatch.Step step, String preview, boolean createdEarlier,
        boolean deferred)
    {
        // The delegated delete reads force through this same reader, so the dialog shows what the tool will do.
        StringBuilder facts = new StringBuilder("force=" //$NON-NLS-1$
            + com.ditrix.edt.mcp.server.protocol.JsonUtils.extractBooleanArgument(step.arguments(), "force", false)); //$NON-NLS-1$
        if (deferred)
        {
            return facts.append(", beneath an object created by an earlier step: previewed and confirmed on its own " //$NON-NLS-1$
                + "when it runs").toString(); //$NON-NLS-1$
        }
        if (createdEarlier)
        {
            return facts.append(", created by an earlier step of this batch").toString(); //$NON-NLS-1$
        }
        JsonObject json = preview == null ? null : WriteOutcome.parse(preview);
        if (json == null)
        {
            return facts.toString();
        }
        if (json.has(DESCENDANTS) && json.get(DESCENDANTS).isJsonArray())
        {
            facts.append(", ").append(1 + json.getAsJsonArray(DESCENDANTS).size()).append(" item(s)"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (json.has(BLOCKING_REFERENCES_COUNT) && json.get(BLOCKING_REFERENCES_COUNT).isJsonPrimitive())
        {
            facts.append(", ").append(json.get(BLOCKING_REFERENCES_COUNT).getAsInt()) //$NON-NLS-1$
                .append(" blocking reference(s)"); //$NON-NLS-1$
        }
        return facts.toString();
    }

    /** Whether a modify step sets a type (a retype of stored data, which its tool asks consent for). */
    private static boolean retypes(MetadataChangeBatch.Step step)
    {
        String properties = step.arguments().get("properties"); //$NON-NLS-1$
        if (properties == null)
        {
            return false;
        }
        try
        {
            JsonElement parsed = JsonParser.parseString(properties);
            if (parsed.isJsonObject())
            {
                return parsed.getAsJsonObject().keySet().stream().anyMatch(MetadataBatchConsent::isTypeKey);
            }
            return parsed.isJsonArray() && containsType(parsed.getAsJsonArray());
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    private static boolean containsType(Iterable<JsonElement> items)
    {
        for (JsonElement item : items)
        {
            if (item.isJsonObject() && item.getAsJsonObject().has("name") //$NON-NLS-1$
                && item.getAsJsonObject().get("name").isJsonPrimitive() //$NON-NLS-1$
                && isTypeKey(item.getAsJsonObject().get("name").getAsString())) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    private static boolean isTypeKey(String key)
    {
        String lower = key.toLowerCase(Locale.ROOT);
        return "type".equals(lower) || "valuetype".equals(lower) || "\u0442\u0438\u043f".equals(lower) || "\u0442\u0438\u043f\u0437\u043d\u0430\u0447\u0435\u043d\u0438\u044f".equals(lower); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /**
     * The consent grant a step runs with, or {@code null} for none. A modify step that reaches INTO a form
     * (a form member: its {@code main} flag can empty the form's root ext-info and delete the event handlers
     * bound in it) keeps its own consent prompt, because the batch dialog cannot show what that preflight finds in
     * the model at the time the step runs.
     */
    static BatchConsentGrant grantFor(MetadataChangeBatch batch, MetadataChangeBatch.Step step, String batchId,
        String hash)
    {
        if (!batch.hasDelete() || "create_metadata".equals(step.toolName())) //$NON-NLS-1$
        {
            return null;
        }
        if (MetadataChangeBatch.ACTION_MODIFY.equals(step.action()))
        {
            for (String target : MetadataBatchForms.canonicalTargets(step))
            {
                if (MetadataBatchForms.formPathOf(target) != null)
                {
                    return null;
                }
            }
        }
        return new BatchConsentGrant(batchId, hash, step.toolName(), MetadataBatchForms.canonicalTargets(step));
    }
}
