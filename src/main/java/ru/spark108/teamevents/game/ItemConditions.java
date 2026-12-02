package ru.spark108.teamevents.game;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import ru.spark108.teamevents.item.ChallengeCertificate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static ru.spark108.teamevents.game.GameValues.*;

final class ItemConditions {
    private static final String NBT_BINARY_PREFIX = "nbt64:";
    private static final int MAX_NBT_TEXT = 4096;
    private static final int MAX_ITEMS = 32;

    private ItemConditions() {}

    static JsonObject capture(ItemStack stack, boolean iconOnly) {
        if (stack == null) { throw new Failure("no_held_item"); }
        String id = Item.itemRegistry.getNameForObject(stack.getItem());
        if (id == null) { throw new Failure("invalid_item"); }
        JsonObject captured = new JsonObject();
        captured.addProperty("item", id);
        captured.addProperty("metadata", iconOnly ? Math.max(0, Math.min(Short.MAX_VALUE, stack.getItemDamage())) : stack.getItemDamage());
        if (!iconOnly) {
            captured.addProperty("damage", stack.getItem().getMaxDamage(stack) > 0 ? stack.getItemDamage() : -1);
            captured.addProperty("nbt", encodeTag(stack.getTagCompound()));
        }
        return captured;
    }

    private static String encodeTag(NBTTagCompound tag) {
        if (tag == null) { return ""; }
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            CompressedStreamTools.writeCompressed(tag, buffer);
            String encoded = NBT_BINARY_PREFIX + Base64.getEncoder().encodeToString(buffer.toByteArray());
            if (encoded.length() <= MAX_NBT_TEXT) {
                readTag(encoded);
                return encoded;
            }
        } catch (IOException | RuntimeException invalid) {
            throw new Failure("invalid_nbt");
        }
        throw new Failure("invalid_nbt");
    }

    static NBTTagCompound readTag(String value) {
        if (value.isEmpty()) { return null; }
        if (value.length() > MAX_NBT_TEXT) { throw new Failure("invalid_nbt"); }
        try {
            if (value.startsWith(NBT_BINARY_PREFIX)) {
                byte[] compressed = Base64.getDecoder().decode(value.substring(NBT_BINARY_PREFIX.length()));
                return BinaryNbt.decode(compressed);
            }
            checkDepth(value, false);
            NBTBase parsed = JsonToNBT.func_150315_a(value);
            if (parsed instanceof NBTTagCompound) { return (NBTTagCompound) parsed; }
        } catch (Exception invalid) {
            throw new Failure("invalid_nbt");
        }
        throw new Failure("invalid_nbt");
    }

    static void checkDepth(String text, boolean singleQuotes) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char next = text.charAt(i);
            if (quote != 0) {
                if (next == '\\') {
                    i++;
                } else if (next == quote) {
                    quote = 0;
                }
            } else if (next == '"' || (singleQuotes && next == '\'')) {
                quote = next;
            } else if (next == '{' || next == '[') {
                if (++depth > 32) { throw new Failure("invalid_nbt"); }
            } else if (next == '}' || next == ']') {
                if (--depth < 0) { throw new Failure("invalid_nbt"); }
            }
        }
        if (depth != 0 || quote != 0) { throw new Failure("invalid_nbt"); }
    }

    static Item resolve(String id) {
        if (id.length() > 128 || !id.matches("[A-Za-z0-9_.-]+:[A-Za-z0-9_./-]+")) {
            throw new Failure("invalid_item");
        }
        if (!Item.itemRegistry.containsKey(id)) { throw new Failure("invalid_item"); }
        Object value = Item.itemRegistry.getObject(id);
        if (!(value instanceof Item)) { throw new Failure("invalid_item"); }
        return (Item) value;
    }

    static List<Requirement> parse(JsonArray conditions) {
        List<Requirement> result = new ArrayList<>();
        for (JsonElement element : conditions) {
            JsonObject condition = object(element);
            String type = string(condition, "type", "ITEM");
            if ("MULTIPLE_ITEMS".equals(type)) {
                JsonArray items = array(condition, "items");
                if (items.size() == 0) { throw new Failure("invalid_condition"); }
                for (JsonElement item : items) {
                    append(result, object(item));
                }
            } else if ("ITEM".equals(type)) {
                append(result, condition);
            } else {
                throw new Failure("unsupported_condition");
            }
        }
        return result;
    }

    private static void append(List<Requirement> requirements, JsonObject condition) {
        if (requirements.size() == MAX_ITEMS) { throw new Failure("invalid_condition"); }
        String id = string(condition, "item", "");
        Item item = resolve(id);
        long amount = number(condition, "count", 1);
        long metadata = number(condition, "metadata", -1);
        long damage = number(condition, "damage", -1);
        boolean consume = flag(condition, "consume", true);
        boolean unique = flag(condition, "uniqueCertificate", false);
        if (amount < 1 || amount > 2304 || metadata < -1 || metadata > Short.MAX_VALUE
                || damage < -1 || damage > Short.MAX_VALUE
                || (unique && (!ChallengeCertificate.REGISTRY_ID.equals(id) || !consume))) {
            throw new Failure("invalid_condition");
        }
        requirements.add(new Requirement(item, (int) amount, (int) metadata, (int) damage,
                readTag(string(condition, "nbt", "")), flag(condition, "exactNbt", false),
                consume, unique));
    }

    private static boolean subset(NBTBase expected, NBTBase actual) {
        if (expected instanceof NBTTagCompound && actual instanceof NBTTagCompound) {
            NBTTagCompound wanted = (NBTTagCompound) expected;
            NBTTagCompound seen = (NBTTagCompound) actual;
            for (Object key : wanted.func_150296_c()) {
                String name = (String) key;
                if (!subset(wanted.getTag(name), seen.getTag(name))) {
                    return false;
                }
            }
            return true;
        }
        return Objects.equals(expected, actual);
    }

    static final class Requirement {
        final Item item;
        final int count;
        final int metadata;
        final int damage;
        final NBTTagCompound nbt;
        final boolean exact;
        final boolean consume;
        final boolean unique;

        Requirement(Item item, int count, int metadata, int damage, NBTTagCompound nbt,
                    boolean exact, boolean consume, boolean unique) {
            this.item = item;
            this.count = count;
            this.metadata = metadata;
            this.damage = damage;
            this.nbt = nbt;
            this.exact = exact;
            this.consume = consume;
            this.unique = unique;
        }

        boolean matches(ItemStack stack) {
            if (stack.getItem() != item || (metadata >= 0 && stack.getItemDamage() != metadata)
                    || (damage >= 0 && (stack.getItem().getMaxDamage(stack) <= 0 || stack.getItemDamage() != damage))) {
                return false;
            }
            if (exact) { return Objects.equals(nbt, stack.getTagCompound()); }
            return nbt == null || subset(nbt, stack.getTagCompound());
        }
    }

    static final class Removal {
        private final int[] counts;
        final List<String> serials;

        Removal(int[] counts, List<String> serials) {
            this.counts = counts;
            this.serials = serials;
        }

        boolean consumesItems() {
            for (int count : counts) {
                if (count != 0) { return true; }
            }
            return false;
        }

        void apply(InventoryPlayer inventory) {
            for (int slot = 0; slot < counts.length; slot++) {
                if (counts[slot] > 0) { inventory.decrStackSize(slot, counts[slot]); }
            }
            inventory.markDirty();
        }
    }

    static Removal plan(InventoryPlayer inventory, List<Requirement> requirements, String eventId) {
        ItemStack[] combined = new ItemStack[inventory.mainInventory.length + inventory.armorInventory.length];
        System.arraycopy(inventory.mainInventory, 0, combined, 0, inventory.mainInventory.length);
        System.arraycopy(inventory.armorInventory, 0, combined, inventory.mainInventory.length,
                inventory.armorInventory.length);
        return plan(combined, requirements, eventId);
    }


    /**
     * Allocate stack quantities across overlapping conditions. A later exact match can replace a
     * stack initially assigned to an earlier wildcard match, and each unit is allocated once.
     */
    static Removal plan(ItemStack[] inventory, List<Requirement> requirements, String eventId) {
        int firstRequirement = inventory.length + 1;
        int sink = firstRequirement + requirements.size();
        Flow flow = new Flow(sink + 1);
        List<Allocation> allocations = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        long required = 0;
        for (int requirement = 0; requirement < requirements.size(); requirement++) {
            int count = requirements.get(requirement).count;
            required += count;
            flow.add(firstRequirement + requirement, sink, count);
        }
        for (int slot = 0; slot < inventory.length; slot++) {
            ItemStack stack = inventory[slot];
            if (stack == null || stack.stackSize <= 0) { continue; }
            flow.add(0, slot + 1, stack.stackSize);
            String serial = certificateSerial(stack, eventId);
            if (serial != null && !seen.add(serial)) { serial = null; }
            for (int index = 0; index < requirements.size(); index++) {
                Requirement requirement = requirements.get(index);
                if (requirement.matches(stack) && (!requirement.unique || serial != null)) {
                    int capacity = requirement.unique ? 1 : stack.stackSize;
                    Edge edge = flow.add(slot + 1, firstRequirement + index, capacity);
                    allocations.add(new Allocation(slot, requirement, requirement.unique ? serial : null,
                            capacity, edge));
                }
            }
        }
        if (flow.send(0, sink) != required) { return null; }
        int[] counts = new int[inventory.length];
        List<String> serials = new ArrayList<>();
        for (Allocation allocation : allocations) {
            int used = allocation.capacity - allocation.edge.remaining;
            if (used > 0 && allocation.requirement.consume) {
                counts[allocation.slot] += used;
                if (allocation.serial != null) { serials.add(allocation.serial); }
            }
        }
        Collections.sort(serials);
        return new Removal(counts, serials);
    }

    private static String certificateSerial(ItemStack stack, String eventId) {
        NBTTagCompound tag = stack.getTagCompound();
        if (tag == null || stack.stackSize != 1
                || !ChallengeCertificate.REGISTRY_ID.equals(Item.itemRegistry.getNameForObject(stack.getItem()))
                || !eventId.equals(tag.getString(ChallengeCertificate.CHALLENGE))) {
            return null;
        }
        String serial = tag.getString(ChallengeCertificate.SERIAL);
        try {
            return uuid(serial).toString();
        } catch (Failure invalid) {
            return null;
        }
    }

    /** Returns a complete insertion plan or null. The inventory is unchanged on failure. */
    static ItemStack[] insertion(InventoryPlayer inventory, ItemStack prototype, int quantity) {
        ItemStack[] before = inventory.mainInventory;
        ItemStack[] after = before.clone();
        int limit = Math.min(inventory.getInventoryStackLimit(), prototype.getMaxStackSize());
        if (limit < 1 || quantity < 1 || (long) quantity > (long) before.length * limit) { return null; }
        for (int slot = 0; slot < before.length && quantity > 0; slot++) {
            ItemStack existing = before[slot];
            if (existing == null || !existing.isStackable() || !existing.isItemEqual(prototype)
                    || !ItemStack.areItemStackTagsEqual(existing, prototype)) {
                continue;
            }
            int added = Math.min(quantity, Math.min(limit, existing.getMaxStackSize()) - existing.stackSize);
            if (added > 0) {
                after[slot] = existing.copy();
                after[slot].stackSize += added;
                quantity -= added;
            }
        }
        for (int slot = 0; slot < before.length && quantity > 0; slot++) {
            if (before[slot] == null) {
                int added = Math.min(quantity, limit);
                after[slot] = prototype.copy();
                after[slot].stackSize = added;
                quantity -= added;
            }
        }
        return quantity == 0 ? after : null;
    }

    static void applyInsertion(InventoryPlayer inventory, ItemStack[] after) {
        for (int slot = 0; slot < after.length; slot++) {
            if (inventory.mainInventory[slot] != after[slot]) {
                inventory.setInventorySlotContents(slot, after[slot]);
            }
        }
        inventory.markDirty();
    }

    private static final class Allocation {
        final int slot;
        final Requirement requirement;
        final String serial;
        final int capacity;
        final Edge edge;

        Allocation(int slot, Requirement requirement, String serial, int capacity, Edge edge) {
            this.slot = slot;
            this.requirement = requirement;
            this.serial = serial;
            this.capacity = capacity;
            this.edge = edge;
        }
    }

    private static final class Edge {
        final int destination;
        final int reverse;
        int remaining;

        Edge(int destination, int reverse, int remaining) {
            this.destination = destination;
            this.reverse = reverse;
            this.remaining = remaining;
        }
    }

    private static final class Flow {
        final List<List<Edge>> edges = new ArrayList<>();

        Flow(int size) {
            for (int vertex = 0; vertex < size; vertex++) {
                edges.add(new ArrayList<>());
            }
        }

        Edge add(int from, int to, int capacity) {
            List<Edge> outgoing = edges.get(from);
            List<Edge> incoming = edges.get(to);
            Edge edge = new Edge(to, incoming.size(), capacity);
            incoming.add(new Edge(from, outgoing.size(), 0));
            outgoing.add(edge);
            return edge;
        }

        long send(int source, int sink) {
            long total = 0;
            Edge[] parent = new Edge[edges.size()];
            boolean[] visited = new boolean[edges.size()];
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            while (true) {
                java.util.Arrays.fill(visited, false);
                queue.clear();
                queue.add(source);
                visited[source] = true;
                while (!queue.isEmpty() && !visited[sink]) {
                    for (Edge edge : edges.get(queue.removeFirst())) {
                        if (edge.remaining > 0 && !visited[edge.destination]) {
                            visited[edge.destination] = true;
                            parent[edge.destination] = edge;
                            queue.add(edge.destination);
                        }
                    }
                }
                if (!visited[sink]) { return total; }
                int delta = Integer.MAX_VALUE;
                for (int vertex = sink; vertex != source;) {
                    Edge edge = parent[vertex];
                    delta = Math.min(delta, edge.remaining);
                    vertex = edges.get(vertex).get(edge.reverse).destination;
                }
                for (int vertex = sink; vertex != source;) {
                    Edge edge = parent[vertex];
                    Edge reverse = edges.get(vertex).get(edge.reverse);
                    edge.remaining -= delta;
                    reverse.remaining += delta;
                    vertex = reverse.destination;
                }
                total += delta;
            }
        }
    }
}
