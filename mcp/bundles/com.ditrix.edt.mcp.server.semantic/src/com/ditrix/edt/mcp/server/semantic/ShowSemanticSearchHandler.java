// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import org.eclipse.core.commands.*;
import org.eclipse.ui.handlers.HandlerUtil;

public final class ShowSemanticSearchHandler extends AbstractHandler {
    @Override public Object execute(ExecutionEvent event) {
        SemanticUi.show(HandlerUtil.getActiveWorkbenchWindow(event));
        return null;
    }
}
