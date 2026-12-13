/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.FormAttributeDeleter;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PersistedContents;

/** Traverses persisted descendants and captures the authorized form member scope. */
public final class FormMemberPreview
{
    private FormMemberPreview()
    {
    }

    /**
     * Test seam for {@link #collectRemovedMembers}: the walk decides what a destructive preview
     * promises, so it is verified directly instead of through a live form.
     *
     * @param item the element to descend from
     * @param out receives one {name, type} entry per contained descendant
     */
    public static void collectDescendantsForTest(EObject item, List<Map<String, Object>> out)
    {
        collectRemovedMembers(item, out);
    }

    /**
     * Walks what a delete of {@code item} takes with it, appending each removed member as a
     * {name, type} map, so the preview and the consent prompt describe the real blast radius. The item
     * ITSELF is not added.
     *
     * <p>The radius is DERIVED, not listed: {@code EcoreUtil.remove} takes the whole containment
     * subtree, so every containment reference of the object's EClass is followed - many-valued and
     * single-valued alike. Naming the features to follow ({@code items}, {@code columns}, plus the
     * singular containments that hold a {@code FormItem}) left out the two containments that hold
     * something else: an element's {@code handlers} list and a command's {@code action}. Both go with
     * their owner, so deleting a field, a button or a command was authorized and previewed as "one
     * member" while it silently carried off the procedure binding (issue #295 review).</p>
     *
     * <p>What gets REPORTED is likewise a property, not a list: a contained object that carries its
     * own non-empty {@code name} is a member the caller can address and therefore loses (a nested
     * item, an attribute column, an event handler, a command's action handler); one that carries none
     * is a property holder of its owner (a data path, a title, an extInfo, a type description) and is
     * descended THROUGH, not listed - which is how a command's action, an unnamed container, still
     * yields the named {@code CommandHandler} inside it.</p>
     *
     * <p>Only the PERSISTED containments are followed - a derived / transient one is skipped, again
     * by asking EMF rather than by naming classes. It matters on the form ROOT: a content form also
     * contains its DERIVED data (the form-data structure of every attribute, the BSL context with its
     * types, properties, methods, parameters and events, the standard commands, the ChildItems
     * views). None of that is authored, none of it is written to {@code Form.form}, and it is
     * recomputed after any edit - counting it turned a 15-member form into a 450-entry prompt when
     * this walk first replaced the old one. What a delete really costs the caller is what was
     * persisted (found by the live probe of this round).</p>
     *
     * <p>The traversal is an explicit stack, not recursion: a {@code StackOverflowError} is an
     * {@link Error} that no {@code catch (Exception)} above would stop. The
     * {@link FormStructureReader#MAX_NODES} bound counts VISITS, not matches, so a subtree full of
     * unnamed property holders cannot walk unboundedly while this claims a cap.</p>
     *
     * @param root the element (or the form root) to descend from; it is NOT itself added
     * @param out receives one {name, type} entry per removed member, depth-first in metamodel order
     * @return {@code true} when the walk hit its bound and stopped, so {@code out} is a PREFIX
     */
    static boolean collectRemovedMembers(EObject root, List<Map<String, Object>> out)
    {
        List<EObject> members = new ArrayList<>();
        boolean truncated = collectRemovedObjects(root, members);
        for (EObject member : members)
        {
            out.add(FormObjectContent.formItem(ownNameOf(member), member.eClass().getName()));
        }
        return truncated;
    }

    /**
     * {@link #collectRemovedMembers} answering the members themselves, for a caller that has to tell
     * them apart (the form-attribute delete dedupes the subtrees of the items it removes).
     *
     * @param root the element to descend from; it is NOT itself added
     * @param out receives every named persisted descendant, depth-first in metamodel order
     * @return {@code true} when the walk hit its bound and stopped
     */
    static boolean collectRemovedObjects(EObject root, List<EObject> out)
    {
        int visits = FormStructureReader.MAX_NODES;
        Deque<EObject> pending = new ArrayDeque<>();
        pushPersistedChildren(root, pending);
        while (!pending.isEmpty() && visits > 0)
        {
            visits--;
            EObject child = pending.pop();
            if (ownNameOf(child) != null)
            {
                out.add(child);
            }
            pushPersistedChildren(child, pending);
        }
        // A cut walk is FLAGGED, not padded with a pseudo-element: adding a marker to the list would
        // make it disagree with the count that summarizes the very same entries.
        return !pending.isEmpty();
    }

    /**
     * Pushes {@code parent}'s PERSISTED contained objects so they pop in metamodel order (so the walk
     * above stays depth-first, left to right). Which children count as persisted - and why the
     * derived / transient question is asked before the value is read - is
     * {@link PersistedContents}.
     *
     * @param parent the object whose containments to follow
     * @param pending the traversal stack
     */
    private static void pushPersistedChildren(EObject parent, Deque<EObject> pending)
    {
        List<EObject> children = PersistedContents.of(parent);
        for (int i = children.size() - 1; i >= 0; i--)
        {
            pending.push(children.get(i));
        }
    }

    /**
     * The object's OWN name, asked of its EClass, or {@code null} when it carries none. Deliberately
     * NOT {@link FormStructureReader#nameOf}: that one answers {@code "(unnamed)"} so a renderer never
     * prints a blank cell, which here would turn every property holder into a reported member.
     *
     * @param object the contained object to inspect
     * @return its non-empty {@code name}, or {@code null}
     */
    static String ownNameOf(EObject object)
    {
        EStructuralFeature feature = object.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        if (!(feature instanceof EAttribute))
        {
            return null;
        }
        Object value = object.eGet(feature);
        return (value instanceof String && !((String)value).isEmpty()) ? (String)value : null;
    }

    /** Mutable carrier for the form-delete preview read task so tx-bound EObjects never escape. */
    public static final class FormDeletePreview
    {
        public boolean found;
        public String type;
        /** The kind-mismatch advice for a MISS, read inside the transaction (issue #343); never null. */
        public String kindAdvice = ""; //$NON-NLS-1$
        public final List<Map<String, Object>> descendants = new ArrayList<>();

        /**
         * Whether the walk hit its node bound: {@code descendants} is then a PREFIX of what the
         * delete removes, and the message says so rather than presenting a cut list as complete.
         */
        public boolean truncated;

        /** Whether the target is a form attribute or column - deleted through EDT's service. */
        public boolean attribute;

        /** EDT's delete, resolved in the preview read for an attribute; {@code null} otherwise. */
        public FormAttributeDeleter deleter;

        /** Whether the target is the form's main attribute. */
        public boolean main;

        /** The EClass name of the form root's extInfo, or {@code null} when it has none. */
        public String rootExtInfo;

        /** Whether EDT's delete keeps the bound items (an attribute adopted by an extension form). */
        public boolean itemsKept;

        /** Whether the attribute's data path does not resolve, so EDT's delete takes no item. */
        public boolean unresolved;

        /**
         * What EDT's delete removes besides the attribute: the items its collector picks
         * ({name, type, dataPath}) and the named members inside them ({@code contained: true}), the
         * first {@link #FormDeleteResult.MAX_LISTED_BOUND_ITEMS}.
         */
        public final List<Map<String, Object>> boundItems = new ArrayList<>();

        /** How many items EDT's collector removes, listed or not. */
        public int boundItemCount;

        /** How many named members go only because a removed item contains them, listed or not. */
        public int containedCount;

        /** Whether a walk below a removed item hit its node bound. */
        public boolean removalTruncated;

        /**
         * The named columns of the additional-column entries a column's delete drops
         * ({name, type, tablePath}), the first {@link #FormDeleteResult.MAX_LISTED_BOUND_ITEMS}.
         */
        public final List<Map<String, Object>> additionalColumns = new ArrayList<>();

        /** How many additional columns the delete drops, listed or not. */
        public int additionalColumnCount;

        /** The separate BM objects detached with the attribute's extInfo ({@code detached: true}). */
        public final List<Map<String, Object>> detachedObjects = new ArrayList<>();

        /** Whether a field the delete keeps has choice-parameter links EDT's cleaner may drop. */
        public boolean keptChoiceLinks;

        /**
         * What the consent covers for an attribute delete, as {@link #scopeOf} identities;
         * {@code null} for any other member. The confirmed delete recomputes it and refuses a change.
         */
        public List<String> scope;

        /** Serializes the full scope with the canonical address returned by the preview. */
        public String scopeSignature(String normFqn)
        {
            return GsonProvider.toJson(List.of(MetadataTypeUtils.toCanonicalEnglishFqn(normFqn), scope));
        }

        /** Counts a removed member and lists it while the list has room. */
        public void addRemoved(EObject member, boolean contained)
        {
            if (contained)
            {
                containedCount++;
            }
            else
            {
                boundItemCount++;
            }
            if (boundItems.size() < FormDeleteResult.MAX_LISTED_BOUND_ITEMS)
            {
                boundItems.add(FormDeleteItems.itemEntry(member, FormAttributeDeletion.pathOf(member), contained, false));
            }
        }

        /** Counts a dropped additional column and lists it while the list has room. */
        public void addAdditionalColumn(EObject column, String tablePath)
        {
            additionalColumnCount++;
            if (additionalColumns.size() < FormDeleteResult.MAX_LISTED_BOUND_ITEMS)
            {
                Map<String, Object> entry = FormDeleteItems.itemEntry(column, null, false, false);
                entry.put(FormDeleteResult.KEY_TABLE_PATH, tablePath);
                additionalColumns.add(entry);
            }
        }

        /** The sentences naming what the delete takes along, or {@code ""} for a non-attribute. */
        public String boundItemsSentence()
        {
            if (!attribute)
            {
                return ""; //$NON-NLS-1$
            }
            StringBuilder sb = new StringBuilder();
            appendBoundItems(sb);
            appendDetachedObjects(sb);
            if (removalTruncated)
            {
                sb.append(" The walk below the removed members stopped").append(FormObjectContent.truncationNoteFor(true)).append('.'); //$NON-NLS-1$
            }
            if (!itemsKept && !unresolved)
            {
                sb.append(" EDT may also clear the data path of items whose path stops resolving") //$NON-NLS-1$
                    .append(keptChoiceLinks ? ", and drop the choice-parameter links of kept fields whose " //$NON-NLS-1$
                        + "path points into the attribute or stops resolving" : "") //$NON-NLS-1$
                    .append(" - the confirmed response lists them."); //$NON-NLS-1$
            }
            // The global editing context's commit saves another context that last modified the form.
            sb.append(ConsentPreview.globalContextEditorNotice("form")); //$NON-NLS-1$
            return sb.toString();
        }

        private void appendBoundItems(StringBuilder sb)
        {
            if (itemsKept)
            {
                sb.append(" The attribute is adopted from the base form: EDT's delete keeps the items " //$NON-NLS-1$
                    + "bound to it and also drops it from the form's base-form copy."); //$NON-NLS-1$
            }
            else if (unresolved)
            {
                sb.append(" EDT cannot resolve the attribute's data path, so its delete takes no form item " //$NON-NLS-1$
                    + "with it."); //$NON-NLS-1$
            }
            else if (boundItemCount == 0)
            {
                sb.append(" No form item is bound to it."); //$NON-NLS-1$
            }
            else
            {
                sb.append(" It also removes the ").append(boundItemCount).append(" item(s) bound to it") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(FormDeleteItems.namesOf(FormDeleteItems.entriesWhere(boundItems, false)));
                if (containedCount > 0)
                {
                    sb.append(" and the ").append(containedCount).append(" member(s) inside them") //$NON-NLS-1$ //$NON-NLS-2$
                        .append(FormDeleteItems.namesOf(FormDeleteItems.entriesWhere(boundItems, true)));
                }
                if (boundItems.size() < boundItemCount + containedCount)
                {
                    sb.append(" - the first ").append(boundItems.size()).append(" listed"); //$NON-NLS-1$ //$NON-NLS-2$
                }
                sb.append('.');
            }
            if (additionalColumnCount > 0)
            {
                sb.append(" It also drops the ").append(additionalColumnCount) //$NON-NLS-1$
                    .append(" additional column(s) under its path").append(FormDeleteItems.namesOf(additionalColumns)).append('.'); //$NON-NLS-1$
            }
        }

        private void appendDetachedObjects(StringBuilder sb)
        {
            if (!detachedObjects.isEmpty())
            {
                sb.append(" It also detaches ").append(FormDeleteItems.detachedNamesOf(detachedObjects)) //$NON-NLS-1$
                    .append(", stored as a separate object, with everything in it."); //$NON-NLS-1$
                for (Map<String, Object> entry : detachedObjects)
                {
                    sb.append(entry.containsKey(FormDeleteResult.KEY_FILE)
                        ? " Its file " + entry.get(FormDeleteResult.KEY_FILE) + " is deleted from disk by EDT's export." //$NON-NLS-1$ //$NON-NLS-2$
                        : " The file of " + entry.get(FormDeleteResult.KEY_EXT_INFO) + "." + entry.get("name") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            + " could not be resolved, so its removal cannot be confirmed - check the form folder afterwards."); //$NON-NLS-1$
                }
            }
        }

        /** What the delete REMOVES besides the attribute and its own columns - the consent count. */
        public int removedAlongCount()
        {
            return boundItemCount + containedCount + additionalColumnCount + detachedObjects.size();
        }

        /** The main-attribute note for the preview, or {@code ""}. */
        public String mainAttributeNote(boolean done)
        {
            return FormDeleteItems.mainNote(main, rootExtInfo, done);
        }

        /**
         * The descendants grouped by their model type, e.g. {@code "2 FormField, 1 EventHandler"} -
         * read off the entries the walk produced, so the prompt cannot name a category the walk does
         * not actually follow (issue #295 review).
         *
         * @return the breakdown, or {@code ""} when nothing is contained
         */
        public String describeDescendants()
        {
            return FormObjectContent.describeByType(descendants);
        }

        /** The "and there is more" note for the message, or {@code ""} when the walk finished. */
        public String truncationNote()
        {
            return FormObjectContent.truncationNoteFor(truncated);
        }
    }
}
