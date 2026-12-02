package ru.spark108.teamevents.game;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.WorldServer;
import net.minecraft.world.storage.ISaveHandler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

final class PlayerPersistence {
    private static final String MARKER = "TeamEventsLastOperation";

    private PlayerPersistence() {}

    /**
     * Minecraft's writer catches disk errors without returning a result. Verify the operation
     * marker that was written alongside the inventory before confirming a database operation.
     */
    static void save(EntityPlayerMP player, String operation) throws IOException {
        WorldServer overworld = player.mcServer.worldServerForDimension(0);
        ISaveHandler handler = overworld.getSaveHandler();
        player.getEntityData().setString(MARKER, operation);
        handler.getSaveHandler().writePlayerData(player);

        Path world = handler.getWorldDirectory().toPath();
        Path playerFile = world.resolve("playerdata").resolve(player.getUniqueID() + ".dat");
        verify(read(playerFile), operation);
        flush(playerFile);
        if (!player.mcServer.isDedicatedServer()
                && player.getCommandSenderName().equals(player.mcServer.getServerOwner())) {
            NBTTagCompound snapshot = new NBTTagCompound();
            player.writeToNBT(snapshot);
            handler.saveWorldInfoWithPlayer(overworld.getWorldInfo(), snapshot);
            Path level = world.resolve("level.dat");
            verify(read(level).getCompoundTag("Data").getCompoundTag("Player"), operation);
            flush(level);
        }
    }

    private static void flush(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }


    private static NBTTagCompound read(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            return CompressedStreamTools.readCompressed(input);
        }
    }

    private static void verify(NBTTagCompound data, String operation) throws IOException {
        if (!operation.equals(data.getCompoundTag("ForgeData").getString(MARKER))) {
            throw new IOException("Player data did not record the TeamEvents operation");
        }
    }

    static void synchronize(EntityPlayerMP player) {
        player.openContainer.detectAndSendChanges();
    }
}
