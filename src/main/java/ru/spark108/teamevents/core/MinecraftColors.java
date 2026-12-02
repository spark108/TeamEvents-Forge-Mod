package ru.spark108.teamevents.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MinecraftColors {
    private static final Pattern CODE = Pattern.compile("[&\u00a7]([0-9a-fr])", Pattern.CASE_INSENSITIVE);
    private static final char PREFIX = '\u00a7';
    private static final char RESET = 'r';

    private MinecraftColors() {}

    public static String normalize(String value) {
        Matcher codes = CODE.matcher(value);
        StringBuffer result = new StringBuffer(value.length());
        while (codes.find()) codes.appendReplacement(result, "" + PREFIX + Character.toLowerCase(codes.group(1).charAt(0)));
        return codes.appendTail(result).toString();
    }

    /** Wraps the visible text first, then restores its colors at each line and color change. */
    public static List<String> wrap(String value, Function<String, List<String>> wrapPlain) {
        Matcher codes = CODE.matcher(value);
        if (!codes.find()) return wrapPlain.apply(value);

        StringBuilder plain = new StringBuilder(value.length());
        char[] colors = new char[value.length()];
        int source = 0;
        char color = RESET;
        do {
            int start = plain.length();
            plain.append(value, source, codes.start());
            Arrays.fill(colors, start, plain.length(), color);
            color = Character.toLowerCase(codes.group(1).charAt(0));
            source = codes.end();
        } while (codes.find());
        int start = plain.length();
        plain.append(value, source, value.length());
        Arrays.fill(colors, start, plain.length(), color);

        List<String> result = new ArrayList<>();
        int cursor = 0;
        for (String line : wrapPlain.apply(plain.toString())) {
            int position = plain.indexOf(line, cursor);
            if (position < 0 || line.isEmpty()) {
                result.add(line);
                continue;
            }
            StringBuilder styled = new StringBuilder(line.length());
            char current = RESET;
            for (int i = 0; i < line.length(); i++) {
                char next = colors[position + i];
                if (next != current) {
                    styled.append(PREFIX).append(next);
                    current = next;
                }
                styled.append(line.charAt(i));
            }
            result.add(styled.toString());
            cursor = position + line.length();
        }
        return result;
    }
}
