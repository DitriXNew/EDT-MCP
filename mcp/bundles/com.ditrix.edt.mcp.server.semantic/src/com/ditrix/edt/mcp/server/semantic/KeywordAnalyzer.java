// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.CharArraySet;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.StopFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.en.EnglishPossessiveFilter;
import org.apache.lucene.analysis.en.PorterStemFilter;
import org.apache.lucene.analysis.miscellaneous.ASCIIFoldingFilter;
import org.apache.lucene.analysis.snowball.SnowballFilter;
import org.apache.lucene.analysis.standard.StandardTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.tartarus.snowball.ext.RussianStemmer;

final class KeywordAnalyzer extends Analyzer
{
    private static final CharArraySet DECLARATION = new CharArraySet(List.of(
        "procedure", "function", "export", "val",
        "\u043f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430", "\u0444\u0443\u043d\u043a\u0446\u0438\u044f",
        "\u044d\u043a\u0441\u043f\u043e\u0440\u0442", "\u0437\u043d\u0430\u0447"), false);
    private final String language;
    private final boolean signature;

    KeywordAnalyzer(String language, boolean signature)
    {
        this.language = language;
        this.signature = signature;
    }

    @Override protected TokenStreamComponents createComponents(String field)
    {
        var tokenizer = new StandardTokenizer();
        TokenStream stream = new LowerCaseFilter(new IdentifierSplitter(tokenizer));
        if (signature) { stream = new StopFilter(stream, DECLARATION); }
        stream = switch (language) {
            case "ru" -> new SnowballFilter(stream, new RussianStemmer());
            case "en" -> new PorterStemFilter(new EnglishPossessiveFilter(stream));
            default -> new ASCIIFoldingFilter(stream);
        };
        return new TokenStreamComponents(tokenizer, stream);
    }

    List<String> tokens(String text) throws IOException
    {
        try (var stream = tokenStream("", text))
        {
            var result = new ArrayList<String>();
            var term = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) { result.add(term.toString()); }
            stream.end();
            return result;
        }
    }
}

