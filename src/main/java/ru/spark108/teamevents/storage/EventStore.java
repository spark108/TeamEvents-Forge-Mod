package ru.spark108.teamevents.storage;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.api.Ports.Store;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.*;

public final class EventStore implements Store {
    private static final long CONFIRMATION_TTL_MILLIS = 60000L;
    private static final int MAX_CONFIRMATIONS = 256;
    private final Sql sql;
    private final Clock clock;
    private final Teams teams;
    private final Challenges challenges;
    private final Submissions submissions;
    private final Rewards rewards;
    private final Ranking ranking;
    private final Map<String, Confirmation> confirmations = new LinkedHashMap<>();

    public EventStore(String jdbcUrl, String user, String password, Clock clock, ZoneId zone, Path backups) throws Exception {
        this.clock = clock;
        sql = new Sql(jdbcUrl, user, password, backups);
        teams = new Teams(sql, clock);
        challenges = new Challenges(sql, clock, zone);
        rewards = new Rewards(sql, clock, teams);
        submissions = new Submissions(sql, clock, teams, challenges, rewards);
        ranking = new Ranking(sql, challenges, teams);
        try {
            sql.transaction(true, () -> {
                sql.recoverInterrupted(clock.millis());
                return null;
            });
        } catch (Exception exception) {
            try {
                close();
            } catch (Exception suppressed) {
                exception.addSuppressed(suppressed);
            }
            throw exception;
        }
    }

    @Override public synchronized JsonObject execute(Actor actor, String action, JsonObject input,
                                                       JsonObject externalTeam) throws Exception {
        return run(writeAction(action), () -> route(actor, action, input, externalTeam));
    }

    private boolean writeAction(String action) {
        switch (action) {
            case "list":
            case "info":
            case "challenge.standings":
            case "top":
            case "history":
            case "history.details":
            case "rewards":
            case "admin.list":
            case "admin.get":
            case "admin.results":
            case "admin.inspect":
            case "admin.operations":
            case "admin.audit":
            case "admin.reward.inspect":
            case "admin.reward.list":
                return false;
            default:
                return true;
        }
    }

    private JsonObject route(Actor actor, String action, JsonObject input, JsonObject external) throws Exception {
        if (action.startsWith("team.")) {
            if ("team.disband".equals(action)) {
                require(actor.player && actor.participate && external == null, "forbidden");
                JsonObject team = teams.resolve(actor, null, false);
                require("STANDALONE".equals(team.get("source").getAsString()), "not_in_team");
                require(actor.id.toString().equals(team.get("leader").getAsString()), "leader_required");
                String scope = team.get("id").getAsString() + ":" + team.get("revision").getAsLong();
                JsonObject nonce = confirmation(actor, action, scope, input);
                if (nonce != null) return nonce;
            }
            return teams.execute(actor, action, input, external);
        }
        if (action.startsWith("admin.")) return admin(actor, action, input);
        switch (action) {
            case "list":
                return challenges.list(actor, input, Teams.unavailable(external) ? null : teams.resolve(actor, external, false),
                        submissions, false);
            case "info":
                return submissions.info(actor, input, external);
            case "challenge.standings":
                return ranking.standings(actor, input);
            case "top":
                return ranking.top(actor, input);
            case "history":
                authorize(actor, action);
                return ranking.history(actor, input);
            case "history.details":
                authorize(actor, action);
                return ranking.details(input);
            case "rewards":
                return rewards.list(actor, input);
            case "player.remember":
            case "player.observe":
                return teams.execute(actor, action, input, external);
            case "certificate.issue":
                JsonObject issued = submissions.issueCertificate(actor, input);
                audit(actor, action, id(input, "id"));
                return issued;
            case "certificate.arm":
                return submissions.armCertificates(actor, input);
            default:
                return result(false, "unknown_action");
        }
    }

    private JsonObject admin(Actor actor, String action, JsonObject input) throws Exception {
        authorize(actor, action);
        switch (action) {
            case "admin.list":
                return challenges.list(actor, input, Teams.solo(actor), submissions, true);
            case "admin.get":
                return challenges.adminGet(input);
            case "admin.results":
                return ranking.adminResults(input);
            case "admin.inspect":
                return ranking.inspect(input);
            case "admin.operations":
                return ranking.operations(input);
            case "admin.audit":
                return ranking.audit(input);
            case "admin.reward.list":
                return rewards.adminList(input);
            case "admin.reward.inspect":
                return rewards.adminInspect(rewardId(input));
            default:
                return mutate(actor, action, input);
        }
    }

    private static void authorize(Actor actor, String action) {
        if ("admin.wipe".equals(action)) require(actor.wipe, "forbidden");
        else if (action.startsWith("admin.reward.")) require(actor.rewards, "forbidden");
        else require(actor.admin, "forbidden");
    }

    private JsonObject mutate(Actor actor, String action, JsonObject input) throws Exception {
        JsonObject out;
        String subject;
        switch (action) {
            case "admin.save":
                JsonObject draft = object(input.get("challenge"), "challenge");
                subject = id(draft, "id");
                protectCommandRewards(actor, draft);
                submissions.noPending(subject);
                out = challenges.save(input);
                break;
            case "admin.clone":
                subject = id(input, "newId");
                protectCommandRewards(actor, challenges.get(id(input, "id")));
                out = challenges.cloneChallenge(input);
                break;
            case "admin.state":
                subject = id(input, "id");
                if ("ACTIVE".equals(text(input, "state", "", 16))) {
                    protectCommandRewards(actor, challenges.get(subject));
                }
                submissions.noPending(subject);
                out = challenges.state(input);
                break;
            case "admin.delete":
                subject = id(input, "id");
                JsonObject challenge = challenges.get(subject);
                out = confirmation(actor, action, subject + ":" + challenge.get("revision").getAsLong(), input);
                if (out != null) return out;
                submissions.noPending(subject);
                noReview(subject);
                challenges.delete(subject);
                out = result(true, "deleted");
                break;
            case "admin.disqualify":
                subject = Submissions.operationId(input, "submissionId");
                out = confirmation(actor, action, subject, input);
                if (out != null) return out;
                out = ranking.disqualify(subject, rewards);
                break;
            case "admin.operation.resolve":
                subject = Submissions.operationId(input, "operation");
                out = confirmation(actor, action, subject, input);
                if (out != null) return out;
                out = submissions.resolve(subject);
                break;
            case "admin.reward.retry":
                long retry = rewardId(input);
                subject = Long.toString(retry);
                JsonObject payment = rewards.adminInspect(retry).getAsJsonObject("reward");
                if ("REVIEW_REQUIRED".equals(payment.get("state").getAsString())) {
                    out = confirmation(actor, action, subject, input);
                    if (out != null) return out;
                }
                rewards.retry(retry);
                out = result(true, "reward_pending");
                break;
            case "admin.reward.cancel":
                long cancel = rewardId(input);
                subject = Long.toString(cancel);
                out = confirmation(actor, action, subject, input);
                if (out != null) return out;
                rewards.cancel(cancel);
                out = result(true, "reward_cancelled");
                break;
            case "admin.reward.resolve":
            case "admin.reward.issue":
                long conflicted = rewardId(input);
                subject = Long.toString(conflicted);
                JsonObject conflict = rewards.conflict(conflicted);
                out = confirmation(actor, action, subject + ":" + conflict.get("state").getAsString()
                        + ":" + conflict.get("reason").getAsString(), input);
                if (out != null) return out;
                out = "admin.reward.issue".equals(action) ? rewards.startDelivery(conflict) : rewards.resolve(conflicted);
                break;
            case "admin.wipe":
            case "admin.reset":
                String event = "admin.reset".equals(action) ? id(input, "id") : null;
                if (event != null) challenges.get(event);
                subject = event == null ? "" : event;
                out = confirmation(actor, action, subject, input);
                if (out != null) return out;
                out = wipe(actor, event);
                break;
            case "admin.backup":
                out = result(true, "backup_created");
                subject = sql.backup();
                out.addProperty("file", subject);
                break;
            default:
                return result(false, "unknown_action");
        }
        audit(actor, action, subject);
        return out;
    }

    private static void protectCommandRewards(Actor actor, JsonObject challenge) {
        if (actor.rewards) return;
        for (JsonElement rule : array(challenge, "rewards")) {
            JsonObject reward = object(rule, "reward");
            require(!"COMMAND".equals(text(reward, "type", "ITEM", 16)), "forbidden");
        }
    }

    private static long rewardId(JsonObject input) {
        long id = number(input, "id", 0, 1, Long.MAX_VALUE);
        require(id > 0, "invalid_id");
        return id;
    }

    private JsonObject confirmation(Actor actor, String action, String subject, JsonObject input) {
        long now = clock.millis();
        confirmations.values().removeIf(item -> item.expiresAt <= now);
        String key = actor.id.toString() + "|" + action + "|" + subject;
        Confirmation previous = confirmations.get(key);
        String provided = text(input, "confirm", "", 36);
        if (previous != null && previous.token.equals(provided)) {
            confirmations.remove(key);
            return null;
        }
        if (previous == null) {
            if (confirmations.size() >= MAX_CONFIRMATIONS) {
                confirmations.remove(confirmations.keySet().iterator().next());
            }
            previous = new Confirmation(UUID.randomUUID().toString(), now + CONFIRMATION_TTL_MILLIS);
            confirmations.put(key, previous);
        }
        JsonObject out = result(false, "confirmation_required");
        out.addProperty("token", previous.token);
        out.addProperty("expiresAt", previous.expiresAt);
        return out;
    }

    private void noReview(String challenge) throws SQLException {
        String query = "SELECT 1 FROM submission_operations WHERE state = 'REVIEW_REQUIRED'";
        boolean review = challenge == null ? submissions.exists(query + " LIMIT 1")
                : submissions.exists(query + " AND challenge_id = ? LIMIT 1", challenge);
        require(!review, "submission_review_required");
    }

    private JsonObject wipe(Actor actor, String challenge) throws Exception {
        submissions.noPending(challenge);
        noReview(challenge);
        require(rewards.settled(challenge), "reward_unsettled");
        String snapshot = sql.backup();
        String where = challenge == null ? "" : " WHERE challenge_id = ?";
        Object[] args = challenge == null ? new Object[0] : new Object[]{challenge};
        sql.update("DELETE FROM submission_members" + (challenge == null ? ""
                : " WHERE submission_id IN (SELECT id FROM submissions WHERE challenge_id = ?)"), args);
        for (String table : new String[]{"reward_queue", "participant_locks", "team_locks", "submissions", "challenge_periods"}) {
            sql.update("DELETE FROM " + table + where, args);
        }
        sql.update("UPDATE submission_operations SET state = 'RESET', payload = '{}'" + where, args);
        String id = UUID.randomUUID().toString();
        sql.update("INSERT INTO wipes(id,challenge_id,actor_uuid,created_at,backup_path) VALUES (?,?,?,?,?)",
                id, challenge, actor.id.toString(), clock.millis(), snapshot);
        JsonObject out = result(true, challenge == null ? "wiped" : "reset");
        out.addProperty("wipeId", id);
        out.addProperty("file", snapshot);
        return out;
    }

    private void audit(Actor actor, String action, String subject) throws SQLException {
        sql.update("INSERT INTO audit_log(actor_uuid,actor_name,action,target,created_at) VALUES (?,?,?,?,?)",
                actor.id.toString(), actor.name, action, subject, clock.millis());
    }

    private JsonObject run(boolean write, Sql.Work<JsonObject> work) throws Exception {
        try {
            return sql.transaction(write, work);
        } catch (Rejection rejected) {
            return result(false, rejected.getMessage());
        }
    }

    @Override public synchronized JsonObject reserve(Actor actor, UUID requestId, JsonObject input,
                                                       JsonObject externalTeam) throws Exception {
        return run(true, () -> submissions.reserve(actor, requestId, input, externalTeam));
    }

    @Override public synchronized JsonObject complete(Actor actor, String operation, JsonObject externalTeam) throws Exception {
        return run(true, () -> submissions.complete(actor, operation, externalTeam));
    }

    @Override public synchronized JsonObject abort(Actor actor, String operation, boolean ambiguous) throws Exception {
        return run(true, () -> submissions.abort(actor, operation, ambiguous));
    }

    @Override public synchronized JsonObject takeReward(Actor actor, JsonObject input) throws Exception {
        return run(true, () -> rewards.take(actor, input));
    }

    @Override public synchronized JsonObject finishReward(long id, String state, String reason) throws Exception {
        return run(true, () -> rewards.finish(id, state, reason));
    }

    @Override public synchronized void close() throws Exception {
        sql.close();
    }

    private static final class Confirmation {
        final String token;
        final long expiresAt;

        Confirmation(String token, long expiresAt) {
            this.token = token;
            this.expiresAt = expiresAt;
        }
    }
}





