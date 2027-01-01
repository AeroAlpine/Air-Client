package com.coflnet.terminal;

import com.coflnet.terminal.TerminalFeed.Quote;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.data.AtlasIds;
import net.minecraft.world.item.Items;
import pingplus.voicechat.client.gui.air.*;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Terminal design units, quote formatting and controls shared by the desks. */
final class TerminalUi {
    static final int BASE=0xff07090d, PANEL=0xff101419, RAISED=0xff191f27, EDGE=0xff29313b,
            SOFT=0xff202733, WHITE=0xfff3f5f8, SILVER=0xffbdc8d6, DIM=0xff8998aa,
            AMBER=0xffff9a35, GOLD=0xffffb966, WARM=0xff38281b, GREEN=0xff29e1ad, RED=0xffff627c,
            BLUE=0xff75bfff, UP=0xff11312b, DOWN=0xff391e28;
    static final float S=1.0f, M=1.17f, L=1.38f;
    private static final DecimalFormat NUMBER = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.US));
    private static final DecimalFormat PERCENT = new DecimalFormat("0.00", DecimalFormatSymbols.getInstance(Locale.US));
    private static final String[] SUFFIX = {"","K","M","B","T","Q"};
    private final Map<String, Identifier> icons = new HashMap<>();
    final AirControls ui = new AirControls();
    final AirCanvas c = ui.c;
    AirField focus;

    static String abbreviated(String name) {
        return name.replace("Enchanted ","Ench. ").replace("Enchantment ","Book ").replace("Experience ","XP ");
    }
    static String exact(double n) { return Double.isFinite(n) ? NUMBER.format(n) : "—"; }
    static String price(double n) { return n > 0 ? compact(n) : "—"; }
    static String compact(double n) {
        if (!Double.isFinite(n)) return "—";
        int i=0;
        while (Math.abs(n)>=1000 && i<SUFFIX.length-1) { n/=1000; i++; }
        return exact(n)+SUFFIX[i];
    }
    static String signed(double n) { return (n>0?"+":"")+compact(n); }
    static String pct(double n) {
        return !Double.isFinite(n) ? "—" : (n>0?"+":"")+(Math.abs(n)>=1000?compact(n):PERCENT.format(n))+"%";
    }
    static double change(Quote q) {
        return q.reference()>0 ? (q.price()/q.reference()-1)*100 : Double.NaN;
    }
    static double spread(Quote q) {
        return q.bid()>0 && q.ask()>0 ? (q.ask()/q.bid()-1)*100 : Double.NaN;
    }
    /** Signed imbalance of the quantities in all visible levels, in percent. */
    static double imbalance(Quote q) {
        double bids=0,asks=0;
        for(var level:q.bids()) bids+=level.quantity();
        for(var level:q.asks()) asks+=level.quantity();
        return bids+asks>0?100*(bids-asks)/(bids+asks):Double.NaN;
    }
    static int tone(double n) { return n>0?GREEN:n<0?RED:DIM; }

    void panel(int x,int y,int w,int h) {
        c.box(x,y,w,h,4,PANEL);
        c.edge(x,y,w,h,4,EDGE);
    }
    void rule(int x,int y,int w) { c.box(x,y,w,.7f,0,EDGE); }
    void title(AirIcon icon,String name,int x,int cy) {
        c.icon(icon,x,cy,14,AMBER);
        c.text(name,x+20,cy,M,true,WHITE);
    }
    void right(String s,int x,int cy,int w,float size,boolean bold,int color) {
        // Preserve the magnitude suffix and sign even on large prices and percentages.
        int width=c.width(s,size,bold);
        if (width>w) size*=w/(float)width*.93f;
        c.right(s,x,cy,size,bold,color);
    }

    void pill(String id,String label,int x,int cy,int w,boolean active,String hint,Runnable action) {
        float hot=ui.heat(id,x,cy-10,w,20);
        c.box(x,cy-10,w,20,3,AirCanvas.blend(active?WARM:PANEL,EDGE,hot));
        c.center(c.fit(label,w-5,S,true),x+w/2,cy,S,true,active?GOLD:hot>.2?WHITE:SILVER);
        ui.hit(id,hint,x,cy-10,w,20,action);
    }
    void button(String id,String label,int x,int cy,int w,boolean main,Runnable action) {
        float hot=ui.heat(id,x,cy-12,w,24);
        c.box(x,cy-12,w,24,3,AirCanvas.blend(main?AMBER:SOFT,main?GOLD:EDGE,hot));
        c.center(c.fit(label,w-6,M,true),x+w/2,cy,M,true,main?BASE:WHITE);
        ui.hit(id,label,x,cy-12,w,24,action);
    }
    void icon(String id,AirIcon icon,int cx,int cy,int color,String hint,Runnable action) {
        float hot=ui.heat(id,cx-11,cy-11,22,22);
        c.box(cx-11,cy-11,22,22,3,AirCanvas.alpha(EDGE,hot));
        c.icon(icon,cx-7,cy,14,color);
        ui.hit(id,hint,cx-11,cy-11,22,22,action);
    }
    void focus(AirField next) {
        if (focus!=null) focus.focused=false;
        focus=next;
        if (next!=null) { ui.blur(); next.selectAll(); }
    }
    void field(String id,AirField field,int x,int cy,int w,String hint,boolean search) {
        c.box(x,cy-12,w,24,3,BASE);
        c.edge(x,cy-12,w,24,3,field.focused?AMBER:EDGE);
        int start=x+(search?25:8);
        if (search) c.icon(AirIcon.SEARCH,x+7,cy,12,DIM);
        field.draw(c,start,cy,x+w-start-7,hint,ui.dt);
        ui.hit("field/"+id,hint,x,cy-12,w,24,()->focus(field),null,(px,py,down)->{
            if (focus!=field) focus(field);
            field.point(c,px,!down);
        },null);
    }

    void item(String id,int x,int cy,int size) {
        // Raw atlas sprites also work before a world has bound the item components.
        var atlas=Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.ITEMS);
        var sprite=atlas.getSprite(icons.computeIfAbsent(id,TerminalUi::iconFor));
        if (sprite==atlas.missingSprite()) {
            var blocks=Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS);
            var block=blocks.getSprite(icons.get(id).withPath(path -> path.replace("item/","block/")));
            if (block==blocks.missingSprite()) c.icon(AirIcon.CUBE,x,cy,size,SILVER);
            else c.g.blitSprite(RenderPipelines.GUI_TEXTURED,block,x+1,cy-size/2+1,size-2,size-2);
        } else c.g.blitSprite(RenderPipelines.GUI_TEXTURED,sprite,x,cy-size/2,size,size);
    }
    // Category pictograms for SkyBlock-only items without a vanilla model.
    private static Identifier iconFor(String id) {
        String key=id.toLowerCase(Locale.ROOT).replaceFirst("^enchanted_","");
        key=switch(key) {
            case "gold" -> "gold_ingot";
            case "iron" -> "iron_ingot";
            case "copper" -> "copper_ingot";
            case "terminator" -> "bow";
            case "compactor","super_compactor_3000" -> "piston";
            case "raw_fish:3" -> "pufferfish";
            case "raw_fish:2" -> "tropical_fish";
            case "raw_fish:1" -> "salmon";
            case "raw_fish" -> "cod";
            case "log:1" -> "spruce_log";
            case "log:2" -> "birch_log";
            case "log:3" -> "jungle_log";
            case "log_2:1" -> "dark_oak_log";
            case "log_2" -> "acacia_log";
            case "log" -> "oak_log";
            case "ink_sack:3" -> "cocoa_beans";
            case "ink_sack:4" -> "lapis_lazuli";
            case "hard_stone" -> "deepslate";
            case "titan_line" -> "fishing_rod";
            case "condensed_lily_pad" -> "lily_pad";
            case "bayou_water_orb" -> "heart_of_the_sea";
            case "titanoboa_shed" -> "rabbit_hide";
            case "absolute_ender_pearl" -> "ender_pearl";
            default -> key;
        };
        if (key.matches("[a-z0-9_]+")) {
            var item=BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(key));
            if (item!=null && item!=Items.AIR) return Identifier.withDefaultNamespace("item/"+key);
        }
        var icon = key.startsWith("enchantment_")?Items.ENCHANTED_BOOK:
                key.contains("sword")||key.contains("hyperion")||key.startsWith("aspect_")?Items.DIAMOND_SWORD:
                key.contains("helmet")?Items.GOLDEN_HELMET:key.contains("chestplate")?Items.DIAMOND_CHESTPLATE:
                key.contains("leggings")?Items.IRON_LEGGINGS:key.contains("boots")?Items.DIAMOND_BOOTS:
                key.contains("bow")?Items.BOW:key.contains("pet")?Items.NAME_TAG:
                key.contains("potato")?Items.POTATO:key.contains("book")?Items.BOOK:
                key.contains("emerald")?Items.EMERALD:key.contains("diamond")?Items.DIAMOND:
                key.contains("redstone")?Items.REDSTONE:key.contains("gold")?Items.GOLD_INGOT:
                key.contains("mithril")?Items.PRISMARINE_CRYSTALS:key.contains("powder")?Items.GLOWSTONE_DUST:
                key.contains("cookie")?Items.COOKIE:key.contains("essence")?Items.BLAZE_POWDER:
                key.contains("stone")?Items.STONE:key.contains("shard")?Items.AMETHYST_SHARD:
                key.contains("ring")||key.contains("talisman")?Items.GOLD_NUGGET:
                key.contains("bait")?Items.TROPICAL_FISH:key.contains("clock")?Items.CLOCK:
                key.contains("necklace")?Items.CHAINMAIL_CHESTPLATE:key.contains("scroll")?Items.PAPER:key.contains("core")?Items.NETHER_STAR:
                key.contains("eye")?Items.ENDER_EYE:key.contains("gem")?Items.AMETHYST_CLUSTER:Items.END_CRYSTAL;
        return Identifier.withDefaultNamespace("item/"+BuiltInRegistries.ITEM.getKey(icon).getPath());
    }
}
