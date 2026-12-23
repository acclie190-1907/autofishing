package com.example.autofishing;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.item.FishingRodItem;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.slot.SlotActionType;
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
 * Hang bieu tuong la cac ky tu U+25CF trong title: cham CAM (FF763A) la con tro chay, cham DO (FF0202) la dich.
 * Khi cham DO bien mat (sau khi da thay no) -> giat can (chuot phai). Trai tim chi la so co hoi con lai.
 * Mod kiem tra can cau da nem (fishHook != null) hay chua truoc khi nem/thu, nen khong bi lech nhip.
 * Phim V: bat/tat. Phim O: che do do (in title ra chat de kiem tra).
 */
public class AutoFishing implements ClientModInitializer {

    // ===== Cau hinh =====
    static final int    DOT = 0x25CF;
    static final int    COLOR_ORANGE = 0xFF763A, COLOR_RED = 0xFF0202, COLOR_GRAY = 0x555555;
    static final long   COOLDOWN_MS = 900;      // sau moi lan giat, nghi ngan nay
    static final long   RECAST_DELAY_MS = 1000; // sau lan bam gan nhat, cho ngan nay roi moi nem lai
    static final long   IDLE_TIMEOUT_MS = 30000; // da nem can ma ko thay hang cham ngan nay thi thu can ve
    static final boolean DEBUG = true;          // hien trang thai tren thanh hanh dong

    private KeyBinding toggleKey, probeKey;
    private boolean enabled = false, probe = false, seenRed = false;
    private int probeShown = 0, tickCount = 0, clicks = 0;
    private long probeLastShow = 0, lastClick = 0, idleSince = 0, lastSwap = 0;
    private int lastRodSlot = -1; // o hotbar vua cam can cau luc mod dang bat
    private final Map<String, String> probeLast = new HashMap<>();
    private Field[] textFields;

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
            seenRed = false;
            lastClick = 0;
            lastRodSlot = -1;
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
        boolean show = DEBUG && ++tickCount % 10 == 0;
        int sel = mc.player.getInventory().getSelectedSlot();
        if (mc.player.getMainHandStack().getItem() instanceof FishingRodItem) {
            lastRodSlot = sel;
        } else {
            // can vua hong: tay cam dung o hotbar cu da trong -> tim can khac trong nguoi dua vao dung o do
            if (sel == lastRodSlot && mc.player.getMainHandStack().isEmpty()
                    && !(mc.currentScreen instanceof HandledScreen<?>)) { // menu ESC/chat van thay duoc; tui do/ruong thi khong
                if (now - lastSwap >= 500) {
                    lastSwap = now;
                    swapInRod(mc, sel);
                }
            } else if (show) {
                mc.player.sendMessage(Text.literal("AF: khong cam can cau"), true);
            }
            return;
        }
        boolean cast = mc.player.fishHook != null; // can da duoc nem xuong nuoc
        int[] d = readRow(mc); // {so cham, chi so cam, chi so do} hoac null neu ko co hang cham

        if (show)
            mc.player.sendMessage(Text.literal(d == null
                    ? "AF: can=" + (cast ? "da nem" : "dang thu") + ", ko thay hang cham"
                    : String.format("AF: can=%s cam=%d do=%d n=%d", cast ? "da nem" : "dang thu", d[1], d[2], d[0])), true);

        if (d != null) { // dang choi minigame
            idleSince = now;
            if (d[2] >= 0) {          // cham do con -> cho no bien mat
                seenRed = true;
                return;
            }
            if (seenRed && now - lastClick >= COOLDOWN_MS) { // cham do vua bien mat -> giat
                seenRed = false;
                lastClick = now;
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                mc.player.sendMessage(Text.literal("AutoFishing: giat #" + (++clicks)), true);
            }
            return;
        }

        seenRed = false;
        if (now - lastClick < COOLDOWN_MS) return;
        if (!cast) {
            // can dang thu ve: nem ra (cho RECAST_DELAY sau lan bam truoc de ban tin nem kip toi)
            if (now - lastClick >= RECAST_DELAY_MS) {
                lastClick = now;
                idleSince = now;
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
        } else if (now - idleSince >= IDLE_TIMEOUT_MS) {
            // can da nem lau ma ko co gi: thu ve, vong sau tu nem lai
            lastClick = now;
            idleSince = now;
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            mc.player.sendMessage(Text.literal("AutoFishing: 30s ko co gi, thu can"), true);
        }
    }

    /** Tim can cau trong nguoi (uu tien kho do, roi cac o hotbar khac) va dua vao o hotbar dang cam. */
    private void swapInRod(MinecraftClient mc, int hotbarSlot) {
        List<ItemStack> st = mc.player.getInventory().getMainStacks(); // 0-8 hotbar, 9-35 kho do
        int found = -1;
        for (int i = 9; i < st.size() && found < 0; i++)
            if (st.get(i).getItem() instanceof FishingRodItem) found = i;
        for (int i = 0; i < 9 && found < 0; i++)
            if (i != hotbarSlot && st.get(i).getItem() instanceof FishingRodItem) found = i;
        if (found < 0) {
            enabled = false;
            mc.player.sendMessage(Text.literal("AutoFishing: het can cau, TAT"), true);
            return;
        }
        int slotId = found < 9 ? 36 + found : found; // chi so o trong PlayerScreenHandler
        mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, slotId, hotbarSlot,
                SlotActionType.SWAP, mc.player);
        mc.player.sendMessage(Text.literal("AutoFishing: da thay can moi"), true);
    }

    // ===== Doc title =====
    private int[] readRow(MinecraftClient mc) {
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

    /** Tra {so cham, chi so cam (-1 neu ko co), chi so do (-1 neu ko co)} neu text la hang cham minigame, nguoc lai null. */
    private static int[] parse(Text t) {
        int[] st = {0, -1, -1, 0}; // so cham, cam, do, so cham ko phai mau xam (hang phu 555555 bi loai)
        t.<Object>visit((style, str) -> {
            var c = style.getColor();
            int rgb = c == null ? -1 : c.getRgb();
            str.codePoints().forEach(cp -> {
                if (cp != DOT) return;
                if (rgb == COLOR_ORANGE && st[1] < 0) st[1] = st[0];
                else if (rgb == COLOR_RED && st[2] < 0) st[2] = st[0];
                if (rgb != COLOR_GRAY) st[3]++;
                st[0]++;
            });
            return Optional.empty();
        }, Style.EMPTY);
        return st[3] >= 5 ? new int[]{st[0], st[1], st[2]} : null;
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
