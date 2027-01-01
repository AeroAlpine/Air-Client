package com.coflnet.terminal;

import com.coflnet.flipper.data.ItemNames;
import com.coflnet.terminal.TerminalFeed.Level;
import com.coflnet.terminal.TerminalFeed.Point;
import com.coflnet.terminal.TerminalFeed.Quote;
import com.coflnet.terminal.TerminalFeed.Snapshot;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static net.minecraft.client.input.InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER;
import static org.lwjgl.glfw.GLFW.*;

/** Exercises the real screen against fictional data, without opening live feeds or the user's book. */
public final class TerminalGameTest implements FabricClientGameTest {
    private static final String DIAMOND = "ENCHANTED_DIAMOND";
    private ClientGameTestContext context;

    @Override public void runTest(ClientGameTestContext context) {
        this.context = context;
        var source = new Fixture();
        var book = new TerminalBook();
        book.selected = DIAMOND;
        book.stars.addAll(List.of("BOOSTER_COOKIE", "ENCHANTED_GOLD", "HYPERION"));
        book.holdings.put("BOOSTER_COOKIE", new TerminalBook.Position(5, 12_500_000));
        book.holdings.put("ENCHANTED_GOLD", new TerminalBook.Position(8_000, 724));
        book.holdings.put("ENCHANTED_BLAZE_ROD", new TerminalBook.Position(80, 339_000));
        book.holdings.put("ASPECT_OF_THE_END", new TerminalBook.Position(6, 215_000));
        book.alerts.put("HYPERION", new TerminalBook.Alert(1_200_000_000, false));
        book.alerts.put("BOOSTER_COOKIE", new TerminalBook.Alert(15_000_000, true));

        int oldScale = context.computeOnClient(mc -> mc.options.guiScale().get());
        try {
            resize(1600, 900);
            context.setScreen(TitleScreen::new);
            var parent = context.computeOnClient(mc -> mc.gui.screen());
            context.setScreen(() -> new TerminalScreen(parent, source, book));
            capture("market");
            click(306, 460);
            context.waitTicks(3);
            click(306, 460);
            click(770, 96);
            check(context.computeOnClient(mc -> book.stars.contains(DIAMOND)), "Watchlist did not add diamond");
            click(342, 151);
            capture("candles");
            click(398, 151);
            capture("depth");
            click(455, 151);
            capture("backtest");
            click(286, 151);
            shortcut(GLFW_KEY_2);
            capture("heatmap");
            shortcut(GLFW_KEY_3);
            capture("craft");
            click(156, 131);
            input(512,98,"aspect of the end");
            context.waitTicks(4);
            click(237,193);
            click(887,535);
            context.waitTicks(3);
            click(770,96);
            check(context.computeOnClient(mc -> book.stars.contains("ASPECT_OF_THE_END")), "Recipe to market navigation");
            click(45,126);
            click(90,175);
            shortcut(GLFW_KEY_4);
            input(900, 183, "3200");
            input(900, 232, "1250.5");
            click(900, 271);
            var saved = context.computeOnClient(mc -> TerminalBook.decode(book.encode()));
            check(new TerminalBook.Position(3200, 1250.5).equals(saved.holdings.get(DIAMOND)),
                    "Saved paper position did not round-trip");
            check(saved.stars.contains(DIAMOND), "Saved watchlist did not round-trip");
            capture("portfolio");
            shortcut(GLFW_KEY_1);
            input(970, 491, "2.5k");
            click(919,524);
            check(context.computeOnClient(mc -> book.alerts.get(DIAMOND).target()==2500), "Saving an alert");
            click(919,524);
            check(context.computeOnClient(mc -> !book.alerts.containsKey(DIAMOND)), "Cancelling an alert");
            click(120, 126);
            capture("auctions");
            click(205, 126);
            capture("watchlist");
            click(45, 126);
            input(88, 98, "ENCHANTED_GOLD");
            context.waitTicks(4);
            click(80, 175);
            click(770, 96);
            check(context.computeOnClient(mc -> !book.stars.contains("ENCHANTED_GOLD")), "Filtering and watchlist removal");
            click(229,98);
            click(45,126);
            resize(960, 540);
            capture("small");
            context.runOnClient(mc -> {
                mc.gui.screen().onClose();
                check(mc.gui.screen() == parent, "Closing the terminal lost its parent");
            });
            if (Boolean.getBoolean("air.terminal.live")) {
                resize(1600, 900);
                context.runOnClient(mc -> com.coflnet.ahflipper.AhFlipperMod.openTerminal());
                for(int i=0;i<100;i++) {
                    if (context.computeOnClient(mc -> TerminalFeed.live().history(DIAMOND).size()>1
                            && TerminalFeed.live().snapshot().auctionAt()>0)) break;
                    context.waitTicks(5);
                }
                capture("live");
                click(342,151);
                capture("live-candles");
                shortcut(GLFW_KEY_3);
                capture("live-craft");
                context.runOnClient(mc -> {
                    var feed=TerminalFeed.live();
                    System.out.println("Live items: "+feed.snapshot().quotes().size()+" history: "+feed.history(DIAMOND).size());
                    mc.gui.screen().onClose();
                    check(feed.snapshot().bazaarAt()>0 && feed.snapshot().auctionAt()>0 && feed.history(DIAMOND).size()>1,
                            "Live sample did not return both venues and a chart");
                });
            }
            System.out.println("PASS Market Terminal charts, desks, watchlist, paper position, resize and navigation");
        } finally {
            context.runOnClient(mc -> {
                mc.options.guiScale().set(oldScale);
                mc.resizeGui();
            });
        }
    }

    private void resize(int width, int height) {
        context.getInput().resizeWindow(width, height);
        context.runOnClient(mc -> {
            mc.options.guiScale().set(2);
            mc.resizeGui();
        });
        context.getInput().setCursorPos(4, 4);
        context.waitTicks(4);
    }

    private void shortcut(int key) {
        context.runOnClient(mc -> check(mc.gui.screen().keyPressed(new KeyEvent(key, 0, EDIT_SHORTCUT_KEY_MODIFIER)),
                "Unhandled terminal shortcut " + key));
    }

    private void input(int x, int y, String value) {
        click(x, y);
        shortcut(GLFW_KEY_A);
        context.runOnClient(mc -> value.codePoints().forEach(cp -> mc.gui.screen().charTyped(new CharacterEvent(cp))));
    }

    private void click(int x, int y) {
        context.waitTicks(3);
        context.runOnClient(mc -> {
            var screen = mc.gui.screen();
            float scale = Math.min(screen.width / 1056f, screen.height / 550f);
            var event = new MouseButtonEvent(x * scale, y * scale, new MouseButtonInfo(0, 0));
            check(screen.mouseClicked(event, false), "Unhandled terminal click at " + x + ", " + y);
            screen.mouseReleased(event);
        });
    }

    private void capture(String name) {
        context.waitTicks(6);
        context.takeScreenshot("terminal-" + name);
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static final class Fixture implements TerminalSource {
        private final List<Quote> quotes = new ArrayList<>();
        private final Map<String, List<Point>> history = new HashMap<>();
        private final Snapshot snapshot;

        Fixture() {
            bazaar(DIAMOND, 1376.9, 6.42, 54_236_000);
            bazaar("ENCHANTED_GOLD", 689.7, -4.11, 42_562_910);
            bazaar("ENCHANTED_ENDER_PEARL", 248.6, 2.61, 38_350_120);
            bazaar("ENCHANTED_COAL", 1097.1, 0.94, 34_103_250);
            bazaar("ENCHANTED_EMERALD", 1102.4, -1.32, 30_772_490);
            bazaar("ENCHANTED_IRON", 1340.5, 3.48, 29_145_360);
            bazaar("ENCHANTED_BLAZE_POWDER", 2120.3, 5.56, 23_940_274);
            bazaar("ENCHANTED_REDSTONE", 523.8, -2.37, 22_640_000);
            bazaar("ENCHANTED_COBBLESTONE", 481.3, 0.46, 20_130_600);
            bazaar("ENCHANTED_SUGAR", 412.8, -5.47, 19_942_250);
            bazaar("ENCHANTED_POTATO", 536.6, 3.01, 17_563_853);
            bazaar("ENCHANTED_MITHRIL", 1745.9, -3.72, 15_821_211);
            bazaar("ENCHANTED_EYE_OF_ENDER", 5230.6, 7.12, 12_860_240);
            bazaar("ENCHANTED_OBSIDIAN", 4506.3, -6.21, 10_863_120);
            bazaar("ENCHANTED_GLOWSTONE_DUST", 2150.6, 2.91, 9_460_728);
            bazaar("ENCHANTED_CARROT", 576.2, 1.94, 8_530_796);
            bazaar("ENCHANTED_GOLDEN_CARROT", 98_570, -1.71, 2_453_215);
            bazaar("ENCHANTED_DIAMOND_BLOCK", 233_150, 6.82, 541_820);
            bazaar("ENCHANTED_COAL_BLOCK", 182_314, 1.48, 315_320);
            bazaar("ENCHANTED_IRON_BLOCK", 210_246, -2.51, 364_130);
            bazaar("ENCHANTED_GOLD_BLOCK", 110_159, -3.76, 254_916);
            bazaar("ENCHANTED_REDSTONE_BLOCK", 91_387, 4.93, 162_927);
            bazaar("ENCHANTED_BLAZE_ROD", 354_900, 9.18, 123_239);
            bazaar("ENCHANTED_SUGAR_CANE", 67_481, -1.58, 433_123);
            bazaar("ENCHANTED_BAKED_POTATO", 90_723, 1.56, 264_581);
            bazaar("COMPACTOR", 4420.5, -4.82, 156_380);
            bazaar("SUPER_COMPACTOR_3000", 141_360, 1.29, 68_210);
            bazaar("ENCHANTED_LAVA_BUCKET", 392_813, -3.58, 39_803);
            bazaar("BOOSTER_COOKIE", 13_625_312, 2.16, 164_322);
            bazaar("SUMMONING_EYE", 1_103_492, -7.43, 82_563);
            bazaar("HOT_POTATO_BOOK", 109_410, 4.72, 867_253);
            bazaar("ABSOLUTE_ENDER_PEARL", 21_873, -0.84, 125_381);
            auction("HYPERION", "Hyperion", 1_485_000_000, 4.52, 126);
            auction("TERMINATOR", "Terminator", 683_500_000, -2.1, 233);
            auction("ASPECT_OF_THE_END", "Aspect of the End", 209_400, 1.18, 342);
            auction("ASPECT_OF_THE_VOID", "Aspect of the Void", 7_412_389, 2.36, 152);
            auction("GIANTS_SWORD", "Giant's Sword", 145_382_000, -2.92, 48);
            auction("BLAZE_CHESTPLATE", "Blaze Chestplate", 3_014_322, 6.53, 32);
            auction("BLAZE_BOOTS", "Blaze Boots", 1_568_482, -3.72, 94);
            auction("BLAZE_HELMET", "Blaze Helmet", 1_930_108, 1.37, 63);
            auction("BLAZE_LEGGINGS", "Blaze Leggings", 2_531_204, -5.26, 42);
            auction("NECRON_BOOTS", "Necron's Boots", 13_650_000, 3.70, 39);
            auction("SHADOW_FURY", "Shadow Fury", 51_432_100, -2.88, 57);
            auction("SPIRIT_BOW", "Spirit Bow", 7_501_000, 5.73, 72);
            long now = System.currentTimeMillis();
            snapshot = new Snapshot(List.copyOf(quotes), now, now, false, "DEMO  /  FICTIONAL QUOTES");
            for (Quote q : quotes) history.put(q.id(), points(q, now));
        }

        private void auction(String id, String name, double price, double change, long volume) {
            quotes.add(new Quote(id, name, true, price, 0, 0, volume, price / (1 + change / 100), List.of(), List.of()));
        }

        private void bazaar(String id, double ask, double change, long volume) {
            var bids = new ArrayList<Level>();
            var asks = new ArrayList<Level>();
            var random = new Random(id.hashCode());
            double bid = Math.round(ask * (0.975 + 0.02 * random.nextDouble()) * 10) / 10.0;
            for (int i = 0; i < 20; i++) {
                double offset = Math.round(ask * i * 0.0014 * 10) / 10.0;
                bids.add(new Level(bid - offset, 1 + (long) (volume / 800.0 * random.nextDouble())));
                asks.add(new Level(ask + offset, 1 + (long) (volume / 800.0 * random.nextDouble())));
            }
            quotes.add(new Quote(id, ItemNames.displayName(id), false, ask, bid, ask, volume, ask / (1 + change / 100),
                    List.copyOf(bids), List.copyOf(asks)));
        }

        // A seeded walk tied to the opening reference and current quote at both ends.
        private static List<Point> points(Quote q, long now) {
            var random = new Random(q.id().hashCode());
            int hours = 7 * 24;
            var points = new ArrayList<Point>();
            double deviation = 0;
            for (int hour = 0; hour <= hours; hour++) {
                double t = (double) hour / hours;
                if (hour > 0) deviation = (deviation + random.nextGaussian() * .0045) * (hours - hour) / (hours - hour + 1);
                double baseline = q.reference() + (q.price() - q.reference()) * t;
                double price = baseline * (1 + deviation + .012 * Math.sin(8 * Math.PI * t));
                double volume = Math.max(1, Math.round(q.volume() / hours * (.2 + 1.6 * random.nextDouble())));
                points.add(new Point(now - (hours - hour) * 3_600_000L, price, volume,
                        price * (1 - .004 * random.nextDouble()), price * (1 + .004 * random.nextDouble())));
            }
            return List.copyOf(points);
        }

        @Override public void tick(String selectedId) {}
        @Override public void refresh() {}
        @Override public Snapshot snapshot() { return snapshot; }
        @Override public List<Point> history(String id) { return history.getOrDefault(id, List.of()); }
        @Override public String historySource(String id) { return "Demo hourly average"; }
    }
}
