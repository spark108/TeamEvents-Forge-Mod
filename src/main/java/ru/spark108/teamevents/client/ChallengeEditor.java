package ru.spark108.teamevents.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiTextField;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ru.spark108.teamevents.network.ViewData.array;
import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.text;
import static ru.spark108.teamevents.network.ViewData.with;

final class ChallengeEditor extends EventScreen {
    private enum Section {
        GENERAL("general"), TEXT("description_rules"), SCHEDULE("schedule"), CONDITIONS("conditions"),
        TEAM("team"), REWARDS("rewards"), RULES("restrictions"), RESULTS("results");

        final String label;

        Section(String label) { this.label = label; }
    }

    private enum Format { TEXT, INTEGER, DATE, MULTILINE }

    private static final class Field {
        final GuiTextField input;
        final Format format;

        Field(GuiTextField input, Format format) {
            this.input = input;
            this.format = format;
        }
    }

    private static final class Entry {
        final JsonObject data;
        final JsonArray container;

        Entry(JsonObject data, JsonArray container) {
            this.data = data;
            this.container = container;
        }
    }

    private final Dashboard parent;
    private final String initialId;
    private final Map<String, Field> fields = new LinkedHashMap<>();
    private final Map<String, String> uncommitted = new LinkedHashMap<>();
    private JsonObject draft;
    private JsonObject target;
    private Section section = Section.GENERAL;
    private GuiTextField cloneField;
    private long revision = -1;
    private int index;
    private int controlY;
    private boolean create;

    ChallengeEditor(EventNetwork network, Dashboard parent, String id, boolean create) {
        super(network);
        this.parent = parent;
        this.initialId = id;
        this.create = create;
        if (create) draft = newChallenge(id);
    }

    @Override
    protected void start() {
        if (draft != null) return;
        request(Route.ADMIN_GET, with("id", initialId), response -> {
            if (!EventNetwork.success(response)) return;
            draft = object(response, "challenge");
            revision = number(draft, "revision", -1);
            rebuild();
        });
    }

    @Override
    protected String heading() {
        return tr(create ? "editor_create" : "editor_edit", draft == null ? initialId : text(draft, "title", initialId));
    }

    @Override
    protected void layout() {
        fields.clear();
        cloneField = null;
        target = draft;
        int count = Section.values().length;
        int buttonWidth = (inner - (count - 1) * 2) / count;
        for (int i = 0; i < count; i++) {
            Section selected = Section.values()[i];
            GuiButton button = button(tr(selected.label), leftContent() + i * (buttonWidth + 2), top + 30,
                    buttonWidth, () -> switchSection(selected));
            if (selected == section) accent(button);
        }
        controlY = top + 52;
        if (draft != null) {
            switch (section) {
                case GENERAL: basics(); break;
                case TEXT: descriptions(); break;
                case SCHEDULE: schedule(); break;
                case CONDITIONS: entries(true); break;
                case TEAM: team(); break;
                case REWARDS: entries(false); break;
                case RULES: restrictions(); break;
                case RESULTS: management(); break;
                default: break;
            }
        }
        int half = (inner - 4) / 2;
        button(tr("back"), leftContent(), bottom - 36, half, () -> {
            parent.invalidated();
            open(parent);
        });
        accent(button(tr("save"), leftContent() + half + 4, bottom - 36, half, draft == null ? null : this::save));
    }

    private void basics() {
        row("id", Format.TEXT, "title", Format.TEXT);
        if (!create) fields.get("id").input.setEnabled(false);
        row("category", Format.TEXT, "icon", Format.TEXT);
        row("priority", Format.INTEGER, null, null);
        select("type", 0, 3, "INDIVIDUAL", "TEAM");
        select("status", 1, 3, "DRAFT", "ACTIVE", "PAUSED", "DISABLED");
        toggle("visible", 2, 3);
    }

    private void descriptions() {
        row("description", Format.MULTILINE, null, null);
        row("rules", Format.MULTILINE, null, null);
        caption(tr("multiline_hint"), leftContent(), controlY + 3, inner, MUTED);
    }

    private void schedule() {
        select("period", 0, 1, "SINGLE", "DAILY", "WEEKLY", "MONTHLY", "INTERVAL");
        controlY += 22;
        row("openAt", Format.DATE, "closeAt", Format.DATE);
        row("intervalStart", Format.DATE, "intervalSeconds", Format.INTEGER);
        caption(tr("date_hint"), leftContent(), controlY + 3, inner, MUTED);
    }

    private void team() {
        row("minimumMembers", Format.INTEGER, "maximumMembers", Format.INTEGER);
        row("minMembershipSeconds", Format.INTEGER, null, null);
        select("submitter", 0, 2, "ANY_MEMBER", "LEADER_ONLY", "LEADER_SELECTED");
        select("recipient", 1, 2, "SUBMITTER", "LEADER", "ALL_MEMBERS", "MEMBERS_EXCEPT_SUBMITTER", "LEADER_CHOICE");
        controlY += 23;
        toggle("allowSolo", 0, 2);
        toggle("split", 1, 2);
    }

    private void restrictions() {
        row("places", Format.INTEGER, "permission", Format.TEXT);
        toggle("stableRoster", 0, 2);
        toggle("lockNewMembers", 1, 2);
        controlY += 22;
        caption(tr("places_hint"), leftContent(), controlY + 3, inner, MUTED);
    }

    private void entries(boolean condition) {
        JsonArray list = ensureArray(draft, condition ? "conditions" : "rewards");
        List<Entry> entries = new ArrayList<>();
        visit(list, entries, condition);
        index = Math.min(index, Math.max(0, entries.size() - 1));
        Entry entry = entries.isEmpty() ? null : entries.get(index);
        int cell = (inner - 8) / 5;
        int x = leftContent();
        button("‹", x, controlY, cell, index > 0 ? () -> moveEntry(-1) : null);
        button(tr("entry", entry == null ? 0 : index + 1, entries.size()), x + cell + 2, controlY, cell, null);
        button("›", x + (cell + 2) * 2, controlY, cell, index + 1 < entries.size() ? () -> moveEntry(1) : null);
        button(tr("add"), x + (cell + 2) * 3, controlY, cell, () -> addEntry(list, entries.size(), condition));
        button(tr("remove"), x + (cell + 2) * 4, controlY, cell, entry == null ? null : () -> removeEntry(entry));
        controlY += 21;
        if (entry == null) {
            caption(tr("empty"), x, controlY + 4, inner, MUTED);
            return;
        }
        target = entry.data;
        if (condition) editCondition();
        else editReward();
    }

    private void editCondition() {
        row("item", Format.TEXT, "count", Format.INTEGER);
        row("metadata", Format.INTEGER, "damage", Format.INTEGER);
        row("nbt", Format.TEXT, null, null);
        toggle("consume", 0, 4);
        toggle("exactNbt", 1, 4);
        toggle("uniqueCertificate", 2, 4);
        operation(tr("capture"), 3, 4, this::capture);
        icon(text(target, "item", ""), (int) Math.max(0, number(target, "metadata", 0)), right - 29, top + 5);
    }

    private void editReward() {
        String type = text(target, "type", "ITEM");
        select("type", 0, "ITEM".equals(type) ? 2 : 1, "ITEM", "COMMAND", "CURRENCY", "POINTS", "EXPERIENCE");
        if ("ITEM".equals(type)) operation(tr("capture"), 1, 2, this::capture);
        controlY += 20;
        row("first", Format.INTEGER, "last", Format.INTEGER);
        switch (type) {
            case "ITEM":
                row("amount", Format.INTEGER, "item", Format.TEXT);
                row("metadata", Format.INTEGER, "nbt", Format.TEXT);
                icon(text(target, "item", ""), (int) Math.max(0, number(target, "metadata", 0)), right - 29, top + 5);
                break;
            case "CURRENCY":
                row("amount", Format.INTEGER, "currency", Format.TEXT);
                break;
            case "COMMAND":
                row("amount", Format.INTEGER, null, null);
                row("command", Format.TEXT, null, null);
                break;
            default:
                row("amount", Format.INTEGER, null, null);
                break;
        }
    }

    private void management() {
        String id = text(draft, "id", "");
        if (create || id.isEmpty()) {
            caption(tr("save_first"), leftContent(), controlY + 6, inner, MUTED);
            return;
        }
        operation(tr("results"), 0, 3, () -> {
            parent.prepareAdmin(Route.ADMIN_RESULTS, id);
            open(parent);
        });
        operation(tr("export"), 1, 3, () -> run(Route.ADMIN_EXPORT, with("id", id)));
        operation(tr("certificate"), 2, 3, () -> run(Route.ADMIN_CERTIFICATE, with("id", id)));
        controlY += 21;
        operation(tr("enable"), 0, 3, () -> state(id, "ACTIVE"));
        operation(tr("pause"), 1, 3, () -> state(id, "PAUSED"));
        operation(tr("disable"), 2, 3, () -> state(id, "DISABLED"));
        controlY += 21;
        operation(tr("delete"), 0, 2, () -> confirmed(Route.ADMIN_DELETE, with("id", id),
                tr("delete_confirm"), response -> {
                    if (EventNetwork.success(response)) {
                        parent.invalidated();
                        open(parent);
                    }
                }));
        operation(tr("reset"), 1, 2, () -> confirmed(Route.ADMIN_RESET, with("id", id),
                tr("reset_confirm"), this::showResult));
        controlY += 22;
        int fieldWidth = (inner - 8) / 2;
        caption(tr("clone_id"), leftContent(), controlY + 3, fieldWidth, MUTED);
        controlY += 14;
        cloneField = input(uncommitted.getOrDefault("cloneId", ""), leftContent(), controlY + 1, fieldWidth, 48);
        button(tr("clone"), leftContent() + fieldWidth + 5, controlY, fieldWidth, () -> {
            remember();
            JsonObject options = with("id", id);
            options.addProperty("newId", uncommitted.get("cloneId"));
            run(Route.ADMIN_CLONE, options);
        });
    }

    private void state(String id, String state) {
        JsonObject options = with("id", id);
        options.addProperty("state", state);
        options.addProperty("revision", revision);
        request(Route.ADMIN_STATE, options, response -> {
            if (!EventNetwork.success(response)) return;
            JsonObject fresh = object(response, "challenge");
            if (fresh.has("revision")) {
                draft.addProperty("revision", number(fresh, "revision", revision));
                revision = number(fresh, "revision", revision);
                draft.addProperty("status", state);
                showResult(response);
            } else {
                request(Route.ADMIN_GET, with("id", id), next -> {
                    if (!EventNetwork.success(next)) return;
                    revision = number(object(next, "challenge"), "revision", revision);
                    draft.addProperty("status", state);
                    showResult(next);
                });
            }
        });
    }

    private void row(String first, Format firstFormat, String second, Format secondFormat) {
        int fieldWidth = second == null ? inner : (inner - 7) / 2;
        field(first, firstFormat, leftContent(), fieldWidth);
        if (second != null) field(second, secondFormat, leftContent() + fieldWidth + 6, fieldWidth);
        controlY += 28;
    }

    private void field(String key, Format format, int x, int width) {
        String label = fieldLabel(key);
        caption(label, x, controlY, width, MUTED);
        int limit = format == Format.INTEGER ? 20 : format == Format.DATE ? 32 :
                format == Format.MULTILINE || "nbt".equals(key) ? 8192 : "command".equals(key) ? 512 : 160;
        String value = text(target, key, format == Format.INTEGER || format == Format.DATE ? "0" : "");
        if (format == Format.MULTILINE) value = value.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "");
        GuiTextField box = input(uncommitted.getOrDefault(key, value), x, controlY + 10, width - 2, limit);
        fields.put(key, new Field(box, format));
    }

    private void select(String key, int col, int columns, String... options) {
        String current = text(target, key, options[0]);
        operation(fieldLabel(key) + ": " + name(current), col, columns, () -> {
            if (!writeFields()) return;
            int at = java.util.Arrays.asList(options).indexOf(current);
            target.addProperty(key, options[(at + 1) % options.length]);
            rebuild();
        });
    }

    private void toggle(String key, int col, int columns) {
        boolean current = flag(target, key, false);
        operation(fieldLabel(key) + ": " + tr(current ? "yes" : "no"), col, columns, () -> {
            if (!writeFields()) return;
            target.addProperty(key, !current);
            rebuild();
        });
    }

    private void operation(String label, int col, int columns, Runnable action) {
        int width = (inner - (columns - 1) * 3) / columns;
        button(label, leftContent() + col * (width + 3), controlY, width, action);
    }

    private void switchSection(Section selected) {
        if (section == selected || !writeFields()) return;
        section = selected;
        index = 0;
        rebuild();
    }

    private void moveEntry(int step) {
        if (!writeFields()) return;
        index += step;
        rebuild();
    }

    private void addEntry(JsonArray list, int size, boolean condition) {
        if (!writeFields()) return;
        list.add(condition ? newCondition() : newReward());
        index = size;
        rebuild();
    }

    private void removeEntry(Entry entry) {
        ask(tr("remove_entry_confirm"), () -> {
            java.util.Iterator<JsonElement> cursor = entry.container.iterator();
            while (cursor.hasNext()) {
                if (cursor.next() == entry.data) {
                    cursor.remove();
                    break;
                }
            }
            uncommitted.clear();
            rebuild();
        });
    }

    private void capture() {
        if (!writeFields()) return;
        JsonObject itemTarget = target;
        request(Route.ADMIN_CAPTURE, new JsonObject(), response -> {
            if (!EventNetwork.success(response)) return;
            JsonObject snapshot = object(response, "item");
            itemTarget.addProperty("item", text(snapshot, "item", ""));
            itemTarget.addProperty("metadata", number(snapshot, "metadata", 0));
            itemTarget.addProperty("nbt", text(snapshot, "nbt", ""));
            if (section == Section.CONDITIONS) itemTarget.addProperty("damage", number(snapshot, "damage", -1));
            rebuild();
        });
    }

    private void save() {
        if (!writeFields()) return;
        JsonObject options = new JsonObject();
        options.add("challenge", draft);
        options.addProperty("revision", revision);
        request(Route.ADMIN_SAVE, options, response -> {
            if (!EventNetwork.success(response)) return;
            JsonObject saved = object(response, "challenge");
            revision = number(saved, "revision", number(response, "revision", revision + 1));
            if (!saved.entrySet().isEmpty()) draft = saved;
            else draft.addProperty("revision", revision);
            create = false;
            result(text(response, "code", "ok"), true);
            rebuild();
        });
    }

    private void run(Route route, JsonObject options) {
        request(route, options, this::showResult);
    }

    private void showResult(JsonObject response) {
        if (EventNetwork.success(response)) {
            result(text(response, "code", "ok"), true);
            rebuild();
        }
    }

    @Override
    protected void remember() {
        for (Map.Entry<String, Field> entry : fields.entrySet()) {
            uncommitted.put(entry.getKey(), entry.getValue().input.getText());
        }
        if (cloneField != null) uncommitted.put("cloneId", cloneField.getText());
    }

    private boolean writeFields() {
        if (target == null) return true;
        remember();
        JsonObject updates = new JsonObject();
        for (Map.Entry<String, Field> entry : fields.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue().input.getText();
            try {
                switch (entry.getValue().format) {
                    case INTEGER: updates.addProperty(key, Long.parseLong(value.trim())); break;
                    case DATE: updates.addProperty(key, dateValue(value.trim())); break;
                    case MULTILINE: updates.addProperty(key, multiline(value)); break;
                    default: updates.addProperty(key, value.trim()); break;
                }
            } catch (NumberFormatException | DateTimeParseException | ArithmeticException exception) {
                result(entry.getValue().format == Format.DATE ? "invalid_date" : "invalid_number", false);
                entry.getValue().input.setFocused(true);
                return false;
            }
        }
        for (Map.Entry<String, JsonElement> update : updates.entrySet()) target.add(update.getKey(), update.getValue());
        uncommitted.clear();
        return true;
    }

    private static String multiline(String text) {
        StringBuilder decoded = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (value == 92 && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == 'n' || next == 92) {
                    decoded.append(next == 'n' ? (char) 10 : next);
                    i++;
                    continue;
                }
            }
            decoded.append(value);
        }
        return decoded.toString();
    }

    private static long dateValue(String input) {
        if (input.isEmpty()) return 0;
        if (input.matches("-?[0-9]+")) return Long.parseLong(input);
        return Instant.parse(input).toEpochMilli();
    }

    private static String fieldLabel(String key) {
        return tr("field_" + key);
    }

    private static JsonArray ensureArray(JsonObject object, String key) {
        JsonArray list = array(object, key);
        if (!object.has(key) || !object.get(key).isJsonArray()) object.add(key, list);
        return list;
    }

    private static void visit(JsonArray container, List<Entry> entries, boolean condition) {
        for (JsonElement value : container) {
            JsonObject item = object(value);
            if (condition && "MULTIPLE_ITEMS".equals(text(item, "type", ""))) visit(array(item, "items"), entries, true);
            else entries.add(new Entry(item, container));
        }
    }

    private static JsonObject newChallenge(String id) {
        JsonObject value = with("id", id);
        value.addProperty("title", id);
        value.addProperty("icon", "minecraft:book");
        value.addProperty("type", "INDIVIDUAL");
        value.addProperty("period", "SINGLE");
        value.addProperty("status", "DRAFT");
        value.addProperty("submitter", "ANY_MEMBER");
        value.addProperty("recipient", "SUBMITTER");
        value.addProperty("allowSolo", true);
        value.addProperty("visible", true);
        value.addProperty("minimumMembers", 1);
        value.addProperty("maximumMembers", 50);
        value.add("conditions", new JsonArray());
        value.add("rewards", new JsonArray());
        return value;
    }

    private static JsonObject newCondition() {
        JsonObject value = with("type", "ITEM");
        value.addProperty("item", "minecraft:book");
        value.addProperty("count", 1);
        value.addProperty("metadata", -1);
        value.addProperty("damage", -1);
        value.addProperty("consume", true);
        return value;
    }

    private static JsonObject newReward() {
        JsonObject value = with("type", "ITEM");
        value.addProperty("item", "minecraft:book");
        value.addProperty("amount", 1);
        value.addProperty("first", 0);
        value.addProperty("last", 0);
        value.addProperty("metadata", 0);
        return value;
    }
}

