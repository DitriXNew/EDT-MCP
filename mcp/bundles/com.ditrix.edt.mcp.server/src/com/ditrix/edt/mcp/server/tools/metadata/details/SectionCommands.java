/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceAddress;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport;

/** Validates and renders section command interface addresses. */
public final class SectionCommands
{
    private SectionCommands()
    {
    }

    /**
     * Renders a section's command interface: its panel groups in display order, each with its
     * commands, their visibility and what the section customizes. Read from EDT's computed command
     * interface inside one BM read transaction.
     */
    static void appendCommandInterfaceView(CommandInterfaceAddress address, String fqn, StringBuilder sb,
        List<String[]> failures, RenderContext ctx)
    {
        String refusal = commandInterfaceRefusal(address, ctx);
        if (refusal != null)
        {
            failures.add(new String[] { fqn, refusal });
            return;
        }
        Boolean computed = CommandInterfaceSupport.isComputed(ctx.project);
        CommandInterfaceSupport.Snapshot snapshot = CommandInterfaceSupport.read(ctx.bmModel, address);
        if (snapshot.error != null)
        {
            failures.add(new String[] { fqn, snapshot.error });
            return;
        }
        String note = Boolean.FALSE.equals(computed) ? CommandInterfaceSupport.staleNote() : null;
        if (snapshot.ownership == CommandInterfaceSupport.SectionOwnership.ADOPTED)
        {
            String adopted = CommandInterfaceSupport.adoptedSectionNote(snapshot.extensionState);
            note = note == null ? adopted : note + " " + adopted; //$NON-NLS-1$
        }
        sb.append(snapshot.section.render(note, ctx.isExtensionProject));
        sb.append(MetadataDetailsView.SECTION_SEPARATOR);
    }

    /** Why a command-interface address cannot be read in this request, or {@code null}. */
    private static String commandInterfaceRefusal(CommandInterfaceAddress address, RenderContext ctx)
    {
        if (ctx.assignable)
        {
            return "a command interface has no assignable properties: read it without 'assignable', and " //$NON-NLS-1$
                + "change its commands with modify_metadata 'commands'"; //$NON-NLS-1$
        }
        if (address.kind() == CommandInterfaceAddress.Kind.SECTIONS_PANEL)
        {
            return CommandInterfaceSupport.sectionsPanelRefusal();
        }
        if (ctx.scope.isExternalObjects())
        {
            return "an external-objects project has no command interface; address it in the " //$NON-NLS-1$
                + "configuration project"; //$NON-NLS-1$
        }
        return ctx.bmModel == null ? "the project's BM model is not available" : null; //$NON-NLS-1$
    }

    /**
     * Whether a three-part FQN puts a command interface under an object that has none, e.g.
     * {@code Catalog.Products.CommandInterface}. Package-visible for tests.
     */
    public static boolean isMisaddressedCommandInterface(String fqn)
    {
        return fqn != null && fqn.trim().split("\\.", -1).length == 3 //$NON-NLS-1$
            && CommandInterfaceAddress.hasCommandInterfaceTail(fqn)
            && CommandInterfaceAddress.parse(fqn) == null;
    }
}
