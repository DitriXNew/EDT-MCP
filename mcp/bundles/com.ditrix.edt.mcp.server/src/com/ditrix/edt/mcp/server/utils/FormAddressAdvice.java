/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.version.Version;

/** Explains missing members and kind mismatches using the resolved form namespace. */
public final class FormAddressAdvice
{
    private FormAddressAdvice()
    {
    }

    /** Ref-aware advice keeps an additional-column miss within its own namespace. */
    public static String kindMismatchAdvice(EObject formModel, FormMemberRef ref, String normFqn)
    {
        return ref.isAdditionalColumn() ? FormColumnLookup.additionalColumnAdvice(formModel, ref)
            : kindMismatchAdvice(formModel, ref.kindToken, ref.name, normFqn);
    }

    /**
     * The actionable tail for an address that {@link FormMemberLookup#resolveFormMember} /
     * {@link FormHandlerWriter#resolveHandlerContainer} refused: when the form DOES hold a member of that name under a
     * different kind, it names the kind the element actually has and spells the corrected address, so
     * "not found" cannot read as a lie about an element the caller can see in
     * {@code get_metadata_details}. Falls back to naming the unrecognized kind token. Call on the
     * tx-bound form model (it re-reads the model).
     *
     * @param formModel the tx-bound form content model
     * @param kindToken the kind token the address named
     * @param name the member name the address named
     * @param normFqn the whole normalized FQN, used to spell the corrected address; when {@code null}
     *     (or when its segments do not carry the pair) only the {@code Kind.Name} tail is spelled
     * @return the tail to append to the "not found" message, starting with a separator, or an EMPTY
     *     string when there is nothing to add (no same-named member, or the token is fine)
     */
    public static String kindMismatchAdvice(EObject formModel, String kindToken, String name,
        String normFqn)
    {
        return kindMismatchAdvice(formModel, kindToken, name, normFqn, false, null);
    }

    /**
     * The same advice for the OWNER segment of an ITEM-LEVEL handler address
     * ({@code ...Form.F.<ItemKind>.<Item>.Handler.<Event>}): it retargets the OWNER pair, not the
     * leaf, and never suggests {@code Attribute} - a handler attaches to a form ITEM or a form
     * COMMAND, so pointing at an attribute would hand back an address that cannot resolve either.
     *
     * @param formModel the tx-bound form content model
     * @param ref the parsed handler reference (its {@code itemKindToken} / {@code itemName} are used)
     * @param normFqn the whole normalized FQN
     * @param version the platform version whose type publishes an element's events: a corrected
     *     address is quoted only when the corrected OWNER really accepts the address's event, and
     *     only the platform can answer that
     * @return the tail to append, or an EMPTY string when there is nothing to add
     */
    public static String handlerOwnerKindMismatchAdvice(EObject formModel, FormMemberRef ref,
        String normFqn, Version version)
    {
        if (ref == null || !ref.isItemLevel())
        {
            return ""; //$NON-NLS-1$
        }
        return kindMismatchAdvice(formModel, ref.itemKindToken, ref.itemName, normFqn, true, version);
    }

    static String kindMismatchAdvice(EObject formModel, String kindToken, String name, // NOSONAR signature is inherent: the model, the pair to judge, the whole address, the position and the platform version all vary independently
        String normFqn, boolean ownerPosition, Version version)
    {
        Kind requested = FormKindTokens.kindForToken(kindToken);
        // The member the caller NAMED wins over the first namespace that happens to hold the
        // name. Attributes, commands and parameters have INDEPENDENT namespaces, so one name can
        // denote two members; answering about the other one is a true sentence about the wrong
        // thing ('...Parameter.Rows.Handler.X' explained the ATTRIBUTE Rows). Only these three are
        // asked - the visual kinds share the one item tree, where actualKindOf is already exact.
        Kind named = FormAddressKinds.ownNamespaceMemberOf(formModel, requested, name) == null ? null : requested;
        Kind actual = named != null ? named : FormAddressKinds.actualKindOf(formModel, name);
        String error = ownerError(actual, ownerPosition);
        if (error != null)
        {
            return error;
        }
        EObject tokenless = actual == null ? FormMemberLookup.findFormItem(formModel, name) : null;
        if (tokenless != null)
        {
            return tokenlessAdvice(tokenless);
        }
        if (actual != null && actual != requested)
        {
            return correctedAddress(formModel, actual, normFqn, kindToken, name, ownerPosition, version);
        }
        if (requested == null)
        {
            return " - '" + kindToken + "' is not a form element kind. Use one of: Attribute / " //$NON-NLS-1$ //$NON-NLS-2$
                + "Command / Parameter / Field / Button / Group / Decoration / Table."; //$NON-NLS-1$
        }
        return ""; //$NON-NLS-1$
    }

    private static String tokenlessAdvice(EObject tokenless)
    {
        // The element exists but NO kind token denotes its class. Naming a token here would be
        // inventing one; name the CLASS instead, from the model, so a form-model class added by a
        // later platform version is described as itself rather than as a table addition.
        String eClassName = tokenless.eClass().getName();
        String what = ECLASS_ADDITION.equals(eClassName)
            ? "a table addition (search string / view status / search control), which is created " //$NON-NLS-1$
                + "and removed together with its table" //$NON-NLS-1$
            : "a " + eClassName; //$NON-NLS-1$
        return " - there IS an element with this name, but it is " + what //$NON-NLS-1$
            + ", and no kind token addresses it."; //$NON-NLS-1$
    }

    private static String correctedAddress(EObject formModel, Kind actual, String normFqn, String kindToken,
        String name, boolean ownerPosition, Version version)
    {
        String correct = FormAddressKinds.englishTokenOf(actual);
        String candidate =
            FormAddressCorrection.retargetedCandidate(normFqn, kindToken, name, correct, ownerPosition, actual);
        String corrected = candidate == null ? null
            : FormAddressCorrection.acceptedAddress(formModel, candidate, ownerPosition, version);
        // Quote a whole address ONLY when this writer would really act on it. A candidate that
        // existed and was refused was refused by the OWNER, over its event - say that, without
        // naming any event: which events an element carries is the platform's answer, not ours.
        return " - there IS an element with this name, but it is " //$NON-NLS-1$
            + (actual == Kind.ATTRIBUTE ? "an " : "a ") + correct //$NON-NLS-1$ //$NON-NLS-2$
            + (corrected == null
                ? ". Address it with the '" + correct + "' kind" //$NON-NLS-1$ //$NON-NLS-2$
                    + FormAddressCorrection.noAddressReason(candidate != null && ownerPosition, correct)
                : ". Use '" + corrected + "'."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String ownerError(Kind actual, boolean ownerPosition)
    {
        if (actual == Kind.ATTRIBUTE && ownerPosition)
        {
            // Honest, and NOT a corrected address: an attribute has no handlers containment, so
            // '...Attribute.<name>.Handler.<event>' would be just as unresolvable.
            return " - there IS a form ATTRIBUTE with this name, but an event handler attaches to a " //$NON-NLS-1$
                + "form ITEM or a form COMMAND, never to an attribute."; //$NON-NLS-1$
        }
        if (actual == Kind.PARAMETER && ownerPosition)
        {
            // Same shape, same honesty: a FormParameter has name / valueType / keyParameter /
            // comment and no handlers containment at all. Without this the owner lookup falls
            // through to the ITEMS tree and reports an existing parameter as a missing item
            // (issue #396 review).
            return " - there IS a form PARAMETER with this name, but an event handler attaches " //$NON-NLS-1$
                + "to a form ITEM or a form COMMAND; a parameter carries no events."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The FQN with its {@code <kindToken>.<name>} pair re-spelled to {@code <correct>.<name>} - the
     * corrected address to quote back. The pair's position is DERIVED from the address shape, never
     * searched for: the LEAF pair is the last two segments, the OWNER pair of an item-level handler
     * address ({@code ...Button.Price.Handler.OnChange}) the two before {@code Handler.<Event>}. A
     * search would pick the wrong pair whenever the same {@code Kind.Name} spelling occurs twice in
     * one FQN (an item named after an event).
     *
     * @return the whole corrected FQN, or {@code null} when the FQN is absent or does not carry the
     *     pair where the shape says it must - the caller then quotes the {@code <correct>.<name>} tail
     *     instead of treating a partial string as an address
     */
    static String retargetKindSegment(String normFqn, String kindToken, String name,
        String correct, boolean ownerPosition)
    {
        if (normFqn == null || kindToken == null || name == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        int kindAt = p.length - (ownerPosition ? 4 : 2);
        if (kindAt < 0 || !kindToken.equalsIgnoreCase(p[kindAt]) || !name.equalsIgnoreCase(p[kindAt + 1]))
        {
            return null;
        }
        p[kindAt] = correct;
        return String.join(".", p); //$NON-NLS-1$
    }
}
