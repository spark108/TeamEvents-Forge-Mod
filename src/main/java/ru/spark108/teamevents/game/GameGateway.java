package ru.spark108.teamevents.game;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.event.ClickEvent;
import net.minecraft.item.ItemStack;
import net.minecraft.network.rcon.RConConsoleSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.common.MinecraftForge;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.spark108.teamevents.api.Ports;
import ru.spark108.teamevents.api.Ports.Actor;
import ru.spark108.teamevents.api.Ports.Job;
import ru.spark108.teamevents.api.Ports.Scheduler;
import ru.spark108.teamevents.game.ItemConditions.Removal;
import ru.spark108.teamevents.integration.IntegrationProviders;
import ru.spark108.teamevents.integration.IntegrationProviders.PermissionProvider;
import ru.spark108.teamevents.integration.SkyblockAccess;
import ru.spark108.teamevents.item.ChallengeCertificate;
import ru.spark108.teamevents.network.ViewData;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static ru.spark108.teamevents.api.Ports.result;
import static ru.spark108.teamevents.game.GameValues.*;

public final class GameGateway implements Ports.Gateway {
    private static final Logger LOG = LogManager.getLogger("TeamEvents");
    private static final UUID CONSOLE_ID = UUID.nameUUIDFromBytes("TeamEvents:console".getBytes(StandardCharsets.UTF_8));
    private static final String PLAY = "teamevents.play";
    private static final String ADMIN = "teamevents.admin";
    private static final String WIPE = "teamevents.wipe";
    private static final String REWARDS = "teamevents.rewards.manage";
    private static final int MAX_AUTO_QUEUE = 4096;

    private final Scheduler scheduler;
    private final SkyblockAccess skyblock;
    private final String permissionProvider;
    private final RewardDelivery rewards;
    private final ChallengeFiles challengeFiles;
    private final Set<UUID> awarding = new HashSet<>();
    private final Set<UUID> autoRewards = new LinkedHashSet<>();
    private boolean skyblockLookupFailed;
    private boolean permissionLookupFailed;

    public GameGateway(Scheduler scheduler, boolean skyblock, boolean includeTrust, String economyProvider,
                       String economyCommand, String permissionProvider, Path imports) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.skyblock = new SkyblockAccess(skyblock, includeTrust);
        this.permissionProvider = Objects.requireNonNull(permissionProvider, "permissionProvider");
        this.rewards = new RewardDelivery(Objects.requireNonNull(economyProvider, "economyProvider"),
                Objects.requireNonNull(economyCommand, "economyCommand"));
        this.challengeFiles = new ChallengeFiles(imports);
    }

    public static void registerItems() {
        ChallengeCertificate.register();
    }

    @Override
    public void request(ICommandSender sender, String action, UUID requestId, JsonObject input,
                        Consumer<JsonObject> callback) {
        Consumer<JsonObject> response = deliverOnce(action, callback);
        if (!scheduler.active()) {
            response.accept(result(false, "server_unavailable"));
            return;
        }
        try {
            Actor actor = actor(sender);
            access(actor, action);
            switch (action) {
                case "submit":
                    submit((EntityPlayerMP) sender, actor, requestId, input, response);
                    break;
                case "reward.claim":
                    claim((EntityPlayerMP) sender, actor, input, response);
                    break;
                case "admin.capture":
                    requirePlayer(actor);
                    JsonObject captured = result(true, "ok");
                    captured.add("item", ItemConditions.capture(((EntityPlayerMP) sender).getHeldItem()));
                    response.accept(captured);
                    break;
                case "admin.certificate":
                    requirePlayer(actor);
                    issueCertificate((EntityPlayerMP) sender, actor, input, response);
                    break;
                case "admin.import":
                    importChallenge(sender, input, response);
                    break;
                case "admin.export":
                    exportChallenge(actor, input, response);
                    break;
                case "admin.save":
                    saveChallenge(actor, input, response);
                    break;
                case "admin.sync":
                    requirePlayer(actor);
                    if (!skyblock.enabled()) { throw new Failure("integration_disabled"); }
                    executeNormal(sender, actor, "team.info", input, response);
                    break;
                default:
                    executeNormal(sender, actor, action, input, response);
            }
        } catch (Failure expected) {
            response.accept(result(false, expected.code));
        } catch (RuntimeException unexpected) {
            respondError(action, unexpected, response);
        }
    }

    private Actor actor(ICommandSender sender) {
        if (sender instanceof EntityPlayerMP) {
            EntityPlayerMP player = (EntityPlayerMP) sender;
            return new Actor(player.getUniqueID(), player.getCommandSenderName(), allowed(sender, ADMIN),
                    allowed(sender, WIPE), allowed(sender, REWARDS), true, allowed(sender, PLAY));
        }
        if (sender instanceof MinecraftServer || sender instanceof RConConsoleSource) {
            return new Actor(CONSOLE_ID, sender.getCommandSenderName(), true, true, true, false, false);
        }
        throw new Failure("permission_denied");
    }

    private boolean allowed(ICommandSender sender, String permission) {
        if (permission.isEmpty()) { return true; }
        if ("op".equals(permissionProvider)) {
            int level = ADMIN.equals(permission) || WIPE.equals(permission) || REWARDS.equals(permission) ? 4 : 2;
            return PLAY.equals(permission) || sender.canCommandSenderUseCommand(level, "teamevents");
        }
        PermissionProvider provider = IntegrationProviders.permissions(permissionProvider);
        if (provider == null) { return false; }
        try {
            boolean granted = provider.hasPermission(sender, permission);
            permissionLookupFailed = false;
            return granted;
        } catch (RuntimeException | LinkageError unavailable) {
            if (!permissionLookupFailed) { report("permissions lookup", unavailable); }
            permissionLookupFailed = true;
            return false;
        }
    }

    private static void access(Actor actor, String action) {
        if (action.startsWith("certificate.") || action.startsWith("player.")) {
            throw new Failure("unknown_action");
        }
        if (action.startsWith("admin.")) {
            boolean allowed = "admin.wipe".equals(action) ? actor.wipe
                    : action.startsWith("admin.reward.") ? actor.rewards : actor.admin;
            if (!allowed) { throw new Failure("permission_denied"); }
            return;
        }
        if ("submit".equals(action) || action.startsWith("team.") || "rewards".equals(action)
                || "reward.claim".equals(action) || "history".equals(action)) {
            requirePlayer(actor);
        }
        if (actor.player && !actor.participate) { throw new Failure("permission_denied"); }
    }

    private static void requirePlayer(Actor actor) {
        if (!actor.player) { throw new Failure("player_only"); }
    }

    private void executeNormal(ICommandSender sender, Actor actor, String action, JsonObject input,
                               Consumer<JsonObject> response) {
        if (skyblock.enabled() && mutatesIslandMembership(action)) {
            throw new Failure("skyblock_read_only");
        }
        TeamSelection selection = actor.player && needsTeam(action)
                ? preselectTeam(actor.id, input, action) : TeamSelection.NONE;
        JsonObject observed = findTarget(action, input);
        if ("team.invite".equals(action) && flag(input, "onlineOnly", false) && observed == null) {
            throw new Failure("offline");
        }
        query(store -> {
            if (!actor.rewards && "admin.clone".equals(action)) {
                JsonObject original = store.execute(actor, "admin.get", input, null);
                if (!ok(original)) { return original; }
                requireRewardAuthority(actor, object(original.get("challenge")));
            }
            if (observed != null) {
                store.execute(actor, "player.observe", observed, null);
            }
            return store.execute(actor, action, input, selection.team);
        }, (answer, error) -> {
            if (error != null) {
                respondError(action, error, response);
                return;
            }
            try {
                if (ok(answer) && needsTeam(action) && selection.choices.size() > 0) {
                    answer.add("choices", selection.choices);
                }
                if (ok(answer) && "info".equals(action) && sender instanceof EntityPlayerMP) {
                    enrichInfo((EntityPlayerMP) sender, answer);
                }
                if (!action.startsWith("admin.")) { redact(answer); }
                response.accept(answer);
                if (ok(answer) && "team.invite".equals(action)) notifyInvite(actor, answer);
            } catch (RuntimeException unexpected) {
                respondError(action, unexpected, response);
            }
        });
    }

    private static void notifyInvite(Actor inviter, JsonObject result) {
        EntityPlayerMP recipient = online(UUID.fromString(string(result, "recipientId", "")));
        if (recipient == null) return;
        String teamId = string(object(result.get("team")), "id", "");
        ChatComponentTranslation notice = new ChatComponentTranslation("teamevents.chat.team_invite", inviter.name);
        notice.appendText(" ").appendSibling(inviteAction("accept", teamId, EnumChatFormatting.GREEN));
        notice.appendText(" ").appendSibling(inviteAction("decline", teamId, EnumChatFormatting.RED));
        recipient.addChatMessage(notice);
    }

    private static ChatComponentTranslation inviteAction(String action, String teamId, EnumChatFormatting color) {
        ChatComponentTranslation label = new ChatComponentTranslation("teamevents.ui." + action);
        ChatComponentTranslation button = new ChatComponentTranslation("teamevents.chat.invite_button", label);
        button.getChatStyle().setColor(color).setChatClickEvent(
                new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ti team " + action + " " + teamId));
        return button;
    }

    private static void redact(JsonElement value) {
        if (value.isJsonObject()) {
            JsonObject object = value.getAsJsonObject();
            object.remove("command");
            for (Map.Entry<String, JsonElement> field : object.entrySet()) { redact(field.getValue()); }
        } else if (value.isJsonArray()) {
            for (JsonElement element : value.getAsJsonArray()) { redact(element); }
        }
    }

    private void enrichInfo(EntityPlayerMP player, JsonObject answer) {
        JsonElement element = answer.get("challenge");
        if (element == null || !element.isJsonObject()) { return; }
        JsonObject challenge = element.getAsJsonObject();
        boolean permission = allowed(player, string(challenge, "permission", ""));
        boolean hasItems;
        String reason = "missing_items";
        try {
            hasItems = ItemConditions.plan(player.inventory,
                    ItemConditions.parse(array(challenge, "conditions")), challengeId(challenge)) != null;
        } catch (Failure error) {
            hasItems = false;
            reason = error.code;
        }
        answer.addProperty("hasItems", hasItems);
        if (!permission || !hasItems) {
            if (flag(answer, "eligible", true)) {
                answer.addProperty("reason", permission ? reason : "permission_denied");
            }
            answer.addProperty("eligible", false);
        }
    }

    private static boolean needsTeam(String action) {
        return "list".equals(action) || "info".equals(action) || action.startsWith("team.");
    }

    private static boolean mutatesIslandMembership(String action) {
        switch (action) {
            case "team.create": case "team.invite": case "team.accept": case "team.decline":
            case "team.leave": case "team.kick": case "team.transfer": case "team.disband":
                return true;
            default:
                return false;
        }
    }

    private TeamSelection preselectTeam(UUID actor, JsonObject input, String action) {
        try {
            return selectTeam(actor, input, action);
        } catch (Failure unavailable) {
            boolean listing = "info".equals(action) || "list".equals(action);
            boolean submitting = "submit".equals(action);
            if ((listing && "integration_unavailable".equals(unavailable.code))
                    || (submitting && ("integration_unavailable".equals(unavailable.code)
                    || "team_selection_required".equals(unavailable.code) || "invalid_team".equals(unavailable.code)))) {
                JsonObject marker = new JsonObject();
                marker.addProperty("source", "UNAVAILABLE");
                return new TeamSelection(marker, new JsonArray(), unavailable.code);
            }
            throw unavailable;
        }
    }


    private TeamSelection selectTeam(UUID actor, JsonObject input, String action) {
        if (!skyblock.enabled()) { return TeamSelection.NONE; }
        String id = string(input, "teamId", "");
        if (!id.isEmpty()) { uuid(id); }
        List<JsonObject> choices;
        try {
            choices = skyblock.lookup(actor);
            skyblockLookupFailed = false;
        } catch (Exception | LinkageError unavailable) {
            if (!skyblockLookupFailed) { report("skyblock lookup", unavailable); }
            skyblockLookupFailed = true;
            throw new Failure("integration_unavailable");
        }
        if (choices.isEmpty() && id.isEmpty()) {
            JsonObject solo = new JsonObject();
            solo.addProperty("source", "SOLO");
            return new TeamSelection(solo, new JsonArray());
        }
        JsonArray selection = new JsonArray();
        JsonObject team = null;
        for (JsonObject option : choices) {
            JsonObject summary = new JsonObject();
            summary.add("id", option.get("id"));
            summary.add("name", option.get("name"));
            summary.add("leader", option.get("leader"));
            summary.addProperty("leaderName", ViewData.teamLeaderName(option));
            selection.add(summary);
            if (id.equals(option.get("id").getAsString())) { team = option; }
        }
        if (team == null && id.isEmpty() && !choices.isEmpty()) {
            if (choices.size() == 1 || "list".equals(action) || "info".equals(action)
                    || "team.info".equals(action)) {
                team = choices.get(0);
            } else {
                throw new Failure("team_selection_required");
            }
        }
        if (team == null) { throw new Failure("invalid_team"); }
        return new TeamSelection(team, selection);
    }

    private static JsonObject findTarget(String action, JsonObject input) {
        if (!action.startsWith("team.") && !"admin.inspect".equals(action)) { return null; }
        String target = string(input, "player", "");
        if (target.isEmpty()) { return null; }
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getConfigurationManager() == null) { return null; }
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) entry;
            if (target.equalsIgnoreCase(player.getCommandSenderName())
                    || target.equals(player.getUniqueID().toString())) {
                String id = player.getUniqueID().toString();
                JsonObject observed = new JsonObject();
                observed.addProperty("id", id);
                observed.addProperty("name", player.getCommandSenderName());
                input.addProperty("player", id);
                return observed;
            }
        }
        // Already known offline players are resolved by the store without a Mojang network lookup.
        return null;
    }

    private void submit(EntityPlayerMP player, Actor actor, UUID requestId, JsonObject input,
                        Consumer<JsonObject> response) {
        if (requestId == null) { throw new Failure("invalid_arguments"); }
        challengeId(input);
        TeamSelection selected = preselectTeam(actor.id, input, "submit");
        JsonObject selector = new JsonObject();
        if (selected.team != null && selected.team.has("id")) {
            selector.add("teamId", selected.team.get("id"));
        }
        query(store -> store.reserve(actor, requestId, input, selected.team), (reservation, error) -> {
            if (error != null) {
                respondError("reserve", error, response);
            } else if (!ok(reservation)) {
                String code = string(reservation, "code", "");
                response.accept(selected.error != null && "team_provider_unavailable".equals(code)
                        ? result(false, selected.error) : reservation);
            } else if (!reservation.has("operation")) {
                queueRecipients(actor, reservation);
                response.accept(reservation);
            } else {
                String operation = string(reservation, "operation", "");
                prepareSubmission(player, actor, selector, reservation, operation, selected.team, response);
            }
        });
    }

    private void prepareSubmission(EntityPlayerMP player, Actor actor, JsonObject selector, JsonObject reservation,
                                   String operation, JsonObject expectedTeam, Consumer<JsonObject> response) {
        try {
            Checked checked = verifySubmission(player, actor, selector, reservation, expectedTeam);
            if (checked.removal.serials.isEmpty()) {
                applySubmission(player, actor, reservation, operation, checked, response);
            } else {
                JsonObject arm = new JsonObject();
                arm.addProperty("operation", operation);
                JsonArray serials = new JsonArray();
                for (String serial : checked.removal.serials) { serials.add(new JsonPrimitive(serial)); }
                arm.add("serials", serials);
                query(store -> store.execute(actor, "certificate.arm", arm, null), (armed, error) -> {
                    if (error != null || !ok(armed)) {
                        if (error != null) { report("certificate.arm", error); }
                        abort(actor, operation, false, error == null ? armed : result(false, "server_error"), response);
                        return;
                    }
                    try {
                        Checked rechecked = verifySubmission(player, actor, selector, reservation, expectedTeam);
                        if (!checked.removal.serials.equals(rechecked.removal.serials)) {
                            throw new Failure("inventory_changed");
                        }
                        applySubmission(player, actor, reservation, operation, rechecked, response);
                    } catch (Failure expected) {
                        abort(actor, operation, false, result(false, expected.code), response);
                    } catch (RuntimeException unexpected) {
                        report("verify submission", unexpected);
                        abort(actor, operation, false, result(false, "server_error"), response);
                    }
                });
            }
        } catch (Failure failure) {
            abort(actor, operation, false, result(false, failure.code), response);
        } catch (RuntimeException unexpected) {
            report("prepare submission", unexpected);
            abort(actor, operation, false, result(false, "server_error"), response);
        }
    }

    private Checked verifySubmission(EntityPlayerMP player, Actor actor, JsonObject selector, JsonObject reservation,
                                     JsonObject expectedTeam) {
        if (!connected(player)) { throw new Failure("offline"); }
        if (!allowed(player, PLAY) || !allowed(player, string(reservation, "permission", ""))) {
            throw new Failure("permission_denied");
        }
        JsonObject current = null;
        if (!"INDIVIDUAL".equals(string(reservation, "type", "TEAM"))) {
            current = selectTeam(actor.id, selector, "submit").team;
            if (!Objects.equals(expectedTeam, current)) { throw new Failure("team_changed"); }
        }
        Removal removal = ItemConditions.plan(player.inventory,
                ItemConditions.parse(array(reservation, "conditions")), string(reservation, "challengeId", ""));
        if (removal == null) { throw new Failure("missing_items"); }
        long endsAt = number(reservation, "endsAt", 0);
        if (endsAt > 0 && System.currentTimeMillis() >= endsAt) { throw new Failure("period_changed"); }
        return new Checked(current, removal);
    }

    private void applySubmission(EntityPlayerMP player, Actor actor, JsonObject reservation, String operation,
                                 Checked checked, Consumer<JsonObject> response) {
        boolean inventoryChanged = checked.removal.consumesItems();
        if (inventoryChanged) {
            try {
                checked.removal.apply(player.inventory);
                PlayerPersistence.save(player, "submit-" + operation);
                PlayerPersistence.synchronize(player);
            } catch (Exception uncertain) {
                report("save consumed items", uncertain);
                abort(actor, operation, true, result(false, "review_required"), response);
                return;
            }
        }
        query(store -> store.complete(actor, operation, checked.externalTeam), (completed, error) -> {
            if (error != null || !ok(completed)) {
                if (error != null) { report("commit submission", error); }
                JsonObject outcome = inventoryChanged ? result(false, "review_required")
                        : error == null ? completed : result(false, "server_error");
                abort(actor, operation, inventoryChanged, outcome, response);
                return;
            }
            queueRecipients(actor, completed);
            try {
                MinecraftForge.EVENT_BUS.post(new SubmissionCompletedEvent(actor.id,
                        string(reservation, "challengeId", ""), uuid(string(completed, "submissionId", "")),
                        (int) number(completed, "place", 0)));
            } catch (RuntimeException | LinkageError listenerError) {
                report("submission listener", listenerError);
            }
            response.accept(completed);
        });
    }

    private void abort(Actor actor, String operation, boolean ambiguous, JsonObject outcome,
                       Consumer<JsonObject> response) {
        query(store -> store.abort(actor, operation, ambiguous), (aborted, error) -> {
            if (error != null) { report("abort submission", error); }
            response.accept(error != null ? result(false, "review_required") : outcome);
        });
    }

    private void queueRecipients(Actor actor, JsonObject submission) {
        JsonElement recipients = submission.remove("rewardRecipients");
        if (recipients == null || !recipients.isJsonArray()) {
            queueRewards(actor.id);
            return;
        }
        for (JsonElement recipient : recipients.getAsJsonArray()) {
            try {
                queueRewards(uuid(recipient.getAsString()));
            } catch (RuntimeException invalid) {
                report("reward recipient", invalid);
            }
        }
    }

    private void queueRewards(UUID player) {
        if (autoRewards.size() < MAX_AUTO_QUEUE) { autoRewards.add(player); }
    }

    @Override
    public void onLogin(EntityPlayerMP player) {
        try {
            Actor actor = actor(player);
            query(store -> store.execute(actor, "player.remember", new JsonObject(), null), (answer, error) -> {
                if (error != null) { report("remember player", error); }
            });
            if (actor.participate) { queueRewards(actor.id); }
        } catch (RuntimeException error) {
            report("player login", error);
        }
    }

    @Override
    public void onTick() {
        if (!scheduler.active() || autoRewards.isEmpty()) { return; }
        Iterator<UUID> iterator = autoRewards.iterator();
        List<UUID> next = new ArrayList<>(2);
        for (int i = 0; i < 2 && iterator.hasNext(); i++) {
            next.add(iterator.next());
            iterator.remove();
        }
        for (UUID id : next) {
            EntityPlayerMP player = online(id);
            if (player == null) { continue; }
            try {
                Actor actor = actor(player);
                if (!actor.participate || awarding.contains(id)) { continue; }
                claim(player, actor, new JsonObject(), answer -> {
                    if (ok(answer) && "DELIVERED".equals(string(answer, "state", ""))) {
                        if (connected(player)) {
                            player.addChatMessage(new ChatComponentTranslation("teamevents.result.reward_delivered"));
                        }
                        queueRewards(id);
                    }
                });
            } catch (RuntimeException error) {
                report("automatic reward", error);
            }
        }
    }

    private void claim(EntityPlayerMP player, Actor actor, JsonObject input, Consumer<JsonObject> response) {
        if (!awarding.add(actor.id)) {
            response.accept(result(false, "reward_processing"));
            return;
        }
        Consumer<JsonObject> finished = answer -> {
            awarding.remove(actor.id);
            response.accept(answer);
        };
        query(store -> store.takeReward(actor, input), (reward, error) -> {
            if (error != null) {
                respondError("take reward", error, finished);
            } else if (!ok(reward)) {
                finished.accept(reward);
            } else {
                deliverReward(player, reward, finished);
            }
        });
    }

    private void deliverReward(EntityPlayerMP player, JsonObject reward, Consumer<JsonObject> response) {
        long id = number(reward, "id", -1);
        RewardDelivery.Delivery delivery;
        try {
            if (!player.getUniqueID().equals(uuid(string(reward, "playerId", "")))) {
                delivery = RewardDelivery.review("review_required");
            } else if (!connected(player)) {
                delivery = RewardDelivery.pending("offline");
            } else if (!allowed(player, PLAY)) {
                delivery = RewardDelivery.pending("permission_denied");
            } else {
                delivery = rewards.deliver(player, reward);
            }
        } catch (Failure expected) {
            delivery = RewardDelivery.failed(expected.code);
        } catch (Exception | LinkageError uncertain) {
            report("deliver reward", uncertain);
            delivery = RewardDelivery.review("review_required");
        }
        RewardDelivery.Delivery deliveryResult = delivery;
        query(store -> store.finishReward(id, deliveryResult.state, deliveryResult.reason), (finished, error) -> {
            if (error != null || !ok(finished)) {
                if (error != null) { report("finish reward", error); }
                response.accept(result(false, "review_required"));
                return;
            }
            JsonObject outcome = result("DELIVERED".equals(deliveryResult.state), deliveryResult.reason);
            outcome.addProperty("id", id);
            outcome.addProperty("state", deliveryResult.state);
            response.accept(outcome);
        });
    }

    private void issueCertificate(EntityPlayerMP player, Actor actor, JsonObject input, Consumer<JsonObject> response) {
        String challenge = challengeId(input);
        UUID serial = UUID.randomUUID();
        if (ItemConditions.insertion(player.inventory, ChallengeCertificate.create(challenge, serial, challenge), 1)
                == null) {
            throw new Failure("inventory_full");
        }
        JsonObject issue = new JsonObject();
        issue.addProperty("id", challenge);
        issue.addProperty("serial", serial.toString());
        query(store -> store.execute(actor, "certificate.issue", issue, null), (issued, error) -> {
            if (error != null) {
                respondError("issue certificate", error, response);
                return;
            }
            if (!ok(issued)) {
                response.accept(issued);
                return;
            }
            if (!connected(player) || !allowed(player, ADMIN)) {
                response.accept(result(false, "permission_denied"));
                return;
            }
            try {
                ItemStack certificate = ChallengeCertificate.create(challenge, serial,
                        string(issued, "title", challenge));
                ItemStack[] after = ItemConditions.insertion(player.inventory, certificate, 1);
                if (after == null) {
                    response.accept(result(false, "inventory_full"));
                    return;
                }
                ItemConditions.applyInsertion(player.inventory, after);
                PlayerPersistence.save(player, "certificate-" + serial);
                PlayerPersistence.synchronize(player);
                issued.addProperty("id", challenge);
                issued.addProperty("serial", serial.toString());
                response.accept(issued);
            } catch (Exception uncertain) {
                report("save certificate", uncertain);
                response.accept(result(false, "review_required"));
            }
        });
    }

    private static void requireRewardAuthority(Actor actor, JsonObject challenge) {
        if (actor.rewards) { return; }
        for (JsonElement reward : array(challenge, "rewards")) {
            if ("COMMAND".equals(string(object(reward), "type", ""))) {
                throw new Failure("permission_denied");
            }
        }
    }


    private void saveChallenge(Actor actor, JsonObject input, Consumer<JsonObject> response) {
        JsonObject challenge = object(input.get("challenge"));
        requireRewardAuthority(actor, challenge);
        ItemConditions.parse(array(challenge, "conditions"));
        String icon = string(challenge, "icon", "");
        if (!icon.isEmpty()) { ItemConditions.resolve(icon); }
        for (JsonElement reward : array(challenge, "rewards")) {
            RewardDelivery.validate(object(reward));
        }
        query(store -> store.execute(actor, "admin.save", input, null),
                (answer, error) -> respond("admin.save", answer, error, response));
    }

    private void importChallenge(ICommandSender sender, JsonObject input, Consumer<JsonObject> response) {
        String id = challengeId(input);
        query(store -> challengeFiles.read(id), (challenge, error) -> {
            if (error != null) {
                respondFileError("admin.import", error, response);
                return;
            }
            try {
                Actor actor = actor(sender);
                access(actor, "admin.import");
                if (sender instanceof EntityPlayerMP && !connected((EntityPlayerMP) sender)) {
                    throw new Failure("offline");
                }
                JsonObject update = new JsonObject();
                update.add("challenge", challenge);
                update.addProperty("revision", -1);
                saveChallenge(actor, update, response);
            } catch (RuntimeException invalid) {
                respondError("admin.import", invalid, response);
            }
        });
    }

    private void exportChallenge(Actor actor, JsonObject input, Consumer<JsonObject> response) {
        String id = challengeId(input);
        query(store -> {
            JsonObject definition = store.execute(actor, "admin.get", input, null);
            if (!ok(definition)) { return definition; }
            JsonObject challenge = object(definition.get("challenge"));
            challenge.remove("revision");
            challengeFiles.write(id, challenge);
            JsonObject exported = result(true, "ok");
            exported.addProperty("id", id);
            return exported;
        }, (answer, error) -> {
            if (error != null) {
                respondFileError("admin.export", error, response);
            } else {
                response.accept(answer);
            }
        });
    }

    private static EntityPlayerMP online(UUID id) {
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null || server.getConfigurationManager() == null) { return null; }
        for (Object entry : server.getConfigurationManager().playerEntityList) {
            EntityPlayerMP player = (EntityPlayerMP) entry;
            if (player.getUniqueID().equals(id)) { return player; }
        }
        return null;
    }

    private static boolean connected(EntityPlayerMP player) {
        return online(player.getUniqueID()) == player && !player.isDead;
    }

    private <T> void query(Job<T> job, BiConsumer<T, Throwable> handler) {
        scheduler.database(job).whenComplete((value, error) -> scheduler.game(() -> {
            if (scheduler.active()) {
                try {
                    handler.accept(value, error);
                } catch (RuntimeException unexpected) {
                    report("game continuation", unexpected);
                }
            }
        }));
    }

    private static Consumer<JsonObject> deliverOnce(String action, Consumer<JsonObject> callback) {
        return new Consumer<JsonObject>() {
            private boolean sent;

            @Override
            public void accept(JsonObject answer) {
                if (sent) { return; }
                sent = true;
                try {
                    callback.accept(answer == null ? result(false, "server_error") : answer);
                } catch (RuntimeException failed) {
                    report(action + " response", failed);
                }
            }
        };
    }


    private static boolean ok(JsonObject answer) {
        return answer != null && flag(answer, "ok", false);
    }

    private static void respond(String action, JsonObject answer, Throwable error, Consumer<JsonObject> response) {
        if (error == null) {
            response.accept(answer);
        } else {
            respondError(action, error, response);
        }
    }

    private static void respondError(String action, Throwable error, Consumer<JsonObject> response) {
        Throwable source = cause(error);
        if (source instanceof Failure) {
            response.accept(result(false, ((Failure) source).code));
            return;
        }
        report(action, source);
        response.accept(result(false, "server_error"));
    }

    private static Throwable cause(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    private static void respondFileError(String action, Throwable error, Consumer<JsonObject> response) {
        Throwable source = cause(error);
        if (source instanceof IOException) {
            report(action, source);
            response.accept(result(false, "file_error"));
            return;
        }
        respondError(action, source, response);
    }

    private static void report(String operation, Throwable error) {
        // Third-party and JDBC exception details can contain commands, connection data or credentials.
        LOG.warn("TeamEvents {}: {}", operation, cause(error).getClass().getSimpleName());
    }

    private static final class Checked {
        final JsonObject externalTeam;
        final Removal removal;

        Checked(JsonObject externalTeam, Removal removal) {
            this.externalTeam = externalTeam;
            this.removal = removal;
        }
    }

    private static final class TeamSelection {
        static final TeamSelection NONE = new TeamSelection(null, new JsonArray());
        final JsonObject team;
        final JsonArray choices;
        final String error;

        TeamSelection(JsonObject team, JsonArray choices) {
            this(team, choices, null);
        }

        TeamSelection(JsonObject team, JsonArray choices, String error) {
            this.team = team;
            this.choices = choices;
            this.error = error;
        }
    }
}
