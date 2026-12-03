/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.PrefixRename.Occurrence;

/** #1057 part 2: the lexeme rule that swaps a name prefix in names, model strings and BSL text. */
public class PrefixRenameTest
{
    /** The prefixes of the issue: a Cyrillic literal is fine here, there is no regex. */
    private static final String RU_FROM = "ДопФункБГУ_";
    private static final String RU_TO = "ИИ1С_";

    private static final PrefixRename LATIN = new PrefixRename("set_", "tests_");
    private static final PrefixRename CYRILLIC = new PrefixRename(RU_FROM, RU_TO);

    @Test
    public void noneChangesNothing()
    {
        assertFalse(PrefixRename.NONE.active());
        assertEquals("set_A", PrefixRename.NONE.name("set_A"));
        assertEquals("x set_A y", PrefixRename.NONE.text("x set_A y"));
        assertTrue(PrefixRename.NONE.scan("set_A").isEmpty());
        byte[] bytes = {1, 2, 3};
        assertSame(bytes, PrefixRename.NONE.rewriteUtf8(bytes));
        assertFalse(new PrefixRename(null, "x").active());
    }

    @Test
    public void nameSwapsOnlyAPrefix()
    {
        assertEquals("tests_A", LATIN.name("set_A"));
        assertEquals("Aset_", LATIN.name("Aset_"));
        assertEquals("other", LATIN.name("other"));
        assertNull(LATIN.name(null));
        assertEquals("The prefix alone is a name too", "tests_", LATIN.name("set_"));
    }

    @Test
    public void prefixIsComparedWithoutCase()
    {
        assertEquals("tests_A", LATIN.name("SET_A"));
        assertEquals("tests_Lower", LATIN.text("Set_Lower"));
        String lower = RU_FROM.toLowerCase() + "модуль";
        assertEquals(RU_TO + "модуль", CYRILLIC.name(lower));
        assertEquals(RU_TO + "Метод", CYRILLIC.name(RU_FROM.toUpperCase() + "Метод"));
    }

    @Test
    public void aLexemeInsideAWordIsNotTouched()
    {
        assertEquals("my_set_A xset_B 1set_C", LATIN.text("my_set_A xset_B 1set_C"));
        assertEquals("tests_A.tests_B(tests_C)", LATIN.text("set_A.set_B(set_C)"));
        assertEquals("a-tests_b", LATIN.text("a-set_b"));
    }

    @Test
    public void textKeepsEverythingBetweenLexemes()
    {
        String code = "// set_Comment\r\n\tЗнач = \"set_Str|set_Query\";\n"
            + "|ВЫБРАТЬ Справочник.set_Cat\n";
        String expected = "// tests_Comment\r\n\tЗнач = \"tests_Str|tests_Query\";\n"
            + "|ВЫБРАТЬ Справочник.tests_Cat\n";
        assertEquals(expected, LATIN.text(code));
        assertEquals("", LATIN.text(""));
        assertNull(LATIN.text(null));
    }

    @Test
    public void cyrillicPrefixWorksInCodeAndStrings()
    {
        String code = "ДопФункБГУ_Модуль.Метод();\n"
            + "Общая = \"" + RU_FROM + "Макет\";";
        String result = CYRILLIC.text(code);
        assertEquals(RU_TO + "Модуль.Метод();\n"
            + "Общая = \"" + RU_TO + "Макет\";", result);
        assertFalse(result.contains(RU_FROM));
    }

    @Test
    public void yoIsNotFoldedToYe()
    {
        PrefixRename yo = new PrefixRename("ёж_", "x_");
        assertEquals("еж_A", yo.text("еж_A"));
        assertEquals("x_A", yo.text("ЁЖ_A"));
    }

    @Test
    public void scanListsTheLexemesWithTheirLines()
    {
        String text = "set_A = 1;\r\n// my_set_X set_B\n\n\"set_C\"";
        List<Occurrence> found = LATIN.scan(text);
        assertEquals(List.of(new Occurrence("set_A", "tests_A", 1), new Occurrence("set_B", "tests_B", 2),
            new Occurrence("set_C", "tests_C", 4)), found);
        assertEquals("scan and text agree", 3, found.size());
        assertTrue(LATIN.scan("nothing here").isEmpty());
        assertTrue(LATIN.scan(null).isEmpty());
    }

    @Test
    public void rewriteKeepsTheBomAndTheEncoding()
    {
        byte[] bom = {(byte)0xEF, (byte)0xBB, (byte)0xBF};
        byte[] body = ("// set_Ж\r\nset_A();").getBytes(StandardCharsets.UTF_8);
        byte[] input = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, input, 0, bom.length);
        System.arraycopy(body, 0, input, bom.length, body.length);
        byte[] output = LATIN.rewriteUtf8(input);
        assertArrayEquals(bom, java.util.Arrays.copyOf(output, 3));
        assertEquals("// tests_Ж\r\ntests_A();",
            new String(output, 3, output.length - 3, StandardCharsets.UTF_8));
        byte[] plain = LATIN.rewriteUtf8("set_A".getBytes(StandardCharsets.UTF_8));
        assertEquals("tests_A", new String(plain, StandardCharsets.UTF_8));
        assertEquals("No BOM is invented", (byte)'t', plain[0]);
        assertEquals("An empty file stays empty", 0, LATIN.rewriteUtf8(new byte[0]).length);
    }

    @Test
    public void rewriteRefusesBytesThatAreNotUtf8()
    {
        assertThrows(IllegalArgumentException.class, () -> LATIN.rewriteUtf8(new byte[] {'s', (byte)0xFF, (byte)0xFE}));
    }
}
