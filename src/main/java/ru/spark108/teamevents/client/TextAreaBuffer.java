package ru.spark108.teamevents.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/** Keeps document offsets stable across soft wraps. */
final class TextAreaBuffer {
    static final class Line {
        final int start, end;

        Line(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

    private final int limit;
    private final boolean allowLineBreaks;
    private String value;
    private int caret;
    private int anchor;

    TextAreaBuffer(String value, int limit, boolean allowLineBreaks) {
        this.limit = limit;
        this.allowLineBreaks = allowLineBreaks;
        this.value = fit(normalize(value), limit);
        caret = anchor = this.value.length();
    }

    String value() { return value; }
    int caret() { return caret; }
    int anchor() { return anchor; }
    int selectionStart() { return Math.min(caret, anchor); }
    int selectionEnd() { return Math.max(caret, anchor); }
    boolean selected() { return caret != anchor; }
    String selection() { return value.substring(selectionStart(), selectionEnd()); }

    void select(int anchor, int caret) {
        this.anchor = bound(anchor);
        this.caret = bound(caret);
    }

    void move(int target, boolean extend) {
        select(extend ? anchor : target, target);
    }

    boolean replace(String incoming) {
        if (!allowLineBreaks && incoming.chars().anyMatch(Character::isISOControl)) return false;
        int from = selectionStart();
        int to = selectionEnd();
        String inserted = fit(normalize(incoming), limit - value.length() + to - from);
        value = value.substring(0, from) + inserted + value.substring(to);
        select(from + inserted.length(), from + inserted.length());
        return true;
    }

    int adjacent(int position, int direction, boolean byWord) {
        if (direction < 0 && position == 0 || direction > 0 && position == value.length()) return position;
        if (!byWord) return value.offsetByCodePoints(position, direction);
        if (direction < 0) {
            while (position > 0 && Character.isWhitespace(value.codePointBefore(position))) {
                position = value.offsetByCodePoints(position, -1);
            }
            while (position > 0 && !Character.isWhitespace(value.codePointBefore(position))) {
                position = value.offsetByCodePoints(position, -1);
            }
        } else {
            while (position < value.length() && !Character.isWhitespace(value.codePointAt(position))) {
                position = value.offsetByCodePoints(position, 1);
            }
            while (position < value.length() && Character.isWhitespace(value.codePointAt(position))) {
                position = value.offsetByCodePoints(position, 1);
            }
        }
        return position;
    }

    List<Line> lines(int width, ToIntFunction<String> measure) {
        List<Line> result = new ArrayList<>();
        int start = 0;
        while (true) {
            int newline = value.indexOf('\n', start);
            int end = newline < 0 ? value.length() : newline;
            if (start == end) result.add(new Line(start, end));
            while (start < end) {
                int next = endOfLine(start, end, width, measure);
                result.add(new Line(start, next));
                start = next;
            }
            if (newline < 0) return result;
            start = newline + 1;
        }
    }

    private int endOfLine(int start, int end, int width, ToIntFunction<String> measure) {
        if (measure.applyAsInt(value.substring(start, end)) <= width) return end;
        int accepted = start;
        int wordEnd = start;
        while (accepted < end) {
            int codePoint = value.codePointAt(accepted);
            int next = accepted + Character.charCount(codePoint);
            if (measure.applyAsInt(value.substring(start, next)) > width) {
                if (accepted == start) return next;
                return wordEnd > start ? wordEnd : accepted;
            }
            if (Character.isWhitespace(codePoint)) wordEnd = next;
            accepted = next;
        }
        return end;
    }

    private int bound(int position) {
        int target = Math.max(0, Math.min(position, value.length()));
        return target > 0 && target < value.length() && Character.isLowSurrogate(value.charAt(target))
                && Character.isHighSurrogate(value.charAt(target - 1)) ? target - 1 : target;
    }

    private static String normalize(String text) {
        StringBuilder normalized = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char current = text.charAt(i);
            if (current == '\r') {
                normalized.append('\n');
                if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
            } else if (current == '\n' || current == '\t' || !Character.isISOControl(current)) {
                normalized.append(current);
            }
        }
        return normalized.toString();
    }

    private static String fit(String text, int limit) {
        if (text.length() <= limit) return text;
        int length = limit;
        if (length > 0 && Character.isHighSurrogate(text.charAt(length - 1))
                && Character.isLowSurrogate(text.charAt(length))) length--;
        return text.substring(0, length);
    }
}

