package donomod;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public class DonoMod implements ClientModInitializer {
    private Pattern pattern;
    private double goal = 1e9, total = 0;
    private final Map<String, Double> top = new HashMap<>();
    private final Deque<String[]> queue = new ArrayDeque<>();
    private String[] current;
    private long start;

    @Override
    public void onInitializeClient() {
        loadConfig();
        // GAME = رسائل السيرفر فقط، عشان ما حد يزوّر تبرع من الشات
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> {
            if (overlay) return;
            Matcher m = pattern.matcher(msg.getString().replaceAll("§.", ""));
            if (m.find()) donate(m.group("name"), m.group("amount"));
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("donomod", "hud"), this::draw);
        // /dono اسم مبلغ   للتجربة، مثال: /dono Ali 500K
        ClientCommandRegistrationCallback.EVENT.register((d, a) -> d.register(
            ClientCommandManager.literal("dono").then(
                ClientCommandManager.argument("name", StringArgumentType.word()).then(
                    ClientCommandManager.argument("amount", StringArgumentType.word()).executes(c -> {
                        donate(StringArgumentType.getString(c, "name"),
                               StringArgumentType.getString(c, "amount"));
                        return 1;
                    })))));
    }

    private void loadConfig() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("donomod.properties");
        Properties p = new Properties();
        p.setProperty("regex", "^You (?:have )?received \\$?(?<amount>[\\d.,]+[KMBkmb]?) from (?<name>\\w+)");
        p.setProperty("goal", "1000000000");
        try {
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
            } else {
                try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { p.store(w, "Dono Effects"); }
            }
        } catch (IOException e) { e.printStackTrace(); }
        pattern = Pattern.compile(p.getProperty("regex"));
        goal = Double.parseDouble(p.getProperty("goal"));
    }

    private static String fmt(double v) {
        if (v >= 1e9) return String.format(Locale.ROOT, "%.1fB", v / 1e9);
        if (v >= 1e6) return String.format(Locale.ROOT, "%.1fM", v / 1e6);
        if (v >= 1e3) return String.format(Locale.ROOT, "%.0fK", v / 1e3);
        return String.format(Locale.ROOT, "%.0f", v);
    }

    private void donate(String name, String raw) {
        String s = raw.replace(",", "").toUpperCase(Locale.ROOT);
        double mult = s.endsWith("K") ? 1e3 : s.endsWith("M") ? 1e6 : s.endsWith("B") ? 1e9 : 1;
        if (mult > 1) s = s.substring(0, s.length() - 1);
        double v;
        try { v = Double.parseDouble(s) * mult; } catch (NumberFormatException e) { return; }
        total += v;
        top.merge(name, v, Double::sum);
        queue.add(new String[]{name, fmt(v), Double.toString(v)});
    }

    private void effects(double v) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        boolean big = v >= 1e6;
        mc.player.playSound(big ? SoundEvents.TOTEM_USE : SoundEvents.PLAYER_LEVELUP, 1f, 1f);
        mc.particleEngine.createTrackingEmitter(mc.player,
            big ? ParticleTypes.TOTEM_OF_UNDYING : ParticleTypes.FIREWORK, 30);
    }

    private void draw(GuiGraphics g, DeltaTracker delta) {
        var font = Minecraft.getInstance().font;
        int cx = g.guiWidth() / 2;

        // هدف البث
        double ratio = Math.min(1, total / goal);
        g.fill(cx - 90, 4, cx + 90, 30, 0xAA000000);
        g.drawCenteredString(font, "STREAM GOAL", cx, 7, 0xFFFFD54A);
        g.fill(cx - 86, 18, cx - 86 + (int) (172 * ratio), 28, 0xFFE8A321);
        g.drawCenteredString(font, fmt(total) + " / " + fmt(goal) + "  " + (int) (ratio * 100) + "%", cx, 19, 0xFFFFFFFF);

        // أكبر الداعمين
        g.fill(4, 4, 104, 54, 0xAA000000);
        g.drawCenteredString(font, "أكبر الداعمين", 54, 7, 0xFFFFD54A);
        var best = top.entrySet().stream()
            .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(3).toList();
        for (int i = 0; i < best.size(); i++)
            g.drawString(font, (i + 1) + ". " + best.get(i).getKey() + " $" + fmt(best.get(i).getValue()), 8, 19 + i * 11, 0xFFFFFFFF);

        // التنبيه الكبير، واحد ورا الثاني
        long now = System.currentTimeMillis();
        if (current == null || now - start > 4000) {
            current = queue.poll();
            if (current == null) return;
            start = now;
            effects(Double.parseDouble(current[2]));
        }
        float scale = 1f + 2f * Math.min(1f, (now - start) / 300f);
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(cx, g.guiHeight() / 3f);
        pose.scale(scale, scale);
        g.drawCenteredString(font, "$" + current[1], 0, -5, 0xFFFFD700);
        pose.popMatrix();
        g.drawCenteredString(font, "+ " + current[0], cx, g.guiHeight() / 3 + 22, 0xFFFFFFFF);
    }
}
