/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;

/** Real EDT parser, including its suppression of legal missing-semicolon cases (#923). */
public class BslSyntaxDiagnosticsParserTest
{
    @BeforeClass
    public static void setupParser()
    {
        new BslStandaloneSetup().createInjectorAndDoEMFRegistration();
    }

    @Test
    public void expressionErrorHasCoordinatesAndLineTextInBothDialects()
    {
        for (String source : List.of("Function Double(Amount)\n    Return Amount * ;\nEndFunction\n", //$NON-NLS-1$
            "Функция Удвоить(Количество)\n    Возврат Количество * ;\nКонецФункции\n")) //$NON-NLS-1$
        {
            var errors = BslSyntaxDiagnostics.parse(source);
            assertEquals(source, 1, errors.size());
            var error = errors.get(0);
            assertEquals(2, error.line());
            assertTrue(error.message(), error.column() > 0);
            assertFalse(error.message().isBlank());
            assertEquals(source.lines().toList().get(1), error.lineText());
            assertEquals(errors, BslSyntaxDiagnostics.parse(source.replace("\n", "\r\n"))); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void validBslAndSemanticUnknownsHaveNoSyntaxErrors()
    {
        for (String source : List.of("Function Double(Amount)\nReturn Amount * 2;\nEndFunction\n", //$NON-NLS-1$
            "Функция Удвоить(Количество)\nВозврат Количество * 2;\nКонецФункции\n", //$NON-NLS-1$
            "Procedure Work()\nMissingSymbol.UnknownMethod();\nEndProcedure\n")) //$NON-NLS-1$
        {
            assertTrue(source, BslSyntaxDiagnostics.parse(source).isEmpty());
        }
    }

    @Test
    public void legalMissingSemicolonBeforePreprocessorEndIsNotAFalseError()
    {
        assertTrue(BslSyntaxDiagnostics.parse("Procedure Work()\n#Region Code\nA = 1\n#EndRegion\n" //$NON-NLS-1$
            + "EndProcedure\n").isEmpty()); //$NON-NLS-1$
        assertTrue(BslSyntaxDiagnostics.parse("Процедура Работа()\n#Область Код\nА = 1\n#КонецОбласти\n" //$NON-NLS-1$
            + "КонецПроцедуры\n").isEmpty()); //$NON-NLS-1$
    }
}
