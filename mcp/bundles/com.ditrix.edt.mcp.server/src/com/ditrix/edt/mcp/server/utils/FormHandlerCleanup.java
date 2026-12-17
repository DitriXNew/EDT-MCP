/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormEventCatalog.AvailableEvent;
import static com.ditrix.edt.mcp.server.utils.FormEventCatalog.EventUnion;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.platform.version.Version;

/** Detects lost bindings and removes handlers for events the current item no longer publishes. */
public final class FormHandlerCleanup
{
    private FormHandlerCleanup()
    {
    }

    /**
     * Names every binding in {@code container} into {@code out} - used where a node is dropped and
     * its bindings go with it, so the caller can report what it took rather than lose it silently.
     */
    static void collectBoundHandlers(EObject container, List<String> out)
    {
        if (container == null || out == null)
        {
            return;
        }
        for (EObject handler : FormModelAccess.referenceList(container, KEY_HANDLERS))
        {
            String label = describeHandler(handler);
            if (label != null)
            {
                out.add(label);
            }
        }
    }

    /**
     * Drops the item's handlers for events its kind does not publish, reading the published set off
     * the item as it stands NOW - so the caller runs this once, after the whole batch.
     *
     * <p>A set that cannot be established ("cannot tell", or a union that did not fully resolve)
     * removes nothing - the carry-over above has already kept every binding. A set established as
     * EMPTY is the new kind publishing nothing, so every named binding goes.</p>
     *
     * @param item the form item whose kind the batch has finished writing
     * @param version the platform version the published events are resolved for
     * @return the dropped bindings as {@code "Event (Procedure)"}
     */
    public static List<String> dropUnpublishedItemHandlers(EObject item, Version version)
    {
        return removeHandlersForUnpublishedEvents(item, publishedEventSpellings(item, version));
    }

    /**
     * Removes from {@code item}'s {@code handlers} every binding whose event is absent from
     * {@code publishedSpellings}, naming each as {@code "Event (Procedure)"} (the event alone when
     * the procedure cannot be read). The decision taken as DATA, so it is provable without a
     * platform type registry.
     *
     * <p>Two things are deliberately KEPT, because neither is evidence that the new kind stopped
     * publishing the event: a binding whose event names nothing readable, and every binding at all
     * when the published set is unknown ({@code null}; see {@link FormHandlerCleanup#dropUnpublishedItemHandlers}).</p>
     *
     * @param item the form item, after its ext-info was re-paired
     * @param publishedSpellings every spelling the new kind publishes, lower-cased; {@code null}
     *            when it cannot be established, empty when the kind publishes nothing
     * @return the dropped bindings, in the order they were bound
     */
    static List<String> removeHandlersForUnpublishedEvents(EObject item,
        Set<String> publishedSpellings)
    {
        List<String> removed = new ArrayList<>();
        if (publishedSpellings == null)
        {
            return removed;
        }
        for (EObject container : handlerContainersOf(item))
        {
            removed.addAll(removeUnpublishedFrom(container, publishedSpellings));
        }
        return removed;
    }

    /**
     * The objects an item's bindings can live in: its OWN {@code handlers} list and its ext-info's.
     * Both, never one: a {@code FormField}'s own list carries the events its BASE type publishes
     * while everything its ext-info type publishes binds INSIDE the node ({@code createHandler}
     * routes to {@code matched.owner}, and every concrete {@code ExtInfo} is an
     * {@code EventHandlerContainer}). Reading only the item answers about the smaller half - and
     * for a Group / Decoration / Addition, which are NOT {@code EventHandlerContainer}s at all,
     * about nothing.
     */
    private static List<EObject> handlerContainersOf(EObject item)
    {
        List<EObject> containers = new ArrayList<>(2);
        if (FormHandlerContainers.holdsHandlerList(item))
        {
            containers.add(item);
        }
        EObject ext = FormModelAccess.singleReference(item, FEATURE_EXT_INFO);
        if (ext != null && FormHandlerContainers.holdsHandlerList(ext))
        {
            containers.add(ext);
        }
        return containers;
    }

    /** Removes the bindings of {@code container} whose event is absent from the published set. */
    private static List<String> removeUnpublishedFrom(EObject container,
        Set<String> publishedSpellings)
    {
        List<String> removed = new ArrayList<>();
        List<EObject> doomed = new ArrayList<>();
        for (EObject handler : FormModelAccess.referenceList(container, KEY_HANDLERS))
        {
            List<String> spellings = FormEventBinding.eventSpellings(FormModelAccess.singleReference(handler, FEATURE_EVENT));
            if (spellings.isEmpty() || publishesAnyOf(publishedSpellings, spellings))
            {
                continue;
            }
            doomed.add(handler);
            removed.add(describeHandler(handler));
        }
        if (!doomed.isEmpty())
        {
            FormModelAccess.referenceList(container, KEY_HANDLERS).removeAll(doomed);
        }
        return removed;
    }

    /**
     * How a binding is named back to the caller: {@code "Event (Procedure)"}, or whichever half is
     * readable on its own, or {@code null} when neither is - there is nothing to report then.
     */
    private static String describeHandler(EObject handler)
    {
        List<String> spellings = FormEventBinding.eventSpellings(FormModelAccess.singleReference(handler, FEATURE_EVENT));
        String event = spellings.isEmpty() ? "" : spellings.get(0); //$NON-NLS-1$
        String procedure = FormModelValues.stringFeature(handler, FEATURE_NAME);
        if (procedure == null || procedure.isEmpty())
        {
            return event.isEmpty() ? null : event;
        }
        return event.isEmpty() ? procedure : event + " (" + procedure + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Whether any spelling of the bound event is one the element still publishes. */
    private static boolean publishesAnyOf(Set<String> publishedSpellings, List<String> spellings)
    {
        for (String spelling : spellings)
        {
            if (publishedSpellings.contains(spelling.toLowerCase(Locale.ROOT)))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Every spelling - English and Russian, lower-cased - of the events {@code container} publishes,
     * or {@code null} when the set cannot be established. Both spellings are collected because the
     * bound event carries both and a handler written in either language is the same subscription.
     *
     * <p>Same guards as {@link FormEventCatalog#availableEventNames}, for the same reason: an element whose ext-info
     * pairing is unreadable, or a union that did not fully resolve, answers nothing.</p>
     */
    private static Set<String> publishedEventSpellings(EObject container, Version version)
    {
        if (!FormPairingRules.publishesKnownEventSet(container))
        {
            return null; // NOSONAR null = unknown set (keep every binding), empty = publishes nothing (drop all)
        }
        EventUnion union = FormEventCatalog.availableEvents(container, version);
        if (!union.complete())
        {
            return null; // NOSONAR null = unknown set (keep every binding), empty = publishes nothing (drop all)
        }
        Set<String> spellings = new HashSet<>();
        for (AvailableEvent available : union.events())
        {
            for (String spelling : FormEventBinding.eventSpellings(available.event))
            {
                spellings.add(spelling.toLowerCase(Locale.ROOT));
            }
        }
        return spellings;
    }
}
