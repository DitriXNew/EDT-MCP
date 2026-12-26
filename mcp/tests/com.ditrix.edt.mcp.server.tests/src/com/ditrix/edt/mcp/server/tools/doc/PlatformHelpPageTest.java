// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import static com.ditrix.edt.mcp.server.tools.doc.PlatformMemberHelpTest.typed;
import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.ParamSet;
import com._1c.g5.v8.dt.mcore.Parameter;

/** Which signature a documented variant belongs to: a parameter never gets the text of another signature. */
public class PlatformHelpPageTest
{
    private static final ParamSet NUMBER = typed("Value", "Значение", "Number", "Число");
    private static final ParamSet STRING = typed("Value", "Значение", "String", "Строка");

    private final Map<String, String> sections = new HashMap<>();
    private Boolean optional = Boolean.TRUE;

    @Test
    public void theNamesInAnotherOrderDoNotHideWhoseVariantItIs()
    {
        ParamSet undocumented = typed("Value", "Значение", "String", "Строка", "Mode", "Режим", "Number", "Число");
        ParamSet documented = typed("Mode", "Режим", "String", "Строка", "Value", "Значение", "Number", "Число");
        variant(0, "Value", "Number", "An index.", "Mode", "String", "A name.");
        assertTexts(undocumented, List.of(undocumented, documented), null, null);
        assertTexts(documented, List.of(undocumented, documented), "A name.", "An index.");

        variant(0, "Значение", "Число", "Индекс.", "Режим", "Строка", "Имя.");
        assertTexts(undocumented, List.of(documented, undocumented), null, null);
        assertTexts(documented, List.of(documented, undocumented), "Имя.", "Индекс.");

        // The same types too: only the order is left, and the page has that of the first signature.
        ParamSet first = typed("Value", "Значение", "String", "Строка", "Mode", "Режим", "String", "Строка");
        ParamSet second = typed("Mode", "Режим", "String", "Строка", "Value", "Значение", "String", "Строка");
        variant(0, "Value", "String", "A value.", "Mode", "String", "A mode.");
        assertTexts(first, List.of(first, second), "A value.", "A mode.");
        assertTexts(second, List.of(first, second), null, null);
    }

    @Test
    public void severalVariantsOfAnotherSignatureProveNothing()
    {
        variant(0, "Value", "String", "A text.");
        variant(1, "Value", "String", "A text.");
        assertTexts(NUMBER, List.of(NUMBER, STRING), (String)null);
        assertTexts(STRING, List.of(NUMBER, STRING), "A text.");

        optional = null; // an EDT that does not tell what is optional
        assertTexts(NUMBER, List.of(NUMBER, STRING), (String)null);

        optional = Boolean.TRUE;
        variant(0, "Значение", "Строка", "Текст.");
        variant(1, "Значение", "Строка", "Текст.");
        assertTexts(NUMBER, List.of(STRING, NUMBER), (String)null);
        assertTexts(STRING, List.of(STRING, NUMBER), "Текст.");
    }

    @Test
    public void ofEqualSignaturesNoneMayBeUndocumented()
    {
        variant(0, "Value", "String", "A text.");
        assertTexts(STRING, List.of(STRING, typed("Value", "Значение", "String", "Строка")), (String)null);
        variant(1, "Value", "String", "A text.");
        assertTexts(STRING, List.of(STRING, typed("Value", "Значение", "String", "Строка")), "A text.");
    }

    @Test
    public void onlyAKnownContradictionOfTypesExcludesAVariant()
    {
        ParamSet other = typed("Name", "Имя", "String", "Строка");
        ParamSet node = typed("Value", "Значение", "Node", "Узел");
        variant(0, "Value", "String", "A text.");
        assertTexts(NUMBER, List.of(NUMBER, other), (String)null);
        assertTexts(node, List.of(node, other), (String)null);

        // The model names a common type and the help the kinds of it.
        variant(0, "Value", "Element", "A node.");
        assertTexts(node, List.of(node, other), "A node.");
        variant(0, "Value", "Arbitrary", "Anything.");
        assertTexts(NUMBER, List.of(NUMBER, other), "Anything.");
        sections.remove("sv-0-parameter-0-type-0");
        assertTexts(NUMBER, List.of(NUMBER, other), "Anything.");
        assertTexts(NUMBER, List.of(NUMBER, STRING), (String)null);
    }

    @Test
    public void theOnlySignatureNeedsNoProof()
    {
        optional = null; // an EDT that does not tell what is optional
        variant(0, "Value", "String", "A text.");
        variant(1, "Value", "String", "A text.");
        assertTexts(STRING, List.of(STRING), "A text.");
        variant(0, "Значение", "Строка", "Текст.");
        variant(1, "Значение", "Строка", "Текст.");
        assertTexts(STRING, List.of(STRING), "Текст.");

        variant(1, "Value", "String", "Another text.");
        assertTexts("the variants differ", STRING, List.of(STRING), (String)null);
        variant(1, "Value", "Number", "A number.");
        assertTexts("a variant of another type does not count", STRING, List.of(STRING), "Текст.");
    }

    @Test
    public void theOnlyVariantOfTheOnlySignatureMayNameAWrongType()
    {
        // The help does so for StandardProcessing of the URLGetProcessing event, whose text is right.
        variant(0, "Value", "String", "A sign.");
        assertTexts(NUMBER, List.of(NUMBER), "A sign.");
    }

    /** A documented variant from the name, the type and the text of each parameter. */
    private void variant(int number, String... parameters)
    {
        for (int i = 0; i < parameters.length / 3; i++)
        {
            String id = "sv-" + number + "-parameter-" + i;
            sections.put(id, parameters[3 * i]);
            sections.put(id + "-type-0", parameters[3 * i + 1]);
            sections.put(id + "-description", parameters[3 * i + 2]);
        }
    }

    private void assertTexts(ParamSet signature, List<ParamSet> all, String... texts)
    {
        assertTexts(null, signature, all, texts);
    }

    private void assertTexts(String message, ParamSet signature, List<ParamSet> all, String... texts)
    {
        List<List<Parameter>> signatures =
            Stream.of(all.toArray(new ParamSet[0])).<List<Parameter>> map(ParamSet::getParams).toList();
        assertEquals(message, Arrays.asList(texts), new PlatformHelpPage(sections::get, id -> optional)
            .parameterDescriptions(signatures, all.indexOf(signature)));
    }
}
