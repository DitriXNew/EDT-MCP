/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;

/** Inspects a form module and resolves nested form paths for post-create diagnostics. */
public final class FormModuleInspection
{
    private FormModuleInspection() {}

    /**
     * What a look into a created command's form found: the module's method of the command's name, or -
     * when there was none to see - a line whose shape the text scan cannot read, which could be hiding
     * one; and the object that owns the form, whose revalidation a bind to an existing procedure needs.
     */
    public static final class FormModuleLook
    {
        /** No module, an unreadable one, or one that plainly lacks the name - and no owner named. */
        public static final FormModuleLook NOTHING = new FormModuleLook(null, null, null);

        /** The module's method of the command's name, or {@code null}. */
        public final BslModuleUtils.TextMethod sameNamed;

        /**
         * When no such method was seen: the module line the scan cannot read, as a phrase that
         * completes "the module has ..." and names the line - or {@code null}.
         */
        public final String unscanned;

        /** The address of the object that owns the form, as revalidate_objects takes it, or {@code null}. */
        public final String owner;

        public FormModuleLook(BslModuleUtils.TextMethod sameNamed, String unscanned, String owner)
        {
            this.sameNamed = sameNamed;
            this.unscanned = unscanned;
            this.owner = owner;
        }

        /**
         * This look, for a form the object at {@code ownerAddress} owns.
         *
         * @param ownerAddress the owner's address, or {@code null}
         * @return the look with that owner
         */
        public FormModuleLook ownedBy(String ownerAddress)
        {
            return new FormModuleLook(sameNamed, unscanned, ownerAddress);
        }
    }

    /**
     * Looks into the edited form's module for a method named like a just-created command, and names
     * the form's owner. No module, or one that could not be read - logged once as a warning, never
     * thrown - is {@link FormModuleLook#NOTHING}. A workspace file read, so it runs outside any BM
     * transaction; the names the model resolved are read here too, inside the same guard, so a model
     * read that fails after the write costs the message its precision, never the create its answer.
     *
     * <p>A module already on disk that the workspace tree does not show yet - written outside EDT and
     * not refreshed - is read from disk all the same: it is the module EDT will load, and taking it
     * for none would advise writing a procedure it may already declare.</p>
     */
    static FormModuleLook lookIntoFormModule(IProject project, String formPath, MdObject mdForm,
        String name)
    {
        String modulePath = null;
        try
        {
            modulePath = FormModuleLocation.formModulePath(formPath, mdForm);
            IFile module = project == null || modulePath == null ? null
                : project.getFile(new Path(modulePath));
            if (module == null || !(module.exists() || isOnDisk(module)))
            {
                return FormModuleLook.NOTHING;
            }
            // readFileLines reads from the file system when the workspace cannot serve the file.
            return lookInto(BslModuleText.readFileLines(module), name)
                .ownedBy(FormModuleLocation.formOwnerAddress(formPath, mdForm));
        }
        catch (Exception e)
        {
            String where = modulePath != null ? modulePath : formPath;
            Log.warning("create_metadata: could not look for a method named '" + name //$NON-NLS-1$
                + "' in the form module " + where //$NON-NLS-1$
                + ", so the created command's message gives the generic action route: " + e); //$NON-NLS-1$
            return FormModuleLook.NOTHING;
        }
    }

    /** Whether a workspace file the tree does not show is on disk all the same. */
    private static boolean isOnDisk(IFile file)
    {
        IPath location = file.getLocation();
        return location != null && location.toFile().isFile();
    }

    /**
     * What {@code moduleLines} hold under {@code name}: the same-named method, or - when the scan sees
     * none - the first line whose shape it cannot read, since a declaration could be hiding there.
     *
     * @param moduleLines the module's lines, may be {@code null}
     * @param name the name looked for, may be {@code null}
     * @return the look, naming no owner; {@link FormModuleLook#NOTHING} when the module plainly lacks
     *     the name
     */
    public static FormModuleLook lookInto(List<String> moduleLines, String name)
    {
        BslModuleUtils.TextMethod sameNamed = sameNamedMethod(moduleLines, name);
        if (sameNamed != null)
        {
            return new FormModuleLook(sameNamed, null, null);
        }
        String unscanned = unscannedLine(moduleLines);
        return unscanned == null ? FormModuleLook.NOTHING : new FormModuleLook(null, unscanned, null);
    }

    /**
     * The first line of {@code moduleLines} whose shape the shared text scan cannot read, as a phrase
     * that completes "the module has ..." - or {@code null} when it reads every line.
     *
     * <p>The scan sees a declaration only where one starts its own line. Legal BSL can put one
     * elsewhere - behind its pragma on the same line, say, or with its name on the next line - and
     * {@link BslModuleUtils#unaddressable} names those shapes. A module holding one cannot be said to
     * lack the command's procedure, and write_module_source's append, which would add it, checks no
     * names.</p>
     *
     * @param moduleLines the module's lines, may be {@code null}
     * @return the phrase, naming the line, or {@code null}
     */
    public static String unscannedLine(List<String> moduleLines)
    {
        BslModuleUtils.Unaddressable hidden = moduleLines == null || moduleLines.isEmpty() ? null
            : BslModuleUtils.unaddressable(moduleLines);
        return hidden == null ? null : hidden.what + " (line " + (hidden.line + 1) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The method of {@code moduleLines} named {@code name} - matched ignoring case, as 1C matches
     * identifiers - or {@code null}. The shared text scan takes a declaration only where one STARTS
     * its line, so neither a commented-out declaration ({@code // Procedure Go()}) nor one inside a
     * string literal - whose continuation lines start with {@code |} - is a method of the module; and
     * it compares whole names, so {@code Go2} is not a {@code Go}.
     *
     * @param moduleLines the module's lines, may be {@code null}
     * @param name the name looked for, may be {@code null}
     * @return the method - its name as the module writes it, and whether it is a function - or
     *     {@code null}
     */
    public static BslModuleUtils.TextMethod sameNamedMethod(List<String> moduleLines, String name)
    {
        if (moduleLines == null || moduleLines.isEmpty() || name == null || name.isEmpty())
        {
            return null;
        }
        BslModuleUtils.TextMethod method = BslModuleUtils.findMethodViaText(moduleLines, name);
        return method.found ? method : null;
    }

    // ---- form-OBJECT creation (the BasicForm mdo + its renderable content Form) ------------------
}
