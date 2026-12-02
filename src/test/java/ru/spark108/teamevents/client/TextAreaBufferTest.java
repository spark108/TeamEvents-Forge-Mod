package ru.spark108.teamevents.client;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class TextAreaBufferTest {
    @Test
    public void preservesHardBreaksAndLiteralSnbtEscapesWhenPasting() {
        TextAreaBuffer document = new TextAreaBuffer("", 2000, true);
        String tag = "{\r\n\tlabel:\"line\\nquoted\\\\value\"\r\n}";
        assertTrue(document.replace(tag));
        assertEquals("{\n\tlabel:\"line\\nquoted\\\\value\"\n}", document.value());
        assertTrue(document.replace("\n"));
        assertTrue(document.value().endsWith("}\n"));
    }

    @Test
    public void softWrapNeverChangesTheStoredTextOrDropsHardEmptyLines() {
        String original = "red blue\n\n123456\n";
        TextAreaBuffer document = new TextAreaBuffer(original, 100, true);
        List<TextAreaBuffer.Line> lines = document.lines(4, String::length);
        List<String> visible = new ArrayList<>();
        for (TextAreaBuffer.Line line : lines) visible.add(original.substring(line.start, line.end));
        assertEquals(Arrays.asList("red ", "blue", "", "1234", "56", ""), visible);
        assertEquals(original, document.value());
        assertEquals(6, lines.size());
        assertEquals(4, document.lines(30, String::length).size());
    }

    @Test
    public void selectionAndReplacementUseWholeDocumentOffsets() {
        TextAreaBuffer document = new TextAreaBuffer("first\nsecond", 24, true);
        document.select(9, 3);
        assertEquals("st\nsec", document.selection());
        assertTrue(document.replace("!\r\n"));
        assertEquals("fir!\nond", document.value());
        assertEquals(5, document.caret());
        assertFalse(document.selected());
    }

    @Test
    public void wrappedCommandRejectsPastedLineBreaksAndControlCharacters() {
        TextAreaBuffer command = new TextAreaBuffer("give player item", 512, false);
        command.select(0, command.value().length());
        assertFalse(command.replace("give player item\ngive player other"));
        assertFalse(command.replace("give\tplayer item"));
        assertEquals("give player item", command.value());
        assertTrue(command.selected());
        assertTrue(command.replace("give player other"));
        assertEquals("give player other", command.value());
        assertTrue(command.lines(5, String::length).size() > 1);
    }

    @Test
    public void pasteLimitAndMovementNeverSplitSurrogatePairs() {
        String glyph = new String(Character.toChars(0x1F600));
        TextAreaBuffer document = new TextAreaBuffer("abc", 5, true);
        assertTrue(document.replace(glyph + "z"));
        assertEquals("abc" + glyph, document.value());
        assertEquals(3, document.adjacent(5, -1, false));
        document.move(4, false);
        assertEquals(3, document.caret());
        document.select(5, 3);
        assertTrue(document.replace("Z" + glyph));
        assertEquals("abcZ", document.value());
    }
}

