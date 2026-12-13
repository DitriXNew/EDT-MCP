/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.core.commands.Parameterization;
import org.eclipse.core.commands.ParameterizedCommand;
import org.eclipse.core.commands.common.NotDefinedException;
import org.eclipse.jface.bindings.Binding;
import org.eclipse.jface.bindings.keys.KeySequence;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import org.eclipse.ui.keys.IBindingService;

import com.ditrix.edt.mcp.server.tags.TagConstants;

/** Keyboard shortcuts currently bound to tag toggle commands. */
final class TagMenuBindings
{
    private TagMenuBindings() { }

    /**
     * Gets the hotkey string for the toggleTag command with the given index.
     * Retrieves the actual keybinding from Eclipse's IBindingService.
     *
     * @param hotkeyIndex the tag index (1-10, where 10 is displayed as 0)
     * @return the formatted key sequence (e.g., "Ctrl+Alt+1"), or null if no binding
     */
    static String getHotkeyString(int hotkeyIndex) {
        try {
            IBindingService bindingService = PlatformUI.getWorkbench().getService(IBindingService.class);
            if (bindingService == null) {
                return null;
            }

            // Convert index 10 to 0 (as used in keybindings)
            String indexParam = String.valueOf(hotkeyIndex == 10 ? 0 : hotkeyIndex);

            // Create parameterized command
            ICommandService commandService = PlatformUI.getWorkbench().getService(ICommandService.class);
            if (commandService == null) {
                return null;
            }

            var command = commandService.getCommand(TagConstants.TOGGLE_TAG_COMMAND_ID);
            if (command == null || !command.isDefined()) {
                return null;
            }

            Parameterization parameterization = new Parameterization(
                command.getParameter(TagConstants.PARAM_TAG_INDEX), indexParam);
            ParameterizedCommand paramCommand = new ParameterizedCommand(
                command, new Parameterization[] { parameterization });

            // Get active bindings for this command
            Binding[] bindings = bindingService.getBindings();
            return findFormattedKeySequence(bindings, paramCommand);
        } catch (NotDefinedException e) {
            return null;
        }
    }

    /**
     * Scans {@code bindings} for the one bound to {@code paramCommand} and returns its
     * trigger as a formatted key sequence, or {@code null} when no key-sequence binding
     * matches.
     */
    private static String findFormattedKeySequence(Binding[] bindings, ParameterizedCommand paramCommand) {
        for (Binding binding : bindings) {
            ParameterizedCommand boundCommand = binding.getParameterizedCommand();
            if (boundCommand != null && boundCommand.equals(paramCommand)) {
                KeySequence keySequence = binding.getTriggerSequence() instanceof KeySequence ?
                    (KeySequence) binding.getTriggerSequence() : null;
                if (keySequence != null) {
                    return keySequence.format();
                }
            }
        }

        return null;
    }
}
