/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.PredefinedHierarchy.WriteResultOrParent;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup.Located;
import com.google.gson.JsonElement;

/**
 * Standalone helper authoring PREDEFINED items on a {@code Catalog},
 * {@code ChartOfCharacteristicTypes}, {@code ChartOfAccounts} or
 * {@code ChartOfCalculationTypes}, addressed by a dedicated FQN grammar:
 * {@code <OwnerType>.<OwnerName>.Predefined.<ItemName>} (English {@code Predefined} or its Russian
 * equivalent; the owner TYPE token itself is bilingual like every other FQN in this plugin).
 * <p>
 * <b>Architecture (issue #293):</b> {@code MdClass.xcore} declares {@code predefined} as a plain EMF
 * CONTAINMENT on the owner ({@code contains CatalogPredefined predefined}) - NOT an
 * {@code @ExternalProperty}. There is therefore no separate top object, no
 * {@code attachTopObject}/FQN-generator machinery and no {@code bmGetFqn()} on the predefined content:
 * a caller mutates the (already re-fetched, transaction-bound) OWNER directly via this class, then
 * force-exports the owner's own top-object FQN. The on-disk layout (whether the platform serializer
 * inlines the items in the owner's {@code .mdo} or splits them into a sibling {@code Predefined.xml})
 * is the serializer's business, not this writer's.
 * <p>
 * Every operation here is a pure EMF read/mutation - no BM transaction is opened or assumed - so the
 * whole class is unit-testable against a bare {@link MdClassFactory}-created {@link Catalog} /
 * {@link ChartOfCharacteristicTypes}. The WRITE callers ({@code create_metadata} /
 * {@code modify_metadata} / {@code delete_metadata}) open a BM write transaction and force-export the
 * owner, exactly like the plain mdclass-member path in {@code CreateMetadataTool#createMember}. The
 * READ caller ({@code get_metadata_details}) needs no transaction: the predefined items are plain
 * containment on the already-resolved {@code Configuration} (the same in-resource data as the owner's
 * other reflected sections), not a lazily-loaded sub-resource.
 * <p>
 * <b>Scope:</b> {@code Catalog} and {@code ChartOfCharacteristicTypes} (the value-type owner), plus the
 * two richer owners {@code ChartOfCalculationTypes} (a contained {@code mcore.Value} code, an
 * {@code actionPeriodIsBase} flag and the {@code base}/{@code displaced}/{@code leading} NON-containment
 * reference lists to SIBLING predefined calc types - a FLAT model, no folders) and
 * {@code ChartOfAccounts} (a {@code String} code and {@code order}, an {@code accountType} enum, an
 * {@code offBalance} flag, the {@code accountingFlags} reference list to the chart's own accounting
 * flags, the CONTAINED {@code extDimensionTypes} rows - each a {@code characteristicType} reference into
 * the LINKED {@code ChartOfCharacteristicTypes}, a {@code turnover} flag and an
 * {@code extDimensionAccountingFlags} reference list - and the CONTAINED {@code childItems} account
 * hierarchy). All references resolve to a live in-resource {@link EObject} inside the caller's write
 * transaction (never a proxy / FQN string); only the CONTAINMENT trees ({@code content}/{@code childItems})
 * ever enter a recursive walk, so a cycle in a reference list can never loop the request thread.
 */
public final class PredefinedWriter
{
    // The Russian equivalent of the 'Predefined' FQN kind token - built from lowercase Unicode
    // code points so the string LITERAL stays ASCII (the same non-UTF-8 Tycho-build guard
    // FormKindTokens/MetadataNodeResolver use for their Russian kind tokens). Both accepted
    // spellings are enumerated EXPLICITLY (not via a blanket yo-normalization of the incoming
    // token, which would over-accept a misplaced 'ё' - e.g. "прёдопределенные"):
    //   RU_PREDEFINED    = "предопределенные" (the yo-normalized 'е' spelling)
    //   RU_PREDEFINED_YO = "предопределённые" (the natural 'ё' spelling; only index 11 differs)
    private static final String RU_PREDEFINED = MetadataLanguageUtils.cp(0x043f, 0x0440, 0x0435, 0x0434,
        0x043e, 0x043f, 0x0440, 0x0435, 0x0434, 0x0435, 0x043b, 0x0435, 0x043d, 0x043d, 0x044b, 0x0435);

    private static final String RU_PREDEFINED_YO = MetadataLanguageUtils.cp(0x043f, 0x0440, 0x0435, 0x0434,
        0x043e, 0x043f, 0x0440, 0x0435, 0x0434, 0x0435, 0x043b, 0x0451, 0x043d, 0x043d, 0x044b, 0x0435);

    /**
     * The FQN kind tokens this writer accepts in the {@code Predefined} position, lowercase.
     * THE single source of both {@link #isPredefinedToken} and {@link #acceptedKindTokens}, so what
     * is accepted and what is published cannot drift apart.
     */
    private static final Set<String> KIND_TOKENS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("predefined", RU_PREDEFINED, RU_PREDEFINED_YO))); //$NON-NLS-1$

    private PredefinedWriter()
    {
        // utility class
    }

    /** A parsed predefined-item FQN: {@code <OwnerType>.<OwnerName>.Predefined.<ItemName>}. */
    public static final class PredefinedRef
    {
        /** Owner metadata TYPE token, as supplied in the FQN (English or Russian), e.g. {@code Catalog}. */
        public final String ownerType;
        /** Owner metadata object Name, e.g. {@code Products}. */
        public final String ownerName;
        /** The predefined item's programmatic Name (the FQN leaf; identity of the item). */
        public final String itemName;

        PredefinedRef(String ownerType, String ownerName, String itemName)
        {
            this.ownerType = ownerType;
            this.ownerName = ownerName;
            this.itemName = itemName;
        }

        /** The {@code Type.Object} owner FQN. */
        public String ownerFqn()
        {
            return ownerType + "." + ownerName; //$NON-NLS-1$
        }
    }

    /**
     * Parses a predefined-item FQN: exactly 4 dot-separated parts with a {@code Predefined} (or its
     * Russian equivalent) token at position 2 - {@code Type.Object.Predefined.ItemName}. Mirrors
     * {@link FormMemberAddress#parse}: recognized purely by SHAPE, regardless of whether the owner
     * TYPE is actually supported (that is a separate, later check - see
     * {@link #unsupportedOwnerTypeError}) or whether the owner/item actually exist. Returns
     * {@code null} when {@code normFqn} does not have this shape, so the caller falls through to the
     * generic mdclass-member resolution.
     *
     * @param normFqn the (type-normalized) full-name FQN
     * @return the parsed reference, or {@code null} when this is not a predefined-item FQN
     */
    public static PredefinedRef parseRef(String normFqn)
    {
        if (normFqn == null || normFqn.isEmpty())
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        if (p.length != 4 || !isPredefinedToken(p[2]))
        {
            return null;
        }
        return new PredefinedRef(p[0], p[1], p[3]);
    }

    /** Whether {@code token} is the (bilingual, case-insensitive) {@code Predefined} kind token. */
    private static boolean isPredefinedToken(String token)
    {
        if (token == null)
        {
            return false;
        }
        // Accept English "predefined" and EXACTLY the two valid Russian spellings (the 'е' and the
        // natural 'ё' form). A blanket yo-normalization of the token would be too loose - it would
        // also accept a 'ё' misplaced onto any of RU_PREDEFINED's five 'е' positions.
        return KIND_TOKENS.contains(token.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * The FQN kind tokens this writer accepts in the {@code Predefined} position - every spelling
     * {@link #parseRef} reads as the predefined segment, lowercase.
     *
     * <p>Published so a regression check can compare this set with the NESTED-kind catalogue that
     * {@code get_project_errors} advertises a {@code ...Predefined.<Item>} address through, and do
     * it in BOTH directions. The lists are independent: this one is written out here because the
     * two Russian spellings are enumerated deliberately (see {@link #isPredefinedToken}), while the
     * catalogue keeps its own pair - so a spelling can appear on either side alone. A token the
     * catalogue publishes and this writer does not is an address we document and then refuse; a
     * token this writer accepts and the catalogue does not is an address that resolves but whose
     * Russian form the marker filter cannot translate. Only set EQUALITY sees both.</p>
     *
     * @return the accepted tokens, lowercase and unmodifiable (never {@code null})
     */
    public static Set<String> acceptedKindTokens()
    {
        return KIND_TOKENS;
    }

    /**
     * Checks whether {@code ownerTypeToken} (the FQN's leading TYPE token, English or Russian)
     * supports authored predefined items in this version. Side-effect-free; needs no configuration
     * (a pure token-level check), so it can fail fast before any project/model resolution.
     *
     * @param ownerTypeToken the owner TYPE token, as supplied in the FQN
     * @return {@code null} when supported (Catalog / ChartOfCharacteristicTypes / ChartOfAccounts /
     *     ChartOfCalculationTypes); otherwise a ready, actionable error message naming the limitation
     */
    public static String unsupportedOwnerTypeError(String ownerTypeToken)
    {
        String canonical = MetadataTypeUtils.toEnglishSingular(ownerTypeToken);
        if ("Catalog".equals(canonical) || "ChartOfCharacteristicTypes".equals(canonical) //$NON-NLS-1$ //$NON-NLS-2$
            || "ChartOfAccounts".equals(canonical) || "ChartOfCalculationTypes".equals(canonical)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        if (canonical != null)
        {
            return "'" + canonical + "' does not have predefined items. The '...Predefined.<Item>' " //$NON-NLS-1$ //$NON-NLS-2$
                + "address is supported on Catalog, ChartOfCharacteristicTypes, ChartOfAccounts and " //$NON-NLS-1$
                + "ChartOfCalculationTypes."; //$NON-NLS-1$
        }
        return "Unknown metadata type '" + ownerTypeToken + "'. Predefined items are supported on " //$NON-NLS-1$ //$NON-NLS-2$
            + "Catalog, ChartOfCharacteristicTypes, ChartOfAccounts and ChartOfCalculationTypes."; //$NON-NLS-1$
    }

    /**
     * Parsed {@code properties} entries for a predefined-item create/modify. Fields are public (not
     * accessor-wrapped): populated by {@link PredefinedProperties#parseProperties} from the wire JSON in normal use, and
     * set directly by unit tests exercising {@link #create}/{@link #modify} without a JSON round-trip.
     */
    public static final class ItemProps
    {
        public String description;
        public boolean descriptionSet;
        /** The raw JSON value of a supplied {@code code} property; strict-typed downstream. */
        public JsonElement code;
        public boolean codeSet;
        public Boolean isFolder;
        public boolean isFolderSet;
        /**
         * The Name of the existing item to nest under: on create the new item's parent, on modify the
         * move target ({@code null} with {@link #parentSet} = move to the owner's top level).
         */
        public String parentName;
        /** Modify only: whether {@code parent} was supplied, i.e. the item is to be moved. */
        public boolean parentSet;
        /**
         * The raw JSON value of a supplied {@code valueType} (alias {@code type}) property - a
         * {@code ChartOfCharacteristicTypes} item's VALUE TYPE. Meaningless for any other owner (see
         * {@link PredefinedCharacteristicType#applyValueType}). A JSON null clears an existing value type (modify only; create
         * rejects it - mirrors {@link #code}).
         */
        public JsonElement valueType;
        public boolean valueTypeSet;
        /**
         * Type-resolution CONTEXT the caller (create_metadata / modify_metadata) stashes here - NOT
         * parsed from JSON - so {@link PredefinedCharacteristicType#applyValueType} can build the {@code TypeDescription} via
         * {@link MetadataTypeBuilder}, the SAME platform machinery an attribute's {@code type}
         * property uses. This is the one place this otherwise pure-EMF writer needs a resolution
         * context; left {@code null}/{@code false} whenever {@code valueType} is never set (every
         * existing create/modify test), so those callers never touch it.
         */
        public Configuration config;
        public Version version;
        public boolean isExtensionProject;

        // ---- ChartOfAccounts-only props (owner-gated in create/modify, like valueType) -----------

        /** Raw {@code accountType} token (bilingual: Active/Passive/ActivePassive + RU); resolved in apply. */
        public String accountType;
        public boolean accountTypeSet;
        /** The {@code offBalance} flag; only the {@code *Set} form is applied. */
        public Boolean offBalance;
        public boolean offBalanceSet;
        /** Raw JSON {@code order} (a String, length-validated against {@code orderLength}); null clears. */
        public JsonElement order;
        public boolean orderSet;
        /** Accounting-flag names (FULL-REPLACE: the supplied list becomes the exact list; empty = clear). */
        public List<String> accountingFlags;
        public boolean accountingFlagsSet;
        /** Ext-dimension-type rows (FULL-REPLACE; each is a {@link ExtDimensionTypeSpec}). */
        public List<ExtDimensionTypeSpec> extDimensionTypes;
        public boolean extDimensionTypesSet;

        // ---- ChartOfCalculationTypes-only props --------------------------------------------------

        /** The {@code actionPeriodIsBase} flag; only the {@code *Set} form is applied. */
        public Boolean actionPeriodIsBase;
        public boolean actionPeriodIsBaseSet;
        /** Base sibling calc-type names (FULL-REPLACE; empty = clear). */
        public List<String> base;
        public boolean baseSet;
        /** Displaced sibling calc-type names (FULL-REPLACE; empty = clear). */
        public List<String> displaced;
        public boolean displacedSet;
        /** Leading sibling calc-type names (FULL-REPLACE; empty = clear). */
        public List<String> leading;
        public boolean leadingSet;
    }

    /**
     * One parsed {@code extDimensionTypes} row for a {@code ChartOfAccounts} predefined item. An
     * {@link ExtDimensionType} is CONTAINMENT (created fresh in the write tx) with no identity of its own,
     * so the whole list is authored by FULL-REPLACE (no partial row edit). Public fields, populated by
     * {@link PredefinedProperties#parseProperties} from the wire JSON or set directly by unit tests.
     */
    public static final class ExtDimensionTypeSpec
    {
        /** The characteristicType target: a predefined item Name of the chart's LINKED CCT (resolved in apply). */
        public String characteristicType;
        /** The turnover flag (default {@code false} when omitted). */
        public boolean turnover;
        /** Ext-dimension accounting-flag names on the same chart (resolved in apply; may be empty). */
        public List<String> extDimensionAccountingFlags = new ArrayList<>();
    }

    /** The outcome of a create/modify: either the affected item, or a ready, actionable error. */
    public static final class WriteResult
    {
        public final String error;
        public final PredefinedItem item;

        private WriteResult(String error, PredefinedItem item)
        {
            this.error = error;
            this.item = item;
        }

        static WriteResult ok(PredefinedItem item)
        {
            return new WriteResult(null, item);
        }

        static WriteResult fail(String error)
        {
            return new WriteResult(error, null);
        }

        public boolean isError()
        {
            return error != null;
        }
    }

    /**
     * Creates a new predefined item named {@code itemName} on {@code owner}. Validates the exact
     * (recursive) duplicate check, resolves an optional {@code parent} (a FOLDER on a Catalog /
     * ChartOfCharacteristicTypes, the parent ACCOUNT on a ChartOfAccounts), lazily creates the
     * owner's {@code predefined} container when absent, sets a mandatory random {@code id}, the
     * {@code description} (defaulting to {@code itemName} when omitted), the optional
     * {@code isFolder} flag and the optional {@code code} (matched to the owner's code type; omitted
     * -&gt; left UNSET, never invented/autonumbered). A {@code ChartOfCharacteristicTypes} item created
     * without a {@code valueType} takes a copy of the chart's own value type
     * ({@link PredefinedCharacteristicType#inheritChartValueType}), as in EDT's wizard; a folder stays untyped, as in EDT.
     *
     * @param owner the (already re-fetched, tx-bound) owner - a {@link Catalog},
     *     {@link ChartOfCharacteristicTypes}, {@code ChartOfAccounts} or
     *     {@code ChartOfCalculationTypes}
     * @param itemName the new item's programmatic Name (already identifier-validated by the caller)
     * @param props the parsed create-time properties
     * @param expectedNotExists when {@code true}, a duplicate reports a sharper "stale snapshot" error
     * @return the result: the created item, or a ready error
     */
    public static WriteResult create(EObject owner, String itemName, ItemProps props,
        boolean expectedNotExists)
    {
        if (!PredefinedContainers.isSupportedOwner(owner))
        {
            return WriteResult.fail("Owner does not support predefined items: " + owner.eClass().getName()); //$NON-NLS-1$
        }
        if (PredefinedLookup.locate(owner, itemName) != null)
        {
            return WriteResult.fail(expectedNotExists
                ? "Precondition failed: you set expectedNotExists, but the predefined item '" + itemName //$NON-NLS-1$
                    + "' already exists on " + PredefinedOwnerRules.ownerLabel(owner) + " - your snapshot is stale. Re-read with " //$NON-NLS-1$ //$NON-NLS-2$
                    + "get_metadata_details, then modify the existing item instead of creating a duplicate." //$NON-NLS-1$
                : "Predefined item already exists: '" + itemName //$NON-NLS-1$
                    + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner) + "."); //$NON-NLS-1$
        }

        // Owner gate for every owner-specific property, BEFORE any mutation (fail fast) - the same
        // discipline as applyValueType: parse unconditionally, reject the wrong owner with an
        // actionable error instead of silently dropping the property.
        String gateErr = PredefinedOwnerRules.rejectCrossOwnerProps(owner, props);
        if (gateErr != null)
        {
            return WriteResult.fail(gateErr);
        }

        WriteResultOrParent parentResolution = PredefinedHierarchy.resolveCreateParent(owner, props);
        if (parentResolution.error != null)
        {
            return WriteResult.fail(parentResolution.error);
        }
        PredefinedItem parent = parentResolution.parent;

        // An OMITTED description defaults to the Name (the designer's UX); a supplied one - even an
        // explicit empty string - is honored as-is (parseProperties already guaranteed it's a string).
        // Validated against the owner's descriptionLength BEFORE any mutation (fail fast, mirrors the
        // codeLength check below) - an over-long description is REJECTED, never silently truncated.
        String description = props.descriptionSet ? props.description : itemName;
        String error = PredefinedItemChanges.validateNewItem(owner, description, props);
        if (error != null)
        {
            return WriteResult.fail(error);
        }
        return PredefinedItemChanges.createAndAttach(owner, parent, itemName, description, props);
    }

    /**
     * Modifies an existing predefined item's properties - {@code description} / {@code code} on
     * every owner, {@code isFolder} / {@code valueType} and the ChartOfAccounts /
     * ChartOfCalculationTypes owner-specific ones where they apply (see {@link PredefinedProperties#parseProperties}).
     * A folder-&gt;item transition ({@code isFolder=false} on a folder that still has children) is
     * rejected (remove/move the children first). {@code parent} MOVES the item, with its subtree,
     * under another item of the same owner or to the top level: the same object is re-contained, so
     * its UUID is kept. The target is checked before anything is changed.
     *
     * @param owner the (already re-fetched, tx-bound) owner
     * @param itemName the item's programmatic Name (identity; never changed here)
     * @param props the parsed modify-time properties (only the {@code *Set} fields are applied)
     * @return the result: the modified item, or a ready error
     */
    public static WriteResult modify(EObject owner, String itemName, ItemProps props)
    {
        Located found = PredefinedLookup.locateYo(owner, itemName);
        if (found == null)
        {
            return WriteResult.fail("Predefined item not found: '" + itemName //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + ". Use get_metadata_details to list the owner's predefined items."); //$NON-NLS-1$
        }
        String gateErr = PredefinedOwnerRules.rejectCrossOwnerProps(owner, props);
        if (gateErr != null)
        {
            return WriteResult.fail(gateErr);
        }
        PredefinedItem item = found.item;
        WriteResultOrParent move = null;
        if (props.parentSet)
        {
            boolean folderAfter = props.isFolderSet ? Boolean.TRUE.equals(props.isFolder) : PredefinedContainers.isFolder(item);
            move = PredefinedHierarchy.resolveMoveTarget(owner, item, props.parentName, folderAfter);
            if (move.error != null)
            {
                return WriteResult.fail(move.error);
            }
        }
        String error = PredefinedItemChanges.applyItemChanges(owner, item, itemName, props);
        if (error != null)
        {
            return WriteResult.fail(error);
        }
        if (move != null)
        {
            PredefinedHierarchy.moveIfNeeded(owner, item, move.parent);
        }
        return WriteResult.ok(item);
    }

    /**
     * The delete preview: whether found, whether a folder, and every descendant it would cascade -
     * the children of a FOLDER, or of a {@code ChartOfAccounts} parent account (which is not a
     * folder: that owner has none).
     */
    public static final class DeletePreview
    {
        public final boolean found;
        public final boolean isFolder;
        /** Count of every descendant a folder delete cascades (0 for a plain item). */
        public final int descendantCount;
        /** The item's concrete EClass name (e.g. {@code CatalogPredefinedItem}), or {@code null}. */
        public final String kind;
        /** Flattened {@code {name, eClassName}} rows of every cascaded descendant (never null). */
        public final List<String[]> descendants;

        DeletePreview(boolean found, boolean isFolder, String kind, List<String[]> descendants)
        {
            this.found = found;
            this.isFolder = isFolder;
            this.descendantCount = descendants.size();
            this.kind = kind;
            this.descendants = descendants;
        }
    }

    /**
     * Previews deleting the predefined item named {@code itemName} on {@code owner}: whether it is a
     * FOLDER, and which descendants the delete would cascade. Read-only. The cascade set is derived from
     * CONTAINMENT children ({@link PredefinedTree#descendantRows}, i.e. {@link PredefinedContainers#childrenOf}), so it covers both a
     * Catalog / CCT FOLDER's content AND a {@code ChartOfAccounts} parent account's {@code childItems}
     * (an account is not a folder, yet its child accounts DO cascade). Byte-equivalent to the previous
     * folder-gated logic for Catalog / CCT (a non-folder there has no containment children, so the set
     * is empty either way).
     *
     * @param owner the owner object
     * @param itemName the item's programmatic Name
     * @return the preview ({@link DeletePreview#found} is {@code false} when there is no such item)
     */
    public static DeletePreview preview(EObject owner, String itemName)
    {
        Located found = PredefinedLookup.locateYo(owner, itemName);
        if (found == null)
        {
            return new DeletePreview(false, false, null, Collections.emptyList());
        }
        boolean folder = PredefinedContainers.isFolder(found.item);
        List<String[]> descendants = PredefinedTree.descendantRows(found.item);
        return new DeletePreview(true, folder, found.item.eClass().getName(), descendants);
    }

    /**
     * Deletes the predefined item named {@code itemName} on {@code owner}, removing it from its
     * ACTUAL containing list (the owner's top-level items, or its parent folder's content) - a
     * FOLDER delete cascades its children via EMF containment removal.
     *
     * @param owner the (already re-fetched, tx-bound) owner
     * @param itemName the item's programmatic Name
     * @return the result: the removed item, or a ready "not found" error
     */
    public static WriteResult delete(EObject owner, String itemName)
    {
        Located found = PredefinedLookup.locateYo(owner, itemName);
        if (found == null)
        {
            return WriteResult.fail("Predefined item not found: '" + itemName //$NON-NLS-1$
                + PredefinedOwnerRules.ITEM_ON_OWNER + PredefinedOwnerRules.ownerLabel(owner)
                + "."); //$NON-NLS-1$
        }
        found.containerList.remove(found.item);
        return WriteResult.ok(found.item);
    }
}
