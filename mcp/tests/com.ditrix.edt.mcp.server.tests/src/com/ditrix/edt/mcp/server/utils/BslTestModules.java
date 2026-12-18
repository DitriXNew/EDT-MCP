/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.resource.XtextResourceSet;

import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com._1c.g5.v8.dt.bsl.model.Module;

/** BSL modules parsed through EDT's own resource, and extension modules whose markers EDT cannot parse. */
public final class BslTestModules
{
    private BslTestModules()
    {
    }

    /** Loads through EDT's BSL resource, so its own syntax diagnostics (not the raw grammar's) apply. */
    public static Module parse(List<String> lines)
    {
        new BslStandaloneSetup().createInjectorAndDoEMFRegistration();
        var provider = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(BslModuleUtils.BSL_LOOKUP_URI);
        XtextResource resource = provider.get(XtextResource.class);
        var set = provider.get(XtextResourceSet.class);
        resource.setURI(BslModuleUtils.BSL_LOOKUP_URI);
        set.getResources().add(resource);
        try (var input = new ByteArrayInputStream((String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8)))
        {
            resource.load(input, Map.of(XtextResource.OPTION_ENCODING, "UTF-8")); //$NON-NLS-1$
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
        return (Module)resource.getContents().get(0);
    }

    /**
     * An extension module the platform accepts and EDT's parser does not: markers inside an expression
     * (1-12), an argument list (14-24) and a multi-line literal (26-35, with terminator look-alikes in the
     * literal), between statements (37-43), then a method without markers (45-46).
     */
    public static final List<String> RUSSIAN_MARKERS = List.of(
        "// \u041A\u043E\u043C\u043C\u0435\u043D\u0442\u0430\u0440\u0438\u0439 \u043C\u0435\u0442\u043E\u0434\u0430.", //$NON-NLS-1$
        "&\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0435\u0418\u041A\u043E\u043D\u0442\u0440\u043E\u043B\u044C(\"\u042D\u0442\u043E\u0417\u0430\u0432\u0435\u0440\u0448\u0435\u043D\")", //$NON-NLS-1$
        "\u0424\u0443\u043D\u043A\u0446\u0438\u044F \u0420\u0430\u0441\u0448_\u042D\u0442\u043E\u0417\u0430\u0432\u0435\u0440\u0448\u0435\u043D(\u0421\u043E\u0441\u0442\u043E\u044F\u043D\u0438\u0435)", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "\t\u0412\u043E\u0437\u0432\u0440\u0430\u0442 \u0421\u043E\u0441\u0442\u043E\u044F\u043D\u0438\u0435 = 1", //$NON-NLS-1$
        "\t\u0418\u041B\u0418 \u0421\u043E\u0441\u0442\u043E\u044F\u043D\u0438\u0435 = 2", //$NON-NLS-1$
        "\t#\u0412\u0441\u0442\u0430\u0432\u043A\u0430", //$NON-NLS-1$
        "\t\u0418\u041B\u0418 \u0421\u043E\u0441\u0442\u043E\u044F\u043D\u0438\u0435 = 3", //$NON-NLS-1$
        "\t#\u041A\u043E\u043D\u0435\u0446\u0412\u0441\u0442\u0430\u0432\u043A\u0438", //$NON-NLS-1$
        "\t\u0418\u041B\u0418 \u0421\u043E\u0441\u0442\u043E\u044F\u043D\u0438\u0435 = 4;", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "&\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0435\u0418\u041A\u043E\u043D\u0442\u0440\u043E\u043B\u044C(\"\u0412\u044B\u0437\u0432\u0430\u0442\u044C\")", //$NON-NLS-1$
        "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 \u0420\u0430\u0441\u0448_\u0412\u044B\u0437\u0432\u0430\u0442\u044C()", //$NON-NLS-1$
        "\t\u0412\u044B\u043F\u043E\u043B\u043D\u0438\u0442\u044C(\u0410,", //$NON-NLS-1$
        "\t#\u0423\u0434\u0430\u043B\u0435\u043D\u0438\u0435", //$NON-NLS-1$
        "\t\u0418\u0441\u0442\u0438\u043D\u0430,", //$NON-NLS-1$
        "\t#\u041A\u043E\u043D\u0435\u0446\u0423\u0434\u0430\u043B\u0435\u043D\u0438\u044F", //$NON-NLS-1$
        "\t#\u0412\u0441\u0442\u0430\u0432\u043A\u0430", //$NON-NLS-1$
        "\t\u041B\u043E\u0436\u044C,", //$NON-NLS-1$
        "\t#\u041A\u043E\u043D\u0435\u0446\u0412\u0441\u0442\u0430\u0432\u043A\u0438", //$NON-NLS-1$
        "\t\u0411);", //$NON-NLS-1$
        "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "&\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u0435\u0418\u041A\u043E\u043D\u0442\u0440\u043E\u043B\u044C(\"\u0422\u0435\u043A\u0441\u0442\u0417\u0430\u043F\u0440\u043E\u0441\u0430\")", //$NON-NLS-1$
        "\u0424\u0443\u043D\u043A\u0446\u0438\u044F \u0420\u0430\u0441\u0448_\u0422\u0435\u043A\u0441\u0442\u0417\u0430\u043F\u0440\u043E\u0441\u0430()", //$NON-NLS-1$
        "\t\u0412\u043E\u0437\u0432\u0440\u0430\u0442 \"\u0412\u042B\u0411\u0420\u0410\u0422\u042C", //$NON-NLS-1$
        "\t|\t\u0422.\u041F\u043E\u043B\u0435 \u041A\u0410\u041A \u041F\u043E\u043B\u0435", //$NON-NLS-1$
        "\t#\u0412\u0441\u0442\u0430\u0432\u043A\u0430", //$NON-NLS-1$
        "\t|\t, \"\"\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438\"\" \u041A\u0410\u041A \u041C\u0435\u0442\u043A\u0430 // \u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438", //$NON-NLS-1$
        "\t#\u041A\u043E\u043D\u0435\u0446\u0412\u0441\u0442\u0430\u0432\u043A\u0438", //$NON-NLS-1$
        "\t|\u0418\u0417 \u0422\u0430\u0431\u043B\u0438\u0446\u0430 \u041A\u0410\u041A \u0422", //$NON-NLS-1$
        "\t|\u0414\u041B\u042F \u0418\u0417\u041C\u0415\u041D\u0415\u041D\u0418\u042F\";", //$NON-NLS-1$
        "\u041A\u043E\u043D\u0435\u0446\u0424\u0443\u043D\u043A\u0446\u0438\u0438", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "&\u041F\u043E\u0441\u043B\u0435(\"\u0417\u0430\u043F\u0438\u0441\u0430\u0442\u044C\")", //$NON-NLS-1$
        "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 \u0420\u0430\u0441\u0448_\u0417\u0430\u043F\u0438\u0441\u0430\u0442\u044C()", //$NON-NLS-1$
        "\t// \u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B \u0432 \u043A\u043E\u043C\u043C\u0435\u043D\u0442\u0430\u0440\u0438\u0438", //$NON-NLS-1$
        "\t#\u0412\u0441\u0442\u0430\u0432\u043A\u0430", //$NON-NLS-1$
        "\t\u0421\u043E\u043E\u0431\u0449\u0438\u0442\u044C(\"\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B\");", //$NON-NLS-1$
        "\t#\u041A\u043E\u043D\u0435\u0446\u0412\u0441\u0442\u0430\u0432\u043A\u0438", //$NON-NLS-1$
        "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u0430 \u0411\u0435\u0437\u041C\u0430\u0440\u043A\u0435\u0440\u043E\u0432() \u042D\u043A\u0441\u043F\u043E\u0440\u0442", //$NON-NLS-1$
        "\u041A\u043E\u043D\u0435\u0446\u041F\u0440\u043E\u0446\u0435\u0434\u0443\u0440\u044B"); //$NON-NLS-1$

    /** {@link #RUSSIAN_MARKERS} in the English script variant, keywords in mixed case. */
    public static final List<String> ENGLISH_MARKERS = List.of(
        "// Method comment.", //$NON-NLS-1$
        "&ChangeAndValidate(\"IsDone\")", //$NON-NLS-1$
        "Function Ext_IsDone(State)", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "\tReturn State = 1", //$NON-NLS-1$
        "\tOR State = 2", //$NON-NLS-1$
        "\t#Insert", //$NON-NLS-1$
        "\tOR State = 3", //$NON-NLS-1$
        "\t#EndInsert", //$NON-NLS-1$
        "\tOR State = 4;", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "endfunction", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "&ChangeAndValidate(\"Call\")", //$NON-NLS-1$
        "Procedure Ext_Call()", //$NON-NLS-1$
        "\tExecute(A,", //$NON-NLS-1$
        "\t#Delete", //$NON-NLS-1$
        "\tTrue,", //$NON-NLS-1$
        "\t#EndDelete", //$NON-NLS-1$
        "\t#Insert", //$NON-NLS-1$
        "\tFalse,", //$NON-NLS-1$
        "\t#EndInsert", //$NON-NLS-1$
        "\tB);", //$NON-NLS-1$
        "EndProcedure", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "&ChangeAndValidate(\"QueryText\")", //$NON-NLS-1$
        "FUNCTION Ext_QueryText()", //$NON-NLS-1$
        "\tReturn \"SELECT", //$NON-NLS-1$
        "\t|\tT.Field AS Field", //$NON-NLS-1$
        "\t#insert", //$NON-NLS-1$
        "\t|\t, \"\"EndFunction\"\" AS Mark // EndFunction", //$NON-NLS-1$
        "\t#endinsert", //$NON-NLS-1$
        "\t|FROM Table AS T", //$NON-NLS-1$
        "\t|FOR UPDATE\";", //$NON-NLS-1$
        "EndFunction", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "&After(\"Write\")", //$NON-NLS-1$
        "Procedure Ext_Write()", //$NON-NLS-1$
        "\t// EndProcedure in a comment", //$NON-NLS-1$
        "\t#Insert", //$NON-NLS-1$
        "\tMessage(\"EndProcedure\");", //$NON-NLS-1$
        "\t#EndInsert", //$NON-NLS-1$
        "EndProcedure", //$NON-NLS-1$
        "", //$NON-NLS-1$
        "Procedure NoMarkers() Export", //$NON-NLS-1$
        "EndProcedure"); //$NON-NLS-1$
}
