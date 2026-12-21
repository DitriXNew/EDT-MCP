/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.compare;

import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesArguments.blankWriteParameterRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesArguments.nonObjectDecisionRefusal;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesArguments.suppliedWriteOnlyParameters;
import static com.ditrix.edt.mcp.server.tools.compare.MergeRulesRead.read;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.LocationScrubber;
import com.ditrix.edt.mcp.server.protocol.JsonArrayArguments;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.Pagination;
import com.google.gson.JsonObject;

/**
 * Reads and authors EDT's merge-rules file - the sparse document of per-node merge decisions a
 * configuration comparison saves, and re-applies when a comparison is launched with it.
 * <p>
 * <b>THREE outcomes, and the answer always says which one ran.</b> Decisions are addressed by
 * NAMES, not by internal node ids, so the DOCUMENT can be authored with no comparison running at
 * all - which is the scenario this exists for: prepare the decisions, then open the comparison
 * window once, already carrying them. That freedom belongs to the document, not to every
 * container it can be put in: an {@code .xml} needs nothing, a {@code .zip} needs a live
 * comparison to name its entry (see below). And a file written without a comparison has NOT been
 * checked against what each node actually allows, and reporting it as if it had is exactly the
 * class of lie this plugin keeps removing. A comparison answers TWO separable things - its
 * ADDRESS, known as soon as the session is found, and a RULE VERDICT, which needs a FINISHED tree
 * - so there are three outcomes and not two:
 * <ul>
 * <li><b>no comparison answered</b> - the file is authored from names and the report says
 * NOT VALIDATED, naming {@code compare_configurations} as the way to get validation; a
 * {@code .zip} target is refused outright, because its entry name is unknowable;</li>
 * <li><b>a comparison answered, its tree could not be read</b> - the address is known, so a
 * {@code .zip} still gets its own entry name, but no rule was checked. With no
 * {@code comparisonId} the write proceeds and the report says NOT VALIDATED, naming the
 * comparison that supplied the address; with a {@code comparisonId} it is REFUSED, because a
 * checked file is what the caller asked for;</li>
 * <li><b>a comparison answered with a FINISHED tree</b> - every rule is checked against the rules
 * its node allows before anything is written, and an illegal rule is refused naming the node, the
 * rule and the allowed set.</li>
 * </ul>
 * The three are never mixed silently, and nothing is written until EVERY decision has passed:
 * a half-applied set would be a file whose contents nobody chose.
 * <p>
 * <b>Two containers, and which one the platform reads depends on its version.</b> EDT 2026.1
 * reads a merge-settings file from {@code .xml} or {@code .zip}; EDT 2026.2 reads a {@code .zip}
 * ALONE and refuses an {@code .xml} with its own assertion (see {@link com.ditrix.edt.mcp.server.utils.compare.MergeRulesCodec}). A zip
 * is addressed, and by exactly one thing: the STRING
 * {@code <mainProject>_<otherProject>_<ancestorProject>}, case for case, as
 * {@code MergeRulesSnapshot#mergeRulesEntryId} spells it. EDT restores the entry under that name
 * and silently ignores an archive whose entry is named anything else. Two consequences, and both
 * are stated to callers rather than left to be discovered. It is NOT tied to one comparison run -
 * a later comparison of the same three projects, over different revisions, reads the same entry -
 * so the risk a zip carries is stale decisions applied again, not decisions quietly dropped. And
 * the name is a bare concatenation over a separator project names may themselves contain, so it
 * is NOT injective: the triples {@code (A_B, C, D)} and {@code (A, B_C, D)} both spell
 * {@code A_B_C_D}. "No other comparison can find this file" is therefore not something this tool
 * says; what holds is the one direction - a comparison whose own three names spell a DIFFERENT
 * string finds nothing here. The name is only knowable from a live comparison, so a zip target
 * with none is REFUSED rather than filled with a guess; the alternative that refusal names is
 * {@code .xml}, whose one limitation is stated in the report instead of being hidden: it is not
 * read by EDT 2026.2.
 * <p>
 * <b>Which container is chosen by {@code filePath}, and by nothing else.</b> Passing a
 * {@code comparisonId} does not turn an {@code .xml} target into a zip; it asks for validation.
 * On EDT 2026.2 that makes the useful path a TWO-RUN one: start a comparison, WAIT until its tree
 * has FINISHED - a named comparison whose tree cannot be read is refused, and an unnamed one is
 * written unvalidated - take its id, write the {@code .zip} (which is now addressed and
 * validated), let that comparison go, and start the next comparison over the same projects with
 * {@code mergeRulesFile} pointing at it.
 * <p>
 * <b>This tool cannot merge.</b> It reads and writes a settings file; running the merge stays a
 * human action in the comparison window. It never receives the comparison manager, only the
 * narrow authority below, which answers exactly one question - which rules a node allows.
 * <p>
 * <b>Rule literals are the platform's wire literals</b> ({@code GetFromOther}, {@code DoNotMerge},
 * ...) and are parsed with {@code MergeRule.get(literal)}. The Java constant spelling
 * ({@code GET_FROM_OTHER}) is NOT a literal and is rejected with the correct spelling named.
 */
public class MergeRulesTool implements IMcpTool
{
    public static final String NAME = "merge_rules"; //$NON-NLS-1$

    /** Parameter: which half of the tool to run. */
    static final String KEY_MODE = "mode"; //$NON-NLS-1$

    /** Parameter: the merge-rules file to read, or to write. */
    static final String KEY_FILE_PATH = "filePath"; //$NON-NLS-1$

    /** Parameter: an existing rules file whose content the write starts from. */
    static final String KEY_BASED_ON = "basedOn"; //$NON-NLS-1$

    /** Parameter: the decisions to record. */
    static final String KEY_DECISIONS = "decisions"; //$NON-NLS-1$

    /** Parameter: the live comparison to validate against. */
    static final String KEY_COMPARISON_ID = "comparisonId"; //$NON-NLS-1$

    /** Value of {@link #KEY_MODE}: parse a rules file and report its decisions. */
    static final String MODE_READ = "read"; //$NON-NLS-1$

    /** Value of {@link #KEY_MODE}: record decisions into a rules file. */
    static final String MODE_WRITE = "write"; //$NON-NLS-1$

    /** Field of one {@link #KEY_DECISIONS} element: the key chain below the root. */
    static final String FIELD_PATH = "path"; //$NON-NLS-1$

    /** Field of one {@link #KEY_DECISIONS} element: the merge-rule literal. */
    static final String FIELD_RULE = "rule"; //$NON-NLS-1$

    /** Default cap on reported decision rows. */
    private static final int DEFAULT_LIMIT = 200;

    /**
     * Rule literals this tool will author. The four that are a plain choice between the sides;
     * the platform's other two are refused, see {@link #REFUSED_RULES}.
     */
    static final List<String> AUTHORABLE_RULES = List.of("GetFromOther", "DoNotMerge", //$NON-NLS-1$ //$NON-NLS-2$
        "MergePrioritizingMain", "MergePrioritizingOther"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Rule literals refused unconditionally, in either mode. Both name a merge that is CONFIGURED
     * elsewhere and not by the rule alone - a custom merge carries its own nested settings, and an
     * external-tool merge names a tool and hands it the content - so writing the bare literal
     * would record a decision whose actual behaviour nobody chose here.
     */
    static final List<String> REFUSED_RULES = List.of("CustomMerge", "MergeUsingExternalTool"); //$NON-NLS-1$ //$NON-NLS-2$

    /** Input schema of {@link #KEY_DECISIONS}; {@code path} has no minItems because [] is the whole configuration. */
    private static final String DECISIONS_SCHEMA = "{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{" //$NON-NLS-1$
        + "\"path\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}," //$NON-NLS-1$
        + "\"rule\":{\"type\":\"string\",\"enum\":[\"" + String.join("\",\"", AUTHORABLE_RULES) + "\"]}}," //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        + "\"required\":[\"path\",\"rule\"],\"additionalProperties\":false}}"; //$NON-NLS-1$

    /**
     * The parameters {@link #MODE_WRITE} takes and {@link #MODE_READ} does not, in the order
     * {@link #getInputSchema()} declares them - so a call carrying several of them is told about
     * them in the order it could read them off the schema. Named in one place because the refusal
     * and the presence test have to agree about which parameters the promise covers.
     */
    static final List<String> WRITE_ONLY_PARAMETERS =
        List.of(KEY_BASED_ON, KEY_DECISIONS, KEY_COMPARISON_ID);

    private final MergeRuleAuthoritySupplier authoritySupplier;

    /**
     * Asks the destructive-consent gate. A package-private SEAM, the same one
     * {@code DeleteMetadataTool} and {@code ModifyMetadataTool} use: the production default
     * delegates to {@link DestructiveConsentGate#getInstance()}, which stays a singleton, while a
     * unit test substitutes a requester answering REJECT / TIMEOUT to prove the file on the target
     * path is left byte for byte - or one that fails outright, to prove the gate is never reached
     * on a path that writes nothing.
     */
    @FunctionalInterface
    interface ConsentRequester
    {
        /**
         * @param toolName the gated tool's name
         * @param preview what the user is being asked to authorize
         * @return the verdict
         */
        DestructiveConsentGate.ConsentDecision request(String toolName, ConsentPreview preview);
    }

    private final ConsentRequester consentRequester;

    /**
     * Creates the tool with the production authority - the one that asks a live comparison, over
     * {@link com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine}, which rules each node allows.
     * <p>
     * The authority answers RULES only for a comparison whose tree has FINISHED. It still answers
     * the comparison's ADDRESS - the id and the zip entry name - while the tree is still building
     * or while EDT's comparison service is away, because that is a fact about the handle and needs
     * no tree. With no comparison at all it answers nothing. Either way the write is authored from
     * names and reported as NOT VALIDATED, which is the honest degradation, never a
     * validated-looking answer.
     */
    public MergeRulesTool()
    {
        this(new EngineRuleAuthority(), MergeRulesTool::askTheGate);
    }

    /**
     * Creates the tool with the authority that answers which rules a node allows. This is the
     * single wiring point for the comparison facade: the tool never sees the comparison manager
     * itself, only this one question.
     *
     * @param authoritySupplier resolves the authority for a comparison id (or for whatever
     *            comparison is live, when the id is {@code null}), never {@code null}
     */
    public MergeRulesTool(MergeRuleAuthoritySupplier authoritySupplier)
    {
        this(authoritySupplier, MergeRulesTool::askTheGate);
    }

    /**
     * Test seam constructor: the authority AND the consent source.
     *
     * @param authoritySupplier resolves the authority for a comparison id, never {@code null}
     * @param consentRequester the consent source to use instead of the singleton gate
     */
    MergeRulesTool(MergeRuleAuthoritySupplier authoritySupplier, ConsentRequester consentRequester)
    {
        this.authoritySupplier = authoritySupplier;
        this.consentRequester = consentRequester;
    }

    /**
     * The production consent source. A named method rather than a lambda so the two public
     * constructors install the SAME thing and neither can drift into asking a different gate.
     *
     * @param tool the gated tool's name
     * @param preview what the user is being asked to authorize
     * @return the verdict
     */
    private static DestructiveConsentGate.ConsentDecision askTheGate(String tool,
        ConsentPreview preview)
    {
        return DestructiveConsentGate.getInstance().requireConsent(tool, preview);
    }

    /**
     * The supplier this instance will consult. Exists so a test can pin WHICH supplier the
     * shipped, no-argument constructor installs: a tool that advertises validation while holding
     * a supplier that can never answer would advertise a mode nothing can enter, and no
     * behavioural test run without EDT can tell the two suppliers apart.
     *
     * @return the supplier, never {@code null}
     */
    MergeRuleAuthoritySupplier authoritySupplier()
    {
        return authoritySupplier;
    }

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Read or author EDT's merge-rules file - the per-node decisions a configuration " //$NON-NLS-1$
            + "comparison saves and re-applies when it is launched. Which container to write is " //$NON-NLS-1$
            + "chosen by filePath: '.xml' needs NO running comparison but is read by EDT 2026.1 " //$NON-NLS-1$
            + "only, while the '.zip' both versions read carries an entry named after the " //$NON-NLS-1$
            + "comparison's three project names, so it needs a live comparison and is refused " //$NON-NLS-1$
            + "without one. Validation has THREE outcomes: a comparison whose tree is FINISHED " //$NON-NLS-1$
            + "checks every rule against what its node allows and refuses an illegal one; a " //$NON-NLS-1$
            + "comparison that answers but whose tree cannot be read yet names a zip's entry " //$NON-NLS-1$
            + "without checking anything, reported NOT VALIDATED - or refused outright when you " //$NON-NLS-1$
            + "passed comparisonId; with no comparison at all the file is authored from names, " //$NON-NLS-1$
            + "also NOT VALIDATED. Never merges anything - running the merge stays a human " //$NON-NLS-1$
            + "action in the comparison window. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('merge_rules')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .enumProperty(KEY_MODE,
                "'read' parses a rules file and reports its decisions; 'write' records decisions " //$NON-NLS-1$
                    + "into one (required).", //$NON-NLS-1$
                true, MODE_READ, MODE_WRITE)
            .stringProperty(KEY_FILE_PATH, AllowedRoots.describe(
                "Merge-rules file (required). read: the file to parse, " //$NON-NLS-1$
                    + "'.xml' or the '.zip' a comparison saves - the extension's CASE does not " //$NON-NLS-1$
                    + "matter, '.ZIP' is read. write: this is what picks the container, and here " //$NON-NLS-1$
                    + "the extension must be spelled in LOWER CASE, because EDT's own reader " //$NON-NLS-1$
                    + "compares it exactly and would refuse the file inside the launch. '.zip' is " //$NON-NLS-1$
                    + "read by every supported EDT and holds an entry named after the " //$NON-NLS-1$
                    + "comparison's three PROJECT names, so it needs a live comparison and is " //$NON-NLS-1$
                    + "refused without one; '.xml' needs none and is read by EDT 2026.1 only. An " //$NON-NLS-1$
                    + "existing file is OVERWRITTEN only when 'basedOn' names that SAME file, " //$NON-NLS-1$
                    + "whose decisions are carried into the file that REPLACES it; any other " //$NON-NLS-1$
                    + "write over an existing file is refused so decisions are never silently " //$NON-NLS-1$
                    + "discarded."), //$NON-NLS-1$
                true)
            .stringProperty(KEY_BASED_ON, AllowedRoots.describe(
                "write: an existing rules file to start from, so its decisions and payload are " //$NON-NLS-1$
                    + "kept and yours are merged in (optional; '.xml' or '.zip', case-" //$NON-NLS-1$
                    + "insensitive - it is only read, never handed to EDT)")) //$NON-NLS-1$
            .property(KEY_DECISIONS,
                "write: the decisions to record, as [{path, rule}]. 'path' is the key chain below " //$NON-NLS-1$
                    + "the root - [] = the whole configuration, ['commonModules'] = a whole " //$NON-NLS-1$
                    + "collection (the EMF feature name; a metadata type token in either " //$NON-NLS-1$
                    + "language, 'Catalog' or 'Catalogs' or the Russian form, is translated to " //$NON-NLS-1$
                    + "it), ['commonModules','Main:Main:Main'] = one " //$NON-NLS-1$
                    + "object, keyed by its name on the main, other and ancestor sides joined by " //$NON-NLS-1$
                    + "':' with 'NONE' for a side that has no such object. 'rule' is one of " //$NON-NLS-1$
                    + "GetFromOther, DoNotMerge, MergePrioritizingMain, MergePrioritizingOther.", //$NON-NLS-1$
                DECISIONS_SCHEMA)
            .stringProperty(KEY_COMPARISON_ID,
                "write: validate every rule against this live comparison before writing " //$NON-NLS-1$
                    + "(optional). Validation needs a FINISHED tree: naming a comparison whose " //$NON-NLS-1$
                    + "tree cannot be read yet is REFUSED, never quietly downgraded, because you " //$NON-NLS-1$
                    + "asked for a checked file. Omitted = validate against the running " //$NON-NLS-1$
                    + "comparison when its tree is finished, otherwise author unvalidated and " //$NON-NLS-1$
                    + "say so.") //$NON-NLS-1$
            .integerProperty(McpKeys.LIMIT, "Max decision rows to report; default 200, max 1000 (optional)") //$NON-NLS-1$
            .build();
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String missing = JsonUtils.requireArguments(params, KEY_MODE, KEY_FILE_PATH);
        if (missing != null)
        {
            return missing;
        }
        String mode = JsonUtils.extractStringArgument(params, KEY_MODE);
        String filePath = JsonUtils.extractStringArgument(params, KEY_FILE_PATH);
        String basedOn = JsonUtils.extractStringArgument(params, KEY_BASED_ON);
        String comparisonId = JsonUtils.extractStringArgument(params, KEY_COMPARISON_ID);
        List<JsonObject> decisions = JsonArrayArguments.extractObjectArray(params, KEY_DECISIONS);
        int limit = Pagination.clampLimit(JsonUtils.extractIntArgument(params, McpKeys.LIMIT, DEFAULT_LIMIT),
            Pagination.MAX_LIMIT);

        if (MODE_READ.equals(mode))
        {
            // Judged by what the caller SUPPLIED, and by nothing about the value.
            //
            // The refusal below promises that a write-only parameter is refused rather than
            // ignored, and that promise is about SUPPLY - "you sent a parameter this mode does not
            // take". Every test of the VALUE that has stood here was narrower than the promise,
            // and each one let some payload through as "absent": judging 'decisions' by the
            // extracted list read '"decisions":[null]' as absent, because the shared extractor
            // keeps only JSON objects and drops the rest without a word; widening that to write
            // mode's malformed-element rule still read '[]', an object and a scalar as absent; and
            // isSet still read an empty 'basedOn' or 'comparisonId' as absent. In every one of
            // those a caller who meant to write and picked the wrong mode got a successful-looking
            // report and was never told that nothing had been recorded.
            //
            // Asking about presence is not a second judgement about content - it is the simpler
            // question the promise is actually about, and it has one answer for all three
            // parameters. That is also why it does not compete with write mode's judgement: write
            // mode still refuses a malformed 'decisions' with its own sentence naming the
            // offending element, and this branch never reaches that code.
            //
            // The one shape this cannot see: the protocol layer skips a JSON null argument while
            // building the map, so '"decisions": null' on the wire arrives as no key at all and
            // reads. That is the transport's rule for every tool, not a boundary drawn here.
            String supplied = suppliedWriteOnlyParameters(params);
            if (supplied != null)
            {
                return ToolResult.error("Apart from " + KEY_MODE + " itself, mode '" + MODE_READ //$NON-NLS-1$ //$NON-NLS-2$
                    + "' takes only " + KEY_FILE_PATH + " and " + McpKeys.LIMIT //$NON-NLS-1$ //$NON-NLS-2$
                    + ". This call also sent " + supplied //$NON-NLS-1$
                    + " - write-only, and nothing was read. A write-only parameter is refused for " //$NON-NLS-1$
                    + "having been SENT, not for what it holds: an empty array, an empty string, " //$NON-NLS-1$
                    + "or a value this tool cannot use is still a parameter you supplied, and " //$NON-NLS-1$
                    + "reading past it would answer a call you did not make. Re-send with mode '" //$NON-NLS-1$
                    + MODE_WRITE + "' - carrying the payload you meant to record - or drop them " //$NON-NLS-1$
                    + "to read the file.").toJson(); //$NON-NLS-1$
            }
            return LocationScrubber.scrubAnswer(read(filePath, limit));
        }
        if (MODE_WRITE.equals(mode))
        {
            // The shared extractor keeps only JSON objects and discards the rest without a word, so
            // a malformed element would be written off silently and the report would state a
            // decision count lower than what the caller sent - this tool's whole contract is that
            // the report never overstates, and understating without saying so breaks it just as
            // badly. Every other malformed decision here is refused BY POSITION; this one now is
            // too. The shared helper is left alone: other callers depend on its lenient shape.
            String malformed = nonObjectDecisionRefusal(params);
            if (malformed != null)
            {
                return malformed;
            }
            // A parameter that was SENT holding nothing is not the parameter that was omitted:
            // both of these mean something different when absent, and reading a blank as an
            // omission answered a call the caller did not make. See blankWriteParameterRefusal.
            String blank = blankWriteParameterRefusal(params);
            if (blank != null)
            {
                return blank;
            }
            return LocationScrubber.scrubAnswer(MergeRulesRequest.write(filePath, basedOn, comparisonId, decisions, limit,
                authoritySupplier, consentRequester));
        }
        return ToolResult.error("Unknown " + KEY_MODE + " '" + mode + "'. Use '" + MODE_READ //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "' to parse a merge-rules file, or '" + MODE_WRITE + "' to record decisions into one.") //$NON-NLS-1$ //$NON-NLS-2$
            .toJson();
    }

    /**
     * ONE reading of a comparison tree: whether it reported itself FINISHED, and what every asked
     * for node allows - both taken inside a single read boundary.
     *
     * <h2>Why the answer is a snapshot and not a getter</h2>
     * The comparison tree is rebuilt as the engine works, and its readiness is a property of the
     * whole tree rather than of a node. Reading the readiness in one boundary and then each node in
     * a boundary of its own means the decisions of one file can be judged by an old tree, a
     * half-rebuilt one and a new one in turn - and the report would still say every decision had
     * been checked against the comparison, which would name a state the comparison was never in.
     * Carrying both halves out of ONE boundary is the only shape in which that sentence is true,
     * and it is also the cheaper one: the walk visits each node of the requested chains once
     * instead of descending from the root once per decision.
     *
     * <h2>Three answers, and the middle one is not the missing one</h2>
     * {@link #checked()} {@code false} means the tree could not be read as a whole - absent, not
     * finished, or no view at all - and NOTHING in it may be read as a verdict about a node. When
     * it is {@code true}, an address that is ABSENT from the snapshot is the comparison saying it
     * has no such node, while an address present with an EMPTY list is the comparison saying it
     * has the node and offers no choice on it. Those two are different refusals, and folding them
     * together is a defect this tool has already had once.
     */
    public static final class RuleSnapshot
    {
        /** The one reading that answers nothing: no verdict may be drawn from it. */
        private static final RuleSnapshot UNREADABLE = new RuleSnapshot(false, Map.of());

        private final boolean checked;

        private final Map<List<String>, List<String>> allowed;

        private RuleSnapshot(boolean checked, Map<List<String>, List<String>> allowed)
        {
            this.checked = checked;
            this.allowed = allowed;
        }

        /**
         * The reading that carries no verdict: the tree was not readable as a whole, so no
         * decision may be refused - or accepted - on the strength of it.
         *
         * @return the snapshot, never {@code null}
         */
        public static RuleSnapshot unreadable()
        {
            return UNREADABLE;
        }

        /**
         * A reading taken from a FINISHED tree.
         *
         * @param allowed what each asked-for address offers; an address the tree does not have is
         *            ABSENT from the map, and one it has but offers nothing on maps to an EMPTY
         *            list
         * @return the snapshot, never {@code null}
         */
        public static RuleSnapshot of(Map<List<String>, List<String>> allowed)
        {
            Map<List<String>, List<String>> copy = new HashMap<>();
            if (allowed != null)
            {
                for (Map.Entry<List<String>, List<String>> entry : allowed.entrySet())
                {
                    if (entry.getKey() != null && entry.getValue() != null)
                    {
                        copy.put(Collections.unmodifiableList(new ArrayList<>(entry.getKey())),
                            Collections.unmodifiableList(new ArrayList<>(entry.getValue())));
                    }
                }
            }
            return new RuleSnapshot(true, copy);
        }

        /**
         * @return {@code true} when this reading came from a tree that reported itself FINISHED,
         *         and its addresses may therefore be read as verdicts
         */
        public boolean checked()
        {
            return checked;
        }

        /**
         * @param nodePath the full key chain, starting at {@link com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument#ROOT_KEY}
         * @return the allowed literals, or empty when this reading has no such node
         */
        public Optional<List<String>> rulesAt(List<String> nodePath)
        {
            return nodePath == null ? Optional.empty() : Optional.ofNullable(allowed.get(nodePath));
        }
    }

    /**
     * The one question this tool asks a live comparison: which merge rules does a node allow?
     * <p>
     * Deliberately this narrow. The tool never holds the comparison manager, so it has no way to
     * start a merge even reflectively; and an authority that cannot answer for a node returns
     * empty rather than an empty ALLOWED SET, because "I cannot see that node" and "that node
     * allows nothing" are different facts and only one of them is a refusal.
     */
    public interface MergeRuleAuthority
        extends AutoCloseable
    {
        /**
         * The comparison this authority speaks for, as the report should name it.
         *
         * @return the comparison id, never {@code null}
         */
        String comparisonId();

        /**
         * The name EDT will look for INSIDE a zipped merge-rules file when it restores this
         * comparison's decisions - {@code <mainProject>_<otherProject>_<ancestorProject>}, without
         * an extension.
         * <p>
         * It is on this interface for the same reason {@link #comparisonId()} is: it is a fact
         * about the live comparison that the write needs and cannot derive. The tool must not
         * derive it either - the names are what the platform put in the comparison's descriptors,
         * not what the request spelled - and an entry named anything else is skipped by EDT with a
         * log warning while the launch proceeds with no decisions. That silence is why this is a
         * required answer rather than a defaulted one: an authority that could not name it would
         * let a zip be written that looks correct and does nothing.
         * <p>
         * It is an ADDRESS and not an identity: the three names are joined by {@code _}, which is
         * itself legal in a project name, so different triples can spell the same id - see
         * {@code MergeRulesSnapshot#mergeRulesEntryId}. Nothing here may be worded as "no other
         * comparison can restore this file".
         *
         * @return the entry id, never {@code null}
         */
        String mergeRulesEntryId();

        /**
         * What every address the file would carry allows, read in ONE go.
         * <p>
         * A BATCH and not a getter, and that is the contract rather than an optimisation: the
         * returned {@link RuleSnapshot} carries the tree's own readiness beside the per-node
         * answers, so the caller judges the whole document by one state of the comparison. Asked
         * one address at a time - which is what this used to be - the readiness was established in
         * a boundary of its own and each address in another, and a file with several decisions
         * could be accepted against a tree that was rebuilt between two of them while the report
         * said one comparison had checked them all.
         * <p>
         * A comparison answers two separable things, and only one of them needs its tree. The
         * ADDRESS ({@link #comparisonId()}, {@link #mergeRulesEntryId()}) is a fact about which
         * projects the run covers and is known as soon as the session is found; a RULE VERDICT
         * needs a FINISHED tree, because the tree is lazy and a node that has not been compared yet
         * is indistinguishable from a node the comparison does not have. Folding the two together
         * is what made an unfinished comparison lose its address as well, so a zip write was
         * refused for want of a name the live handle was holding all along. An authority that
         * cannot read the tree therefore still answers here - with
         * {@link RuleSnapshot#unreadable()}, which refuses nothing.
         * <p>
         * Whether the WRITE then proceeds depends on what the caller asked for, and the two
         * answers are deliberately different: with no {@code comparisonId} the write degrades to
         * the NOT VALIDATED report, which still says which comparison named the file; with a
         * {@code comparisonId} it is REFUSED, because a validated write is what was asked for and
         * quietly downgrading it would report an unchecked file to a caller who requested a
         * checked one. Both branches are in {@code writeUnderMutex}.
         *
         * @param nodePaths the full key chains to answer for, each starting at
         *            {@link com.ditrix.edt.mcp.server.utils.compare.MergeRulesDocument#ROOT_KEY}
         * @return the one reading, never {@code null}
         */
        RuleSnapshot rulesFor(Collection<List<String>> nodePaths);

        /**
         * Ends whatever the authority held open for the length of the validation pass.
         * <p>
         * It exists because the pass outlives the lookup that found the session: the walk that
         * answers for every decision in the FILE is one read on the comparison's BM store, and a
         * file built from {@code basedOn} can carry hundreds of addresses for it to resolve. While
         * that read runs the idle sweep can reclaim the very session being walked - it fires from
         * any comparison-tool call in another thread, and its TTL is counted from the last touch,
         * not from the start of this pass - which would stop the comparison under an active
         * validation and fail the write half way through. The production binding therefore holds a
         * {@code ComparisonSessionRegistry.Lease} from the first lookup to this call.
         * <p>
         * Declared with no checked exception, and empty by default: an authority that holds nothing
         * has nothing to end, and a caller must be able to close one in a {@code finally} without
         * an exception path that could mask the refusal it is carrying.
         */
        @Override
        default void close()
        {
            // an authority that holds nothing open has nothing to release
        }
    }

    /**
     * Resolves the {@link MergeRuleAuthority} for a call. The production binding is supplied by
     * the comparison facade at registration; with none, every write is authored from names and
     * reported as NOT VALIDATED, which is the honest answer rather than a missing feature
     * dressed up as a checked one.
     */
    @FunctionalInterface
    public interface MergeRuleAuthoritySupplier
    {
        /**
         * Finds the live comparison this write can lean on.
         * <p>
         * Empty means "no comparison answered at all" and deliberately does not say WHY - the
         * comparison may not be running, or this deployment may have no comparison facade wired at
         * all. Callers must therefore report the absence of validation, never a cause they did not
         * observe.
         * <p>
         * A PRESENT authority is not by itself a promise of validation: what it answers with is
         * a {@link RuleSnapshot}, and one that is not {@link RuleSnapshot#checked()} carries no
         * verdict at all. An authority that names the comparison but cannot read its tree is a
         * third state, and it exists because the address a zip needs is knowable exactly when the
         * session is - not when its tree happens to be finished.
         * <p>
         * <b>A failed attempt is THROWN, never collapsed into empty.</b> "Nothing answered" and
         * "something was asked and broke" are different facts, and only the first entitles a
         * caller to write the file and report it NOT VALIDATED. An implementation that swallowed
         * its own failure would hand the caller a file described as unchecked when the check had
         * in fact started and failed - which is a report of work that did not happen. Any
         * unchecked exception out of this method therefore means the check could not be carried
         * out, and the caller reports THAT.
         *
         * @param comparisonId the comparison the caller named, or {@code null} to use whichever
         *            comparison is running
         * @return the authority, or empty when there is no comparison to validate against
         */
        Optional<MergeRuleAuthority> authority(String comparisonId);
    }

    // ==================== the facade adapter ====================

}
