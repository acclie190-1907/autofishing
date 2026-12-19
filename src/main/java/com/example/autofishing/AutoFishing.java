package com.example.autofishing;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

/**
 * Auto Fishing cho Minecraft 1.21.11 (Fabric, Yarn).
 * Doc framebuffer -> tim cham do (di chuyen) + bieu tuong cam (muc tieu) -> trung thi chuot phai.
 * Phim V: bat/tat.
 */
public class AutoFishing implements ClientModInitializer {

    // ===== Cau hinh =====
    static final double X0 = 0.24, X1 = 0.76, Y0 = 0.34, Y1 = 0.50; // vung quet (ti le man hinh)
    static final int    STRIDE = 1;
    static final int    DOWNSCALE = 2;       // chup anh nho di 2 lan cho nhe
    static final int    SCAN_EVERY_TICKS = 1; // neu van lag: dat 2
    static final boolean DEBUG = true;       // hien so diem anh do/cam tren thanh hanh dong
    static final int    MIN_PIXELS = 6;
    static final double TOLERANCE = 0.012;   // ti le chieu rong man hinh
    static final long   LEAD_MS = 90;        // bu tre (tick 20Hz + chup anh)
    static final long   COOLDOWN_MS = 900;
    static final long   RECAST_DELAY_MS = 1000; // cho bao lau sau khi giat thi tha cau lai

    private KeyBinding toggleKey, probeKey;
    private boolean probe = false;
    private int probeShown = 0;
    private long probeLastShow = 0;
    private final java.util.Map<String, String> probeLast = new java.util.HashMap<>();
    private boolean enabled = false;
    private volatile boolean capturing = false;
    private volatile long captureStart = 0;
    private int tickCount = 0, dbgRed = 0, dbgOrg = 0, dbgW = 0, dbgH = 0;
    private volatile String lastError = "";

    private double prevRedX = Double.NaN;
    private long prevTime = 0, lastClick = 0;
    private volatile long recastAt = 0;
    private int clicks = 0;

    @Override
    public void onInitializeClient() {
        KeyBinding.Category cat = KeyBinding.Category.create(Identifier.of("autofishing", "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.autofishing.toggle", GLFW.GLFW_KEY_V, cat));
        probeKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.autofishing.probe", GLFW.GLFW_KEY_O, cat));
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(MinecraftClient mc) {
        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            prevRedX = Double.NaN;
            recastAt = 0;
            if (mc.player != null)
                mc.player.sendMessage(Text.literal("AutoFishing: " + (enabled ? "BAT" : "TAT")), true);
        }
        while (probeKey.wasPressed()) {
            probe = !probe;
            probeShown = 0;
            probeLast.clear();
            if (mc.player != null)
                mc.player.sendMessage(Text.literal("AF probe: " + (probe ? "BAT" : "TAT")), true);
        }
        if (probe && mc.player != null && mc.inGameHud != null) runProbe(mc);
        if (enabled && capturing && System.currentTimeMillis() - captureStart > 1500) {
            capturing = false;
            lastError = "timeout chup anh";
        }
        if (!enabled || mc.player == null || mc.interactionManager == null || capturing) return;
        if (recastAt != 0) {
            if (System.currentTimeMillis() >= recastAt) {
                recastAt = 0;
                lastClick = System.currentTimeMillis();
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
            return;
        }
        if (DEBUG && ++tickCount % 10 == 0)
            mc.player.sendMessage(Text.literal("AF " + dbgW + "x" + dbgH + " do=" + dbgRed + " cam=" + dbgOrg
                    + (lastError.isEmpty() ? "" : " loi=" + lastError)), true);
        if (System.currentTimeMillis() - lastClick < COOLDOWN_MS) return;
        if (tickCount % SCAN_EVERY_TICKS != 0) return;

        capturing = true;
        captureStart = System.currentTimeMillis();
        ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), DOWNSCALE, img -> {
            try (img) {
                process(mc, img);
            } catch (Exception e) {
                lastError = e.getClass().getSimpleName();
            } finally {
                capturing = false;
            }
        });
    }

    // ===== Che do do tim (phim B): in noi dung title/subtitle/actionbar cua server =====
    private void runProbe(MinecraftClient mc) {
        long now = System.currentTimeMillis();
        if (probeShown >= 40 || now - probeLastShow < 400) return;
        int i = 0;
        for (java.lang.reflect.Field f : mc.inGameHud.getClass().getDeclaredFields()) {
            if (f.getType() != Text.class) continue;
            String key = "T" + (i++) + ":" + f.getName();
            String d;
            try {
                f.setAccessible(true);
                Object v = f.get(mc.inGameHud);
                d = v == null ? "" : describe((Text) v);
            } catch (Exception e) {
                d = "ERR " + e.getClass().getSimpleName();
            }
            if (!d.isEmpty() && !d.equals(probeLast.get(key))) {
                probeLast.put(key, d);
                probeShown++;
                probeLastShow = now;
                mc.player.sendMessage(Text.literal(key + " = " + d), false);
            }
        }
    }

    private static String describe(Text t) {
        StringBuilder sb = new StringBuilder();
        t.<Object>visit((style, str) -> {
            var c = style.getColor();
            sb.append('[').append(c == null ? "none" : String.format("%06X", c.getRgb())).append(']');
            str.codePoints().forEach(cp -> sb.append(cp < 128 ? String.valueOf((char) cp) : String.format("<%X>", cp)));
            return java.util.Optional.empty();
        }, Style.EMPTY);
        return sb.toString();
    }

    private void process(MinecraftClient mc, NativeImage img) {
        long now = System.currentTimeMillis();
        int w = img.getWidth(), h = img.getHeight();
        int xa = (int) (w * X0), xb = (int) (w * X1), ya = (int) (h * Y0), yb = (int) (h * Y1);

        long redSum = 0, redCnt = 0, orgSum = 0, orgCnt = 0;
        for (int y = ya; y < yb; y += STRIDE) {
            for (int x = xa; x < xb; x += STRIDE) {
                int c = img.getColorArgb(x, y);
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                if (r > 220 && g < 40 && b < 40) { redSum += x; redCnt++; }
                else if (r > 230 && g > 100 && g < 150 && b > 40 && b < 100) { orgSum += x; orgCnt++; }
            }
        }
        dbgW = w; dbgH = h; dbgRed = (int) redCnt; dbgOrg = (int) orgCnt;
        if (redCnt < MIN_PIXELS || orgCnt < MIN_PIXELS) { prevRedX = Double.NaN; return; }

        double redX = (double) redSum / redCnt, targetX = (double) orgSum / orgCnt;
        double tol = TOLERANCE * w;
        boolean hit = Math.abs(redX - targetX) <= tol;

        if (!hit && !Double.isNaN(prevRedX) && now > prevTime) {
            double v = (redX - prevRedX) / (now - prevTime);
            double predicted = redX + v * LEAD_MS;
            hit = (redX - targetX) * (predicted - targetX) < 0 || Math.abs(predicted - targetX) <= tol;
        }
        prevRedX = redX;
        prevTime = now;

        if (hit) {
            lastClick = now;
            recastAt = now + RECAST_DELAY_MS;
            prevRedX = Double.NaN;
            mc.execute(() -> {
                if (mc.player != null && mc.interactionManager != null) {
                    mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                    mc.player.sendMessage(Text.literal("AutoFishing: giat #" + (++clicks)), true);
                }
            });
        }
    }
}
