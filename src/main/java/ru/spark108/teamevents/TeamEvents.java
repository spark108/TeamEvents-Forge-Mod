package ru.spark108.teamevents;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.common.DimensionManager;
import org.apache.logging.log4j.Logger;
import ru.spark108.teamevents.api.Ports;
import ru.spark108.teamevents.bootstrap.ModConfig;
import ru.spark108.teamevents.bootstrap.ServerRuntime;
import ru.spark108.teamevents.command.EventCommand;
import ru.spark108.teamevents.game.GameGateway;
import ru.spark108.teamevents.network.EventNetwork;
import ru.spark108.teamevents.proxy.CommonProxy;

import java.io.File;
import java.nio.file.Path;

@Mod(modid = TeamEvents.ID, name = "TeamEvents by Spark108", version = "@VERSION@",
        acceptedMinecraftVersions = "[1.7.10]", dependencies = "after:lemonelementa")
public final class TeamEvents {
    public static final String ID = "teamevents";

    @SidedProxy(clientSide = "ru.spark108.teamevents.proxy.ClientProxy",
            serverSide = "ru.spark108.teamevents.proxy.CommonProxy")
    public static CommonProxy proxy;

    private Logger log;
    private File configFile;
    private ModConfig config;
    private EventNetwork network;
    private volatile ServerRuntime server;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        log = event.getModLog();
        configFile = event.getSuggestedConfigurationFile();
        config = ModConfig.read(configFile);
        GameGateway.registerItems();
        network = new EventNetwork(this::gateway, config.requestCooldown, config.pageSize, config.packetSize);
        network.register();
        proxy.install(network);
        FMLCommonHandler.instance().bus().register(this);
    }

    @Mod.EventHandler
    public void starting(FMLServerStartingEvent event) {
        File save = DimensionManager.getCurrentSaveRootDirectory();
        Path world = (save == null ? new File(event.getServer().getFolderName()) : save).toPath().toAbsolutePath();
        server = new ServerRuntime(log, configFile, world, config);
        event.registerServerCommand(new EventCommand(network, this::gateway, this::language));
    }

    @Mod.EventHandler
    public void stopping(FMLServerStoppingEvent event) {
        ServerRuntime old = server;
        server = null;
        network.clear();
        if (old != null) old.close();
    }

    @SubscribeEvent
    public void tick(TickEvent.ServerTickEvent event) {
        ServerRuntime current = server;
        if (current != null && event.phase == TickEvent.Phase.END) current.onTick();
    }

    @SubscribeEvent
    public void login(PlayerEvent.PlayerLoggedInEvent event) {
        ServerRuntime current = server;
        if (current != null && event.player instanceof EntityPlayerMP) {
            current.onLogin((EntityPlayerMP) event.player);
        }
    }

    private Ports.Gateway gateway() {
        ServerRuntime current = server;
        if (current != null) return current;
        return (sender, action, requestId, input, response) ->
                response.accept(Ports.result(false, "server_unavailable"));
    }

    private String language() {
        ServerRuntime current = server;
        return current == null ? config.language : current.language();
    }
}
