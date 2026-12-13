/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.KEY_VALUE;
import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;
import static com.ditrix.edt.mcp.server.utils.MetadataBatchValidation.orphanColumnsError;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormAttributeUsage;
import com.ditrix.edt.mcp.server.utils.FormDynamicListWriter;
import com.ditrix.edt.mcp.server.utils.FormMemberLookup;
import com.ditrix.edt.mcp.server.utils.FormTableBindingRules;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataTypeAliases;
import com.ditrix.edt.mcp.server.utils.MetadataTypeComparison;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

public final class FormBindingRules
{
    private FormBindingRules() { }

    static void validateRetypeBindings(EObject member, JsonObject normProp)
    {
        // The three retype guards below are about DATA BINDING - columns hanging off the member,
        // tables and fields bound to its data path. They identify their subject by NAME, and a
        // parameter shares no namespace with an attribute, so a parameter named like one answered
        // for the ATTRIBUTE and refused a legal retype with a message about a different member.
        // Nothing binds to a parameter by data path, so none of them applies (issue #396 review).
        if (!FormMemberLookup.isFormParameter(member))
        {
            String orphanErr = refuseRetypeThatOrphansColumns(member, normProp);
            if (orphanErr != null)
            {
                throw new FormValidationException(orphanErr);
            }
            String listErr = refuseCollectionRetypeOnADynamicList(member, normProp);
            if (listErr != null)
            {
                throw new FormValidationException(listErr);
            }
            String boundItemsErr = refuseRetypeThatOrphansItems(member, normProp);
            if (boundItemsErr != null)
            {
                throw new FormValidationException(boundItemsErr);
            }
        }
    }

    /** The implemented structural rebind route; tables must first release their old columns. */
    private static final String FORM_DATA_PATH_REBIND_ADVICE =
        "modify_metadata on each Field/Table FQN with properties:[{name:'dataPath', value:'<valid path>'}] " //$NON-NLS-1$
            + "(for a table, remove its columns first)"; //$NON-NLS-1$

    /**
     * Refuses a form-attribute retype that would strand its COLUMNS. Retyping a collection attribute
     * to a non-collection leaves its {@code FormAttributeColumn} children hanging off something that
     * cannot own them - the very shape {@code create_metadata} refuses to build - and EDT does not
     * flag it. Collection-to-collection (ValueTable to ValueTree) stays allowed. Issue #295.
     *
     * <p>The three things a retype can strand are refused on DIFFERENT conditions, because they break
     * for different reasons: columns and a table's row source need the attribute to keep holding ROWS,
     * so any non-collection type strands them; an item bound BELOW the attribute only breaks when the
     * new type has no members to resolve against, which is asked of
     * {@link #requestsOnlyMemberlessTypes} (issue #295 review).</p>
     *
     * @param member the form member being modified
     * @param normProp the normalized property (its name already aliased to {@code valueType})
     * @return a ready JSON error, or {@code null} when the change strands nothing
     */
    private static String refuseRetypeThatOrphansColumns(EObject member, JsonObject normProp)
    {
        if (!ModifyMetadataService.PROP_VALUE_TYPE.equalsIgnoreCase(asString(normProp.get("name")))) //$NON-NLS-1$
        {
            return null;
        }
        // Collection-to-collection (ValueTable to ValueTree) keeps an owner the columns can live on,
        // and keeps every path through the attribute resolving - nothing is stranded either way.
        if (requestsCollectionType(normProp))
        {
            return null;
        }
        if (!FormAttributeUsage.attributeColumnNames(member).isEmpty())
        {
            return orphanColumnsError(member);
        }
        // A collection with NO columns could still be the row source of a table, and the early return
        // on "no columns" let that through: the table stayed bound to something that no longer has
        // rows - the state createTable refuses to build, so the tool was stricter about creating a
        // form than about editing one into the same shape (issue #295 review).
        List<String> rowConsumers = FormAttributeUsage.rowConsumersBoundToAttribute(member);
        if (!rowConsumers.isEmpty())
        {
            return ToolResult.error("Form attribute '" + FormStructureReader.nameOf(member) //$NON-NLS-1$
                + "' is the row source of " + rowConsumers.size() + " table(s) (" //$NON-NLS-1$ //$NON-NLS-2$
                + String.join(", ", rowConsumers) + "), which a non-collection type cannot be. Delete " //$NON-NLS-1$ //$NON-NLS-2$
                + "them with delete_metadata, or use " + FORM_DATA_PATH_REBIND_ADVICE //$NON-NLS-1$
                + " first, or keep a collection type (ValueTable / ValueTree).").toJson(); //$NON-NLS-1$
        }
        // ...and the same for items bound BELOW it - but ONLY when the requested type is terminal: a
        // field on 'Rows.Price' survives the retype and keeps pointing at a name a String does not
        // have, while a REFERENCE type carries its members in the metadata, so 'Rows.Product.
        // Description' keeps resolving and createField deliberately builds exactly that. Firing on the
        // mere presence of a tail made this tool refuse a retype it was happy to create - creation
        // allowed, editing forbade (issue #295 review). The verdict is the requested TYPE's, asked of
        // the same aliases the type builder uses for a retype.
        if (!requestsOnlyMemberlessTypes(normProp))
        {
            return null;
        }
        List<String> below = FormAttributeUsage.itemsBoundBelowAttribute(member);
        if (!below.isEmpty())
        {
            return ToolResult.error("Retyping '" + FormStructureReader.nameOf(member) //$NON-NLS-1$
                + "' would leave " + below.size() + " form item(s) (" + String.join(", ", below) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ") bound below it to a name the new type does not have. Delete them with " //$NON-NLS-1$
                + "delete_metadata, or use " + FORM_DATA_PATH_REBIND_ADVICE + " first.") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        return null;
    }

    /**
     * Whether a {@code valueType} spec names an IN-MEMORY collection kind (ValueTable / ValueTree).
     * One reader for the two guards that both turn on "is the caller asking for a collection".
     *
     * @param normProp the normalized property (its name already aliased to {@code valueType})
     * @return {@code true} when at least one requested type item is a collection kind
     */
    private static boolean requestsCollectionType(JsonObject normProp)
    {
        for (String kind : requestedTypeKinds(normProp))
        {
            if (MetadataTypeAliases.isCollectionKind(kind))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a {@code valueType} spec asks for types that ALL own no addressable member - the only
     * shape that really strands a data path running through the attribute. The twin of
     * {@link #requestsCollectionType}: both answer a question about the REQUESTED type, and both put
     * it to {@link MetadataTypeComparison}, which uses the same type names as the builder.
     *
     * <p>An unrecognizable spec (no {@code types} array, an empty one, a kind this tool cannot build)
     * answers {@code false}: the guard refuses only what is PROVABLY stranded, and the payload's own
     * validation answers the malformed case with a type error.</p>
     *
     * @param normProp the normalized property (its name already aliased to {@code valueType})
     * @return {@code true} when at least one type is requested and every one of them is memberless
     */
    private static boolean requestsOnlyMemberlessTypes(JsonObject normProp)
    {
        List<String> kinds = requestedTypeKinds(normProp);
        if (kinds.isEmpty())
        {
            return false;
        }
        for (String kind : kinds)
        {
            if (!MetadataTypeComparison.isMemberlessType(kind))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The {@code kind} tokens a {@code valueType} spec asks for, in spec order, or an EMPTY list when
     * the spec carries no {@code types} array. One reader for every guard that turns on WHAT the
     * caller asked for, so they cannot read the payload differently.
     *
     * @param normProp the normalized property (its name already aliased to {@code valueType})
     * @return the requested kinds; an entry is {@code null} when the item declares none
     */
    private static List<String> requestedTypeKinds(JsonObject normProp)
    {
        List<String> kinds = new ArrayList<>();
        JsonElement spec = normProp.get(KEY_VALUE);
        if (spec == null || !spec.isJsonObject())
        {
            return kinds;
        }
        JsonElement types = spec.getAsJsonObject().get("types"); //$NON-NLS-1$
        if (types == null || !types.isJsonArray())
        {
            return kinds;
        }
        for (JsonElement item : types.getAsJsonArray())
        {
            kinds.add(item.isJsonObject() ? asString(item.getAsJsonObject().get("kind")) : null); //$NON-NLS-1$
        }
        return kinds;
    }

    /**
     * Refuses a retype to a collection that would leave EXISTING form items bound below the attribute
     * to a name it will not own as a column. The mirror of
     * {@link #refuseRetypeThatOrphansColumns}: that one guards what hangs BELOW the attribute, this
     * one what already points INTO it. Once the attribute holds rows a dotted path under it names a
     * COLUMN, so a field carrying {@code Object.Number} across a retype of {@code Object} to
     * ValueTable ends up in exactly the shape {@code createField} refuses to build - silently, since
     * nothing revalidates existing items (issue #295 review).
     *
     * <p>A COMPOSITE spec is not that shape. {@code {ValueTable, CatalogRef.Products}} keeps
     * {@code Rows.Product.Description} resolving through its REFERENCE half - which is exactly why
     * {@code createField} accepts that path - so firing on "a collection is mentioned" refused a
     * retype the creator is happy to build, one level below the same defect this branch already
     * fixed for terminal types. The question is put to
     * {@link FormTableBindingRules#carriesMembersOutsideThisModel}, the per-type rule the nested-address
     * classifier itself applies, so creating and editing cannot answer it differently (issue #295
     * review).</p>
     *
     * @param member the form member being modified
     * @param normProp the normalized property (its name already aliased to {@code valueType})
     * @return a ready JSON error naming the items, or {@code null}
     */
    private static String refuseRetypeThatOrphansItems(EObject member, JsonObject normProp)
    {
        if (!ModifyMetadataService.PROP_VALUE_TYPE.equalsIgnoreCase(asString(normProp.get("name"))) //$NON-NLS-1$
            || !requestsCollectionType(normProp)
            || FormTableBindingRules.carriesMembersOutsideThisModel(requestedTypeKinds(normProp)))
        {
            return null;
        }
        List<String> bound = FormAttributeUsage.itemsBoundBelowAttribute(member);
        if (bound.isEmpty())
        {
            return null;
        }
        return ToolResult.error("Retyping '" + FormStructureReader.nameOf(member) + "' to a " //$NON-NLS-1$ //$NON-NLS-2$
            + "collection would leave " + bound.size() + " form item(s) (" //$NON-NLS-1$ //$NON-NLS-2$
            + String.join(", ", bound) + ") bound to a name the collection does not own: under a " //$NON-NLS-1$ //$NON-NLS-2$
            + "ValueTable / ValueTree a dotted data path addresses a COLUMN. Delete those items with " //$NON-NLS-1$
            + "delete_metadata, or use " + FORM_DATA_PATH_REBIND_ADVICE + " first.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Refuses giving a collection type to an attribute that is already a DYNAMIC LIST. Writing only
     * the {@code valueType} would leave the {@code DynamicListExtInfo} attached, so the exported
     * attribute would be a collection AND still answer {@code isDynamicListAttribute} - it could then
     * take columns while a stale query / main table kept describing it. That state cannot exist in the
     * designer, and this branch is what made it reachable at all (issue #295 review).
     *
     * <p>The tool REFUSES rather than dropping the list configuration silently, for the same reason
     * {@link #refuseRetypeThatOrphansColumns} refuses instead of deleting columns: the ext-info holds
     * content the caller authored (the query text, the main table), the request says "make it a
     * collection" and not "discard my query", and the consent prompt the caller answered speaks of a
     * type change only - stripping the list under it would destroy something nobody authorized.</p>
     *
     * @param member the form member being modified
     * @param normProp the normalized property (its name already aliased to {@code valueType})
     * @return a ready JSON error, or {@code null} when nothing conflicts
     */
    private static String refuseCollectionRetypeOnADynamicList(EObject member, JsonObject normProp)
    {
        if (!ModifyMetadataService.PROP_VALUE_TYPE.equalsIgnoreCase(asString(normProp.get("name"))) //$NON-NLS-1$
            || !requestsCollectionType(normProp)
            || !FormDynamicListWriter.isDynamicListAttribute(member))
        {
            return null;
        }
        String name = FormStructureReader.nameOf(member);
        return ToolResult.error("Form attribute '" + name + "' is configured as a DYNAMIC LIST (it " //$NON-NLS-1$ //$NON-NLS-2$
            + "carries a DynamicListExtInfo with its query / main table), and a dynamic list cannot " //$NON-NLS-1$
            + "also hold an in-memory collection type: the attribute would be exported as a collection " //$NON-NLS-1$
            + "while still counting as a list, with the old query left describing it. The list " //$NON-NLS-1$
            + "configuration is not dropped for you - delete the attribute with delete_metadata " //$NON-NLS-1$
            + "('...Attribute." + name + "') and create it again with the collection type, or keep the " //$NON-NLS-1$ //$NON-NLS-2$
            + "dynamic list and set its data with 'queryText' / 'mainTable'.").toJson(); //$NON-NLS-1$
    }
}
