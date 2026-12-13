/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormEventCatalog.AvailableEvent;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.version.Version;

/** Verifies proposed replacement addresses against the actual form and available events. */
final class FormAddressCorrection
{
    private FormAddressCorrection()
    {
    }

    /**
     * The corrected address to quote back - and it must RESOLVE, not merely carry the right kind. A
     * form COMMAND owns exactly one handler slot, its Action, so retargeting only the kind of
     * {@code ...Button.Refresh.Handler.OnChange} would hand back {@code ...Command.Refresh.Handler.
     * OnChange}, which {@link FormEventBinding#findFormHandler} rejects for a command. The event leaf is corrected
     * with it.
     */
    static String retargetedCandidate(String normFqn, String kindToken, // NOSONAR signature is inherent: the address, the pair to replace, the position and the actual kind all vary independently
        String name, String correct, boolean ownerPosition, Kind actual)
    {
        String retargeted = FormAddressAdvice.retargetKindSegment(normFqn, kindToken, name, correct, ownerPosition);
        if (retargeted == null)
        {
            // The FQN did not carry the pair where its shape says it must, so there is NO whole
            // address to correct. Returning a '<Kind>.<Name>' tail here would be worse than nothing:
            // parse() rejects it, and the Action rewrite below would mistake the element NAME for an
            // event leaf. The caller names the kind instead of quoting a fake address.
            return null;
        }
        String corrected = retargeted;
        if (ownerPosition && actual == Kind.COMMAND)
        {
            int lastDot = retargeted.lastIndexOf('.');
            corrected = lastDot < 0 ? retargeted
                : retargeted.substring(0, lastDot + 1) + COMMAND_ACTION_EVENT;
        }
        return corrected;
    }

    /**
     * The candidate address, or {@code null} when this writer would NOT act on it. Asking
     * {@code parse()} alone answers "does the string parse", not "will the address work" - and the
     * addresses we hand out are COMBINATIONS, where only the second question matters. Both branches
     * put it to the same code that would judge the retried call.
     */
    static String acceptedAddress(EObject formModel, String candidate, boolean ownerPosition,
        Version version)
    {
        return ownerPosition ? correctedHandlerAddress(formModel, candidate, version)
            : addressOfResolvedMember(formModel, candidate);
    }

    /** The corrected MEMBER address, or {@code null} when it would not resolve to a member. */
    private static String addressOfResolvedMember(EObject formModel, String corrected)
    {
        FormMemberRef ref = FormMemberAddress.parse(corrected);
        return ref == null || FormMemberLookup.resolveFormMember(formModel, ref) == null ? null : corrected;
    }

    /**
     * The corrected HANDLER address, or {@code null} when the retried call would still fail. The
     * owner must resolve, and the event leaf must fit that owner: {@link FormEventBinding#findFormHandler} gives a
     * form COMMAND a single {@code Action} slot and every other container its {@code handlers}
     * feature, so {@code Action} belongs to a command and to nothing else. Correcting only the OWNER
     * kind of {@code ...Command.Price.Handler.Action} (where {@code Price} is a FIELD) would hand
     * back {@code ...Field.Price.Handler.Action} - right about the kind, impossible about the event.
     */
    private static String correctedHandlerAddress(EObject formModel, String corrected,
        Version version)
    {
        FormMemberRef ref = FormMemberAddress.parse(corrected);
        EObject owner = ref == null ? null : FormHandlerWriter.resolveHandlerContainer(formModel, ref);
        return owner != null && ownerAcceptsHandlerLeaf(owner, ref.name, version) ? corrected : null;
    }

    /**
     * Whether {@code owner} would really accept a handler addressed at {@code leaf} - asked of the
     * MODEL, mirroring {@link FormHandlerWriter#createHandler}'s own acceptance, so a suggested address cannot promise
     * what the retried call will refuse.
     *
     * <p>The two branches are chosen STRUCTURALLY, not from a list of names. A container that carries
     * a {@code handlers} COLLECTION takes the events its platform type publishes - so the question is
     * put to {@link FormEventCatalog#availableEvents}, exactly as {@code createHandler} puts it, and whatever the
     * platform says is the answer. A container without that collection carries a single, anonymous
     * handler slot instead (a form command's {@code action} containment); the MODEL gives that slot no
     * event name, so an FQN has to spell it with the action token. That one name is the spelling of a
     * model slot - the same one {@code createCommandAction} accepts - not a membership test against a
     * remembered list of events.</p>
     *
     * @param owner the resolved handler container
     * @param leaf the event name the address ends with
     * @param version the platform version whose type publishes the events; {@code null} makes the
     *     events unknowable, and an unknowable event is not advertised
     * @return {@code true} only when this owner really takes a handler for this leaf
     */
    private static boolean ownerAcceptsHandlerLeaf(EObject owner, String leaf, Version version)
    {
        if (!FormHandlerContainers.bindsHandlers(owner))
        {
            return owner.eClass().getEStructuralFeature(FEATURE_ACTION) != null && FormCommandAction.isActionToken(leaf);
        }
        for (AvailableEvent candidate : FormEventCatalog.availableEvents(owner, version).events())
        {
            EObject event = candidate.event;
            if (leaf.equalsIgnoreCase(FormEventCatalog.eventNameOf(event, false))
                || leaf.equalsIgnoreCase(FormEventCatalog.eventNameOf(event, true)))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The clause that replaces a corrected address when there is none to quote: it must say something
     * TRUE about why. The only statically decidable mismatch is the {@code Action} leaf, which is a
     * form command's own event and which no other kind of element carries.
     */
    static String noAddressReason(boolean leafRefused, String correct)
    {
        return leafRefused
            ? ", and with an event that kind carries - the one in this address is not among " //$NON-NLS-1$
                + "the events a " + correct + " publishes." //$NON-NLS-1$
            : "."; //$NON-NLS-1$
    }
}
