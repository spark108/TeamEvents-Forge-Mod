package ru.spark108.teamevents.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.item.ItemStack;
import ru.spark108.teamevents.core.ChallengeRules;
import ru.spark108.teamevents.core.MinecraftColors;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

import static ru.spark108.teamevents.client.EventScreen.CARD;
import static ru.spark108.teamevents.client.EventScreen.ACCENT;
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

/** Challenge information and its current-period submissions. */
final class ChallengeDetails {
    private static final int SUCCESS = GuiArtwork.TAB_ACTIVE;
    private static final int WARNING_SURFACE = 0xFF33272F;
    private static final int SUCCESS_SURFACE = 0xFF20352F;
    private static final int VACANT_SURFACE = 0xFF191D27;
    private static final int VACANT_REWARD = 0xFFC4AE72;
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

    void layout(JsonObject detail, JsonObject standings, long receiptPlace, boolean needsTeam, IntConsumer changePage) {
        JsonObject challenge = object(detail, "challenge");
        int top = screen.contentTop;
        int bodyBottom = submissionNotice(detail, receiptPlace, needsTeam, informationWidth());
        boolean ranked = ChallengeRules.rankedPlaces(challenge) > 0;
        Column narrative = new Column(screen.leftContent(), informationWidth());
        narrative.description(text(challenge, "description", ""));
        narrative.paragraph(tr("rules"), text(challenge, "rules", ""));

        List<Row> required = new ArrayList<>();
        addRequirements(challenge, "conditions", required);
        String icon = text(challenge, "icon", "");
        if (icon.isEmpty() && !required.isEmpty()) screen.headingIcon(required.get(0).stack);
        else screen.headingIcon(icon, (int) number(challenge, "iconMetadata", 0));
        String inventory = flag(detail, "hasItems", false) ? tr("detail_items_ready") : "";
        narrative.section(tr("conditions"), inventory, required);
        if (!ranked) {
            List<Row> prizes = new ArrayList<>();
            for (JsonElement element : array(challenge, "rewards")) prizes.add(reward(object(element)));
            narrative.section(tr("rewards"), "", prizes);
        }

        int shown = Math.max(0, bodyBottom - top);
        int total = narrative.height();
        maximum = shown == 0 ? 0 : Math.max(0, total - shown);
        offset = Math.min(offset, maximum);
        screen.scrollIndicator(offset, shown, total, top, bodyBottom,
                screen.leftContent() + informationWidth() + screen.gap() - 2, this::scrollTo);
        narrative.draw(top, bodyBottom);
        standings(challenge, standings, ranked, changePage);
    }

    private int informationWidth() {
        return (screen.inner - 2 * screen.gap()) * (screen.inner >= 390 ? 55 : 50) / 100;
    }

    private int standingsX() {
        return screen.leftContent() + informationWidth() + 2 * screen.gap();
    }

    boolean isOverStandings(int x, int y) {
        return x >= standingsX() && x < screen.rightContent() && y >= screen.contentTop && y < screen.contentEnd;
    }

    private int standingsTop() {
        return screen.contentTop + screen.lineHeight() + screen.gap();
    }

    private int standingsStep(boolean ranked) {
        return (ranked ? 2 * screen.textHeight() + 4 : screen.textHeight()) + 2 * screen.gap() + 3;
    }

    int standingsSize(JsonObject detail) {
        boolean ranked = ChallengeRules.rankedPlaces(object(detail, "challenge")) > 0;
        return Math.max(1, Math.min(20, (standingsPagerY() - standingsTop()) / standingsStep(ranked)));
    }

    private int standingsPagerY() {
        return screen.contentEnd - screen.buttonHeight();
    }

    private void standings(JsonObject challenge, JsonObject data, boolean ranked, IntConsumer changePage) {
        int x = standingsX();
        int right = screen.rightContent();
        int width = right - x;
        int pad = screen.gap();
        int textWidth = width - 2 * pad;
        int rewardColumn = textWidth * 2 / 5;
        boolean team = "TEAM".equals(text(challenge, "type", ""));
        int headingY = screen.contentTop + (pad / 2);
        String rewardHeading = tr("detail_reward_column");
        int headingWidth = ranked ? Math.min(rewardColumn, screen.textWidth(rewardHeading)) : 0;
        screen.caption(tr(team ? "detail_submitted_teams" : "detail_submitted_players"), x + pad,
                headingY, ranked ? textWidth - headingWidth - pad : textWidth, INK);
        if (ranked) screen.caption(rewardHeading, right - pad - headingWidth, headingY, headingWidth, MUTED);
        int y = standingsTop();
        if (data == null || !flag(data, "ok", false) || array(data, "items").size() == 0) {
            String message = data == null ? tr("loading") : flag(data, "ok", false)
                    ? tr("detail_no_submissions") : resultText(text(data, "code", "server_error"));
            screen.caption(message, x + pad, y + pad, width - 2 * pad, MUTED);
            return;
        }

        int step = standingsStep(ranked);
        for (JsonElement element : array(data, "items")) {
            if (y + step - 3 > standingsPagerY()) break;
            JsonObject row = object(element);
            boolean submitted = row.has("name");
            boolean vacant = !submitted && flag(row, "vacant", false);
            boolean own = submitted && flag(row, "own", false);
            String winner = submitted ? Dashboard.teamDisplayName(row, "—")
                    : tr(vacant ? "detail_vacant_place" : "detail_void_place");
            long place = number(row, "place", 0);
            int bottom = y + step - 3;
            screen.surface(x, y, right, bottom, own ? SUCCESS_SURFACE : vacant ? VACANT_SURFACE : CARD);
            if (own) screen.surface(x + 3, y + 4, x + 5, bottom - 4, SUCCESS);
            int labelY = y + (step - 3 - screen.textHeight()) / 2;
            int winnerWidth = textWidth;
            if (ranked) {
                List<String> rewards = new ArrayList<>();
                for (JsonElement entry : array(challenge, "rewards")) {
                    JsonObject prize = object(entry);
                    if (ChallengeRules.matchesPlace(prize, place)) rewards.add(reward(prize).label);
                }
                String prize = rewards.isEmpty() ? tr("detail_no_place_reward") : String.join(", ", rewards);
                int prizeWidth = Math.min(rewardColumn, screen.textWidth(prize));
                screen.caption(prize, right - pad - prizeWidth, labelY, prizeWidth,
                        rewards.isEmpty() ? MUTED : vacant ? VACANT_REWARD : ACCENT);
                winnerWidth -= prizeWidth + pad;
            }
            screen.caption(ranked ? tr("ranking_row", place, winner) : winner, x + pad, labelY,
                    winnerWidth, own ? SUCCESS : submitted ? INK : MUTED);
            y += step;
        }

        boolean previous = number(data, "offset", 0) > 0;
        boolean next = flag(data, "more", false);
        if (previous || next) {
            int button = (width - pad) / 2;
            screen.button(tr("previous_page"), x, standingsPagerY(), button, previous ? () -> changePage.accept(-1) : null);
            screen.button(tr("next_page"), x + button + pad, standingsPagerY(), width - button - pad,
                    next ? () -> changePage.accept(1) : null);
        }
    }

    private int submissionNotice(JsonObject detail, long receiptPlace, boolean needsTeam, int panelWidth) {
        boolean submitted = receiptPlace > 0;
        boolean eligible = flag(detail, "eligible", false);
        if (!submitted && eligible && !needsTeam) return screen.contentEnd;
        String message = submitted ? tr("submitted_place", receiptPlace) : resultText(eligible
                ? "team_selection_required" : text(detail, "reason", "event_unavailable"));
        int pad = screen.gap();
        int width = panelWidth - 3 * pad;
        List<String> lines = screen.wrap(message, width);
        int top = screen.contentEnd - 2 * pad - (lines.size() - 1) * screen.lineHeight() - screen.textHeight();
        int left = screen.leftContent();
        screen.surface(left, top, left + panelWidth, screen.contentEnd, submitted ? SUCCESS_SURFACE : WARNING_SURFACE);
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
            textSection(title, screen.wrap(value, width - 2 * pad));
        }

        void description(String value) {
            if (value.isEmpty()) return;
            textSection(tr("field_description"), MinecraftColors.wrap(value, plain -> screen.wrap(plain, width - 2 * pad)));
        }

        private void textSection(String title, List<String> lines) {
            List<Row> rows = new ArrayList<>();
            for (String line : lines) rows.add(new Row(line, "", null));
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
