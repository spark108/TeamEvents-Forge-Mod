package ru.spark108.teamevents.network;

import com.google.gson.JsonObject;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent.PlayerLoggedOutEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.server.MinecraftServer;
import ru.spark108.teamevents.api.Ports;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class EventNetwork {
    public static final String CHANNEL = "teamevents";
    public static final int OPEN = 1;
    public static final int RESULT = 2;
    public static final int INVALIDATE = 3;
    public static final int TEAM_INVITATION = 4;

    private static final UUID SIGNAL = new UUID(0, 0);
    private static final int MAX_PENDING = 128;
    private static final int MAX_PER_TICK = 24;
    private static final int MAX_REPLAYS = 32;
    private static final int MAX_REPLAY_BYTES = 64 * 1024;

    private final SimpleNetworkWrapper channel = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL);
    private final Ports.GatewayProvider gateway;
    private final long cooldownNanos;
    private final int pageLimit;
    private final int packetLimit;

    // The Netty handlers only admit bounded input. All session and game work runs on the server thread.
    private final ConcurrentLinkedQueue<Incoming> incoming = new ConcurrentLinkedQueue<>();
    private final Map<NetHandlerPlayServer, Boolean> queued = new ConcurrentHashMap<>();
    private final AtomicInteger pending = new AtomicInteger();
    private final Map<NetHandlerPlayServer, Session> sessions = new HashMap<>();
    private final MessageDigest digest = newDigest();
    private boolean invalidated;
    private volatile ClientReceiver receiver;

    public interface ClientReceiver {
        void receive(int kind, UUID requestId, JsonObject body);
    }

    private static final class Incoming {
        private final Wire.Request request;
        private final NetHandlerPlayServer connection;

        private Incoming(Wire.Request request, NetHandlerPlayServer connection) {
            this.request = request;
            this.connection = connection;
        }
    }

    private static final class Session {
        private long nextRequest;
        private boolean open;
        private boolean mutationPending;
        private int replayBytes;
        private final Map<UUID, Replay> replies = new LinkedHashMap<>();

        private void store(UUID id, Replay replay) {
            Replay previous = replies.put(id, replay);
            if (previous != null) replayBytes -= previous.bytes();
            replayBytes += replay.bytes();
            while (replies.size() > MAX_REPLAYS || replayBytes > MAX_REPLAY_BYTES) {
                Replay removed = replies.remove(replies.keySet().iterator().next());
                replayBytes -= removed.bytes();
            }
        }
    }

    private static final class Replay {
        private final int kind;
        private final byte[] signature;
        private final Wire.Reply response;

        private Replay(int kind, byte[] signature, Wire.Reply response) {
            this.kind = kind;
            this.signature = signature;
            this.response = response;
        }

        private int bytes() {
            return signature.length + Wire.HEADER_BYTES + response.payload.length;
        }
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required by Java 8", exception);
        }
    }

    public EventNetwork(Ports.GatewayProvider gateway, int cooldownMillis, int pageLimit, int packetLimit) {
        this.gateway = gateway;
        this.cooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0, cooldownMillis));
        this.pageLimit = Math.max(1, Math.min(100, pageLimit));
        this.packetLimit = Math.max(256, Math.min(Wire.MAX_BYTES, packetLimit));
    }

    public void register() {
        channel.registerMessage((IMessageHandler<Wire.Request, Wire.Reply>) (message, context) -> {
            if (context.side == Side.SERVER) admit(message, context.getServerHandler());
            return null;
        }, Wire.Request.class, 0, Side.SERVER);
        channel.registerMessage((IMessageHandler<Wire.Reply, Wire.Request>) (message, context) -> {
            if (context.side != Side.CLIENT) return null;
            ClientReceiver callback = receiver;
            if (callback != null && message.kind >= OPEN && message.kind <= TEAM_INVITATION) {
                JsonObject body = message.body();
                if (body != null) callback.receive(message.kind, message.requestId, body);
            }
            return null;
        }, Wire.Reply.class, 1, Side.CLIENT);
        FMLCommonHandler.instance().bus().register(this);
    }

    public void installClient(ClientReceiver receiver) {
        this.receiver = receiver;
    }

    public boolean send(Route route, UUID requestId, JsonObject input) {
        Wire.Request message = new Wire.Request(route, requestId, input);
        if (!message.validSize(Wire.MAX_BYTES)) return false;
        channel.sendToServer(message);
        return true;
    }

    public void open(EntityPlayerMP player, boolean admin) {
        open(player, admin, "", "");
    }

    public void open(EntityPlayerMP player, boolean admin, String mode, String id) {
        NetHandlerPlayServer connection = player.playerNetServerHandler;
        if (!live(connection)) return;
        session(connection).open = true;
        JsonObject options = new JsonObject();
        options.addProperty("admin", admin);
        options.addProperty("mode", mode);
        options.addProperty("id", id);
        channel.sendTo(new Wire.Reply(OPEN, SIGNAL, options), player);
    }

    public void invalidate() {
        invalidated = true;
    }

    private void notifyOpenScreens() {
        if (!invalidated) return;
        invalidated = false;
        Wire.Reply notification = new Wire.Reply(INVALIDATE, SIGNAL, new JsonObject());
        for (Map.Entry<NetHandlerPlayServer, Session> entry : new ArrayList<>(sessions.entrySet())) {
            NetHandlerPlayServer connection = entry.getKey();
            if (entry.getValue().open && live(connection)) channel.sendTo(notification, connection.playerEntity);
        }
    }

    public void clear() {
        invalidated = false;
        sessions.clear();
        Incoming item;
        while ((item = incoming.poll()) != null) {
            queued.remove(item.connection);
            pending.decrementAndGet();
        }
    }

    public void dispatch(ICommandSender sender, Route route, UUID requestId, JsonObject input,
                         Consumer<JsonObject> response) {
        if (route == Route.UI_CLOSE || !route.validate(input, pageLimit)) {
            response.accept(Ports.result(false, "invalid_request"));
            return;
        }
        Ports.Gateway service = gateway.gateway();
        if (service == null) {
            response.accept(Ports.result(false, "server_unavailable"));
            return;
        }
        service.request(sender, route.action, requestId, input, result -> {
            response.accept(result);
            if (route.changesState && success(result)) {
                if (route == Route.INVITE) notifyInvite(sender, result);
                invalidate();
            }
        });
    }

    private void notifyInvite(ICommandSender sender, JsonObject result) {
        String recipientId = ViewData.text(result, "recipientId", "");
        String teamId = ViewData.text(ViewData.object(result, "team"), "id", "");
        MinecraftServer server = MinecraftServer.getServer();
        if (recipientId.isEmpty() || teamId.isEmpty() || server == null || server.getConfigurationManager() == null) return;
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) entry;
            if (!recipientId.equals(player.getUniqueID().toString()) || !live(player.playerNetServerHandler)) continue;
            JsonObject invitation = ViewData.with("teamId", teamId);
            invitation.addProperty("inviter", sender.getCommandSenderName());
            channel.sendTo(new Wire.Reply(TEAM_INVITATION, SIGNAL, invitation), player);
            return;
        }
    }

    public static boolean success(JsonObject result) {
        return result.has("ok") && result.get("ok").isJsonPrimitive() && result.get("ok").getAsBoolean();
    }

    private void admit(Wire.Request message, NetHandlerPlayServer connection) {
        if (connection == null || !message.validSize(Wire.MAX_BYTES) || Route.byId(message.kind) == null) return;
        if (queued.putIfAbsent(connection, Boolean.TRUE) != null) return;
        if (pending.incrementAndGet() <= MAX_PENDING) {
            incoming.add(new Incoming(message, connection));
        } else {
            pending.decrementAndGet();
            queued.remove(connection);
        }
    }

    @SubscribeEvent
    public void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        for (int i = 0; i < MAX_PER_TICK; i++) {
            Incoming item = incoming.poll();
            if (item == null) break;
            queued.remove(item.connection);
            pending.decrementAndGet();
            if (live(item.connection)) process(item);
        }
        notifyOpenScreens();
    }

    @SubscribeEvent
    public void logout(PlayerLoggedOutEvent event) {
        if (event.player instanceof EntityPlayerMP) {
            sessions.remove(((EntityPlayerMP) event.player).playerNetServerHandler);
        }
    }

    private void process(Incoming item) {
        NetHandlerPlayServer connection = item.connection;
        Session session = session(connection);
        Wire.Request request = item.request;
        Route route = Route.byId(request.kind);
        if (route == Route.UI_CLOSE) {
            session.open = false;
            return;
        }
        long now = System.nanoTime();
        long remaining = session.nextRequest - now;
        if (session.nextRequest != 0 && remaining > 0) {
            JsonObject response = Ports.result(false, "too_many_requests");
            response.addProperty("retryAfter", TimeUnit.NANOSECONDS.toMillis(remaining) + 1);
            reply(connection, request.requestId, response);
            return;
        }
        session.nextRequest = now + cooldownNanos;
        Replay replay = session.replies.get(request.requestId);
        if (replay != null) {
            if (replay.kind == request.kind && MessageDigest.isEqual(replay.signature, digest.digest(request.payload))) {
                channel.sendTo(replay.response, connection.playerEntity);
            } else {
                reply(connection, request.requestId, Ports.result(false, "request_conflict"));
            }
            return;
        }
        JsonObject input = request.validSize(packetLimit) ? request.body() : null;
        if (input == null || !route.validate(input, pageLimit)) {
            reply(connection, request.requestId, Ports.result(false,
                    request.validSize(packetLimit) ? "invalid_request" : "request_too_large"));
            return;
        }
        if (route.changesState && session.mutationPending) {
            reply(connection, request.requestId, Ports.result(false, "operation_pending"));
            return;
        }
        if (route.changesState) session.mutationPending = true;
        byte[] signature = route.changesState ? digest.digest(request.payload) : null;
        dispatch(connection.playerEntity, route, request.requestId, input, result -> {
            if (route.changesState) session.mutationPending = false;
            if (!live(connection)) return;
            Wire.Reply response = reply(connection, request.requestId, result);
            if (signature != null) session.store(request.requestId, new Replay(request.kind, signature, response));
        });
    }

    private Wire.Reply reply(NetHandlerPlayServer connection, UUID requestId, JsonObject result) {
        Wire.Reply response = new Wire.Reply(RESULT, requestId, result);
        if (!response.validSize(packetLimit)) {
            response = new Wire.Reply(RESULT, requestId, Ports.result(false, "response_too_large"));
        }
        channel.sendTo(response, connection.playerEntity);
        return response;
    }

    private Session session(NetHandlerPlayServer connection) {
        return sessions.computeIfAbsent(connection, ignored -> new Session());
    }

    private static boolean live(NetHandlerPlayServer connection) {
        MinecraftServer server = MinecraftServer.getServer();
        return connection != null && server != null && server.getConfigurationManager() != null
                && connection.playerEntity.playerNetServerHandler == connection
                && server.getConfigurationManager().playerEntityList.contains(connection.playerEntity);
    }
}
