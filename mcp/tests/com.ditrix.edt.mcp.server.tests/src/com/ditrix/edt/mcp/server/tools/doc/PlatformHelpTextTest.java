// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** The help's HTML as Markdown: one key per line, nothing that a reader takes for markup. */
public class PlatformHelpTextTest
{
    @Test
    public void eachListItemIsALineAndTheTextAfterTheListIsNotPartOfIt()
    {
        assertEquals("The keys: any of them.\n- After (Later) - Date. Newer;\n- Seen - Boolean. Read.\n\nThe rest.",
            PlatformHelpText.toMarkdown("The keys:<br>any of them.<ul><li>After (Later) - <a href=\"v8help://d\">Date</a>."
                + " Newer;</li><li>Seen - Boolean. Read.</li></ul><br>The rest."));
    }

    @Test
    public void aNestedListIsIndentedUnderItsItem()
    {
        assertEquals("- G - the kind:\n  - One\n  - Two\n\n  or none.\n- N - the count.",
            PlatformHelpText.toMarkdown("<ul><li>G - the kind:<ul><li>One</li><li>Two</li></ul>or none.</li>"
                + "<li>N - the count.</li></ul>"));
    }

    @Test
    public void aTableRowIsALineAndACodeSampleStaysText()
    {
        assertEquals("Keys:\n- Name - Meaning\n- Host - The a|b server\n\nSample:\nA = 1; B = 2;\nEnd.",
            PlatformHelpText.toMarkdown("Keys:<table><tbody><tr><th>Name</th><th>Meaning</th></tr>"
                + "<tr><td>Host</td><td>The a|b server</td></tr></tbody></table>Sample:<br>"
                + "<table width=\"100%\"><tbody><tr><td><p class=\"codesample\"><font>A&nbsp;=</font>&nbsp;1;<br>B = 2;"
                + "</p></td></tr></tbody></table>End."));
    }

    @Test
    public void aListTypedByHandIsAListToo()
    {
        assertEquals("Results:\n- first;\n- second.\n\nThen it ends.",
            PlatformHelpText.toMarkdown("Results: <br>- first;<br>\u2013&nbsp;second. <br>Then it ends."));
        assertEquals("Steps:\n1) open;\n2) close.",
            PlatformHelpText.toMarkdown("Steps:<br>1) open;<br>2) close."));
        assertEquals("From 5 to -1 is allowed.", PlatformHelpText.toMarkdown("From 5 to<br>-1 is allowed."));
    }

    @Test
    public void whatLooksLikeMarkdownIsEscapedOnEveryLine()
    {
        assertEquals("\\# not a heading\n- \\*one\\* \\<A\\>\n- \\- two \\[x\\](y)\n- \\_z\\_",
            PlatformHelpText.toMarkdown("# not a heading<ul><li>*one* &lt;A&gt;</li><li>- two [x](y)</li><li>_z_</li></ul>"));
    }

    @Test
    public void nothingToReadIsNull()
    {
        assertNull(PlatformHelpText.toMarkdown(null));
        assertNull(PlatformHelpText.toMarkdown("<p></p><ul><li> </li></ul>"));
    }

    @Test
    public void aLongTextIsCutAtALineEndAndSaysHowToGetTheRest()
    {
        String text = "Names:\n- first\n- second\n- third";
        assertSame("a whole text is asked for", text, PlatformHelpText.bounded(text, 5, null));
        assertSame("it fits", text, PlatformHelpText.bounded(text, text.length(), "`memberName='X'`"));
        assertEquals("Names:\n- first\n\n*Cut: 14 of 31 characters. For the full text pass `memberName='X'`.*",
            PlatformHelpText.bounded(text, 20, "`memberName='X'`"));
        String bullet = PlatformHelpText.bounded("one\n- fourfourfourfour", 12, "`a`");
        assertTrue(bullet, bullet.startsWith("one\n\n*Cut: 3 of 22"));
        String escape = PlatformHelpText.bounded("aaaaaaaaa\\*b", 10, "`a`");
        assertTrue(escape, escape.startsWith("aaaaaaaaa\n\n*Cut: 9 of 12"));
    }
}
