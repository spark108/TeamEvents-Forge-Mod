package ru.spark108.teamevents.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import static java.time.DayOfWeek.MONDAY;
import static ru.spark108.teamevents.core.Json.*;

public final class ChallengeRules {
    private ChallengeRules() {}

    public static JsonObject validate(JsonObject raw, long revision) {
        JsonObject challenge = new JsonObject();
        String id = id(raw, "id");
        challenge.addProperty("id", id);
        String title = text(raw, "title", id, 100).trim();
        require(!title.isEmpty(), "invalid_title");
        challenge.addProperty("title", title);
        challenge.addProperty("description", text(raw, "description", "", 2000));
        challenge.addProperty("rules", text(raw, "rules", "", 2000));
        challenge.addProperty("icon", item(raw, "icon", "minecraft:paper"));
        challenge.addProperty("iconMetadata", number(raw, "iconMetadata", 0, 0, Short.MAX_VALUE));
        challenge.addProperty("category", text(raw, "category", "", 48));
        challenge.addProperty("type", choice(raw, "type", "INDIVIDUAL", "INDIVIDUAL", "TEAM"));
        String period = choice(raw, "period", "SINGLE", "SINGLE", "DAILY", "WEEKLY", "MONTHLY", "INTERVAL");
        challenge.addProperty("period", period);
        long open = number(raw, "openAt", 0, 0, 253402300799999L);
        long close = number(raw, "closeAt", 0, 0, 253402300799999L);
        require(close == 0 || close > open, "invalid_schedule");
        long seconds = number(raw, "intervalSeconds", 0, 0, 315576000);
        require(!"INTERVAL".equals(period) || seconds > 0, "invalid_intervalSeconds");
        challenge.addProperty("openAt", open);
        challenge.addProperty("closeAt", close);
        challenge.addProperty("intervalStart", number(raw, "intervalStart", open, 0, 253402300799999L));
        challenge.addProperty("intervalSeconds", seconds);
        challenge.addProperty("places", number(raw, "places", 0, 0, 1000000));
        long minimum = number(raw, "minimumMembers", 1, 1, 128);
        challenge.addProperty("minimumMembers", minimum);
        challenge.addProperty("maximumMembers", number(raw, "maximumMembers", 128, minimum, 128));
        challenge.addProperty("allowSolo", flag(raw, "allowSolo", true));
        challenge.addProperty("stableRoster", flag(raw, "stableRoster", false));
        challenge.addProperty("lockNewMembers", flag(raw, "lockNewMembers", false));
        challenge.addProperty("minMembershipSeconds", number(raw, "minMembershipSeconds", 0, 0, 315576000));
        String permission = text(raw, "permission", "", 96);
        require(permission.matches("[a-zA-Z0-9_.-]*"), "invalid_permission");
        challenge.addProperty("permission", permission);
        challenge.addProperty("status", choice(raw, "status", "DRAFT", "DRAFT", "ACTIVE", "PAUSED", "DISABLED"));
        challenge.addProperty("visible", flag(raw, "visible", true));
        challenge.addProperty("priority", number(raw, "priority", 0, -1000000, 1000000));
        challenge.addProperty("revision", revision);
        challenge.addProperty("submitter", choice(raw, "submitter", "ANY_MEMBER", "ANY_MEMBER", "LEADER_ONLY", "LEADER_SELECTED"));
        challenge.addProperty("recipient", choice(raw, "recipient", "SUBMITTER", "SUBMITTER", "LEADER", "ALL_MEMBERS", "MEMBERS_EXCEPT_SUBMITTER", "LEADER_CHOICE"));
        challenge.addProperty("split", flag(raw, "split", false));
        JsonArray conditions = new JsonArray();
        addConditions(array(raw, "conditions"), conditions, false);
        require(!"ACTIVE".equals(challenge.get("status").getAsString()) || conditions.size() > 0, "missing_conditions");
        challenge.add("conditions", conditions);
        JsonArray rewards = new JsonArray();
        JsonArray inputRewards = array(raw, "rewards");
        require(inputRewards.size() <= 32, "invalid_rewards");
        for (JsonElement element : inputRewards) {
            JsonObject reward = reward(object(element, "reward"));
            for (JsonElement stored : rewards) {
                JsonObject existing = stored.getAsJsonObject();
                require(!conflictingRewards(existing, reward), "conflicting_reward_range");
            }
            rewards.add(reward);
        }
        challenge.add("rewards", rewards);
        require(challenge.toString().getBytes(StandardCharsets.UTF_8).length <= 16000, "challenge_too_large");
        return challenge;
    }

    private static void addConditions(JsonArray input, JsonArray output, boolean nested) {
        require(input.size() <= 32, "invalid_conditions");
        for (JsonElement element : input) {
            JsonObject raw = object(element, "condition");
            String type = choice(raw, "type", "ITEM", "ITEM", "MULTIPLE_ITEMS");
            if ("MULTIPLE_ITEMS".equals(type)) {
                require(!nested, "invalid_conditions");
                JsonArray items = array(raw, "items");
                require(items.size() > 0, "invalid_conditions");
                addConditions(items, output, true);
                continue;
            }
            JsonObject condition = new JsonObject();
            condition.addProperty("type", "ITEM");
            condition.addProperty("item", item(raw, "item", ""));
            condition.addProperty("count", number(raw, "count", 1, 1, 2304));
            condition.addProperty("metadata", number(raw, "metadata", -1, -1, 32767));
            condition.addProperty("damage", number(raw, "damage", -1, -1, 32767));
            condition.addProperty("nbt", text(raw, "nbt", "", 4096));
            condition.addProperty("exactNbt", flag(raw, "exactNbt", false));
            condition.addProperty("consume", flag(raw, "consume", true));
            boolean uniqueCertificate = flag(raw, "uniqueCertificate", false);
            require(!uniqueCertificate || ("teamevents:certificate".equals(condition.get("item").getAsString())
                    && condition.get("consume").getAsBoolean()), "invalid_uniqueCertificate");
            condition.addProperty("uniqueCertificate", uniqueCertificate);
            output.add(condition);
            require(output.size() <= 32, "invalid_conditions");
        }
    }

    private static boolean conflictingRewards(JsonObject a, JsonObject b) {
        long aStart = a.get("first").getAsLong();
        long bStart = b.get("first").getAsLong();
        if (aStart == 0 ^ bStart == 0) return false;
        if (a.get("last").getAsLong() < bStart || b.get("last").getAsLong() < aStart) return false;
        for (String key : new String[]{"type", "item", "metadata", "nbt", "currency", "command"}) {
            if (!java.util.Objects.equals(a.get(key), b.get(key))) return false;
        }
        return true;
    }

    private static JsonObject reward(JsonObject raw) {
        JsonObject reward = new JsonObject();
        String type = choice(raw, "type", "ITEM", "COMMAND", "ITEM", "CURRENCY", "POINTS", "EXPERIENCE");
        reward.addProperty("type", type);
        long first = number(raw, "first", 0, 0, 1000000);
        long last = number(raw, "last", first, first, 1000000);
        require(first != 0 || last == 0, "invalid_reward_range");
        reward.addProperty("first", first);
        reward.addProperty("last", last);
        reward.addProperty("amount", number(raw, "amount", 1, 1, "ITEM".equals(type) ? 2304 : 100000000));
        switch (type) {
            case "ITEM":
                reward.addProperty("item", item(raw, "item", ""));
                reward.addProperty("metadata", number(raw, "metadata", 0, 0, 32767));
                reward.addProperty("nbt", text(raw, "nbt", "", 4096));
                break;
            case "CURRENCY":
                String currency = text(raw, "currency", "", 32);
                require(currency.matches("[a-zA-Z0-9_.-]{1,32}"), "invalid_currency");
                reward.addProperty("currency", currency);
                break;
            case "COMMAND":
                String command = text(raw, "command", "", 512).trim();
                require(!command.isEmpty() && command.chars().noneMatch(Character::isISOControl), "invalid_command");
                reward.addProperty("command", command);
                break;
            default:
                break;
        }
        return reward;
    }

    private static String item(JsonObject raw, String key, String fallback) {
        String item = text(raw, key, fallback, 128);
        require(item.matches("[a-zA-Z0-9_.-]+:[a-zA-Z0-9_./-]+"), "invalid_" + key);
        return item;
    }

    public static Period period(JsonObject challenge, Instant now, ZoneId zone) {
        String type = challenge.get("period").getAsString();
        if ("SINGLE".equals(type)) return new Period("single", 0, 0);
        if ("INTERVAL".equals(type)) {
            long anchor = challenge.get("intervalStart").getAsLong();
            long duration = challenge.get("intervalSeconds").getAsLong() * 1000;
            long number = Math.floorDiv(now.toEpochMilli() - anchor, duration);
            long start = anchor + number * duration;
            return new Period("interval:" + number, start, start + duration);
        }
        ZonedDateTime date = now.atZone(zone);
        LocalDate start = date.toLocalDate();
        LocalDate end;
        switch (type) {
            case "DAILY":
                end = start.plusDays(1);
                break;
            case "WEEKLY":
                start = start.with(TemporalAdjusters.previousOrSame(MONDAY));
                end = start.plusWeeks(1);
                break;
            case "MONTHLY":
                start = start.withDayOfMonth(1);
                end = start.plusMonths(1);
                break;
            default:
                throw new IllegalStateException("Unknown period type");
        }
        return new Period(type.toLowerCase(java.util.Locale.ROOT) + ":" + start,
                start.atStartOfDay(zone).toInstant().toEpochMilli(), end.atStartOfDay(zone).toInstant().toEpochMilli());
    }

    public static String status(JsonObject challenge, Period period, long now, long occupied) {
        long closes = challenge.get("closeAt").getAsLong();
        if (closes > 0 && now >= closes) return "FINISHED";
        String status = challenge.get("status").getAsString();
        if (!"ACTIVE".equals(status)) return status;
        long starts = challenge.get("openAt").getAsLong();
        if ("INTERVAL".equals(challenge.get("period").getAsString())) {
            starts = Math.max(starts, challenge.get("intervalStart").getAsLong());
        }
        if (now < starts) return "SCHEDULED";
        long limit = challenge.get("places").getAsLong();
        return limit != 0 && occupied >= limit ? "FULL" : "ACTIVE";
    }

    public static boolean matchesPlace(JsonObject reward, long place) {
        long first = reward.get("first").getAsLong();
        return first == 0 || place >= first && place <= reward.get("last").getAsLong();
    }

    public static long rankedPlaces(JsonObject challenge) {
        long limit = challenge.get("places").getAsLong();
        if (limit > 0) return limit;
        long last = 0;
        for (JsonElement reward : challenge.getAsJsonArray("rewards")) {
            last = Math.max(last, reward.getAsJsonObject().get("last").getAsLong());
        }
        return last;
    }

    public static final class Period {
        public final String key;
        public final long starts;
        public final long ends;

        Period(String key, long starts, long ends) {
            this.key = key;
            this.starts = starts;
            this.ends = ends;
        }
    }
}

