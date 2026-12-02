package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumChatFormatting;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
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

    private static final int PANEL_INSET = 12;
    private static final int FIELD_HEIGHT = 16;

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
        fontRendererObj = GuiArtwork.font(mc.fontRenderer);
        int panelWidth = Math.min(620, width - 12);
        int panelHeight = Math.min(430, height - 12);
        left = (width - panelWidth) / 2;
        right = left + panelWidth;
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        inner = panelWidth - 2 * PANEL_INSET;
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
            List<String> question = wrap(confirmation.label, inner);
            int y = middle - 9 - question.size() * lineHeight();
            for (String line : question) {
                caption(line, leftContent(), y, inner, INK);
                y += lineHeight();
            }
            int half = (inner - 5) / 2;
            button(tr("confirm"), leftContent(), middle, half, () -> {
                Runnable action = confirmation.action;
                confirmation = null;
                rebuild();
                action.run();
            });
            button(tr("cancel"), leftContent() + 5 + half, middle, half, () -> {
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
        GuiTextField box = new ThemedField(fontRendererObj, x, y, Math.max(20, fieldWidth));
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
        String shortTitle = clipped(title, width - 14);
        String shortDetails = clipped(subtitle, width - 14);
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

    final int leftContent() { return left + PANEL_INSET; }
    final int rightContent() { return right - PANEL_INSET; }
    final int textHeight() { return fontRendererObj.FONT_HEIGHT; }
    final int lineHeight() { return textHeight() + 3; }
    final int rowHeight() { return Math.max(24, 2 * textHeight() + 6); }
    final int rowStep() { return rowHeight() + 4; }

    final List<String> wrap(String value, int width) {
        return fontRendererObj.listFormattedStringToWidth(value, width);
    }

    @Override
    public final void drawScreen(int mouseX, int mouseY, float delta) {
        drawDefaultBackground();
        GuiArtwork.rounded(left, top, right, bottom, 8, PAPER);
        GuiArtwork.rounded(leftContent(), top + 8, leftContent() + 3, top + 20, 1, ACCENT);
        GuiArtwork.rounded(leftContent(), top + 25, rightContent(), top + 26, 0.5F, LINE);
        fontRendererObj.drawString(clipped(heading(), inner - 28), leftContent() + 9,
                top + 14 - textHeight() / 2, INK);
        if (!banner.isEmpty()) {
            fontRendererObj.drawString(clipped(banner, inner), leftContent(), bottom - 5 - textHeight(), bannerColor);
        }
        for (Caption label : labels) {
            fontRendererObj.drawString(clipped(label.text, label.width), label.x, label.y, label.color);
        }
        for (GuiTextField box : boxes) box.drawTextBox();
        super.drawScreen(mouseX, mouseY, delta);
        for (Icon icon : icons) {
            GuiArtwork.rounded(icon.x - 2, icon.y - 2, icon.x + 18, icon.y + 18, 5, CARD);
            net.minecraft.client.renderer.RenderHelper.enableGUIStandardItemLighting();
            itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), icon.stack, icon.x, icon.y);
            net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting();
        }
        if (!banner.isEmpty() && mouseX >= leftContent() && mouseX < rightContent() && mouseY >= bottom - 6 - textHeight()
                && mouseY <= bottom && fontRendererObj.getStringWidth(banner) > inner) {
            tooltip(banner, mouseX, mouseY);
            return;
        }
        for (Icon icon : icons) {
            if (mouseX >= icon.x && mouseX < icon.x + 16 && mouseY >= icon.y && mouseY < icon.y + 16) {
                List<String> itemLines = icon.stack.getTooltip(mc.thePlayer, mc.gameSettings.advancedItemTooltips);
                List<String> styledLines = new ArrayList<>();
                for (int i = 0; i < itemLines.size(); i++) {
                    EnumChatFormatting color = i == 0 ? icon.stack.getRarity().rarityColor : EnumChatFormatting.GRAY;
                    styledLines.addAll(wrap(color + itemLines.get(i), Math.max(100, inner - 30)));
                }
                tooltip(styledLines, mouseX, mouseY);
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
        for (Caption label : labels) {
            if (mouseX >= label.x && mouseX < label.x + label.width
                    && mouseY >= label.y && mouseY < label.y + textHeight()
                    && fontRendererObj.getStringWidth(label.text) > label.width) {
                tooltip(label.text, mouseX, mouseY);
                return;
            }
        }
    }

    private void tooltip(String message, int x, int y) {
        tooltip(wrap(message, Math.max(100, inner - 30)), x, y);
    }

    private void tooltip(List<String> lines, int x, int y) {
        if (lines.isEmpty()) return;
        int padding = 6;
        int maxLines = Math.max(1, (height - 2 * padding - 4) / lineHeight());
        if (lines.size() > maxLines) lines = lines.subList(0, maxLines);
        int contentHeight = lines.size() * lineHeight() - 3;
        int contentWidth = 0;
        for (String line : lines) contentWidth = Math.max(contentWidth, fontRendererObj.getStringWidth(line));
        int tooltipWidth = contentWidth + 2 * padding;
        int tooltipHeight = contentHeight + 2 * padding;
        int tooltipX = Math.max(2, Math.min(x + 11, width - tooltipWidth - 2));
        int tooltipY = Math.max(2, Math.min(y - 10, height - tooltipHeight - 2));
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT);
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_LIGHTING);
            GuiArtwork.rounded(tooltipX, tooltipY, tooltipX + tooltipWidth, tooltipY + tooltipHeight, 5, LINE);
            GuiArtwork.rounded(tooltipX + 1, tooltipY + 1, tooltipX + tooltipWidth - 1,
                    tooltipY + tooltipHeight - 1, 4, CARD);
            for (int i = 0; i < lines.size(); i++) {
                fontRendererObj.drawString(lines.get(i), tooltipX + padding, tooltipY + padding + i * lineHeight(), INK);
            }
        } finally {
            GL11.glPopAttrib();
        }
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

    private static final class ThemedField extends GuiTextField {
        private static final int PADDING = 5;

        private final int fullX;
        private final int fullWidth;
        private final int textOffset;

        ThemedField(FontRenderer font, int x, int y, int width) {
            super(font, x + PADDING, y, width - 2 * PADDING, FIELD_HEIGHT);
            fullX = x;
            fullWidth = width;
            textOffset = Math.max(0, (FIELD_HEIGHT - font.FONT_HEIGHT) / 2);
            setEnableBackgroundDrawing(false);
            setDisabledTextColour(MUTED);
        }

        @Override
        public void drawTextBox() {
            if (!getVisible()) return;
            int y = yPosition;
            GuiArtwork.rounded(fullX, y, fullX + fullWidth, y + height, 4, isFocused() ? ACCENT : LINE);
            GuiArtwork.rounded(fullX + 1, y + 1, fullX + fullWidth - 1, y + height - 1, 3, PAPER);
            yPosition = y + textOffset;
            try {
                super.drawTextBox();
            } finally {
                yPosition = y;
            }
        }

        @Override
        public void mouseClicked(int x, int y, int button) {
            boolean within = x >= fullX && x < fullX + fullWidth && y >= yPosition && y < yPosition + height;
            int target = within ? Math.max(xPosition, Math.min(x, xPosition + width - 1)) : x;
            super.mouseClicked(target, y, button);
        }
    }

    private final class FlatButton extends GuiButton {
        private final String details;
        private boolean accent;

        FlatButton(int id, int x, int y, int width, String text, String details) {
            super(id, x, y, width, details == null ? 18 : EventScreen.this.rowHeight(), text);
            this.details = details;
        }

        @Override
        public void drawButton(Minecraft client, int x, int y) {
            if (!visible) return;
            field_146123_n = x >= xPosition && x < xPosition + width && y >= yPosition && y < yPosition + height;
            int color = enabled && field_146123_n && !busy() ? LINE : CARD;
            GuiArtwork.rounded(xPosition, yPosition, xPosition + width, yPosition + height, 5, color);
            if (accent) GuiArtwork.rounded(xPosition + 3, yPosition + 4, xPosition + 5, yPosition + height - 4, 1, ACCENT);
            int centerY = yPosition + (height - textHeight()) / 2;
            if (details != null) {
                int titleY = details.isEmpty() ? centerY : yPosition + (height - 2 * textHeight() - 1) / 2;
                fontRendererObj.drawString(displayString, xPosition + 7, titleY, INK);
                if (!details.isEmpty()) fontRendererObj.drawString(details, xPosition + 7, titleY + lineHeight() - 2, MUTED);
            } else {
                int labelX = xPosition + (width - fontRendererObj.getStringWidth(displayString)) / 2;
                fontRendererObj.drawString(displayString, labelX, centerY,
                        !enabled || busy() ? MUTED : accent ? ACCENT : INK);
            }
        }
    }
}
