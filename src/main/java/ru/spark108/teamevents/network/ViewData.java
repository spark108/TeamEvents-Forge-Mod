package ru.spark108.teamevents.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Tolerant reads for optional presentation fields and older server data. */
public final class ViewData {
    private ViewData() {}

    public static String text(JsonObject data, String field, String fallback) {
        JsonElement value = data.get(field);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : fallback;
    }

    public static long number(JsonObject data, String field, long fallback) {
        try {
            return Long.parseLong(text(data, field, ""));
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    public static boolean flag(JsonObject data, String field, boolean fallback) {
        JsonElement value = data.get(field);
        return value != null && value.isJsonPrimitive() ? value.getAsBoolean() : fallback;
    }

    public static JsonObject object(JsonObject data, String field) {
        return object(data.get(field));
    }

    public static JsonObject object(JsonElement value) {
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
    }

    public static JsonArray array(JsonObject data, String field) {
        JsonElement value = data.get(field);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    public static String teamLeaderName(JsonObject team) {
        String nickname = text(team, "leaderName", "");
        if (!nickname.isEmpty()) return nickname;
        String leader = text(team, "leader", "");
        if (leader.isEmpty()) return "";
        for (JsonElement entry : array(team, "members")) {
            JsonObject member = object(entry);
            if (leader.equals(text(member, "id", ""))) {
                String name = text(member, "name", "");
                return leader.equals(name) ? "" : name;
            }
        }
        return "";
    }

    public static JsonObject with(String key, String value) {
        JsonObject options = new JsonObject();
        options.addProperty(key, value);
        return options;
    }
}

