package ru.spark108.teamevents.game;

import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.CompressedStreamTools;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.Assert.*;

public class ItemConditionsTest {
    @Test
    public void wildcardDoesNotTakeExactStackFromAnotherRequirement() {
        Item item = new Item();
        InventoryPlayer inventory = new InventoryPlayer(null);
        inventory.mainInventory[0] = new ItemStack(item, 2, 2);
        inventory.mainInventory[1] = new ItemStack(item, 2, 1);

        ItemConditions.Requirement wildcard = requirement(item, 2, -1, null, false, true);
        ItemConditions.Requirement exact = requirement(item, 2, 2, null, false, false);
        ItemConditions.Removal removal = ItemConditions.plan(inventory, Arrays.asList(wildcard, exact), "test");

        assertNotNull(removal);
        removal.apply(inventory);
        assertEquals(2, inventory.mainInventory[0].stackSize);
        assertNull(inventory.mainInventory[1]);
    }

    @Test
    public void insufficientItemsLeaveInventoryUntouched() {
        Item item = new Item();
        InventoryPlayer inventory = new InventoryPlayer(null);
        inventory.mainInventory[0] = new ItemStack(item, 3);

        ItemConditions.Requirement one = requirement(item, 2, -1, null, false, true);
        ItemConditions.Requirement two = requirement(item, 2, -1, null, false, true);

        assertNull(ItemConditions.plan(inventory, Arrays.asList(one, two), "test"));
        assertEquals(3, inventory.mainInventory[0].stackSize);
    }

    @Test
    public void nestedNbtSubsetAndExactUseDifferentMatching() {
        Item item = new Item();
        ItemStack stack = new ItemStack(item, 2);
        stack.setTagCompound(ItemConditions.readTag("{quality:{grade:2,extra:3}}"));
        NBTTagCompound expected = ItemConditions.readTag("{quality:{grade:2}}");
        assertTrue(requirement(item, 1, -1, expected, false, false).matches(stack));
        assertFalse(requirement(item, 1, -1, expected, true, false).matches(stack));
        assertFalse(requirement(item, 1, -1, ItemConditions.readTag("{quality:{grade:1}}"),
                false, false).matches(stack));
    }

    @Test
    public void formattedSnbtMatchesSingleLineSnbt() {
        NBTTagCompound formatted = ItemConditions.readTag(
                "{\n  display:{Name:\"Сертификат\"},\n  quality:2\n}");
        assertEquals(ItemConditions.readTag("{display:{Name:\"Сертификат\"},quality:2}"), formatted);
    }

    @Test
    public void fullInventoryDoesNotReceivePartialReward() {
        Item item = new Item();
        InventoryPlayer inventory = new InventoryPlayer(null);
        ItemStack nearlyFull = new ItemStack(item, 63);
        inventory.mainInventory[0] = nearlyFull;
        for (int i = 1; i < inventory.mainInventory.length; i++) {
            inventory.mainInventory[i] = new ItemStack(item, 64);
        }

        assertNull(ItemConditions.insertion(inventory, new ItemStack(item), 2));
        assertEquals(63, nearlyFull.stackSize);
        ItemStack[] plan = ItemConditions.insertion(inventory, new ItemStack(item), 1);
        assertNotNull(plan);
        assertEquals(63, nearlyFull.stackSize);
        ItemConditions.applyInsertion(inventory, plan);
        assertEquals(64, inventory.mainInventory[0].stackSize);
    }

    @Test
    public void invalidNbtFailsWithStableError() {
        try {
            ItemConditions.readTag("nbt64:bad-data");
            fail("Invalid compressed data was accepted");
        } catch (GameValues.Failure expected) {
            assertEquals("invalid_nbt", expected.code);
        }
    }

    @Test
    public void binaryNbtSupportsModItemArrays() throws Exception {
        NBTTagCompound original = new NBTTagCompound();
        original.setByteArray("bytes", new byte[]{1, 2, 3});
        original.setIntArray("ints", new int[]{4, 5, 6});
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(original, data);

        String encoded = "nbt64:" + Base64.getEncoder().encodeToString(data.toByteArray());
        assertEquals(original, ItemConditions.readTag(encoded));
    }


    private static ItemConditions.Requirement requirement(Item item, int count, int meta,
                                                          NBTTagCompound tag, boolean exact, boolean consume) {
        return new ItemConditions.Requirement(item, count, meta, -1, tag, exact, consume, false);
    }
}
