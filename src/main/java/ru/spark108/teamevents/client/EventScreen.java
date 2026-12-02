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
import java.util.function.IntConsumer;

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
    private static final int MUTED_ROW = 0xFF171B24;
    private static final int MUTED_ROW_HOVER = 0xFF222733;
    private static final int MUTED_ROW_DETAILS = 0xFF828A9D;

    final EventNetwork network;
    int inner;
    private int frameLeft, frameTop, frameBottom;
    private int inset;
    private int headerHeight;
    private int footer;
    private boolean compact;
    private boolean clippingBody;
    private int bodyBottom;
    int contentTop;
    int contentEnd;

    private final Map<Integer, Runnable> actions = new HashMap<>();
    private final List<GuiTextField> boxes = new ArrayList<>();
    private final List<TextArea> textAreas = new ArrayList<>();
    private final List<Caption> labels = new ArrayList<>();
    private final List<Surface> surfaces = new ArrayList<>();
    private final List<Icon> icons = new ArrayList<>();
    private final Map<Integer, String> hints = new HashMap<>();
    private boolean started;
    private String banner = "";
    private int bannerColor = MUTED;
    private Request pending;
    private Confirmation confirmation;
    private Dropdown dropdown;
    private ScrollTrack scrollTrack;
    private int scrollRail;
    private IntConsumer scrollTo;
    private int scrollGrab = -1;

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

    private static final class Surface {
        final int left, top, right, bottom, color;

        Surface(int left, int top, int right, int bottom, int color) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.color = color;
        }
    }

    private static final class Icon {
        final ItemStack stack;
        final int x, y;
        final boolean muted;

        Icon(ItemStack stack, int x, int y, boolean muted) {
            this.stack = stack;
            this.x = x;
            this.y = y;
            this.muted = muted;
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

    private static final class Dropdown {
        final GuiButton anchor;
        final List<Map.Entry<String, Runnable>> items;
        final int left, top, width, rowHeight, padding;

        Dropdown(GuiButton anchor, Map<String, Runnable> items, int left, int top, int width, int rowHeight, int padding) {
            this.anchor = anchor;
            this.items = new ArrayList<>(items.entrySet());
            this.left = left;
            this.top = top;
            this.width = width;
            this.rowHeight = rowHeight;
            this.padding = padding;
        }

        int bottom() { return top + 2 * padding + rowHeight * items.size(); }

        boolean contains(int x, int y) {
            return x >= left && x < left + width && y >= top && y < bottom();
        }

        int itemAt(int y) {
            int relativeY = y - top - padding;
            return relativeY >= 0 && relativeY < rowHeight * items.size() ? relativeY / rowHeight : -1;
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
        compact = height < 360 || width < 450;
        int margin = Math.max(8, Math.min(20, Math.round(Math.min(width, height) * 0.03F)));
        boolean dialog = centeredDialog();
        frameLeft = dialog ? Math.max(margin, (width - 320) / 2) : margin;
        frameTop = dialog ? Math.max(margin, (height - 156) / 2) : margin;
        frameBottom = height - frameTop;
        inset = frameLeft + (dialog ? 14 : (compact ? 12 : 18) + 7);
        inner = width - 2 * inset;
        headerHeight = frameTop + (dialog ? 34 : compact ? 35 : 56);
        contentTop = navigationY() + navigationRows() * buttonStep();
        footer = frameBottom - (textHeight() + 2 * gap()) - buttonHeight();
        contentEnd = footer - gap();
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
    protected void scroll(int lines, int x, int y) { scroll(lines); }
    protected boolean enter() { return false; }
    protected int navigationRows() { return 1; }
    protected int panelTop() { return contentTop; }
    protected boolean centeredDialog() { return false; }
    protected void drawBackdrop(float delta) { drawRect(0, 0, width, height, GuiArtwork.BACKDROP); }
    void invalidated() {}

    final void rebuild() {
        dropdown = null;
        buttonList.clear();
        actions.clear();
        boxes.clear();
        textAreas.clear();
        labels.clear();
        surfaces.clear();
        icons.clear();
        hints.clear();
        scrollTrack = null;
        scrollTo = null;
        if (confirmation == null) {
            layout();
        } else {
            int middle = height / 2;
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
        else if ("invite_cooldown".equals(text(response, "code", ""))) {
            banner = I18n.format("teamevents.result.invite_cooldown", number(response, "seconds", 1));
            bannerColor = ERROR;
        } else result(text(response, "code", "server_error"), false);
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
        if (maxWidth > 0 && withinBody(y, textHeight())) labels.add(new Caption(text, x, y, maxWidth, color));
    }

    final void surface(int left, int top, int right, int bottom, int color) {
        if (right > left && bottom > top) surfaces.add(new Surface(left, top, right, bottom, color));
    }

    final GuiTextField input(String value, int x, int y, int fieldWidth, int limit) {
        GuiTextField box = new ThemedField(fontRendererObj, x, y, Math.max(20, fieldWidth), fieldHeight());
        box.setVisible(withinBody(y, fieldHeight()));
        box.setMaxStringLength(limit);
        box.setTextColor(INK);
        box.setText(value);
        boxes.add(box);
        return box;
    }

    final TextArea textArea(String value, int x, int y, int width, int height, int limit,
                            boolean allowLineBreaks, TextArea.State state) {
        TextArea box = new TextArea(fontRendererObj, x, y, width, height, lineHeight(),
                value, limit, allowLineBreaks, withinBody(y, height), state);
        textAreas.add(box);
        return box;
    }

    final GuiButton button(String label, int x, int y, int buttonWidth, Runnable action) {
        int id = actions.size();
        String shortLabel = clipped(label, buttonWidth - 8);
        GuiButton button = new FlatButton(id, x, y, buttonWidth, shortLabel, null);
        addButton(button, action);
        if (!shortLabel.equals(label)) hints.put(id, label);
        return button;
    }

    final void rowButton(String title, String subtitle, String reward, int x, int y, int width, boolean muted, Runnable action) {
        int id = actions.size();
        String shortTitle = clipped(title, width - 14);
        String shortReward = clipped(reward, (width - 14) / 3);
        int rewardSpace = shortReward.isEmpty() ? 0 : textWidth(shortReward) + gap();
        String shortDetails = clipped(subtitle, width - 14 - rewardSpace);
        FlatButton button = new FlatButton(id, x, y, width, shortTitle, shortDetails);
        button.reward = shortReward;
        button.muted = muted;
        addButton(button, action);
        if (!shortTitle.equals(title) || !shortDetails.equals(subtitle) || !shortReward.equals(reward)) {
            hints.put(id, title + "  •  " + subtitle + (reward.isEmpty() ? "" : "  •  " + reward));
        }
    }

    final void memberCard(String player, String role, boolean leader, LemonTabRanks.Rank rank,
                          int x, int y, int width, int height, Consumer<GuiButton> action) {
        int id = actions.size();
        String label = clipped(player, width - TeamMemberButton.textInset(height) - 7);
        GuiButton button = new TeamMemberButton(id, x, y, width, height, player, label, role, leader,
                fontRendererObj, rank, this::busy);
        addButton(button, action == null ? null : () -> action.accept(button));
        if (!label.equals(player)) hints.put(id, role.isEmpty() ? player : player + "  •  " + role);
    }

    final void showDropdown(GuiButton anchor, Map<String, Runnable> items) {
        int padding = Math.max(4, gap() / 2);
        int rowHeight = textHeight() + 2 * padding + 2;
        int menuWidth = 0;
        for (String label : items.keySet()) menuWidth = Math.max(menuWidth, textWidth(label));
        menuWidth = Math.min(inner, menuWidth + 4 * padding);
        int left = Math.min(anchor.xPosition, rightContent() - menuWidth);
        int menuHeight = items.size() * rowHeight + 2 * padding;
        int below = anchor.yPosition + anchor.height + padding;
        int above = anchor.yPosition - padding - menuHeight;
        int top = below + menuHeight <= contentEnd ? below : Math.max(contentTop, above);
        dropdown = new Dropdown(anchor, items, left, top, menuWidth, rowHeight, padding);
    }

    private void addButton(GuiButton button, Runnable action) {
        button.enabled = action != null;
        button.visible = withinBody(button.yPosition, button.height);
        buttonList.add(button);
        actions.put(button.id, action);
    }

    final void accent(GuiButton button) {
        ((FlatButton) button).accent = true;
    }

    final void filledAccent(GuiButton button) {
        ((FlatButton) button).filledAccent = true;
    }

    final void navigationTab(String label, int x, int y, int width, boolean selected, Runnable action) {
        FlatButton tab = (FlatButton) button(label, x, y, width, action);
        tab.navigation = true;
        tab.accent = selected;
    }

    final void icon(String registryId, int damage, int x, int y, boolean muted) {
        ItemStack stack = itemStack(registryId, damage);
        if (stack != null) icons.add(new Icon(stack, x, y, muted));
    }

    final void icon(ItemStack stack, int x, int y) {
        if (stack != null) icons.add(new Icon(stack, x, y, false));
    }

    static ItemStack itemStack(String registryId, int damage) {
        if (registryId.isEmpty() || damage < 0 || !Item.itemRegistry.containsKey(registryId)) return null;
        Object item = Item.itemRegistry.getObject(registryId);
        return item instanceof Item ? new ItemStack((Item) item, 1, damage) : null;
    }

    final int leftContent() { return inset; }
    final int rightContent() { return width - inset; }
    final int navigationY() { return headerHeight + gap(); }
    final int footerY() { return footer; }
    final int gap() { return compact ? 5 : 8; }
    final int textWidth(String text) { return fontRendererObj.getStringWidth(text); }
    final int textHeight() { return fontRendererObj.FONT_HEIGHT; }
    final int lineHeight() { return textHeight() + (compact ? 5 : 7); }
    final int buttonHeight() { return compact ? 22 : 30; }
    final int buttonStep() { return buttonHeight() + gap(); }
    final int fieldHeight() { return compact ? 20 : 26; }
    final int areaHeight() { return (compact ? 3 : 5) * lineHeight() + 12; }
    final int fieldOffset() { return textHeight() + gap(); }
    final int fieldStep() { return fieldOffset() + fieldHeight() + gap(); }
    final int rowHeight() { return Math.max(compact ? 30 : 40, 2 * textHeight() + 8); }
    final int rowStep() { return rowHeight() + gap(); }
    final int iconSize() { return compact ? 20 : 24; }

    final void headingIcon(String registryId, int damage) {
        headingIcon(itemStack(registryId, damage));
    }

    final void headingIcon(ItemStack stack) {
        icon(stack, rightContent() - iconSize() - 3, (frameTop + headerHeight - iconSize()) / 2);
    }

    final void beginBody() {
        clippingBody = true;
        bodyBottom = Integer.MIN_VALUE;
    }

    final int endBody() {
        clippingBody = false;
        return bodyBottom;
    }

    private boolean withinBody(int y, int elementHeight) {
        if (!clippingBody) return true;
        bodyBottom = Math.max(bodyBottom, y + elementHeight);
        return y >= contentTop && y + elementHeight <= contentEnd;
    }

    final void scrollIndicator(int offset, int shown, int total, int start, int end, IntConsumer change) {
        scrollIndicator(offset, shown, total, start, end, rightContent() + 3, change);
    }

    final void scrollIndicator(int offset, int shown, int total, int start, int end, int rail, IntConsumer change) {
        scrollTrack = ScrollTrack.create(start, end, offset, shown, total);
        scrollRail = rail;
        scrollTo = change;
    }

    private boolean onScrollTrack(int x, int y) {
        return scrollTrack != null && x >= scrollRail - 3 && x < scrollRail + 7 && scrollTrack.contains(y);
    }

    final List<String> wrap(String value, int width) {
        return fontRendererObj.listFormattedStringToWidth(value, width);
    }

    @Override
    public final void drawScreen(int mouseX, int mouseY, float delta) {
        drawBackdrop(delta);
        GuiArtwork.surface(frameLeft, frameTop, width - frameLeft, frameBottom,
                16, PAPER, GuiArtwork.FRAME_OUTLINE);
        if (!centeredDialog()) {
            GuiArtwork.surface(leftContent() - 7, panelTop() - gap() / 2,
                    rightContent() + 10, frameBottom - 4, 12, GuiArtwork.TABLE_SURFACE, GuiArtwork.TABLE_OUTLINE);
        }
        float titleScale = compact || centeredDialog() ? 1.15F : 1.5F;
        FontRenderer titleFont = GuiArtwork.headingFont(mc.fontRenderer);
        String title = clipped(titleFont, heading(), (int) ((inner - iconSize() - 18) / titleScale));
        int titleY = (frameTop + headerHeight - (int) (titleFont.FONT_HEIGHT * titleScale)) / 2;
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(leftContent(), titleY, 0);
            GL11.glScalef(titleScale, titleScale, 1);
            titleFont.drawString(title, 0, 0, INK);
        } finally {
            GL11.glPopMatrix();
        }
        if (!banner.isEmpty()) {
            fontRendererObj.drawString(clipped(banner, inner), leftContent(), frameBottom - gap() - textHeight(), bannerColor);
        }
        if (scrollTrack != null) {
            int rail = scrollRail;
            GuiArtwork.rounded(rail, scrollTrack.top, rail + 4, scrollTrack.bottom, 2, CARD);
            GuiArtwork.rounded(rail, scrollTrack.thumbTop, rail + 4, scrollTrack.thumbBottom, 2,
                    scrollGrab >= 0 || onScrollTrack(mouseX, mouseY) ? ACCENT : MUTED);
        }
        for (Surface surface : surfaces) {
            GuiArtwork.panel(surface.left, surface.top, surface.right, surface.bottom, surface.color);
        }
        for (Caption label : labels) {
            fontRendererObj.drawString(clipped(label.text, label.width), label.x, label.y, label.color);
        }
        for (GuiTextField box : boxes) box.drawTextBox();
        for (TextArea area : textAreas) area.draw();
        super.drawScreen(mouseX, mouseY, delta);
        for (Icon icon : icons) drawIcon(icon);
        if (dropdown != null) {
            drawDropdown(mouseX, mouseY);
            if (dropdown.contains(mouseX, mouseY)) return;
        }
        if (!banner.isEmpty() && mouseX >= leftContent() && mouseX < rightContent()
                && mouseY >= frameBottom - gap() - textHeight() && mouseY < frameBottom
                && fontRendererObj.getStringWidth(banner) > inner) {
            tooltip(banner, mouseX, mouseY);
            return;
        }
        for (Icon icon : icons) {
            if (mouseX >= icon.x && mouseX < icon.x + iconSize() && mouseY >= icon.y && mouseY < icon.y + iconSize()) {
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
            if (button.visible && tooltip != null && mouseX >= button.xPosition && mouseX < button.xPosition + button.width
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

    private void drawIcon(Icon icon) {
        int size = iconSize();
        GuiArtwork.rounded(icon.x - 3, icon.y - 3, icon.x + size + 3, icon.y + size + 3, 5, icon.muted ? MUTED_ROW : CARD);
        net.minecraft.client.renderer.RenderHelper.enableGUIStandardItemLighting();
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(icon.x, icon.y, 0);
            GL11.glScalef(size / 16F, size / 16F, 1);
            itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), icon.stack, 0, 0);
        } finally {
            GL11.glPopMatrix();
            net.minecraft.client.renderer.RenderHelper.disableStandardItemLighting();
        }
        if (icon.muted) {
            GL11.glPushAttrib(GL11.GL_ENABLE_BIT);
            try {
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                drawRect(icon.x, icon.y, icon.x + size, icon.y + size, 0x60171B24);
            } finally {
                GL11.glPopAttrib();
            }
        }
    }

    private void drawDropdown(int mouseX, int mouseY) {
        Dropdown menu = dropdown;
        int hovered = menu.contains(mouseX, mouseY) ? menu.itemAt(mouseY) : -1;
        int textBudget = menu.width - 4 * menu.padding;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT);
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_LIGHTING);
            GuiArtwork.surface(menu.left, menu.top, menu.left + menu.width, menu.bottom(), 6,
                    PAPER | 0xFF000000, GuiArtwork.TABLE_OUTLINE);
            for (int i = 0; i < menu.items.size(); i++) {
                int y = menu.top + menu.padding + i * menu.rowHeight;
                if (i == hovered) {
                    GuiArtwork.rounded(menu.left + menu.padding, y, menu.left + menu.width - menu.padding,
                            y + menu.rowHeight, 4, LINE);
                }
                String label = menu.items.get(i).getKey();
                fontRendererObj.drawString(clipped(label, textBudget), menu.left + 2 * menu.padding,
                        y + (menu.rowHeight - textHeight()) / 2, INK);
            }
        } finally {
            GL11.glPopAttrib();
        }
        if (hovered >= 0) {
            String label = menu.items.get(hovered).getKey();
            if (textWidth(label) > textBudget) tooltip(label, mouseX, mouseY);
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
        int contentHeight = (lines.size() - 1) * lineHeight() + textHeight();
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
        return clipped(fontRendererObj, value, budget);
    }

    private static String clipped(FontRenderer font, String value, int budget) {
        if (font.getStringWidth(value) <= budget) return value;
        String suffix = font.getStringWidth("…") > 0 ? "…" : "...";
        return font.trimStringToWidth(value, Math.max(0, budget - font.getStringWidth(suffix))) + suffix;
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
        if (dropdown != null) {
            Dropdown active = dropdown;
            if (active.contains(x, y)) {
                int item = active.itemAt(y);
                if (button == 0 && item >= 0) {
                    dropdown = null;
                    active.anchor.func_146113_a(mc.getSoundHandler());
                    active.items.get(item).getValue().run();
                }
                return;
            }
            dropdown = null;
            if (button == 0 && active.anchor.mousePressed(mc, x, y)) return;
        }
        for (GuiTextField box : boxes) if (box.getVisible()) box.mouseClicked(x, y, button);
        for (TextArea area : textAreas) area.mouseDown(x, y, button);
        if (button == 0 && onScrollTrack(x, y)) {
            if (scrollTrack.onThumb(y)) scrollGrab = y - scrollTrack.thumbTop;
            else scrollTo.accept(scrollTrack.pageAt(y));
            return;
        }
        super.mouseClicked(x, y, button);
    }

    @Override
    protected void mouseClickMove(int x, int y, int button, long elapsed) {
        if (busy()) return;
        if (button == 0 && scrollGrab >= 0 && scrollTrack != null) {
            scrollTo.accept(scrollTrack.dragTo(y, scrollGrab));
            return;
        }
        for (TextArea area : textAreas) if (area.mouseDrag(x, y, button)) return;
        super.mouseClickMove(x, y, button, elapsed);
    }

    @Override
    protected void mouseMovedOrUp(int x, int y, int button) {
        if (button == 0) scrollGrab = -1;
        for (TextArea area : textAreas) area.mouseUp(button);
        super.mouseMovedOrUp(x, y, button);
    }

    @Override
    protected void keyTyped(char character, int code) {
        if (code == Keyboard.KEY_ESCAPE && dropdown != null) {
            dropdown = null;
            return;
        }
        if (code == Keyboard.KEY_ESCAPE && confirmation != null) {
            confirmation = null;
            rebuild();
            return;
        }
        if (busy() && code != Keyboard.KEY_ESCAPE) return;
        for (TextArea area : textAreas) if (area.keyTyped(character, code)) return;
        if (confirmation == null && (code == Keyboard.KEY_RETURN || code == Keyboard.KEY_NUMPADENTER) && enter()) return;
        for (GuiTextField box : boxes) if (box.getVisible() && box.textboxKeyTyped(character, code)) return;
        super.keyTyped(character, code);
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int delta = Mouse.getEventDWheel();
        if (delta == 0 || busy() || confirmation != null) return;
        dropdown = null;
        int direction = delta > 0 ? -1 : 1;
        int x = Mouse.getEventX() * width / mc.displayWidth;
        int y = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        for (TextArea area : textAreas) if (area.wheel(x, y, direction)) return;
        scroll(direction, x, y);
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

        ThemedField(FontRenderer font, int x, int y, int width, int height) {
            super(font, x + PADDING, y, width - 2 * PADDING, height);
            fullX = x;
            fullWidth = width;
            textOffset = Math.max(0, (height - font.FONT_HEIGHT) / 2);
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
        private String reward = "";
        private boolean muted;
        private boolean accent;
        private boolean navigation;
        private boolean filledAccent;

        FlatButton(int id, int x, int y, int width, String text, String details) {
            super(id, x, y, width, details == null ? EventScreen.this.buttonHeight() : EventScreen.this.rowHeight(), text);
            this.details = details;
        }

        @Override
        public void drawButton(Minecraft client, int x, int y) {
            if (!visible) return;
            field_146123_n = x >= xPosition && x < xPosition + width && y >= yPosition && y < yPosition + height;
            if (navigation) {
                int baseline = yPosition + height - 1;
                drawRect(xPosition, baseline, xPosition + width, baseline + 1,
                        accent ? GuiArtwork.TAB_ACTIVE : GuiArtwork.TAB_RULE);
                int labelX = xPosition + (width - fontRendererObj.getStringWidth(displayString)) / 2;
                int labelY = yPosition + (height - textHeight()) / 2;
                fontRendererObj.drawString(displayString, labelX, labelY,
                        accent ? GuiArtwork.TAB_ACTIVE : field_146123_n && !busy() ? INK : MUTED);
                return;
            }
            boolean available = enabled && !busy();
            boolean hovered = available && field_146123_n;
            int color = muted ? (hovered ? MUTED_ROW_HOVER : MUTED_ROW) : (hovered ? LINE : CARD);
            if (filledAccent) color = !available ? 0xFF414349 : hovered ? 0xFFFFEC78 : ACCENT;
            GuiArtwork.rounded(xPosition, yPosition, xPosition + width, yPosition + height, 5, color);
            if (accent) GuiArtwork.rounded(xPosition + 3, yPosition + 4, xPosition + 5, yPosition + height - 4, 1, ACCENT);
            int centerY = yPosition + (height - textHeight()) / 2;
            if (details != null) {
                int titleY = details.isEmpty() && reward.isEmpty() ? centerY : yPosition + (height - 2 * textHeight() - 1) / 2;
                fontRendererObj.drawString(displayString, xPosition + 7, titleY, muted ? MUTED : INK);
                int subtitleY = titleY + textHeight() + 3;
                if (!details.isEmpty()) fontRendererObj.drawString(details, xPosition + 7, subtitleY, muted ? MUTED_ROW_DETAILS : MUTED);
                if (!reward.isEmpty()) {
                    fontRendererObj.drawString(reward, xPosition + width - 7 - textWidth(reward), subtitleY, ACCENT);
                }
            } else {
                int labelX = xPosition + (width - fontRendererObj.getStringWidth(displayString)) / 2;
                if (filledAccent && available) {
                    fontRendererObj.drawStringWithShadow(displayString, labelX, centerY, 0xFFFFFFFF);
                } else {
                    fontRendererObj.drawString(displayString, labelX, centerY, !available ? MUTED : accent ? ACCENT : INK);
                }
            }
        }
    }
}
