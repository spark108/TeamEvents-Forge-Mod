package ru.spark108.teamevents.client;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiScreen;
import org.lwjgl.input.Keyboard;

import java.util.List;

/** A wrapped text input which stores hard line breaks as ordinary document characters. */
final class TextArea extends Gui {
    private static final int PADDING = 6;
    private static final int SCROLL_WIDTH = 4;
    private static final int SELECTION = 0xff404f68;

    static final class State {
        final int anchor, caret, firstLine;
        final boolean focused;

        State(int anchor, int caret, int firstLine, boolean focused) {
            this.anchor = anchor;
            this.caret = caret;
            this.firstLine = firstLine;
            this.focused = focused;
        }
    }

    private final TextAreaBuffer buffer;
    private final FontRenderer font;
    private final int x, y, width, height, lineHeight, visibleLines, textWidth;
    private final boolean allowLineBreaks;
    private final boolean visible;
    private List<TextAreaBuffer.Line> lines;
    private int firstLine;
    private int caretAffinity = -1;
    private int verticalTarget = -1;
    private boolean focused;
    private boolean dragging;
    private int scrollGrab = -1;
    private long blinkStart;

    TextArea(FontRenderer font, int x, int y, int width, int height, int lineHeight,
             String value, int limit, boolean allowLineBreaks, boolean visible, State initial) {
        this.font = font;
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.lineHeight = lineHeight;
        this.allowLineBreaks = allowLineBreaks;
        this.visible = visible;
        this.visibleLines = Math.max(1, (height - 2 * PADDING) / lineHeight);
        this.textWidth = Math.max(1, width - 2 * PADDING - SCROLL_WIDTH - 1);
        this.buffer = new TextAreaBuffer(value, limit, allowLineBreaks);
        reflow();
        if (initial != null) {
            buffer.select(initial.anchor, initial.caret);
            firstLine = Math.max(0, Math.min(maxFirstLine(), initial.firstLine));
            focused = visible && initial.focused;
        }
        if (focused) revealCaret();
    }

    String value() { return buffer.value(); }

    State state() {
        return new State(buffer.anchor(), buffer.caret(), firstLine, focused);
    }

    boolean keyTyped(char character, int code) {
        if (!visible || !focused || code == Keyboard.KEY_ESCAPE) return false;
        boolean control = GuiScreen.isCtrlKeyDown();
        boolean shift = GuiScreen.isShiftKeyDown();
        if (control) {
            switch (code) {
                case Keyboard.KEY_A:
                    buffer.select(0, buffer.value().length());
                    caretAffinity = -1;
                    verticalTarget = -1;
                    revealCaret();
                    return true;
                case Keyboard.KEY_C:
                    if (buffer.selected()) GuiScreen.setClipboardString(buffer.selection());
                    return true;
                case Keyboard.KEY_X:
                    if (buffer.selected()) {
                        GuiScreen.setClipboardString(buffer.selection());
                        edit("");
                    }
                    return true;
                case Keyboard.KEY_V:
                    String pasted = GuiScreen.getClipboardString();
                    if (!pasted.isEmpty()) edit(pasted);
                    return true;
                default: break;
            }
        }
        switch (code) {
            case Keyboard.KEY_RETURN:
            case Keyboard.KEY_NUMPADENTER:
                if (allowLineBreaks) edit("\n");
                return true;
            case Keyboard.KEY_TAB:
                if (allowLineBreaks) edit("\t");
                return true;
            case Keyboard.KEY_LEFT: horizontal(-1, shift, control); return true;
            case Keyboard.KEY_RIGHT: horizontal(1, shift, control); return true;
            case Keyboard.KEY_UP: vertical(-1, shift); return true;
            case Keyboard.KEY_DOWN: vertical(1, shift); return true;
            case Keyboard.KEY_PRIOR: vertical(-visibleLines, shift); return true;
            case Keyboard.KEY_NEXT: vertical(visibleLines, shift); return true;
            case Keyboard.KEY_HOME:
            case Keyboard.KEY_END:
                endOfRow(code == Keyboard.KEY_END, shift, control);
                return true;
            case Keyboard.KEY_BACK: erase(-1, control); return true;
            case Keyboard.KEY_DELETE: erase(1, control); return true;
            default:
                if (!control && character >= ' ' && !Character.isISOControl(character)) {
                    edit(Character.toString(character));
                    return true;
                }
                return false;
        }
    }

    void mouseDown(int mouseX, int mouseY, int button) {
        if (button != 0) return;
        focused = contains(mouseX, mouseY);
        scrollGrab = -1;
        ScrollTrack track = scrollTrack();
        if (focused && track != null && mouseX >= x + width - PADDING - 3 && track.contains(mouseY)) {
            dragging = false;
            if (track.onThumb(mouseY)) scrollGrab = mouseY - track.thumbTop;
            else firstLine = track.pageAt(mouseY);
            return;
        }
        dragging = focused;
        if (dragging) placeCaret(mouseX, mouseY, GuiScreen.isShiftKeyDown());
    }

    boolean mouseDrag(int mouseX, int mouseY, int button) {
        if (button != 0) return false;
        if (scrollGrab >= 0) {
            ScrollTrack track = scrollTrack();
            if (track != null) firstLine = track.dragTo(mouseY, scrollGrab);
            return true;
        }
        if (!dragging) return false;
        if (mouseY < y) firstLine = Math.max(0, firstLine - 1);
        if (mouseY >= y + height) firstLine = Math.min(maxFirstLine(), firstLine + 1);
        placeCaret(mouseX, mouseY, true);
        return true;
    }

    void mouseUp(int button) {
        if (button == 0) {
            dragging = false;
            scrollGrab = -1;
        }
    }

    boolean wheel(int mouseX, int mouseY, int direction) {
        if (!contains(mouseX, mouseY)) return false;
        int target = Math.max(0, Math.min(maxFirstLine(), firstLine + direction * 3));
        if (target == firstLine) return false;
        firstLine = target;
        return true;
    }

    private boolean contains(int mouseX, int mouseY) {
        return visible && mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    private void placeCaret(int mouseX, int mouseY, boolean extend) {
        int relativeLine = Math.max(0, Math.min(visibleLines - 1, Math.floorDiv(mouseY - y - PADDING, lineHeight)));
        int row = Math.min(lines.size() - 1, firstLine + relativeLine);
        move(positionAt(lines.get(row), mouseX - x - PADDING), extend, row, false);
    }

    private void horizontal(int step, boolean extend, boolean byWord) {
        int target = !extend && buffer.selected() ? step < 0 ? buffer.selectionStart() : buffer.selectionEnd()
                : buffer.adjacent(buffer.caret(), step, byWord);
        move(target, extend, -1, false);
    }

    private void endOfRow(boolean end, boolean extend, boolean document) {
        int row = caretRow();
        TextAreaBuffer.Line span = lines.get(row);
        int target = document ? end ? buffer.value().length() : 0 : end ? span.end : span.start;
        move(target, extend, document ? -1 : row, false);
    }

    private void vertical(int advance, boolean extend) {
        int row = caretRow();
        if (verticalTarget < 0) verticalTarget = widthBetween(lines.get(row).start, buffer.caret());
        int dest = Math.max(0, Math.min(lines.size() - 1, row + advance));
        move(positionAt(lines.get(dest), verticalTarget), extend, dest, true);
    }

    private void move(int target, boolean extend, int row, boolean vertical) {
        buffer.move(target, extend);
        caretAffinity = row;
        if (!vertical) verticalTarget = -1;
        revealCaret();
    }

    private void erase(int direction, boolean byWord) {
        if (!buffer.selected()) buffer.move(buffer.adjacent(buffer.caret(), direction, byWord), true);
        if (buffer.selected()) edit("");
    }

    private void edit(String input) {
        String previous = buffer.value();
        if (!buffer.replace(input)) return;
        caretAffinity = -1;
        verticalTarget = -1;
        if (!previous.equals(buffer.value())) reflow();
        revealCaret();
    }

    private void reflow() { lines = buffer.lines(textWidth, this::measure); }

    private void revealCaret() {
        int row = caretRow();
        firstLine = Math.max(0, Math.min(firstLine, maxFirstLine()));
        if (row < firstLine) firstLine = row;
        if (row >= firstLine + visibleLines) firstLine = row - visibleLines + 1;
        blinkStart = System.nanoTime();
    }

    private int caretRow() {
        int caret = buffer.caret();
        if (caretAffinity >= 0 && caretAffinity < lines.size()) {
            TextAreaBuffer.Line preferred = lines.get(caretAffinity);
            if (caret >= preferred.start && caret <= preferred.end) return caretAffinity;
        }
        for (int i = lines.size() - 1; i > 0; i--) {
            if (lines.get(i).start <= caret) return i;
        }
        return 0;
    }

    private int positionAt(TextAreaBuffer.Line line, int x) {
        int position = line.start;
        int previous = 0;
        while (position < line.end) {
            int after = buffer.value().offsetByCodePoints(position, 1);
            int next = widthBetween(line.start, after);
            if (x < previous + (next - previous + 1) / 2) return position;
            position = after;
            previous = next;
        }
        return line.end;
    }

    private int maxFirstLine() { return Math.max(0, lines.size() - visibleLines); }
    private int widthBetween(int from, int to) { return measure(buffer.value().substring(from, to)); }
    private int measure(String text) { return font.getStringWidth(display(text)); }
    private static String display(String value) { return value.replace("\t", "    "); }

    void draw() {
        if (!visible) return;
        GuiArtwork.rounded(x, y, x + width, y + height, 5, focused ? EventScreen.ACCENT : EventScreen.LINE);
        GuiArtwork.rounded(x + 1, y + 1, x + width - 1, y + height - 1, 4, EventScreen.PAPER);
        int from = buffer.selectionStart();
        int to = buffer.selectionEnd();
        int cursorRow = caretRow();
        int left = x + PADDING;
        for (int row = firstLine; row < Math.min(lines.size(), firstLine + visibleLines); row++) {
            TextAreaBuffer.Line span = lines.get(row);
            int baseline = y + PADDING + (row - firstLine) * lineHeight;
            int start = Math.max(from, span.start);
            int end = Math.min(to, span.end);
            boolean selectedBreak = span.end < buffer.value().length() && buffer.value().charAt(span.end) == '\n'
                    && from <= span.end && to > span.end;
            if (start < end || selectedBreak) {
                int leftMark = left + Math.min(textWidth, widthBetween(span.start, start));
                int rightMark = left + Math.min(textWidth + 1, widthBetween(span.start, end) + (selectedBreak ? 4 : 0));
                drawRect(leftMark, baseline - 1, rightMark, baseline + font.FONT_HEIGHT + 1, SELECTION);
            }
            font.drawString(display(buffer.value().substring(span.start, span.end)), left, baseline, EventScreen.INK);
            if (focused && row == cursorRow && (System.nanoTime() - blinkStart) / 500000000L % 2 == 0) {
                int cursor = left + Math.min(textWidth, widthBetween(span.start, buffer.caret()));
                drawRect(cursor, baseline - 1, cursor + 1, baseline + font.FONT_HEIGHT + 1, EventScreen.ACCENT);
            }
        }
        ScrollTrack track = scrollTrack();
        if (track != null) drawScrollbar(track);
    }

    private ScrollTrack scrollTrack() {
        return ScrollTrack.create(y + PADDING, y + height - PADDING, firstLine, visibleLines, lines.size());
    }

    private void drawScrollbar(ScrollTrack track) {
        int mark = x + width - PADDING;
        GuiArtwork.rounded(mark, track.top, mark + 3, track.bottom, 1, EventScreen.LINE);
        GuiArtwork.rounded(mark, track.thumbTop, mark + 3, track.thumbBottom, 1,
                focused ? EventScreen.ACCENT : EventScreen.MUTED);
    }
}
