package ru.spark108.teamevents.game;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static ru.spark108.teamevents.game.GameValues.*;

final class ChallengeFiles {
    private static final int MAX_FILE_BYTES = 64 * 1024;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final Path directory;

    ChallengeFiles(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    JsonObject read(String id) throws IOException {
        Path file = directory.resolve(id + ".json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { throw new Failure("file_missing"); }
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_FILE_BYTES) { throw new Failure("file_too_large"); }
                bytes.write(buffer, 0, count);
            }
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            try {
                ItemConditions.checkDepth(text, true);
                JsonObject challenge = object(new JsonParser().parse(text));
                if (!id.equals(challengeId(challenge))) { throw new Failure("invalid_id"); }
                return challenge;
            } catch (RuntimeException invalid) {
                throw new Failure("invalid_json");
            }
        }
    }

    void write(String id, JsonObject challenge) throws IOException {
        byte[] bytes = JSON.toJson(challenge).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) { throw new Failure("file_too_large"); }
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, ".teamevents-", ".json");
        Path target = directory.resolve(id + ".json");
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
