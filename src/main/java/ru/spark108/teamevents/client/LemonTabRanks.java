package ru.spark108.teamevents.client;

import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;

import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reads the display ranks already synchronized by LemonTab when the client has it installed. */
final class LemonTabRanks {
    private static final Set<String> STAFF = new HashSet<>(Arrays.asList("owner", "developer", "curator",
            "admin", "topmoder", "grand_moder", "moder", "helper", "warder"));
    private static final String DEFAULT = "player";
    private static final String TAB_PACKAGE = "ru.vizzi.tabmod.";
    private static final long PNG_SIGNATURE = 0x89504E470D0A1A0AL;
    private static final ResourceLocation DEFAULT_BORDER = bundled("border", DEFAULT);
    private static final Sprite DEFAULT_BADGE = new Sprite(bundled("group", DEFAULT), 100, 25);
    private static final TabFields TAB = findTab();

    private final Map<ResourceLocation, Sprite> sprites = new HashMap<>();

    static final class Rank {
        final boolean staff;
        final int weight;
        final ResourceLocation border;
        final Sprite badge;

        Rank(boolean staff, int weight, ResourceLocation border, Sprite badge) {
            this.staff = staff;
            this.weight = weight;
            this.border = border;
            this.badge = badge;
        }
    }

    static final class Sprite {
        final ResourceLocation texture;
        final int width, height;

        Sprite(ResourceLocation texture, int width, int height) {
            this.texture = texture;
            this.width = width;
            this.height = height;
        }
    }

    Rank rank(Minecraft client, String player) {
        Map<?, ?> groups = groups();
        Object rawGroup = groups.get(player);
        if (rawGroup == null) {
            for (Map.Entry<?, ?> entry : groups.entrySet()) {
                if (entry.getKey() instanceof String && player.equalsIgnoreCase((String) entry.getKey())) {
                    rawGroup = entry.getValue();
                    break;
                }
            }
        }
        String group = key(rawGroup, DEFAULT);
        Map<?, ?> weights = map(TAB == null ? null : read(TAB.weights, config()));
        Object style = weights.get(rawGroup);
        if (style == null) style = weights.get(group);
        String badge = key(style == null ? null : invoke(TAB.badge, style), group);
        String border = key(style == null ? null : invoke(TAB.border, style), group);
        Object weight = style == null ? null : invoke(TAB.weight, style);
        boolean staff = STAFF.contains(group) || STAFF.contains(badge);
        Sprite frame = sprite(client, "border", border);
        if (frame == null && staff) frame = sprite(client, "border", "admin");
        Sprite tag = sprite(client, "group", badge);
        if (tag == null && !badge.equals(group)) tag = sprite(client, "group", group);
        return new Rank(staff, weight instanceof Number ? ((Number) weight).intValue() : 0,
                frame == null ? DEFAULT_BORDER : frame.texture, tag == null ? DEFAULT_BADGE : tag);
    }

    int revision() {
        return 31 * groups().hashCode() + System.identityHashCode(config());
    }

    private Sprite sprite(Minecraft client, String folder, String name) {
        ResourceLocation texture = new ResourceLocation("tabmod", "textures/gui/tab/" + folder + "/" + name + ".png");
        Sprite original = loadSprite(client, texture);
        return original == null ? loadSprite(client, bundled(folder, name)) : original;
    }

    private Sprite loadSprite(Minecraft client, ResourceLocation texture) {
        if (sprites.containsKey(texture)) return sprites.get(texture);
        Sprite sprite = null;
        try (DataInputStream stream = new DataInputStream(client.getResourceManager().getResource(texture).getInputStream())) {
            if (stream.readLong() == PNG_SIGNATURE && stream.readInt() == 13 && stream.readInt() == 0x49484452) {
                int width = stream.readInt();
                int height = stream.readInt();
                if (width > 0 && height > 0) sprite = new Sprite(texture, width, height);
            }
        } catch (IOException absent) {
            // Some ranks reuse the default LemonTab border.
        }
        sprites.put(texture, sprite);
        return sprite;
    }

    private static ResourceLocation bundled(String folder, String name) {
        return new ResourceLocation("teamevents", "textures/roster/" + folder + "/" + name + ".png");
    }

    private static String key(Object value, String fallback) {
        if (!(value instanceof String)) return fallback;
        String key = ((String) value).toLowerCase(Locale.ROOT);
        return key.matches("[a-z0-9_-]{1,48}") ? key : fallback;
    }

    private static Map<?, ?> groups() {
        return map(TAB == null ? null : read(TAB.groups, null));
    }

    private static Object config() {
        return TAB == null ? null : read(TAB.config, null);
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map ? (Map<?, ?>) value : Collections.emptyMap();
    }

    private static Object read(Field field, Object owner) {
        if (owner == null && !java.lang.reflect.Modifier.isStatic(field.getModifiers())) return null;
        try {
            return field.get(owner);
        } catch (IllegalAccessException | LinkageError unavailable) {
            return null;
        }
    }

    private static Object invoke(Method method, Object owner) {
        if (!method.getDeclaringClass().isInstance(owner)) return null;
        try {
            return method.invoke(owner);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    private static TabFields findTab() {
        try {
            ClassLoader loader = LemonTabRanks.class.getClassLoader();
            Class<?> skins = Class.forName(TAB_PACKAGE + "client.SkinHolder", false, loader);
            Class<?> main = Class.forName(TAB_PACKAGE + "Main", false, loader);
            Class<?> style = Class.forName(TAB_PACKAGE + "client.Tab", false, loader);
            Field config = main.getField("configTabWeight");
            return new TabFields(skins.getField("playerGroups"), config, config.getType().getField("weightMap"),
                    style.getMethod("getBorderTexture"), style.getMethod("getTexture"), style.getMethod("getWeight"));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return null;
        }
    }

    private static final class TabFields {
        final Field groups, config, weights;
        final Method border, badge, weight;

        TabFields(Field groups, Field config, Field weights, Method border, Method badge, Method weight) {
            this.groups = groups;
            this.config = config;
            this.weights = weights;
            this.border = border;
            this.badge = badge;
            this.weight = weight;
        }
    }
}
