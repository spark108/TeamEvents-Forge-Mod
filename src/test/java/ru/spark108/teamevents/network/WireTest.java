package ru.spark108.teamevents.network;

import com.google.gson.JsonObject;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.Assert.*;

public class WireTest {
    private static final UUID REQUEST = UUID.fromString("6cd71fb9-042d-4851-a2a3-03d724aaebbc");

    @Test
    public void preservesRouteRequestIdAndUtf8() {
        JsonObject input = new JsonObject();
        input.addProperty("query", "Морж");
        input.addProperty("page", 3);
        Wire.Request original = new Wire.Request(Route.LIST, REQUEST, input);
        ByteBuf buffer = Unpooled.buffer();
        try {
            original.toBytes(buffer);
            Wire.Request decoded = new Wire.Request();
            decoded.fromBytes(buffer);
            assertEquals(REQUEST, decoded.requestId);
            assertEquals(Route.LIST, Route.byId(decoded.kind));
            assertEquals("Морж", decoded.body().get("query").getAsString());
            assertEquals(3L, decoded.body().get("page").getAsLong());
            assertTrue(Route.LIST.validate(decoded.body(), 10));
        } finally {
            buffer.release();
        }
    }

    @Test
    public void preservesLineBreaksInsideAnEditorSave() {
        String description = "Первая строка\n\nВторой абзац с путём C:\\new";
        JsonObject challenge = new JsonObject();
        challenge.addProperty("id", "morzh");
        challenge.addProperty("description", description);
        JsonObject input = new JsonObject();
        input.add("challenge", challenge);
        input.addProperty("revision", 2);

        ByteBuf buffer = Unpooled.buffer();
        try {
            new Wire.Request(Route.ADMIN_SAVE, REQUEST, input).toBytes(buffer);
            Wire.Request decoded = new Wire.Request();
            decoded.fromBytes(buffer);
            assertEquals(Route.ADMIN_SAVE, Route.byId(decoded.kind));
            assertTrue(Route.ADMIN_SAVE.validate(decoded.body(), 10));
            assertEquals(description, decoded.body().getAsJsonObject("challenge").get("description").getAsString());
        } finally {
            buffer.release();
        }
    }

    @Test
    public void rejectsWrongVersionTruncationAndTrailingBytes() {
        assertNull(decode(Wire.VERSION + 1, bytes("{}"), 2).body());
        assertNull(decode(Wire.VERSION, bytes("{}"), 20).body());
        assertNull(decode(Wire.VERSION, bytes("{}a"), 2).body());
        assertNull(decode(Wire.VERSION, bytes("{}"), -1).body());
        assertNull(decode(Wire.VERSION, bytes("{}"), Integer.MAX_VALUE).body());
    }

    @Test
    public void rejectsInvalidUtf8AndNonStrictJson() {
        byte[] malformed = new byte[]{(byte) 123, (byte) 34, (byte) 0xC0, (byte) 34, (byte) 58,
                (byte) 48, (byte) 125};
        assertNull(decode(Wire.VERSION, malformed, malformed.length).body());
        assertNull(json("{page:1}"));
        assertNull(json("{\"page\":1,\"page\":2}"));
        assertNull(json("{}{}"));
        assertNull(json("[]"));
        assertNull(json("{\"page\":9223372036854775808}"));
        assertNull(json("{\"page\":1.5}"));
    }

    @Test
    public void boundsNestingAndCollectionSize() {
        String tooDeep = "{\"x\":" + repeat("[", 30) + "0" + repeat("]", 30) + "}";
        assertNull(json(tooDeep));
        assertNull(json("{\"x\":[" + repeat("0,", 4100) + "0]}"));
        byte[] oversized = bytes("{\"x\":\"" + repeat("a", Wire.MAX_BYTES) + "\"}");
        assertFalse(decode(Wire.VERSION, oversized, oversized.length).validSize(Wire.MAX_BYTES));
    }

    @Test
    public void acceptsOnlyAllowlistedRoutesAndFields() {
        assertNull(Route.byId(0));
        assertNull(Route.byId(255));
        assertFalse(Route.SUBMIT.validate(json("{\"id\":\"morzh\",\"playerId\":\"" + REQUEST + "\"}"), 20));
        assertFalse(Route.SUBMIT.validate(json("{\"id\":\"morzh\",\"admin\":true}"), 20));
        assertFalse(Route.SUBMIT.validate(json("{\"id\":\"../morzh\"}"), 20));
        assertFalse(Route.TEAM.validate(json("{\"teamId\":\"1-1-1-1-1\"}"), 20));
        assertTrue(Route.SUBMIT.validate(json("{\"id\":\"morzh\",\"teamId\":\"" + REQUEST + "\"}"), 20));
        assertTrue(Route.ADMIN_DISQUALIFY.validate(json("{\"submissionId\":\"" + REQUEST + "\"}"), 20));
        assertTrue(Route.HISTORY_DETAILS.validate(json("{\"submissionId\":\"" + REQUEST + "\"}"), 20));
        assertFalse(Route.ADMIN_DISQUALIFY.validate(json("{\"submissionId\":1}"), 20));
    }

    @Test
    public void constrainsPageAndRejectsWrongPrimitiveTypes() {
        JsonObject page = json("{\"page\":1,\"size\":1000}");
        assertTrue(Route.LIST.validate(page, 8));
        assertEquals(8, page.get("size").getAsInt());
        assertFalse(Route.LIST.validate(json("{\"page\":-1}"), 8));
        assertFalse(Route.LIST.validate(json("{\"page\":\"1\"}"), 8));
        assertFalse(Route.ADMIN_SAVE.validate(json("{\"challenge\":[]}"), 8));
        assertFalse(Route.ADMIN_WIPE.validate(json("{\"confirm\":true}"), 8));
        assertTrue(Route.ADMIN_WIPE.validate(json("{\"confirm\":\"token\"}"), 8));
    }

    private static String repeat(String value, int count) {
        StringBuilder text = new StringBuilder(count * value.length());
        for (int i = 0; i < count; i++) text.append(value);
        return text.toString();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject json(String value) {
        byte[] payload = bytes(value);
        return decode(Wire.VERSION, payload, payload.length).body();
    }

    private static Wire.Request decode(int version, byte[] payload, int statedSize) {
        ByteBuf buffer = Unpooled.buffer();
        try {
            buffer.writeByte(version);
            buffer.writeByte(Route.LIST.wireId);
            buffer.writeLong(REQUEST.getMostSignificantBits());
            buffer.writeLong(REQUEST.getLeastSignificantBits());
            buffer.writeInt(statedSize);
            buffer.writeBytes(payload);
            Wire.Request message = new Wire.Request();
            message.fromBytes(buffer);
            return message;
        } finally {
            buffer.release();
        }
    }
}

