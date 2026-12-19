package com.example.autofishing;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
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
    static final int    STRIDE = 2;
    static final int    MIN_PIXELS = 6;
    static final double TOLERANCE = 0.012;   // ti le chieu rong man hinh
    static final long   LEAD_MS = 90;        // bu tre (tick 20Hz + chup anh)
    static final long   COOLDOWN_MS = 900;
    static final long   RECAST_DELAY_MS = 1000; // cho bao lau sau khi giat thi tha cau lai

    private KeyBinding toggleKey;
    private boolean enabled = false;
    private volatile boolean capturing = false;

    private double prevRedX = Double.NaN;
    private long prevTime = 0, lastClick = 0;
    private volatile long recastAt = 0;
    private int clicks = 0;

    @Override
    public void onInitializeClient() {
        KeyBinding.Category cat = KeyBinding.Category.create(Identifier.of("autofishing", "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.autofishing.toggle", GLFW.GLFW_KEY_V, cat));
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
        if (!enabled || mc.player == null || mc.interactionManager == null || capturing) return;
        if (recastAt != 0) {
            if (System.currentTimeMillis() >= recastAt) {
                recastAt = 0;
                lastClick = System.currentTimeMillis();
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
            return;
        }
        if (System.currentTimeMillis() - lastClick < COOLDOWN_MS) return;

        capturing = true;
        ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), img -> {
            try (img) {
                process(mc, img);
            } catch (Exception ignored) {
            } finally {
                capturing = false;
            }
        });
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
