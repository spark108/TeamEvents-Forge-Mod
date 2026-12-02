package ru.spark108.teamevents.command;

import net.minecraft.util.ChatComponentTranslation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class ConsoleLanguage {
    private static final Map<String, String> ENGLISH = read("en_US");
    private static final Map<String, String> RUSSIAN = read("ru_RU");

    private ConsoleLanguage() {}

    static String format(String language, String key, Object... args) {
        Map<String, String> selected = "en_US".equalsIgnoreCase(language) ? ENGLISH : RUSSIAN;
        String pattern = selected.getOrDefault(key, ENGLISH.getOrDefault(key, key));
        Object[] converted = args.clone();
        for (int i = 0; i < converted.length; i++) {
            if (converted[i] instanceof ChatComponentTranslation) {
                ChatComponentTranslation nested = (ChatComponentTranslation) converted[i];
                converted[i] = format(language, nested.getKey(), nested.getFormatArgs());
            }
        }
        return String.format(Locale.ROOT, pattern, converted);
    }

    private static Map<String, String> read(String locale) {
        Map<String, String> entries = new HashMap<>();
        String resource = "/assets/teamevents/lang/" + locale + ".lang";
        try (InputStream stream = ConsoleLanguage.class.getResourceAsStream(resource)) {
            if (stream == null) return entries;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int split = line.indexOf('=');
                    if (split > 0 && !line.startsWith("#")) {
                        entries.put(line.substring(0, split), line.substring(split + 1));
                    }
                }
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read TeamEvents language " + locale, exception);
        }
        return entries;
    }
}

