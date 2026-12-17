/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FieldListEntries.parse;
import static com.ditrix.edt.mcp.server.utils.FieldListEntries.readEntries;
import static com.ditrix.edt.mcp.server.utils.FieldListSupport.MAX_LISTED;
import static com.ditrix.edt.mcp.server.utils.FieldListSupport.addressOf;
import static com.ditrix.edt.mcp.server.utils.FieldListSupport.eligibleAddresses;
import static com.ditrix.edt.mcp.server.utils.FieldOffers.fieldsOf;
import static com.ditrix.edt.mcp.server.utils.FieldOffers.find;
import static com.ditrix.edt.mcp.server.utils.FieldOffers.isOffered;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.FieldListEntries.Target;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.SourceType;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.google.gson.JsonElement;

/** Resolves a complete list before exposing any field ids to the caller. */
final class FieldListResolution
{
    private FieldListResolution() { }

    private static final String KEY_FIELDS_RULE = "EDT offers every field of the table as a key field " //$NON-NLS-1$
        + "except its fixed Ref field"; //$NON-NLS-1$

    private static final String INPUT_BY_STRING_RULE = "EDT offers a standard attribute (Code / Description " //$NON-NLS-1$
        + "/ Number) only while its length (codeLength / descriptionLength / numberLength) is not 0, and an " //$NON-NLS-1$
        + "attribute only when it has a single String or Number type and is indexed (indexing other than " //$NON-NLS-1$
        + "DontIndex); a task's addressing attribute is never accepted, because EDT's validator rejects it"; //$NON-NLS-1$

    private static final String DATA_LOCK_RULE = "EDT offers a field for data locking only when it can " //$NON-NLS-1$
        + "be locked: a String field needs a non-zero length, a ValueStorage or TypeDescription field never " //$NON-NLS-1$
        + "qualifies, and a standard field only while the object has it (a Code / Description / Number " //$NON-NLS-1$
        + "with a non-zero length, a Parent on a hierarchical object, an IsFolder on a hierarchical catalog " //$NON-NLS-1$
        + "of HierarchyFoldersAndItems or a hierarchical chart of characteristic types, an Owner on a " //$NON-NLS-1$
        + "subordinate one, an ActionPeriodIsBasic while actionPeriodUse is true)"; //$NON-NLS-1$

    private static final String INPUT_BY_STRING_VALIDATOR_RULE = "EDT's property editor offers it, but EDT's " //$NON-NLS-1$
        + "validator accepts a derived input-by-string field only from an attribute or a common attribute and " //$NON-NLS-1$
        + "marks anything else - a task's addressing attribute - as an error"; //$NON-NLS-1$

    private static final String DATA_LOCK_VALIDATOR_RULE = "EDT's property editor offers it, but EDT's validator " //$NON-NLS-1$
        + "accepts an exchange plan's Code and Description for data locking only while their length " //$NON-NLS-1$
        + "(codeLength / descriptionLength) is not 0, never its ExchangeDate, and marks such an entry as an " //$NON-NLS-1$
        + "error"; //$NON-NLS-1$

    static String resolveEntries(EObject owner, EStructuralFeature feature, String property, JsonElement value,
        List<String> fieldIdsOut, String ownerAddress, SourceType source)
    {
        List<String> entries = new ArrayList<>();
        String shapeError = readEntries(property, value, entries);
        if (shapeError != null)
        {
            return shapeError;
        }
        if (entries.isEmpty())
        {
            return null;
        }
        List<Field> fields = fieldsOf(owner);
        if (fields.isEmpty())
        {
            // Unknown, not "nothing offered": derived data EDT has not built yet.
            return "EDT has not computed the fields of " + ownerAddress + " yet, so '" + entries.get(0) //$NON-NLS-1$ //$NON-NLS-2$
                + "' cannot be checked. Nothing was written; retry in a moment (an empty list, [], needs " //$NON-NLS-1$
                + "no check)."; //$NON-NLS-1$
        }
        List<String> offered = eligibleAddresses(owner, feature);
        List<String> current = currentAddresses(owner, feature);
        return new Selection((MdObject)owner, ownerAddress, property, source, fields, offered, current)
            .resolveAll(entries, fieldIdsOut);
    }

    private record Selection(MdObject owner, String ownerAddress, String property, SourceType source,
        List<Field> fields, List<String> offered, List<String> current)
    {
        String resolveAll(List<String> entries, List<String> fieldIdsOut)
        {
            List<String> ids = new ArrayList<>();
            List<String> spellings = new ArrayList<>();
            for (String entry : entries)
            {
                String error = add(entry, ids, spellings);
                if (error != null) return error;
            }
            fieldIdsOut.addAll(ids);
            return null;
        }

        private String add(String entry, List<String> ids, List<String> spellings)
        {
            Target target = new Target();
            String parseError = parse(entry, owner, ownerAddress, property, target);
            if (parseError != null)
            {
                return parseError + offeredSentence(property, ownerAddress, offered);
            }
            Field match = find(fields, target.kind, target.name);
            if (match == null)
            {
                return missing(entry, target);
            }
            if (!isOffered(owner, match, source)) return refused(entry, match);
            String id = fieldIdOf(match);
            int earlier = ids.indexOf(id);
            if (earlier >= 0)
            {
                return "'" + property + "' names the field " + addressOf(match) + " twice (as '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + spellings.get(earlier) + "' and as '" + entry + "'). Give each field once."; //$NON-NLS-1$ //$NON-NLS-2$
            }
            ids.add(id);
            spellings.add(entry);
            return null;
        }

        private String missing(String entry, Target target)
        {
            String why = containsIgnoreCase(current, target.canonical)
                ? "' is in the current list, but " + ownerAddress //$NON-NLS-1$
                    + " no longer has that field - drop it from the list." //$NON-NLS-1$
                : "': " + ownerAddress + " has no field '" + target.kind + '.' + target.name //$NON-NLS-1$ //$NON-NLS-2$
                    + "' (a field is named by its programmatic Name, never by its synonym)."; //$NON-NLS-1$
            return "'" + entry + why + offeredSentence(property, ownerAddress, offered); //$NON-NLS-1$
        }

        private String refused(String entry, Field match)
        {
            String address = addressOf(match);
            boolean inCurrent = address != null && containsIgnoreCase(current, address);
            String why;
            String rule;
            if (match.getSourceTypes().contains(source))
            {
                // EDT's editor offers it and only its validator rejects it (validatorRejects): saying
                // "no longer offered" would contradict the rule printed right after it.
                why = inCurrent
                    ? "' is in the current list, but EDT's validator rejects it in '" + property //$NON-NLS-1$
                        + "' - drop it. " //$NON-NLS-1$
                    : "' is a field of " + ownerAddress + " that EDT's validator rejects in '" + property //$NON-NLS-1$ //$NON-NLS-2$
                        + "'. "; //$NON-NLS-1$
                rule = source == SourceType.INPUT_BY_STRING ? INPUT_BY_STRING_VALIDATOR_RULE
                    : DATA_LOCK_VALIDATOR_RULE;
            }
            else
            {
                why = inCurrent
                    ? "' is in the current list, but EDT no longer offers it for '" + property + "' - drop it. " //$NON-NLS-1$ //$NON-NLS-2$
                    : "' is a field of " + ownerAddress + ", but EDT does not offer it for '" + property + "'. "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                rule = ruleOf(source);
            }
            return "'" + entry + why + rule + '.' + offeredSentence(property, ownerAddress, offered); //$NON-NLS-1$
        }

        /** The rule EDT offers a field for the list of {@code source} by, as a refusal quotes it. */
        private static String ruleOf(SourceType source)
        {
            if (source == SourceType.EDB_TABLE_KEY_FIELDS)
            {
                return KEY_FIELDS_RULE;
            }
            return source == SourceType.INPUT_BY_STRING ? INPUT_BY_STRING_RULE : DATA_LOCK_RULE;
        }

        /** {@code prefix + ":" + name} - the model's own derived fieldId, computed when it is not set. */
        private static String fieldIdOf(Field field)
        {
            String id = field.getFieldId();
            return id != null ? id : field.getFieldIdPrefix() + ':' + field.getName();
        }

        private static String offeredSentence(String property, String ownerAddress, List<String> offered)
        {
            return offered.isEmpty()
                ? " EDT offers no field of " + ownerAddress + " for '" + property + "' right now." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                : " Offered for '" + property + "': " + Pagination.boundedListing(offered, MAX_LISTED) + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        private static boolean containsIgnoreCase(List<String> values, String value)
        {
            for (String candidate : values)
            {
                if (candidate.equalsIgnoreCase(value))
                {
                    return true;
                }
            }
            return false;
        }
    }

    /** The addresses the list holds now; an unreadable list only loses the "drop it" wording. */
    private static List<String> currentAddresses(EObject owner, EStructuralFeature feature)
    {
        List<String> addresses = new ArrayList<>();
        try
        {
            Object value = owner.eGet(feature);
            if (value instanceof EList<?>)
            {
                for (Object element : (EList<?>)value)
                {
                    String address = addressOf(element);
                    if (address != null)
                    {
                        addresses.add(address);
                    }
                }
            }
        }
        catch (RuntimeException e)
        {
            // only the wording of a refusal depends on it
        }
        return addresses;
    }
}
