package ru.spark108.teamevents.client;

import net.minecraft.client.gui.Gui;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.awt.Color;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;

/** Shared client styling for challenge, team and administration screens. */
public final class GuiArtwork {
    public static final int SURFACE = 0xF1141826;
    public static final int CARD = 0xFF202638;
    public static final int CARD_HOVER = 0xFF2C354C;
    public static final int ACCENT = 0xFFFFDB65;
    public static final int TEXT = 0xFFF4F6FA;
    public static final int MUTED = 0xFFA8B2C7;

    private static final Logger LOG = LogManager.getLogger("TeamEvents");
    private static final String RECTANGLE =
            "lemoncraft.elementa.shaded.elementa.components.UIRoundedRectangle";
    private static MethodHandle drawRounded;
    private static boolean checked;

    private GuiArtwork() {}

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
            Method method = companion.getClass().getMethod("drawRoundedRectangle",
                    float.class, float.class, float.class, float.class, float.class, Color.class);
            MethodHandle draw = MethodHandles.publicLookup().unreflect(method).bindTo(companion);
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
