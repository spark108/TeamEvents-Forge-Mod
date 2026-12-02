package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static ru.spark108.teamevents.network.ViewData.number;
import static ru.spark108.teamevents.network.ViewData.text;

@SuppressWarnings("unchecked")
abstract class EventScreen extends GuiScreen {
    static final int PAPER = GuiArtwork.SURFACE;
    static final int CARD = GuiArtwork.CARD;
    static final int LINE = GuiArtwork.CARD_HOVER;
    static final int INK = GuiArtwork.TEXT;
    static final int MUTED = GuiArtwork.MUTED;
    static final int ACCENT = GuiArtwork.ACCENT;
    static final int ERROR = 0xffffb1a6;

    final EventNetwork network;
    int left;
    int right;
    int top;
    int bottom;
    int inner;
    int contentTop;
    int contentEnd;

    private final Map<Integer, Runnable> actions = new HashMap<>();
    private final List<GuiTextField> boxes = new ArrayList<>();
    private final List<Caption> labels = new ArrayList<>();
    private final List<Icon> icons = new ArrayList<>();
    private final Map<Integer, String> hints = new HashMap<>();
    private boolean started;
    private String banner = "";
    private int bannerColor = MUTED;
    private Request pending;
    private Confirmation confirmation;

    private static final class Caption {
        final String text;
        final int x, y, width, color;

        Caption(String text, int x, int y, int width, int color) {
            this.text = text;
            this.x = x;
            this.y = y;
            this.width = width;
            this.color = color;
        }
    }

    private static final class Icon {
        final ItemStack stack;
        final int x, y;

        Icon(ItemStack stack, int x, int y) {
            this.stack = stack;
            this.x = x;
            this.y = y;
        }
    }

    private static final class Request {
        final UUID id = UUID.randomUUID();
        final Route route;
        final JsonObject input;
        final Consumer<JsonObject> response;
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        int retries;
        long retryAt;

        Request(Route route, JsonObject input, Consumer<JsonObject> response) {
            this.route = route;
            this.input = input;
            this.response = response;
        }
    }

    private static final class Confirmation {
        final String label;
        final Runnable action;

        Confirmation(String label, Runnable action) {
            this.label = label;
            this.action = action;
        }
    }

    EventScreen(EventNetwork network) {
        this.network = network;
    }

    @Override public final boolean doesGuiPauseGame() { return false; }

    @Override
    public final void initGui() {
        Keyboard.enableRepeatEvents(true);
        if (started) remember();
        int panelWidth = Math.min(620, width - 12);
        int panelHeight = Math.min(430, height - 12);
        left = (width - panelWidth) / 2;
        right = left + panelWidth;
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        inner = panelWidth - 20;
        contentTop = top + 50;
        contentEnd = bottom - 46;
        rebuild();
        if (!started) {
            started = true;
            start();
        }
    }

    @Override public void onGuiClosed() { Keyboard.enableRepeatEvents(false); }

    protected abstract void start();
    protected abstract String heading();
    protected abstract void layout();
    protected void remember() {}
    protected void scroll(int lines) {}
    protected boolean enter() { return false; }
    void invalidated() {}

    final void rebuild() {
        buttonList.clear();
        actions.clear();
        boxes.clear();
        labels.clear();
        icons.clear();
        hints.clear();
        if (confirmation == null) {
            layout();
        } else {
            int middle = top + (bottom - top) / 2;
            caption(confirmation.label, left + 10, middle - 27, inner, INK);
            int half = (inner - 5) / 2;
            button(tr("confirm"), left + 10, middle, half, () -> {
                Runnable action = confirmation.action;
                confirmation = null;
                rebuild();
                action.run();
            });
            button(tr("cancel"), left + 15 + half, middle, half, () -> {
                confirmation = null;
                rebuild();
            });
        }
    }

    final void open(GuiScreen screen) {
        remember();
        mc.displayGuiScreen(screen);
    }

    final void ask(String question, Runnable action) {
        remember();
        confirmation = new Confirmation(question, action);
        rebuild();
    }

    final void confirmed(Route route, JsonObject options, String question, Consumer<JsonObject> after) {
        request(route, options, response -> {
            if ("confirmation_required".equals(text(response, "code", ""))) {
                String token = text(response, "token", "");
                if (!token.isEmpty()) {
                    ask(question, () -> {
                        options.addProperty("confirm", token);
                        request(route, options, after);
                    });
                    return;
                }
            }
            after.accept(response);
        });
    }

    final boolean busy() { return pending != null; }
    final boolean confirming() { return confirmation != null; }

    final void request(Route route, JsonObject options, Consumer<JsonObject> response) {
        if (busy()) return;
        pending = new Request(route, options, response);
        banner = tr("loading");
        bannerColor = MUTED;
        transmit();
    }

    private void transmit() {
        Request current = pending;
        if (!network.send(current.route, current.id, current.input)) {
            pending = null;
            result("request_too_large", false);
        }
    }

    final void answer(UUID id, JsonObject response) {
        if (pending == null || !pending.id.equals(id)) return;
        Request current = pending;
        if ("too_many_requests".equals(text(response, "code", "")) && current.retries++ < 4) {
            long retry = Math.max(50, Math.min(3000, number(response, "retryAfter", 250)));
            current.retryAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(retry);
            return;
        }
        pending = null;
        if (EventNetwork.success(response)) clearBanner();
        else result(text(response, "code", "server_error"), false);
        current.response.accept(response);
    }

    final void result(String code, boolean ok) {
        banner = resultText(code);
        bannerColor = ok ? ACCENT : ERROR;
    }

    static String resultText(String code) {
        String key = "teamevents.result." + code;
        String translated = I18n.format(key);
        if (!translated.equals(key)) return translated;
        if (code.startsWith("invalid_")) {
            String field = "teamevents.ui.field_" + code.substring(8);
            String label = I18n.format(field);
            if (!label.equals(field)) return tr("invalid_field", label);
        }
        return tr("error_code", code);
    }

    final void clearBanner() { banner = ""; }

    @Override
    public void updateScreen() {
        for (GuiTextField box : boxes) box.updateCursorCounter();
        if (!busy()) return;
        long now = System.nanoTime();
        if (now - pending.until >= 0) {
            boolean mutation = pending.route.changesState;
            pending = null;
            result(mutation ? "mutation_timeout" : "request_timeout", false);
        } else if (pending.retryAt != 0 && now - pending.retryAt >= 0) {
            pending.retryAt = 0;
            transmit();
        }
    }

    final void caption(String text, int x, int y, int maxWidth, int color) {
        if (maxWidth > 0) labels.add(new Caption(text, x, y, maxWidth, color));
    }

    final GuiTextField input(String value, int x, int y, int fieldWidth, int limit) {
        GuiTextField box = new GuiTextField(fontRendererObj, x, y, Math.max(20, fieldWidth), 15);
        box.setMaxStringLength(limit);
        box.setTextColor(INK);
        box.setText(value);
        boxes.add(box);
        return box;
    }

    final GuiButton button(String label, int x, int y, int buttonWidth, Runnable action) {
        int id = actions.size();
        String shortLabel = clipped(label, buttonWidth - 8);
        GuiButton button = new FlatButton(id, x, y, buttonWidth, shortLabel, null);
        button.enabled = action != null;
        buttonList.add(button);
        actions.put(id, action);
        if (!shortLabel.equals(label)) hints.put(id, label);
        return button;
    }

    final void rowButton(String title, String subtitle, int x, int y, int width, Runnable action) {
        int id = actions.size();
        String shortTitle = clipped(title, width - 12);
        String shortDetails = clipped(subtitle, width - 12);
        FlatButton button = new FlatButton(id, x, y, width, shortTitle, shortDetails);
        button.enabled = action != null;
        buttonList.add(button);
        actions.put(id, action);
        if (!shortTitle.equals(title) || !shortDetails.equals(subtitle)) {
            hints.put(id, title + "  •  " + subtitle);
        }
    }

    final void accent(GuiButton button) {
        ((FlatButton) button).accent = true;
    }

    final void icon(String registryId, int damage, int x, int y) {
        if (registryId.isEmpty() || damage < 0 || !Item.itemRegistry.containsKey(registryId)) return;
        Object item = Item.itemRegistry.getObject(registryId);
        if (item instanceof Item) icons.add(new Icon(new ItemStack((Item) item, 1, damage), x, y));
    }

    final int leftContent() { return left + 10; }

    @Override
    public final void drawScreen(int mouseX, int mouseY, float delta) {
        drawDefaultBackground();
        GuiArtwork.rounded(left, top, right, bottom, 7, PAPER);
        GuiArtwork.rounded(left + 10, top + 8, left + 13, top + 20, 1, ACCENT);
        GuiArtwork.panel(left + 10, top + 25, right - 10, top + 26, LINE);
        fontRendererObj.drawStringWithShadow(clipped(heading(), inner - 8), left + 19, top + 10, INK);
        if (!banner.isEmpty()) {
            fontRendererObj.drawStringWithShadow(clipped(banner, inner), left + 10, bottom - 13, bannerColor);
        }
        for (Caption label : labels) {
            fontRendererObj.drawStringWithShadow(clipped(label.text, label.width), label.x, label.y, label.color);
        }
        for (GuiTextField box : boxes) box.drawTextBox();
        super.drawScreen(mouseX, mouseY, delta);
        for (Icon icon : icons) {
            net.minecraft.client.renderer.RenderHelper.enableGUIStandardItemLighting();
            itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), icon.stack, icon.x, icon.y);
            net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting();
        }
        if (!banner.isEmpty() && mouseX >= left + 10 && mouseX < right - 10 && mouseY >= bottom - 16
                && mouseY <= bottom && fontRendererObj.getStringWidth(banner) > inner) {
            tooltip(banner, mouseX, mouseY);
            return;
        }
        for (Icon icon : icons) {
            if (mouseX >= icon.x && mouseX < icon.x + 16 && mouseY >= icon.y && mouseY < icon.y + 16) {
                renderToolTip(icon.stack, mouseX, mouseY);
                return;
            }
        }
        for (Object value : buttonList) {
            GuiButton button = (GuiButton) value;
            String tooltip = hints.get(button.id);
            if (tooltip != null && mouseX >= button.xPosition && mouseX < button.xPosition + button.width
                    && mouseY >= button.yPosition && mouseY < button.yPosition + button.height) {
                tooltip(tooltip, mouseX, mouseY);
                return;
            }
        }
    }

    private void tooltip(String message, int x, int y) {
        drawHoveringText(fontRendererObj.listFormattedStringToWidth(message, Math.max(100, inner - 30)), x, y, fontRendererObj);
    }

    final String clipped(String value, int budget) {
        if (fontRendererObj.getStringWidth(value) <= budget) return value;
        return fontRendererObj.trimStringToWidth(value, Math.max(0, budget - fontRendererObj.getStringWidth("…"))) + "…";
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (!busy() && button.enabled) {
            Runnable action = actions.get(button.id);
            if (action != null) action.run();
        }
    }

    @Override
    protected void mouseClicked(int x, int y, int button) {
        if (busy()) return;
        for (GuiTextField box : boxes) box.mouseClicked(x, y, button);
        super.mouseClicked(x, y, button);
    }

    @Override
    protected void keyTyped(char character, int code) {
        if (code == Keyboard.KEY_ESCAPE && confirmation != null) {
            confirmation = null;
            rebuild();
            return;
        }
        if (busy() && code != Keyboard.KEY_ESCAPE) return;
        if (confirmation == null && (code == Keyboard.KEY_RETURN || code == Keyboard.KEY_NUMPADENTER) && enter()) return;
        for (GuiTextField box : boxes) if (box.textboxKeyTyped(character, code)) return;
        super.keyTyped(character, code);
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int delta = Mouse.getEventDWheel();
        if (delta != 0 && !busy() && confirmation == null) scroll(delta > 0 ? -1 : 1);
    }

    static String tr(String name, Object... args) {
        return I18n.format("teamevents.ui." + name, args);
    }

    static String name(String value) {
        return translate("teamevents.enum." + value.toLowerCase(java.util.Locale.ROOT), value.replace('_', ' '));
    }

    static String translate(String key, String fallback) {
        String translated = I18n.format(key);
        return translated.equals(key) ? fallback : translated;
    }

    private final class FlatButton extends GuiButton {
        private final String details;
        private boolean accent;

        FlatButton(int id, int x, int y, int width, String text, String details) {
            super(id, x, y, width, details == null ? 18 : 20, text);
            this.details = details;
        }

        @Override
        public void drawButton(Minecraft client, int x, int y) {
            if (!visible) return;
            field_146123_n = x >= xPosition && x < xPosition + width && y >= yPosition && y < yPosition + height;
            int color = enabled && field_146123_n && !busy() ? LINE : CARD;
            GuiArtwork.rounded(xPosition, yPosition, xPosition + width, yPosition + height, 3, color);
            if (accent) GuiArtwork.rounded(xPosition + 3, yPosition + 4, xPosition + 5, yPosition + height - 4, 1, ACCENT);
            if (details != null) {
                int titleY = yPosition + (details.isEmpty() ? 6 : 2);
                client.fontRenderer.drawStringWithShadow(displayString, xPosition + 6, titleY, INK);
                if (!details.isEmpty()) client.fontRenderer.drawStringWithShadow(details, xPosition + 6, yPosition + 11, MUTED);
            } else {
                drawCenteredString(client.fontRenderer, displayString, xPosition + width / 2, yPosition + 5,
                        !enabled || busy() ? MUTED : accent ? ACCENT : INK);
            }
        }
    }
}
