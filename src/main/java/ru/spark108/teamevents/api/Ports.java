package ru.spark108.teamevents.api;

import com.google.gson.JsonObject;
import net.minecraft.command.ICommandSender;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Server boundary shared by transports, game effects and persistence. */
public final class Ports {
    private Ports() {}

    public static final class Actor {
        public final UUID id;
        public final String name;
        public final boolean admin;
        public final boolean wipe;
        public final boolean rewards;
        public final boolean player;
        public final boolean participate;

        public Actor(UUID id, String name, boolean admin, boolean wipe, boolean rewards,
                     boolean player, boolean participate) {
            this.id = id;
            this.name = name;
            this.admin = admin;
            this.wipe = wipe;
            this.rewards = rewards;
            this.player = player;
            this.participate = participate;
        }
    }

    /** Owns JDBC state. Call only on the database executor. */
    public interface Store extends AutoCloseable {
        JsonObject execute(Actor actor, String action, JsonObject input, JsonObject externalTeam) throws Exception;
        JsonObject reserve(Actor actor, UUID requestId, JsonObject input, JsonObject externalTeam) throws Exception;
        JsonObject complete(Actor actor, String operation, JsonObject externalTeam) throws Exception;
        JsonObject abort(Actor actor, String operation, boolean ambiguous) throws Exception;
        JsonObject takeReward(Actor actor, JsonObject input) throws Exception;
        JsonObject finishReward(long id, String state, String reason) throws Exception;
        @Override void close() throws Exception;
    }

    @FunctionalInterface
    public interface Job<T> {
        T run(Store store) throws Exception;
    }

    public interface Scheduler {
        <T> CompletableFuture<T> database(Job<T> job);
        void game(Runnable job);
        boolean active();
    }

    /** Invoked on the server game thread, except while awaiting database futures. */
    public interface Gateway {
        void request(ICommandSender sender, String action, UUID requestId, JsonObject input,
                     Consumer<JsonObject> response);
        default void onTick() {}
        default void onLogin(net.minecraft.entity.player.EntityPlayerMP player) {}
    }

    public interface GatewayProvider {
        Gateway gateway();
    }

    public static JsonObject result(boolean ok, String code) {
        JsonObject result = new JsonObject();
        result.addProperty("ok", ok);
        result.addProperty("code", code);
        return result;
    }
}
