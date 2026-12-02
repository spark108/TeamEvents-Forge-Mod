package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.List;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.number;

final class Page {
    final int index;
    final int size;
    final int offset;

    Page(JsonObject input) {
        index = (int) number(input, "page", 0, 0, 10000);
        size = (int) number(input, "size", 10, 1, 50);
        offset = index * size;
    }

    JsonObject response(List<JsonObject> rows) {
        JsonArray listed = new JsonArray();
        for (int i = 0; i < Math.min(size, rows.size()); i++) listed.add(rows.get(i));
        return response(listed, rows.size() > size);
    }

    JsonObject response(JsonArray rows, boolean more) {
        JsonObject out = result(true, "ok");
        out.add("items", rows);
        out.addProperty("page", index);
        out.addProperty("more", more);
        return out;
    }
}
