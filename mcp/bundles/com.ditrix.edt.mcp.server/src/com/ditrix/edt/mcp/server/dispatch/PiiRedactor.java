/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.dispatch;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.RegexBudget;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.ditrix.edt.mcp.server.utils.privacy.Pseudonymizer;
import com.ditrix.edt.mcp.server.utils.privacy.PiiRuleSet;
import com.ditrix.edt.mcp.server.utils.privacy.PiiRule;
import com.ditrix.edt.mcp.server.settings.PiiRedactionSettings;
import com.ditrix.edt.mcp.server.settings.PiiRuleSettings;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobRenderer;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/**
 * The PII redactor invoked at the single wire-serialization choke point
 * ({@code McpProtocolHandler}) on every tool result. It is a strict no-op unless
 * redaction is enabled AND the tool is flagged {@link IMcpTool#returnsInfobaseData()};
 * in every skip case it returns the SAME {@link String} reference it was given, so an
 * OFF / not-flagged / error / no-PII result stays byte-identical (the golden and the
 * flagged tools' {@code assert_no_diff} e2e stay green when redaction is off).
 * <p>
 * Detection is entirely data-driven: the hard-coded v1 name dictionary and content
 * patterns are gone, replaced by a user-configurable {@link PiiRuleSet}. The engine
 * walks the JSON tree and evaluates the enabled rules over each string leaf:
 * <ul>
 * <li>a {@link PiiRuleScope#NAME} (or {@link PiiRuleScope#BOTH}) rule whose regex
 * matches the enclosing JSON KEY - or, for the canonical {@code value} field of a
 * variable/evaluate DTO, its sibling {@code name} (or {@code variableName}, as {@code set_variable} answers) -
 * replaces the WHOLE value with the
 * rule's token;</li>
 * <li>a {@link PiiRuleScope#VALUE} (or {@code BOTH}) rule regex-replaces every matching
 * SPAN inside the string content.</li>
 * </ul>
 * Plain-text output uses the same value-content rules across the whole text;
 * NAME-only rules are skipped because plain text has no JSON keys.
 * The token per rule comes from {@link Pseudonymizer#token}: a {@code countable} rule
 * emits a stable {@code representation#hmac} pseudonym, a non-countable rule emits the
 * {@code representation} verbatim (a flat mask such as {@code [redacted]}). Every rule's
 * pattern is compiled once per pass and GUARDED: a syntactically invalid row is skipped,
 * never thrown, so one bad user rule cannot break redaction of the others.
 * <p>
 * The redaction core is pure and headless: {@link #apply(String, PiiRuleSet, String)} takes an
 * explicit rule set and salt so the whole engine is unit-testable without OSGi; the
 * production entry {@link #redactIfEnabled} resolves the enabled decision from
 * {@link PiiRedactionSettings} and the active rule table and salt from
 * {@link PiiRuleSettings} (the user-edited set, cached, with a bundled-default fallback).
 */
public final class PiiRedactor
{
    /** Canonical ToolResult success/error flag. */
    private static final String KEY_SUCCESS = "success"; //$NON-NLS-1$

    /** The DTO field holding a variable's / evaluation's serialized value. */
    private static final String KEY_VALUE = "value"; //$NON-NLS-1$

    /** The DTO field holding a variable's name (sibling classifier for {@code value}). */
    private static final String KEY_NAME = "name"; //$NON-NLS-1$

    /** The {@code set_variable} answer's name field: the sibling classifier when there is no {@code name}. */
    private static final String KEY_VARIABLE_NAME = "variableName"; //$NON-NLS-1$

    /** DTO field: value was truncated (describes the ORIGINAL value length). */
    private static final String KEY_TRUNCATED = "truncated"; //$NON-NLS-1$

    /** DTO field: original length before truncation. */
    private static final String KEY_FULL_LENGTH = "fullLength"; //$NON-NLS-1$

    /** The top-level field of a running job's answer that names the job. */
    private static final String KEY_JOB_ID = BackgroundJobPolling.KEY_JOB_ID;

    /** The row of a job report that names the job: the server's own handle, as {@link #KEY_JOB_ID} is in JSON. */
    private static final Pattern JOB_ID_ROW = Pattern.compile(
        "(?m)^\\| " + KEY_JOB_ID + " \\| [0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12} \\|$"); //$NON-NLS-1$ //$NON-NLS-2$

    /** Fallback tool name for the audit line when a tool reports none. */
    private static final String UNKNOWN_TOOL = "<unknown>"; //$NON-NLS-1$

    private PiiRedactor()
    {
        // Utility class
    }

    /**
     * The choke-point entry: redacts {@code result} when redaction is enabled and
     * {@code tool} is flagged {@link IMcpTool#returnsInfobaseData()}, otherwise returns
     * the same reference. The enabled decision (preference plus the
     * {@code EDT_MCP_PII_REDACTION} env kill-switch) is resolved by
     * {@link PiiRedactionSettings#isEnabled()}; the active rule table and the pseudonym
     * salt are resolved (user-edited value, cached, with a bundled-default fallback) by
     * {@link PiiRuleSettings}, so an operator's edits in the Privacy panel take effect on
     * the next tool result.
     *
     * @param tool the tool that produced the result (may be {@code null})
     * @param params the tool call parameters
     * @param result the tool's serialized result (may be {@code null})
     * @return the redacted JSON or text, or the original {@code result} reference when nothing
     *         is redacted
     */
    public static String redactIfEnabled(IMcpTool tool, Map<String, String> params, String result)
    {
        if (result == null || !PiiRedactionSettings.isEnabled())
        {
            return result;
        }
        if (tool == null || !tool.returnsInfobaseData(params))
        {
            return result;
        }
        if (isJsonErrorPayload(result))
        {
            return result;
        }
        Outcome outcome = redact(result, PiiRuleSettings.currentRuleSet(), PiiRuleSettings.currentSalt());
        if (outcome.count > 0)
        {
            logAudit(toolName(tool), outcome.count);
        }
        return outcome.text;
    }

    /**
     * The pure, headless-testable core. Evaluates {@code ruleSet} (with an HMAC key
     * derived from {@code salt}) over the JSON tree or plain text, redacting personal data. Returns the
     * SAME {@code result} reference whenever nothing is masked - an OFF / empty rule set,
     * or a zero-match pass all short-circuit to the original string (never a no-op
     * re-serialization). Plain text uses only value-content rules; JSON uses the tree walk.
     *
     * @param result the tool's serialized result (may be {@code null})
     * @param ruleSet the detection rules (may be {@code null} / empty - then a no-op)
     * @param salt the pseudonym salt (blank / {@code null} = per-pass random key)
     * @return the redacted JSON or text, or the original {@code result} reference
     */
    public static String apply(String result, PiiRuleSet ruleSet, String salt)
    {
        return redact(result, ruleSet, salt).text;
    }

    /**
     * The redaction pass behind {@link #apply}, additionally reporting the match count so
     * the production entry can emit a meta-only audit line.
     */
    static Outcome redact(String result, PiiRuleSet ruleSet, String salt)
    {
        try
        {
            return runPass(result, ruleSet, salt);
        }
        catch (RegexBudget.Stopped | StackOverflowError stopped)
        {
            // No partial result and no fallback to the original unredacted payload.
            return new Outcome(ToolResult.error("PII redaction stopped. Simplify the PII regex rules.").toJson(), 0); //$NON-NLS-1$
        }
    }

    private static Outcome runPass(String result, PiiRuleSet ruleSet, String salt)
    {
        if (result == null || ruleSet == null || ruleSet.isEmpty())
        {
            return new Outcome(result, 0);
        }
        // A polled job's report ends with its tool's own answer: that part is redacted as the direct answer is.
        int answer = result.indexOf(BackgroundJobRenderer.RESULT_HEADING);
        if (answer >= 0)
        {
            int start = answer + BackgroundJobRenderer.RESULT_HEADING.length();
            Outcome head = redactText(result.substring(0, start), ruleSet, salt);
            Outcome tail = runPass(result.substring(start), ruleSet, salt);
            return new Outcome(head.count + tail.count == 0 ? result : head.text + tail.text, head.count + tail.count);
        }
        JsonElement root;
        try
        {
            root = JsonParser.parseString(result);
        }
        catch (RuntimeException e)
        {
            return redactText(result, ruleSet, salt);
        }
        if (!JsonPass.isContainer(root))
        {
            // Gson also accepts unquoted text as a string primitive. Treat that as plain
            // text while preserving the existing no-op path for actual JSON scalars.
            if (JsonPass.isJsonString(root)
                && !result.stripLeading().startsWith("\"")) //$NON-NLS-1$
            {
                return redactText(result, ruleSet, salt);
            }
            return new Outcome(result, 0);
        }
        // The server's own job handle, not infobase data: a digit rule must not make it unusable.
        JsonElement jobId = root.isJsonObject() ? root.getAsJsonObject().remove(KEY_JOB_ID) : null;
        RuleEngine engine = new RuleEngine(ruleSet, new Pseudonymizer(salt));
        JsonPass pass = new JsonPass(engine);
        pass.redactElement(root, null);
        if (jobId != null)
        {
            root.getAsJsonObject().add(KEY_JOB_ID, jobId);
        }
        if (pass.count == 0)
        {
            // Nothing masked: return the ORIGINAL string so a zero-PII result stays
            // byte-identical (a Gson round-trip would reformat whitespace).
            return new Outcome(result, 0);
        }
        return new Outcome(GsonProvider.toJson(root), pass.count);
    }

    /**
     * Plain text has no enclosing keys: reuse only VALUE/BOTH rules, tokens and match counts.
     * Non-JSON results are rendered Markdown, so a token is escaped like a table cell.
     */
    private static Outcome redactText(String result, PiiRuleSet ruleSet, String salt)
    {
        RuleEngine engine = new RuleEngine(ruleSet, new Pseudonymizer(salt));
        Matcher handle = JOB_ID_ROW.matcher(result);
        if (!handle.find())
        {
            SpanResult spans = engine.redactValueSpans(result, MarkdownUtils::escapeForTable);
            return new Outcome(spans.count == 0 ? result : spans.text, spans.count);
        }
        SpanResult before = engine.redactValueSpans(result.substring(0, handle.start()), MarkdownUtils::escapeForTable);
        SpanResult after = engine.redactValueSpans(result.substring(handle.end()), MarkdownUtils::escapeForTable);
        int count = before.count + after.count;
        return new Outcome(count == 0 ? result : before.text + handle.group() + after.text, count);
    }

    /**
     * Whether {@code result} is a canonical ToolResult error payload
     * ({@code {"success":false,...}}). Mirrors the protocol handler's own detection: only
     * an explicit boolean {@code success==false} counts, so a successful result that
     * merely carries an {@code error} field is still redacted. Error payloads are skipped
     * because our errors are English tool text, not infobase data.
     *
     * @param result the serialized result (may be {@code null})
     * @return {@code true} if it is an error payload
     */
    static boolean isJsonErrorPayload(String result)
    {
        if (result == null)
        {
            return false;
        }
        try
        {
            JsonElement el = JsonParser.parseString(result);
            if (!el.isJsonObject())
            {
                return false;
            }
            JsonElement success = el.getAsJsonObject().get(KEY_SUCCESS);
            return success != null && success.isJsonPrimitive() && success.getAsJsonPrimitive().isBoolean()
                && !success.getAsBoolean();
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /** A single pass over one parsed payload, with one pseudonym map and match count. */
    private static final class JsonPass
    {
        private final RuleEngine engine;
        private int count;

        JsonPass(RuleEngine engine)
        {
            this.engine = engine;
        }

        /**
         * Recursively redacts string leaves of {@code node}, mutating the tree in place. For
         * an object, each string field is evaluated by its key (and the canonical
         * {@code value} field additionally by the sibling {@code name}); when a {@code value}
         * field is replaced its now-stale {@code truncated}/{@code fullLength} siblings are
         * dropped. Array string elements are evaluated by the array's enclosing key.
         */
        private void redactElement(JsonElement node, String enclosingKey)
        {
            if (node.isJsonObject())
            {
                redactObject(node.getAsJsonObject());
            }
            else if (node.isJsonArray())
            {
                redactArray(node.getAsJsonArray(), enclosingKey);
            }
        }

        /**
         * Redacts the fields of {@code obj} in place: each string field is evaluated by its
         * key (the sibling {@code name} is captured up front, so the ORIGINAL name still
         * classifies {@code value} even if the {@code name} field itself gets redacted);
         * container fields recurse with their key as the enclosing key.
         */
        private void redactObject(JsonObject obj)
        {
            String siblingName = stringField(obj, KEY_NAME);
            if (siblingName == null)
            {
                siblingName = stringField(obj, KEY_VARIABLE_NAME);
            }
            List<String> keys = new ArrayList<>(obj.keySet());
            for (String key : keys)
            {
                JsonElement child = obj.get(key);
                if (isJsonString(child))
                {
                    redactObjectStringField(obj, key, child.getAsString(), siblingName);
                }
                else if (isContainer(child))
                {
                    redactElement(child, key);
                }
            }
        }

        /**
         * Redacts one string field of {@code obj}: when the value changes it is written back,
         * and for the canonical {@code value} field the now-stale
         * {@code truncated}/{@code fullLength} siblings are dropped.
         */
        private void redactObjectStringField(JsonObject obj, String key, String original, String siblingName)
        {
            String redacted = redactString(key, original, siblingName);
            if (!redacted.equals(original))
            {
                obj.addProperty(key, redacted);
                if (KEY_VALUE.equals(key))
                {
                    // the truncated and fullLength markers describe the ORIGINAL value length -
                    // a pseudonym/mask changes it, so drop them or they lie.
                    obj.remove(KEY_TRUNCATED);
                    obj.remove(KEY_FULL_LENGTH);
                }
            }
        }

        /**
         * Redacts the elements of {@code arr} in place: string elements are evaluated by the
         * array's enclosing key (no sibling name), container elements recurse under the same
         * key.
         */
        private void redactArray(JsonArray arr, String enclosingKey)
        {
            for (int i = 0; i < arr.size(); i++)
            {
                JsonElement el = arr.get(i);
                if (isJsonString(el))
                {
                    String original = el.getAsString();
                    String redacted = redactString(enclosingKey, original, null);
                    if (!redacted.equals(original))
                    {
                        arr.set(i, new JsonPrimitive(redacted));
                    }
                }
                else if (isContainer(el))
                {
                    redactElement(el, enclosingKey);
                }
            }
        }

        /**
         * Redacts a single string value: a NAME-scope rule matching the key (or, for the
         * {@code value} field, the sibling name) replaces the WHOLE value with its token;
         * otherwise VALUE-scope rules regex-replace matching spans. Returns the same
         * {@code value} reference when nothing matches.
         */
        private String redactString(String key, String value, String siblingName)
        {
            if (value == null || value.isEmpty())
            {
                return value;
            }
            CompiledRule nameHit = engine.matchName(key);
            if (nameHit == null && KEY_VALUE.equals(key))
            {
                nameHit = engine.matchName(siblingName);
            }
            if (nameHit != null)
            {
                count++;
                return engine.pseudonymizer().token(nameHit.representation, nameHit.countable, value);
            }
            SpanResult spans = engine.redactValueSpans(value);
            if (spans.count > 0)
            {
                count += spans.count;
                return spans.text;
            }
            return value;
        }

        private String stringField(JsonObject obj, String key)
        {
            JsonElement el = obj.get(key);
            return isJsonString(el) ? el.getAsString() : null;
        }

        private static boolean isJsonString(JsonElement el)
        {
            return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
        }

        private static boolean isContainer(JsonElement el)
        {
            return el != null && (el.isJsonObject() || el.isJsonArray());
        }
    }

    private static String toolName(IMcpTool tool)
    {
        try
        {
            String name = tool.getName();
            return name != null ? name : UNKNOWN_TOOL;
        }
        catch (RuntimeException e)
        {
            return UNKNOWN_TOOL;
        }
    }

    private static void logAudit(String toolName, int redactionCount)
    {
        Log.info("PII redaction applied on tool '" + toolName + "': " + redactionCount //$NON-NLS-1$ //$NON-NLS-2$
            + " value(s) masked."); //$NON-NLS-1$
    }

    /**
     * A rule set compiled once for one redaction pass: the enabled rules split by surface
     * (name vs value content), each guarded so a bad regex is dropped, plus the pass's
     * pseudonymiser.
     */
    private static final class RuleEngine
    {
        private final List<CompiledRule> nameRules = new ArrayList<>();
        private final List<CompiledRule> valueRules = new ArrayList<>();
        private final RegexBudget budget = new RegexBudget();
        private final Pseudonymizer pseudonymizer;

        RuleEngine(PiiRuleSet ruleSet, Pseudonymizer pseudonymizer)
        {
            this.pseudonymizer = pseudonymizer;
            for (PiiRule rule : ruleSet.getRules())
            {
                register(rule);
            }
        }

        /**
         * Compiles and registers one rule row into the per-surface lists; a disabled rule
         * or one with an invalid regex is dropped without effect.
         */
        private void register(PiiRule rule)
        {
            if (!rule.isEnabled())
            {
                return;
            }
            if (rule.getRegex() != null && rule.getRegex().length() > RegexBudget.MAX_PATTERN_LENGTH)
            {
                throw new RegexBudget.Stopped();
            }
            Pattern pattern = safeCompile(rule.getRegex());
            if (pattern == null)
            {
                return; // a bad regex is skipped, never thrown - one bad row cannot break the rest
            }
            CompiledRule compiled = new CompiledRule(pattern, rule.isCountable(), rule.getRepresentation());
            if (rule.getScope().appliesToName())
            {
                nameRules.add(compiled);
            }
            if (rule.getScope().appliesToValue())
            {
                valueRules.add(compiled);
            }
        }

        Pseudonymizer pseudonymizer()
        {
            return pseudonymizer;
        }

        /** The first NAME-scope rule whose regex is found in {@code name}, or {@code null}. */
        CompiledRule matchName(String name)
        {
            if (name == null || name.isEmpty())
            {
                return null;
            }
            for (CompiledRule rule : nameRules)
            {
                if (budget.matcher(rule.pattern, name).find())
                {
                    return rule;
                }
            }
            return null;
        }

        /**
         * Replaces every VALUE-scope match span in {@code value} with its rule's token, in
         * rule order (a later rule sees the already-rewritten text). Returns the rewritten
         * text and the number of spans replaced (0 = untouched).
         */
        SpanResult redactValueSpans(String value)
        {
            return redactValueSpans(value, UnaryOperator.identity());
        }

        SpanResult redactValueSpans(String value, UnaryOperator<String> tokenFilter)
        {
            int[] count = {0};
            String out = value;
            for (CompiledRule rule : valueRules)
            {
                Matcher matcher = budget.matcher(rule.pattern, out);
                // replaceAll(Function) still interprets $ and \ in the returned text: quote it.
                out = matcher.replaceAll(mr -> {
                    count[0]++;
                    return Matcher.quoteReplacement(
                        tokenFilter.apply(pseudonymizer.token(rule.representation, rule.countable, mr.group())));
                });
            }
            return new SpanResult(out, count[0]);
        }

        private static Pattern safeCompile(String regex)
        {
            if (regex == null)
            {
                return null;
            }
            try
            {
                return RegexBudget.piiPattern(regex);
            }
            catch (RuntimeException e)
            {
                return null; // PatternSyntaxException (or any compile failure): isolate this row
            }
        }
    }

    /** One enabled rule compiled for a pass: its pattern plus how a hit is rendered. */
    private static final class CompiledRule
    {
        final Pattern pattern;
        final boolean countable;
        final String representation;

        CompiledRule(Pattern pattern, boolean countable, String representation)
        {
            this.pattern = pattern;
            this.countable = countable;
            this.representation = representation;
        }
    }

    /** The rewritten value and how many VALUE-scope spans were replaced. */
    private static final class SpanResult
    {
        final String text;
        final int count;

        SpanResult(String text, int count)
        {
            this.text = text;
            this.count = count;
        }
    }

    /** The redaction pass outcome: the (possibly rewritten) JSON or text and the total match count. */
    static final class Outcome
    {
        final String text;
        final int count;

        Outcome(String text, int count)
        {
            this.text = text;
            this.count = count;
        }
    }
}
