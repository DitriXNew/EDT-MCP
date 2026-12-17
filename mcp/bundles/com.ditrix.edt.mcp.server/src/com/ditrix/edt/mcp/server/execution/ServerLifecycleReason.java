// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.execution;

/** Who started, stopped or restarted the HTTP server; logged before the action runs. */
public enum ServerLifecycleReason
{
    AUTO_START("auto-start at EDT startup"), //$NON-NLS-1$
    PREFERENCES_START_BUTTON("Start button in preferences"), //$NON-NLS-1$
    PREFERENCES_STOP_BUTTON("Stop button in preferences"), //$NON-NLS-1$
    PREFERENCES_RESTART_BUTTON("Restart button in preferences"), //$NON-NLS-1$
    PREFERENCES_HTTP_ENABLED("HTTP enabled in preferences"), //$NON-NLS-1$
    PREFERENCES_HTTP_DISABLED("HTTP disabled in preferences"), //$NON-NLS-1$
    TOOL_SET_CHANGED("tool set changed in preferences"), //$NON-NLS-1$
    STATUS_MENU_START("Start in the status bar menu"), //$NON-NLS-1$
    STATUS_MENU_STOP("Stop in the status bar menu"), //$NON-NLS-1$
    STATUS_MENU_RESTART("Restart in the status bar menu"), //$NON-NLS-1$
    EDT_SHUTDOWN("EDT shutdown"); //$NON-NLS-1$

    private final String initiator;

    ServerLifecycleReason(String initiator)
    {
        this.initiator = initiator;
    }

    /** @return the initiator as the log names it */
    public String initiator()
    {
        return initiator;
    }

    @Override
    public String toString()
    {
        return initiator;
    }
}
