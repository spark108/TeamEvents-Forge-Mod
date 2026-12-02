package ru.spark108.teamevents.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ru.spark108.teamevents.network.EventNetwork;

import java.util.function.Consumer;
import java.util.function.Supplier;

import static ru.spark108.teamevents.network.ViewData.object;
import static ru.spark108.teamevents.network.ViewData.text;

final class ChoiceScreen extends EventScreen {
    private final EventScreen parent;
    private final String title;
    private final Consumer<JsonObject> selected;
    private final Supplier<JsonArray> liveChoices;
    private JsonArray choices;
    private int offset, refreshTicks;

    ChoiceScreen(EventNetwork network, EventScreen parent, String title, JsonArray choices,
                 Consumer<JsonObject> selected) {
        this(network, parent, title, choices, null, selected);
    }

    ChoiceScreen(EventNetwork network, EventScreen parent, String title, Supplier<JsonArray> liveChoices,
                 Consumer<JsonObject> selected) {
        this(network, parent, title, liveChoices.get(), liveChoices, selected);
    }

    private ChoiceScreen(EventNetwork network, EventScreen parent, String title, JsonArray choices,
                         Supplier<JsonArray> liveChoices, Consumer<JsonObject> selected) {
        super(network);
        this.parent = parent;
        this.title = title;
        this.choices = choices;
        this.liveChoices = liveChoices;
        this.selected = selected;
    }

    @Override protected void start() {}
    @Override protected String heading() { return title; }
    @Override protected int navigationRows() { return 0; }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (liveChoices == null || ++refreshTicks < 20) return;
        refreshTicks = 0;
        JsonArray current = liveChoices.get();
        if (!choices.equals(current)) {
            choices = current;
            rebuild();
        }
    }

    @Override
    protected void layout() {
        int y = navigationY();
        if (liveChoices != null && choices.size() == 0) {
            caption(tr("team_no_online_players"), leftContent(), y + 3, inner, MUTED);
        }
        offset = Math.min(offset, Math.max(0, choices.size() - visibleRows()));
        scrollIndicator(offset, visibleRows(), choices.size(), y, contentEnd, this::scrollTo);
        for (int i = offset; i < choices.size() && y + buttonHeight() <= contentEnd; i++) {
            JsonObject row = object(choices.get(i));
            button(text(row, "name", text(row, "id", "")), leftContent(), y, inner, () -> {
                open(parent);
                selected.accept(row);
            });
            y += buttonStep();
        }
        button(tr("back"), leftContent(), footerY(), inner, () -> open(parent));
    }

    private int visibleRows() {
        return Math.max(1, Math.floorDiv(contentEnd - navigationY() - buttonHeight(), buttonStep()) + 1);
    }

    @Override
    protected void scroll(int lines) {
        scrollTo(offset + lines);
    }

    private void scrollTo(int position) {
        int next = Math.max(0, Math.min(choices.size() - visibleRows(), position));
        if (offset == next) return;
        offset = next;
        rebuild();
    }
}
