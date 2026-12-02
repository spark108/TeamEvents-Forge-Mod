package ru.spark108.teamevents.game;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.UUID;

final class GameValues {
    private GameValues() {}

    static String string(JsonObject object, String field, String fallback) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull()) { return fallback; }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new Failure("invalid_arguments");
        }
        return element.getAsString();
    }

    static long number(JsonObject object, String field, long fallback) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull()) { return fallback; }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new Failure("invalid_arguments");
        }
        try {
            return element.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException | NumberFormatException badNumber) {
            throw new Failure("invalid_arguments");
        }
    }

    static boolean flag(JsonObject object, String field, boolean fallback) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull()) { return fallback; }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) {
            throw new Failure("invalid_arguments");
        }
        return element.getAsBoolean();
    }

    static JsonArray array(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull()) { return new JsonArray(); }
        if (!element.isJsonArray()) { throw new Failure("invalid_arguments"); }
        return element.getAsJsonArray();
    }

    static JsonObject object(JsonElement element) {
        if (element == null || !element.isJsonObject()) { throw new Failure("invalid_arguments"); }
        return element.getAsJsonObject();
    }

    static UUID uuid(String text) {
        try {
            UUID value = UUID.fromString(text);
            if (value.toString().equals(text)) { return value; }
        } catch (IllegalArgumentException ignored) {
            // UUID.fromString accepts some abbreviated forms; the wire format does not.
        }
        throw new Failure("invalid_arguments");
    }

    static String challengeId(JsonObject object) {
        String id = string(object, "id", "");
        if (!id.matches("[a-z0-9_-]{1,48}")) { throw new Failure("invalid_id"); }
        return id;
    }

    static final class Failure extends RuntimeException {
        final String code;

        Failure(String code) {
            super(code);
            this.code = code;
        }
    }
}
