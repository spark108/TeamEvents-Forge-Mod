package ru.spark108.teamevents.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.UUID;

public final class Json {
    private Json() {}

    public static String text(JsonObject object, String key, String fallback, int limit) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) return fallback;
        require(element.isJsonPrimitive() && element.getAsJsonPrimitive().isString(), "invalid_" + key);
        String value = element.getAsString();
        require(value.length() <= limit, "invalid_" + key);
        return value;
    }

    public static long number(JsonObject object, String key, long fallback, long min, long max) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) return fallback;
        require(element.isJsonPrimitive(), "invalid_" + key);
        try {
            String value = element.getAsString();
            require(value.length() <= 20, "invalid_" + key);
            long number = Long.parseLong(value);
            require(number >= min && number <= max, "invalid_" + key);
            return number;
        } catch (NumberFormatException exception) {
            throw new Rejection("invalid_" + key);
        }
    }

    public static boolean flag(JsonObject object, String key, boolean fallback) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) return fallback;
        require(element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean(), "invalid_" + key);
        return element.getAsBoolean();
    }

    public static JsonArray array(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (element == null || element.isJsonNull()) return new JsonArray();
        require(element.isJsonArray(), "invalid_" + key);
        return element.getAsJsonArray();
    }

    public static JsonObject object(JsonElement element, String key) {
        require(element != null && element.isJsonObject(), "invalid_" + key);
        return element.getAsJsonObject();
    }

    public static JsonObject parse(String value) {
        return new JsonParser().parse(value).getAsJsonObject();
    }

    public static String id(JsonObject object, String key) {
        String id = text(object, key, "", 48);
        require(id.matches("[a-z0-9_-]{1,48}"), "invalid_" + key);
        return id;
    }

    public static String uuid(String value) {
        try {
            String id = UUID.fromString(value).toString();
            require(id.equalsIgnoreCase(value), "invalid_uuid");
            return id;
        } catch (IllegalArgumentException exception) {
            throw new Rejection("invalid_uuid");
        }
    }

    public static String choice(JsonObject object, String key, String fallback, String... values) {
        String input = text(object, key, fallback, 48);
        for (String value : values) {
            if (value.equals(input)) return value;
        }
        throw new Rejection("invalid_" + key);
    }

    public static void require(boolean valid, String code) {
        if (!valid) throw new Rejection(code);
    }

    public static final class Rejection extends RuntimeException {
        public Rejection(String code) {
            super(code);
        }
    }
}
