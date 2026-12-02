package ru.spark108.teamevents.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import org.lwjgl.input.Keyboard;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.util.concurrent.TimeUnit;

import static ru.spark108.teamevents.network.ViewData.with;

final class TeamInvitePopup extends EventScreen {
    final GuiScreen parent;
    final String teamId;
    private final String inviter;
    private final boolean parentRepeat = Keyboard.areRepeatEventsEnabled();
    private final long expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);

    TeamInvitePopup(EventNetwork network, GuiScreen parent, String teamId, String inviter) {
        super(network);
        this.parent = parent;
        this.teamId = teamId;
        this.inviter = inviter;
    }

    void show(Minecraft client) {
        if (parent == null) {
            client.displayGuiScreen(this);
        } else {
            // Keep the underlying screen initialized, including an open inventory or an editor draft.
            client.currentScreen = this;
            setWorldAndResolution(client, parent.width, parent.height);
        }
    }

    @Override protected boolean centeredDialog() { return true; }
    @Override protected int navigationRows() { return 0; }
    @Override protected void start() {}
    @Override protected String heading() { return tr("team_invite_popup"); }

    @Override
    protected void drawBackdrop(float delta) {
        if (parent != null) {
            if (parent.width != width || parent.height != height) parent.setWorldAndResolution(mc, width, height);
            parent.drawScreen(-1, -1, delta);
        }
        super.drawBackdrop(delta);
    }

    @Override
    protected void layout() {
        int y = contentTop;
        for (String line : wrap(tr("team_invite_from", inviter), inner)) {
            caption(line, leftContent(), y, inner, INK);
            y += lineHeight();
        }
        int half = (inner - gap()) / 2;
        accent(button(tr("accept"), leftContent(), footerY(), half, () -> respond(Route.ACCEPT)));
        button(tr("decline"), leftContent() + half + gap(), footerY(), inner - half - gap(),
                () -> respond(Route.DECLINE));
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        if (!busy() && System.nanoTime() >= expires) dismiss();
    }

    @Override
    protected void keyTyped(char character, int code) {
        if (code == Keyboard.KEY_ESCAPE) {
            if (!busy()) dismiss();
        } else {
            super.keyTyped(character, code);
        }
    }

    private void respond(Route route) {
        request(route, with("teamId", teamId), result -> {
            if (EventNetwork.success(result)) dismiss();
        });
    }

    private void dismiss() {
        if (mc.currentScreen != this) return;
        if (parent == null) {
            open(null);
        } else {
            onGuiClosed();
            mc.currentScreen = parent;
            Keyboard.enableRepeatEvents(parentRepeat);
        }
    }
}
