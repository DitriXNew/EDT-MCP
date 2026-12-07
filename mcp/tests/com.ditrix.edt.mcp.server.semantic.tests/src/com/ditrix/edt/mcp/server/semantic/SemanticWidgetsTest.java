// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.*;
import org.junit.Test;

public class SemanticWidgetsTest {
    @Test public void createsViewAndIndicatorWidgets() {
        assumeTrue("SWT UI tests require Windows or an available display",
            System.getProperty("os.name").startsWith("Windows") || System.getenv("DISPLAY") != null
                || System.getenv("WAYLAND_DISPLAY") != null);
        Display display = Display.getCurrent();
        boolean own = display == null;
        if (own) { display = new Display(); }
        Shell shell = new Shell(display);
        var view = new SemanticSearchView();
        var indicator = new SemanticStatusContribution();
        try {
            var content = new Composite(shell, SWT.NONE);
            view.build(content, java.util.List.of("base"));
            assertTrue(content.getChildren().length >= 6);
            var status = indicator.build(shell, false);
            assertFalse(status.isDisposed());
            assertEquals(1, ((Composite)status).getChildren().length);
            assertNotNull(((Composite)status).getChildren()[0].getLayoutData());
        } finally {
            view.dispose();
            indicator.dispose();
            shell.dispose();
            if (own) { display.dispose(); }
        }
    }
}
