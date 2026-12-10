// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

/** Common embedding/checkpoint input for every indexed source. */
sealed interface IndexedDocument permits MethodDocument, TextDocument {
    String project();
    String path();
    String key();
    String embedText();
    default String address() { return project() + "/" + path(); }
}
