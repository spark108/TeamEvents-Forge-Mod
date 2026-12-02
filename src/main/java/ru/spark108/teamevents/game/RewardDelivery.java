package ru.spark108.teamevents.game;

import com.google.gson.JsonObject;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import ru.spark108.teamevents.integration.IntegrationProviders;
import ru.spark108.teamevents.integration.IntegrationProviders.EconomyProvider;
import ru.spark108.teamevents.integration.IntegrationProviders.PaymentResult;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ru.spark108.teamevents.game.GameValues.*;

final class RewardDelivery {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z][a-z0-9_]*)}");
    private static final Pattern COMMAND_NAME = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final String[] KEYS = {
            "player", "player_uuid", "team_name", "team_id", "leader", "submitter",
            "event_id", "place", "amount", "currency"
    };

    private final String economyProvider;
    private final String economyCommand;

    RewardDelivery(String economyProvider, String economyCommand) {
        this.economyProvider = economyProvider;
        this.economyCommand = economyCommand;
    }

    static void validate(JsonObject reward) {
        long amount = number(reward, "amount", 1);
        String type = string(reward, "type", "");
        if (amount < 1 || amount > Integer.MAX_VALUE) { throw new Failure("invalid_reward"); }
        switch (type) {
            case "COMMAND":
                validateTemplate(string(reward, "command", ""));
                break;
            case "ITEM":
                ItemConditions.resolve(string(reward, "item", ""));
                long metadata = number(reward, "metadata", 0);
                if (metadata < 0 || metadata > Short.MAX_VALUE) { throw new Failure("invalid_reward"); }
                ItemConditions.readTag(string(reward, "nbt", ""));
                break;
            case "CURRENCY":
                if (!string(reward, "currency", "").matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,47}")) {
                    throw new Failure("invalid_reward");
                }
                break;
            case "EXPERIENCE":
            case "POINTS":
                break;
            default:
                throw new Failure("unsupported_reward");
        }
    }

    Delivery deliver(EntityPlayerMP player, JsonObject reward) throws Exception {
        if (player == null) { return pending("offline"); }
        validate(reward);
        int amount = (int) number(reward, "amount", 1);
        long deliveryId = number(reward, "id", -1);
        if (deliveryId < 1) { return failed("invalid_reward"); }
        switch (string(reward, "type", "")) {
            case "COMMAND":
                return command(player, reward, string(reward, "command", ""));
            case "CURRENCY":
                return currency(player, reward, amount, deliveryId);
            case "ITEM":
                ItemStack stack = new ItemStack(ItemConditions.resolve(string(reward, "item", "")),
                        1, (int) number(reward, "metadata", 0));
                stack.setTagCompound(ItemConditions.readTag(string(reward, "nbt", "")));
                int limit = Math.min(stack.getMaxStackSize(), player.inventory.getInventoryStackLimit());
                if (amount > (long) player.inventory.mainInventory.length * limit) {
                    return failed("reward_too_large");
                }
                ItemStack[] after = ItemConditions.insertion(player.inventory, stack, amount);
                if (after == null) { return pending("inventory_full"); }
                ItemConditions.applyInsertion(player.inventory, after);
                PlayerPersistence.save(player, "reward-" + deliveryId + "-" + java.util.UUID.randomUUID());
                PlayerPersistence.synchronize(player);
                return delivered();
            case "EXPERIENCE":
                if (amount > Integer.MAX_VALUE - player.experienceTotal) { return pending("experience_full"); }
                player.addExperience(amount);
                PlayerPersistence.save(player, "reward-" + deliveryId + "-" + java.util.UUID.randomUUID());
                return delivered();
            case "POINTS":
                // Points live entirely in SQL and are credited by the final queue update.
                return delivered();
            default:
                return failed("unsupported_reward");
        }
    }

    private Delivery currency(EntityPlayerMP player, JsonObject reward, int amount, long id)
            throws Exception {
        if ("none".equals(economyProvider)) { return failed("economy_unavailable"); }
        if ("command".equals(economyProvider)) {
            if (economyCommand.trim().isEmpty()) { return failed("economy_unavailable"); }
            return command(player, reward, economyCommand);
        }
        EconomyProvider provider = IntegrationProviders.economy(economyProvider);
        if (provider == null) { return failed("economy_unavailable"); }
        PaymentResult result = provider.credit(player.getUniqueID(), string(reward, "currency", ""), amount, id);
        if (result == null) { return review("economy_unknown"); }
        switch (result) {
            case DELIVERED: return delivered();
            case RETRYABLE: return pending("economy_retry");
            case FAILED: return failed("economy_rejected");
            default: return review("economy_unknown");
        }
    }

    private static Delivery command(EntityPlayerMP player, JsonObject reward, String template) {
        validateTemplate(template);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("player", player.getCommandSenderName());
        values.put("player_uuid", player.getUniqueID().toString());
        values.put("team_name", string(reward, "teamName", ""));
        values.put("team_id", string(reward, "teamId", ""));
        values.put("leader", string(reward, "leader", player.getCommandSenderName()));
        values.put("submitter", string(reward, "submitter", player.getCommandSenderName()));
        values.put("event_id", string(reward, "eventId", ""));
        values.put("place", Long.toString(number(reward, "place", 0)));
        values.put("amount", Long.toString(number(reward, "amount", 0)));
        values.put("currency", string(reward, "currency", ""));
        String rendered = render(template, values);
        String commandName = rendered.split(" ", 2)[0];
        MinecraftServer server = player.mcServer;
        if (!server.getCommandManager().getCommands().containsKey(commandName)) {
            return failed("command_unavailable");
        }
        int successful = server.getCommandManager().executeCommand(server, rendered);
        return successful > 0 ? delivered() : review("command_unknown");
    }

    static void validateTemplate(String template) {
        String stripped = strip(template);
        String first = stripped.split(" ", 2)[0];
        if (template.length() > 1024 || CONTROL.matcher(template).find() || !COMMAND_NAME.matcher(first).matches()) {
            throw new Failure("invalid_command");
        }
        Matcher placeholders = PLACEHOLDER.matcher(stripped);
        while (placeholders.find()) {
            boolean known = false;
            for (String key : KEYS) {
                if (key.equals(placeholders.group(1))) { known = true; break; }
            }
            if (!known) { throw new Failure("invalid_command"); }
        }
    }

    static String render(String template, Map<String, String> values) {
        Matcher placeholders = PLACEHOLDER.matcher(strip(template));
        StringBuffer result = new StringBuffer();
        while (placeholders.find()) {
            String key = placeholders.group(1);
            placeholders.appendReplacement(result, Matcher.quoteReplacement(token(values.get(key))));
        }
        placeholders.appendTail(result);
        if (result.length() > 2048) { throw new Failure("invalid_command"); }
        return result.toString();
    }

    private static String strip(String input) {
        String result = input.trim();
        return result.startsWith("/") ? result.substring(1) : result;
    }

    /**
     * Minecraft 1.7.10 splits command arguments on spaces. A substitution always stays inside one
     * argument and can never supply an entity selector, option prefix, quotation mark or separator.
     */
    private static String token(String input) {
        if (input == null || input.isEmpty()) { return "_"; }
        String result = input.replaceAll("[^\\p{L}\\p{M}\\p{N}_.-]", "_");
        return result.startsWith("-") ? "_" + result : result;
    }

    static final class Delivery {
        final String state;
        final String reason;

        Delivery(String state, String reason) {
            this.state = state;
            this.reason = reason;
        }
    }

    static Delivery delivered() { return new Delivery("DELIVERED", "reward_delivered"); }
    static Delivery pending(String reason) { return new Delivery("PENDING", reason); }
    static Delivery failed(String reason) { return new Delivery("FAILED", reason); }
    static Delivery review(String reason) { return new Delivery("REVIEW_REQUIRED", reason); }
}
