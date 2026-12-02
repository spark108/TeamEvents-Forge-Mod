package ru.spark108.teamevents.network;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import cpw.mods.fml.common.network.simpleimpl.IMessage;
import io.netty.buffer.ByteBuf;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Shared codec for requests and notifications on the TeamEvents channel. */
public abstract class Wire implements IMessage {
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 30000;
    public static final int HEADER_BYTES = 1 + 1 + 16 + 4;

    int kind;
    UUID requestId;
    byte[] payload;

    Wire() {}

    Wire(int kind, UUID requestId, JsonObject body) {
        this.kind = kind;
        this.requestId = requestId;
        this.payload = body.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public final void fromBytes(ByteBuf buffer) {
        payload = null;
        requestId = null;
        kind = 0;
        if (buffer.readableBytes() < HEADER_BYTES || buffer.readUnsignedByte() != VERSION) return;
        kind = buffer.readUnsignedByte();
        requestId = new UUID(buffer.readLong(), buffer.readLong());
        int length = buffer.readInt();
        if (length < 2 || length > MAX_BYTES - HEADER_BYTES || length != buffer.readableBytes()) return;
        payload = new byte[length];
        buffer.readBytes(payload);
    }

    @Override
    public final void toBytes(ByteBuf buffer) {
        if (!validSize(MAX_BYTES) || requestId == null) {
            throw new IllegalStateException("Invalid TeamEvents wire payload");
        }
        buffer.writeByte(VERSION);
        buffer.writeByte(kind);
        buffer.writeLong(requestId.getMostSignificantBits());
        buffer.writeLong(requestId.getLeastSignificantBits());
        buffer.writeInt(payload.length);
        buffer.writeBytes(payload);
    }

    final boolean validSize(int limit) {
        return payload != null && payload.length + HEADER_BYTES <= limit;
    }

    final JsonObject body() {
        if (payload == null) return null;
        try {
            String json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(payload)).toString();
            JsonReader reader = new JsonReader(new StringReader(json));
            reader.setLenient(false);
            JsonElement element = read(reader, 0, new int[]{4096});
            return element.isJsonObject() && reader.peek() == JsonToken.END_DOCUMENT ? element.getAsJsonObject() : null;
        } catch (IOException | RuntimeException exception) {
            return null;
        }
    }

    private static JsonElement read(JsonReader reader, int depth, int[] budget) throws IOException {
        if (depth > 16 || --budget[0] < 0) throw new IOException("JSON protocol limits exceeded");
        switch (reader.peek()) {
            case BEGIN_OBJECT: {
                JsonObject result = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (result.has(name)) throw new IOException("Duplicate JSON field");
                    result.add(name, read(reader, depth + 1, budget));
                }
                reader.endObject();
                return result;
            }
            case BEGIN_ARRAY: {
                JsonArray result = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) result.add(read(reader, depth + 1, budget));
                reader.endArray();
                return result;
            }
            case STRING: return new JsonPrimitive(reader.nextString());
            case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
            case NUMBER: return new JsonPrimitive(Long.parseLong(reader.nextString()));
            case NULL:
                reader.nextNull();
                return JsonNull.INSTANCE;
            default: throw new IOException("Invalid JSON value");
        }
    }
    public static final class Request extends Wire {
        public Request() {}
        Request(Route route, UUID requestId, JsonObject body) {
            super(route.wireId, requestId, body);
        }
    }

    public static final class Reply extends Wire {
        public Reply() {}
        Reply(int kind, UUID requestId, JsonObject body) {
            super(kind, requestId, body);
        }
    }
}


