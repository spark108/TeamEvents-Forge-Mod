package ru.spark108.teamevents.client;

import com.google.common.io.ByteStreams;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.util.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Adapts the installed Elementa font for Minecraft's text fields and GUI controls. */
final class ElementaTypography extends FontRenderer {
    private static final Logger LOG = LogManager.getLogger("TeamEvents");
    private static final String FONTS = "lemoncraft.elementa.shaded.elementa.font.";
    private static final float FONT_SIZE = 10F;
    private static final Color SHADOW = new Color(0, 0, 0, 150);
    private static FontRenderer cached;
    private static boolean checked;
    private static FontRenderer lemonBody;
    private static FontRenderer lemonTitle;
    private static boolean lemonChecked;

    private final FontRenderer vanilla;
    private final MethodHandle measure;
    private final MethodHandle draw;
    private final float scale;
    private boolean disabled;

    static FontRenderer select(FontRenderer vanilla) {
        if (vanilla instanceof ElementaTypography) return vanilla;
        if (!checked) {
            checked = true;
            cached = load(vanilla, null);
        }
        return cached == null ? vanilla : cached;
    }

    static FontRenderer preferredFace(FontRenderer vanilla, boolean heading) {
        FontRenderer fallback = select(vanilla);
        if (fallback == vanilla) return vanilla;
        if (!lemonChecked) {
            lemonChecked = true;
            lemonBody = load(vanilla, "minecraft-five-regular");
            lemonTitle = load(vanilla, "minecraft-five");
        }
        FontRenderer preferred = heading ? lemonTitle : lemonBody;
        return preferred == vanilla ? fallback : preferred;
    }

    private static FontRenderer load(FontRenderer vanilla, String atlas) {
        try {
            ClassLoader loader = ElementaTypography.class.getClassLoader();
            Class<?> provider = Class.forName(FONTS + "FontProvider", true, loader);
            Class<?> renderer = Class.forName(FONTS + "FontRenderer", true, loader);
            Object font = atlas == null
                    ? Class.forName(FONTS + "DefaultFonts", true, loader)
                            .getMethod("getMINECRAFT_RUS_FONT_RENDERER").invoke(null)
                    : atlasProvider(loader, renderer, atlas);
            // Elementa initializes this shader through its Window lifecycle, which GuiScreen does not use.
            Object companion = renderer.getField("Companion").get(null);
            companion.getClass().getMethod("initShaders").invoke(companion);
            Field shaderField = renderer.getField("shader");
            Object shader = shaderField.get(null);
            if (shader == null || !(boolean) shaderField.getType().getMethod("getUsable").invoke(shader)) {
                LOG.warn("TeamEvents could not use the LemonElementa font shader.");
                return vanilla;
            }
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle measure = lookup.unreflect(provider.getMethod("getStringWidth", String.class, float.class))
                    .bindTo(font);
            Method drawMethod = provider.getMethod("drawString", String.class, Color.class,
                    float.class, float.class, float.class, float.class, boolean.class, Color.class);
            MethodHandle draw = lookup.unreflect(drawMethod).bindTo(font);
            float baseline = (float) provider.getMethod("getBaseLineHeight").invoke(font);
            float descenders = (float) provider.getMethod("getBelowLineHeight").invoke(font);
            float height = baseline + descenders;
            if (!(height > 0) || !Float.isFinite(height)) return vanilla;
            LOG.info("TeamEvents GUI typeface: {}", atlas == null ? "LemonElementa MinecraftRus" : "LemonAdminPanel " + atlas);
            return new ElementaTypography(Minecraft.getMinecraft(), vanilla, measure, draw,
                    Math.min(1F, vanilla.FONT_HEIGHT / height));
        } catch (ClassNotFoundException | FileNotFoundException absent) {
            return vanilla;
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError incompatible) {
            LOG.warn("TeamEvents could not initialize the LemonElementa typeface.", incompatible);
            return vanilla;
        }
    }

    private static Object atlasProvider(ClassLoader loader, Class<?> renderer, String atlas)
            throws ReflectiveOperationException, IOException {
        Class<?> infoType = Class.forName(FONTS + "data.FontInfo", true, loader);
        Class<?> fontType = Class.forName(FONTS + "data.Font", true, loader);
        Object parser = infoType.getField("Companion").get(null);
        String path = "fonts/" + atlas;
        byte[] metrics = readAtlasResource(path + ".json", 512 * 1024);
        byte[] texture = readAtlasResource(path + ".png", 2 * 1024 * 1024);
        try (InputStreamReader reader = new InputStreamReader(new ByteArrayInputStream(metrics), StandardCharsets.UTF_8)) {
            JsonObject json = new JsonParser().parse(reader).getAsJsonObject();
            Object info = parser.getClass().getMethod("fromJson", JsonObject.class).invoke(parser, json);
            Object font = fontType.getConstructor(infoType, InputStream.class)
                    .newInstance(info, new ByteArrayInputStream(texture));
            return renderer.getConstructor(fontType, fontType, fontType, fontType, fontType, fontType,
                    float.class, float.class).newInstance(font, font, null, null, null, null, 14.5F, 18.5F);
        }
    }

    private static byte[] readAtlasResource(String path, int maxBytes) throws IOException {
        ResourceLocation location = new ResourceLocation("teamevents", path);
        try (InputStream input = Minecraft.getMinecraft().getResourceManager().getResource(location).getInputStream()) {
            byte[] data = ByteStreams.toByteArray(ByteStreams.limit(input, maxBytes + 1L));
            if (data.length > maxBytes) throw new IOException("Oversized font resource " + path);
            return data;
        }
    }

    private ElementaTypography(Minecraft game, FontRenderer vanilla, MethodHandle measure, MethodHandle draw,
                               float scale) {
        super(game.gameSettings, new ResourceLocation("textures/font/ascii.png"), game.getTextureManager(),
                vanilla.getUnicodeFlag());
        this.vanilla = vanilla;
        this.measure = measure;
        this.draw = draw;
        this.scale = scale;
        FONT_HEIGHT = vanilla.FONT_HEIGHT;
    }

    @Override public int getCharWidth(char glyph) {
        return glyph == '§' ? -1 : getStringWidth(String.valueOf(glyph));
    }

    @Override public int getStringWidth(String value) {
        if (value == null || value.isEmpty()) return 0;
        if (!disabled) {
            try {
                return Math.round((float) measure.invokeExact(value, FONT_SIZE) * scale);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                disable(unavailable);
            }
        }
        return vanilla.getStringWidth(value);
    }

    @Override public int drawStringWithShadow(String value, int x, int y, int color) {
        return drawString(value, x, y, color, true);
    }

    @Override public int drawString(String value, int x, int y, int color) {
        return drawString(value, x, y, color, false);
    }

    @Override public int drawString(String value, int x, int y, int color, boolean shadow) {
        if (value == null || value.isEmpty()) return x;
        if (!disabled) {
            try {
                Color ink = new Color((color & 0xFC000000) == 0 ? color | 0xFF000000 : color, true);
                draw.invokeExact(value, ink, (float) x, y + 2F * scale, FONT_SIZE, scale, shadow, SHADOW);
                return x + getStringWidth(value);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                disable(unavailable);
            }
        }
        return vanilla.drawString(value, x, y, color, shadow);
    }

    @Override public String trimStringToWidth(String value, int width) {
        return trimStringToWidth(value, width, false);
    }

    @Override public String trimStringToWidth(String value, int width, boolean reverse) {
        if (disabled) return vanilla.trimStringToWidth(value, width, reverse);
        if (value.isEmpty() || width <= 0) return "";
        int low = 0;
        int high = value.length();
        while (low < high) {
            int length = (low + high + 1) / 2;
            String candidate = reverse ? value.substring(value.length() - length) : value.substring(0, length);
            if (getStringWidth(candidate) <= width) low = length;
            else high = length - 1;
        }
        int cut = reverse ? value.length() - low : low;
        if (cut > 0 && cut < value.length() && Character.isLowSurrogate(value.charAt(cut))) {
            cut += reverse ? 1 : -1;
        }
        return reverse ? value.substring(cut) : value.substring(0, cut);
    }

    @Override public List<String> listFormattedStringToWidth(String value, int width) {
        List<String> lines = new ArrayList<>();
        for (String paragraph : value.split("\n", -1)) {
            String rest = paragraph;
            while (getStringWidth(rest) > width && !rest.isEmpty()) {
                String candidate = trimStringToWidth(rest, width);
                int cut = candidate.lastIndexOf(' ');
                if (cut < 1) cut = Math.max(Character.charCount(rest.codePointAt(0)), candidate.length());
                lines.add(rest.substring(0, cut));
                rest = rest.substring(cut).trim();
            }
            lines.add(rest);
        }
        return lines;
    }

    @Override public void drawSplitString(String value, int x, int y, int width, int color) {
        for (String line : listFormattedStringToWidth(value, width)) {
            drawString(line, x, y, color);
            y += FONT_HEIGHT;
        }
    }

    @Override public int splitStringWidth(String value, int width) {
        return listFormattedStringToWidth(value, width).size() * FONT_HEIGHT;
    }

    private void disable(Throwable failure) {
        disabled = true;
        LOG.warn("TeamEvents switched typeface after a LemonElementa error.", failure);
    }
}
