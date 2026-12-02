package ru.spark108.teamevents.client;

import com.google.gson.JsonObject;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.network.Route;

import java.util.UUID;

import static ru.spark108.teamevents.network.ViewData.flag;
import static ru.spark108.teamevents.network.ViewData.text;

public final class ClientUi {
    private final EventNetwork network;
    private boolean wasOpen;

    private ClientUi(EventNetwork network) {
        this.network = network;
    }

    public static void install(EventNetwork network) {
        ClientUi ui = new ClientUi(network);
        network.installClient(ui::receive);
        FMLCommonHandler.instance().bus().register(ui);
    }

    private void receive(int kind, UUID id, JsonObject body) {
        Minecraft client = Minecraft.getMinecraft();
        client.func_152344_a(() -> {
            if (client.thePlayer == null || client.theWorld == null) return;
            if (kind == EventNetwork.OPEN) {
                String mode = text(body, "mode", "");
                String challenge = text(body, "id", "");
                Dashboard dashboard = new Dashboard(network, flag(body, "admin", false), !mode.isEmpty());
                if ("create".equals(mode) || "edit".equals(mode)) {
                    client.displayGuiScreen(new ChallengeEditor(network, dashboard, challenge, "create".equals(mode)));
                } else {
                    client.displayGuiScreen(dashboard);
                }
                wasOpen = true;
            } else if (client.currentScreen instanceof EventScreen) {
                EventScreen screen = (EventScreen) client.currentScreen;
                if (kind == EventNetwork.RESULT) screen.answer(id, body);
                else if (kind == EventNetwork.INVALIDATE) screen.invalidated();
            }
        });
    }

    @SubscribeEvent
    public void clientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft client = Minecraft.getMinecraft();
        boolean open = client.currentScreen instanceof EventScreen;
        if (wasOpen && !open && client.thePlayer != null && client.theWorld != null) {
            network.send(Route.UI_CLOSE, UUID.randomUUID(), new JsonObject());
        }
        wasOpen = open;
    }
}


