package ru.spark108.teamevents.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.EnumChatFormatting;
import ru.spark108.teamevents.api.Ports;
import ru.spark108.teamevents.core.MinecraftColors;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static ru.spark108.teamevents.network.ViewData.array;
import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.teamLeaderName;
import static ru.spark108.teamevents.network.ViewData.text;
import static ru.spark108.teamevents.network.ViewData.with;

public final class EventCommand extends CommandBase {
    public static final String NAME = "te";
    private static final String[] ACTIONS = {"help", "list", "info", "submit", "top", "history", "rewards",
            "team", "admin", "create", "edit", "clone", "delete", "enable", "disable", "pause", "inspect",
            "reset", "sync", "backup", "reload", "reward", "wipe", "import", "export", "certificate", "results",
            "disqualify", "operations", "resolve", "audit"};
    private static final String[] TEAM_ACTIONS = {"create", "invite", "accept", "decline", "leave", "kick",
            "rename", "transfer", "select", "recipient", "disband"};
    private static final long CONFIRM_NANOS = TimeUnit.SECONDS.toNanos(60);

    private final EventNetwork network;
    private final Supplier<String> language;
    private final Map<String, Confirmation> confirmations = new LinkedHashMap<>();

    private static final class Confirmation {
        private final String token;
        private final long expires;

        private Confirmation(String token, long expires) {
            this.token = token;
            this.expires = expires;
        }
    }

    public EventCommand(EventNetwork network, Ports.GatewayProvider gateway) {
        this(network, gateway, () -> "ru_RU");
    }

    public EventCommand(EventNetwork network, Ports.GatewayProvider gateway, Supplier<String> language) {
        this.network = network;
        this.language = language;
    }

    @Override public String getCommandName() { return NAME; }
    @Override public String getCommandUsage(ICommandSender sender) { return "teamevents.command.usage"; }
    @Override public int getRequiredPermissionLevel() { return 0; }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        // Dedicated servers require OP for custom commands even at level zero. The gateway checks each action.
        return sender instanceof EntityPlayerMP || super.canCommandSenderUseCommand(sender);
    }

    @Override
    public void processCommand(ICommandSender sender, String[] arguments) {
        if (arguments.length == 0) {
            open(sender, false, "", "");
            return;
        }
        String action = arguments[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "help":
                message(sender, "teamevents.command.help.player");
                message(sender, "teamevents.command.help.team");
                if (sender.canCommandSenderUseCommand(2, NAME)) message(sender, "teamevents.command.help.admin");
                break;
            case "list": show(sender, Route.LIST, page(arguments, 1)); break;
            case "info": {
                JsonObject options = with("id", required(arguments, 1));
                if (arguments.length > 2) options.addProperty("teamId", arguments[2]);
                show(sender, Route.INFO, options);
                break;
            }
            case "submit": {
                JsonObject options = with("id", required(arguments, 1));
                if (arguments.length > 2) options.addProperty("teamId", arguments[2]);
                show(sender, Route.SUBMIT, options);
                break;
            }
            case "top": {
                JsonObject options = page(arguments, 2);
                if (arguments.length > 1 && !"-".equals(arguments[1])) options.addProperty("id", arguments[1]);
                if (arguments.length > 3) options.addProperty("period", arguments[3]);
                if (arguments.length > 4) options.addProperty("scope", arguments[4].toUpperCase(Locale.ROOT));
                if (arguments.length > 5) options.addProperty("metric", arguments[5].toUpperCase(Locale.ROOT));
                show(sender, Route.TOP, options);
                break;
            }
            case "history": show(sender, Route.HISTORY, page(arguments, 1)); break;
            case "rewards":
                if (arguments.length > 1 && "claim".equalsIgnoreCase(arguments[1])) {
                    show(sender, Route.CLAIM, arguments.length > 2 ? idNumber(arguments, 2, "id") : new JsonObject());
                } else {
                    show(sender, Route.REWARDS, page(arguments, 1));
                }
                break;
            case "team": team(sender, arguments); break;
            case "admin": open(sender, true, "", ""); break;
            case "create": open(sender, true, "create", required(arguments, 1)); break;
            case "edit": open(sender, true, "edit", required(arguments, 1)); break;
            case "clone": {
                JsonObject options = with("id", required(arguments, 1));
                options.addProperty("newId", required(arguments, 2));
                show(sender, Route.ADMIN_CLONE, options);
                break;
            }
            case "enable": setState(sender, required(arguments, 1), "ACTIVE"); break;
            case "disable": setState(sender, required(arguments, 1), "DISABLED"); break;
            case "pause": setState(sender, required(arguments, 1), "PAUSED"); break;
            case "delete": confirmed(sender, Route.ADMIN_DELETE, with("id", required(arguments, 1)), hasConfirm(arguments, 2)); break;
            case "reset": confirmed(sender, Route.ADMIN_RESET, with("id", required(arguments, 1)), hasConfirm(arguments, 2)); break;
            case "wipe": confirmed(sender, Route.ADMIN_WIPE, new JsonObject(), hasConfirm(arguments, 1)); break;
            case "disqualify": confirmed(sender, Route.ADMIN_DISQUALIFY, with("submissionId", required(arguments, 1)), hasConfirm(arguments, 2)); break;
            case "resolve": confirmed(sender, Route.ADMIN_RESOLVE, with("operation", required(arguments, 1)), hasConfirm(arguments, 2)); break;
            case "inspect": {
                JsonObject options = page(arguments, 2);
                options.addProperty("player", required(arguments, 1));
                show(sender, Route.ADMIN_INSPECT, options);
                break;
            }
            case "results": {
                JsonObject options = page(arguments, 2);
                options.addProperty("id", required(arguments, 1));
                show(sender, Route.ADMIN_RESULTS, options);
                break;
            }
            case "sync": show(sender, Route.ADMIN_SYNC, new JsonObject()); break;
            case "backup": show(sender, Route.ADMIN_BACKUP, new JsonObject()); break;
            case "reload": show(sender, Route.ADMIN_RELOAD, new JsonObject()); break;
            case "reward": reward(sender, arguments); break;
            case "import": show(sender, Route.ADMIN_IMPORT, with("id", required(arguments, 1))); break;
            case "export": show(sender, Route.ADMIN_EXPORT, with("id", required(arguments, 1))); break;
            case "certificate": show(sender, Route.ADMIN_CERTIFICATE, with("id", required(arguments, 1))); break;
            case "operations": show(sender, Route.ADMIN_OPERATIONS, page(arguments, 1)); break;
            case "audit": show(sender, Route.ADMIN_AUDIT, page(arguments, 1)); break;
            default: throw new WrongUsageException(getCommandUsage(sender));
        }
    }

    private void team(ICommandSender sender, String[] arguments) {
        if (arguments.length == 1) {
            show(sender, Route.TEAM, new JsonObject());
            return;
        }
        switch (arguments[1].toLowerCase(Locale.ROOT)) {
            case "create": show(sender, Route.CREATE_TEAM,
                    arguments.length > 2 ? with("name", remainder(arguments, 2)) : new JsonObject()); break;
            case "rename": show(sender, Route.RENAME, with("name", remainder(arguments, 2))); break;
            case "invite": show(sender, Route.INVITE, with("player", required(arguments, 2))); break;
            case "kick": show(sender, Route.KICK, with("player", required(arguments, 2))); break;
            case "transfer": show(sender, Route.TRANSFER, with("player", required(arguments, 2))); break;
            case "accept": show(sender, Route.ACCEPT, with("teamId", required(arguments, 2))); break;
            case "decline": show(sender, Route.DECLINE, with("teamId", required(arguments, 2))); break;
            case "leave": show(sender, Route.LEAVE, new JsonObject()); break;
            case "disband": confirmed(sender, Route.DISBAND, new JsonObject(), hasConfirm(arguments, 2)); break;
            case "select":
            case "recipient": {
                JsonObject options = with("id", required(arguments, 2));
                options.addProperty("player", required(arguments, 3));
                if (arguments.length > 4) options.addProperty("teamId", arguments[4]);
                show(sender, "select".equalsIgnoreCase(arguments[1]) ? Route.SELECT : Route.RECIPIENT, options);
                break;
            }
            default: throw new WrongUsageException("teamevents.command.help.team");
        }
    }

    private void reward(ICommandSender sender, String[] arguments) {
        String action = required(arguments, 1).toLowerCase(Locale.ROOT);
        if ("list".equals(action)) {
            show(sender, Route.ADMIN_REWARD_LIST, page(arguments, 2));
            return;
        }
        JsonObject options = idNumber(arguments, 2, "id");
        switch (action) {
            case "inspect": show(sender, Route.ADMIN_REWARD_INSPECT, options); break;
            case "retry": confirmed(sender, Route.ADMIN_REWARD_RETRY, options, hasConfirm(arguments, 3)); break;
            case "cancel": confirmed(sender, Route.ADMIN_REWARD_CANCEL, options, hasConfirm(arguments, 3)); break;
            default: throw new WrongUsageException("teamevents.command.help.admin");
        }
    }

    private void open(ICommandSender sender, boolean admin, String mode, String id) {
        if (!(sender instanceof EntityPlayerMP)) {
            status(sender, false, "player_only");
            return;
        }
        if (!id.isEmpty() && !id.matches("[a-z0-9_-]{1,48}")) {
            status(sender, false, "invalid_request");
            return;
        }
        JsonObject options = new JsonObject();
        options.addProperty("size", 1);
        request(sender, admin ? Route.ADMIN_LIST : Route.LIST, options, result -> {
            if (EventNetwork.success(result)) {
                network.open((EntityPlayerMP) sender, admin || flag(result, "admin", false), admin && mode.isEmpty() ? "admin" : mode, id);
            } else {
                print(sender, admin ? Route.ADMIN_LIST : Route.LIST, result);
            }
        });
    }

    private void setState(ICommandSender sender, String id, String state) {
        request(sender, Route.ADMIN_GET, with("id", id), result -> {
            if (!EventNetwork.success(result)) {
                print(sender, Route.ADMIN_GET, result);
                return;
            }
            JsonObject options = with("id", id);
            options.addProperty("state", state);
            options.addProperty("revision", number(object(result, "challenge"), "revision", -1));
            show(sender, Route.ADMIN_STATE, options);
        });
    }

    private void confirmed(ICommandSender sender, Route route, JsonObject options, boolean confirm) {
        String actor = sender instanceof EntityPlayerMP ? ((EntityPlayerMP) sender).getUniqueID().toString()
                : sender.getCommandSenderName();
        String key = actor + "|" + route.action + "|" + options.toString();
        if (confirm) {
            Confirmation previous = confirmations.remove(key);
            if (previous != null && previous.expires - System.nanoTime() > 0) {
                options.addProperty("confirm", previous.token);
            }
        }
        request(sender, route, options, result -> {
            if ("confirmation_required".equals(text(result, "code", ""))) {
                String token = text(result, "token", "");
                if (!token.isEmpty()) {
                    confirmations.put(key, new Confirmation(token, System.nanoTime() + CONFIRM_NANOS));
                    if (confirmations.size() > 128) confirmations.remove(confirmations.keySet().iterator().next());
                }
                message(sender, "teamevents.command.confirm");
                return;
            }
            print(sender, route, result);
        });
    }

    private void show(ICommandSender sender, Route route, JsonObject options) {
        request(sender, route, options, result -> print(sender, route, result));
    }

    private void request(ICommandSender sender, Route route, JsonObject options, Consumer<JsonObject> response) {
        network.dispatch(sender, route, UUID.randomUUID(), options, response);
    }

    private void print(ICommandSender sender, Route route, JsonObject result) {
        String code = text(result, "code", "server_error");
        if (!EventNetwork.success(result)) {
            if ("invite_cooldown".equals(code)) status(sender, false, code, number(result, "seconds", 1));
            else status(sender, false, code);
            return;
        }
        switch (route) {
            case INFO: {
                JsonObject challenge = object(result, "challenge");
                line(sender, text(challenge, "title", text(challenge, "id", "")));
                String description = text(challenge, "description", "");
                if (!description.isEmpty()) line(sender, MinecraftColors.normalize(description));
                String rules = text(challenge, "rules", "");
                if (!rules.isEmpty()) line(sender, rules);
                message(sender, "teamevents.command.availability", valueLabel("enum", text(result, "status", "")),
                        number(result, "occupied", 0), number(challenge, "places", 0));
                if (!flag(result, "eligible", false)) status(sender, false, text(result, "reason", "event_unavailable"));
                break;
            }
            case TEAM: {
                JsonObject team = object(result, "team");
                message(sender, "teamevents.command.team", teamDisplayName(team), text(team, "id", ""));
                for (JsonElement entry : array(team, "members")) {
                    JsonObject member = object(entry);
                    line(sender, text(member, "name", text(member, "id", "")) + " • "
                            + valueLabel("enum", text(member, "role", "MEMBER")).getUnformattedText());
                }
                for (JsonElement entry : array(result, "choices")) {
                    JsonObject choice = object(entry);
                    message(sender, "teamevents.ui.team_choice", teamDisplayName(choice), text(choice, "id", ""));
                }
                for (JsonElement entry : array(result, "invites")) {
                    JsonObject invite = object(entry);
                    message(sender, "teamevents.command.invite", teamDisplayName(invite),
                            text(invite, "teamId", text(invite, "id", "")));
                }
                break;
            }
            case SUBMIT: message(sender, "teamevents.command.submitted", number(result, "place", 0)); break;
            case LIST:
            case TOP:
            case HISTORY:
            case REWARDS:
            case ADMIN_RESULTS:
            case ADMIN_INSPECT:
            case ADMIN_AUDIT:
            case ADMIN_OPERATIONS:
            case ADMIN_REWARD_LIST:
                listing(sender, route, result);
                break;
            case ADMIN_REWARD_INSPECT: {
                JsonObject reward = object(result, "reward");
                line(sender, renderRow(Route.REWARDS, reward.entrySet().isEmpty() ? result : reward));
                break;
            }
            default: status(sender, true, code); break;
        }
    }

    private void listing(ICommandSender sender, Route route, JsonObject result) {
        if (array(result, "items").size() == 0) {
            message(sender, "teamevents.command.empty");
            return;
        }
        for (JsonElement entry : array(result, "items")) line(sender, renderRow(route, object(entry)));
        if (flag(result, "more", false)) {
            message(sender, "teamevents.command.more", number(result, "page", 0) + 2);
        }
    }

    private String renderRow(Route route, JsonObject row) {
        String id = text(row, "id", "");
        String title = text(row, "title", text(row, "name", id));
        String state = valueLabel("enum", text(row, "status", "")).getUnformattedText();
        if (route == Route.LIST) return title + " (" + id + ") • " + state;
        if (route == Route.REWARDS || route == Route.ADMIN_REWARD_LIST) {
            return "#" + id + " • " + text(row, "eventId", "") + " • " + number(row, "amount", 0) + " • " + state;
        }
        if (route == Route.ADMIN_AUDIT || route == Route.ADMIN_OPERATIONS) {
            return id + " • " + text(row, "action", text(row, "eventId", "")) + " • " + state;
        }
        return "#" + number(row, "place", 0) + " • " + title + " • "
                + text(row, "submitter", text(row, "count", "")) + " • " + number(row, "points", 0);
    }

    private static ChatComponentTranslation valueLabel(String group, String value) {
        return new ChatComponentTranslation("teamevents." + group + "." + value.toLowerCase(Locale.ROOT));
    }

    private static Object teamDisplayName(JsonObject team) {
        String leader = teamLeaderName(team);
        if (!leader.isEmpty() && !"SOLO".equals(text(team, "source", ""))) {
            return new ChatComponentTranslation("teamevents.ui.team_display_name", leader);
        }
        return text(team, "name", "");
    }

    private void status(ICommandSender sender, boolean successful, String code, Object... args) {
        String key = code.matches("[a-z0-9_]{1,64}") ? code : "server_error";
        ChatComponentTranslation message = new ChatComponentTranslation("teamevents.result." + key, args);
        message.getChatStyle().setColor(successful ? EnumChatFormatting.GREEN : EnumChatFormatting.RED);
        deliver(sender, message);
    }

    private void message(ICommandSender sender, String key, Object... args) {
        deliver(sender, new ChatComponentTranslation(key, args));
    }

    private void deliver(ICommandSender sender, ChatComponentTranslation message) {
        if (sender instanceof EntityPlayerMP) {
            sender.addChatMessage(message);
        } else {
            ChatComponentText localized = new ChatComponentText(
                    ConsoleLanguage.format(language.get(), message.getKey(), message.getFormatArgs()));
            localized.setChatStyle(message.getChatStyle());
            sender.addChatMessage(localized);
        }
    }

    private static void line(ICommandSender sender, String line) {
        sender.addChatMessage(new ChatComponentText(line));
    }

    private static JsonObject page(String[] arguments, int index) {
        JsonObject result = new JsonObject();
        result.addProperty("size", 8);
        if (arguments.length > index) {
            long humanPage = numberArgument(arguments, index);
            if (humanPage < 1 || humanPage > 100001) throw new WrongUsageException("teamevents.command.page");
            result.addProperty("page", humanPage - 1);
        }
        return result;
    }

    private static JsonObject idNumber(String[] arguments, int index, String key) {
        JsonObject result = new JsonObject();
        result.addProperty(key, numberArgument(arguments, index));
        return result;
    }

    private static long numberArgument(String[] arguments, int index) {
        try {
            return Long.parseLong(required(arguments, index));
        } catch (NumberFormatException invalid) {
            throw new WrongUsageException("teamevents.command.number");
        }
    }

    private static boolean hasConfirm(String[] arguments, int index) {
        return arguments.length > index && "confirm".equalsIgnoreCase(arguments[index]);
    }

    private static String required(String[] arguments, int index) {
        if (arguments.length <= index || arguments[index].isEmpty()) throw new WrongUsageException("teamevents.command.usage");
        return arguments[index];
    }

    private static String remainder(String[] arguments, int index) {
        required(arguments, index);
        return String.join(" ", Arrays.copyOfRange(arguments, index, arguments.length));
    }

    @Override
    public List addTabCompletionOptions(ICommandSender sender, String[] arguments) {
        if (arguments.length == 1) {
            List matches = getListOfStringsMatchingLastWord(arguments, ACTIONS);
            if (!sender.canCommandSenderUseCommand(2, NAME)) matches.remove("history");
            return matches;
        }
        String action = arguments[0].toLowerCase(Locale.ROOT);
        if ("team".equals(action) && arguments.length == 2) return getListOfStringsMatchingLastWord(arguments, TEAM_ACTIONS);
        if ("reward".equals(action) && arguments.length == 2) return getListOfStringsMatchingLastWord(arguments, "list", "inspect", "retry", "cancel");
        if ("rewards".equals(action) && arguments.length == 2) return getListOfStringsMatchingLastWord(arguments, "claim");
        if (isUsernameIndex(arguments, arguments.length - 1) && MinecraftServer.getServer() != null) {
            return getListOfStringsMatchingLastWord(arguments, MinecraftServer.getServer().getAllUsernames());
        }
        if ("wipe".equals(action) && arguments.length == 2
                || Arrays.asList("delete", "reset", "disqualify", "resolve").contains(action) && arguments.length == 3) {
            return getListOfStringsMatchingLastWord(arguments, "confirm");
        }
        return null;
    }

    @Override
    public boolean isUsernameIndex(String[] arguments, int index) {
        if (arguments.length == 0) return false;
        if ("inspect".equalsIgnoreCase(arguments[0])) return index == 1;
        if (!"team".equalsIgnoreCase(arguments[0]) || arguments.length < 2) return false;
        String action = arguments[1].toLowerCase(Locale.ROOT);
        return index == 2 && Arrays.asList("invite", "kick", "transfer").contains(action)
                || index == 3 && Arrays.asList("select", "recipient").contains(action);
    }
}
