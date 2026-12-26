/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormObjectRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;

import java.util.Arrays;

/** Parses form and member addresses, including nested owners and table columns. */
public final class FormMemberAddress
{
    private FormMemberAddress()
    {
    }

    /**
     * Parses a form-member FQN into its form path + leaf kind/name, or returns {@code null} when the
     * FQN does not address a form member. The recognized shapes are:
     * <ul>
     *   <li>{@code Type.Object.Form.FormName.Kind.Name} (form-level member/handler; the {@code Form}
     *       token may be {@code Form}/{@code Forms}/{@code Форма}/{@code Формы})</li>
     *   <li>{@code CommonForm.FormName.Kind.Name} (a CommonForm IS a form)</li>
     *   <li>{@code Type.Object.Form.FormName.ItemKind.ItemName.Handler.Event} (an event handler on a
     *       form ITEM) and its {@code CommonForm.FormName.ItemKind.ItemName.Handler.Event} variant</li>
     *   <li>{@code Type.Object.Form.FormName.Attribute.AttrName.Column.ColumnName} (a COLUMN of a
     *       collection-typed form attribute) and its {@code CommonForm.} variant - issue #295</li>
     *   <li>{@code ...Form.F.Attribute.Object.Column.Table.Name}: an additional column, every segment
     *       between {@code Column} and the name being its table path ({@code ...Column.Sub.Deep.Name}
     *       for a nested one), also supported on CommonForm</li>
     * </ul>
     * The form-element kind tokens are NOT confused with the mdclass member tokens because a mdclass
     * member FQN never carries a form token at position 2 nor starts with {@code CommonForm} followed
     * by a kind pair.
     */
    public static FormMemberRef parse(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        FormAddress address = FormAddress.ofPrefix(normFqn, 2);
        if (address == null)
        {
            return null;
        }
        String formPath = address.formPath();
        int rem = address.partCount; // index where the kind/name remainder begins
        int tail = p.length - rem;
        if (tail == 2)
        {
            // Form-level member or handler: Kind.Name.
            return new FormMemberRef(formPath, p[rem], p[rem + 1], null, null, tail);
        }
        if (tail == 4 && FormKindTokens.isHandlerToken(p[rem + 2]))
        {
            // Item-level handler: ItemKind.ItemName.Handler.Event.
            return new FormMemberRef(formPath, p[rem + 2], p[rem + 3], p[rem], p[rem + 1], tail);
        }
        return parseColumn(formPath, p, rem, tail);
    }

    private static FormMemberRef parseColumn(String formPath, String[] p, int rem, int tail)
    {
        if (tail >= 5 && FormKindTokens.isColumnToken(p[rem + 2]) && FormKindTokens.kindForToken(p[rem]) == Kind.ATTRIBUTE)
        {
            // Additional column: Attribute.AttrName.Column.<Table>...<Table>.ColumnName. Every segment
            // between Column and the name is the table path, so a nested entry (Rows.Sub.Deep) is
            // addressable too; the tail length alone tells it from a collection column (tail 4).
            return new FormMemberRef(formPath, p[rem + 2], p[p.length - 1], null, null,
                new FormMemberRef.ColumnOwner(p[rem + 1], Arrays.asList(p).subList(rem + 3, p.length - 1)), tail);
        }
        if (tail == 4 && FormKindTokens.isColumnToken(p[rem + 2]) && FormKindTokens.kindForToken(p[rem]) == Kind.ATTRIBUTE)
        {
            // Attribute column: Attribute.AttrName.Column.ColumnName (issue #295). Only an ATTRIBUTE
            // owns columns - a Field/Table column is part of the ITEM tree and is addressed as an item.
            return new FormMemberRef(formPath, p[rem + 2], p[rem + 3], null, null,
                new FormMemberRef.ColumnOwner(p[rem + 1], null), tail);
        }
        return null;
    }

    /**
     * Whether every KIND token in {@code ref} names a form element kind this writer really
     * addresses - the STRICT question, as opposed to what {@link #parse} accepts.
     *
     * <p>{@code parse} is lenient about the leaf on purpose: it accepts any {@code Kind.Name} tail so
     * a caller holds a parsed shape to report on. A caller deciding whether an address could name
     * ANYTHING in ANY configuration needs the strict question instead - {@code Form.ItemForm.Fielld.
     * Code} parses, but {@code Fielld} is a kind nothing has, so no model needs to be read to answer.
     * Asking here keeps the strictness in the class that OWNS the kind catalogue, so a new kind is
     * accepted by both questions at once.</p>
     *
     * @param ref a parsed form-member reference, or {@code null}
     * @return {@code true} when the leaf kind - and, for an item-level handler, the owning item's
     *     kind too - is recognized
     */
    public static boolean addressesKnownKinds(FormMemberRef ref)
    {
        if (ref == null)
        {
            return false;
        }
        boolean leafKnown = FormKindTokens.kindForToken(ref.kindToken) != null || FormKindTokens.isHandlerToken(ref.kindToken);
        return ref.isItemLevel() ? leafKnown && FormKindTokens.kindForToken(ref.itemKindToken) != null : leafKnown;
    }

    /**
     * The refusal of an address whose kinds are not all known ({@link #addressesKnownKinds}).
     *
     * @param ref the parsed form-member reference
     * @param normFqn the address
     * @return the message naming the unknown kind token
     */
    public static String unsupportedKind(FormMemberRef ref, String normFqn)
    {
        boolean owner = ref.isItemLevel() && FormKindTokens.kindForToken(ref.itemKindToken) == null;
        return "Unsupported form element kind '" + (owner ? ref.itemKindToken : ref.kindToken) + "' in '" //$NON-NLS-1$ //$NON-NLS-2$
            + normFqn + "'. Supported form kinds: Attribute, Command, Parameter, Group, " //$NON-NLS-1$
            + "Decoration, Field, Button, Table, Column ('...Attribute.AttrName.Column.ColName' " //$NON-NLS-1$
            + "or '...Attribute.AttrName.Column.TabularSection.ColName') and Handler for events."; //$NON-NLS-1$
    }

    /**
     * Builds the canonical owned-form path {@code Type.Object.forms.FormName} — THE shape
     * {@code FormStructureReader.resolveMdForm} / {@code MetadataPathResolver} expect. Single
     * owner of the literal so the parse helpers here and external callers (e.g. the delete
     * tool's form-object branch) cannot drift apart on the {@code .forms.} segment.
     *
     * @param ownerType the owner's TYPE token (e.g. {@code Catalog})
     * @param ownerName the owner object's name
     * @param formName the owned form's name
     * @return the {@code Type.Object.forms.FormName} path
     */
    public static String formPathOf(String ownerType, String ownerName, String formName)
    {
        return ownerType + "." + ownerName + ".forms." + formName; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Whether {@code token} is a recognized FORM segment of an FQN / form path:
     * {@code Form} / {@code Forms} and their Russian equivalents (singular / plural), case-insensitive.
     * This is THE form-token predicate - every consumer that parses a form path (this writer,
     * {@link MetadataPathResolver}) must share it so a form addressed one way (e.g. created via
     * {@code Catalog.X.Form.Y}) stays addressable everywhere (screenshot / layout snapshot).
     */
    public static boolean isFormToken(String token)
    {
        return isNestedKind(token, "Form"); //$NON-NLS-1$
    }

    /**
     * Whether {@code token} is any spelling the shared alias catalogue publishes for the nested kind
     * whose canonical English name is {@code canonicalEnglish}.
     *
     * <p>THE anti-drift seam for the structural tokens an exact address is parsed with. Each of
     * these predicates used to carry its own list of literals, and the object filter advertises the
     * catalogue - so every spelling the catalogue gained and a predicate did not became an address
     * we document and then refuse: the element resolves by name, the KIND check rejects it, and a
     * node that plainly exists is reported missing. That happened for the visual kinds (plural
     * tokens) and then again for {@code Handler}, which is the same bug in the neighbouring token.
     * Reading the catalogue makes the two impossible to disagree.</p>
     *
     * @param token the FQN segment to test (may be {@code null})
     * @param canonicalEnglish the kind's canonical English spelling
     * @return {@code true} when the catalogue maps {@code token} to that kind
     */
    static boolean isNestedKind(String token, String canonicalEnglish)
    {
        return FormAddress.isKind(token, canonicalEnglish);
    }

    /**
     * If {@code normFqn} addresses a FORM ITSELF (not a member) - {@code Type.Object.Form(s).FormName}
     * (4 parts, form token at position 2) or {@code CommonForm.FormName} (2 parts) - returns the form
     * path normalized to the {@code Type.Object.forms.FormName} / {@code CommonForm.Name} shape that
     * {@code FormStructureReader.resolveMdForm} expects; otherwise {@code null}. Used to render a
     * form's structure from {@code get_metadata_details}.
     */
    public static String parseFormPath(String normFqn)
    {
        FormAddress address = FormAddress.ofFqn(normFqn);
        return address == null ? null : address.formPath();
    }

    /**
     * If {@code normFqn} addresses a FORM OBJECT to CREATE on a metadata object -
     * {@code Type.Object.Form(s).FormName} (exactly 4 parts, a form token at position 2) - returns the
     * parsed owner + form name; otherwise {@code null}. This is the create counterpart of
     * {@link #parse} (which addresses a form MEMBER, 6+ parts) and of {@link #parseFormPath} (which
     * resolves an EXISTING form for reading): a 4-part form FQN is neither a member nor a top object, so
     * it is handled by {@code create_metadata}'s dedicated form-object branch.
     * <p>
     * A {@code CommonForm.Name} (2 parts) is NOT returned here: a CommonForm IS a top object and is
     * created through the normal top-level create path.
     */
    public static FormObjectRef parseFormObjectCreate(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if (p.length == 4 && isFormToken(p[2]))
        {
            return new FormObjectRef(p[0], p[1], p[3]);
        }
        return null;
    }

    /**
     * If {@code normFqn} addresses a FORM OBJECT to CREATE on a NESTED object of an external data source -
     * {@code ExternalDataSource.E.Table.T.Form.F}, {@code ExternalDataSource.E.Cube.C.Form.F} (6 parts) or
     * {@code ExternalDataSource.E.Cube.C.DimensionTable.DT.Form.F} (8 parts), a form token second from the
     * end and the source token first (either language) - returns the parsed reference whose
     * {@link FormObjectRef#ownerFqn()} is the nested owner's address; otherwise {@code null}. Only the
     * SHAPE is judged here: whether the owner exists and is a Table, Cube or DimensionTable is decided
     * against the model by the create tool, so a wrong owner kind gets a precise refusal.
     * <p>
     * Kept apart from {@link #parseFormObjectCreate}, which the read / delete / modify tools share and
     * which stays the exact 4-part grammar.
     */
    public static FormObjectRef parseNestedFormObjectCreate(String normFqn)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if ((p.length != 6 && p.length != 8) || !isFormToken(p[p.length - 2])
            || !"ExternalDataSource".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0]))) //$NON-NLS-1$
        {
            return null;
        }
        String owner = String.join(".", Arrays.copyOfRange(p, 0, p.length - 2)); //$NON-NLS-1$
        return new FormObjectRef(p[0], p[1], p[p.length - 1], owner);
    }

    /**
     * If {@code normFqn} addresses a form OBJECT owned by a top-level object OR by a nested external
     * data source object ({@code Type.Obj.Form.F}, {@code ...Table.T.Form.F}, {@code ...Cube.C.Form.F},
     * {@code ...Cube.C.DimensionTable.DT.Form.F}), returns the parsed reference; otherwise {@code null}.
     * The "is an owned form root" predicate of the read / modify / delete tools; unlike
     * {@link #parseFormObjectCreate} it also accepts the nested shapes.
     */
    public static FormObjectRef parseOwnedFormObject(String normFqn)
    {
        FormAddress address = FormAddress.ofFqn(normFqn);
        if (address == null || !address.isOwned())
        {
            return null;
        }
        return address.isNested()
            ? new FormObjectRef(address.ownerParts.get(0), address.ownerParts.get(1), address.formName,
                address.ownerFqn())
            : new FormObjectRef(address.ownerParts.get(0), address.ownerParts.get(1), address.formName);
    }
}
