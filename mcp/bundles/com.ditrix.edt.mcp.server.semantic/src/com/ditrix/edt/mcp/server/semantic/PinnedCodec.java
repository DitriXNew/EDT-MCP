// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene103.Lucene103Codec;

final class PinnedCodec extends Lucene103Codec
{
    @Override public KnnVectorsFormat getKnnVectorsFormatForField(String field)
    {
        return super.getKnnVectorsFormatForField(field);
    }
}

