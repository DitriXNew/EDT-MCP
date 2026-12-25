/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.move;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.move.MoveCalls.Edit;

public class MoveTransferTest
{
    private static final String ONE = "Procedure SendOrder() Export\nEndProcedure\n";
    private static final String TWO = "Функция Проверить() Экспорт\n    Возврат Истина;\nКонецФункции\n";
    private static final List<String> NAMES = List.of("SendOrder", "ПРОВЕРИТЬ");

    @Test
    public void copiesPreamblesInRequestOrderPreservingUnrelatedBytesAndTargetBody()
    {
        String kept = "#Region R\r\n\n#EndRegion\r\n";
        String source = "#Region R\r\n" + TWO + "\n// Documented\r\n&AtServer\n" + ONE + "#EndRegion\r\n";
        String target = "// Keep me\r\nProcedure Keep()\r\nEndProcedure\r\nKeep();";
        var pair = MoveTransfer.transfer(source, target, NAMES, false);
        assertEquals(kept, pair.source());
        assertEquals(("// Documented\n&AtServer\n" + ONE + "\n" + TWO).replace("\n", "\r\n")
            + "\r\n" + target, pair.target());
    }

    @Test
    public void emptyTargetAndWholeSource()
    {
        assertEquals(new MoveTransfer.Pair("", ONE + "\n" + TWO), MoveTransfer.transfer(ONE + TWO, "", NAMES, false));
        String target = "#If Server Then\nProcedure Keep()\nEndProcedure\n#EndIf\n";
        assertEquals(ONE + "\n" + target, MoveTransfer.transfer(ONE, target, List.of("SendOrder"), false).target());
    }

    @Test
    public void manualMoveNeverRecopiesOrDeletesDeclarations()
    {
        assertEquals(new MoveTransfer.Pair("", ONE + TWO), MoveTransfer.transfer("", ONE + TWO, NAMES, true));
        assertThrows(IllegalStateException.class, () -> MoveTransfer.transfer(ONE, ONE + TWO, NAMES, true));
        assertThrows(IllegalStateException.class, () -> MoveTransfer.transfer("", ONE, NAMES, true));
        assertThrows(IllegalStateException.class, () -> MoveTransfer.transfer(ONE + TWO, TWO, NAMES, false));
    }

    @Test
    public void refusesConditionsAndInterceptionWithoutDisclosingSource()
    {
        for (String prefix : List.of("&Before(\"privateArgument\")\n", "&После(\"privateArgument\")\n"))
        {
            var refusal = assertThrows(IllegalStateException.class,
                () -> MoveTransfer.transfer(prefix + ONE + TWO, "", NAMES, false));
            assertTrue(refusal.getMessage().contains("interception"));
            assertFalse(refusal.getMessage().contains("privateArgument"));
        }
        var error = assertThrows(IllegalStateException.class, () ->
            MoveTransfer.transfer("#Если Сервер Тогда\n" + ONE + "#КонецЕсли\n" + TWO, "", NAMES, false));
        assertTrue(error.getMessage().contains("#If"));
        // After a manual move the target decides where the method exists, so its condition blocks too.
        error = assertThrows(IllegalStateException.class, () ->
            MoveTransfer.transfer("", TWO + "#If Server Then\n" + ONE + "#EndIf\n", NAMES, true));
        assertTrue(error.getMessage().contains("#If"));
    }

    @Test
    public void appliesOriginalOffsetsWithSkippedAndMandatoryRows()
    {
        var edits = List.of(new Edit(0, 3, "Longer", "A", 1, "Old.A", "Longer.A", false),
            new Edit(9, 9, "Old.", "B", 1, "B", "Old.B", true));
        String code = "Old.A(); B();";
        assertEquals("Longer.A(); Old.B();", MoveTransfer.rewrite(code, edits, 5, Set.of()));
        assertEquals("Old.A(); Old.B();", MoveTransfer.rewrite(code, edits, 5, Set.of(5)));
        assertThrows(IllegalArgumentException.class, () -> MoveTransfer.rewrite(code, edits, 5, Set.of(6)));
        assertThrows(IllegalStateException.class,
            () -> MoveTransfer.rewrite(code, List.of(edits.get(0), edits.get(0)), 0, Set.of()));
    }
}
