/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.parseBoolean;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreparation.HolderChange;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.FormAttributeExtInfo;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormRootExtInfo;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataTypeComparison;
import com.google.gson.JsonObject;

public final class FormRetypeCheck
{
    private final ModifyMetadataService service;

    FormRetypeCheck(ModifyMetadataService service)
    {
        this.service = service;
    }

    /**
     * Whether this form-member modify RETYPES it: a {@code type} / {@code valueType} property on an
     * Attribute (or on one of its Columns, which is retyped exactly like an attribute - skipping it
     * would let a column silently change type unprompted, issue #295). Scoped to those two kinds so a
     * decoration's benign enum {@code type} never prompts, mirroring the ATTRIBUTE guard the
     * dynamic-list-query branch uses. Reads only the request (no model access).
     *
     * <p>This is the cheap PRE-FILTER deciding whether the model is worth opening at all, not the
     * verdict: a request may name {@code valueType} and still leave the member's type exactly as it
     * was. Whether anything is really retyped is answered by {@link #retypesMember} against the
     * prepared batch, inside the pre-check's read transaction (issue #599).</p>
     *
     * @param ref the parsed form-member ref
     * @param properties the requested property changes
     * @return {@code true} when the request WRITES the member's data type
     */
    private static boolean isFormRetypeRequest(FormElementWriter.FormMemberRef ref,
        List<JsonObject> properties)
    {
        FormElementWriter.Kind typedKind = FormKindTokens.kindForToken(ref.kindToken);
        if (typedKind != FormElementWriter.Kind.ATTRIBUTE && typedKind != FormElementWriter.Kind.COLUMN)
        {
            return false;
        }
        for (JsonObject prop : properties)
        {
            String name = asString(prop.get("name")); //$NON-NLS-1$
            if (FormBatchRules.isFormTypeProperty(name))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * What the user authorizes when a form attribute (or column) changes its data type. BOTH facts
     * come from the pre-check, never from the request: a batch may name {@code valueType} and leave
     * the type untouched (issue #599), and a {@code main} write may take nothing with it - a dialog
     * that names a loss which will not happen teaches the reader to ignore it.
     *
     * @param retype whether the batch really changes the member's data type
     * @param extInfoLoss whether the batch really empties the form root's ext-info
     */
    public static ConsentPreview formRetypePreview(String normFqn,
        FormElementWriter.FormMemberRef ref, boolean retype, boolean extInfoLoss)
    {
        if (retype && extInfoLoss)
        {
            // One batch, two different losses - the dialog has to name both, or the answer
            // authorizes something the question never mentioned.
            return new ConsentPreview(
                "Change the data type of " + normFqn + " and rewrite its main flag", //$NON-NLS-1$ //$NON-NLS-2$
                "Retyping a form attribute can drop stored values on the next database update, " //$NON-NLS-1$
                    + "and the main flag leaves the form without its root ext-info, deleting the " //$NON-NLS-1$
                    + "event handlers bound inside it.", //$NON-NLS-1$
                2, List.of(ModifyMetadataService.PROP_VALUE_TYPE, ModifyMetadataService.PROP_MAIN));
        }
        if (extInfoLoss)
        {
            // The only other thing this gate authorizes: a main-flag write that leaves the form
            // root without its ext-info, and the event handlers bound inside it with it.
            return new ConsentPreview(
                "Remove the root ext-info of " + ref.formPath, //$NON-NLS-1$
                "Writing the main flag leaves this form without a root ext-info, deleting the " //$NON-NLS-1$
                    + "event handlers bound inside it.", //$NON-NLS-1$
                1, java.util.Collections.singletonList(ModifyMetadataService.PROP_MAIN));
        }
        // Only the retype is at stake: the main flag either was not written, or writing it takes
        // nothing with it (an empty node, or a kind change that carries its handlers over).
        return new ConsentPreview(
            "Change the data type of " + normFqn, //$NON-NLS-1$
            "Retyping a form attribute can drop stored values on the next database update.", //$NON-NLS-1$
            1, java.util.Collections.singletonList(ModifyMetadataService.PROP_VALUE_TYPE));
    }

    /**
     * The {@code main} value this request writes on an ATTRIBUTE, or {@code null} when it writes
     * none. Reads only the request; whether that write actually destroys anything is a question
     * for the model, answered in {@link #formRetypePreflight}.
     */
    private static Boolean requestedMainFlag(FormElementWriter.FormMemberRef ref,
        List<JsonObject> properties)
    {
        if (FormKindTokens.kindForToken(ref.kindToken) != FormElementWriter.Kind.ATTRIBUTE)
        {
            return null; // NOSONAR tri-state: null means "this request writes no main flag"
        }
        return mainFlagIn(properties);
    }

    /**
     * The {@code main} value a property list LEAVES on the member: the batch is applied in order,
     * so a repeated property is decided by its last write, and the gate has to judge the state the
     * model actually ends up in.
     *
     * <p>Read with the SAME parser the write uses - {@link #parseBoolean} also takes
     * {@code 1}/{@code 0}/{@code yes}/{@code no}, and a gate that recognized a narrower set would
     * miss exactly the writes it exists to catch. Package-private so a test can pin both.</p>
     *
     * @param properties the requested property changes
     * @return the value the list leaves in {@code main}, or {@code null} when it writes none (or
     *         writes something that is not a boolean at all, which the write itself refuses)
     */
    /**
     * Whether the batch flags this member main AT ANY POINT. The demotion of the OTHER attributes
     * follows from that, not from the flag the batch is left with: applied in order,
     * {@code [main=true, main=false]} promotes and takes it back, and the previous main is demoted
     * on the way through - which is what the platform's two calls would do.
     *
     * @param properties the requested property changes
     * @return {@code true} when any {@code main} write in the list is true
     */
    public static boolean mainPromotedIn(List<JsonObject> properties)
    {
        for (JsonObject prop : properties)
        {
            if (ModifyMetadataService.PROP_MAIN.equalsIgnoreCase(asString(prop.get("name"))) //$NON-NLS-1$
                && Boolean.TRUE.equals(parseBoolean(asString(prop.get("value"))))) //$NON-NLS-1$
            {
                return true;
            }
        }
        return false;
    }

    public static Boolean mainFlagIn(List<JsonObject> properties)
    {
        Boolean last = null;
        for (JsonObject prop : properties)
        {
            if (ModifyMetadataService.PROP_MAIN.equalsIgnoreCase(asString(prop.get("name")))) //$NON-NLS-1$
            {
                last = parseBoolean(asString(prop.get("value"))); //$NON-NLS-1$
            }
        }
        return last; // NOSONAR tri-state: see above
    }

    /**
     * The form-member property branch's PRE-CHECK, run before the consent gate (see
     * {@link ModificationConsent#gateFormRetype}): ONE read transaction decides whether a prompt is warranted at all.
     * These cases must NOT prompt, because the write is refused or unchanged in each and a denial
     * would be returned INSTEAD of the actionable error: the request retypes nothing, the member does
     * not exist (the write path answers "not found"), or ANY of the requested property changes fails
     * to validate - a retype that would strand the attribute's columns, an unbuildable {@code type}
     * payload, an unknown property, an out-of-range value. Issue #295 review.
     *
     * <p>TWO requests can reach the gate: a retype, and a {@code main} write that would leave the
     * form root without its ext-info AND take bound event handlers with it. The second is asked
     * about only in that exact shape - an empty node, or one that merely changes kind (its data is
     * carried over), loses nothing and is written without a prompt.</p>
     *
     * @param ctx the resolved project context (the configuration references resolve against)
     * @param version the platform version the type payload is built for
     * @param fctx the resolved form edit context
     * @param ref the parsed form-member ref
     * @param properties the requested property changes
     * @return a ready JSON error to return as-is, {@code ""} to write without prompting, or
     *         {@code null} to ask
     */
    String formRetypePreflight(WriteProject ctx, Version version, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        FormElementWriter.FormEditContext fctx, FormElementWriter.FormMemberRef ref,
        List<JsonObject> properties, MdNameNormalizer.Report normReport, boolean[] gateFlags)
    {
        final boolean writesType = isFormRetypeRequest(ref, properties);
        Boolean mainFlag = requestedMainFlag(ref, properties);
        if (!writesType && mainFlag == null)
        {
            return ""; //$NON-NLS-1$
        }
        return FormElementWriter.readEditableForm(fctx, "FormRetypePreflight", //$NON-NLS-1$
            (formModel, tx) ->
            {
                EObject member = FormMemberLookup.resolveFormMember(formModel, ref);
                // The WHOLE batch is prepared first, whichever of the two brought us here: every
                // refusal that pass can produce belongs above the gate, or a denial comes back
                // instead of the actionable error (issue #295).
                List<HolderChange> prepared = new ArrayList<>();
                String refusal = service.formRetypeVerdict(ctx.transactionScope(tx), version, member, properties,
                    normReport, prepared);
                if (refusal != null)
                {
                    // A refusal, or "" for a member the write path answers "not found" for.
                    return refusal;
                }
                // Prepared cleanly: ask when the batch really retypes stored data - the type it
                // LEAVES, against the one the member carries (issue #599) - or when the main flag
                // it leaves would take the root ext-info and the handlers bound in it. WHICH of
                // the two it is decides what the dialog says, so both are reported back.
                gateFlags[GATE_RETYPE] = writesType && retypesMember(prepared, member);
                gateFlags[GATE_EXT_INFO_LOSS] = mainFlag != null
                    && FormRootExtInfo.clearsBoundFormExtInfo(formModel, member,
                        mainFlag.booleanValue(), categoryAfter(prepared, member),
                        mainPromotedIn(properties));
                return gateFlags[GATE_RETYPE] || gateFlags[GATE_EXT_INFO_LOSS] ? null : ""; //$NON-NLS-1$
            });
    }

    /** Index into the gate's flag array: the batch really changes the member's data type. */
    public static final int GATE_RETYPE = 0;

    /** Index into the gate's flag array: the write really empties the form root's ext-info. */
    public static final int GATE_EXT_INFO_LOSS = 1;

    /**
     * Whether the prepared batch really RETYPES {@code member}: the {@code TypeDescription} it
     * LEAVES behind differs from the one the member carries now (issue #599).
     *
     * <p>The question is about the batch's END STATE, not about any single entry, so the list is
     * folded first - {@code [valueType=String, valueType=CatalogObject]} on an attribute already
     * typed {@code CatalogObject} ends where it started and destroys nothing. That is the same
     * last-write-wins rule {@link #mainFlagIn} and {@link #categoryAfter} follow.</p>
     *
     * <p>Answering "no retype" wrongly SILENCES a destructive-consent gate, so the comparison never
     * assumes equality: {@link MetadataTypeComparison#describesSameType} answers {@code true} only for
     * two descriptions it can read end to end, and this method asks anyway whenever it cannot find
     * the type write it was told about.</p>
     *
     * @param prepared the whole batch, already prepared against the current model
     * @param member the form member, on the tx-bound model
     * @return {@code true} when the batch leaves a different type - or when that cannot be decided
     */
    public static boolean retypesMember(List<HolderChange> prepared, EObject member)
    {
        HolderChange last = lastValueTypeWrite(prepared);
        if (last == null || member == null)
        {
            // The request named a type property, yet there is no prepared type write to compare it
            // against (or no member to compare it with). Not knowing is not knowing that nothing
            // changes, and the only safe answer to not knowing here is to ask.
            return true;
        }
        EStructuralFeature feature = member.eClass().getEStructuralFeature(ModifyMetadataService.PROP_VALUE_TYPE);
        Object stored = feature == null ? null : member.eGet(feature);
        return !MetadataTypeComparison.describesSameType(stored, last.change.value());
    }

    /**
     * The {@code valueType} write the batch is LEFT with, or {@code null} when it writes none. The
     * batch is applied in ORDER, so a repeated property is decided by its LAST write - the same rule
     * {@link #mainFlagIn} follows for the main flag. Single owner of that fold: both the ext-info
     * decision ({@link #categoryAfter}) and the retype verdict ({@link #retypesMember}) key on it.
     */
    private static HolderChange lastValueTypeWrite(List<HolderChange> prepared)
    {
        HolderChange last = null;
        for (HolderChange hc : prepared)
        {
            if (!hc.onExtInfo && hc.change.isTypeChange()
                && ModifyMetadataService.PROP_VALUE_TYPE.equalsIgnoreCase(hc.change.featureName()))
            {
                last = hc;
            }
        }
        return last;
    }

    /**
     * The type category the member is left with: the one the batch WRITES when it retypes it,
     * otherwise the one it already carries. Read from the prepared change rather than from the
     * model, because the model still holds the old type when the pre-check runs.
     */
    public static String categoryAfter(List<HolderChange> prepared, EObject member)
    {
        HolderChange last = lastValueTypeWrite(prepared);
        return last != null ? FormAttributeExtInfo.typeCategoryOf(last.change.value())
            : FormAttributeExtInfo.valueTypeCategoryOf(member);
    }
}
