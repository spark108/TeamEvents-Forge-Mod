package ru.spark108.teamevents.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiTextField;
import org.lwjgl.input.Keyboard;
import ru.spark108.teamevents.item.ChallengeCertificate;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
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

    private enum Format { TEXT, INTEGER, DATE, MULTILINE, WRAPPED_COMMAND }

    private static final class Field {
        final GuiTextField input;
        final TextArea area;
        final Format format;

        Field(GuiTextField input, TextArea area, Format format) {
            this.input = input;
            this.area = area;
            this.format = format;
        }

        String value() { return area == null ? input.getText() : area.value(); }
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
    private final Map<JsonObject, Map<String, TextArea.State>> textStates = new IdentityHashMap<>();
    private JsonObject draft;
    private JsonObject target;
    private Section section = Section.GENERAL;
    private String expandedText;
    private GuiTextField cloneField;
    private long revision = -1;
    private int index;
    private int controlY;
    private int sectionScroll, maxSectionScroll;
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
        if (expandedText != null) return fieldLabel(expandedText);
        return tr(create ? "editor_create" : "editor_edit", draft == null ? initialId : text(draft, "title", initialId));
    }

    @Override
    protected void layout() {
        fields.clear();
        cloneField = null;
        target = draft;
        if (expandedText != null) {
            fullTextEditor();
            return;
        }
        int count = Section.values().length;
        int columns = count / navigationRows();
        int buttonWidth = (inner - (columns - 1) * gap()) / columns;
        for (int i = 0; i < count; i++) {
            Section selected = Section.values()[i];
            int x = leftContent() + i % columns * (buttonWidth + gap());
            int y = navigationY() + i / columns * buttonStep();
            navigationTab(tr(selected.label), x, y, buttonWidth, selected == section, () -> switchSection(selected));
        }
        controlY = contentTop - sectionScroll;
        if (draft != null) {
            beginBody();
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
            int documentBottom = endBody();
            maxSectionScroll = Math.max(0, documentBottom + sectionScroll - contentEnd);
            if (sectionScroll > maxSectionScroll) {
                sectionScroll = maxSectionScroll;
                rebuild();
                return;
            }
            int visibleHeight = contentEnd - contentTop;
            scrollIndicator(sectionScroll, visibleHeight, visibleHeight + maxSectionScroll, contentTop, contentEnd, this::scrollTo);
        }
        int half = (inner - 4) / 2;
        button(tr("back"), leftContent(), footerY(), half, () -> {
            parent.invalidated();
            open(parent);
        });
        filledAccent(button(tr("save"), leftContent() + half + 4, footerY(), half, draft == null ? null : this::save));
    }

    @Override protected int navigationRows() { return width < 540 ? 2 : 1; }
    @Override protected int panelTop() { return expandedText == null ? super.panelTop() : navigationY(); }

    @Override
    protected void scroll(int lines) {
        if (expandedText == null) scrollTo(sectionScroll + lines * lineHeight());
    }

    @Override
    protected void keyTyped(char character, int code) {
        if (expandedText != null && code == Keyboard.KEY_ESCAPE) changeTextView(null);
        else super.keyTyped(character, code);
    }

    private void scrollTo(int position) {
        int next = Math.max(0, Math.min(maxSectionScroll, position));
        if (sectionScroll == next) return;
        remember();
        sectionScroll = next;
        rebuild();
    }

    private void basics() {
        row("id", Format.TEXT, "title", Format.TEXT);
        if (!create) fields.get("id").input.setEnabled(false);
        int half = (inner - gap()) / 2;
        field("category", Format.TEXT, leftContent(), half);
        itemPicker("icon", rightContent() - half, half, () -> capture(true));
        controlY += fieldStep();
        headingIcon(text(draft, "icon", ""), (int) number(draft, "iconMetadata", 0));
        row("priority", Format.INTEGER, null, null);
        select("type", 0, 3, "INDIVIDUAL", "TEAM");
        select("status", 1, 3, "DRAFT", "ACTIVE", "PAUSED", "DISABLED");
        toggle("visible", 2, 3);
    }

    private void descriptions() {
        expandableText("description");
        expandableText("rules");
    }

    private void expandableText(String key) {
        String label = tr("expand_text_editor");
        int expandWidth = Math.min(inner / 2, textWidth(label) + 24);
        caption(fieldLabel(key), leftContent(), controlY + (buttonHeight() - textHeight()) / 2,
                inner - expandWidth - gap(), MUTED);
        button(label, rightContent() - expandWidth, controlY, expandWidth, () -> changeTextView(key));
        controlY += buttonStep();
        textField(key, Format.MULTILINE, leftContent(), controlY, inner, areaHeight());
        controlY += areaHeight() + gap();
    }

    private void fullTextEditor() {
        int top = panelTop();
        textField(expandedText, Format.MULTILINE, leftContent(), top, inner, contentEnd - top);
        String label = tr("done_text_editor");
        int doneWidth = Math.min(inner, Math.max(108, textWidth(label) + 24));
        button(label, rightContent() - doneWidth, footerY(), doneWidth, () -> changeTextView(null));
    }

    private void changeTextView(String key) {
        remember();
        if (key != null) {
            Map<String, TextArea.State> views = textStates.get(target);
            TextArea.State state = views.get(key);
            views.put(key, new TextArea.State(state.anchor, state.caret, state.firstLine, true));
        }
        expandedText = key;
        rebuild();
    }

    private void schedule() {
        select("period", 0, 1, "SINGLE", "DAILY", "WEEKLY", "MONTHLY", "INTERVAL");
        controlY += buttonStep();
        row("openAt", Format.DATE, "closeAt", Format.DATE);
        row("intervalStart", Format.DATE, "intervalSeconds", Format.INTEGER);
        caption(tr("date_hint"), leftContent(), controlY + 3, inner, MUTED);
    }

    private void team() {
        row("minimumMembers", Format.INTEGER, "maximumMembers", Format.INTEGER);
        row("minMembershipSeconds", Format.INTEGER, null, null);
        select("submitter", 0, 2, "ANY_MEMBER", "LEADER_ONLY", "LEADER_SELECTED");
        select("recipient", 1, 2, "SUBMITTER", "LEADER", "ALL_MEMBERS", "MEMBERS_EXCEPT_SUBMITTER", "LEADER_CHOICE");
        controlY += buttonStep();
        toggle("allowSolo", 0, 2);
        toggle("split", 1, 2);
    }

    private void restrictions() {
        row("places", Format.INTEGER, "permission", Format.TEXT);
        toggle("stableRoster", 0, 2);
        toggle("lockNewMembers", 1, 2);
        controlY += buttonStep();
        caption(tr("places_hint"), leftContent(), controlY + 3, inner, MUTED);
    }

    private void entries(boolean condition) {
        JsonArray list = ensureArray(draft, condition ? "conditions" : "rewards");
        List<Entry> entries = new ArrayList<>();
        visit(list, entries, condition);
        index = Math.min(index, Math.max(0, entries.size() - 1));
        Entry entry = entries.isEmpty() ? null : entries.get(index);
        int cell = (inner - 4 * gap()) / 5;
        int x = leftContent();
        button(tr("previous_page"), x, controlY, cell, index > 0 ? () -> moveEntry(-1) : null);
        button(tr("entry", entry == null ? 0 : index + 1, entries.size()), x + cell + gap(), controlY, cell, null);
        button(tr("next_page"), x + (cell + gap()) * 2, controlY, cell, index + 1 < entries.size() ? () -> moveEntry(1) : null);
        button(tr("add"), x + (cell + gap()) * 3, controlY, cell, () -> addEntry(list, entries.size(), condition));
        button(tr("remove"), x + (cell + gap()) * 4, controlY, cell, entry == null ? null : () -> removeEntry(entry));
        controlY += buttonStep();
        if (entry == null) {
            caption(tr("empty"), x, controlY + 4, inner, MUTED);
            return;
        }
        target = entry.data;
        if (condition) editCondition();
        else editReward();
    }

    private void editCondition() {
        itemRow("count");
        row("metadata", Format.INTEGER, "damage", Format.INTEGER);
        row("nbt", Format.MULTILINE, null, null);
        toggle("consume", 0, 3);
        toggle("exactNbt", 1, 3);
        toggle("uniqueCertificate", 2, 3);
        headingIcon(text(target, "item", ""), (int) Math.max(0, number(target, "metadata", 0)));
    }

    private void editReward() {
        String type = text(target, "type", "ITEM");
        select("type", 0, 1, "ITEM", "COMMAND", "CURRENCY", "POINTS", "EXPERIENCE");
        controlY += buttonStep();
        row("first", Format.INTEGER, "last", Format.INTEGER);
        switch (type) {
            case "ITEM":
                itemRow("amount");
                row("metadata", Format.INTEGER, null, null);
                row("nbt", Format.MULTILINE, null, null);
                headingIcon(text(target, "item", ""), (int) Math.max(0, number(target, "metadata", 0)));
                break;
            case "CURRENCY":
                row("amount", Format.INTEGER, "currency", Format.TEXT);
                break;
            case "COMMAND":
                row("amount", Format.INTEGER, null, null);
                row("command", Format.WRAPPED_COMMAND, null, null);
                caption(tr("wrapped_command_hint"), leftContent(), controlY + 3, inner, MUTED);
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
        operation(tr("results"), 0, 3, () -> open(parent.challengeResults(id, this)));
        operation(tr("export"), 1, 3, () -> run(Route.ADMIN_EXPORT, with("id", id)));
        operation(tr("certificate"), 2, 3, () -> run(Route.ADMIN_CERTIFICATE, with("id", id)));
        controlY += buttonStep();
        operation(tr("enable"), 0, 3, () -> state(id, "ACTIVE"));
        operation(tr("pause"), 1, 3, () -> state(id, "PAUSED"));
        operation(tr("disable"), 2, 3, () -> state(id, "DISABLED"));
        controlY += buttonStep();
        operation(tr("delete"), 0, 2, () -> confirmed(Route.ADMIN_DELETE, with("id", id),
                tr("delete_confirm"), response -> {
                    if (EventNetwork.success(response)) {
                        parent.invalidated();
                        open(parent);
                    }
                }));
        operation(tr("reset"), 1, 2, () -> confirmed(Route.ADMIN_RESET, with("id", id),
                tr("reset_confirm"), this::showResult));
        controlY += buttonStep();
        int fieldWidth = (inner - 8) / 2;
        caption(tr("clone_id"), leftContent(), controlY + 3, fieldWidth, MUTED);
        controlY += fieldOffset();
        cloneField = input(uncommitted.getOrDefault("cloneId", ""), leftContent(), controlY + (buttonHeight() - fieldHeight()) / 2, fieldWidth, 48);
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
        int height = firstFormat == Format.MULTILINE || firstFormat == Format.WRAPPED_COMMAND
                ? areaHeight() : fieldHeight();
        controlY += fieldOffset() + height + gap();
    }

    private void itemRow(String quantity) {
        int quantityWidth = Math.min(110, (inner - 2 * gap()) / 4);
        itemPicker("item", leftContent(), inner - gap() - quantityWidth, () -> capture(false));
        field(quantity, Format.INTEGER, rightContent() - quantityWidth, quantityWidth);
        controlY += fieldStep();
    }

    private void itemPicker(String key, int x, int width, Runnable capture) {
        String label = tr("capture");
        int captureWidth = Math.min(width / 2, textWidth(label) + 16);
        int fieldWidth = width - captureWidth - gap();
        field(key, Format.TEXT, x, fieldWidth);
        button(label, x + fieldWidth + gap(), controlY + fieldOffset() + (fieldHeight() - buttonHeight()) / 2,
                captureWidth, capture);
    }

    private void field(String key, Format format, int x, int width) {
        caption(fieldLabel(key), x, controlY, width, MUTED);
        int y = controlY + fieldOffset();
        if (format == Format.MULTILINE || format == Format.WRAPPED_COMMAND) {
            textField(key, format, x, y, width, areaHeight());
        } else {
            String fallback = format == Format.INTEGER || format == Format.DATE ? "0" : "";
            String value = uncommitted.getOrDefault(key, text(target, key, fallback));
            int limit = format == Format.INTEGER ? 20 : format == Format.DATE ? 32 : 160;
            fields.put(key, new Field(input(value, x, y, width - 2, limit), null, format));
        }
    }

    private void textField(String key, Format format, int x, int y, int width, int height) {
        String value = uncommitted.getOrDefault(key, text(target, key, ""));
        int limit = format == Format.WRAPPED_COMMAND ? 512 : "nbt".equals(key) ? 4096 : 2000;
        Map<String, TextArea.State> views = textStates.get(target);
        TextArea.State state = views == null ? null : views.get(key);
        TextArea area = textArea(value, x, y, width - 2, height, limit, format == Format.MULTILINE, state);
        fields.put(key, new Field(null, area, format));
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
            if ("uniqueCertificate".equals(key) && !supportsUniqueCertificate(target)) {
                result("invalid_uniqueCertificate", false);
            } else {
                target.addProperty(key, !flag(target, key, false));
                if (section == Section.CONDITIONS) clearUnsupportedSerial(target);
            }
            rebuild();
        });
    }

    private void operation(String label, int col, int columns, Runnable action) {
        int width = (inner - (columns - 1) * gap()) / columns;
        button(label, leftContent() + col * (width + gap()), controlY, width, action);
    }

    private void switchSection(Section selected) {
        if (section == selected || !writeFields()) return;
        section = selected;
        sectionScroll = 0;
        index = 0;
        rebuild();
    }

    private void moveEntry(int step) {
        if (!writeFields()) return;
        index += step;
        sectionScroll = 0;
        rebuild();
    }

    private void addEntry(JsonArray list, int size, boolean condition) {
        if (!writeFields()) return;
        list.add(condition ? newCondition() : newReward());
        index = size;
        sectionScroll = 0;
        rebuild();
    }

    private void removeEntry(Entry entry) {
        ask(tr("remove_entry_confirm"), () -> {
            java.util.Iterator<JsonElement> cursor = entry.container.iterator();
            while (cursor.hasNext()) {
                if (cursor.next() == entry.data) {
                    cursor.remove();
                    textStates.remove(entry.data);
                    break;
                }
            }
            uncommitted.clear();
            rebuild();
        });
    }

    private void capture(boolean icon) {
        if (!writeFields()) return;
        JsonObject itemTarget = target;
        JsonObject options = new JsonObject();
        if (icon) options.addProperty("iconOnly", true);
        request(Route.ADMIN_CAPTURE, options, response -> {
            if (!EventNetwork.success(response)) return;
            JsonObject snapshot = object(response, "item");
            if (icon) {
                itemTarget.addProperty("icon", text(snapshot, "item", ""));
                itemTarget.addProperty("iconMetadata", number(snapshot, "metadata", 0));
            } else {
                itemTarget.addProperty("item", text(snapshot, "item", ""));
                itemTarget.addProperty("metadata", number(snapshot, "metadata", 0));
                itemTarget.addProperty("nbt", text(snapshot, "nbt", ""));
                if (section == Section.CONDITIONS) {
                    itemTarget.addProperty("damage", number(snapshot, "damage", -1));
                    clearUnsupportedSerial(itemTarget);
                }
            }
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
            if (!saved.entrySet().isEmpty()) {
                draft = saved;
                textStates.clear();
            } else {
                draft.addProperty("revision", revision);
            }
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
            Field field = entry.getValue();
            uncommitted.put(entry.getKey(), field.value());
            if (field.area != null) {
                textStates.computeIfAbsent(target, ignored -> new LinkedHashMap<>())
                        .put(entry.getKey(), field.area.state());
            }
        }
        if (cloneField != null) uncommitted.put("cloneId", cloneField.getText());
    }

    private boolean writeFields() {
        if (target == null) return true;
        remember();
        JsonObject updates = new JsonObject();
        for (Map.Entry<String, Field> entry : fields.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue().value();
            try {
                switch (entry.getValue().format) {
                    case INTEGER: updates.addProperty(key, Long.parseLong(value.trim())); break;
                    case DATE: updates.addProperty(key, dateValue(value.trim())); break;
                    case MULTILINE: updates.addProperty(key, value); break;
                    case WRAPPED_COMMAND:
                        if (value.chars().anyMatch(Character::isISOControl)) {
                            result("invalid_command", false);
                            return false;
                        }
                        updates.addProperty(key, value.trim());
                        break;
                    default: updates.addProperty(key, value.trim()); break;
                }
            } catch (NumberFormatException | DateTimeParseException | ArithmeticException exception) {
                result(entry.getValue().format == Format.DATE ? "invalid_date" : "invalid_number", false);
                GuiTextField input = entry.getValue().input;
                if (!input.getVisible()) {
                    int fieldStart = input.yPosition - fieldOffset();
                    sectionScroll = Math.max(0, Math.min(maxSectionScroll, sectionScroll + fieldStart - contentTop));
                    rebuild();
                    input = fields.get(key).input;
                }
                input.setFocused(true);
                return false;
            }
        }
        if (updates.has("icon") && !text(updates, "icon", "").equals(text(target, "icon", ""))) {
            target.addProperty("iconMetadata", 0);
        }
        for (Map.Entry<String, JsonElement> update : updates.entrySet()) target.add(update.getKey(), update.getValue());
        if (section == Section.CONDITIONS && updates.has("item")) clearUnsupportedSerial(target);
        uncommitted.clear();
        return true;
    }

    private static boolean supportsUniqueCertificate(JsonObject item) {
        return ChallengeCertificate.REGISTRY_ID.equals(text(item, "item", "")) && flag(item, "consume", true);
    }

    private static void clearUnsupportedSerial(JsonObject item) {
        if (flag(item, "uniqueCertificate", false) && !supportsUniqueCertificate(item)) {
            item.addProperty("uniqueCertificate", false);
        }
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
