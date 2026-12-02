package ru.spark108.teamevents.integration;

import net.minecraft.command.ICommandSender;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;

/** Java-side entry points for optional server integrations. */
public final class IntegrationProviders {
    private static final AtomicReference<SkyblockProvider> SKYBLOCK = new AtomicReference<>();
    private static final ConcurrentMap<String, EconomyProvider> ECONOMY = new ConcurrentHashMap<>();
    private static final ConcurrentMap<String, PermissionProvider> PERMISSIONS = new ConcurrentHashMap<>();

    private IntegrationProviders() {}

    /**
     * Run on the server thread. Empty means the lookup succeeded and the player has no island.
     * Throw when the result is stale, incomplete, or unavailable. Use the same ID across ownership changes.
     */
    @FunctionalInterface
    public interface SkyblockProvider {
        List<Island> findIslands(UUID player, boolean includeTrust) throws Exception;
    }

    /** Run on the server thread. The delivery ID can be used as an idempotency key. */
    @FunctionalInterface
    public interface EconomyProvider {
        PaymentResult credit(UUID player, String currency, long amount, long deliveryId) throws Exception;
    }

    public enum PaymentResult { DELIVERED, RETRYABLE, FAILED, UNKNOWN }

    @FunctionalInterface
    public interface PermissionProvider {
        boolean hasPermission(ICommandSender sender, String permission);
    }

    public enum Role { LEADER, MEMBER, TRUST }

    public static final class Member {
        public final UUID id;
        public final String name;
        public final Role role;
        public final long joinedAt;

        public Member(UUID id, String name, Role role, long joinedAt) {
            this.id = Objects.requireNonNull(id, "id");
            this.name = Objects.requireNonNull(name, "name");
            this.role = Objects.requireNonNull(role, "role");
            this.joinedAt = joinedAt;
        }
    }

    public static final class Island {
        public final UUID id;
        public final String name;
        public final UUID leader;
        public final long revision;
        public final List<Member> members;

        public Island(UUID id, String name, UUID leader, long revision, List<Member> members) {
            this.id = Objects.requireNonNull(id, "id");
            this.name = Objects.requireNonNull(name, "name");
            this.leader = Objects.requireNonNull(leader, "leader");
            this.revision = revision;
            this.members = Collections.unmodifiableList(new ArrayList<>(members));
        }
    }

    public static void registerSkyblock(SkyblockProvider provider) {
        if (!SKYBLOCK.compareAndSet(null, Objects.requireNonNull(provider, "provider"))) {
            throw new IllegalStateException("A Skyblock provider is already registered");
        }
    }

    public static void registerEconomy(String name, EconomyProvider provider) {
        register(ECONOMY, name, provider, "none", "command");
    }

    public static void registerPermissions(String name, PermissionProvider provider) {
        register(PERMISSIONS, name, provider, "op");
    }

    private static <T> void register(ConcurrentMap<String, T> providers, String name, T provider,
                                     String... reserved) {
        if (name == null || !name.matches("[a-z][a-z0-9_-]{0,31}")) {
            throw new IllegalArgumentException("Invalid provider name");
        }
        for (String builtIn : reserved) {
            if (builtIn.equals(name)) {
                throw new IllegalArgumentException("Reserved provider name");
            }
        }
        if (providers.putIfAbsent(name, provider) != null) {
            throw new IllegalStateException("Provider already registered: " + name);
        }
    }

    public static SkyblockProvider skyblock() { return SKYBLOCK.get(); }
    public static EconomyProvider economy(String name) { return ECONOMY.get(name); }
    public static PermissionProvider permissions(String name) { return PERMISSIONS.get(name); }
}
