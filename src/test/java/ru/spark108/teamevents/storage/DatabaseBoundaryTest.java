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
import java.time.Instant;
import java.time.ZoneId;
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
                member.addProperty("id", i == 0 ? operator.id.toString() : i == 1 ? player.id.toString() : UUID.randomUUID().toString());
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
            assertCode("forbidden", store.execute(player, "history", new JsonObject(), null));
            assertCode("forbidden", store.execute(player, "history.details", detailRequest, null));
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

    @Test public void reservationsOnlyBlockChangesToThePreparedRoster() throws Exception {
        Path directory = folder.newFolder().toPath();
        Actor joining = actor(false);
        Actor otherTeamLeader = actor(false);
        AdjustableClock clock = new AdjustableClock();
        String url = "jdbc:sqlite:" + directory.resolve("events.sqlite");
        try (EventStore initial = store(url, "", "", directory)) {
            ok(initial.execute(operator, "player.remember", new JsonObject(), null));
        }
        try (Connection connection = DriverManager.getConnection(url);
             Statement migrationFixture = connection.createStatement()) {
            migrationFixture.executeUpdate("DROP TABLE submission_roster_guards");
            migrationFixture.executeUpdate("DROP TABLE team_invite_cooldowns");
            migrationFixture.executeUpdate("DELETE FROM schema_version WHERE version >= 2");
        }
        try (EventStore store = new EventStore(url, "", "", clock, ZoneOffset.UTC, directory)) {
            prepareTeam(store, "Active roster", player);
            clock.advance(5);
            ok(store.execute(joining, "player.remember", new JsonObject(), null));
            JsonObject target = new JsonObject();
            target.addProperty("player", joining.id.toString());
            ok(store.execute(operator, "team.invite", target, null));
            JsonObject create = json("{revision:-1,challenge:{id:'roster-fixture',status:'ACTIVE',type:'TEAM',"
                    + "conditions:[{item:'minecraft:paper'}]}}");
            ok(store.execute(operator, "admin.save", create, null));
            JsonObject prepared = ok(store.reserve(operator, UUID.randomUUID(), json("{id:'roster-fixture'}"), null));
            String operation = prepared.get("operation").getAsString();

            assertCode("submission_busy", store.execute(player, "team.leave", new JsonObject(), null));
            assertCode("submission_busy", store.execute(joining, "team.accept", json("{teamId:'Active roster'}"), null));
            ok(store.execute(otherTeamLeader, "team.create", json("{name:'Other roster'}"), null));
            ok(store.execute(otherTeamLeader, "team.rename", json("{name:'Renamed roster'}"), null));

            ok(store.abort(operator, operation, false));
            ok(store.execute(joining, "team.accept", json("{teamId:'Active roster'}"), null));
        }
    }

    @Test public void invitationCooldownSurvivesDeclineAndDatabaseRestart() throws Exception {
        Path directory = folder.newFolder().toPath();
        String url = "jdbc:sqlite:" + directory.resolve("events.sqlite");
        AdjustableClock clock = new AdjustableClock();
        Actor other = actor(false);
        JsonObject firstTarget = new JsonObject();
        firstTarget.addProperty("player", player.id.toString());
        JsonObject secondTarget = new JsonObject();
        secondTarget.addProperty("player", other.id.toString());
        try (EventStore store = new EventStore(url, "", "", clock, ZoneOffset.UTC, directory)) {
            ok(store.execute(operator, "team.create", json("{name:'Invitations'}"), null));
            ok(store.execute(player, "player.remember", new JsonObject(), null));
            ok(store.execute(other, "player.remember", new JsonObject(), null));
            ok(store.execute(operator, "team.invite", firstTarget, null));
            ok(store.execute(player, "team.decline", json("{teamId:'Invitations'}"), null));
            JsonObject blocked = store.execute(operator, "team.invite", secondTarget, null);
            assertCode("invite_cooldown", blocked);
            assertEquals(5, blocked.get("seconds").getAsInt());
        }
        try (EventStore store = new EventStore(url, "", "", clock, ZoneOffset.UTC, directory)) {
            clock.advance(5);
            ok(store.execute(operator, "team.invite", secondTarget, null));
            JsonObject blocked = store.execute(operator, "team.invite", firstTarget, null);
            assertCode("invite_cooldown", blocked);
            assertEquals(55, blocked.get("seconds").getAsInt());
            clock.advance(55);
            ok(store.execute(operator, "team.invite", firstTarget, null));
        }
    }

    @Test public void stableRosterDetectsRemovalEvenWhenOnlyTheLeaderRemains() throws Exception {
        Path directory = folder.newFolder().toPath();
        AdjustableClock clock = new AdjustableClock();
        try (EventStore store = new EventStore("jdbc:sqlite:" + directory.resolve("events.sqlite"), "", "",
                clock, ZoneOffset.UTC, directory)) {
            prepareTeam(store, "Stable roster", player);
            clock.advance();
            JsonObject create = json("{revision:-1,challenge:{id:'stable-roster',status:'ACTIVE',type:'TEAM',stableRoster:true,"
                    + "conditions:[{item:'minecraft:paper'}]}}");
            ok(store.execute(operator, "admin.save", create, null));
            JsonObject input = json("{id:'stable-roster'}");
            JsonObject prepared = ok(store.reserve(operator, UUID.randomUUID(), input, null));
            ok(store.abort(operator, prepared.get("operation").getAsString(), false));
            clock.advance();
            ok(store.execute(player, "team.leave", new JsonObject(), null));
            assertCode("roster_changed", store.reserve(operator, UUID.randomUUID(), input, null));
        }
    }

    private void prepareTeam(EventStore store, String name, Actor member) throws Exception {
        JsonObject teamName = new JsonObject();
        teamName.addProperty("name", name);
        ok(store.execute(operator, "team.create", teamName, null));
        ok(store.execute(member, "player.remember", new JsonObject(), null));
        JsonObject invited = new JsonObject();
        invited.addProperty("player", member.id.toString());
        ok(store.execute(operator, "team.invite", invited, null));
        JsonObject accept = new JsonObject();
        accept.addProperty("teamId", name);
        ok(store.execute(member, "team.accept", accept, null));
    }

    private static final class AdjustableClock extends Clock {
        private Instant current = Instant.parse("2026-03-29T12:00:00Z");
        void advance() { advance(1); }
        void advance(long seconds) { current = current.plusSeconds(seconds); }
        @Override public Instant instant() { return current; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(current, zone); }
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
                JsonObject results = ok(store.execute(operator, "admin.results", input, null));
                assertEquals(0, results.getAsJsonArray("items").size());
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

