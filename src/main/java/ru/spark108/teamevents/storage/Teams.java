package ru.spark108.teamevents.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.api.Ports.Actor;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.core.Json.*;

final class Teams {
    private static final long INVITE_TTL = 86400000;
    private static final long SEND_DELAY = 5000;
    private static final long REINVITE_DELAY = 60000;
    private static final int MAX_MEMBERS = 128;
    private final Sql sql;
    private final Clock clock;

    Teams(Sql sql, Clock clock) {
        this.sql = sql;
        this.clock = clock;
    }

    JsonObject execute(Actor actor, String action, JsonObject input, JsonObject external) throws SQLException {
        switch (action) {
            case "player.remember":
                remember(actor);
                return result(true, "ok");
            case "player.observe":
                observe(uuid(text(input, "id", "", 36)), text(input, "name", "", 64));
                return result(true, "ok");
            default:
                break;
        }
        require(actor.player, "player_required");
        String player = actor.id.toString();
        if (!"team.info".equals(action)) require(actor.participate, "forbidden");
        remember(actor);
        JsonObject team = resolve(actor, external, external != null);
        if ("team.info".equals(action)) return info(player, team, external);
        String teamId = team.get("id").getAsString();
        String source = team.get("source").getAsString();
        boolean standalone = external == null;
        switch (action) {
            case "team.create":
                require(standalone, "external_team_readonly");
                require("SOLO".equals(source), "already_in_team");
                ensureRosterIdle(teamId, player);
                return create(actor, input.has("name") ? teamName(input) : null);
            case "team.accept":
            case "team.decline":
                require(standalone, "external_team_readonly");
                return answerInvite(actor, input, team, "team.accept".equals(action));
            case "team.select":
            case "team.recipient":
                leader(team, player);
                ensureRosterIdle(teamId, player);
                return nominate(team, input, "team.select".equals(action) ? "SUBMITTER" : "RECIPIENT");
            default:
                break;
        }
        require(!"SOLO".equals(source), "not_in_team");
        if ("team.rename".equals(action)) {
            leader(team, player);
            ensureRosterIdle(teamId, player);
            String name = teamName(input);
            rename(player, teamId, name);
            return info(player, resolve(actor, external, false), external);
        }
        require(standalone, "external_team_readonly");
        if (!"team.invite".equals(action)) ensureRosterIdle(teamId, player);
        switch (action) {
            case "team.invite":
                leader(team, player);
                return invite(actor, team, target(input));
            case "team.kick":
                leader(team, player);
                String kicked = target(input);
                require(!kicked.equals(player), "leader_cannot_leave");
                require(member(team, kicked) != null, "not_in_team");
                remove(teamId, kicked, "KICK");
                break;
            case "team.leave":
                if (team.getAsJsonArray("members").size() == 1) return disband(actor, teamId);
                require(!team.get("leader").getAsString().equals(player), "leader_cannot_leave");
                remove(teamId, player, "LEAVE");
                break;
            case "team.transfer":
                leader(team, player);
                transfer(team, player, target(input));
                break;
            case "team.disband":
                leader(team, player);
                return disband(actor, teamId);
            default:
                throw new Rejection("unknown_action");
        }
        return info(player, resolve(actor, null, false), null);
    }

    void remember(Actor actor) throws SQLException {
        if (actor.player) observe(actor.id.toString(), actor.name);
    }

    private void observe(String id, String name) throws SQLException {
        require(!name.isEmpty() && name.length() <= 64 && name.chars().noneMatch(Character::isISOControl),
                "invalid_player");
        long now = clock.millis();
        Long recent = sql.first("SELECT last_seen FROM players WHERE uuid = ? AND name = ?", row -> row.getLong(1), id, name);
        if (recent != null && now - recent < 60000) return;
        int updated = sql.update("UPDATE players SET name = ?, name_key = ?, last_seen = ? WHERE uuid = ?",
                name, lower(name), now, id);
        if (updated == 0) sql.update("INSERT INTO players(uuid,name,name_key,last_seen) VALUES (?,?,?,?)",
                id, name, lower(name), now);
    }

    String target(JsonObject input) throws SQLException {
        String target = text(input, "player", "", 64);
        String found = sql.first("SELECT uuid FROM players WHERE uuid = ? OR name_key = ?"
                        + " ORDER BY last_seen DESC, uuid LIMIT 1", row -> row.getString(1), lower(target), lower(target));
        require(found != null, "player_not_found");
        return found;
    }

    static boolean unavailable(JsonObject external) {
        return external != null && "UNAVAILABLE".equals(text(external, "source", "", 12));
    }

    JsonObject resolve(Actor actor, JsonObject external, boolean sync) throws SQLException {
        require(!unavailable(external), "team_provider_unavailable");
        if (external != null) {
            if ("SOLO".equals(text(external, "source", "", 12))) return solo(actor);
            JsonObject team = normalizeExternal(actor, external);
            if (sync) syncExternal(team);
            String id = team.get("id").getAsString();
            String override = sql.first("SELECT name FROM teams WHERE id = ? AND source = 'SKYBLOCK' "
                    + "AND name_key NOT LIKE '@%'", row -> row.getString(1), id);
            if (override != null) team.addProperty("name", override);
            return team;
        }
        if (!actor.player) return solo(actor);
        String teamId = localTeam(actor.id.toString());
        if (teamId == null) return solo(actor);
        return localSnapshot(teamId);
    }

    private String localTeam(String player) throws SQLException {
        return sql.first("SELECT tm.team_id FROM team_members tm JOIN teams t ON t.id = tm.team_id "
                        + "WHERE tm.player_uuid = ? AND t.source = 'STANDALONE' LIMIT 1", row -> row.getString(1), player);
    }

    private JsonObject localSnapshot(String id) throws SQLException {
        JsonObject team = sql.first("SELECT id,name,leader,source,revision FROM teams WHERE id = ?",
                row -> team(row.getString("id"), row.getString("name"), row.getString("leader"),
                        row.getString("source"), row.getLong("revision")), id);
        require(team != null, "team_not_found");
        JsonArray members = new JsonArray();
        List<JsonObject> rows = sql.select("SELECT tm.player_uuid,COALESCE(p.name,tm.player_uuid),tm.role,tm.joined_at "
                        + "FROM team_members tm LEFT JOIN players p ON p.uuid = tm.player_uuid "
                        + "WHERE tm.team_id = ? ORDER BY tm.player_uuid", row -> member(row.getString(1), row.getString(2),
                        row.getString(3), row.getLong(4)), id);
        for (JsonObject member : rows) members.add(member);
        team.add("members", members);
        return team;
    }

    private JsonObject normalizeExternal(Actor actor, JsonObject external) {
        require("SKYBLOCK".equals(text(external, "source", "", 12)), "invalid_team_source");
        String id = uuid(text(external, "id", "", 36));
        String owner = uuid(text(external, "leader", "", 36));
        String name = text(external, "name", "", 64);
        require(!name.isEmpty() && name.chars().noneMatch(Character::isISOControl), "invalid_team");
        long revision = number(external, "revision", 0, Long.MIN_VALUE, Long.MAX_VALUE);
        JsonObject result = team(id, name, owner, "SKYBLOCK", revision);
        JsonArray incoming = array(external, "members");
        require(incoming.size() > 0 && incoming.size() <= MAX_MEMBERS, "invalid_team_members");
        List<JsonObject> sorted = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonElement element : incoming) {
            JsonObject member = object(element, "member");
            String player = uuid(text(member, "id", "", 36));
            require(seen.add(player), "invalid_team_members");
            String role = choice(member, "role", "MEMBER", "LEADER", "MEMBER", "TRUST");
            require(owner.equals(player) == "LEADER".equals(role), "invalid_team_members");
            sorted.add(member(player, text(member, "name", player, 64), role,
                    number(member, "joinedAt", 0, 0, 253402300799999L)));
        }
        require(seen.contains(owner) && seen.contains(actor.id.toString()), "invalid_team_members");
        sorted.sort((a, b) -> a.get("id").getAsString().compareTo(b.get("id").getAsString()));
        JsonArray members = new JsonArray();
        for (JsonObject member : sorted) members.add(member);
        result.add("members", members);
        return result;
    }

    private void syncExternal(JsonObject team) throws SQLException {
        String id = team.get("id").getAsString();
        String leader = team.get("leader").getAsString();
        String name = team.get("name").getAsString();
        long revision = team.get("revision").getAsLong();
        String[] before = sql.first("SELECT source,leader FROM teams WHERE id = ?",
                row -> new String[]{row.getString(1), row.getString(2)}, id);
        require(before == null || "SKYBLOCK".equals(before[0]), "invalid_team");
        if (before == null) {
            sql.update("INSERT INTO teams(id,name,name_key,leader,source,revision,created_at) VALUES (?,?,?,?,?,?,?)",
                    id, name, "@" + id, leader, "SKYBLOCK", revision, clock.millis());
        } else {
            sql.update("UPDATE teams SET leader = ?, revision = ? WHERE id = ? AND (leader <> ? OR revision <> ?)",
                    leader, revision, id, leader, revision);
            if (!leader.equals(before[1])) sql.update("DELETE FROM team_nominations WHERE team_id = ?", id);
        }
        Map<String, FormerMember> previous = new HashMap<>();
        for (FormerMember individual : sql.select("SELECT player_uuid,role,joined_at FROM team_members WHERE team_id = ?",
                row -> new FormerMember(row.getString(1), row.getString(2), row.getLong(3)), id)) {
            previous.put(individual.id, individual);
        }
        for (String player : previous.keySet()) {
            if (member(team, player) == null) {
                history(id, player, "SYNC_LEAVE", "");
                sql.update("DELETE FROM team_members WHERE team_id = ? AND player_uuid = ?", id, player);
                sql.update("DELETE FROM team_nominations WHERE team_id = ? AND player_uuid = ?", id, player);
            }
        }
        for (JsonElement element : team.getAsJsonArray("members")) {
            JsonObject member = element.getAsJsonObject();
            String player = member.get("id").getAsString();
            String role = member.get("role").getAsString();
            long joined = member.get("joinedAt").getAsLong();
            FormerMember individual = previous.get(player);
            if (individual != null) {
                if (!individual.role.equals(role) || individual.joinedAt != joined) {
                    sql.update("UPDATE team_members SET role = ?, joined_at = ? WHERE team_id = ? AND player_uuid = ?",
                            role, joined, id, player);
                    history(id, player, "SYNC_UPDATE", role);
                }
            } else {
                insertMember(id, player, role, joined, before == null ? "SYNC_BASELINE" : "JOIN");
                if (before != null) lockNewMember(id, player);
            }
        }
    }

    private static final class FormerMember {
        final String id;
        final String role;
        final long joinedAt;

        FormerMember(String id, String role, long joinedAt) {
            this.id = id;
            this.role = role;
            this.joinedAt = joinedAt;
        }
    }

    static JsonObject solo(Actor actor) {
        String uuid = actor.id.toString();
        String id = UUID.nameUUIDFromBytes(("teamevents:solo:" + uuid).getBytes(StandardCharsets.UTF_8)).toString();
        JsonObject team = team(id, actor.name, uuid, "SOLO", 0L);
        JsonArray members = new JsonArray();
        members.add(member(uuid, actor.name, "LEADER", 0));
        team.add("members", members);
        return team;
    }

    static JsonObject member(JsonObject team, String player) {
        for (JsonElement element : team.getAsJsonArray("members")) {
            JsonObject member = element.getAsJsonObject();
            if (player.equals(member.get("id").getAsString())) return member;
        }
        return null;
    }

    private static JsonObject team(String id, String name, String leader, String source, long revision) {
        JsonObject team = new JsonObject();
        team.addProperty("id", id);
        team.addProperty("name", name);
        team.addProperty("leader", leader);
        team.addProperty("source", source);
        team.addProperty("revision", revision);
        return team;
    }

    private static JsonObject member(String player, String name, String role, long joined) {
        JsonObject member = new JsonObject();
        member.addProperty("id", player);
        member.addProperty("name", name);
        member.addProperty("role", role);
        member.addProperty("joinedAt", joined);
        return member;
    }

    static JsonObject teamSummary(JsonObject team, int maxMembers) {
        JsonObject preview = new JsonObject();
        for (String key : new String[]{"id", "name", "leader", "source", "revision"}) {
            preview.add(key, team.get(key));
        }
        JsonArray members = team.getAsJsonArray("members");
        JsonObject leader = member(team, team.get("leader").getAsString());
        if (leader != null && !leader.get("id").equals(leader.get("name"))) preview.add("leaderName", leader.get("name"));
        preview.addProperty("memberCount", members.size());
        if (maxMembers > 0) {
            JsonArray small = new JsonArray();
            for (int i = 0; i < Math.min(maxMembers, members.size()); i++) small.add(members.get(i));
            preview.add("members", small);
        }
        return preview;
    }

    static boolean sameRoster(JsonObject a, JsonObject b) {
        if (!a.get("id").equals(b.get("id")) || !a.get("source").equals(b.get("source"))
                || !a.get("leader").equals(b.get("leader"))
                || a.get("revision").getAsLong() != b.get("revision").getAsLong()) return false;
        JsonArray before = a.getAsJsonArray("members");
        if (before.size() != b.getAsJsonArray("members").size()) return false;
        for (JsonElement element : before) {
            JsonObject member = element.getAsJsonObject();
            JsonObject fresh = member(b, member.get("id").getAsString());
            if (fresh == null || !fresh.get("role").equals(member.get("role"))
                    || fresh.get("joinedAt").getAsLong() != member.get("joinedAt").getAsLong()) return false;
        }
        return true;
    }

    private JsonObject info(String player, JsonObject team, JsonObject external) throws SQLException {
        JsonObject out = result(true, "ok");
        out.add("team", team);
        out.addProperty("viewerId", player);
        out.addProperty("localMembership", external == null);
        JsonArray invites = new JsonArray();
        JsonArray history = new JsonArray();
        if (external == null) {
            for (JsonObject invite : sql.select("SELECT t.id,t.name,COALESCE(p.name,i.inviter),l.name FROM team_invites i "
                    + "JOIN teams t ON t.id = i.team_id LEFT JOIN players p ON p.uuid = i.inviter "
                    + "LEFT JOIN players l ON l.uuid = t.leader "
                    + "WHERE i.player_uuid = ? AND i.expires_at > ? ORDER BY i.expires_at DESC LIMIT 25", Teams::inviteRow,
                    player, clock.millis())) invites.add(invite);
        }
        if (!"SOLO".equals(team.get("source").getAsString())) {
            for (JsonObject entry : sql.select("SELECT player_uuid,action,details,changed_at FROM team_member_history "
                    + "WHERE team_id = ? ORDER BY changed_at DESC,id DESC LIMIT 20", Teams::changeRow,
                    team.get("id").getAsString())) history.add(entry);
        }
        out.add("invites", invites);
        out.add("history", history);
        out.add("choices", external == null ? new JsonArray() : array(external, "choices"));
        return out;
    }

    private static JsonObject inviteRow(ResultSet row) throws SQLException {
        JsonObject out = new JsonObject();
        out.addProperty("id", row.getString(1));
        out.addProperty("teamId", row.getString(1));
        out.addProperty("name", row.getString(2));
        out.addProperty("inviter", row.getString(3));
        out.addProperty("leaderName", row.getString(4));
        return out;
    }

    private static JsonObject changeRow(ResultSet row) throws SQLException {
        JsonObject out = new JsonObject();
        out.addProperty("playerId", row.getString(1));
        out.addProperty("action", row.getString(2));
        out.addProperty("details", row.getString(3));
        out.addProperty("at", row.getLong(4));
        return out;
    }

    private static void leader(JsonObject team, String player) {
        require(player.equals(team.get("leader").getAsString()), "leader_required");
    }

    private static String teamName(JsonObject input) {
        String name = text(input, "name", "", 48).trim();
        require(!name.isEmpty() && name.charAt(0) != '@' && name.indexOf('§') < 0
                && name.chars().noneMatch(Character::isISOControl), "invalid_name");
        return name;
    }

    static String lower(String value) {
        return value.toLowerCase(Locale.ROOT);
    }

    private void uniqueName(String name, String team) throws SQLException {
        require(sql.scalar("SELECT COUNT(*) FROM teams WHERE name_key = ? AND id <> ?", lower(name), team) == 0,
                "team_name_taken");
    }

    private JsonObject create(Actor actor, String name) throws SQLException {
        String player = actor.id.toString();
        String id = UUID.randomUUID().toString();
        String key;
        if (name == null) {
            String prefix = "Команда игрока ";
            name = prefix + actor.name.substring(0, Math.min(actor.name.length(), 64 - prefix.length()));
            key = "@" + id;
        } else {
            uniqueName(name, id);
            key = lower(name);
        }
        sql.update("INSERT INTO teams(id,name,name_key,leader,source,revision,created_at) VALUES (?,?,?,?,?,?,?)",
                id, name, key, player, "STANDALONE", 1, clock.millis());
        insertMember(id, player, "LEADER", clock.millis());
        return info(player, localSnapshot(id), null);
    }

    private void rename(String player, String id, String name) throws SQLException {
        uniqueName(name, id);
        sql.update("UPDATE teams SET name = ?, name_key = ? WHERE id = ?", name, lower(name), id);
        history(id, player, "RENAME", name);
    }

    private JsonObject invite(Actor actor, JsonObject team, String target) throws SQLException {
        require(localTeam(target) == null, "already_in_team");
        require(team.getAsJsonArray("members").size() < MAX_MEMBERS, "team_full");
        String id = team.get("id").getAsString();
        String inviter = actor.id.toString();
        long now = clock.millis();
        Long previous = sql.first("SELECT sent_at FROM team_invite_cooldowns WHERE inviter = ? AND player_uuid = ?",
                row -> row.getLong(1), inviter, target);
        Long lastSend = sql.first("SELECT sent_at FROM team_invite_cooldowns WHERE inviter = ? ORDER BY sent_at DESC LIMIT 1",
                row -> row.getLong(1), inviter);
        long wait = Math.max(previous == null ? 0 : previous + REINVITE_DELAY - now,
                lastSend == null ? 0 : lastSend + SEND_DELAY - now);
        if (wait > 0) {
            JsonObject out = result(false, "invite_cooldown");
            out.addProperty("seconds", (wait + 999) / 1000);
            return out;
        }
        sql.update("DELETE FROM team_invites WHERE expires_at <= ?", now);
        require(sql.scalar("SELECT COUNT(*) FROM team_invites WHERE team_id = ? AND player_uuid <> ?", id, target)
                < MAX_MEMBERS, "too_many_invites");
        sql.update("DELETE FROM team_invites WHERE team_id = ? AND player_uuid = ?", id, target);
        sql.update("INSERT INTO team_invites(team_id,player_uuid,inviter,expires_at) VALUES (?,?,?,?)",
                id, target, inviter, now + INVITE_TTL);
        sql.update("DELETE FROM team_invite_cooldowns WHERE sent_at <= ?", now - REINVITE_DELAY);
        sql.update("INSERT INTO team_invite_cooldowns(inviter,player_uuid,sent_at) VALUES (?,?,?)", inviter, target, now);
        JsonObject out = result(true, "invited");
        out.add("team", team);
        out.addProperty("recipientId", target);
        return out;
    }

    private JsonObject answerInvite(Actor actor, JsonObject input, JsonObject team, boolean accept) throws SQLException {
        String idOrName = text(input, "teamId", "", 64);
        String player = actor.id.toString();
        String invited = sql.first("SELECT t.id FROM teams t JOIN team_invites i ON i.team_id = t.id "
                        + "WHERE (t.id = ? OR t.name_key = ?) AND i.player_uuid = ? AND i.expires_at > ? "
                        + "ORDER BY i.expires_at DESC LIMIT 1", row -> row.getString(1), lower(idOrName), lower(idOrName),
                player, clock.millis());
        require(invited != null, "invite_not_found");
        if (accept) {
            require("SOLO".equals(team.get("source").getAsString()), "already_in_team");
            ensureRosterIdle(invited, player);
            require(sql.scalar("SELECT COUNT(*) FROM team_members WHERE team_id = ?", invited) < MAX_MEMBERS, "team_full");
            insertMember(invited, player, "MEMBER", clock.millis());
            lockNewMember(invited, player);
            bump(invited);
            team = localSnapshot(invited);
            sql.update("DELETE FROM team_invites WHERE player_uuid = ?", player);
        } else {
            sql.update("DELETE FROM team_invites WHERE team_id = ? AND player_uuid = ?", invited, player);
        }
        return info(player, team, null);
    }

    private void lockNewMember(String team, String player) throws SQLException {
        long now = clock.millis();
        List<String[]> locks = sql.select("SELECT l.challenge_id,l.period_key,l.submission_id,c.configuration FROM team_locks l "
                        + "JOIN challenge_periods p ON p.challenge_id = l.challenge_id AND p.period_key = l.period_key "
                        + "JOIN challenges c ON c.id = l.challenge_id WHERE l.team_id = ? AND p.starts_at <= ? "
                        + "AND (p.ends_at = 0 OR p.ends_at > ?) AND c.deleted = 0",
                row -> new String[]{row.getString(1), row.getString(2), row.getString(3), row.getString(4)}, team, now, now);
        for (String[] lock : locks) {
            if (!parse(lock[3]).get("lockNewMembers").getAsBoolean()) continue;
            if (sql.scalar("SELECT COUNT(*) FROM participant_locks WHERE challenge_id = ? AND period_key = ? AND player_uuid = ?",
                    lock[0], lock[1], player) > 0) continue;
            sql.update("INSERT INTO participant_locks(challenge_id,period_key,player_uuid,submission_id) VALUES (?,?,?,?)",
                    lock[0], lock[1], player, lock[2]);
        }
    }

    private void insertMember(String team, String player, String role, long joined) throws SQLException {
        insertMember(team, player, role, joined, "JOIN");
    }

    private void insertMember(String team, String player, String role, long joined, String action) throws SQLException {
        sql.update("INSERT INTO team_members(team_id,player_uuid,role,joined_at) VALUES (?,?,?,?)", team, player, role, joined);
        history(team, player, action, role);
    }

    private void ensureRosterIdle(String team, String player) throws SQLException {
        require(sql.first("SELECT 1 FROM submission_roster_guards WHERE team_id = ? OR player_uuid = ? LIMIT 1",
                row -> row.getInt(1), team, player) == null, "submission_busy");
    }

    boolean rosterChangedSince(String team, long cutoff) throws SQLException {
        return sql.first("SELECT 1 FROM team_member_history WHERE team_id = ? AND changed_at > ? "
                + "AND action IN ('JOIN','LEAVE','KICK','TRANSFER','DISBAND','SYNC_LEAVE','SYNC_UPDATE') LIMIT 1",
                row -> row.getInt(1), team, cutoff) != null;
    }

    private void remove(String team, String player, String action) throws SQLException {
        sql.update("DELETE FROM team_members WHERE team_id = ? AND player_uuid = ?", team, player);
        sql.update("DELETE FROM team_nominations WHERE team_id = ? AND player_uuid = ?", team, player);
        history(team, player, action, "");
        bump(team);
    }

    private void transfer(JsonObject team, String player, String target) throws SQLException {
        require(!target.equals(player) && member(team, target) != null, "invalid_leader");
        String id = team.get("id").getAsString();
        sql.update("UPDATE teams SET leader = ?, revision = revision + 1 WHERE id = ?", target, id);
        sql.update("UPDATE team_members SET role = 'MEMBER' WHERE team_id = ? AND player_uuid = ?", id, player);
        sql.update("UPDATE team_members SET role = 'LEADER' WHERE team_id = ? AND player_uuid = ?", id, target);
        sql.update("DELETE FROM team_nominations WHERE team_id = ?", id);
        history(id, target, "TRANSFER", player);
    }

    private JsonObject disband(Actor actor, String id) throws SQLException {
        for (String member : sql.select("SELECT player_uuid FROM team_members WHERE team_id = ?",
                row -> row.getString(1), id)) history(id, member, "DISBAND", "");
        sql.update("DELETE FROM team_nominations WHERE team_id = ?", id);
        sql.update("DELETE FROM team_invites WHERE team_id = ?", id);
        sql.update("DELETE FROM team_members WHERE team_id = ?", id);
        sql.update("DELETE FROM teams WHERE id = ?", id);
        return info(actor.id.toString(), solo(actor), null);
    }

    private JsonObject nominate(JsonObject team, JsonObject input, String kind) throws SQLException {
        String id = id(input, "id");
        require(sql.scalar("SELECT COUNT(*) FROM challenges WHERE id = ? AND deleted = 0", id) > 0, "challenge_not_found");
        String candidate = text(input, "player", "", 64);
        String player = null;
        for (JsonElement element : team.getAsJsonArray("members")) {
            JsonObject member = element.getAsJsonObject();
            String memberId = member.get("id").getAsString();
            if (candidate.equalsIgnoreCase(memberId)) {
                player = memberId;
                break;
            }
            if (candidate.equalsIgnoreCase(member.get("name").getAsString())) {
                require(player == null, "ambiguous_player");
                player = memberId;
            }
        }
        require(player != null, "not_in_team");
        String teamId = team.get("id").getAsString();
        sql.update("DELETE FROM team_nominations WHERE team_id = ? AND challenge_id = ? AND kind = ?", teamId, id, kind);
        sql.update("INSERT INTO team_nominations(team_id,challenge_id,kind,player_uuid) VALUES (?,?,?,?)", teamId, id, kind, player);
        JsonObject out = result(true, "nominated");
        out.add("team", team);
        return out;
    }

    String nominated(String team, String challenge, String kind) throws SQLException {
        return sql.first("SELECT player_uuid FROM team_nominations WHERE team_id = ? AND challenge_id = ? AND kind = ?",
                row -> row.getString(1), team, challenge, kind);
    }

    private void history(String team, String player, String action, String details) throws SQLException {
        sql.update("INSERT INTO team_member_history(team_id,player_uuid,action,details,changed_at) VALUES (?,?,?,?,?)",
                team, player, action, details, clock.millis());
    }

    private void bump(String id) throws SQLException {
        sql.update("UPDATE teams SET revision = revision + 1 WHERE id = ?", id);
    }
}




