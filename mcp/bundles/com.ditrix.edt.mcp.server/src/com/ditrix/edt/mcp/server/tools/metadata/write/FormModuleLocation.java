/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPathResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Resolves form paths and owner addresses, including nested external data source forms. */
public final class FormModuleLocation
{
    private FormModuleLocation() {}

    /**
     * The edited form's address in the names the MODEL resolved: {@code {Type, Owner, Form}} for a
     * form an object owns, {@code {CommonForm, Form}} for a common form - or an empty array when the
     * model cannot give them.
     *
     * <p>The model lookup ignores case and the workspace path does not, so the caller's spelling of the
     * owner and form names ({@code catalog.GOODS.Form.itemform}) would miss the folder EDT wrote
     * ({@code Catalogs/Goods/Forms/ItemForm}). The TYPE token is taken from the path, as given: it only
     * selects the type, which every consumer canonicalizes in either language and any case.</p>
     *
     * @param formPath the parsed form path - {@code Type.Object.forms.Form} or {@code CommonForm.Form}
     * @param mdForm the form as the model resolved it; an owned form is contained by its owner
     * @return the names, or an empty array
     */
    private static String[] resolvedFormNames(String formPath, MdObject mdForm)
    {
        String formName = mdForm != null ? mdForm.getName() : null;
        if (formPath == null || formName == null || formName.isEmpty())
        {
            return new String[0];
        }
        String[] parts = formPath.split("\\."); //$NON-NLS-1$
        if (parts.length == 2)
        {
            // CommonForm.Name: the common form IS the resolved object.
            return new String[] {parts[0], formName};
        }
        String ownerName = formOwnerName(mdForm);
        if (parts.length != 4 || ownerName == null || ownerName.isEmpty())
        {
            return new String[0];
        }
        return new String[] {parts[0], ownerName, formName};
    }

    private static String formOwnerName(MdObject mdForm)
    {
        EObject owner = mdForm.eContainer();
        return owner instanceof MdObject ? ((MdObject)owner).getName() : null;
    }

    /**
     * The form path {@code <owner>.forms.<Form>} of a form of an external data source Table / Cube /
     * DimensionTable, in the CANONICAL owner address and names the model resolved (never the caller's
     * spelling: the workspace compares paths case-sensitively); {@code null} for any other form.
     */
    private static String nestedFormPath(String formPath, MdObject mdForm)
    {
        FormAddress address = FormAddress.ofPath(formPath);
        if (address == null || !address.isNested() || mdForm == null || mdForm.getName() == null
            || !(mdForm.eContainer() instanceof MdObject))
        {
            return null;
        }
        return MetadataNodeResolver.addressOf((MdObject)mdForm.eContainer()) + ".forms." + mdForm.getName(); //$NON-NLS-1$
    }

    /**
     * Where the module of an edited form lives, relative to the project, built from the names the
     * MODEL resolved (see {@link #resolvedFormNames}) - or {@code null} when it cannot give them.
     *
     * @param formPath the parsed form path - {@code Type.Object.forms.Form} or {@code CommonForm.Form}
     * @param mdForm the form as the model resolved it; an owned form is contained by its owner
     * @return the project-relative module path, or {@code null}
     */
    public static String formModulePath(String formPath, MdObject mdForm)
    {
        String nested = nestedFormPath(formPath, mdForm);
        if (nested != null)
        {
            return MetadataPathResolver.resolveFormModulePath(nested);
        }
        String[] names = resolvedFormNames(formPath, mdForm);
        if (names.length == 0)
        {
            return null;
        }
        return MetadataPathResolver.resolveFormModulePath(names.length == 2
            ? names[0] + "." + names[1] //$NON-NLS-1$
            : FormMemberAddress.formPathOf(names[0], names[1], names[2]));
    }

    /**
     * The address of the object that owns an edited form, the way revalidate_objects takes it:
     * {@code Type.Owner} for a form an object owns, {@code CommonForm.Name} for a common form - under
     * the English type token and in the names the MODEL resolved, so it is the object's own FQN
     * whatever case and language the caller typed - or {@code null} when the model cannot give them.
     *
     * <p>Revalidating that object is what brings the module's warnings up to date after a bind to a
     * procedure that already exists, which EDT does not re-check (issue #628, item 3).</p>
     *
     * @param formPath the parsed form path - {@code Type.Object.forms.Form} or {@code CommonForm.Form}
     * @param mdForm the form as the model resolved it; an owned form is contained by its owner
     * @return the owner's FQN, or {@code null}
     */
    public static String formOwnerAddress(String formPath, MdObject mdForm)
    {
        String nested = nestedFormPath(formPath, mdForm);
        if (nested != null)
        {
            // A form of an external data source Table / Cube is revalidated with its data source.
            String[] owner = nested.split("\\."); //$NON-NLS-1$
            return owner[0] + "." + owner[1]; //$NON-NLS-1$
        }
        String[] names = resolvedFormNames(formPath, mdForm);
        String type = names.length > 0 ? MetadataTypeUtils.toEnglishSingular(names[0]) : null;
        return type != null ? type + "." + names[1] : null; //$NON-NLS-1$
    }
}
