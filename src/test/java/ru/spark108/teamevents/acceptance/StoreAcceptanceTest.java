package ru.spark108.teamevents.acceptance;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.storage.EventStore;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.Assert.*;

public final class StoreAcceptanceTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private final MutableClock clock = new MutableClock("2024-02-29T22:59:59Z");
    private final Actor admin = actor("Admin", true);
    private final Actor alice = actor("Alice", false);
    private final Actor bob = actor("Bob", false);
    private final Actor cara = actor("Cara", false);
    private Path root;
    private EventStore store;

    @Before
    public void start() throws Exception {
        Class.forName("org.sqlite.JDBC");
        root = temporary.getRoot().toPath();
        store = open();
    }

    @After
    public void stop() throws Exception {
        if (store != null) store.close();
    }

    @Test
    public void morzhImportsWithTenPlacesAndAwardsTheSpecifiedFund() throws Exception {
        JsonObject morzh;
        try (Reader reader = Files.newBufferedReader(Paths.get("examples/morzh.json"), StandardCharsets.UTF_8)) {
            morzh = new JsonParser().parse(reader).getAsJsonObject();
        }
        success(save(admin, morzh, -1));
        JsonObject firstPage = id("morzh");
        firstPage.addProperty("size", 3);
        JsonObject empty = success(call(alice, "challenge.standings", firstPage));
        assertTrue(empty.get("ranked").getAsBoolean());
        assertTrue(empty.get("more").getAsBoolean());
        JsonArray emptySlots = empty.getAsJsonArray("items");
        assertEquals(3, emptySlots.size());
        assertEquals(1, emptySlots.get(0).getAsJsonObject().get("place").getAsInt());
        assertTrue(emptySlots.get(0).getAsJsonObject().get("vacant").getAsBoolean());
        long fund = 0;
        for (int place = 1; place <= 10; place++) {
            Actor player = actor("Walrus" + place, false);
            JsonObject input = id("morzh");
            String serial = UUID.randomUUID().toString();
            success(call(admin, "certificate.issue", objects(id("morzh"), "serial", serial)));
            JsonObject reserved = success(store.reserve(player, UUID.randomUUID(), input, null));
            String operation = string(reserved, "operation");
            success(call(player, "certificate.arm", certificate(operation, serial)));
            JsonObject result = success(store.complete(player, operation, null));
            assertEquals(place, result.get("place").getAsInt());
            JsonObject payout = success(store.takeReward(player, new JsonObject()));
            int amount = place <= 2 ? 500 : place <= 6 ? 400 : 300;
            assertEquals(amount, payout.get("amount").getAsInt());
            assertEquals(player.id.toString(), string(payout, "playerId"));
            assertEquals("CURRENCY", string(payout, "type"));
            fund += amount;
            success(store.finishReward(payout.get("id").getAsLong(), "DELIVERED", ""));
        }
        assertEquals(3800L, fund);
        firstPage.addProperty("offset", 9);
        JsonObject last = success(call(alice, "challenge.standings", firstPage));
        assertFalse(last.get("more").getAsBoolean());
        JsonObject tenth = last.getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals(10, tenth.get("place").getAsInt());
        assertEquals("Walrus10", string(tenth, "leaderName"));
        assertEquals("FULL", string(success(call(alice, "info", id("morzh"))), "status"));
        fail(store.reserve(alice, UUID.randomUUID(), id("morzh"), null));
    }

    @Test
    public void unlimitedStandingsListPlayersInSubmissionOrder() throws Exception {
        success(save(admin, challenge("plain", "INDIVIDUAL", "SINGLE", 0), -1));
        submit(bob, "plain", UUID.randomUUID(), null);
        submit(alice, "plain", UUID.randomUUID(), null);
        JsonObject response = success(call(cara, "challenge.standings", id("plain")));
        assertFalse(response.get("ranked").getAsBoolean());
        JsonArray rows = response.getAsJsonArray("items");
        assertEquals(2, rows.size());
        assertEquals("Bob", string(rows.get(0).getAsJsonObject(), "name"));
        assertEquals("Alice", string(rows.get(1).getAsJsonObject(), "name"));
        assertFalse(rows.get(0).getAsJsonObject().get("own").getAsBoolean());
        assertFalse(rows.get(1).getAsJsonObject().get("own").getAsBoolean());
        JsonArray aliceRows = success(call(alice, "challenge.standings", id("plain"))).getAsJsonArray("items");
        assertFalse(aliceRows.get(0).getAsJsonObject().get("own").getAsBoolean());
        assertTrue(aliceRows.get(1).getAsJsonObject().get("own").getAsBoolean());
    }

    @Test
    public void onlyPublishedOpenChallengesAppearToPlayers() throws Exception {
        JsonObject open = challenge("open", "INDIVIDUAL", "SINGLE", 1);
        success(save(admin, open, -1));
        submit(bob, "open", UUID.randomUUID(), null);
        for (String status : new String[]{"DRAFT", "PAUSED", "DISABLED"}) {
            JsonObject inactive = challenge(status.toLowerCase(java.util.Locale.ROOT), "INDIVIDUAL", "SINGLE", 0);
            inactive.addProperty("status", status);
            success(save(admin, inactive, -1));
        }
        JsonObject upcoming = challenge("upcoming", "INDIVIDUAL", "SINGLE", 0);
        upcoming.addProperty("openAt", clock.millis() + 60_000);
        success(save(admin, upcoming, -1));
        JsonObject finished = challenge("closed", "INDIVIDUAL", "SINGLE", 0);
        finished.addProperty("closeAt", clock.millis() - 1);
        success(save(admin, finished, -1));
        JsonObject hidden = challenge("hidden", "INDIVIDUAL", "SINGLE", 0);
        hidden.addProperty("visible", false);
        success(save(admin, hidden, -1));

        JsonArray rows = success(call(alice, "list", new JsonObject())).getAsJsonArray("items");
        assertEquals(1, rows.size());
        assertEquals("open", string(rows.get(0).getAsJsonObject(), "id"));
        assertEquals("FULL", string(success(call(alice, "info", id("open"))), "status"));
        for (String id : new String[]{"draft", "paused", "disabled", "upcoming", "closed", "hidden"}) {
            assertEquals("challenge_not_found", string(fail(call(alice, "info", id(id))), "code"));
            assertEquals("challenge_not_found", string(fail(call(alice, "challenge.standings", id(id))), "code"));
        }
        assertEquals(7, success(call(admin, "admin.list", new JsonObject())).getAsJsonArray("items").size());
        clock.time = clock.time.plusSeconds(60);
        assertEquals("ACTIVE", string(success(call(alice, "info", id("upcoming"))), "status"));
    }

    @Test
    public void certificateCannotBeRedeemedByAnotherPlayer() throws Exception {
        JsonObject challenge = challenge("certificate", "INDIVIDUAL", "SINGLE", 0);
        JsonObject condition = challenge.getAsJsonArray("conditions").get(0).getAsJsonObject();
        condition.addProperty("item", "teamevents:certificate");
        condition.addProperty("consume", true);
        condition.addProperty("uniqueCertificate", true);
        success(save(admin, challenge, -1));
        String serial = UUID.randomUUID().toString();
        success(call(admin, "certificate.issue", objects(id("certificate"), "serial", serial)));
        JsonObject first = success(store.reserve(alice, UUID.randomUUID(), id("certificate"), null));
        String firstOperation = string(first, "operation");
        success(call(alice, "certificate.arm", certificate(firstOperation, serial)));
        success(store.complete(alice, firstOperation, null));
        JsonObject second = success(store.reserve(bob, UUID.randomUUID(), id("certificate"), null));
        String secondOperation = string(second, "operation");
        fail(call(bob, "certificate.arm", certificate(secondOperation, serial)));
        success(store.abort(bob, secondOperation, false));
    }

    @Test
    public void adminsCanSettleAndIssueConflictedRewards() throws Exception {
        JsonObject challenge = challenge("manual-rewards", "INDIVIDUAL", "SINGLE", 0);
        challenge.add("rewards", currencies(40));
        success(save(admin, challenge, -1));
        submit(alice, "manual-rewards", UUID.randomUUID(), null);
        submit(bob, "manual-rewards", UUID.randomUUID(), null);
        long aliceReward = success(store.takeReward(alice, new JsonObject())).get("id").getAsLong();
        success(store.finishReward(aliceReward, "REVIEW_REQUIRED", "economy_unknown"));
        JsonObject conflicts = new JsonObject();
        conflicts.addProperty("conflictsOnly", true);
        assertEquals(1, success(call(admin, "admin.reward.list", conflicts)).getAsJsonArray("items").size());

        JsonObject resolve = longField("id", aliceReward);
        assertEquals("forbidden", string(fail(call(alice, "admin.reward.resolve", resolve)), "code"));
        JsonObject confirmation = fail(call(admin, "admin.reward.resolve", resolve));
        assertEquals("confirmation_required", string(confirmation, "code"));
        resolve.addProperty("confirm", string(confirmation, "token"));
        assertEquals("DELIVERED", string(success(call(admin, "admin.reward.resolve", resolve)), "state"));
        assertEquals("reward_not_in_conflict", string(fail(call(admin, "admin.reward.resolve", resolve)), "code"));
        assertEquals("no_rewards", string(fail(store.takeReward(alice, new JsonObject())), "code"));

        long bobReward = success(store.takeReward(bob, new JsonObject())).get("id").getAsLong();
        success(store.finishReward(bobReward, "FAILED", "economy_rejected"));
        JsonObject issue = longField("id", bobReward);
        assertEquals("forbidden", string(fail(call(bob, "admin.reward.issue", issue)), "code"));
        JsonObject issueConfirmation = fail(call(admin, "admin.reward.issue", issue));
        assertEquals("confirmation_required", string(issueConfirmation, "code"));
        issue.addProperty("confirm", string(issueConfirmation, "token"));
        JsonObject payment = success(call(admin, "admin.reward.issue", issue));
        assertEquals("PROCESSING", string(payment, "state"));
        assertEquals(bob.id.toString(), string(payment, "playerId"));
        assertEquals(40, payment.get("amount").getAsInt());
        assertEquals("reward_not_in_conflict", string(fail(call(admin, "admin.reward.issue", issue)), "code"));
        success(store.finishReward(bobReward, "DELIVERED", "reward_delivered"));
        assertEquals(0, success(call(admin, "admin.reward.list", conflicts)).getAsJsonArray("items").size());
    }

    @Test
    public void locksOutFormerAndOfflineTeamMembersUntilTheyLeaveTheNewTeam() throws Exception {
        JsonObject challenge = challenge("team_event", "TEAM", "SINGLE", 10);
        challenge.addProperty("submitter", "LEADER_SELECTED");
        success(save(admin, challenge, -1));

        createTeam(alice, "Permafrost");
        invite(alice, bob, "Permafrost");
        fail(store.reserve(alice, UUID.randomUUID(), id("team_event"), null));
        success(call(alice, "team.select", objects(id("team_event"), "player", bob.name)));
        fail(store.reserve(alice, UUID.randomUUID(), id("team_event"), null));
        submit(bob, "team_event", UUID.randomUUID(), null);
        success(call(alice, "team.rename", fields("name", "Winter")));
        success(call(alice, "team.transfer", fields("player", bob.name)));
        JsonObject standings = id("team_event");
        standings.addProperty("size", 2);
        for (Actor viewer : new Actor[] {alice, bob, cara}) {
            JsonArray rows = success(call(viewer, "challenge.standings", standings)).getAsJsonArray("items");
            assertEquals(viewer != cara, rows.get(0).getAsJsonObject().get("own").getAsBoolean());
            assertTrue(rows.get(1).getAsJsonObject().get("vacant").getAsBoolean());
            assertFalse(rows.get(1).getAsJsonObject().has("own"));
        }
        fail(store.reserve(bob, UUID.randomUUID(), id("team_event"), null));

        success(call(alice, "team.leave", new JsonObject()));
        fail(store.reserve(alice, UUID.randomUUID(), id("team_event"), null));
        createTeam(cara, "New Team");
        invite(cara, alice, "New Team");
        success(call(cara, "team.select", objects(id("team_event"), "player", cara.name)));
        fail(store.reserve(cara, UUID.randomUUID(), id("team_event"), null));
        success(call(alice, "team.leave", new JsonObject()));
        assertEquals(2, submit(cara, "team_event", UUID.randomUUID(), null).get("place").getAsInt());
        JsonObject disband = fail(call(bob, "team.disband", new JsonObject()));
        success(call(bob, "team.disband", fields("confirm", string(disband, "token"))));
        createTeam(bob, "Recreated");
        fail(store.reserve(bob, UUID.randomUUID(), id("team_event"), null));
    }

    @Test
    public void externalTrustAndOfflineMembersSharePersonalLocks() throws Exception {
        success(save(admin, challenge("island", "TEAM", "SINGLE", 10), -1));
        JsonObject island = fields("id", UUID.randomUUID().toString());
        island.addProperty("source", "SKYBLOCK");
        island.addProperty("name", "Остров");
        island.addProperty("leader", alice.id.toString());
        island.addProperty("revision", 1);
        JsonArray members = new JsonArray();
        members.add(member(alice, "LEADER"));
        members.add(member(bob, "TRUST"));
        members.add(member(cara, "MEMBER"));
        island.add("members", members);
        submit(alice, "island", UUID.randomUUID(), island);
        fail(store.reserve(bob, UUID.randomUUID(), id("island"), fields("source", "SOLO")));
        fail(store.reserve(cara, UUID.randomUUID(), id("island"), fields("source", "SOLO")));
        fail(store.execute(bob, "team.create", fields("name", "Override"), fields("source", "SOLO")));
    }

    @Test
    public void requestReplayAndRestartKeepOneResultAndOneReward() throws Exception {
        JsonObject challenge = challenge("replay", "INDIVIDUAL", "SINGLE", 0);
        challenge.add("rewards", currencies(10));
        success(save(admin, challenge, -1));
        UUID request = UUID.randomUUID();
        JsonObject applied = submit(alice, "replay", request, null);
        String submission = string(applied, "submissionId");
        restart();
        JsonObject replay = success(store.reserve(alice, request, id("replay"), null));
        assertEquals(submission, string(replay, "submissionId"));
        assertFalse(replay.has("operation"));
        fail(store.reserve(alice, UUID.randomUUID(), id("replay"), null));
        JsonObject reward = success(store.takeReward(alice, new JsonObject()));
        success(store.finishReward(reward.get("id").getAsLong(), "DELIVERED", ""));
        fail(store.takeReward(alice, new JsonObject()));
    }

    @Test
    public void rewardAndSubmissionAmbiguityRequiresReviewAfterRestart() throws Exception {
        JsonObject challenge = challenge("ambiguous", "INDIVIDUAL", "SINGLE", 0);
        challenge.add("rewards", currencies(15));
        success(save(admin, challenge, -1));
        submit(alice, "ambiguous", UUID.randomUUID(), null);
        JsonObject reward = success(store.takeReward(alice, new JsonObject()));
        UUID request = UUID.randomUUID();
        success(store.reserve(bob, request, id("ambiguous"), null));
        restart();
        fail(store.reserve(bob, request, id("ambiguous"), null));
        fail(store.reserve(bob, UUID.randomUUID(), id("ambiguous"), null));
        fail(store.takeReward(alice, new JsonObject()));
        JsonObject inspection = success(call(admin, "admin.reward.inspect",
                longField("id", reward.get("id").getAsLong())));
        assertTrue(inspection.toString(), inspection.toString().contains("REVIEW_REQUIRED"));
    }

    @Test
    public void serialServerRequestsCompeteForTheSameLastPlace() throws Exception {
        success(save(admin, challenge("race", "INDIVIDUAL", "SINGLE", 1), -1));
        ExecutorService database = Executors.newSingleThreadExecutor();
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> first = database.submit(() -> compete(alice, start));
            Future<Boolean> second = database.submit(() -> compete(bob, start));
            start.countDown();
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            database.shutdownNow();
        }
    }

    @Test
    public void eachCalendarAndIntervalBoundaryRestartsEligibility() throws Exception {
        checkBoundary("DAILY", "2024-02-29T23:00:00Z");
        checkBoundary("WEEKLY", "2024-03-03T23:00:00Z");
        checkBoundary("MONTHLY", "2024-02-29T23:00:00Z");
        checkBoundary("INTERVAL", "2024-02-29T23:00:00Z");
        checkBoundary("DAILY", "2024-03-31T22:00:00Z");
    }

    @Test
    public void editingChecksRoleAndRevisionAndPreservesRewardSnapshots() throws Exception {
        JsonObject challenge = challenge("editable", "INDIVIDUAL", "SINGLE", 0);
        challenge.add("rewards", currencies(20));
        fail(save(alice, challenge, -1));
        JsonObject created = success(save(admin, challenge, -1)).getAsJsonObject("challenge");
        long oldRevision = created.get("revision").getAsLong();
        submit(alice, "editable", UUID.randomUUID(), null);
        challenge.add("rewards", currencies(30));
        success(save(admin, challenge, oldRevision));
        fail(save(admin, challenge, oldRevision));
        JsonObject payout = success(store.takeReward(alice, new JsonObject()));
        assertEquals(20, payout.get("amount").getAsInt());
        submit(bob, "editable", UUID.randomUUID(), null);
        assertEquals(30, success(store.takeReward(bob, new JsonObject())).get("amount").getAsInt());
    }

    @Test
    public void editorPreservesMultilineTextItemTagsAndIconVariantAfterRestart() throws Exception {
        JsonObject challenge = challenge("multiline", "INDIVIDUAL", "SINGLE", 0);
        String description = "Первая строка\n\nНовый абзац";
        String rules = "Соберите предметы.\nСдайте их через меню.";
        String tag = "{\n  display:{Name:\"Сертификат\"},\n  quality:2\n}";
        challenge.addProperty("description", description);
        challenge.addProperty("rules", rules);
        challenge.addProperty("icon", "minecraft:wool");
        challenge.addProperty("iconMetadata", 14);
        challenge.getAsJsonArray("conditions").get(0).getAsJsonObject().addProperty("nbt", tag);
        JsonObject reward = fields("type", "ITEM");
        reward.addProperty("item", "minecraft:paper");
        reward.addProperty("nbt", tag);
        JsonArray rewards = new JsonArray();
        rewards.add(reward);
        challenge.add("rewards", rewards);
        success(save(admin, challenge, -1));

        restart();
        JsonObject saved = success(call(admin, "admin.get", id("multiline"))).getAsJsonObject("challenge");
        assertEquals(description, string(saved, "description"));
        assertEquals(rules, string(saved, "rules"));
        assertEquals("minecraft:wool", string(saved, "icon"));
        assertEquals(14, saved.get("iconMetadata").getAsInt());
        assertEquals(tag, string(saved.getAsJsonArray("conditions").get(0).getAsJsonObject(), "nbt"));
        assertEquals(tag, string(saved.getAsJsonArray("rewards").get(0).getAsJsonObject(), "nbt"));
        JsonArray rows = success(call(alice, "list", new JsonObject())).getAsJsonArray("items");
        assertEquals(14, rows.get(0).getAsJsonObject().get("iconMetadata").getAsInt());
        JsonObject detail = success(call(alice, "info", id("multiline"))).getAsJsonObject("challenge");
        assertEquals(14, detail.get("iconMetadata").getAsInt());
    }

    @Test
    public void wipeRequiresConfirmationAndPreservesChallengeAndTeam() throws Exception {
        success(save(admin, challenge("wipeable", "TEAM", "SINGLE", 0), -1));
        String teamId = createTeam(alice, "Persistent");
        submit(alice, "wipeable", UUID.randomUUID(), null);
        fail(call(alice, "admin.wipe", new JsonObject()));
        JsonObject confirmation = fail(call(admin, "admin.wipe", new JsonObject()));
        assertEquals("confirmation_required", string(confirmation, "code"));
        success(call(admin, "admin.wipe", fields("confirm", string(confirmation, "token"))));
        try (Stream<Path> files = Files.list(root.resolve("backups"))) {
            assertTrue(files.anyMatch(path -> !path.getFileName().toString().endsWith(".partial")));
        }
        JsonObject team = success(call(alice, "team.info", new JsonObject())).getAsJsonObject("team");
        assertEquals(teamId, string(team, "id"));
        assertEquals(1, submit(alice, "wipeable", UUID.randomUUID(), null).get("place").getAsInt());
    }

    private boolean compete(Actor actor, CountDownLatch start) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        JsonObject reservation = store.reserve(actor, UUID.randomUUID(), id("race"), null);
        if (!reservation.get("ok").getAsBoolean()) return false;
        success(store.complete(actor, string(reservation, "operation"), null));
        return true;
    }

    private void checkBoundary(String period, String cutoff) throws Exception {
        Instant boundary = Instant.parse(cutoff);
        clock.time = boundary.minusSeconds(1);
        String event = ("a" + period + boundary.toEpochMilli()).toLowerCase(java.util.Locale.ROOT);
        JsonObject challenge = challenge(event, "INDIVIDUAL", period, 0);
        if ("INTERVAL".equals(period)) {
            challenge.addProperty("intervalStart", boundary.minusSeconds(60).toEpochMilli());
            challenge.addProperty("intervalSeconds", 60);
        }
        success(save(admin, challenge, -1));
        submit(alice, event, UUID.randomUUID(), null);
        fail(store.reserve(alice, UUID.randomUUID(), id(event), null));
        clock.time = boundary;
        assertEquals(1, submit(alice, event, UUID.randomUUID(), null).get("place").getAsInt());
    }

    private String createTeam(Actor leader, String name) throws Exception {
        JsonObject team = success(call(leader, "team.create", fields("name", name))).getAsJsonObject("team");
        return string(team, "id");
    }

    private void invite(Actor leader, Actor player, String name) throws Exception {
        success(call(player, "team.info", new JsonObject()));
        success(call(leader, "team.invite", fields("player", player.name)));
        success(call(player, "team.accept", fields("teamId", name)));
    }

    private JsonObject submit(Actor actor, String id, UUID request, JsonObject external) throws Exception {
        JsonObject reserved = success(store.reserve(actor, request, id(id), external));
        return success(store.complete(actor, string(reserved, "operation"), external));
    }

    private static JsonObject challenge(String id, String type, String period, int limit) {
        JsonObject challenge = id(id);
        challenge.addProperty("type", type);
        challenge.addProperty("period", period);
        challenge.addProperty("places", limit);
        challenge.addProperty("status", "ACTIVE");
        JsonObject item = fields("item", "minecraft:paper");
        item.addProperty("consume", false);
        JsonArray items = new JsonArray();
        items.add(item);
        challenge.add("conditions", items);
        return challenge;
    }

    private static JsonArray currencies(int amount) {
        JsonObject reward = fields("type", "CURRENCY");
        reward.addProperty("currency", "lim");
        reward.addProperty("amount", amount);
        JsonArray rewards = new JsonArray();
        rewards.add(reward);
        return rewards;
    }

    private JsonObject save(Actor actor, JsonObject challenge, long revision) throws Exception {
        JsonObject input = longField("revision", revision);
        input.add("challenge", challenge);
        return call(actor, "admin.save", input);
    }

    private JsonObject call(Actor actor, String action, JsonObject parameters) throws Exception {
        return store.execute(actor, action, parameters, null);
    }

    private static JsonObject success(JsonObject result) {
        assertTrue(result.toString(), result.get("ok").getAsBoolean());
        return result;
    }

    private static JsonObject fail(JsonObject result) {
        assertFalse(result.toString(), result.get("ok").getAsBoolean());
        return result;
    }

    private static String string(JsonObject result, String key) {
        assertTrue(result.toString(), result.has(key));
        return result.get(key).getAsString();
    }

    private static JsonObject id(String value) {
        return fields("id", value);
    }

    private static JsonObject fields(String key, String value) {
        return objects(new JsonObject(), key, value);
    }

    private static JsonObject objects(JsonObject input, String key, String value) {
        input.addProperty(key, value);
        return input;
    }

    private static JsonObject longField(String key, long value) {
        JsonObject output = new JsonObject();
        output.addProperty(key, value);
        return output;
    }

    private static JsonObject member(Actor actor, String role) {
        JsonObject member = fields("id", actor.id.toString());
        member.addProperty("name", actor.name);
        member.addProperty("role", role);
        member.addProperty("joinedAt", 1);
        return member;
    }

    private static JsonObject certificate(String operation, String serial) {
        JsonObject result = fields("operation", operation);
        JsonArray serials = new JsonArray();
        serials.add(new JsonPrimitive(serial));
        result.add("serials", serials);
        return result;
    }

    private void restart() throws Exception {
        store.close();
        store = open();
    }

    private EventStore open() throws Exception {
        return new EventStore("jdbc:sqlite:" + root.resolve("acceptance.sqlite"), "", "",
                clock, ZoneId.of("Europe/Berlin"), root.resolve("backups"));
    }

    private static Actor actor(String name, boolean admin) {
        return new Actor(UUID.randomUUID(), name, admin, admin, admin, true, true);
    }

    private static final class MutableClock extends Clock {
        private Instant time;

        private MutableClock(String time) {
            this.time = Instant.parse(time);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
        @Override public Instant instant() { return time; }
    }
}
