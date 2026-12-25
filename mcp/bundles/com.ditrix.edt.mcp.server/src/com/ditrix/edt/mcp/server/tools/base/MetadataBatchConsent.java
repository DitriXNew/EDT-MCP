// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyValues;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceKinds;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.WriteOutcome;
import com.google.gson.JsonObject;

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
    static Plan consentPreview(MetadataChangeBatch batch, Map<Integer, String> previews,
        Set<Integer> deleteOfCreated, Set<Integer> deferred)
    {
        Set<Integer> covered = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        int deletes = 0;
        int retypes = 0;
        for (MetadataChangeBatch.Step step : batch.steps())
        {
            if (MetadataChangeBatch.ACTION_DELETE.equals(step.action()))
            {
                covered.add(step.index());
                deletes++;
                names.add("delete " + String.join(", ", MetadataBatchForms.canonicalTargets(step)) + " (" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + deleteFacts(step, previews.get(step.index()), deleteOfCreated.contains(step.index()),
                        deferred.contains(step.index())) + ")"); //$NON-NLS-1$
            }
            else if (MetadataChangeBatch.ACTION_MODIFY.equals(step.action()))
            {
                Risk risk = modificationRisk(step);
                if (risk.retype || risk.main)
                {
                    covered.add(step.index());
                }
                retypes += risk.retype ? 1 : 0;
                names.add(modifyLine(step, risk));
            }
        }
        ConsentPreview preview = ConsentPreview.listingAllNames("Apply " + batch.steps().size() + " metadata changes",
            "Project " + batch.projectName() + ": " + deletes + " delete step(s), " + retypes
                + " possible retype(s). Includes the indicated risks even for targets created earlier in this batch.",
            names);
        return new Plan(preview, Set.copyOf(covered));
    }

    record Plan(ConsentPreview preview, Set<Integer> covered) {}

    private record Risk(boolean retype, boolean main) {}

    private static String modifyLine(MetadataChangeBatch.Step step, Risk risk)
    {
        return "modify " + String.join(", ", MetadataBatchForms.canonicalTargets(step))
            + (risk.retype ? " (retype: stored values may be dropped on the next database update)" : "")
            + (risk.main ? " (main flag: may delete form root ext-info and its event handlers)" : "")
            + " [step " + step.index() + "]";
    }

    private static Risk modificationRisk(MetadataChangeBatch.Step step)
    {
        String fqn = MetadataTypeUtils.normalizeFqn(step.fqn());
        var member = FormMemberAddress.parse(fqn);
        var kind = member == null ? null : FormKindTokens.kindForToken(member.kindToken);
        boolean attribute = kind == FormElementWriter.Kind.ATTRIBUTE;
        boolean retype = false;
        boolean main = false;
        for (JsonObject property : JsonArrayArguments.extractObjectArray(step.arguments(), "properties"))
        {
            String name = MetadataPropertyValues.asString(property.get("name"));
            main |= attribute && "main".equalsIgnoreCase(name);
            if (member == null || attribute || kind == FormElementWriter.Kind.COLUMN)
            {
                retype |= MetadataReferenceKinds.isTypeProperty(fqn, name);
            }
        }
        return new Risk(retype, main);
    }

    private static String deleteFacts(MetadataChangeBatch.Step step, String preview, boolean createdEarlier,
        boolean deferred)
    {
        // The delegated delete reads force through this same reader, so the dialog shows what the tool will do.
        StringBuilder facts = new StringBuilder("force=" //$NON-NLS-1$
            + com.ditrix.edt.mcp.server.protocol.JsonUtils.extractBooleanArgument(step.arguments(), "force", false)); //$NON-NLS-1$
        if (deferred)
        {
            return facts.append(", beneath an object created by an earlier step: includes descendants "
                + "and references that cannot yet be previewed").toString(); //$NON-NLS-1$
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
}
