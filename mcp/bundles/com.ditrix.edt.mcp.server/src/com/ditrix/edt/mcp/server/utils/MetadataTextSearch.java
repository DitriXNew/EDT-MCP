/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/** Searches authored metadata and managed form items inside the caller's read transaction. */
public final class MetadataTextSearch
{
    public record Hit(String fqn, String field) {}

    private final String needle;
    private final String language;
    private final boolean includeFormItems;
    private final BooleanSupplier stop;
    private int openedForms;
    private int unavailableForms;
    private int unavailableObjects;

    public MetadataTextSearch(String text, String language, boolean includeFormItems, BooleanSupplier stop)
    {
        needle = text.toLowerCase(Locale.ROOT);
        this.language = language;
        this.includeFormItems = includeFormItems;
        this.stop = stop;
    }

    public int openedForms()
    {
        return openedForms;
    }

    public int unavailableCount()
    {
        return unavailableForms + unavailableObjects;
    }

    public int unavailableForms()
    {
        return unavailableForms;
    }

    public int unavailableObjects()
    {
        return unavailableObjects;
    }

    public void search(MdObject root, Consumer<Hit> accept)
    {
        var pending = new ArrayDeque<MdObject>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<MdObject, Boolean>());
        pending.add(root);
        while (!pending.isEmpty() && !stop.getAsBoolean())
        {
            MdObject owner = pending.removeFirst();
            if (owner.eIsProxy() || !seen.add(owner))
            {
                unavailableObjects++;
                continue;
            }
            inspect(owner, accept);
            for (EObject child : PersistedContents.descendants(owner, stop))
            {
                if (stop.getAsBoolean())
                {
                    return;
                }
                if (child instanceof MdObject member)
                {
                    inspect(member, accept);
                }
            }
            if (stop.getAsBoolean())
            {
                return;
            }
            // ownsChildren includes ReferencedTopObjects and subsystem children, excluding membership lists.
            for (var ref : MetadataOrdering.collections(owner))
            {
                if (!ref.isContainment() && MetadataOrdering.ownsChildren(owner, ref))
                {
                    var children = MetadataOrdering.members(owner, ref);
                    for (int n = 0; n < children.size(); n++)
                    {
                        if (stop.getAsBoolean())
                        {
                            return;
                        }
                        pending.addLast(children.get(n));
                    }
                }
            }
        }
    }

    private void inspect(MdObject member, Consumer<Hit> accept)
    {
        String name = member.getName();
        if (name == null || name.isBlank())
        {
            return;
        }
        String field = matches(name) ? "Name" : matches(member.getComment()) ? "Comment"
            : translation(member.getSynonym().map(), "Synonym");
        if (field != null)
        {
            String address = member instanceof Subsystem subsystem
                ? SubsystemUtils.confirmedChainFqn(subsystem) : MetadataNodeResolver.addressOf(member);
            if (address == null)
            {
                unavailableObjects++;
                return;
            }
            accept.accept(new Hit(address, field));
        }
        if (includeFormItems && member instanceof BasicForm form && !stop.getAsBoolean())
        {
            searchForm(form, MetadataNodeResolver.addressOf(member), field == null, accept);
        }
    }

    private void searchForm(BasicForm form, String address, boolean checkTitle, Consumer<Hit> accept)
    {
        EObject content = FormElementWriter.getEditableForm(form);
        if (content == null || content.eIsProxy())
        {
            unavailableForms++;
            return;
        }
        openedForms++;
        if (stop.getAsBoolean())
        {
            return;
        }
        if (checkTitle)
        {
            String title = translation(FormStructureReader.titlesOf(content), "Title");
            if (title != null)
            {
                accept.accept(new Hit(address, title));
            }
        }
        for (EObject item : PersistedContents.descendants(content, stop))
        {
            if (stop.getAsBoolean())
            {
                return;
            }
            if (!(item instanceof FormItem))
            {
                continue;
            }
            String name = FormModelValues.stringFeature(item, FormModelNames.FEATURE_NAME);
            var kind = FormMemberKinds.addressableKind(item);
            if (kind == null || name == null || name.isBlank())
            {
                continue;
            }
            String field = matches(name) ? "Name" : translation(FormStructureReader.titlesOf(item), "Title");
            if (field != null)
            {
                accept.accept(new Hit(address + "." + FormAddressKinds.englishTokenOf(kind) + "." + name, field));
            }
        }
    }

    private String translation(Map<String, String> values, String field)
    {
        for (var entry : values.entrySet())
        {
            if (stop.getAsBoolean())
            {
                return null;
            }
            if ((language == null || language.isBlank() || language.equalsIgnoreCase(entry.getKey()))
                && matches(entry.getValue()))
            {
                return field + " (" + entry.getKey() + ")";
            }
        }
        return null;
    }

    private boolean matches(String value)
    {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }
}
