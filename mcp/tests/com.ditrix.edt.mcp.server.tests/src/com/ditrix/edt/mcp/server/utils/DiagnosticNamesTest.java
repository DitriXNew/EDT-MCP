/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The texts are the ones EDT writes, in English and in Russian. */
public class DiagnosticNamesTest
{
    private static void named(String name, String... messages)
    {
        for (String message : messages)
        {
            assertTrue(name + " <- " + message, DiagnosticNames.names(message, name)); //$NON-NLS-1$
        }
    }

    private static void notNamed(String name, String... messages)
    {
        for (String message : messages)
        {
            assertFalse(name + " <- " + message, DiagnosticNames.names(message, name)); //$NON-NLS-1$
        }
    }

    @Test
    public void testAnUndefinedOldNameIsNamedInBothLanguages()
    {
        named("Prices", "Variable 'Prices' is not defined [Server]", "Type 'prices' is not defined", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Unknown type \"Prices\""); //$NON-NLS-1$
        named("Цены", "Переменная 'Цены' не определена [Сервер]", "Тип 'цены' не определен", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Variable 'Цены' is not defined [Server]"); //$NON-NLS-1$
    }

    @Test
    public void testAQualifiedOldNameIsNamedWithAndWithoutQuotes()
    {
        named("Prices", "Table with name 'Catalog.Prices' not found", "Return non-declared type: CatalogRef.Prices", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Method \"Prices.Recalculate\" not found in common module", "Unknown type \"Catalog.Prices.Attribute.Sum\""); //$NON-NLS-1$ //$NON-NLS-2$
        named("Цены", "Таблица с именем 'Справочник.Цены' не найдена", //$NON-NLS-1$ //$NON-NLS-2$
            "Метод \"Цены.Пересчитать\" не найден в общем модуле"); //$NON-NLS-1$
    }

    @Test
    public void testAnOldNameThatIsAWordOfTheTextIsNotNamed()
    {
        String undefined = "Variable 'Missing' is not defined [Server]"; //$NON-NLS-1$
        notNamed("Defined", undefined); //$NON-NLS-1$
        notNamed("Variable", undefined); //$NON-NLS-1$
        notNamed("Server", undefined); //$NON-NLS-1$
        String undefinedRu = "Переменная 'Нет' не определена [Сервер]"; //$NON-NLS-1$
        notNamed("Определена", undefinedRu); //$NON-NLS-1$
        notNamed("Переменная", undefinedRu); //$NON-NLS-1$
        notNamed("Сервер", undefinedRu); //$NON-NLS-1$
        // EDT puts ordinary words in parentheses too, and a sentence may end right after the word.
        notNamed("Function", "Export procedure (function) \"Run\" should be described by adding comment"); //$NON-NLS-1$ //$NON-NLS-2$
        notNamed("Defined", "The handler is not defined. Add it"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAQuotedNameOfAnotherKindIsNotNamed()
    {
        notNamed("Code", "Invalid property \"Code\". Null length", "the \"Code\" property must be controlled"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        notNamed("Defined", "Procedure or function 'Defined' is not defined [Server]"); //$NON-NLS-1$ //$NON-NLS-2$
        notNamed("Код", "Некорректное значение свойства \"Код\". Нулевая длина"); //$NON-NLS-1$ //$NON-NLS-2$
        notNamed("Расчет", "Процедура или функция 'Расчет' не определена [Сервер]"); //$NON-NLS-1$ //$NON-NLS-2$
        // The same text may name the object after the property.
        named("Код", "Некорректное значение свойства \"Код\". Дублирование имени объекта метаданных \"Код\""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAPartOfALongerNameIsNotNamed()
    {
        notNamed("Price", "Variable 'PriceList' is not defined", "Table with name 'Catalog.PriceList' not found", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Method \"PriceList.Run\" not found in common module"); //$NON-NLS-1$
        notNamed("Цены", "Переменная 'НовыеЦены' не определена", "Тип 'Справочник.ЦеныНовые' не определен"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
