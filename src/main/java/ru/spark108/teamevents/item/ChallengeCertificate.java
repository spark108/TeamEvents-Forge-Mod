package ru.spark108.teamevents.item;

import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import java.util.UUID;

public final class ChallengeCertificate extends Item {
    public static final String REGISTRY_ID = "teamevents:certificate";
    public static final String CHALLENGE = "ChallengeId";
    public static final String SERIAL = "SerialNumber";

    private static ChallengeCertificate registered;

    private ChallengeCertificate() {
        setUnlocalizedName("teamevents.certificate");
        setTextureName("minecraft:paper");
        setCreativeTab(CreativeTabs.tabMisc);
        setMaxStackSize(1);
    }

    public static void register() {
        if (registered != null) { return; }
        registered = new ChallengeCertificate();
        GameRegistry.registerItem(registered, "certificate");
    }

    public static ItemStack create(String challenge, UUID serial, String displayName) {
        if (registered == null) { throw new IllegalStateException("Certificate item is not registered"); }
        ItemStack stack = new ItemStack(registered);
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString(CHALLENGE, challenge);
        tag.setString(SERIAL, serial.toString());
        tag.setString("DisplayName", displayName);
        stack.setTagCompound(tag);
        stack.setStackDisplayName(displayName);
        return stack;
    }
}
