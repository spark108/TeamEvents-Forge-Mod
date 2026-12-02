package ru.spark108.teamevents.game;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTSizeTracker;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.zip.GZIPInputStream;

/** Validates container lengths before passing NBT to the legacy decoder. */
final class BinaryNbt {
    private static final int MAX_BYTES = 128 * 1024;
    private static final int MAX_DEPTH = 32;

    private BinaryNbt() {}

    static NBTTagCompound decode(byte[] compressed) throws IOException {
        byte[] raw = expand(compressed);
        try (DataInputStream bytes = new DataInputStream(new ByteArrayInputStream(raw))) {
            if (bytes.readUnsignedByte() != 10) { throw new IOException("NBT root must be a compound"); }
            skip(bytes, bytes.readUnsignedShort());
            payload(bytes, 10, 0);
            if (bytes.read() != -1) { throw new IOException("Unexpected bytes after NBT"); }
        }
        try (DataInputStream bytes = new DataInputStream(new ByteArrayInputStream(raw))) {
            return CompressedStreamTools.func_152456_a(bytes, new NBTSizeTracker(MAX_BYTES * 4L));
        }
    }

    private static byte[] expand(byte[] compressed) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > MAX_BYTES - output.size()) { throw new IOException("NBT is too large"); }
                output.write(buffer, 0, count);
            }
        }
        return output.toByteArray();
    }

    private static void payload(DataInputStream bytes, int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) { throw new IOException("NBT is too deeply nested"); }
        switch (type) {
            case 1:
                skip(bytes, 1);
                break;
            case 2:
                skip(bytes, 2);
                break;
            case 3: case 5:
                skip(bytes, 4);
                break;
            case 4: case 6:
                skip(bytes, 8);
                break;
            case 7:
                skip(bytes, bytes.readInt());
                break;
            case 8:
                skip(bytes, bytes.readUnsignedShort());
                break;
            case 9:
                int element = bytes.readUnsignedByte();
                int count = bytes.readInt();
                if (count < 0 || count > bytes.available() || element > 11 || (element == 0 && count != 0)) {
                    throw new IOException("Invalid NBT list");
                }
                for (int i = 0; i < count; i++) { payload(bytes, element, depth + 1); }
                break;
            case 10:
                int tag;
                while ((tag = bytes.readUnsignedByte()) != 0) {
                    skip(bytes, bytes.readUnsignedShort());
                    payload(bytes, tag, depth + 1);
                }
                break;
            case 11:
                skip(bytes, bytes.readInt() * 4L);
                break;
            default:
                throw new IOException("Unknown NBT tag");
        }
    }

    private static void skip(DataInputStream bytes, long length) throws IOException {
        if (length < 0 || length > bytes.available() || bytes.skipBytes((int) length) != length) {
            throw new IOException("Invalid NBT payload length");
        }
    }
}
