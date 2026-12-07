// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;
import org.apache.lucene.codecs.KnnVectorsFormat;
import org.apache.lucene.codecs.lucene103.Lucene103Codec;
import org.apache.lucene.codecs.lucene99.Lucene99HnswVectorsFormat;

final class PinnedCodec extends Lucene103Codec
{
    private final KnnVectorsFormat vectors = new Lucene99HnswVectorsFormat();
    @Override public KnnVectorsFormat getKnnVectorsFormatForField(String field)
    {
        return vectors;
    }
}
