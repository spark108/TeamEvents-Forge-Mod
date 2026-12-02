package ru.spark108.teamevents.client;

import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import java.util.function.BooleanSupplier;

/** Player tile based on the layout and head projection of LemonTab's player list. */
final class TeamMemberButton extends GuiButton {
    private static final boolean MODERN_SKINS = Loader.isModLoaded("skinport");
    private static final ResourceLocation STEVE_64 = new ResourceLocation("teamevents", "textures/roster/steve.png");
    private static final ModelRenderer HEAD = makeHead();

    private final String player;
    private final String role;
    private final boolean leader;
    private final FontRenderer font;
    private final LemonTabRanks.Rank rank;
    private final BooleanSupplier busy;

    TeamMemberButton(int id, int x, int y, int width, int height, String player, String label, String role,
                     boolean leader, FontRenderer font, LemonTabRanks.Rank rank, BooleanSupplier busy) {
        super(id, x, y, width, height, label);
        this.player = player;
        this.role = role;
        this.leader = leader;
        this.font = font;
        this.rank = rank;
        this.busy = busy;
    }

    static int textInset(int height) {
        return Math.round(height * 1.30F);
    }

    @Override
    public void drawButton(Minecraft client, int mouseX, int mouseY) {
        if (!visible) return;
        field_146123_n = mouseX >= xPosition && mouseX < xPosition + width
                && mouseY >= yPosition && mouseY < yPosition + height;
        boolean hover = field_146123_n && enabled && !busy.getAsBoolean();
        if (hover) GuiArtwork.rounded(xPosition, yPosition, xPosition + width, yPosition + height, 5, 0x22FFFFFF);

        int textX = xPosition + textInset(height);
        int badgeHeight = Math.max(9, Math.min(14, height / 5));
        int labelY = yPosition + (height - font.FONT_HEIGHT - badgeHeight - 4) / 2;
        int badgeY = labelY + font.FONT_HEIGHT + 4;
        int badgeWidth = Math.min((width - textInset(height)) / 2,
                Math.round(badgeHeight * (float) rank.badge.width / rank.badge.height));
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            sprite(client, rank.border, xPosition, yPosition, width, height);
            if (badgeWidth > 0) sprite(client, rank.badge.texture, textX, badgeY, badgeWidth, badgeHeight);
            drawHead(client);
        } finally {
            GL11.glPopAttrib();
        }
        font.drawString(displayString, textX, labelY, GuiArtwork.TEXT);
        int roleX = textX + badgeWidth + 6;
        int roleBudget = xPosition + width - 6 - roleX;
        if (!role.isEmpty() && roleBudget > 0) {
            font.drawString(font.trimStringToWidth(role, roleBudget), roleX, badgeY + (badgeHeight - font.FONT_HEIGHT) / 2,
                    leader ? GuiArtwork.ACCENT : GuiArtwork.MUTED);
        }
    }

    private void drawHead(Minecraft client) {
        EntityPlayer entity = client.theWorld == null ? null : client.theWorld.getPlayerEntityByName(player);
        ResourceLocation skin = entity instanceof AbstractClientPlayer
                ? ((AbstractClientPlayer) entity).getLocationSkin() : AbstractClientPlayer.locationStevePng;
        if (MODERN_SKINS && AbstractClientPlayer.locationStevePng.equals(skin)) skin = STEVE_64;
        client.getTextureManager().bindTexture(skin);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(xPosition + height * 0.53F, yPosition + height * 0.52F, 30F);
            GL11.glScalef(height * 0.82F, height * 0.82F, 1F);
            GL11.glRotatef(-30F, 1, 0, 0);
            GL11.glRotatef(-135F, 0, 1, 0);
            HEAD.render(1F / 16F);
        } finally {
            GL11.glPopMatrix();
        }
    }

    private static ModelRenderer makeHead() {
        ModelBase model = new ModelBase() {};
        model.textureWidth = 64;
        model.textureHeight = MODERN_SKINS ? 64 : 32;
        ModelRenderer head = new ModelRenderer(model, 0, 0);
        head.addBox(-4, -4, -4, 8, 8, 8);
        head.setTextureOffset(32, 0).addBox(-4, -4, -4, 8, 8, 8, 0.25F);
        return head;
    }

    private static void sprite(Minecraft client, ResourceLocation texture, int x, int y, int w, int h) {
        client.getTextureManager().bindTexture(texture);
        GL11.glColor4f(1, 1, 1, 1);
        Tessellator mesh = Tessellator.instance;
        mesh.startDrawingQuads();
        mesh.addVertexWithUV(x, y + h, 0, 0, 1);
        mesh.addVertexWithUV(x + w, y + h, 0, 1, 1);
        mesh.addVertexWithUV(x + w, y, 0, 1, 0);
        mesh.addVertexWithUV(x, y, 0, 0, 0);
        mesh.draw();
    }
}
