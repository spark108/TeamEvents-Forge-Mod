package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.core.ChallengeRules;
import ru.spark108.teamevents.core.ChallengeRules.Period;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.*;

final class Challenges {
    private static final String[] PERIOD_SETTINGS = {"type", "period", "intervalStart", "intervalSeconds"};
    private final Sql sql;
    private final Clock clock;
    private final ZoneId zone;

    Challenges(Sql sql, Clock clock, ZoneId zone) {
        this.sql = sql;
        this.clock = clock;
        this.zone = zone;
    }

    JsonObject get(String id) throws SQLException {
        JsonObject challenge = sql.first("SELECT configuration FROM challenges WHERE id = ? AND deleted = 0",
                row -> parse(row.getString(1)), id);
        require(challenge != null, "challenge_not_found");
        return challenge;
    }

    JsonObject getPublic(Actor actor, String id) throws SQLException {
        JsonObject challenge = get(id);
        if (!actor.admin) {
            Instant now = clock.instant();
            require(visibleToPlayers(challenge, ChallengeRules.period(challenge, now, zone), now.toEpochMilli()),
                    "challenge_not_found");
        }
        return challenge;
    }

    private static boolean visibleToPlayers(JsonObject challenge, Period period, long now) {
        return challenge.get("visible").getAsBoolean()
                && "ACTIVE".equals(ChallengeRules.status(challenge, period, now, 0));
    }

    JsonObject adminGet(JsonObject input) throws SQLException {
        JsonObject out = result(true, "ok");
        out.add("challenge", get(id(input, "id")));
        return out;
    }

    JsonObject save(JsonObject input) throws SQLException {
        JsonObject requested = object(input.get("challenge"), "challenge");
        String id = id(requested, "id");
        long expected = number(input, "revision", -1, -1, Long.MAX_VALUE - 1);
        JsonObject existing = sql.first("SELECT configuration FROM challenges WHERE id = ?",
                row -> parse(row.getString(1)), id);
        if (expected < 0) require(existing == null, "challenge_id_taken");
        else require(existing != null && existing.get("revision").getAsLong() == expected
                        && sql.scalar("SELECT deleted FROM challenges WHERE id = ?", id) == 0,
                "revision_conflict");
        JsonObject validated = ChallengeRules.validate(requested, expected + 1);
        if (existing != null) {
            for (String setting : PERIOD_SETTINGS) {
                if (existing.get(setting).getAsString().equals(validated.get(setting).getAsString())) continue;
                require(!"ACTIVE".equals(existing.get("status").getAsString())
                                && !"ACTIVE".equals(validated.get("status").getAsString())
                                && !hasPeriods(id), "period_settings_locked");
            }
        }
        long publication = existing == null ? 0 : number(existing, "publishedAt", 0, 0, Long.MAX_VALUE);
        if (publication == 0 && "ACTIVE".equals(validated.get("status").getAsString())) publication = clock.millis();
        validated.addProperty("publishedAt", publication);
        write(validated, existing == null);
        JsonObject out = result(true, "saved");
        out.add("challenge", validated);
        return out;
    }

    private boolean hasPeriods(String id) throws SQLException {
        return sql.first("SELECT 1 FROM challenge_periods WHERE challenge_id = ? LIMIT 1", row -> row.getInt(1), id) != null;
    }

    private void write(JsonObject challenge, boolean insert) throws SQLException {
        String id = challenge.get("id").getAsString();
        String title = Teams.lower(challenge.get("title").getAsString());
        String category = Teams.lower(challenge.get("category").getAsString());
        int priority = challenge.get("priority").getAsInt();
        int visible = challenge.get("visible").getAsBoolean() ? 1 : 0;
        long revision = challenge.get("revision").getAsLong();
        if (insert) {
            sql.update("INSERT INTO challenges(title_key,category_key,priority,visible,revision,configuration,id,deleted) "
                    + "VALUES (?,?,?,?,?,?,?,0)", title, category, priority, visible, revision, challenge.toString(), id);
        } else {
            sql.update("UPDATE challenges SET title_key=?,category_key=?,priority=?,visible=?,revision=?,configuration=? "
                    + "WHERE id=?", title, category, priority, visible, revision, challenge.toString(), id);
            sql.update("DELETE FROM challenge_conditions WHERE challenge_id = ?", id);
            sql.update("DELETE FROM challenge_rewards WHERE challenge_id = ?", id);
        }
        storeRules(id, challenge.getAsJsonArray("conditions"), "challenge_conditions");
        storeRules(id, challenge.getAsJsonArray("rewards"), "challenge_rewards");
    }

    private void storeRules(String id, JsonArray rules, String table) throws SQLException {
        for (int i = 0; i < rules.size(); i++) {
            sql.update("INSERT INTO " + table + "(challenge_id,slot,configuration) VALUES (?,?,?)", id, i, rules.get(i).toString());
        }
    }

    JsonObject state(JsonObject input) throws SQLException {
        String id = id(input, "id");
        JsonObject challenge = get(id);
        long expected = number(input, "revision", -1, -1, Long.MAX_VALUE - 1);
        require(challenge.get("revision").getAsLong() == expected, "revision_conflict");
        challenge.addProperty("status", choice(input, "state", "", "DRAFT", "ACTIVE", "PAUSED", "DISABLED"));
        JsonObject update = new JsonObject();
        update.add("challenge", challenge);
        update.addProperty("revision", expected);
        return save(update);
    }

    JsonObject cloneChallenge(JsonObject input) throws SQLException {
        JsonObject source = get(id(input, "id"));
        source.addProperty("id", id(input, "newId"));
        source.addProperty("status", "DRAFT");
        JsonObject create = new JsonObject();
        create.add("challenge", source);
        create.addProperty("revision", -1);
        return save(create);
    }

    void delete(String id) throws SQLException {
        get(id);
        sql.update("UPDATE challenges SET deleted = 1, revision = revision + 1 WHERE id = ?", id);
        sql.update("DELETE FROM team_nominations WHERE challenge_id = ?", id);
    }

    Period period(JsonObject challenge) {
        return ChallengeRules.period(challenge, clock.instant(), zone);
    }

    long occupied(String id, String period) throws SQLException {
        return sql.scalar("SELECT occupied FROM challenge_periods WHERE challenge_id = ? AND period_key = ?", id, period);
    }

    void takePlace(String id, Period period) throws SQLException {
        if (sql.update("UPDATE challenge_periods SET occupied = occupied + 1 WHERE challenge_id = ? AND period_key = ?",
                id, period.key) == 0) {
            sql.update("INSERT INTO challenge_periods(challenge_id,period_key,starts_at,ends_at,occupied) VALUES (?,?,?,?,1)",
                    id, period.key, period.starts, period.ends);
        }
    }

    static JsonArray rewards(JsonObject challenge, long place) {
        JsonArray out = new JsonArray();
        for (JsonElement element : challenge.getAsJsonArray("rewards")) {
            JsonObject reward = element.getAsJsonObject();
            if (ChallengeRules.matchesPlace(reward, place)) out.add(reward);
        }
        return out;
    }

    static JsonArray publicRewards(JsonArray actual) {
        JsonArray out = new JsonArray();
        for (JsonElement element : actual) {
            JsonObject preview = parse(element.toString());
            preview.remove("command");
            preview.remove("nbt");
            out.add(preview);
        }
        return out;
    }

    static JsonObject publicChallenge(JsonObject value) {
        JsonObject copy = parse(value.toString());
        copy.add("rewards", publicRewards(copy.getAsJsonArray("rewards")));
        return copy;
    }

    JsonObject list(Actor actor, JsonObject input, JsonObject team, Submissions submissions, boolean admin) throws SQLException {
        Page page = new Page(input);
        String query = Teams.lower(text(input, "query", "", 100).trim());
        String category = Teams.lower(text(input, "category", "", 48).trim());
        String filter = choice(input, "filter", "ALL", "ALL", "AVAILABLE", "COMPLETED", "TEAM", "INDIVIDUAL",
                "SCHEDULED", "FINISHED");
        List<Object> parameters = new ArrayList<>();
        StringBuilder where = new StringBuilder("SELECT configuration FROM challenges WHERE deleted = 0");
        if (!admin) where.append(" AND visible = 1");
        if (!query.isEmpty()) {
            where.append(" AND (INSTR(title_key, ?) > 0 OR INSTR(id, ?) > 0)");
            parameters.add(query);
            parameters.add(query);
        }
        if (!category.isEmpty()) {
            where.append(" AND category_key = ?");
            parameters.add(category);
        }
        where.append(" ORDER BY priority DESC, id LIMIT 64 OFFSET ?");
        int skip = page.offset;
        int offset = 0;
        JsonArray out = new JsonArray();
        boolean more = false;
        Instant now = clock.instant();
        while (!more) {
            List<Object> batch = new ArrayList<>(parameters);
            batch.add(offset);
            List<JsonObject> candidates = sql.select(where.toString(), row -> parse(row.getString(1)), batch.toArray());
            List<Listed> listed = new ArrayList<>();
            for (JsonObject challenge : candidates) {
                if (!admin && "DRAFT".equals(challenge.get("status").getAsString())) continue;
                if (("TEAM".equals(filter) || "INDIVIDUAL".equals(filter))
                        && !filter.equals(challenge.get("type").getAsString())) continue;
                Period period = ChallengeRules.period(challenge, now, zone);
                if (!actor.admin && !visibleToPlayers(challenge, period, now.toEpochMilli())) continue;
                listed.add(new Listed(challenge, period));
            }
            loadCurrentProgress(listed, actor.id.toString());
            for (Listed candidate : listed) {
                JsonObject challenge = candidate.challenge;
                Period period = candidate.period;
                long occupied = candidate.occupied;
                String status = ChallengeRules.status(challenge, period, now.toEpochMilli(), occupied);
                if (("SCHEDULED".equals(filter) || "FINISHED".equals(filter)) && !filter.equals(status)) continue;
                if ("COMPLETED".equals(filter) && !candidate.completed) continue;
                if ("AVAILABLE".equals(filter) && (!"ACTIVE".equals(status)
                        || submissions.reason(actor, challenge, period, team, status) != null)) continue;
                if (skip > 0) {
                    skip--;
                    continue;
                }
                if (out.size() == page.size) {
                    more = true;
                    break;
                }
                out.add(summary(challenge, period, status, occupied, occupied + 1, candidate.completed));
            }
            if (candidates.size() < 64) break;
            offset += 64;
        }
        JsonObject response = page.response(out, more);
        response.addProperty("admin", actor.admin);
        return response;
    }

    private void loadCurrentProgress(List<Listed> listed, String player) throws SQLException {
        if (listed.isEmpty()) return;
        Map<String, Listed> byId = new HashMap<>();
        List<Object> bindings = new ArrayList<>();
        bindings.add(player);
        StringBuilder query = new StringBuilder("SELECT p.challenge_id,p.occupied,l.player_uuid FROM challenge_periods p "
                + "LEFT JOIN participant_locks l ON l.challenge_id = p.challenge_id AND l.period_key = p.period_key "
                + "AND l.player_uuid = ? WHERE ");
        for (Listed candidate : listed) {
            if (!byId.isEmpty()) query.append(" OR ");
            query.append("(p.challenge_id = ? AND p.period_key = ?)");
            String id = candidate.challenge.get("id").getAsString();
            byId.put(id, candidate);
            bindings.add(id);
            bindings.add(candidate.period.key);
        }
        sql.select(query.toString(), row -> {
            Listed candidate = byId.get(row.getString(1));
            candidate.occupied = row.getLong(2);
            candidate.completed = row.getString(3) != null;
            return candidate;
        }, bindings.toArray());
    }

    private static final class Listed {
        final JsonObject challenge;
        final Period period;
        long occupied;
        boolean completed;

        Listed(JsonObject challenge, Period period) {
            this.challenge = challenge;
            this.period = period;
        }
    }

    JsonObject summary(JsonObject challenge, Period period, String status, long occupied, long next, boolean completed) {
        JsonObject row = new JsonObject();
        for (String field : new String[]{"id", "title", "type", "period", "category", "icon", "places", "revision"}) {
            row.add(field, challenge.get(field));
        }
        row.addProperty("iconMetadata", number(challenge, "iconMetadata", 0, 0, Short.MAX_VALUE));
        row.addProperty("configuredStatus", challenge.get("status").getAsString());
        row.addProperty("periodId", period.key);
        row.addProperty("status", status);
        row.addProperty("occupied", occupied);
        long cap = challenge.get("places").getAsLong();
        row.addProperty("availablePlaces", cap == 0 ? -1 : Math.max(0, cap - occupied));
        row.addProperty("completed", completed);
        row.addProperty("nextPlace", next);
        row.addProperty("endsAt", endsAt(challenge, period));
        JsonArray preview = publicRewards(rewards(challenge, next));
        JsonArray selected = new JsonArray();
        for (int i = 0; i < Math.min(3, preview.size()); i++) selected.add(preview.get(i));
        row.add("rewards", selected);
        row.addProperty("rewardCount", preview.size());
        return row;
    }

    static long endsAt(JsonObject challenge, Period period) {
        long end = challenge.get("closeAt").getAsLong();
        return end == 0 || period.ends != 0 && period.ends < end ? period.ends : end;
    }
}


