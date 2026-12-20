/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.FormEventBinding;
import com.ditrix.edt.mcp.server.utils.FormHandlerWriter;
import com.ditrix.edt.mcp.server.utils.FormKindTokens;
import com.ditrix.edt.mcp.server.utils.FormMemberKinds;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;

/** Finds marker locations for form elements and event handlers. */
public final class ProblemFormScope
{
    private ProblemFormScope()
    {
    }

    /**
     * One form-MEMBER probe deferred out of the read transaction (see {@link ProjectAddressLookup#resolveInProject}).
     * Package-private so the per-probe decision ({@link #memberScopeSpellings}) can be unit-tested
     * against a synthetic form model.
     */
    public static final class DeferredMember
    {
        /** The requested address, as the caller wrote it - the key of the verdict. */
        final String requestFqn;
        /** The spelling being probed (the request, or its yo-normalized twin). */
        final String probeFqn;
        /** The member reference parsed from {@link #probeFqn}. */
        final FormElementWriter.FormMemberRef ref;
        /** Whether this probe is the address AS TYPED (exact) rather than a yo reading of it. */
        final boolean asTyped;
        /** Whether the owning form joins the scope ({@link #scopedByOwningForm}). */
        final AddressLookup.Scoping scoping;

        public DeferredMember(String requestFqn, String probeFqn, FormElementWriter.FormMemberRef ref)
        {
            this(requestFqn, probeFqn, ref, true);
        }

        DeferredMember(String requestFqn, String probeFqn, FormElementWriter.FormMemberRef ref, boolean asTyped)
        {
            this(requestFqn, probeFqn, ref, asTyped, AddressLookup.Scoping.MARKER_OWNER);
        }

        DeferredMember(String requestFqn, String probeFqn, FormElementWriter.FormMemberRef ref,
            boolean asTyped, AddressLookup.Scoping scoping)
        {
            this.requestFqn = requestFqn;
            this.probeFqn = probeFqn;
            this.ref = ref;
            this.asTyped = asTyped;
            this.scoping = scoping;
        }
    }

    /**
     * The spellings that scope the marker scan for one form-MEMBER probe - the LEAF is checked, not
     * just the form containing it. The member lives in the form CONTENT model, so the form is
     * resolved first and the leaf is then looked up inside a read transaction on that content model.
     *
     * <p>The KIND is checked too ({@link FormMemberKinds#matchesRequestedKind} for the leaf,
     * {@link FormMemberKinds#matchesKindToken} for the OWNER of an item-level handler): both
     * lookups find an ITEM by NAME alone, so {@code ...Form.F.Button.Price} (a FIELD named
     * {@code Price}) and {@code ...Form.F.Button.Price.Handler.OnChange} would otherwise resolve -
     * and then filter the markers by a kind segment no location carries, handing the caller a clean
     * report instead of naming the typo.</p>
     *
     * <p>A HANDLER address additionally scopes by the event's OWN spellings: the lookup accepts the
     * English {@code name} and the Russian {@code nameRu} alike, so an address written
     * {@code ...Handler.[PriIzmenenii]} must not scope a scan whose locations end in
     * {@code Handler.OnChange}.</p>
     *
     * <p>Call OUTSIDE a BM transaction: {@link FormElementWriter#readEditableForm} opens its own.</p>
     *
     * @param project the project owning the form
     * @param metadataScope the project's metadata resolution root
     * @param member the deferred member probe (its ref and the spelling being probed)
     * @return the scan-scoping spellings (never empty) when the form AND the addressed leaf exist;
     *     an EMPTY list when the address is PROVEN absent; and {@code null} when the form content
     *     model could not be read at all - an infrastructure failure decides nothing and must never
     *     be reported as "this address does not exist"
     */
    static List<String> formMemberScopeSpellings(IProject project, MetadataScope metadataScope,
        DeferredMember member)
    {
        FormElementWriter.FormMemberRef ref = member.ref;
        FormElementWriter.FormEditContext ctx;
        try
        {
            ctx = FormElementWriter.resolveForEditOrNull(project, metadataScope, ref.formPath);
            if (ctx == null)
            {
                // The form itself is absent from this project's root: a decided "not here".
                return Collections.emptyList();
            }
        }
        catch (Exception e)
        {
            MetadataNodeResolver.AmbiguousAddressException ambiguous = MetadataNodeResolver.AmbiguousAddressException.in(e);
            if (ambiguous != null)
            {
                // The caller refuses the call with this message; it is not a failure to log.
                throw ambiguous;
            }
            // The BM services behind the form are unavailable: nothing was decided.
            Log.error(memberResolveFailure(ref), e);
            return null; // NOSONAR null = undecided (BM failure), empty = decided absence
        }
        try
        {
            List<String> spellings = FormElementWriter.readEditableForm(ctx,
                "ResolveErrorFormMember", (formModel, tx) -> memberScopeSpellings(formModel, member)); //$NON-NLS-1$
            return spellings != null ? spellings : Collections.<String> emptyList();
        }
        catch (Exception e)
        {
            if (FormValidationException.jsonOf(e) != null)
            {
                // The form carries no editable content model (empty / legacy / not yet built), so it
                // holds no member at all - a decided absence, not an infrastructure failure.
                return Collections.emptyList();
            }
            Log.error(memberResolveFailure(ref), e);
            return null; // NOSONAR null = undecided (BM failure), empty = decided absence
        }
    }

    /** The log line for a form-member address that could not be decided. */
    private static String memberResolveFailure(FormElementWriter.FormMemberRef ref)
    {
        return "Failed to resolve the form member " + ref.formPath + "." + ref.kindToken + "." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ref.name;
    }

    /**
     * Decides ONE form-member probe on the open form content model: the scoping spellings when it
     * exists, an empty list when it does not.
     *
     * @param formModel the editable form content model (transaction-bound)
     * @param member the deferred member probe
     * @return the scoping spellings, or an empty list when the address addresses nothing
     */
    static List<String> memberScopeSpellings(EObject formModel, DeferredMember member)
    {
        FormElementWriter.FormMemberRef ref = member.ref;
        if (!FormKindTokens.isHandlerToken(ref.kindToken))
        {
            return addressesTheRequestedKind(
                FormMemberLookup.resolveFormMember(formModel, ref), ref.kindToken)
                    ? scopedByOwningForm(member, Collections.singletonList(member.probeFqn))
                    : Collections.<String> emptyList();
        }
        EObject container = FormHandlerWriter.resolveHandlerContainer(formModel, ref);
        if (container == null)
        {
            return Collections.emptyList();
        }
        // The OWNER's kind token is part of an item-level handler address. Command is a legal owner
        // and is routed by kind already (resolveHandlerContainer), so it passes this check too.
        if (ref.isItemLevel() && !addressesTheRequestedKind(container, ref.itemKindToken))
        {
            return Collections.emptyList();
        }
        EObject handler = FormEventBinding.findFormHandler(container, ref.name);
        if (handler == null)
        {
            return Collections.emptyList();
        }
        return scopedByOwningForm(member, handlerScopeSpellings(member.probeFqn,
            FormEventBinding.handlerEventSpellings(container, handler)));
    }

    /**
     * Whether {@code element} really is of the kind {@code kindToken} names - the EXACT filter's
     * stricter reading of {@link FormMemberKinds#matchesKindToken}.
     *
     * <p>The shared predicate accepts ANY requested kind for an element whose class carries no
     * addressable kind token, so that such elements stay reachable for the write tools. For an ITEM
     * kind that is a hole: {@code findFormItem} finds a form's root {@code AutoCommandBar} by name,
     * and {@code ...Button.FormCommandBar} was therefore reported as a resolved address - the scan
     * then filtered by a kind segment no location carries, handing back a clean report for an
     * address that does not exist. So an item kind must match EXACTLY here.</p>
     *
     * <p>{@code Attribute} and {@code Command} keep the lenient reading on purpose: they are not
     * item kinds at all. {@link FormMemberLookup#resolveFormMember} routes them into their own
     * containment ({@code FormAttribute} / {@code FormCommand}), whose classes carry no item kind
     * either - demanding one would make every attribute and command address unresolvable.</p>
     *
     * <p>Scoped to this tool deliberately: what a tokenless class SHOULD answer to in general (and
     * how {@code AutoCommandBar} / {@code ContextMenu} / {@code ExtendedTooltip} stay addressable
     * for delete/modify) is being settled in issue #343, which reworks the shared resolver. Fixing
     * it here too would give one question two different answers.</p>
     *
     * @param element the resolved element (may be {@code null})
     * @param kindToken the kind token the caller addressed it with
     * @return {@code true} when the element answers to that kind
     */
    private static boolean addressesTheRequestedKind(EObject element, String kindToken)
    {
        // ONE question, asked in ONE place. This used to split: Attribute / Command went to
        // matchesKindToken (which accepted any token for a class carrying no ITEM kind) and everything
        // else to a strict comparison, because the shared predicate could not classify the
        // attribute / command containments. Since issue #343 it can - and the resolvers refuse a
        // foreign kind themselves - so the exact filter and the write tools now share one verdict
        // instead of two that could drift.
        return FormMemberKinds.matchesKindToken(element, kindToken);
    }

    /**
     * Adds the OWNING FORM to a resolved member's scan scope - the node EDT really reports the
     * problem on.
     *
     * <p>A form's markers are indexed on the form CONTENT object, whose presentation is
     * {@code <formPath>.Form}; nothing below it ever appears there. Verified live on EDT 2026.1: a
     * form item bound to a missing handler procedure produces a {@code form-legacy-check-event-handler}
     * marker located at {@code Catalog.Catalog.Form.ItemForm.Form}, with no trace of the item. So a
     * member address scoped by the member alone matches nothing, and the caller gets
     * {@code objectsResolved} next to "# No Errors Found" - a false all-clear on an element that
     * demonstrably has a problem. The form path is a PREFIX of that presentation, so adding it
     * selects the form's problems (see {@link ProjectAddressLookup#markerOwnerFqn} for the same rule elsewhere).</p>
     *
     * <p>The prefix is cut off the PROBED address, not taken from
     * {@link FormElementWriter.FormMemberRef#formPath}: that field is normalized to the
     * {@code Type.Object.forms.FormName} shape {@code resolveMdForm} needs (plural, lowercase), while
     * a marker renders the singular {@code Form} - and the bilingual expansion would faithfully keep
     * the plural, matching nothing. How many segments to cut is taken from
     * {@link FormElementWriter.FormMemberRef#tailSegments}, i.e. from the shape {@code parse} actually
     * recognized, not re-derived here: reading it off {@code isItemLevel()} answered 2 for an
     * attribute COLUMN, whose tail is 4 ({@code Attribute.Rows.Column.Price}), so the scope became
     * the ATTRIBUTE instead of the form. Since EDT publishes a form member's markers on the content
     * FORM, that scope matches nothing and the caller gets a false "No Errors Found" - the very
     * failure issue #312 exists to prevent (issue #295 review).</p>
     *
     * @param member the deferred member probe (its {@code probeFqn} carries the caller's own tokens)
     * @param spellings the member's own scoping spellings
     * @return the spellings plus the owning form path, without duplicates
     */
    private static List<String> scopedByOwningForm(DeferredMember member, List<String> spellings)
    {
        List<String> scoped = new ArrayList<>(spellings);
        String[] parts = member.probeFqn.split("\\."); //$NON-NLS-1$
        int tail = member.ref.tailSegments;
        if (member.scoping == AddressLookup.Scoping.MARKER_OWNER && parts.length > tail)
        {
            String formPrefix = String.join(".", //$NON-NLS-1$
                Arrays.copyOfRange(parts, 0, parts.length - tail));
            if (!scoped.contains(formPrefix))
            {
                scoped.add(formPrefix);
            }
        }
        return scoped;
    }

    /**
     * The scan-scoping spellings of a resolved handler address: the probe as written PLUS the same
     * address with the leaf replaced by each spelling the matched event really carries.
     *
     * <p>{@link FormEventBinding#findFormHandler} accepts the English and the Russian event name
     * alike, while a marker location renders ONE of them; scoping by the caller's spelling alone
     * would filter out every problem on the very handler that was just proven to exist. The leaf
     * spellings come from {@link FormEventBinding#handlerEventSpellings}, which covers a form
     * COMMAND's fixed {@code Action} leaf as well as an ordinary element's bound event.</p>
     *
     * @param probeFqn the probed address (its last segment is the event as the caller wrote it)
     * @param eventNames the leaf spellings the matched handler is addressable by
     * @return the spellings, in order, without duplicates
     */
    private static List<String> handlerScopeSpellings(String probeFqn, List<String> eventNames)
    {
        List<String> spellings = new ArrayList<>();
        spellings.add(probeFqn);
        int lastDot = probeFqn.lastIndexOf('.');
        if (lastDot > 0)
        {
            String prefix = probeFqn.substring(0, lastDot + 1);
            for (String eventName : eventNames)
            {
                String spelling = prefix + eventName;
                if (!spellings.contains(spelling))
                {
                    spellings.add(spelling);
                }
            }
        }
        return spellings;
    }
}
