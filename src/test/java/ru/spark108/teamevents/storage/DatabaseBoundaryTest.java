package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.spark108.teamevents.api.Ports.Actor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public final class DatabaseBoundaryTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private final Actor operator = actor(true);
    private final Actor player = actor(false);

    @Test public void stableSnapshotsUseSeparateBoundedDetails() throws Exception {
        Path directory = folder.newFolder().toPath();
        try (EventStore store = store("jdbc:sqlite:" + directory.resolve("events.sqlite"), "", "", directory)) {
            JsonObject create = json("{revision:-1,challenge:{id:'full-team',status:'ACTIVE',type:'TEAM',visible:false,"
                    + "conditions:[{item:'minecraft:paper'}]}}");
            ok(store.execute(operator, "admin.save", create, null));
            JsonObject source = json("{source:'SKYBLOCK',name:'Остров',revision:7}");
            source.addProperty("id", UUID.randomUUID().toString());
            source.addProperty("leader", operator.id.toString());
            JsonArray roster = new JsonArray();
            for (int i = 0; i < 128; i++) {
                JsonObject member = new JsonObject();
                member.addProperty("id", i == 0 ? operator.id.toString() : UUID.randomUUID().toString());
                member.addProperty("name", "Имя исторического игрока острова " + i);
                member.addProperty("role", i == 0 ? "LEADER" : i % 2 == 0 ? "TRUST" : "MEMBER");
                member.addProperty("joinedAt", 1);
                roster.add(member);
            }
            source.add("members", roster);

            JsonObject reservation = ok(store.reserve(operator, UUID.randomUUID(), json("{id:'full-team'}"), source));
            JsonObject result = ok(store.complete(operator, reservation.get("operation").getAsString(), source));
            JsonObject list = ok(store.execute(operator, "history", json("{size:20}"), null));
            JsonObject preview = list.getAsJsonArray("items").get(0).getAsJsonObject().getAsJsonObject("team");
            assertEquals(128, preview.get("memberCount").getAsInt());
            assertEquals(3, preview.getAsJsonArray("members").size());

            JsonObject detailRequest = new JsonObject();
            detailRequest.add("submissionId", result.get("submissionId"));
            assertCode("submission_not_found", store.execute(player, "history.details", detailRequest, null));
            JsonObject historic = ok(store.execute(operator, "history.details", detailRequest, null));
            assertEquals(128, historic.getAsJsonObject("result").getAsJsonObject("team").getAsJsonArray("members").size());
            assertTrue(historic.toString().getBytes(StandardCharsets.UTF_8).length < 30000);
        }
    }

    @Test public void onlyRewardAdminCanConfigureOrCloneCommands() throws Exception {
        Path directory = folder.newFolder().toPath();
        Actor editor = new Actor(UUID.randomUUID(), "Editor", true, false, false, true, true);
        try (EventStore store = store("jdbc:sqlite:" + directory.resolve("events.sqlite"), "", "", directory)) {
            JsonObject create = json("{revision:-1,challenge:{id:'command-reward',status:'DRAFT',"
                    + "conditions:[{item:'minecraft:paper'}],rewards:[{type:'COMMAND',command:'say example'}]}}");
            assertCode("forbidden", store.execute(editor, "admin.save", create, null));
            ok(store.execute(operator, "admin.save", create, null));
            assertCode("forbidden", store.execute(editor, "admin.clone", json("{id:'command-reward',newId:'clone'}"), null));
            assertCode("forbidden", store.execute(editor, "admin.state",
                    json("{id:'command-reward',revision:0,state:'ACTIVE'}"), null));
        }
    }

    @Test public void mariadbRestoresConnectionWithoutRepeatingPreparedOperations() throws Exception {
        String endpoint = System.getenv("TEAMEVENTS_TEST_MARIADB_URL");
        assumeTrue(endpoint != null && endpoint.startsWith("jdbc:mariadb://") && endpoint.endsWith("/"));
        String login = System.getenv("TEAMEVENTS_TEST_MARIADB_USER");
        String secret = System.getenv("TEAMEVENTS_TEST_MARIADB_PASSWORD");
        String schema = "te_fixture_" + UUID.randomUUID().toString().replace("-", "");
        Path directory = folder.newFolder().toPath();
        Class.forName("org.mariadb.jdbc.Driver");
        try (Connection controller = DriverManager.getConnection(endpoint, login, secret);
             Statement control = controller.createStatement()) {
            control.executeUpdate("CREATE DATABASE " + schema);
            try (EventStore store = store(endpoint + schema, login, secret, directory)) {
                JsonObject create = json("{revision:-1,challenge:{id:'mariadb-fixture',status:'ACTIVE',"
                        + "conditions:[{item:'minecraft:paper'}]}}");
                ok(store.execute(operator, "admin.save", create, null));
                UUID request = UUID.randomUUID();
                JsonObject input = json("{id:'mariadb-fixture'}");
                JsonObject prepared = ok(store.reserve(player, request, input, null));
                String token = prepared.get("operation").getAsString();
                long connectionId = owningConnection(controller, schema);
                control.executeUpdate("KILL CONNECTION " + connectionId);
                try {
                    assertCode("submission_review_required", store.complete(player, token, null));
                } catch (SQLException disconnected) {
                    assertTrue(disconnected.getSQLState().startsWith("08"));
                }

                assertCode("submission_review_required", store.reserve(player, request, input, null));
                assertTrue(ok(store.execute(player, "history", new JsonObject(), null)).getAsJsonArray("items").size() == 0);
                String backup = ok(store.execute(operator, "admin.backup", new JsonObject(), null)).get("file").getAsString();
                assertTrue(Files.size(directory.resolve(backup)) > 0);
            } finally {
                control.executeUpdate("DROP DATABASE " + schema);
            }
        }
    }

    private static long owningConnection(Connection connection, String schema) throws SQLException {
        String lock = "teamevents:" + UUID.nameUUIDFromBytes(schema.getBytes(StandardCharsets.UTF_8));
        try (PreparedStatement query = connection.prepareStatement("SELECT IS_USED_LOCK(?)")) {
            query.setString(1, lock);
            try (ResultSet result = query.executeQuery()) {
                assertTrue(result.next());
                long id = result.getLong(1);
                assertTrue(id > 0);
                return id;
            }
        }
    }

    private static EventStore store(String url, String user, String password, Path directory) throws Exception {
        return new EventStore(url, user, password, Clock.systemUTC(), ZoneOffset.UTC, directory);
    }

    private static Actor actor(boolean admin) {
        return new Actor(UUID.randomUUID(), admin ? "Admin" : "Player", admin, admin, admin, true, true);
    }

    private static JsonObject json(String value) {
        return new JsonParser().parse(value).getAsJsonObject();
    }

    private static JsonObject ok(JsonObject value) {
        assertTrue(value.toString(), value.get("ok").getAsBoolean());
        return value;
    }

    private static void assertCode(String expected, JsonObject result) {
        assertEquals(result.toString(), expected, result.get("code").getAsString());
    }
}
