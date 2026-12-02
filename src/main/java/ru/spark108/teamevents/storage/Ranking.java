package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.core.ChallengeRules;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.*;

final class Ranking {
    private final Sql sql;
    private final Challenges challenges;
    private final Teams teams;

    Ranking(Sql sql, Challenges challenges, Teams teams) {
        this.sql = sql;
        this.challenges = challenges;
        this.teams = teams;
    }

    JsonObject standings(Actor actor, JsonObject input) throws SQLException {
        String id = id(input, "id");
        JsonObject challenge = challenges.getPublic(actor, id);
        String period = challenges.period(challenge).key;
        long rankLimit = ChallengeRules.rankedPlaces(challenge);
        boolean ranked = rankLimit > 0;
        long occupied = challenges.occupied(id, period);
        String from = " FROM submissions s";
        String where = " WHERE s.challenge_id = ? AND s.period_key = ? AND s.disqualified = 0";
        long total = ranked ? Math.max(occupied, rankLimit) : sql.scalar("SELECT COUNT(*)" + from + where, id, period);
        int size = (int) number(input, "size", 10, 1, 50);
        long offset = number(input, "offset", 0, 0, Long.MAX_VALUE - 50);
        if (offset >= total) offset = total == 0 ? 0 : (total - 1) / size * size;
        int count = (int) Math.min(size, total - offset);
        String viewer = actor.player ? actor.id.toString() : "";
        String entries = "SELECT s.place,s.participation,s.snapshot,m.player_uuid AS viewer" + from
                + " LEFT JOIN submission_members m ON m.submission_id = s.id AND m.player_uuid = ?" + where;
        List<JsonObject> found = ranked ? sql.select(entries + " AND s.place > ? AND s.place <= ? ORDER BY s.place",
                Ranking::standing, viewer, id, period, offset, offset + count)
                : sql.select(entries + " ORDER BY s.place LIMIT ? OFFSET ?",
                Ranking::standing, viewer, id, period, count, offset);

        JsonArray rows = new JsonArray();
        if (ranked) {
            int entry = 0;
            for (int i = 1; i <= count; i++) {
                long place = offset + i;
                if (entry < found.size() && found.get(entry).get("place").getAsLong() == place) {
                    rows.add(found.get(entry++));
                } else {
                    JsonObject slot = new JsonObject();
                    slot.addProperty("place", place);
                    slot.addProperty("vacant", place > occupied);
                    rows.add(slot);
                }
            }
        } else {
            for (JsonObject row : found) rows.add(row);
        }
        JsonObject response = result(true, "ok");
        response.add("items", rows);
        response.addProperty("periodId", period);
        response.addProperty("offset", offset);
        response.addProperty("size", size);
        response.addProperty("more", offset + count < total);
        response.addProperty("ranked", ranked);
        return response;
    }

    private static JsonObject standing(ResultSet row) throws SQLException {
        JsonObject snapshot = parse(row.getString("snapshot"));
        JsonObject result = new JsonObject();
        result.addProperty("place", row.getLong("place"));
        result.addProperty("own", row.getString("viewer") != null);
        if ("TEAM".equals(row.getString("participation"))) {
            JsonObject team = Teams.teamSummary(snapshot.getAsJsonObject("team"), 0);
            result.add("name", team.get("name"));
            if (team.has("leaderName")) result.add("leaderName", team.get("leaderName"));
        } else {
            result.add("name", snapshot.get("submitter"));
        }
        return result;
    }

    JsonObject top(Actor actor, JsonObject input) throws SQLException {
        Page page = new Page(input);
        String id = text(input, "id", "", 48);
        if (!id.isEmpty()) {
            JsonObject challenge = challenges.getPublic(actor, id(input, "id"));
            return event(input, page, id, challenges.period(challenge).key, false);
        }
        String scope = choice(input, "scope", "PLAYER", "PLAYER", "TEAM");
        boolean byPoints = "POINTS".equals(choice(input, "metric", "COUNT", "COUNT", "POINTS"));
        String order = byPoints ? "score DESC,completed DESC,entry_id" : "completed DESC,score DESC,entry_id";
        String visibility = actor.admin ? "" : " AND c.visible = 1";
        String query;
        if ("TEAM".equals(scope)) {
            query = "SELECT s.team_id AS entry_id,MAX(s.completed_at) AS recent,COUNT(*) AS completed,SUM(s.points) AS score,"
                    + "MAX(t.name) AS entry_name,MAX(p.name) AS leader_name FROM submissions s "
                    + "JOIN challenges c ON c.id = s.challenge_id LEFT JOIN teams t ON t.id = s.team_id "
                    + "LEFT JOIN players p ON p.uuid = t.leader WHERE s.disqualified = 0 AND s.participation = 'TEAM'" + visibility
                    + " GROUP BY s.team_id ORDER BY " + order + " LIMIT ? OFFSET ?";
        } else {
            query = "SELECT m.player_uuid AS entry_id,MAX(s.completed_at) AS recent,COUNT(*) AS completed,SUM(m.points) AS score,"
                    + "COALESCE(MAX(p.name),MAX(m.player_name)) AS entry_name FROM submission_members m "
                    + "JOIN submissions s ON s.id = m.submission_id JOIN challenges c ON c.id = s.challenge_id "
                    + "LEFT JOIN players p ON p.uuid = m.player_uuid WHERE s.disqualified = 0" + visibility
                    + " GROUP BY m.player_uuid ORDER BY " + order + " LIMIT ? OFFSET ?";
        }
        List<JsonObject> rows = sql.select(query, row -> {
            JsonObject item = new JsonObject();
            item.addProperty("id", row.getString("entry_id"));
            item.addProperty("name", row.getString("entry_name"));
            if ("TEAM".equals(scope) && row.getString("leader_name") != null) {
                item.addProperty("leaderName", row.getString("leader_name"));
            }
            item.addProperty("at", row.getLong("recent"));
            item.addProperty("count", row.getLong("completed"));
            item.addProperty("points", row.getLong("score"));
            return item;
        }, page.size + 1, page.offset);
        for (int i = 0; i < rows.size(); i++) {
            JsonObject row = rows.get(i);
            row.addProperty("place", page.offset + i + 1);
            if ("TEAM".equals(scope)) {
                JsonObject latest = sql.first("SELECT snapshot FROM submissions WHERE team_id = ? AND participation = 'TEAM' "
                        + "AND disqualified = 0 ORDER BY completed_at DESC,id DESC LIMIT 1",
                        result -> parse(result.getString(1)), row.get("id").getAsString());
                if (latest != null) {
                    JsonObject team = Teams.teamSummary(latest.getAsJsonObject("team"), 0);
                    row.add("name", team.get("name"));
                    if (!row.has("leaderName") && team.has("leaderName")) row.add("leaderName", team.get("leaderName"));
                }
            }
        }
        return page.response(rows);
    }

    JsonObject history(Actor actor, JsonObject input) throws SQLException {
        require(actor.player, "player_required");
        Page page = new Page(input);
        return historyOf(actor.id.toString(), page);
    }

    private JsonObject historyOf(String player, Page page) throws SQLException {
        return page.response(sql.select("SELECT s.snapshot,s.disqualified FROM submission_members m "
                + "JOIN submissions s ON s.id = m.submission_id WHERE m.player_uuid = ? "
                + "ORDER BY s.completed_at DESC,s.id LIMIT ? OFFSET ?", Ranking::submission, player, page.size + 1, page.offset));
    }

    JsonObject inspect(JsonObject input) throws SQLException {
        String player = teams.target(input);
        JsonObject response = historyOf(player, new Page(input));
        JsonArray locks = new JsonArray();
        for (JsonObject lock : sql.select("SELECT challenge_id,period_key,submission_id FROM participant_locks WHERE player_uuid = ? "
                + "ORDER BY challenge_id,period_key DESC LIMIT 50", row -> {
            JsonObject item = new JsonObject();
            item.addProperty("id", row.getString(1));
            item.addProperty("period", row.getString(2));
            item.addProperty("submissionId", row.getString(3));
            return item;
        }, player)) locks.add(lock);
        response.add("locks", locks);
        response.addProperty("playerId", player);
        return response;
    }

    JsonObject adminResults(JsonObject input) throws SQLException {
        String id = id(input, "id");
        challenges.get(id);
        return event(input, new Page(input), id, "ALL", true);
    }

    private JsonObject event(JsonObject input, Page page, String id, String fallbackPeriod, boolean admin) throws SQLException {
        String period = text(input, "period", fallbackPeriod, 48);
        String query = "SELECT snapshot,disqualified FROM submissions WHERE challenge_id = ?"
                + (admin ? "" : " AND disqualified = 0");
        List<JsonObject> rows;
        if ("ALL".equals(period)) {
            rows = sql.select(query + " ORDER BY completed_at DESC,place,id LIMIT ? OFFSET ?",
                    Ranking::submission, id, page.size + 1, page.offset);
        } else {
            rows = sql.select(query + " AND period_key = ? ORDER BY place LIMIT ? OFFSET ?",
                    Ranking::submission, id, period, page.size + 1, page.offset);
        }
        JsonObject out = page.response(rows);
        out.addProperty("period", period);
        JsonArray available = new JsonArray();
        for (JsonObject item : sql.select("SELECT period_key,starts_at,ends_at,occupied FROM challenge_periods "
                + "WHERE challenge_id = ? ORDER BY starts_at DESC LIMIT 50", row -> {
            JsonObject status = new JsonObject();
            status.addProperty("id", row.getString(1));
            status.addProperty("startsAt", row.getLong(2));
            status.addProperty("endsAt", row.getLong(3));
            status.addProperty("occupied", row.getLong(4));
            return status;
        }, id)) available.add(item);
        out.add("periods", available);
        return out;
    }

    private static JsonObject submission(ResultSet row) throws SQLException {
        JsonObject item = snapshot(row);
        item.add("team", Teams.teamSummary(item.getAsJsonObject("team"), 3));
        JsonArray rewards = item.getAsJsonArray("rewards");
        JsonArray displayed = new JsonArray();
        for (int i = 0; i < Math.min(3, rewards.size()); i++) displayed.add(rewards.get(i));
        item.add("rewards", displayed);
        return item;
    }

    private static JsonObject snapshot(ResultSet row) throws SQLException {
        JsonObject item = parse(row.getString("snapshot"));
        item.addProperty("disqualified", row.getInt("disqualified") == 1);
        JsonArray rewards = item.getAsJsonArray("rewards");
        for (JsonElement element : rewards) element.getAsJsonObject().remove("nbt");
        return item;
    }

    JsonObject details(Actor actor, JsonObject input) throws SQLException {
        String id = Submissions.operationId(input, "submissionId");
        String access = actor.admin ? "" : " AND ((c.visible = 1 AND c.deleted = 0 AND s.disqualified = 0)"
                + " OR EXISTS (SELECT 1 FROM submission_members m WHERE m.submission_id = s.id AND m.player_uuid = ?))";
        String query = "SELECT s.snapshot,s.disqualified FROM submissions s JOIN challenges c ON c.id = s.challenge_id"
                + " WHERE s.id = ?" + access;
        Object[] bindings = actor.admin ? new Object[]{id} : new Object[]{id, actor.id.toString()};
        JsonObject snapshot = sql.first(query, Ranking::snapshot, bindings);
        require(snapshot != null, "submission_not_found");
        JsonObject out = result(true, "ok");
        out.add("result", snapshot);
        return out;
    }

    JsonObject operations(JsonObject input) throws SQLException {
        Page page = new Page(input);
        List<JsonObject> rows = sql.select("SELECT id,player_uuid,challenge_id,period_key,state,changed_at "
                + "FROM submission_operations WHERE state IN ('REVIEW_REQUIRED','PREPARED') "
                + "ORDER BY changed_at DESC,id LIMIT ? OFFSET ?", row -> {
            JsonObject item = new JsonObject();
            item.addProperty("operation", row.getString(1));
            item.addProperty("playerId", row.getString(2));
            item.addProperty("id", row.getString(3));
            item.addProperty("period", row.getString(4));
            item.addProperty("status", row.getString(5));
            item.addProperty("at", row.getLong(6));
            return item;
        }, page.size + 1, page.offset);
        return page.response(rows);
    }

    JsonObject audit(JsonObject input) throws SQLException {
        Page page = new Page(input);
        return page.response(sql.select("SELECT id,actor_name,action,target,created_at FROM audit_log "
                + "ORDER BY id DESC LIMIT ? OFFSET ?", row -> {
            JsonObject item = new JsonObject();
            item.addProperty("id", row.getLong(1));
            item.addProperty("actor", row.getString(2));
            item.addProperty("action", row.getString(3));
            item.addProperty("target", row.getString(4));
            item.addProperty("at", row.getLong(5));
            return item;
        }, page.size + 1, page.offset));
    }

    JsonObject disqualify(String id, Rewards rewards) throws SQLException {
        rewards.cancelSubmission(id);
        require(sql.update("UPDATE submissions SET disqualified = 1 WHERE id = ? AND disqualified = 0", id) == 1,
                "submission_not_found");
        return result(true, "disqualified");
    }
}

