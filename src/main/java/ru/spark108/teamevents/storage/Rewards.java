package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.core.ChallengeRules.Period;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.*;

final class Rewards {
    private static final String CONFLICT_STATES = "('FAILED','REVIEW_REQUIRED')";
    private final Sql sql;
    private final Clock clock;
    private final Teams teams;

    Rewards(Sql sql, Clock clock, Teams teams) {
        this.sql = sql;
        this.clock = clock;
        this.teams = teams;
    }

    List<Payment> plan(Actor actor, JsonObject challenge, JsonObject team, Period period, long place) throws SQLException {
        String id = challenge.get("id").getAsString();
        String teamId = team.get("id").getAsString();
        String leader = team.get("leader").getAsString();
        String leaderName = Teams.member(team, leader).get("name").getAsString();
        String submitter = actor.id.toString();
        List<String> recipients = new ArrayList<>();
        String policy = "INDIVIDUAL".equals(challenge.get("type").getAsString())
                ? "SUBMITTER" : challenge.get("recipient").getAsString();
        switch (policy) {
            case "LEADER":
                recipients.add(leader);
                break;
            case "LEADER_CHOICE":
                recipients.add(team.getAsJsonArray("members").size() == 1 ? leader : teams.nominated(teamId, id, "RECIPIENT"));
                break;
            case "ALL_MEMBERS":
            case "MEMBERS_EXCEPT_SUBMITTER":
                for (JsonElement element : team.getAsJsonArray("members")) {
                    String player = element.getAsJsonObject().get("id").getAsString();
                    if ("ALL_MEMBERS".equals(policy) || !player.equals(submitter)) recipients.add(player);
                }
                Collections.sort(recipients);
                break;
            default:
                recipients.add(submitter);
                break;
        }
        List<Payment> payments = new ArrayList<>();
        boolean split = challenge.get("split").getAsBoolean();
        for (JsonElement element : Challenges.rewards(challenge, place)) {
            long quantity = element.getAsJsonObject().get("amount").getAsLong();
            for (int i = 0; i < recipients.size(); i++) {
                String recipient = recipients.get(i);
                long amount = split ? quantity / recipients.size() + (i < quantity % recipients.size() ? 1 : 0) : quantity;
                if (amount == 0) continue;
                JsonObject payment = parse(element.toString());
                payment.addProperty("amount", amount);
                payment.addProperty("playerId", recipient);
                payment.add("playerName", Teams.member(team, recipient).get("name"));
                payment.addProperty("teamId", teamId);
                payment.add("teamName", team.get("name"));
                payment.addProperty("leader", leaderName);
                payment.addProperty("submitter", actor.name);
                payment.addProperty("eventId", id);
                payment.addProperty("eventTitle", challenge.get("title").getAsString());
                payment.addProperty("period", period.key);
                payment.addProperty("place", place);
                payments.add(new Payment(recipient, payment));
            }
        }
        return payments;
    }

    JsonArray enqueue(String submission, String challenge, List<Payment> payments) throws SQLException {
        Set<String> recipients = new LinkedHashSet<>();
        long now = clock.millis();
        List<Object[]> rows = new ArrayList<>();
        for (Payment payment : payments) {
            boolean points = "POINTS".equals(payment.payload.get("type").getAsString());
            rows.add(new Object[]{submission, challenge, payment.playerId, points ? "DELIVERED" : "PENDING",
                    "", now, payment.payload.toString()});
            if (!points) recipients.add(payment.playerId);
        }
        sql.batch("INSERT INTO reward_queue(submission_id,challenge_id,player_uuid,state,reason,created_at,payload)"
                + " VALUES (?,?,?,?,?,?,?)", rows);
        JsonArray out = new JsonArray();
        for (String id : recipients) out.add(new com.google.gson.JsonPrimitive(id));
        return out;
    }

    JsonObject list(Actor actor, JsonObject input) throws SQLException {
        require(actor.player, "player_required");
        Page page = new Page(input);
        return page.response(sql.select("SELECT id,state,reason,created_at,payload,submission_id FROM reward_queue "
                + "WHERE player_uuid = ? ORDER BY id DESC LIMIT ? OFFSET ?", row -> delivery(row, false),
                actor.id.toString(), page.size + 1, page.offset));
    }

    JsonObject take(Actor actor, JsonObject input) throws SQLException {
        require(actor.player, "player_required");
        long selected = number(input, "id", 0, 0, Long.MAX_VALUE);
        String where = selected == 0 ? "" : " AND id = ?";
        Object[] parameters = selected == 0 ? new Object[]{actor.id.toString()} : new Object[]{actor.id.toString(), selected};
        JsonObject payment = sql.first("SELECT id,state,reason,created_at,payload,submission_id FROM reward_queue "
                + "WHERE player_uuid = ? AND state = 'PENDING'" + where + " ORDER BY id LIMIT 1",
                row -> delivery(row, true), parameters);
        require(payment != null, "no_rewards");
        return startDelivery(payment);
    }

    JsonObject startDelivery(JsonObject payment) throws SQLException {
        long id = payment.get("id").getAsLong();
        int updated = sql.update("UPDATE reward_queue SET state = 'PROCESSING', reason = '' WHERE id = ? AND state = ?",
                id, payment.get("state").getAsString());
        require(updated == 1, "reward_busy");
        payment.addProperty("state", "PROCESSING");
        payment.addProperty("status", "PROCESSING");
        payment.addProperty("ok", true);
        payment.addProperty("code", "processing");
        return payment;
    }

    JsonObject finish(long id, String state, String reason) throws SQLException {
        require("DELIVERED".equals(state) || "PENDING".equals(state) || "FAILED".equals(state)
                || "REVIEW_REQUIRED".equals(state), "invalid_reward_state");
        String message = reason == null ? "" : reason;
        require(message.length() <= 200 && message.chars().noneMatch(Character::isISOControl), "invalid_reward_reason");
        int updated = sql.update("UPDATE reward_queue SET state = ?, reason = ? WHERE id = ? AND state = 'PROCESSING'",
                state, message, id);
        require(updated == 1, "reward_not_processing");
        JsonObject out = result(true, "reward_" + Teams.lower(state));
        out.addProperty("id", id);
        out.addProperty("status", state);
        out.addProperty("reason", message);
        return out;
    }

    JsonObject adminInspect(long id) throws SQLException {
        JsonObject out = result(true, "ok");
        out.add("reward", payment(id));
        return out;
    }

    private JsonObject payment(long id) throws SQLException {
        JsonObject payment = sql.first("SELECT id,state,reason,created_at,payload,submission_id FROM reward_queue WHERE id = ?",
                row -> delivery(row, true), id);
        require(payment != null, "reward_not_found");
        return payment;
    }

    JsonObject conflict(long id) throws SQLException {
        JsonObject payment = payment(id);
        String state = payment.get("state").getAsString();
        require("FAILED".equals(state) || "REVIEW_REQUIRED".equals(state), "reward_not_in_conflict");
        return payment;
    }

    JsonObject adminList(JsonObject input) throws SQLException {
        Page page = new Page(input);
        String event = text(input, "id", "", 48);
        String states = flag(input, "conflictsOnly", false) ? CONFLICT_STATES : "('PENDING','FAILED','REVIEW_REQUIRED','PROCESSING')";
        String search = "SELECT id,state,reason,created_at,payload,submission_id FROM reward_queue WHERE state IN " + states;
        if (event.isEmpty()) {
            return page.response(sql.select(search + " ORDER BY id LIMIT ? OFFSET ?",
                    row -> delivery(row, true), page.size + 1, page.offset));
        }
        return page.response(sql.select(search + " AND challenge_id = ? ORDER BY id LIMIT ? OFFSET ?",
                row -> delivery(row, true), id(input, "id"), page.size + 1, page.offset));
    }

    private static JsonObject delivery(ResultSet row, boolean privateFields) throws SQLException {
        JsonObject payment = parse(row.getString("payload"));
        if (!privateFields) {
            payment.remove("command");
            payment.remove("nbt");
        }
        payment.addProperty("id", row.getLong("id"));
        payment.addProperty("state", row.getString("state"));
        payment.addProperty("status", row.getString("state"));
        payment.addProperty("reason", row.getString("reason"));
        payment.addProperty("createdAt", row.getLong("created_at"));
        payment.addProperty("submissionId", row.getString("submission_id"));
        return payment;
    }

    void retry(long id) throws SQLException {
        require(sql.update("UPDATE reward_queue SET state = 'PENDING', reason = '' "
                + "WHERE id = ? AND state IN " + CONFLICT_STATES, id) == 1, "reward_not_retryable");
    }

    JsonObject resolve(long id) throws SQLException {
        require(sql.update("UPDATE reward_queue SET state = 'DELIVERED', reason = 'reward_manually_delivered' "
                + "WHERE id = ? AND state IN " + CONFLICT_STATES, id) == 1, "reward_not_in_conflict");
        JsonObject outcome = result(true, "reward_manually_delivered");
        outcome.addProperty("id", id);
        outcome.addProperty("state", "DELIVERED");
        return outcome;
    }

    void cancel(long id) throws SQLException {
        require(sql.update("UPDATE reward_queue SET state = 'CANCELLED', reason = 'admin_cancelled' "
                + "WHERE id = ? AND state IN ('PENDING','FAILED','REVIEW_REQUIRED')", id) == 1, "reward_not_cancellable");
    }

    void cancelSubmission(String submission) throws SQLException {
        require(sql.first("SELECT 1 FROM reward_queue WHERE submission_id = ? AND state IN ('PROCESSING','REVIEW_REQUIRED') LIMIT 1",
                row -> row.getInt(1), submission) == null, "reward_unsettled");
        sql.update("UPDATE reward_queue SET state = 'CANCELLED', reason = 'disqualified' WHERE submission_id = ? "
                + "AND state IN ('PENDING','FAILED')", submission);
    }

    boolean settled(String challenge) throws SQLException {
        String query = "SELECT 1 FROM reward_queue WHERE state IN ('PENDING','PROCESSING','REVIEW_REQUIRED','FAILED')";
        return challenge == null ? sql.first(query + " LIMIT 1", row -> row.getInt(1)) == null
                : sql.first(query + " AND challenge_id = ? LIMIT 1", row -> row.getInt(1), challenge) == null;
    }

    static final class Payment {
        final String playerId;
        final JsonObject payload;

        Payment(String playerId, JsonObject payload) {
            this.playerId = playerId;
            this.payload = payload;
        }

        long points() {
            return "POINTS".equals(payload.get("type").getAsString()) ? payload.get("amount").getAsLong() : 0L;
        }
    }
}


