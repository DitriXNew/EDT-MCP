/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;

/**
 * The modules one preview or confirm shows matches of. Each is read once and its model loaded once, however many
 * matches it holds; only the places of its methods are kept, never the model.
 */
final class RenameModules
{
    /** Replaced only by tests. */
    Function<IFile, Module> loader = BslModuleModels::loadModule;

    private final Map<IFile, ModuleSource> modules = new HashMap<>();

    /** A method: its first and last line and its signature. */
    record MethodLines(int first, int last, String signature)
    {
    }

    /** A module's text and, once a row asks for one, its methods. */
    static final class ModuleSource
    {
        final BslModuleText.OffsetText source;
        private final Supplier<Module> model;
        private List<MethodLines> methods;

        ModuleSource(BslModuleText.OffsetText source, Supplier<Module> model)
        {
            this.source = source;
            this.model = model;
        }

        /** The signature of the method that holds a line: by the model, else by the text. */
        String methodAt(int line)
        {
            if (methods == null)
            {
                methods = RenameBslSource.methodLines(model.get());
            }
            return methods.stream().filter(method -> line >= method.first() && line <= method.last()).findFirst()
                .map(MethodLines::signature)
                .orElseGet(() -> RenameBslSource.findContainingMethodText(source.text(), line));
        }
    }

    ModuleSource of(IFile file) throws Exception
    {
        ModuleSource module = modules.get(file);
        if (module == null)
        {
            module = new ModuleSource(BslModuleText.readOffsetText(file), () -> loader.apply(file));
            modules.put(file, module);
        }
        return module;
    }
}
