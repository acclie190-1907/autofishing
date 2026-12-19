package com.example.autofishing;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Auto Fishing cho Minecraft 1.21.11 (Fabric, Yarn) - doc truc tiep title cua server, KHONG chup anh.
 * Hang bieu tuong la cac ky tu U+25CF trong title; mau FF763A (cam) va FF0202 (do) la hai cham dac biet.
 * Cham CAM la con tro (di chuyen), cham DO la muc tieu (dich). Cam trung/sap toi do -> chuot phai.
 * Trai tim chi la so co hoi giat truot con lai.
 * Phim V: bat/tat. Phim O: che do do (in title ra chat de kiem tra).
 */
public class AutoFishing implements ClientModInitializer {

    // ===== Cau hinh =====
    static final int    DOT = 0x25CF;
    static final int    COLOR_ORANGE = 0xFF763A, COLOR_RED = 0xFF0202;
    static final double LEAD_MS = 60;          // bu tre mang + tick; chinh neu giat som/tre
    static final long   COOLDOWN_MS = 900;
    static final long   RECAST_DELAY_MS = 1000; // cho bao lau sau khi giat thi tha cau lai
    static final long   IDLE_TIMEOUT_MS = 30000; // ko thay cham sau ngan nay thi rut can va nem lai
    static final boolean DEBUG = true;         // hien trang thai tren thanh hanh dong

    private KeyBinding toggleKey, probeKey;
    private boolean enabled = false, probe = false;
    private int probeShown = 0, tickCount = 0, clicks = 0;
    private long probeLastShow = 0, lastClick = 0, recastAt = 0, changeTime = 0, idleSince = 0;
    private final Map<String, String> probeLast = new HashMap<>();
    private Field[] textFields;

    // theo doi
    private int prevO = -1, prevR = -1;
    private double vel = 0;                                // chi so / ms (co dau)

    @Override
    public void onInitializeClient() {
        KeyBinding.Category cat = KeyBinding.Category.create(Identifier.of("autofishing", "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.autofishing.toggle", GLFW.GLFW_KEY_V, cat));
        probeKey = KeyBindingHelper.registerKeyBinding(
                new KeyBinding("key.autofishing.probe", GLFW.GLFW_KEY_O, cat));
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void resetTrack() {
        prevO = -1; prevR = -1; vel = 0; changeTime = 0;
    }

    private void onTick(MinecraftClient mc) {
        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            resetTrack();
            recastAt = 0;
            idleSince = System.currentTimeMillis();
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
        if (mc.player == null || mc.inGameHud == null) return;
        if (probe) runProbe(mc);
        if (!enabled || mc.interactionManager == null) return;

        long now = System.currentTimeMillis();
        if (recastAt != 0) {
            if (now >= recastAt) {
                recastAt = 0;
                lastClick = now;
                idleSince = now;
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
            return;
        }
        if (now - lastClick < COOLDOWN_MS) return;

        int[] d = readDots(mc); // {so cham, chi so cam, chi so do}
        boolean show = DEBUG && ++tickCount % 10 == 0;
        if (d == null) {
            resetTrack();
            if (now - idleSince >= IDLE_TIMEOUT_MS) { // qua lau ko thay cham: rut can, lat nua nem lai
                lastClick = now;
                recastAt = now + RECAST_DELAY_MS;
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                mc.player.sendMessage(Text.literal("AutoFishing: 30s ko thay cham, nem lai"), true);
                return;
            }
            if (show) mc.player.sendMessage(Text.literal("AF: khong thay hang cham"), true);
            return;
        }
        idleSince = now;
        int o = d[1], r = d[2];
        if (prevO < 0) {
            prevO = o; prevR = r; changeTime = now;
            return;
        }
        if (r != prevR) { // muc tieu doi cho: vong moi, bo van toc cu
            vel = 0;
            prevO = o; prevR = r; changeTime = now;
            return;
        }
        if (o != prevO) {
            long dt = now - changeTime;
            if (dt > 0 && dt < 1500) {
                double nv = (o - prevO) / (double) dt;
                vel = (vel != 0 && Math.signum(nv) == Math.signum(vel)) ? 0.5 * vel + 0.5 * nv : nv;
            }
            changeTime = now;
        }
        prevO = o;

        double cur = o, tgt = r;
        double pred = cur + vel * ((now - changeTime) + LEAD_MS);
        pred = Math.max(0, Math.min(d[0] - 1, pred));
        boolean hit = (cur - tgt) * (pred - tgt) <= 0; // trung hoac sap vuot qua

        if (show)
            mc.player.sendMessage(Text.literal(String.format("AF cam=%d do=%d n=%d v=%.4f",
                    o, r, d[0], vel)), true);

        if (hit) {
            lastClick = now;
            recastAt = now + RECAST_DELAY_MS;
            resetTrack();
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            mc.player.sendMessage(Text.literal("AutoFishing: giat #" + (++clicks)), true);
        }
    }

    // ===== Doc title =====
    private int[] readDots(MinecraftClient mc) {
        if (textFields == null) {
            List<Field> l = new ArrayList<>();
            for (Field f : mc.inGameHud.getClass().getDeclaredFields()) {
                if (f.getType() != Text.class) continue;
                try {
                    f.setAccessible(true);
                    l.add(f);
                } catch (Exception ignored) {
                }
            }
            textFields = l.toArray(new Field[0]);
        }
        for (Field f : textFields) {
            Object v;
            try {
                v = f.get(mc.inGameHud);
            } catch (Exception e) {
                continue;
            }
            if (v == null) continue;
            int[] r = parse((Text) v);
            if (r != null) return r;
        }
        return null;
    }

    /** Tra {so cham, chi so cham cam, chi so cham do} hoac null neu khong co du ca hai. */
    private static int[] parse(Text t) {
        int[] st = {0, -1, -1};
        t.<Object>visit((style, str) -> {
            var c = style.getColor();
            int rgb = c == null ? -1 : c.getRgb();
            str.codePoints().forEach(cp -> {
                if (cp != DOT) return;
                if (rgb == COLOR_ORANGE && st[1] < 0) st[1] = st[0];
                else if (rgb == COLOR_RED && st[2] < 0) st[2] = st[0];
                st[0]++;
            });
            return Optional.empty();
        }, Style.EMPTY);
        return st[1] >= 0 && st[2] >= 0 ? st : null;
    }

    // ===== Che do do (phim O): in noi dung title/subtitle/actionbar cua server =====
    private void runProbe(MinecraftClient mc) {
        long now = System.currentTimeMillis();
        if (probeShown >= 40 || now - probeLastShow < 400) return;
        int i = 0;
        for (Field f : mc.inGameHud.getClass().getDeclaredFields()) {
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
            return Optional.empty();
        }, Style.EMPTY);
        return sb.toString();
    }
}
