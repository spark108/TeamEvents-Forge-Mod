package ru.spark108.teamevents.network;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Wire numbers remain stable when routes are added or moved. */
public enum Route {
    LIST(1, "list", false, "page:size:query:filter:category:teamId"),
    INFO(2, "info", false, "id:teamId"),
    SUBMIT(3, "submit", true, "id:teamId"),
    TOP(4, "top", false, "id:period:metric:scope:page:size"),
    HISTORY(5, "history", false, "page:size"),
    REWARDS(6, "rewards", false, "page:size"),
    CLAIM(7, "reward.claim", true, "id"),
    HISTORY_DETAILS(8, "history.details", false, "submissionId"),
    CHALLENGE_STANDINGS(9, "challenge.standings", false, "id:offset:size"),
    TEAM(10, "team.info", false, "teamId"),
    CREATE_TEAM(11, "team.create", true, "name"),
    INVITE(12, "team.invite", true, "player:onlineOnly"),
    ACCEPT(13, "team.accept", true, "teamId"),
    DECLINE(14, "team.decline", true, "teamId"),
    LEAVE(15, "team.leave", true, ""),
    KICK(16, "team.kick", true, "player"),
    RENAME(17, "team.rename", true, "name:teamId"),
    TRANSFER(18, "team.transfer", true, "player"),
    SELECT(19, "team.select", true, "id:player:teamId"),
    RECIPIENT(20, "team.recipient", true, "id:player:teamId"),
    DISBAND(21, "team.disband", true, "confirm"),
    ADMIN_LIST(30, "admin.list", false, "page:size:query:filter:category"),
    ADMIN_GET(31, "admin.get", false, "id"),
    ADMIN_SAVE(32, "admin.save", true, "challenge:revision"),
    ADMIN_CLONE(33, "admin.clone", true, "id:newId"),
    ADMIN_STATE(34, "admin.state", true, "id:state:revision"),
    ADMIN_DELETE(35, "admin.delete", true, "id:confirm"),
    ADMIN_RESET(36, "admin.reset", true, "id:confirm"),
    ADMIN_RESULTS(37, "admin.results", false, "id:period:page:size"),
    ADMIN_INSPECT(38, "admin.inspect", false, "player:page:size"),
    ADMIN_DISQUALIFY(39, "admin.disqualify", true, "submissionId:confirm"),
    ADMIN_OPERATIONS(40, "admin.operations", false, "page:size"),
    ADMIN_RESOLVE(41, "admin.operation.resolve", true, "operation:confirm"),
    ADMIN_AUDIT(42, "admin.audit", false, "page:size"),
    ADMIN_REWARD_INSPECT(43, "admin.reward.inspect", false, "id"),
    ADMIN_REWARD_RETRY(44, "admin.reward.retry", true, "id:confirm"),
    ADMIN_REWARD_CANCEL(45, "admin.reward.cancel", true, "id:confirm"),
    ADMIN_WIPE(46, "admin.wipe", true, "confirm"),
    ADMIN_BACKUP(47, "admin.backup", false, ""),
    ADMIN_IMPORT(48, "admin.import", true, "id"),
    ADMIN_EXPORT(49, "admin.export", false, "id"),
    ADMIN_CAPTURE(50, "admin.capture", false, "iconOnly"),
    ADMIN_CERTIFICATE(51, "admin.certificate", true, "id"),
    ADMIN_RELOAD(52, "admin.reload", true, ""),
    ADMIN_SYNC(53, "admin.sync", true, ""),
    ADMIN_REWARD_LIST(54, "admin.reward.list", false, "id:page:size:conflictsOnly"),
    ADMIN_REWARD_RESOLVE(55, "admin.reward.resolve", true, "id:confirm"),
    ADMIN_REWARD_ISSUE(56, "admin.reward.issue", true, "id:confirm"),
    UI_CLOSE(63, "ui.close", false, "");

    private static final Map<Integer, Route> BY_ID = new HashMap<>();

    static {
        for (Route route : values()) {
            if (BY_ID.put(route.wireId, route) != null) {
                throw new IllegalStateException("Duplicate TeamEvents route");
            }
        }
    }

    public final int wireId;
    public final String action;
    public final boolean changesState;
    private final String fields;

    Route(int wireId, String action, boolean changesState, String fields) {
        this.wireId = wireId;
        this.action = action;
        this.changesState = changesState;
        this.fields = ":" + fields + ":";
    }

    public static Route byId(int id) {
        return BY_ID.get(id);
    }

    boolean validate(JsonObject input, int pageLimit) {
        for (Map.Entry<String, JsonElement> field : input.entrySet()) {
            String name = field.getKey();
            JsonElement value = field.getValue();
            if (name.isEmpty() || name.length() > 20 || name.indexOf(':') >= 0 || !fields.contains(":" + name + ":")) {
                return false;
            }
            if ("challenge".equals(name)) {
                if (!value.isJsonObject()) return false;
                continue;
            }
            if (!value.isJsonPrimitive()) return false;
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if ("id".equals(name) && (this == CLAIM || this == ADMIN_REWARD_INSPECT
                    || this == ADMIN_REWARD_RETRY || this == ADMIN_REWARD_CANCEL
                    || this == ADMIN_REWARD_RESOLVE || this == ADMIN_REWARD_ISSUE)) {
                if (!number(primitive, 1, Long.MAX_VALUE)) return false;
                continue;
            }
            switch (name) {
                case "onlineOnly":
                case "conflictsOnly":
                case "iconOnly":
                    if (!primitive.isBoolean()) return false;
                    break;
                case "id":
                case "newId":
                    if (!string(primitive, 48) || !primitive.getAsString().matches("[a-z0-9_-]{1,48}")) return false;
                    break;
                case "page":
                    if (!number(primitive, 0, 100000)) return false;
                    break;
                case "offset":
                    if (!number(primitive, 0, Long.MAX_VALUE - 50)) return false;
                    break;
                case "size":
                    if (!number(primitive, 1, 1000)) return false;
                    if (primitive.getAsInt() > pageLimit) input.addProperty(name, pageLimit);
                    break;
                case "revision":
                    if (!number(primitive, -1, Long.MAX_VALUE)) return false;
                    break;
                case "teamId":
                case "operation":
                case "submissionId":
                    if (!string(primitive, 36) || !uuid(primitive.getAsString())) return false;
                    break;
                default:
                    if (!string(primitive, 120)) return false;
                    break;
            }
        }
        return true;
    }

    private static boolean string(JsonPrimitive value, int limit) {
        if (!value.isString()) return false;
        String text = value.getAsString();
        if (text.length() > limit) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) return false;
        }
        return true;
    }

    private static boolean number(JsonPrimitive value, long min, long max) {
        if (!value.isNumber()) return false;
        try {
            long parsed = Long.parseLong(value.getAsString());
            return min <= parsed && parsed <= max;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private static boolean uuid(String value) {
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
