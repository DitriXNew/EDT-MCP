// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.text.MessageFormat;
import java.util.ResourceBundle;

final class UiMessages {
    private static final ResourceBundle BUNDLE = ResourceBundle.getBundle("com.ditrix.edt.mcp.server.semantic.messages");
    static String text(String key, Object... args) {
        return MessageFormat.format(BUNDLE.getString(key), args);
    }
}
