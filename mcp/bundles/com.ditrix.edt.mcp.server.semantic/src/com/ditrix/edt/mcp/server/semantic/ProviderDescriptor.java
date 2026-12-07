// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.List;

record ProviderDescriptor(String model, String queryTemplate, String documentTemplate, String chain,
    int outputDim, int truncateDim, String revision, String localFileHash)
{
    static final ProviderDescriptor USER2 = new ProviderDescriptor("PruhaNLP/USER2-1C-code",
        "search_query: ", "search_document: ", "mean+normalize", 768, 256, "", "");
    static final ProviderDescriptor E5 = new ProviderDescriptor("intfloat/multilingual-e5-small",
        "query: ", "passage: ", "mean+normalize", 384, 384, "", "");

    ProviderDescriptor {
        if (outputDim < 1 || truncateDim < 1 || truncateDim > outputDim || truncateDim > 1024) {
            throw new IllegalArgumentException("Invalid embedding dimensions; configure truncation to at most 1024");
        }
    }

    String identity() {
        return MethodExtractor.hash(String.join("", List.of(model, queryTemplate, documentTemplate, chain,
            Integer.toString(outputDim), Integer.toString(truncateDim), revision, localFileHash)
            .stream().map(s -> s.length() + ":" + s).toList()));
    }
}
