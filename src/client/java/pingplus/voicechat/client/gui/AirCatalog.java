package pingplus.voicechat.client.gui;

import com.coflnet.ahflipper.AhFlipperMod;
import com.coflnet.ahflipper.NpcFlipper;
import com.coflnet.flipper.FlipperMod;
import com.coflnet.flipper.trading.ScreenUtil;
import com.coflnet.lowballing.LowballingMod;
import com.coflnet.profit.ProfitTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import pingplus.voicechat.client.*;
import pingplus.voicechat.client.gui.SkyblockModules.*;
import pingplus.voicechat.client.gui.air.AirIcon;
import pingplus.voicechat.client.gui.air.AirGallery;
import pingplus.voicechat.client.gui.air.AirUi;
import pingplus.voicechat.client.gui.air.AirStyle;
import pingplus.voicechat.client.hud.*;
import pingplus.voicechat.client.spotify.SpotifySettings;

import java.util.*;
import java.util.function.*;

import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** A catalog of bindings, never a copy of the user's settings. Built once per workspace. */
final class AirCatalog {
    enum Category {
        HUD("HUD",DISPLAY), RENDER("Render",EYE), PLAYER_MODEL("Player",PLAYER),
        AUTOMATION("Automation",BOLT), SKYBLOCK("SkyBlock",CUBE), TRADING("Trading",TREND),
        MINING("Mining",PICK), KEYBINDS("Keybinds",KEYS);

        final String label;
        final AirIcon icon;
        Category(String label, AirIcon icon) { this.label=label; this.icon=icon; }
    }

    record Item(String id, String name, String description, Category category, AirIcon icon,
                BooleanSupplier enabled, Runnable toggle, List<Group> groups) {
        boolean on() { return enabled != null && enabled.getAsBoolean(); }
        boolean switchable() { return toggle != null; }
        boolean worldOnly() {
            return category==Category.SKYBLOCK || category==Category.MINING
                    || (category==Category.TRADING && !id.equals("terminal"));
        }
    }

    final List<Item> items = new ArrayList<>();
    private final List<Key> keys = new ArrayList<>();

    AirCatalog(FpsHud fps, CoordinatesHud position, ArraylistHud list) {
        hud(fps,position,list);
        render();
        player();
        profit();
        for (var module : SkyblockModules.MODULES) {
            var category = switch (module.section()) {
                case MINING -> Category.MINING;
                case TRADING -> Category.TRADING;
                default -> Category.SKYBLOCK;
            };
            var groups = module.groups();
            if (module.id().equals("pathfinder")) {
                var pf=com.coflnet.pathing.PathfinderConfig.get();
                groups.getFirst().settings().add(new Toggle("Corridor A*", "Use corridor pathfinding.",
                        ()->pf.corridorPathing,()->{pf.corridorPathing=!pf.corridorPathing; pf.save();}));
            }
            if (module.id().equals("collections"))
                groups.getFirst().settings().add(new Action("Collection tracker","Show the saved collection levels in chat.","Show",
                        ()->com.coflnet.collections.CollectionTracker.show(Minecraft.getInstance(),"")));
            items.add(new Item(module.id(),module.name(),module.description(),category,category.icon,
                    module.enabled(),module.toggle(),groups));
        }
        shortcuts();
    }

    private Builder item(Category category, String id, String name, AirIcon icon, String detail,
                         BooleanSupplier state, Runnable toggle) {
        var b = new Builder();
        items.add(new Item(id,name,detail,category,icon,state,toggle,b.groups));
        return b;
    }

    private Builder hudItem(String id,String name,AirIcon icon,String detail,BooleanSupplier enabled,Runnable toggle,
                            BooleanSupplier panel,Runnable switchPanel,BooleanSupplier edges,Runnable switchEdges) {
        return item(Category.HUD,id,name,icon,detail,enabled,toggle)
                .group("Appearance")
                .toggle("Panel","Place a background behind this widget.",panel,switchPanel)
                .toggle("Outline","Draw a fine border around the panel.",edges,switchEdges);
    }

    private void hud(FpsHud fps,CoordinatesHud pos,ArraylistHud array) {
        var ch=CustomCrosshairHud.INSTANCE;
        item(Category.HUD,"crosshair","Crosshair",TARGET,"Fine-tune your aim point with a live preview.",ch::isEnabled,ch::toggle)
                .group("Reticle")
                .choice("Shape","Choose the center geometry.",labels(CustomCrosshairHud.Shape.values(),s->s.label),
                        ()->ch.shape().label,v->ch.setShape(CustomCrosshairHud.Shape.valueOf(v.toUpperCase(Locale.ROOT))))
                .slider("Size","Length of each arm.",1,24,1,"px",ch::size,v->ch.setSize((int)v))
                .slider("Gap","Distance from the center.",0,12,1,"px",ch::gap,v->ch.setGap((int)v))
                .slider("Thickness","Stroke width.",1,6,1,"px",ch::thickness,v->ch.setThickness((int)v))
                .group("Color")
                .slider("Red","Red channel.",0,255,1,"",ch::red,v->ch.setRed((int)v))
                .slider("Green","Green channel.",0,255,1,"",ch::green,v->ch.setGreen((int)v))
                .slider("Blue","Blue channel.",0,255,1,"",ch::blue,v->ch.setBlue((int)v))
                .slider("Opacity","Visibility of the reticle.",10,100,1,"%",ch::opacity,v->ch.setOpacity((int)v))
                .group("Details")
                .toggle("Outline","Trace a dark edge for contrast.",ch::isOutline,ch::toggleOutline)
                .toggle("Center dot","Mark the exact point of aim.",ch::isCenterDot,ch::toggleCenterDot)
                .toggle("Attack cooldown ring","Show attack recovery around the reticle.",ch::isCooldownRing,ch::toggleCooldownRing)
                .action("Reset crosshair","Restore the original shape and color.","Reset",ch::resetAppearance);
        hudItem("fps","Frame rate",PULSE,"Show the current frames per second.",fps::isEnabled,fps::toggle,fps::isGlass,fps::toggleGlass,fps::isEdges,fps::toggleEdges);
        var ping=PingHud.INSTANCE;
        hudItem("ping","Ping",WORLD,"Track latency to the connected server.",ping::isEnabled,ping::toggle,ping::isGlass,ping::toggleGlass,ping::isEdges,ping::toggleEdges);
        var cps=MetricsHud.CPS;
        hudItem("cps","CPS",BOLT,"Track mouse clicks per second.",cps::isEnabled,cps::toggle,cps::isGlass,cps::toggleGlass,cps::isEdges,cps::toggleEdges);
        var speed=MetricsHud.SPEED;
        hudItem("speed","Speed",TREND,"See movement speed in blocks per second.",speed::isEnabled,speed::toggle,speed::isGlass,speed::toggleGlass,speed::isEdges,speed::toggleEdges);
        var keys=KeystrokesHud.INSTANCE;
        hudItem("keystrokes","Keystrokes",KEYS,"Visualize movement and mouse input.",keys::isEnabled,keys::toggle,keys::isGlass,keys::toggleGlass,keys::isEdges,keys::toggleEdges)
                .toggle("Mouse buttons","Display left and right clicks.",keys::isMouseButtons,keys::toggleMouseButtons)
                .toggle("Space bar","Show the jump key.",keys::isSpaceBar,keys::toggleSpaceBar);
        hudItem("coordinates","Coordinates",SUMMIT,"Keep your world position in view.",pos::isEnabled,pos::toggle,pos::isGlass,pos::toggleGlass,pos::isEdges,pos::toggleEdges);
        item(Category.HUD,"spotify","Spotify",MEDIA,"Show the current track and playback controls.",SpotifySettings::enabled,SpotifySettings::toggle)
                .toggle("Outline","Draw a fine border around the player.",SpotifySettings::edges,SpotifySettings::toggleEdges);
        hudItem("arraylist","Arraylist",LAYERS,"List enabled client modules in your HUD.",array::isEnabled,array::toggle,array::isGlass,array::toggleGlass,array::isEdges,array::toggleEdges)
                .toggle("Per-module boxes","Separate each active module.",array::isRectangles,array::toggleRectangles);
        var board=ScoreboardHud.INSTANCE;
        hudItem("scoreboard","Scoreboard",PANEL,"Style the server scoreboard.",board::isEnabled,board::toggle,board::isGlass,board::toggleGlass,board::isEdges,board::toggleEdges);
        var chat=ChatHud.INSTANCE;
        hudItem("chat","Chat",WINDOW,"Move and style the chat panel.",chat::isEnabled,chat::toggle,chat::isGlass,chat::toggleGlass,chat::isEdges,chat::toggleEdges);
        item(Category.HUD,"bars","Bars",SORT,"Choose which vanilla indicators stay visible.",null,null)
                .toggle("Health bar","Show your health.",()->!PlayerSettings.hideHealth,()->PlayerSettings.hideHealth=!PlayerSettings.hideHealth)
                .toggle("Hunger bar","Show your hunger.",()->!PlayerSettings.hideHunger,()->PlayerSettings.hideHunger=!PlayerSettings.hideHunger)
                .toggle("XP bar","Show experience.",()->!PlayerSettings.hideXp,()->PlayerSettings.hideXp=!PlayerSettings.hideXp)
                .toggle("Locator bar","Show player markers.",()->!PlayerSettings.hideLocator,()->PlayerSettings.hideLocator=!PlayerSettings.hideLocator);
        item(Category.HUD,"dock","Dock hotbar",LAYOUT,"Magnify nearby slots as you change selection.",()->PlayerSettings.dockHotbar,()->PlayerSettings.dockHotbar=!PlayerSettings.dockHotbar)
                .group("Geometry")
                .slider("Magnification","Maximum growth of the selected slot.",0,250,1,"%",()->PlayerSettings.dockMaxScale*100,v->PlayerSettings.dockMaxScale=(float)(v/100))
                .slider("Falloff","How far magnification spreads.",.5,8,.1,"slots",()->PlayerSettings.dockRadius,v->PlayerSettings.dockRadius=(float)v)
                .slider("Size","Width of the entire dock.",50,200,1,"%",()->PlayerSettings.dockSize*100,v->PlayerSettings.dockSize=(float)(v/100))
                .group("Surface")
                .toggle("Dock shelf","Show the base beneath the slots.",()->PlayerSettings.dockShelf,()->PlayerSettings.dockShelf=!PlayerSettings.dockShelf)
                .toggle("Hotbar frame","Outline the selected slot and offhand.",()->PlayerSettings.dockFrames,()->PlayerSettings.dockFrames=!PlayerSettings.dockFrames)
                .toggle("Auto hide","Hide the dock after inactivity.",()->PlayerSettings.dockAutoHide,()->PlayerSettings.dockAutoHide=!PlayerSettings.dockAutoHide)
                .slider("Hide after","Delay before hiding.",5,120,1,"s",()->PlayerSettings.dockAutoHideSeconds,v->PlayerSettings.dockAutoHideSeconds=(int)v);
        var logo=LogoHud.INSTANCE;
        hudItem("logo","AIR logo",WING,"Place the Air mark in your HUD.",logo::isEnabled,logo::toggle,logo::isGlass,logo::toggleGlass,logo::isEdges,logo::toggleEdges);
    }

    private static <T> List<String> labels(T[] constants,Function<T,String> label) {
        return Arrays.stream(constants).map(label).toList();
    }

    private void design() {
        var b=item(Category.RENDER,"design","Glass & layout",LAYOUT,
                "Choose a layout and material. Glass controls update the menu, buttons and HUD as you edit.",null,null)
                .group("Interface")
                .toggle("Spatial UI","Arrange floating panels, or use one flat window.",AirUi::spatial,AirUi::toggleSpatial)
                .choice("Material","Switch the finish without changing your layout.",List.of("Glass","Solid","Impasto"),
                        AirUi::material,AirUi::material)
                .toggle("Reduce motion","Stop parallax and skip transitions.",AirUi::reduced,AirUi::toggleMotion);
        for (var option:AirStyle.values()) {
            switch(option) {
                case OPACITY -> b.group("Glass");
                case RED -> b.group("Panel tint");
                case ACCENT_R -> b.group("Accent");
                case SPEED -> b.group("Motion & distance");
                default -> {}
            }
            b.slider(option.label,option.hint,option.min,option.max,1,option.unit,option::get,option::set);
        }
        b.action("Restore style","Restore glass colors, effects and motion speed. Panel positions stay saved.",
                "Reset",()->{AirStyle.reset();AirUi.material("Glass");});
    }

    private void render() {
        var cat=Category.RENDER;
        item(cat,"appearance","Appearance",SUMMIT,"Choose a background, interface style and motion settings.",null,null)
                .group("Interface")
                .action("Background","Preview the collection and choose a painting.","Choose",()->{
                    var gui=Minecraft.getInstance().gui;
                    gui.setScreen(new AirGallery(gui.screen()));
                })
                .toggle("Impasto UI","Brush strokes and oil paint across menus, controls and HUD. Works with any background.",AirUi::impasto,AirUi::toggleImpasto)
                .toggle("Reduce motion","Stop wallpaper parallax and snap animations to their end state.",AirUi::reduced,AirUi::toggleMotion);
        design();
        item(cat,"hitboxes","Hitboxes",CUBE,"Reveal entity boundaries.",()->PlayerSettings.hitboxes,()->PlayerSettings.hitboxes=!PlayerSettings.hitboxes);
        item(cat,"trajectory","Projectile preview",TARGET,"Show the projected path before throwing.",()->PlayerSettings.projectilePreview,()->PlayerSettings.projectilePreview=!PlayerSettings.projectilePreview);
        item(cat,"bright","Fullbright",BOLT,"Lift the brightness in dark areas.",()->PlayerSettings.fullbright,()->PlayerSettings.fullbright=!PlayerSettings.fullbright);
        item(cat,"mobesp","MobESP",EYE,"Highlight selected entity types.",()->PlayerSettings.mobEsp,MobEspFeature::toggle)
                .picker("Mob names","Pick a type or enter several names separated by commas.",
                        ()->BuiltInRegistries.ENTITY_TYPE.keySet().stream().map(id->new Option(id.toString(),"")).sorted(Comparator.comparing(Option::value)).toList(),
                        ()->MobEspFeature.selected().stream().map(Identifier::toString).toList(),
                        name->MobEspFeature.add(name)==null,name->{ MobEspFeature.remove(Identifier.parse(name)); return true; },
                        PlayerSettings::save,"Search or enter mob names");
        var storage=item(cat,"storage","Storage ESP",CUBE,"Highlight nearby containers by type.",()->PlayerSettings.storageEsp,StorageEspFeature::toggle);
        storage.slider("Storage range","Maximum distance from you.",16,128,16,"blocks",StorageEspFeature::range,v->StorageEspFeature.setRange((int)v))
                .toggle("Filled boxes","Tint the highlighted volume.",()->PlayerSettings.storageEspFill,()->PlayerSettings.storageEspFill=!PlayerSettings.storageEspFill)
                .group("Containers");
        for (var kind:StorageEspFeature.Kind.values()) storage.toggle(kind.label,"",kind::enabled,kind::toggle);
        var xray=item(cat,"xray","Xray",GEM,"Choose the minerals that remain visible.",XrayFeature::enabled,XrayFeature::toggle).group("Minerals");
        for (var type:XrayFeature.Mineral.values()) xray.toggle(type.label,"",()->XrayFeature.selected(type),()->XrayFeature.toggle(type));
        item(cat,"zoom","Zoom",SEARCH,"Temporarily magnify the center of your view.",()->PlayerSettings.zoom,()->PlayerSettings.zoom=!PlayerSettings.zoom)
                .slider("Zoom","Magnification while holding the key.",2,9,.1,"×",()->1+PlayerSettings.zoomStrength,v->PlayerSettings.zoomStrength=(float)(v-1))
                .key("Zoom key","Hold to magnify.",VoicechatClient::zoomKey);
        item(cat,"shoulder","Shoulder cam",PLAYER,"View the world from over your shoulder.",()->PlayerSettings.shoulderCam,()->PlayerSettings.shoulderCam=!PlayerSettings.shoulderCam)
                .key("Shoulder cam","Change perspective.",VoicechatClient::shoulderCamKey);
    }

    private void player() {
        var cat=Category.PLAYER_MODEL;
        item(cat,"sneak","Force Sneak",PLAYER,"Keep sneaking without holding the key.",()->PlayerSettings.forceSneak,()->PlayerSettings.forceSneak=!PlayerSettings.forceSneak);
        item(cat,"body","Body",PLAYER,"Show the center of your character model.",()->PlayerSettings.mainBodyPart,()->PlayerSettings.mainBodyPart=!PlayerSettings.mainBodyPart);
        item(cat,"left","Left arm",PLAYER,"Show your left arm.",()->PlayerSettings.leftArm,()->PlayerSettings.leftArm=!PlayerSettings.leftArm);
        item(cat,"right","Right arm",PLAYER,"Show your right arm.",()->PlayerSettings.rightArm,()->PlayerSettings.rightArm=!PlayerSettings.rightArm);
        item(cat,"scale","Player scale",LAYOUT,"Set each model dimension independently.",null,null)
                .slider("Width","Horizontal scale.",-100000,100000,.01,"",()->PlayerSettings.xScale,v->PlayerSettings.xScale=(float)v)
                .slider("Height","Vertical scale.",-100000,100000,.01,"",()->PlayerSettings.yScale,v->PlayerSettings.yScale=(float)v)
                .slider("Depth","Front-to-back scale.",-100000,100000,.01,"",()->PlayerSettings.zScale,v->PlayerSettings.zScale=(float)v)
                .slider("Head","Head scale on all axes.",-100000,100000,.01,"",()->PlayerSettings.xyzHeadscale,v->PlayerSettings.xyzHeadscale=(float)v);
        item(cat,"direction","Direction",ARROW,"Show the direction indicator.",()->PlayerSettings.direction,()->PlayerSettings.direction=!PlayerSettings.direction);
        item(cat,"volume","Middle-click volume",MIC,"Middle-click another player to set their voice volume.",VoicechatClient::isMiddleClickVolumeEnabled,VoicechatClient::toggleMiddleClickVolume);
        cat=Category.AUTOMATION;
        item(cat,"tools","Auto Tools",PICK,"Select a suitable tool when mining.",()->PlayerSettings.autoTools,()->{
            PlayerSettings.autoTools=!PlayerSettings.autoTools;
            if (!PlayerSettings.autoTools) AutoToolsFeature.finish(Minecraft.getInstance());
        }).toggle("Restore slot","Return to the previous slot afterwards.",()->PlayerSettings.autoToolsRestore,()->PlayerSettings.autoToolsRestore=!PlayerSettings.autoToolsRestore);
        item(cat,"place","Fast Place",CUBE,"Adjust the delay between block placements.",()->PlayerSettings.fastPlace,()->PlayerSettings.fastPlace=!PlayerSettings.fastPlace)
                .slider("Place delay","Time between placements.",1,4,1,"ticks",FastPlaceFeature::delayTicks,v->PlayerSettings.fastPlaceDelayTicks=(int)v);
        item(cat,"swap","Hand swap",UNDO,"Swap your hands at a regular interval.",()->PlayerSettings.handSwap,()->PlayerSettings.handSwap=!PlayerSettings.handSwap)
                .slider("Swap interval","Time between swaps.",.05,1,.05,"s",()->PlayerSettings.handSwapIntervalTicks/20.,v->PlayerSettings.handSwapIntervalTicks=(int)Math.round(v*20));
        item(cat,"aura","KillAura",TARGET,"Select target types and set the distance and turn speed.",()->PlayerSettings.killAura,()->{
            PlayerSettings.killAura=!PlayerSettings.killAura;
            if (!PlayerSettings.killAura) KillAuraFeature.clear();
        }).toggle("Target players","Include players.",()->PlayerSettings.killAuraPlayers,()->PlayerSettings.killAuraPlayers=!PlayerSettings.killAuraPlayers)
                .toggle("Target mobs","Include mobs.",()->PlayerSettings.killAuraMobs,()->PlayerSettings.killAuraMobs=!PlayerSettings.killAuraMobs)
                .slider("Range","Maximum distance.",1,4,.1,"blocks",()->PlayerSettings.killAuraRange,v->PlayerSettings.killAuraRange=(float)v)
                .slider("Turn speed","Angular speed.",45,540,15,"°/s",()->PlayerSettings.killAuraTurnSpeed,v->PlayerSettings.killAuraTurnSpeed=(float)v)
                .key("Toggle key","Enable or disable the module.",VoicechatClient::killAuraKey);
    }

    private static void total(Builder b,String label,LongSupplier net,Runnable reset) {
        b.info(label,"Net coins after expenses.",()->{
            long amount=net.getAsLong();
            return (amount<0?"−":"+")+ScreenUtil.formatCoins(Math.abs(amount))+(amount<0?" invested":"");
        },()->net.getAsLong()<0 ? 0xffffb399 : 0xff86ead4);
        b.action("Reset "+label,"Clear this profit history.","Reset",reset);
    }

    private void profit() {
        var c=AhFlipperMod.CONFIG;
        var b=item(Category.TRADING,"profit","Profit HUD",TREND,"Track overall profit and net results by module.",
                ()->c.profitPanelEnabled,()->{ c.profitPanelEnabled=!c.profitPanelEnabled; c.save(); })
                .group("Profit")
                .toggle("Panel","Place a background behind the totals.",()->c.profitPanelGlass,()->{c.profitPanelGlass=!c.profitPanelGlass;c.save();})
                .toggle("Outline","Draw a fine border around the totals.",()->c.profitPanelEdges,()->{c.profitPanelEdges=!c.profitPanelEdges;c.save();})
                .toggle("Footer","Show the bottom line.",()->c.profitPanelFooter,()->{c.profitPanelFooter=!c.profitPanelFooter;c.save();})
                .slider("Rows","Number of entries.",1,5,1,"",()->c.profitPanelRows,v->{c.profitPanelRows=(int)v;c.save();})
                .group("Totals");
        total(b,"Overall",ProfitTracker::overallNet,ProfitTracker::resetAll);
        total(b,"Bazaar",()->ProfitTracker.net(ProfitTracker.BAZAAR),()->ProfitTracker.reset(ProfitTracker.BAZAAR));
        total(b,"AH",()->ProfitTracker.net(ProfitTracker.AH),()->ProfitTracker.reset(ProfitTracker.AH));
        total(b,"Lowballing",()->ProfitTracker.net(ProfitTracker.LOWBALLING),()->ProfitTracker.reset(ProfitTracker.LOWBALLING));
    }

    private void shortcuts() {
        var b=item(Category.KEYBINDS,"clientkeys","Client keys",KEYS,"Record a keyboard or mouse shortcut. Esc clears it.",null,null)
                .group("Navigation")
                .key("Client settings","Open the control center.",VoicechatClient::openGuiKey)
                .key("HUD editor","Move and resize widgets.",VoicechatClient::hudEditorKey)
                .key("Release mouse","Free the cursor.",AhFlipperMod::mouseUngrabKey)
                .group("Voice chat")
                .key("Voice","Open voice settings.",VoicechatClient::voiceMenuKey)
                .key("Push to talk","Hold to speak.",VoicechatClient::talkKey)
                .key("Mute","Toggle the microphone.",VoicechatClient::muteKey)
                .group("Controls")
                .key("Zoom","",VoicechatClient::zoomKey).key("Shoulder cam","",VoicechatClient::shoulderCamKey)
                .key("KillAura","",VoicechatClient::killAuraKey);
        for (var group:b.groups) for (var setting:group.settings()) keys.add((Key)setting);
        b.action("Reset keys","Reset all listed client and SkyBlock bindings.","Reset",this::resetKeys);
        b=item(Category.KEYBINDS,"skykeys","SkyBlock keys",CUBE,"Shortcuts used by SkyBlock modules.",null,null)
                .group("Activities")
                .key("Combat","",FollowFeature::toggleKey)
                .key("Commission Bot","",com.coflnet.mining.bot.CommissionBot::key)
                .key("Interaction logger","",com.coflnet.interactions.InteractionLogger::key)
                .group("Trading")
                .key("Auction Flipper","",AhFlipperMod::toggleKey).key("Bazaar Flipper","",FlipperMod::toggleKey)
                .key("NPC Flipper","",NpcFlipper::toggleKey).key("Lowballing","",LowballingMod::toggleKey)
                .key("Market Terminal","Open the SkyBlock market terminal.",AhFlipperMod::terminalKey)
                .key("Investment GUI","",AhFlipperMod::investKey).key("Fire Sale GUI","",AhFlipperMod::fireSaleKey)
                .key("Block hovered item","",AhFlipperMod::blacklistKey);
        for (var group:b.groups) for (var setting:group.settings()) keys.add((Key)setting);
    }

    private void resetKeys() {
        for (Key key:keys) {
            var mapping=key.key().get();
            if (mapping!=null) mapping.setKey(mapping.getDefaultKey());
        }
        KeyMapping.resetMapping();
        Minecraft.getInstance().options.save();
    }

    void allOff() {
        for (Item item:items) {
            if (item.id.equals("appearance") || item.id.equals("design") || SkyblockModules.byId(item.id)!=null) continue;
            for (var group:item.groups) for (var s:group.settings())
                if (s instanceof Toggle t && t.get().getAsBoolean()) t.flip().run();
            if (item.on()) item.toggle.run();
        }
        SkyblockModules.allOff();
        PlayerSettings.mobHealthBar=false;
        PlayerSettings.slayerBossHighlight=false;
        VoicechatClient.syncSlayerCfg();
    }
}
