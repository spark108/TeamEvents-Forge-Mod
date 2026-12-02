package ru.spark108.teamevents.client;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.awt.Color;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;

/** Shared client styling for challenge, team and administration screens. */
public final class GuiArtwork {
    public static final int SURFACE = 0xEC0F131D;
    public static final int CARD = 0xFF1E222D;
    public static final int CARD_HOVER = 0xFF2A3040;
    public static final int ACCENT = 0xFFFFE45C;
    public static final int TEXT = 0xFFF4F6FA;
    public static final int MUTED = 0xFF969EB2;
    static final int BACKDROP = 0xB803060D;
    static final int FRAME_OUTLINE = 0x84FFE35A;
    static final int TABLE_SURFACE = 0x0AFFFFFF;
    static final int TABLE_OUTLINE = 0x30AEB8CA;
    static final int TAB_RULE = 0x2CAEB8CA;
    static final int TAB_ACTIVE = 0xFF62E091;

    private static final Logger LOG = LogManager.getLogger("TeamEvents");
    private static final String RECTANGLE =
            "lemoncraft.elementa.shaded.elementa.components.UIRoundedRectangle";
    private static MethodHandle drawRounded;
    private static MethodHandle drawOutline;
    private static boolean checked;

    private GuiArtwork() {}

    public static FontRenderer font(FontRenderer vanilla) {
        return ElementaTypography.preferredFace(vanilla, false);
    }

    static FontRenderer headingFont(FontRenderer vanilla) {
        return ElementaTypography.preferredFace(vanilla, true);
    }

    static void surface(int left, int top, int right, int bottom, float radius, int fill, int border) {
        if (right <= left || bottom <= top) return;
        float effectiveRadius = Math.min(radius, Math.min(right - left, bottom - top) / 2F);
        rounded(left, top, right, bottom, effectiveRadius, fill);
        if (drawOutline != null) {
            try {
                drawOutline.invokeExact((float) left, (float) top, (float) right, (float) bottom,
                        effectiveRadius, 0.65F, new Color(border, true));
                return;
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                LOG.warn("TeamEvents switched GUI borders after a LemonElementa error.", unavailable);
                drawOutline = null;
            }
        }
        Gui.drawRect(left, top, right, top + 1, border);
        Gui.drawRect(left, bottom - 1, right, bottom, border);
        Gui.drawRect(left, top + 1, left + 1, bottom - 1, border);
        Gui.drawRect(right - 1, top + 1, right, bottom - 1, border);
    }

    public static void panel(int left, int top, int right, int bottom, int argb) {
        rounded(left, top, right, bottom, 5, argb);
    }

    public static void rounded(int left, int top, int right, int bottom, float radius, int argb) {
        if (right <= left || bottom <= top || (argb >>> 24) == 0) return;
        if (!checked) {
            checked = true;
            drawRounded = findRenderer();
        }
        if (drawRounded != null) {
            float scaledRadius = Math.min(radius, Math.min(right - left, bottom - top) / 2F);
            try {
                drawRounded.invokeExact((float) left, (float) top, (float) right, (float) bottom,
                        scaledRadius, new Color(argb, true));
                return;
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                LOG.warn("TeamEvents switched GUI rendering after a LemonElementa error.", unavailable);
                drawRounded = null;
            }
        }
        Gui.drawRect(left, top, right, bottom, argb);
    }

    private static MethodHandle findRenderer() {
        try {
            Class<?> type = Class.forName(RECTANGLE, true, GuiArtwork.class.getClassLoader());
            Object companion = type.getField("Companion").get(null);
            Class<?> companionType = companion.getClass();
            // GuiScreen does not go through Elementa's WindowScreen shader initialization.
            companionType.getMethod("initShaders").invoke(companion);
            Method method = companionType.getMethod("drawRoundedRectangle",
                    float.class, float.class, float.class, float.class, float.class, Color.class);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle draw = lookup.unreflect(method).bindTo(companion);
            try {
                Method outline = companionType.getMethod("drawRoundedOutline",
                        float.class, float.class, float.class, float.class, float.class, float.class, Color.class);
                drawOutline = lookup.unreflect(outline).bindTo(companion);
            } catch (NoSuchMethodException absent) {
                drawOutline = null;
            }
            LOG.info("TeamEvents GUI renderer: LemonElementa");
            return draw;
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError incompatible) {
            LOG.warn("TeamEvents could not initialize LemonElementa GUI rendering.", incompatible);
            return null;
        }
    }
}
