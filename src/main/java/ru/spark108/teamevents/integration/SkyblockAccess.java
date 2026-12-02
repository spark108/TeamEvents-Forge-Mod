package ru.spark108.teamevents.integration;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.integration.IntegrationProviders.Island;
import ru.spark108.teamevents.integration.IntegrationProviders.Member;
import ru.spark108.teamevents.integration.IntegrationProviders.Role;
import ru.spark108.teamevents.integration.IntegrationProviders.SkyblockProvider;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Converts trusted island API data into server snapshots. */
public final class SkyblockAccess {
    private static final int MAX_ISLANDS = 64;
    private static final int MAX_ROSTER = 256;

    private final boolean enabled;
    private final boolean includeTrust;
    private final Supplier<SkyblockProvider> providers;

    public SkyblockAccess(boolean enabled, boolean includeTrust) {
        this(enabled, includeTrust, IntegrationProviders::skyblock);
    }

    SkyblockAccess(boolean enabled, boolean includeTrust, Supplier<SkyblockProvider> providers) {
        this.enabled = enabled;
        this.includeTrust = includeTrust;
        this.providers = providers;
    }

    public boolean enabled() { return enabled; }

    public List<JsonObject> lookup(UUID player) throws Exception {
        SkyblockProvider provider = providers.get();
        if (provider == null) { throw new IllegalStateException("Skyblock provider unavailable"); }
        List<Island> islands = provider.findIslands(player, includeTrust);
        if (islands == null || islands.size() > MAX_ISLANDS) {
            throw new IllegalArgumentException("Invalid island response");
        }

        List<JsonObject> teams = new ArrayList<>();
        Set<UUID> known = new HashSet<>();
        for (Island island : islands) {
            if (island == null || !known.add(island.id) || island.members.size() > MAX_ROSTER) {
                throw new IllegalArgumentException("Invalid island");
            }
            JsonObject team = snapshot(player, island);
            if (team != null) { teams.add(team); }
        }
        teams.sort(Comparator.comparing(team -> team.get("id").getAsString()));
        return teams;
    }

    private JsonObject snapshot(UUID actor, Island island) {
        List<Member> roster = new ArrayList<>(island.members);
        roster.sort(Comparator.comparing(member -> member.id));
        JsonArray members = new JsonArray();
        Set<UUID> identities = new HashSet<>();
        Role actorRole = null;
        Member owner = null;
        for (Member member : roster) {
            if (!identities.add(member.id) || member.joinedAt < 0 || !safeName(member.name, 64)) {
                throw new IllegalArgumentException("Invalid island member");
            }
            if (member.id.equals(actor)) { actorRole = member.role; }
            if (member.role == Role.LEADER) {
                if (!member.id.equals(island.leader)) { throw new IllegalArgumentException("Invalid island leader"); }
                owner = member;
            }
            if (member.role == Role.TRUST && !includeTrust) { continue; }
            JsonObject value = new JsonObject();
            value.addProperty("id", member.id.toString());
            value.addProperty("name", member.name);
            value.addProperty("role", member.role.name());
            value.addProperty("joinedAt", member.joinedAt);
            members.add(value);
        }
        if (owner == null || actorRole == null) { throw new IllegalArgumentException("Incomplete island roster"); }
        if (actorRole == Role.TRUST && !includeTrust) { return null; }
        String name = island.name.trim().isEmpty() ? "Команда игрока " + owner.name : island.name;
        if (!safeName(name, 128)) { throw new IllegalArgumentException("Invalid island name"); }
        JsonObject snapshot = new JsonObject();
        snapshot.addProperty("source", "SKYBLOCK");
        snapshot.addProperty("id", island.id.toString());
        snapshot.addProperty("name", name);
        snapshot.addProperty("leader", island.leader.toString());
        snapshot.addProperty("revision", island.revision);
        snapshot.add("members", members);
        return snapshot;
    }

    private static boolean safeName(String value, int limit) {
        return !value.trim().isEmpty() && value.length() <= limit
                && value.codePoints().noneMatch(character -> Character.isISOControl(character) || character == '§');
    }
}
