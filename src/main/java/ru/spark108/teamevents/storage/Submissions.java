package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.core.ChallengeRules;
import ru.spark108.teamevents.core.ChallengeRules.Period;

import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.*;

final class Submissions {
    private final Sql sql;
    private final Clock clock;
    private final Teams teams;
    private final Challenges challenges;
    private final Rewards rewards;

    Submissions(Sql sql, Clock clock, Teams teams, Challenges challenges, Rewards rewards) {
        this.sql = sql;
        this.clock = clock;
        this.teams = teams;
        this.challenges = challenges;
        this.rewards = rewards;
    }

    JsonObject info(Actor actor, JsonObject input, JsonObject external) throws SQLException {
        String id = id(input, "id");
        JsonObject challenge = challenges.getPublic(actor, id);
        Period period = challenges.period(challenge);
        long occupied = challenges.occupied(id, period.key);
        long next = occupied + 1;
        String status = ChallengeRules.status(challenge, period, clock.millis(), occupied);
        JsonObject team = Teams.unavailable(external) ? null : teams.resolve(actor, external, false);
        boolean completed = participantLocked(id, period.key, actor.id.toString());
        String reason = reason(actor, challenge, period, team, status);
        JsonObject out = challenges.summary(challenge, period, status, occupied, next, completed);
        out.addProperty("ok", true);
        out.addProperty("code", "ok");
        out.add("challenge", Challenges.publicChallenge(challenge));
        if (team != null) out.add("team", Teams.teamSummary(team, 0));
        out.addProperty("eligible", reason == null);
        out.addProperty("reason", reason == null ? "" : reason);
        return out;
    }

    JsonObject reserve(Actor actor, UUID requestId, JsonObject input, JsonObject external) throws SQLException {
        require(actor.player && actor.participate, "forbidden");
        require(requestId != null, "invalid_request");
        String id = id(input, "id");
        String player = actor.id.toString();
        Operation existing = sql.first("SELECT id,state,payload FROM submission_operations WHERE player_uuid = ? AND request_id = ?",
                row -> new Operation(row.getString(1), row.getString(2), row.getString(3)), player, requestId.toString());
        if (existing != null) {
            if ("RESET".equals(existing.state)) throw new Rejection("request_aborted");
            require(id.equals(existing.payload.get("challengeId").getAsString()), "request_conflict");
            if ("COMPLETED".equals(existing.state)) return replay(existing);
            if ("PREPARED".equals(existing.state)) throw new Rejection("submission_busy");
            if ("REVIEW_REQUIRED".equals(existing.state)) throw new Rejection("submission_review_required");
            throw new Rejection("request_aborted");
        }
        JsonObject challenge = challenges.getPublic(actor, id);
        Period period = challenges.period(challenge);
        JsonObject team = "TEAM".equals(challenge.get("type").getAsString())
                ? teams.resolve(actor, external, true) : Teams.solo(actor);
        long occupied = challenges.occupied(id, period.key);
        String status = ChallengeRules.status(challenge, period, clock.millis(), occupied);
        String rejected = reason(actor, challenge, period, team, status);
        require(rejected == null, rejected);
        require(!exists("SELECT 1 FROM submission_operations WHERE state = 'REVIEW_REQUIRED' "
                + "AND challenge_id = ? AND period_key = ? LIMIT 1", id, period.key), "submission_review_required");
        require(!exists("SELECT 1 FROM submission_operations WHERE challenge_id = ? AND period_key = ? "
                + "AND state = 'PREPARED' LIMIT 1", id, period.key)
                && !exists("SELECT 1 FROM submission_operations WHERE player_uuid = ? AND state = 'PREPARED' LIMIT 1", player),
                "submission_busy");

        teams.remember(actor);
        long place = occupied + 1;
        String token = UUID.randomUUID().toString();
        JsonObject out = result(true, "prepared");
        out.addProperty("operation", token);
        out.addProperty("challengeId", id);
        out.add("conditions", challenge.get("conditions"));
        out.add("type", challenge.get("type"));
        out.add("permission", challenge.get("permission"));
        out.add("revision", challenge.get("revision"));
        out.add("team", team);
        out.addProperty("place", place);
        out.addProperty("period", period.key);
        out.addProperty("endsAt", Challenges.endsAt(challenge, period));
        sql.update("INSERT INTO submission_operations(id,player_uuid,request_id,challenge_id,period_key,state,changed_at,payload) "
                        + "VALUES (?,?,?,?,?,?,?,?)", token, player, requestId.toString(), id,
                period.key, "PREPARED", clock.millis(), out.toString());
        if ("TEAM".equals(challenge.get("type").getAsString())) {
            String teamId = team.get("id").getAsString();
            List<Object[]> guards = new ArrayList<>();
            for (JsonElement element : team.getAsJsonArray("members")) {
                guards.add(new Object[]{token, teamId, element.getAsJsonObject().get("id").getAsString()});
            }
            sql.batch("INSERT INTO submission_roster_guards(operation_id,team_id,player_uuid) VALUES (?,?,?)", guards);
        }
        return out;
    }

    String reason(Actor actor, JsonObject challenge, Period period, JsonObject team, String status) throws SQLException {
        if (!actor.player || !actor.participate) return "forbidden";
        if (!"ACTIVE".equals(status)) return "challenge_" + Teams.lower(status);
        String id = challenge.get("id").getAsString();
        String player = actor.id.toString();
        if (!"TEAM".equals(challenge.get("type").getAsString())) {
            return participantLocked(id, period.key, player) ? "participant_locked" : null;
        }
        if (team == null) return "team_provider_unavailable";
        String teamId = team.get("id").getAsString();
        JsonArray members = team.getAsJsonArray("members");
        if (members.size() < challenge.get("minimumMembers").getAsInt()
                || members.size() > challenge.get("maximumMembers").getAsInt()) return "invalid_team_size";
        if (members.size() == 1 && !challenge.get("allowSolo").getAsBoolean()) return "solo_disallowed";
        if (exists("SELECT 1 FROM team_locks WHERE challenge_id = ? AND period_key = ? AND team_id = ?",
                id, period.key, teamId)) return "team_locked";
        if (anyParticipantLocked(id, period.key, members)) return "participant_locked";
        long membership = challenge.get("minMembershipSeconds").getAsLong() * 1000;
        long rosterCutoff = Math.max(period.starts, number(challenge, "openAt", 0, 0, Long.MAX_VALUE));
        if (rosterCutoff == 0) rosterCutoff = number(challenge, "publishedAt", 0, 0, Long.MAX_VALUE);
        boolean stable = challenge.get("stableRoster").getAsBoolean();
        if (!"SOLO".equals(team.get("source").getAsString()) && (membership > 0 || stable)) {
            if (stable && teams.rosterChangedSince(teamId, rosterCutoff)) return "roster_changed";
            for (JsonElement element : members) {
                long joined = element.getAsJsonObject().get("joinedAt").getAsLong();
                if (joined == 0 || clock.millis() - joined < membership) return "membership_too_recent";
                if (stable && joined > rosterCutoff) return "roster_changed";
            }
        }
        String rule = challenge.get("submitter").getAsString();
        if ("LEADER_ONLY".equals(rule) && !player.equals(team.get("leader").getAsString())) return "leader_required";
        if ("LEADER_SELECTED".equals(rule) && members.size() > 1) {
            String nominated = teams.nominated(teamId, id, "SUBMITTER");
            if (nominated == null || Teams.member(team, nominated) == null) return "submitter_not_selected";
            if (!player.equals(nominated)) return "submitter_not_nominated";
        }
        if ("LEADER_CHOICE".equals(challenge.get("recipient").getAsString()) && members.size() > 1) {
            String nominated = teams.nominated(teamId, id, "RECIPIENT");
            if (nominated == null || Teams.member(team, nominated) == null) return "recipient_not_selected";
        }
        return null;
    }

    boolean participantLocked(String challenge, String period, String player) throws SQLException {
        return exists("SELECT 1 FROM participant_locks WHERE challenge_id = ? AND period_key = ? AND player_uuid = ?",
                challenge, period, player);
    }

    private boolean anyParticipantLocked(String challenge, String period, JsonArray members) throws SQLException {
        List<Object> bindings = new ArrayList<>();
        bindings.add(challenge);
        bindings.add(period);
        StringBuilder query = new StringBuilder("SELECT 1 FROM participant_locks WHERE challenge_id = ? "
                + "AND period_key = ? AND player_uuid IN (");
        for (JsonElement element : members) {
            if (bindings.size() > 2) query.append(',');
            query.append('?');
            bindings.add(element.getAsJsonObject().get("id").getAsString());
        }
        query.append(") LIMIT 1");
        return exists(query.toString(), bindings.toArray());
    }

    void noPending(String challenge) throws SQLException {
        boolean busy = challenge == null
                ? exists("SELECT 1 FROM submission_operations WHERE state = 'PREPARED' LIMIT 1")
                : exists("SELECT 1 FROM submission_operations WHERE state = 'PREPARED' AND challenge_id = ? LIMIT 1", challenge);
        require(!busy, "submission_busy");
    }

    JsonObject complete(Actor actor, String token, JsonObject external) throws SQLException {
        Operation operation = operation(actor, token);
        if ("COMPLETED".equals(operation.state)) return replay(operation);
        require("PREPARED".equals(operation.state), "submission_review_required");
        JsonObject preparation = operation.payload;
        String id = preparation.get("challengeId").getAsString();
        JsonObject challenge = challenges.getPublic(actor, id);
        require(challenge.get("revision").equals(preparation.get("revision")), "revision_conflict");
        Period period = challenges.period(challenge);
        require(period.key.equals(preparation.get("period").getAsString()), "period_changed");
        JsonObject team = "TEAM".equals(challenge.get("type").getAsString())
                ? teams.resolve(actor, external, true) : Teams.solo(actor);
        require(Teams.sameRoster(preparation.getAsJsonObject("team"), team), "roster_changed");
        long occupied = challenges.occupied(id, period.key);
        String status = ChallengeRules.status(challenge, period, clock.millis(), occupied);
        String rejected = reason(actor, challenge, period, team, status);
        require(rejected == null, rejected);
        long place = occupied + 1;
        require(place == preparation.get("place").getAsLong(), "place_changed");
        String player = actor.id.toString();
        JsonArray members = team.getAsJsonArray("members");
        int certificates = certificateCount(preparation);
        require(certificates == sql.scalar("SELECT COUNT(*) FROM certificates WHERE operation_id = ? AND redeemed_at IS NULL", token),
                "certificate_not_armed");

        JsonObject snapshot = historyEntry(actor, token, challenge, team, period, place);
        List<Rewards.Payment> payments = rewards.plan(actor, challenge, team, period, place);
        long points = 0;
        for (Rewards.Payment payment : payments) points += payment.points();
        snapshot.addProperty("points", points);
        sql.update("INSERT INTO submissions(id,challenge_id,period_key,place,player_uuid,team_id,participation,completed_at,points,"
                        + "disqualified,snapshot) VALUES (?,?,?,?,?,?,?,?,?,0,?)", token, id, period.key, place, player,
                team.get("id").getAsString(), challenge.get("type").getAsString(), clock.millis(), points, snapshot.toString());
        List<Object[]> participants = new ArrayList<>();
        List<Object[]> locks = new ArrayList<>();
        for (JsonElement element : members) {
            JsonObject member = element.getAsJsonObject();
            String memberId = member.get("id").getAsString();
            long memberPoints = 0;
            for (Rewards.Payment payment : payments) if (payment.playerId.equals(memberId)) memberPoints += payment.points();
            participants.add(new Object[]{token, memberId, member.get("name").getAsString(), memberPoints});
            locks.add(new Object[]{id, period.key, memberId, token});
        }
        sql.batch("INSERT INTO submission_members(submission_id,player_uuid,player_name,points) VALUES (?,?,?,?)", participants);
        sql.batch("INSERT INTO participant_locks(challenge_id,period_key,player_uuid,submission_id) VALUES (?,?,?,?)", locks);
        if ("TEAM".equals(challenge.get("type").getAsString())) {
            sql.update("INSERT INTO team_locks(challenge_id,period_key,team_id,submission_id) VALUES (?,?,?,?)",
                    id, period.key, team.get("id").getAsString(), token);
        }
        challenges.takePlace(id, period);
        JsonArray recipients = rewards.enqueue(token, id, payments);
        sql.update("UPDATE certificates SET redeemed_at = ? WHERE operation_id = ?", clock.millis(), token);

        JsonObject out = result(true, "submitted");
        out.addProperty("submissionId", token);
        out.addProperty("id", id);
        out.addProperty("challengeId", id);
        out.addProperty("period", period.key);
        out.addProperty("place", place);
        out.add("team", team);
        out.add("rewardRecipients", recipients);
        updateOperation(token, "COMPLETED", out);
        return out;
    }

    private JsonObject historyEntry(Actor actor, String token, JsonObject challenge, JsonObject team, Period period, long place) {
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("submissionId", token);
        snapshot.add("id", challenge.get("id"));
        snapshot.add("title", challenge.get("title"));
        snapshot.add("type", challenge.get("type"));
        snapshot.addProperty("period", period.key);
        snapshot.addProperty("place", place);
        snapshot.addProperty("submitter", actor.name);
        snapshot.addProperty("submitterId", actor.id.toString());
        snapshot.addProperty("at", clock.millis());
        snapshot.add("team", team);
        snapshot.add("rewards", Challenges.publicRewards(Challenges.rewards(challenge, place)));
        return snapshot;
    }

    private JsonObject replay(Operation operation) {
        operation.payload.addProperty("replay", true);
        return operation.payload;
    }

    JsonObject abort(Actor actor, String token, boolean ambiguous) throws SQLException {
        Operation operation = operation(actor, token);
        if ("COMPLETED".equals(operation.state)) return replay(operation);
        if ("PREPARED".equals(operation.state)) {
            if (!ambiguous) sql.update("UPDATE certificates SET operation_id = NULL WHERE operation_id = ? AND redeemed_at IS NULL", token);
            updateOperation(token, ambiguous ? "REVIEW_REQUIRED" : "ABORTED", operation.payload);
        }
        return result(true, ambiguous || "REVIEW_REQUIRED".equals(operation.state) ? "submission_review_required" : "aborted");
    }

    JsonObject issueCertificate(Actor actor, JsonObject input) throws SQLException {
        require(actor.admin && actor.player, "forbidden");
        String id = id(input, "id");
        JsonObject challenge = challenges.get(id);
        String serial = uuid(text(input, "serial", "", 36));
        require(!exists("SELECT 1 FROM certificates WHERE serial = ?", serial), "certificate_unavailable");
        sql.update("INSERT INTO certificates(serial,challenge_id,issued_by,issued_at) VALUES (?,?,?,?)",
                serial, id, actor.id.toString(), clock.millis());
        JsonObject out = result(true, "ok");
        out.addProperty("serial", serial);
        out.add("title", challenge.get("title"));
        return out;
    }

    JsonObject armCertificates(Actor actor, JsonObject input) throws SQLException {
        String token = operationId(input, "operation");
        Operation operation = operation(actor, token);
        require("PREPARED".equals(operation.state), "submission_not_prepared");
        JsonArray received = array(input, "serials");
        require(received.size() == certificateCount(operation.payload), "invalid_certificates");
        Set<String> seen = new HashSet<>();
        List<String> validated = new ArrayList<>();
        String id = operation.payload.get("challengeId").getAsString();
        for (JsonElement element : received) {
            require(element.isJsonPrimitive() && element.getAsJsonPrimitive().isString(), "invalid_certificate_serial");
            String serial = uuid(element.getAsString());
            require(seen.add(serial), "certificate_unavailable");
            require(exists("SELECT 1 FROM certificates WHERE serial = ? AND challenge_id = ? "
                    + "AND (operation_id IS NULL OR operation_id = ?) AND redeemed_at IS NULL", serial, id, token),
                    "certificate_unavailable");
            validated.add(serial);
        }
        List<String> armed = sql.select("SELECT serial FROM certificates WHERE operation_id = ?", row -> row.getString(1), token);
        require(armed.isEmpty() || (armed.size() == validated.size() && seen.containsAll(armed)), "certificate_armed");
        for (String serial : validated) {
            sql.update("UPDATE certificates SET operation_id = ? WHERE serial = ?", token, serial);
        }
        return result(true, "ok");
    }

    private static int certificateCount(JsonObject preparation) {
        int count = 0;
        for (JsonElement element : preparation.getAsJsonArray("conditions")) {
            JsonObject rule = element.getAsJsonObject();
            if (rule.get("uniqueCertificate").getAsBoolean()) count += rule.get("count").getAsInt();
        }
        return count;
    }

    JsonObject resolve(String token) throws SQLException {
        Operation operation = sql.first("SELECT id,state,payload FROM submission_operations WHERE id = ?",
                row -> new Operation(row.getString(1), row.getString(2), row.getString(3)), token);
        require(operation != null && "REVIEW_REQUIRED".equals(operation.state), "submission_not_in_review");
        sql.update("UPDATE certificates SET operation_id = NULL WHERE operation_id = ? AND redeemed_at IS NULL", token);
        updateOperation(token, "ABORTED", operation.payload);
        return result(true, "aborted");
    }

    private Operation operation(Actor actor, String token) throws SQLException {
        Operation operation = sql.first("SELECT id,state,payload FROM submission_operations WHERE id = ? AND player_uuid = ?",
                row -> new Operation(row.getString(1), row.getString(2), row.getString(3)), uuid(token), actor.id.toString());
        require(operation != null, "operation_not_found");
        return operation;
    }

    private void updateOperation(String token, String state, JsonObject payload) throws SQLException {
        sql.update("UPDATE submission_operations SET state = ?, changed_at = ?, payload = ? WHERE id = ?",
                state, clock.millis(), payload.toString(), token);
        sql.update("DELETE FROM submission_roster_guards WHERE operation_id = ?", token);
    }

    boolean exists(String query, Object... args) throws SQLException {
        return sql.first(query, row -> row.getInt(1), args) != null;
    }

    static String operationId(JsonObject input, String field) {
        return uuid(text(input, field, "", 36));
    }

    private static final class Operation {
        final String state;
        final JsonObject payload;

        Operation(String id, String state, String payload) {
            this.state = state;
            this.payload = parse(payload);
            if (!this.payload.has("operation") && "PREPARED".equals(state)) this.payload.addProperty("operation", id);
        }
    }
}







