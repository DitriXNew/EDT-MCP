/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleKeys.canonicalizeCollectionKey;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleKeys.paddedKeyRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRuleKeys.unwritableKeyRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulePaths.validatePath;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesReport.renderPath;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.AUTHORABLE_RULES;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.FIELD_PATH;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.FIELD_RULE;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.KEY_DECISIONS;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesTool.REFUSED_RULES;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.compare.model.MergeRule;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Parses and normalizes a batch of decisions before changing the document. */
final class MergeRuleDecisions
{
    private MergeRuleDecisions()
    {
    }

    static String parse(List<JsonObject> rawDecisions, List<RequestedDecision> requested)
    {
        // The normalised path, not the raw one, and that is the point: two spellings the platform
        // reads as the same node - a type token against a feature name, a leading root marker,
        // padding around a key - arrive here as ONE path. See the refusal for what a duplicate
        // costs.
        Map<List<String>, Integer> firstSeenAt = new HashMap<>();
        for (int i = 0; i < rawDecisions.size(); i++)
        {
            ParsedDecision parsed = parseDecision(rawDecisions.get(i), i + 1);
            if (parsed.refusal != null)
            {
                return parsed.refusal;
            }
            Integer earlier = firstSeenAt.putIfAbsent(parsed.decision.path, i + 1);
            if (earlier != null)
            {
                return duplicatePathRefusal(earlier.intValue(), i + 1, parsed.decision.path);
            }
            requested.add(parsed.decision);
        }
        return null;
    }

    /**
     * Refuses two decisions in one call that address the SAME node.
     *
     * <h2>Why this is a refusal and not "the last one wins"</h2>
     * The document is a tree keyed by path, so a second decision on a path simply overwrites the
     * node the first one set. Only one rule reaches the file - and the report then counts what the
     * CALL carried, so it says "2 decisions recorded (2 new)" for a file holding one. This tool's
     * contract runs the other way: the report never claims more than happened. A silent overwrite
     * is also not a thing the caller can have meant, because there is no way to tell which of the
     * two they wanted; the array simply says two different things about one node.
     * <p>
     * <b>Both positions, and the path as this tool READ it.</b> The positions are what the caller
     * edits, and the normalised path is what makes a non-obvious collision legible - the two
     * spellings may look nothing alike in the request ({@code Catalog} and {@code catalogs} are
     * one collection) and rendering the raw input would leave the caller unable to see why they
     * collided. The rendered path is this tool's own text, built from keys that have already
     * passed every character check above.
     *
     * @param first the 1-based position of the decision that claimed the path
     * @param second the 1-based position of the decision that collided with it
     * @param path the normalised key chain below the root
     * @return the refusal
     */
    private static String duplicatePathRefusal(int first, int second, List<String> path)
    {
        return ToolResult.error("Nothing was written: decisions #" + first + " and #" + second //$NON-NLS-1$ //$NON-NLS-2$
            + " in '" + KEY_DECISIONS + "' both address " + renderPath(path) //$NON-NLS-1$ //$NON-NLS-2$
            + ". Only one rule can be recorded on a node, so the later one would silently " //$NON-NLS-1$
            + "overwrite the earlier and the report would count both as written. Send one " //$NON-NLS-1$
            + "decision per node - keep the rule you want and drop the other. Two keys that " //$NON-NLS-1$
            + "look different can still be one node: a collection is normalised to its model " //$NON-NLS-1$
            + "feature name, so 'Catalog' and 'catalogs' are the same address.").toJson(); //$NON-NLS-1$
    }

    /**
     * Parses and validates one requested decision.
     *
     * @param raw the decision object as sent
     * @param position its 1-based position, for the error message
     * @return the parsed decision, or the refusal explaining why it is not usable
     */
    private static ParsedDecision parseDecision(JsonObject raw, int position)
    {
        JsonElement ruleElement = raw.get(FIELD_RULE);
        if (ruleElement == null || !ruleElement.isJsonPrimitive())
        {
            return ParsedDecision.refused(ToolResult.error("Decision #" + position + " has no '" //$NON-NLS-1$ //$NON-NLS-2$
                + FIELD_RULE + "'. Each " + KEY_DECISIONS //$NON-NLS-1$
                + " element is {path, rule}, where rule is one of " //$NON-NLS-1$
                + String.join(", ", AUTHORABLE_RULES) + ".").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String rule = ruleElement.getAsString();
        String ruleRefusal = validateRuleLiteral(rule, position);
        if (ruleRefusal != null)
        {
            return ParsedDecision.refused(ruleRefusal);
        }

        return parsePath(raw, position, rule);
    }

    private static ParsedDecision parsePath(JsonObject raw, int position, String rule)
    {
        List<String> path = new ArrayList<>();
        JsonElement pathElement = raw.get(FIELD_PATH);
        if (pathElement == null || pathElement.isJsonNull())
        {
            // The widest rule this tool can write is the one it must never write by accident. An
            // absent (or misspelled, or null) 'path' used to leave the key chain empty, which is
            // the SAME chain an explicit [] produces - so a typo in the field name silently turned
            // a decision meant for one object into a rule over the whole configuration, and the
            // report called it a root decision as if that had been asked for. It is refused by
            // position, like every other malformed decision, and [] stays the one way to say
            // "everything".
            return ParsedDecision.refused(ToolResult.error("Decision #" + position + " has no '" //$NON-NLS-1$ //$NON-NLS-2$
                + FIELD_PATH + "'. Nothing was written. The whole configuration is addressed by an " //$NON-NLS-1$
                + "EXPLICIT empty array - {\"" + FIELD_PATH + "\": [], \"" + FIELD_RULE //$NON-NLS-1$ //$NON-NLS-2$
                + "\": \"" + rule + "\"} - so that a rule over everything is never the result of a " //$NON-NLS-1$ //$NON-NLS-2$
                + "missing field. For one collection send [\"commonModules\"], for one object " //$NON-NLS-1$
                + "[\"commonModules\", \"Main:Main:Main\"].").toJson()); //$NON-NLS-1$
        }
        if (!pathElement.isJsonArray())
        {
            return ParsedDecision.refused(ToolResult.error("Decision #" + position + " has a '" //$NON-NLS-1$ //$NON-NLS-2$
                + FIELD_PATH
                + "' that is not an array of keys. Send [] for the whole configuration, or the key " //$NON-NLS-1$
                + "chain below the root, e.g. ['commonModules','A:A:A'].").toJson()); //$NON-NLS-1$
        }
        ParsedDecision failure = parseSegments(pathElement.getAsJsonArray(), path, position);
        if (failure != null)
        {
            return failure;
        }
        if (!path.isEmpty() && MergeRulesDocument.ROOT_KEY.equals(path.get(0)))
        {
            // The chain is relative to the root; a caller who spelled the root marker out anyway
            // means the same node, so accept it rather than address a phantom child of the root.
            path.remove(0);
        }
        canonicalizeCollectionKey(path);
        String pathRefusal = validatePath(path, position);
        if (pathRefusal != null)
        {
            return ParsedDecision.refused(pathRefusal);
        }
        return ParsedDecision.parsed(new RequestedDecision(path, rule));
    }

    private static ParsedDecision parseSegments(JsonArray array, List<String> path, int position)
    {
        for (int index = 0; index < array.size(); index++)
        {
            JsonElement segment = array.get(index);
            // A key is TEXT the platform matches in the file. Every JSON scalar has a string
            // form, so accepting any primitive silently turned a number or a boolean into one
            // - [true] was recorded as Key="true" and reported as written, while EDT's reader
            // has no node called that and never would. The type is checked before the
            // conversion, and the refusal says which key it was, like every other malformed
            // decision this tool refuses by position.
            if (!segment.isJsonPrimitive() || !segment.getAsJsonPrimitive().isString())
            {
                return ParsedDecision.refused(ToolResult.error("Decision #" + position //$NON-NLS-1$
                    + ": key #" + (index + 1) + " in '" + FIELD_PATH + "' is " + segment //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ", which is not a string. A key is the text EDT matches against the " //$NON-NLS-1$
                    + "file - a collection's model feature name, or an object's three names - " //$NON-NLS-1$
                    + "so send it quoted: [] addresses the whole configuration, " //$NON-NLS-1$
                    + "['commonModules'] a collection, ['commonModules','A:A:A'] one object.") //$NON-NLS-1$
                    .toJson());
            }
            String key = segment.getAsString();
            if (key.isBlank())
            {
                return ParsedDecision.refused(ToolResult.error("Decision #" + position //$NON-NLS-1$
                    + ": key #" + (index + 1) + " in '" + FIELD_PATH //$NON-NLS-1$ //$NON-NLS-2$
                    + "' is blank. Every key must name something: [] addresses the whole " //$NON-NLS-1$
                    + "configuration, ['commonModules'] a collection, " //$NON-NLS-1$
                    + "['commonModules','A:A:A'] one object.").toJson()); //$NON-NLS-1$
            }
            String unwritable = unwritableKeyRefusal(key, position, index + 1);
            if (unwritable != null)
            {
                return ParsedDecision.refused(unwritable);
            }
            String padded = paddedKeyRefusal(key, position, index + 1);
            if (padded != null)
            {
                return ParsedDecision.refused(padded);
            }
            // Added exactly as accepted. There is no trim here any more: it removed only what
            // is at or below U+0020, so it cleaned an ASCII-padded key while leaving a
            // U+2003-padded one to be recorded and never applied - and either way the key
            // written was not the key sent. Both halves of that are now refusals.
            path.add(key);
        }
        return null;
    }

    private static String validateRuleLiteral(String rule, int position)
    {
        if (MergeRule.get(rule) == null)
        {
            return ToolResult.error("Decision #" + position + ": '" + rule + "' is not a merge rule. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "The file spells rules the way the platform does, in camel case - " //$NON-NLS-1$
                + String.join(", ", AUTHORABLE_RULES) //$NON-NLS-1$
                + " - not as a Java constant (GET_FROM_OTHER is not a rule literal).").toJson(); //$NON-NLS-1$
        }
        if (REFUSED_RULES.contains(rule))
        {
            return ToolResult.error("Decision #" + position + ": '" + rule + "' is refused. It names a " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "merge whose behaviour is configured elsewhere - a custom merge carries its own " //$NON-NLS-1$
                + "nested settings, an external-tool merge names the tool - so the bare literal " //$NON-NLS-1$
                + "would record a decision nobody made here. Set it in the comparison window; this " //$NON-NLS-1$
                + "tool authors " + String.join(", ", AUTHORABLE_RULES) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (!AUTHORABLE_RULES.contains(rule))
        {
            return ToolResult.error("Decision #" + position + ": '" + rule + "' is a merge rule this " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "tool does not author. It writes " + String.join(", ", AUTHORABLE_RULES) + ".").toJson(); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return null;
    }

    /** One validated decision on its way into the document. */
    static final class RequestedDecision
    {
        final List<String> path;

        final String rule;

        RequestedDecision(List<String> path, String rule)
        {
            this.path = path;
            this.rule = rule;
        }
    }

    /** Either a parsed decision or the refusal that explains why there is none. */
    private static final class ParsedDecision
    {
        private final RequestedDecision decision;

        private final String refusal;

        private ParsedDecision(RequestedDecision decision, String refusal)
        {
            this.decision = decision;
            this.refusal = refusal;
        }

        static ParsedDecision parsed(RequestedDecision decision)
        {
            return new ParsedDecision(decision, null);
        }

        static ParsedDecision refused(String refusal)
        {
            return new ParsedDecision(null, refusal);
        }
    }
}
