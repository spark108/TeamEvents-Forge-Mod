package ru.spark108.teamevents.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

import static ru.spark108.teamevents.client.EventScreen.CARD;
import static ru.spark108.teamevents.client.EventScreen.ERROR;
import static ru.spark108.teamevents.client.EventScreen.INK;
import static ru.spark108.teamevents.client.EventScreen.MUTED;
import static ru.spark108.teamevents.client.EventScreen.name;
import static ru.spark108.teamevents.client.EventScreen.resultText;
import static ru.spark108.teamevents.client.EventScreen.tr;
import static ru.spark108.teamevents.network.ViewData.array;
import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.text;

/** Layout of the summary, scrollable content, and submission state of a challenge. */
final class ChallengeDetails {
    private static final int SUCCESS = GuiArtwork.TAB_ACTIVE;
    private static final int WARNING_SURFACE = 0xFF33272F;
    private static final int SUCCESS_SURFACE = 0xFF20352F;
    private final EventScreen screen;
    private int offset, maximum;

    ChallengeDetails(EventScreen screen) {
        this.screen = screen;
    }

    void reset() { offset = maximum = 0; }

    void scroll(int lines) {
        scrollTo(offset + lines * 2 * screen.lineHeight());
    }

    private void scrollTo(int position) {
        int next = Math.max(0, Math.min(maximum, position));
        if (next != offset) {
            offset = next;
            screen.rebuild();
        }
    }

    void layout(JsonObject detail, long receiptPlace, String teamName, String timeLeft, boolean needsTeam) {
        JsonObject challenge = object(detail, "challenge");
        int gap = screen.gap();
        int width = screen.inner;
        int left = screen.leftContent();
        int top = screen.contentTop;
        int cell = (width - 2 * gap) / 3;
        int summaryHeight = 2 * gap + 3 * screen.textHeight() + 6;
        String status = text(detail, "status", "");
        summary(left, top, cell, summaryHeight, tr("field_status"), name(status), "",
                "ACTIVE".equals(status) ? SUCCESS : INK);
        summary(left + cell + gap, top, cell, summaryHeight, tr("field_period"),
                name(text(challenge, "period", "")), timeLeft, INK);
        long occupied = number(detail, "occupied", 0);
        long limit = number(challenge, "places", 0);
        long next = number(detail, "nextPlace", 0);
        String places = limit == 0 ? tr("detail_unlimited", occupied) : tr("detail_places_taken", occupied, limit);
        String nextPlace = next > 0 && (limit == 0 || next <= limit) ? tr("detail_next_place", next) : "";
        summary(left + 2 * (cell + gap), top, width - 2 * (cell + gap), summaryHeight,
                tr("detail_places"), places, nextPlace, INK);

        int bodyTop = top + summaryHeight + gap;
        int bodyBottom = submissionNotice(detail, receiptPlace, needsTeam);
        boolean wide = width >= 390;
        int leftWidth = wide ? (width - gap) * 55 / 100 : width;
        Column narrative = new Column(left, leftWidth);
        Column requirements = wide ? new Column(left + leftWidth + gap, width - leftWidth - gap) : narrative;
        narrative.paragraph(tr("field_description"), text(challenge, "description", ""));

        List<Row> required = new ArrayList<>();
        addRequirements(challenge, "conditions", required);
        String icon = text(challenge, "icon", "");
        if (icon.isEmpty() && !required.isEmpty()) screen.headingIcon(required.get(0).stack);
        else screen.headingIcon(icon, 0);
        String inventory = flag(detail, "hasItems", false) ? tr("detail_items_ready") : "";
        requirements.section(tr("conditions"), inventory, required);
        List<Row> prizes = new ArrayList<>();
        for (JsonElement element : array(detail, "rewards")) prizes.add(reward(object(element)));
        requirements.section(tr("rewards"), "", prizes);

        narrative.paragraph(tr("rules"), text(challenge, "rules", ""));
        if ("TEAM".equals(text(challenge, "type", ""))) {
            narrative.paragraph(tr("detail_team_submission"), teamName + "\n"
                    + tr("submitter", name(text(challenge, "submitter", "ANY_MEMBER"))) + "\n"
                    + tr("recipient", name(text(challenge, "recipient", "SUBMITTER"))));
        }

        int shown = Math.max(0, bodyBottom - bodyTop);
        int total = Math.max(narrative.height(), requirements.height());
        maximum = shown == 0 ? 0 : Math.max(0, total - shown);
        offset = Math.min(offset, maximum);
        screen.scrollIndicator(offset, shown, total, bodyTop, bodyBottom, this::scrollTo);
        narrative.draw(bodyTop, bodyBottom);
        if (wide) requirements.draw(bodyTop, bodyBottom);
    }

    private void summary(int x, int y, int width, int height, String title, String value, String note, int valueColor) {
        int pad = screen.gap();
        int line = screen.textHeight() + 3;
        screen.surface(x, y, x + width, y + height, CARD);
        screen.caption(title, x + pad, y + pad, width - 2 * pad, MUTED);
        screen.caption(value, x + pad, y + pad + line, width - 2 * pad, valueColor);
        if (!note.isEmpty()) screen.caption(note, x + pad, y + pad + 2 * line, width - 2 * pad, MUTED);
    }

    private int submissionNotice(JsonObject detail, long receiptPlace, boolean needsTeam) {
        boolean submitted = receiptPlace > 0;
        boolean eligible = flag(detail, "eligible", false);
        if (!submitted && eligible && !needsTeam) return screen.contentEnd;
        String message = submitted ? tr("submitted_place", receiptPlace) : resultText(eligible
                ? "team_selection_required" : text(detail, "reason", "event_unavailable"));
        int pad = screen.gap();
        int width = screen.inner - 3 * pad;
        List<String> lines = screen.wrap(message, width);
        int top = screen.contentEnd - 2 * pad - (lines.size() - 1) * screen.lineHeight() - screen.textHeight();
        int left = screen.leftContent();
        screen.surface(left, top, screen.rightContent(), screen.contentEnd, submitted ? SUCCESS_SURFACE : WARNING_SURFACE);
        screen.surface(left + 3, top + 4, left + 5, screen.contentEnd - 4, submitted ? SUCCESS : ERROR);
        int y = top + pad;
        for (String line : lines) {
            screen.caption(line, left + 2 * pad, y, width, submitted ? SUCCESS : ERROR);
            y += screen.lineHeight();
        }
        return top - pad;
    }

    private static void addRequirements(JsonObject source, String key, List<Row> result) {
        for (JsonElement entry : array(source, key)) {
            JsonObject item = object(entry);
            if ("MULTIPLE_ITEMS".equals(text(item, "type", ""))) {
                addRequirements(item, "items", result);
            } else {
                String id = text(item, "item", "");
                long metadata = number(item, "damage", -1);
                if (metadata < 0) metadata = number(item, "metadata", 0);
                ItemStack stack = EventScreen.itemStack(id, (int) Math.max(0, metadata));
                String label = tr("required_item", number(item, "count", 1), stack == null ? id : stack.getDisplayName());
                result.add(new Row(label, tr(flag(item, "consume", false) ? "consumed" : "detail_item_kept"), stack));
            }
        }
    }

    private static Row reward(JsonObject reward) {
        String type = text(reward, "type", "");
        long amount = number(reward, "amount", 0);
        if ("ITEM".equals(type)) {
            String id = text(reward, "item", "");
            ItemStack stack = EventScreen.itemStack(id, (int) Math.max(0, number(reward, "metadata", 0)));
            return new Row(tr("required_item", amount, stack == null ? id : stack.getDisplayName()), "", stack);
        }
        String label = "CURRENCY".equals(type) ? text(reward, "currency", name(type)) : name(type);
        return new Row(amount + " " + label, "", null);
    }

    private static final class Row {
        final String label, note;
        final ItemStack stack;

        Row(String label, String note, ItemStack stack) {
            this.label = label;
            this.note = note;
            this.stack = stack;
        }
    }

    private static final class Section {
        final String title, note;
        final List<Row> rows;
        final int height;

        Section(String title, String note, List<Row> rows, int height) {
            this.title = title;
            this.note = note;
            this.rows = rows;
            this.height = height;
        }
    }

    private final class Column {
        final int x, width;
        final int pad = screen.gap();
        final List<Section> sections = new ArrayList<>();
        int height;

        Column(int x, int width) {
            this.x = x;
            this.width = width;
        }

        void paragraph(String title, String value) {
            if (value.isEmpty()) return;
            List<Row> rows = new ArrayList<>();
            for (String line : screen.wrap(value, width - 2 * pad)) rows.add(new Row(line, "", null));
            section(title, "", rows);
        }

        void section(String title, String note, List<Row> rows) {
            if (rows.isEmpty()) return;
            int size = 2 * pad + screen.lineHeight() + (note.isEmpty() ? 0 : screen.lineHeight());
            for (Row row : rows) size += rowHeight(row);
            sections.add(new Section(title, note, rows, size));
            height += size + pad;
        }

        int height() { return Math.max(0, height - pad); }

        void draw(int top, int bottom) {
            int y = top - offset;
            for (Section section : sections) {
                int next = y + section.height + pad;
                if (y >= bottom) break;
                if (next > top) {
                    screen.surface(x, Math.max(top, y), x + width, Math.min(bottom, y + section.height), CARD);
                    y += pad;
                    caption(section.title, x + pad, y, INK, top, bottom);
                    y += screen.lineHeight();
                    if (!section.note.isEmpty()) {
                        caption(section.note, x + pad, y, SUCCESS, top, bottom);
                        y += screen.lineHeight();
                    }
                    for (Row row : section.rows) {
                        int height = rowHeight(row);
                        int inset = row.stack == null ? 0 : screen.iconSize() + pad;
                        int textY = y + (height - screen.lineHeight() * (row.note.isEmpty() ? 1 : 2)) / 2;
                        int iconY = y + (height - screen.iconSize()) / 2;
                        if (row.stack != null && iconY - 3 >= top && iconY + screen.iconSize() + 3 <= bottom) {
                            screen.icon(row.stack, x + pad + 3, iconY);
                        }
                        caption(row.label, x + pad + inset, textY, INK, top, bottom);
                        if (!row.note.isEmpty()) {
                            caption(row.note, x + pad + inset, textY + screen.lineHeight(), MUTED, top, bottom);
                        }
                        y += height;
                    }
                }
                y = next;
            }
        }

        private int rowHeight(Row row) {
            int lines = row.note.isEmpty() ? 1 : 2;
            return Math.max(lines * screen.lineHeight(), row.stack == null ? 0 : screen.iconSize() + pad);
        }

        private void caption(String text, int labelX, int y, int color, int top, int bottom) {
            if (y >= top && y + screen.textHeight() <= bottom) {
                screen.caption(text, labelX, y, x + width - pad - labelX, color);
            }
        }
    }
}
