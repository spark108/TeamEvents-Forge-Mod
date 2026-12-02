package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import ru.spark108.teamevents.command.EventCommand;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.text;

public final class ClientUi {
    private final EventNetwork network;
    private final KeyBinding openChallenges = new KeyBinding("teamevents.key.open", Keyboard.KEY_K, "teamevents.key.category");
    private final Map<String, String> invitations = new LinkedHashMap<>();
    private JsonObject deferredOpen;
    private boolean wasOpen;

    private ClientUi(EventNetwork network) {
        this.network = network;
    }

    public static void install(EventNetwork network) {
        ClientUi ui = new ClientUi(network);
        ClientRegistry.registerKeyBinding(ui.openChallenges);
        network.installClient(ui::receive);
        FMLCommonHandler.instance().bus().register(ui);
    }

    private void receive(int kind, UUID id, JsonObject body) {
        Minecraft client = Minecraft.getMinecraft();
        client.func_152344_a(() -> {
            if (client.thePlayer == null || client.theWorld == null) return;
            if (kind == EventNetwork.OPEN) {
                if (client.currentScreen instanceof TeamInvitePopup) deferredOpen = body;
                else openMenu(client, body);
            } else if (kind == EventNetwork.TEAM_INVITATION) {
                String teamId = text(body, "teamId", "");
                String inviter = text(body, "inviter", "");
                if (teamId.length() != 36 || inviter.isEmpty() || inviter.length() > 64) return;
                if (client.currentScreen instanceof TeamInvitePopup
                        && teamId.equals(((TeamInvitePopup) client.currentScreen).teamId)) return;
                if (invitations.size() < 25) {
                    invitations.putIfAbsent(teamId, inviter);
                    showInvitation(client);
                }
            } else if (kind == EventNetwork.RESULT && client.currentScreen instanceof EventScreen) {
                ((EventScreen) client.currentScreen).answer(id, body);
            } else if (kind == EventNetwork.INVALIDATE && underlying(client.currentScreen) instanceof EventScreen) {
                ((EventScreen) underlying(client.currentScreen)).invalidated();
            }
        });
    }

    private void openMenu(Minecraft client, JsonObject body) {
        String mode = text(body, "mode", "");
        String challenge = text(body, "id", "");
        Dashboard dashboard = new Dashboard(network, flag(body, "admin", false), !mode.isEmpty());
        if ("create".equals(mode) || "edit".equals(mode)) {
            client.displayGuiScreen(new ChallengeEditor(network, dashboard, challenge, "create".equals(mode)));
        } else {
            client.displayGuiScreen(dashboard);
        }
        wasOpen = true;
    }

    private void showInvitation(Minecraft client) {
        GuiScreen parent = client.currentScreen;
        if (invitations.isEmpty() || parent instanceof TeamInvitePopup
                || parent instanceof EventScreen && ((EventScreen) parent).busy()) return;
        Map.Entry<String, String> first = invitations.entrySet().iterator().next();
        TeamInvitePopup popup = new TeamInvitePopup(network, parent, first.getKey(), first.getValue());
        invitations.remove(first.getKey());
        popup.show(client);
    }

    private static GuiScreen underlying(GuiScreen screen) {
        return screen instanceof TeamInvitePopup ? ((TeamInvitePopup) screen).parent : screen;
    }

    @SubscribeEvent
    public void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft client = Minecraft.getMinecraft();
        boolean openRequested = openChallenges.isPressed();
        if (client.thePlayer == null || client.theWorld == null) {
            invitations.clear();
            deferredOpen = null;
            wasOpen = false;
            return;
        }
        if (deferredOpen != null && !(client.currentScreen instanceof TeamInvitePopup)) {
            openMenu(client, deferredOpen);
            deferredOpen = null;
        }
        showInvitation(client);
        if (openRequested && client.currentScreen == null) client.thePlayer.sendChatMessage("/" + EventCommand.NAME);
        boolean open = underlying(client.currentScreen) instanceof EventScreen;
        if (wasOpen && !open) {
            network.send(Route.UI_CLOSE, UUID.randomUUID(), new JsonObject());
        }
        wasOpen = open;
    }
}
