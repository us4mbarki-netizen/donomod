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
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.sounds.SoundEvents;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public class DonoMod implements ClientModInitializer {
    private static final String NAME = "(?<name>[.+*]?\\w{1,16})";
    private static final String AMOUNT = "\\$? ?(?<amount>\\d[\\d.,]*[KMBkmb]?)";
    // [^:] يمنع أي لاعب يزوّر تبرع بالشات
    private final List<Pattern> patterns = new ArrayList<>(List.of(
        Pattern.compile("^[^:]{0,30}?" + NAME + " (?:has )?(?:paid|sent|gave) you " + AMOUNT, Pattern.CASE_INSENSITIVE),
        Pattern.compile("^[^:]{0,30}?(?:received|got) " + AMOUNT + " from " + NAME, Pattern.CASE_INSENSITIVE)));
    private boolean showAlerts = true, showGoal = true, showTop = true, openMenu = false;
    private boolean sound = true, particles = true;
    private double min = 0;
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
            String text = msg.getString().replaceAll("§.", "").trim();
            for (Pattern pt : patterns) {
                Matcher m = pt.matcher(text);
                if (m.find()) { donate(m.group("name"), m.group("amount")); break; }
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (openMenu) { openMenu = false; mc.setScreen(new Menu()); }
        });
        ClientCommandRegistrationCallback.EVENT.register((d, a) -> d.register(
            ClientCommandManager.literal("streamer").executes(c -> { openMenu = true; return 1; })));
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
        p.setProperty("regex", "");
        p.setProperty("goal", "1000000000");
        try {
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); }
            } else {
                try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) { p.store(w, "Dono Effects"); }
            }
        } catch (IOException e) { e.printStackTrace(); }
        String custom = p.getProperty("regex", "");
        // السطر القديم بالإعدادات ما يضر، أي regex غير فاضي ينضاف
        if (!custom.isBlank()) patterns.add(Pattern.compile(custom));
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
        if (v < min) return;
        total += v;
        top.merge(name, v, Double::sum);
        queue.add(new String[]{name, fmt(v), Double.toString(v)});
    }

    private void effects(double v) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        boolean big = v >= 1e6;
        if (sound) mc.player.playSound(big ? SoundEvents.TOTEM_USE : SoundEvents.PLAYER_LEVELUP, 1f, 1f);
        if (particles) mc.particleEngine.createTrackingEmitter(mc.player,
            big ? ParticleTypes.TOTEM_OF_UNDYING : ParticleTypes.FIREWORK, 30);
    }

    private void draw(GuiGraphics g, DeltaTracker delta) {
        var font = Minecraft.getInstance().font;
        int cx = g.guiWidth() / 2;

        if (showGoal) {
            double ratio = Math.min(1, total / goal);
            g.fill(cx - 90, 40, cx + 90, 66, 0xAA000000);
            g.drawCenteredString(font, "STREAM GOAL", cx, 43, 0xFFFFD54A);
            g.fill(cx - 86, 54, cx - 86 + (int) (172 * ratio), 64, 0xFFE8A321);
            g.drawCenteredString(font, fmt(total) + " / " + fmt(goal) + "  " + (int) (ratio * 100) + "%", cx, 55, 0xFFFFFFFF);
        }
        if (showTop) {
            g.fill(4, 14, 120, 64, 0xAA000000);
            g.drawCenteredString(font, "أكبر الداعمين", 62, 17, 0xFFFFD54A);
            var best = top.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(3).toList();
            for (int i = 0; i < best.size(); i++)
                g.drawString(font, (i + 1) + ". " + best.get(i).getKey() + " $" + fmt(best.get(i).getValue()), 8, 29 + i * 11, 0xFFFFFFFF);
        }

        // التنبيه الكبير، واحد ورا الثاني
        long now = System.currentTimeMillis();
        if (current == null || now - start > 4000) {
            current = queue.poll();
            if (current == null) return;
            start = now;
            effects(Double.parseDouble(current[2]));
        }
        if (!showAlerts) return;
        float t = (now - start) / 1000f;
        int cy = g.guiHeight() / 2;
        float pop = Math.min(1f, t / 0.35f);
        float bounce = pop + (float) Math.sin(pop * Math.PI) * 0.35f;
        var pose = g.pose();

        // أشعة ضوء طالعة لفوق من الصندوق
        for (int i = -4; i <= 4; i++) {
            pose.pushMatrix();
            pose.translate(cx, cy);
            pose.rotate(i * 0.24f + (float) Math.sin(t * 2 + i) * 0.04f);
            int len = (int) ((i % 2 == 0 ? 90 : 62) * pop);
            g.fillGradient(-4, -len, 4, 0, 0x00FFC83C, 0xAAFFD766);
            g.fillGradient(-1, -len - 8, 1, 0, 0x00FFFFFF, 0xCCFFF2B0);
            pose.popMatrix();
        }

        // الصندوق
        pose.pushMatrix();
        pose.translate(cx, cy + 6);
        pose.scale(4f * bounce, 4f * bounce);
        g.renderItem(new ItemStack(Items.CHEST), -8, -8);
        pose.popMatrix();

        // الرأس فوق الصندوق
        pose.pushMatrix();
        pose.translate(cx, cy - 48 + (float) Math.sin(t * 4) * 3);
        pose.scale(2.2f * pop, 2.2f * pop);
        g.renderItem(new ItemStack(Items.PLAYER_HEAD), -8, -8);
        pose.popMatrix();

        // عملات ذهبية تنفجر حوالين الصندوق
        ItemStack coin = new ItemStack(Items.GOLD_NUGGET);
        for (int i = 0; i < 24; i++) {
            float life = (t * 0.8f + i * 0.119f) % 1.2f;
            float vx = (i - 11.5f) * 8f, vy = -95f - (i * 41 % 70);
            g.renderItem(coin, cx + (int) (vx * life) - 8, cy + (int) (vy * life + 125f * life * life) - 8);
        }

        // المبلغ الذهبي الكبير فوق الكل
        pose.pushMatrix();
        pose.translate(cx, cy - 16);
        pose.scale(3.5f * bounce, 3.5f * bounce);
        String amount = "$" + current[1];
        g.drawString(font, amount, -font.width(amount) / 2 + 1, -3, 0xFF6B3E00, false);
        g.drawString(font, amount, -font.width(amount) / 2, -4, 0xFFFFD23A, false);
        pose.popMatrix();

        // اسم الداعم
        String who = "+ " + current[0];
        int w = font.width(who) / 2 + 5;
        g.fill(cx - w, cy + 40, cx + w, cy + 54, 0xBB000000);
        g.drawCenteredString(font, who, cx, cy + 43, 0xFFFFFFFF);
    }

    private record Card(String title, String value, boolean on, Runnable action) {}

    private class Menu extends Screen {
        Menu() { super(Component.literal("Streamer")); }

        private List<Card> cards() {
            return List.of(
                toggle("تنبيهات الدعم", showAlerts, () -> showAlerts = !showAlerts),
                toggle("الصوت", sound, () -> sound = !sound),
                toggle("هدف البث", showGoal, () -> showGoal = !showGoal),
                toggle("أكثر الداعمين", showTop, () -> showTop = !showTop),
                toggle("تأثيرات الجزيئات", particles, () -> particles = !particles),
                new Card("مبلغ الهدف", "$" + fmt(goal), true, () -> goal = goal >= 1e10 ? 1e6 : goal * 10),
                new Card("أقل مبلغ", "$" + fmt(min), true, () -> min = min >= 1e6 ? 0 : min == 0 ? 1e3 : min * 10),
                new Card("مجموع الدعم", "$" + fmt(total), true, () -> {}),
                new Card("تجربة", "$500K", true, () -> { donate("Test", "500K"); onClose(); }),
                new Card("تصفير", "مسح الكل", false, () -> { total = 0; top.clear(); queue.clear(); current = null; }));
        }

        private Card toggle(String title, boolean on, Runnable r) {
            return new Card(title, on ? "تشغيل" : "إيقاف", on, r);
        }

        private int cardX(int i) { return width / 2 - 154 + (i % 2) * 158; }
        private int cardY(int i) { return height / 2 - 82 + (i / 2) * 34; }

        private boolean over(int i, double mx, double my) {
            return mx >= cardX(i) && mx < cardX(i) + 150 && my >= cardY(i) && my < cardY(i) + 30;
        }

        @Override
        public void render(GuiGraphics g, int mx, int my, float delta) {
            super.render(g, mx, my, delta);
            g.fill(width / 2 - 162, height / 2 - 106, width / 2 + 162, height / 2 + 94, 0xEE15161C);
            g.drawCenteredString(font, "STREAMER", width / 2, height / 2 - 98, 0xFFFFC83C);
            var list = cards();
            for (int i = 0; i < list.size(); i++) {
                Card c = list.get(i);
                int x = cardX(i), y = cardY(i);
                g.fill(x, y, x + 150, y + 30, over(i, mx, my) ? 0xFF454B66 : 0xFF31364A);
                g.fill(x, y + 28, x + 150, y + 30, c.on() ? 0xFFFFC83C : 0xFF555A6E);
                // مفتاح التشغيل
                g.fill(x + 6, y + 9, x + 30, y + 19, c.on() ? 0xFF35B04A : 0xFF6A6F80);
                int knob = c.on() ? x + 21 : x + 7;
                g.fill(knob, y + 10, knob + 8, y + 18, 0xFFFFFFFF);
                g.drawString(font, c.title(), x + 144 - font.width(c.title()), y + 5, 0xFFFFFFFF);
                g.drawString(font, c.value(), x + 144 - font.width(c.value()), y + 17, c.on() ? 0xFF7CFF8A : 0xFFB0B4C0);
            }
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
            var list = cards();
            for (int i = 0; i < list.size(); i++) {
                if (over(i, event.x(), event.y())) {
                    list.get(i).action().run();
                    return true;
                }
            }
            return super.mouseClicked(event, doubled);
        }
    }
}
