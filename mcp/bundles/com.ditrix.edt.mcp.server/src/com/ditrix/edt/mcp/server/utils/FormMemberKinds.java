/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

/** Classifies model elements by their addressable kind, including inherited classifiers. */
public final class FormMemberKinds
{
    private FormMemberKinds()
    {
    }

    private static final String ECLASS_FORM_ATTRIBUTE_COLUMN = "FormAttributeColumn"; //$NON-NLS-1$
    /** The concrete form-attribute EClass (the base is not exposed by every model). */
    private static final String ECLASS_FORM_ATTRIBUTE = "FormAttribute"; //$NON-NLS-1$
    /** The ABSTRACT base of every group-like form item ({@code FormGroup} / {@code AutoCommandBar} /
     * {@code ContextMenu} / the two actions panels) - what the {@code Group} kind token denotes. */
    private static final String ECLASS_GROUP_BASE = "Group"; //$NON-NLS-1$

    /**
     * Whether {@code element} really is of the KIND that {@code kindToken} names.
     *
     * <p>The item lookup behind a form address finds an item by NAME alone, so without this check a
     * foreign kind ({@code Button.} for a FIELD) or a misspelt one ({@code Fielld.}) passes as
     * resolved. Used by {@link FormMemberLookup#resolveFormMember} for the leaf and by
     * {@link FormHandlerWriter#resolveHandlerContainer} for the OWNER of an item-level handler address
     * ({@code ...Form.F.Button.Price.Handler.OnChange}).</p>
     *
     * @param element the resolved form element, may be {@code null}
     * @param kindToken the kind token the address named, may be {@code null}
     * @return {@code true} only when the element's EClass denotes exactly the named kind (see
     *     {@link FormMemberKinds#addressableKindOf}); {@code false} for a wrong or unrecognized token, and for an
     *     EClass no token denotes at all
     */
    public static boolean matchesKindToken(EObject element, String kindToken)
    {
        if (element == null)
        {
            return false;
        }
        Kind requested = FormKindTokens.kindForToken(kindToken);
        if (requested == null)
        {
            // An unrecognized kind token addresses nothing: it cannot be the kind of anything.
            return false;
        }
        // An EClass NO token denotes matches NO token either. Accepting "any recognized token" for it
        // looked like a harmless way to keep such an element reachable, but a token that addresses an
        // element it does not describe is the whole defect of issue #343: it let
        // '...Button.<a table Addition>' through to EcoreUtil.remove, deleting an element under a kind
        // it plainly is not. Reachability is not worth a destructive wrong-kind address.
        return addressableKindOf(element.eClass()) == requested;
    }

    /**
     * The {@link Kind} whose token addresses an element of this form-model EClass, or {@code null} for
     * an EClass no kind token denotes. Distinct from {@link FormItemPlacement#kindForEClass}, which is deliberately
     * limited to the kinds that carry PLACEMENT rules.
     *
     * <p>A kind token denotes an EClass and addresses that EClass AND its subclasses - which is what
     * gives the designer's own children a supported address without a token of their own. The
     * {@code FormItem} hierarchy of the form model (identical on 2025.2 and 2026.1) is:</p>
     * <pre>
     * FormItem
     *   Group (abstract)    -&gt; FormGroup, ContextMenu, AutoCommandBar,
     *                          SelectedItemsActionsPanel, RowActionsPanel  =&gt; token Group
     *   DataItem (abstract) -&gt; Button                                      =&gt; token Button
     *                          FormField                                   =&gt; token Field
     *                          Table                                       =&gt; token Table
     *   Decoration          -&gt; Decoration, ExtendedTooltip                 =&gt; token Decoration
     *   Addition                                                           =&gt; NO token
     * AbstractFormAttribute -&gt; FormAttribute                               =&gt; token Attribute
     *                          FormAttributeColumn                         =&gt; token Column
     * </pre>
     * <p>{@code DataItem} is deliberately NOT used: three different tokens denote its subclasses, so
     * widening to it would let {@code Button.} address a FIELD again - the very bug of issue #343.
     * {@code Group} and {@code Decoration} are each denoted by exactly one token, so every element
     * under them has ONE supported address: {@code ...Group.FormCommandBar} for an auto command bar,
     * {@code ...Decoration.PriceExtendedTooltip} for an extended tooltip.</p>
     *
     * <p>{@code Addition} (a table's search-string / view-status / search-control addition) is the one
     * class no token denotes: it inherits from {@code FormItem} directly, and the platform gives it its
     * own base type too ({@code FormItemAddition}, see {@link FormPlatformTypes#PLATFORM_TYPE_BY_ECLASS}). No FQN
     * addresses it: {@link #matchesKindToken} matches a tokenless class against NO token. Accepting
     * any recognized one to keep it reachable was the same defect one level down - it let
     * {@code ...Button.<addition>} through to the delete path. An addition is created and removed
     * with its table, so nothing needs to address it on its own.</p>
     *
     * <p>ORDERING MATTERS, and one pair is load-bearing: {@code FormAttributeColumn} INHERITS
     * {@code AbstractFormAttribute}, so the COLUMN arm has to be asked FIRST or a column classifies
     * as an ATTRIBUTE and an existing {@code ...Attribute.T.Column.C} reads as unresolved (issue
     * #295). Same rule as the {@code Group} base above: most specific first.</p>
     *
     * @param eClass the EClass of a resolved form element, may be {@code null}
     * @return the addressing kind, or {@code null} when no kind token denotes this EClass
     */
    public static Kind addressableKind(EObject element)
    {
        return element == null ? null : addressableKindOf(element.eClass());
    }

    static Kind addressableKindOf(EClass eClass)
    {
        if (eClass == null)
        {
            return null;
        }
        if (isOrInherits(eClass, ELEM_BUTTON))
        {
            return Kind.BUTTON;
        }
        if (isOrInherits(eClass, ECLASS_FORM_FIELD))
        {
            return Kind.FIELD;
        }
        if (isOrInherits(eClass, ECLASS_TABLE))
        {
            return Kind.TABLE;
        }
        if (isOrInherits(eClass, ECLASS_DECORATION))
        {
            return Kind.DECORATION;
        }
        // The abstract Group base first, so every group-like designer child maps to the SAME token as
        // the FormGroup the writer creates; the concrete class is the fallback for a model that does
        // not expose the base.
        if (isOrInherits(eClass, ECLASS_GROUP_BASE) || isOrInherits(eClass, ECLASS_FORM_GROUP))
        {
            return Kind.GROUP;
        }
        return nonVisualKind(eClass);
    }

    private static Kind nonVisualKind(EClass eClass)
    {
        // The two NON-item members. They are not in the items tree - the resolvers reach them through
        // their own containment and never ask this - but a caller holding an already-resolved member
        // does ask (the marker filter's exact check), and answering "no kind" for a FormCommand would
        // make a correct '...Command.Print' address look unresolved.
        if (isOrInherits(eClass, ECLASS_FORM_COMMAND))
        {
            return Kind.COMMAND;
        }
        if (isOrInherits(eClass, ECLASS_FORM_PARAMETER))
        {
            return Kind.PARAMETER;
        }
        // A COLUMN is a DATA member and IS addressable ('...Attribute.T.Column.C', issue #295).
        // It MUST be asked before the attribute base it inherits: classify it as ATTRIBUTE and an
        // existing column reads as unresolved. Most specific first - the same rule as the Group base.
        if (isOrInherits(eClass, ECLASS_FORM_ATTRIBUTE_COLUMN))
        {
            return Kind.COLUMN;
        }
        if (isOrInherits(eClass, ECLASS_ABSTRACT_FORM_ATTRIBUTE)
            || isOrInherits(eClass, ECLASS_FORM_ATTRIBUTE))
        {
            return Kind.ATTRIBUTE;
        }
        return null;
    }

    /**
     * Whether {@code eClass} IS the named form EClass or inherits from it. Matched by NAME so this
     * stays reflective (no compile dependency on {@code com._1c.g5.v8.dt.form.model}).
     */
    static boolean isOrInherits(EClass eClass, String eClassName)
    {
        if (eClassName.equals(eClass.getName()))
        {
            return true;
        }
        for (EClass superType : eClass.getEAllSuperTypes())
        {
            if (eClassName.equals(superType.getName()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code member} - the element {@link FormMemberLookup#resolveFormMember} returned for {@code ref} -
     * really is of the KIND the FQN asked for. The ref-level form of {@link #matchesKindToken}, and
     * the SAME verdict: there is one strict answer to "does this address name this element", shared
     * by the write tools and by the exact marker filter.
     *
     * <p>Since issue #343 {@link FormMemberLookup#resolveFormMember} applies this check ITSELF - a foreign kind
     * ({@code ...Form.F.Button.Price} for the FIELD {@code Price}) and an unrecognized one
     * ({@code Fielld.Price}) resolve to {@code null} rather than to whatever bears the name. Asking
     * again here is therefore a re-statement, not a second gate: it is kept for a caller that holds
     * an already-resolved member and a ref, and must decide without re-resolving.</p>
     *
     * @param member the resolved member, may be {@code null}
     * @param ref the parsed member reference {@code member} was resolved from, may be {@code null}
     * @return {@code true} only when the member exists and its EClass denotes exactly the requested
     *     kind (see {@link FormMemberKinds#addressableKindOf}: a token denotes an EClass and addresses its
     *     subclasses, so an {@code AutoCommandBar} answers to {@code Group}); {@code false} for a
     *     wrong or unrecognized kind token, and for a class no token denotes at all
     */
    public static boolean matchesRequestedKind(EObject member, FormMemberRef ref)
    {
        return ref != null && matchesKindToken(member, ref.kindToken);
    }
}
