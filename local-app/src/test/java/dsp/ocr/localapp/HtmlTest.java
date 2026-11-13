package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HtmlTest {
    @Test
    void eachSpecialCharacterBecomesItsEntity() {
        assertEquals("&amp;", Html.escape("&"));
        assertEquals("&lt;", Html.escape("<"));
        assertEquals("&gt;", Html.escape(">"));
        assertEquals("&quot;", Html.escape("\""));
        assertEquals("&#39;", Html.escape("'"));
    }

    @Test
    void textWithNoneIsUnchanged() {
        assertEquals("3D Text שלום €", Html.escape("3D Text שלום €"));
    }

    @Test
    void ampersandIsEscapedFirstSoEntitiesAreNotEscapedTwice() {
        assertEquals("&amp;lt;", Html.escape("&lt;"));
        assertEquals("&lt;b&gt;a &amp; &quot;b&quot;&lt;/b&gt;", Html.escape("<b>a & \"b\"</b>"));
    }

    @Test
    void emptyStaysEmpty() {
        assertEquals("", Html.escape(""));
    }

    @Test
    void escapingDoesNotTouchLineBreaks() {
        assertEquals("a\r\nb\n", Html.escape("a\r\nb\n"));
    }

    @Test
    void eachKindOfLineBreakInTheMiddleIsOneBr() {
        assertEquals("a<br>b", Html.lineBreaks("a\nb"));
        assertEquals("a<br>b", Html.lineBreaks("a\r\nb"));
        assertEquals("a<br>b", Html.lineBreaks("a\rb"));
        assertEquals("a<br><br>b", Html.lineBreaks("a\n\nb"));
    }

    @Test
    void lineBreaksAtTheEndAreRemoved() {
        assertEquals("a", Html.lineBreaks("a\n"));
        assertEquals("a", Html.lineBreaks("a\r\n"));
        assertEquals("a", Html.lineBreaks("a\r\n\r\n"));
    }

    @Test
    void spacesAreKept() {
        assertEquals("a ", Html.lineBreaks("a \n"));
    }

    @Test
    void onlyLineBreaksBecomesEmpty() {
        assertEquals("", Html.lineBreaks("\n\n"));
    }

    @Test
    void onlyTheEndIsTrimmed() {
        assertEquals("<br>a", Html.lineBreaks("\na"));
    }
}
