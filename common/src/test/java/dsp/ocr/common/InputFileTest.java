package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The rule of the lines of an input file (0023), one function for the manager and the client. */
class InputFileTest {
    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] join(byte[]... parts) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static List<String> links(List<InputFile.Line> lines) {
        return lines.stream().map(InputFile.Line::link).toList();
    }

    private static List<Integer> numbers(List<InputFile.Line> lines) {
        return lines.stream().map(InputFile.Line::lineNumber).toList();
    }

    // ---- The input file is split into lines

    @Test
    void unixAndWindowsLineBreaksGiveTheSameLines() {
        var unix = InputFile.parse(bytes("a\nb"));
        var windows = InputFile.parse(bytes("a\r\nb"));
        assertEquals(unix, windows);
        assertEquals(List.of("a", "b"), links(windows));
        assertEquals(List.of(1, 2), numbers(windows));
    }

    @Test
    void aFinalLineBreakDoesNotStartAThirdLine() {
        assertEquals(List.of(1, 2), numbers(InputFile.parse(bytes("a\nb\n"))));
        assertEquals(List.of(1, 2), numbers(InputFile.parse(bytes("a\r\nb\r\n"))));
    }

    @Test
    void noFinalLineBreakGivesTheSameLinesAsOne() {
        assertEquals(InputFile.parse(bytes("a\nb\n")), InputFile.parse(bytes("a\nb")));
    }

    @Test
    void aLoneCarriageReturnInsideALineIsNotALineBreak() {
        var lines = InputFile.parse(bytes("a\rb\nc"));
        assertEquals(List.of("a\rb", "c"), links(lines));
        assertEquals(List.of(1, 2), numbers(lines));
    }

    // ---- A blank line gets no image task

    @Test
    void blankLinesAreLeftOutAndTheFollowingLinesKeepTheirNumbers() {
        var lines = InputFile.parse(bytes("a\n\n  \nb\n"));
        assertEquals(List.of("a", "b"), links(lines));
        assertEquals(List.of(1, 4), numbers(lines));
    }

    @Test
    void aLineOfOnlyACarriageReturnIsBlank() {
        assertEquals(List.of(1, 3), numbers(InputFile.parse(bytes("a\n\r\nb\r\n"))));
    }

    @Test
    void spacesAndTabsAtBothEndsOfALinkAreRemovedAndNothingInsideIsChanged() {
        var lines = InputFile.parse(bytes(" \thttp://example.com/a b.png  \n"));
        assertEquals(List.of("http://example.com/a b.png"), links(lines));
    }

    @Test
    void theSampleInputFileGives24LinksWithTheNumbers1To24() throws IOException {
        var lines = InputFile.parse(Files.readAllBytes(Path.of("..", "samples", "input-example.txt")));
        assertEquals(24, lines.size());
        assertEquals(java.util.stream.IntStream.rangeClosed(1, 24).boxed().toList(), numbers(lines));
        assertTrue(lines.stream().allMatch(InputFile.Line::valid));
    }

    @Test
    void anEmptyFileAndAFileOfBlankLinesGiveNoLines() {
        assertEquals(List.of(), InputFile.parse(new byte[0]));
        assertEquals(List.of(), InputFile.parse(bytes("\n")));
        assertEquals(List.of(), InputFile.parse(bytes("\r\n  \n\t\n")));
        assertEquals(List.of(), InputFile.parse(bytes("  ")));
    }

    // ---- The input file is decoded as strict UTF-8

    @Test
    void anInvalidByteMakesAnInvalidLineWithTheByteInUpperCaseHex() {
        byte[] file = join(bytes("http://example.com/x\n"), bytes("http://example.com/a"), new byte[] {(byte) 0xFF},
                bytes("\nhttp://example.com/z\n"));
        var lines = InputFile.parse(file);
        assertEquals(3, lines.size());
        assertEquals(new InputFile.Line(2, "http://example.com/a\\xFF", false), lines.get(1));
    }

    @Test
    void theOtherLinesAreStillValidLinks() {
        byte[] file = join(bytes("http://x/1\n"), new byte[] {(byte) 0xC3}, bytes("\nhttp://x/3\n"));
        var lines = InputFile.parse(file);
        assertEquals(List.of(1, 2, 3), numbers(lines));
        assertEquals(List.of(true, false, true), lines.stream().map(InputFile.Line::valid).toList());
        assertEquals("\\xC3", lines.get(1).link());
    }

    @Test
    void everyInvalidByteIsWrittenAndTheValidTextBetweenThemIsKept() {
        byte[] file = join(bytes("a"), new byte[] {(byte) 0xFE, (byte) 0xFF}, bytes("b"));
        assertEquals("a\\xFE\\xFFb", InputFile.parse(file).get(0).link());
    }

    @Test
    void aTruncatedMultiByteCharacterAtTheEndOfALineIsInvalid() {
        byte[] file = join(bytes("a"), new byte[] {(byte) 0xD7}, bytes("\nb"));
        var lines = InputFile.parse(file);
        assertFalse(lines.get(0).valid());
        assertEquals("a\\xD7", lines.get(0).link());
        assertTrue(lines.get(1).valid());
    }

    @Test
    void aByteOrderMarkAtTheStartOfTheFileIsRemoved() {
        byte[] file = join(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, bytes("http://example.com/a.png\n"));
        var lines = InputFile.parse(file);
        assertEquals(List.of("http://example.com/a.png"), links(lines));
        assertEquals(List.of(1), numbers(lines));
    }

    @Test
    void aByteOrderMarkInTheMiddleIsNotRemoved() {
        byte[] file = join(bytes("a\n"), new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, bytes("b"));
        assertEquals("﻿b", InputFile.parse(file).get(1).link());
    }

    @Test
    void hebrewInALinkIsUnchanged() {
        var lines = InputFile.parse(bytes("http://example.com/תמונה.png\n"));
        assertEquals(List.of("http://example.com/תמונה.png"), links(lines));
        assertTrue(lines.get(0).valid());
    }

    @Test
    void aLinkWithACharacterOutsideTheBasicPlaneIsUnchanged() {
        var lines = InputFile.parse(bytes("http://example.com/😀.png"));
        assertEquals("http://example.com/😀.png", lines.get(0).link());
    }

    @Test
    void aLinkThatIsAlwaysWritableAsUtf8EvenWhenTheBytesWereNot() {
        byte[] file = join(new byte[] {(byte) 0xED, (byte) 0xA0, (byte) 0x80}, bytes("\n")); // an encoded lone surrogate
        var line = InputFile.parse(file).get(0);
        assertFalse(line.valid());
        // No unpaired surrogate can reach a link: it is written as \xNN, which is plain ASCII (0023).
        assertTrue(line.link().chars().allMatch(c -> c < 128), line.link());
    }
}
