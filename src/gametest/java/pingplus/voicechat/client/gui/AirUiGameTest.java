package pingplus.voicechat.client.gui;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.world.level.block.Blocks;
import pingplus.voicechat.client.VoicechatClient;
import pingplus.voicechat.client.PlayerSettings;
import pingplus.voicechat.client.gui.air.*;
import pingplus.voicechat.client.gui.glass.GlassBackdrop;
import pingplus.voicechat.client.hud.CustomCrosshairHud;
import pingplus.voicechat.client.hud.editor.HudEditor;
import pingplus.voicechat.client.hud.editor.HudEditorScreen;

import static org.lwjgl.glfw.GLFW.*;
import static net.minecraft.client.input.InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER;
import static pingplus.voicechat.client.gui.DimensionLayout.Pane.*;

/** Runs in the isolated Fabric test client. All clicks go through the screen's input dispatch. */
public final class AirUiGameTest implements FabricClientGameTest {
    private ClientGameTestContext ctx;

    @Override public void runTest(ClientGameTestContext context) {
        ctx=context;
        verifyMotion();
        check(AirArtwork.from(null)==AirArtwork.REFRACTION &&
                AirArtwork.from("removed")==AirArtwork.REFRACTION,"default background");
        resize(1440,900,2);
        var startup=context.computeOnClient(mc->AirUi.background());
        System.out.println("Air startup artwork = "+startup);
        context.runOnClient(mc -> {
            AirUi.setLegacy(false);
            AirUi.preferenceChanged("spatial",null);
            AirUi.preferenceChanged("dimension.selected",null);
            AirUi.preferenceChanged("dimension.preview",null);
            AirUi.preferenceChanged("dimension.map.zoom",null);
            AirUi.preferenceChanged("dimension.map.angle",null);
            for (var id:List.of("hud.fps","hud.investment","window.AhInvestmentScreen","window.AhFireSaleSkinScreen"))
                AirUi.preferenceChanged("dimension.follow."+id,null);
            for (var pane:DimensionLayout.Pane.values()) AirUi.preferenceChanged("dimension.follow."+pane.name(),null);
            AirStyle.reset();
            AirUi.material("Glass");
            AirUi.setBackground(AirArtwork.REFRACTION);
        });
        context.setScreen(TitleScreen::new);
        capture("air-title");
        context.clickScreenButton("Background");
        capture("air-gallery");
        for (var art : AirArtwork.values()) {
            context.clickScreenButton(art.label);
            context.waitTicks(5);
            check(context.computeOnClient(mc -> AirUi.background()==art && !AirUi.impasto() && !AirUi.failed())
                    && art.key.equals(preferences().getProperty("background")),art.label);
        }
        check("amber".equals(preferences().getProperty("background")),"saved gallery choice");
        context.clickScreenButton("Impasto");
        context.clickScreenButton("Done");
        capture("air-brush");
        verifyPaint();
        context.clickScreenButton("Client settings");
        click("background");
        context.clickScreenButton("Glacial Refraction");
        context.clickScreenButton("Done");
        capture("air-controls");
        glass();
        context.runOnClient(mc->profile(mc,(AirScreen)mc.gui.screen()));
        interactions();
        controls();
        switchModes();
        resize(854,480,2);
        capture("air-small-title");
        context.clickScreenButton("Client settings");
        capture("air-small");
        click("profiles");
        capture("air-profiles");
        profiles();
        key(GLFW_KEY_ESCAPE,0);
        resize(1440,900,3);
        click("voice");
        capture("air-voice");
        key(GLFW_KEY_ESCAPE,0);
        context.setScreen(TitleScreen::new);
        resize(1920,1080,3);
        capture("air-hd");
        resize(1920,810,2);
        context.clickScreenButton("Client settings");
        key(GLFW_KEY_F,EDIT_SHORTCUT_KEY_MODIFIER);
        type("background");
        capture("air-wide");
        context.setScreen(TitleScreen::new);
        resize(1440,900,2);
        try (var world=context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player!=null && mc.gui.overlay()==null);
            // Some other tests persist All off, which hides the torso and both arms.
            context.runOnClient(mc->{
                PlayerSettings.mainBodyPart=true;
                PlayerSettings.leftArm=true;
                PlayerSettings.rightArm=true;
            });
            context.getInput().lookAt(0,0);
            context.waitTicks(6);
            context.setScreen(()->VoicechatClient.controls(null));
            context.getInput().setCursorPos(4,4);
            check(!ctx.computeOnClient(mc->AirUi.spatial()),"default world workspace must stay flat");
            click("spatial");
            capture("air-world");
            spatial();
            click("hud");
            capture("air-hud");
            context.runOnClient(mc->AirUi.toggleImpasto());
            capture("air-painted-hud");
            context.runOnClient(mc->AirUi.toggleImpasto());
            context.runOnClient(mc->{
                var screen=(HudEditorScreen)mc.gui.screen();
                var before=HudEditor.layoutSnapshot();
                var b=HudEditor.bounds("fps",screen.width,screen.height);
                check(screen.mouseScrolled(b.x()+5,b.y()+5,0,1),"HUD resize");
                check(!HudEditor.layoutSnapshot().equals(before),"HUD layout updated");
                screen.keyPressed(new KeyEvent(GLFW_KEY_Z,0,EDIT_SHORTCUT_KEY_MODIFIER));
                check(HudEditor.layoutSnapshot().equals(before),"HUD undo");
            });
            hudWindows();
            key(GLFW_KEY_ESCAPE,0);
            click("spatial");
            tracker();
            context.setScreen(com.coflnet.ahflipper.AhFireSaleSkinScreen::new);
            capture("air-firesale");
            context.setScreen(()->null);
        }
        context.setScreen(TitleScreen::new);
    }

    private void verifyPaint() {
        ctx.clickScreenButton("Background");
        ctx.clickScreenButton("Impasto UI");
        capture("air-painted-gallery");
        check(ctx.computeOnClient(mc->AirUi.impasto() && AirUi.background()==AirArtwork.IMPASTO),"manual style");
        ctx.clickScreenButton("Done");
        capture("air-painted-title");
        resize(1920,1080,3);
        capture("air-painted-hd");
        resize(1440,900,2);
        ctx.clickScreenButton("Client settings");
        capture("air-painted-controls");
        ctx.runOnClient(mc->{
            var catalog=(AirCatalog)read(mc.gui.screen(),"catalog");
            check(catalog.items.stream().anyMatch(i->i.id().equals("design")),"shared layout controls");
            check(!AirUi.glass(),"Impasto overrides the glass material");
        });
        ctx.runOnClient(mc->{
            var s=mc.gui.screen();
            check(s.mouseScrolled(s.width*.74,s.height*.5,0,-5),"painted inspector scroll");
        });
        capture("air-painted-scroll");
        resize(1230,816,2);
        click("nav0");
        capture("air-painted-compact");
        resize(1440,900,2);
        click("profiles");
        capture("air-painted-profiles");
        key(GLFW_KEY_ESCAPE,0);
        click("background");
        ctx.clickScreenButton("Glacial Refraction");
        ctx.clickScreenButton("Done");
        check("true".equals(preferences().getProperty("impasto")),"saved style independent of wallpaper");
        ctx.setScreen(TitleScreen::new);
        capture("air-painted-glacial");
        ctx.clickScreenButton("Legacy UI");
        ctx.waitTicks(10);
        check(ctx.computeOnClient(mc->AirUi.legacy() && !AirUi.impasto() && GlassBackdrop.hasLayers()),"legacy material only");
        ctx.clickScreenButton("New UI");
        check(ctx.computeOnClient(mc->!AirUi.legacy() && AirUi.impasto()),"restore painted interface");
        ctx.clickScreenButton("menu.options");
        capture("air-painted-options");
        ctx.runOnClient(mc->{
            String sample="Options 01234";
            check(mc.font.width(sample)==mc.font.width(net.minecraft.network.chat.Component.literal(sample)
                    .withStyle(AirCanvas.style(mc.getWindow().getGuiScale()))),"stale font after Legacy");
        });
        ctx.setScreen(()->new net.minecraft.client.gui.screens.worldselection.SelectWorldScreen(new TitleScreen()));
        capture("air-painted-worlds");
        ctx.setScreen(TitleScreen::new);
        ctx.clickScreenButton("Client settings");
        click("nav1");
        capture("air-painted-appearance");
        click("appearance/1");
        check(ctx.computeOnClient(mc->!AirUi.impasto() && AirUi.background()==AirArtwork.REFRACTION),"manual disable from appearance");
        check("false".equals(preferences().getProperty("impasto")),"persist style off");
        ctx.setScreen(TitleScreen::new);
    }

    private static java.util.Properties preferences() {
        var file=net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("air-interface.properties");
        var data=new java.util.Properties();
        try (var reader=java.nio.file.Files.newBufferedReader(file)) { data.load(reader); }
        catch (java.io.IOException e) { throw new AssertionError(e); }
        return data;
    }

    private void glass() {
        check(ctx.computeOnClient(mc->!AirUi.spatial() && AirStyle.OPACITY.get()==15 && AirStyle.HUD.get()==31 &&
                AirStyle.BLUR.get()==8 && AirStyle.CONTROL.get()==20 && AirStyle.SHADOW.get()==46),"flat glass defaults");
        click("spatial");
        ctx.getInput().setCursorPos(4,4);
        capture("air-spatial-title");
        click("spatial");
        ctx.runOnClient(mc->AirUi.preferenceChanged("spatial",null));
        click("design");
        capture("air-glass-style");
        click("design/3/edit");
        type("52");
        key(GLFW_KEY_ENTER,0);
        check(ctx.computeOnClient(mc->AirStyle.OPACITY.get()==52),"glass opacity edit");
        key(GLFW_KEY_Z,EDIT_SHORTCUT_KEY_MODIFIER);
        check(ctx.computeOnClient(mc->AirStyle.OPACITY.get()==15),"undo opacity");
        ctx.runOnClient(mc->AirStyle.BLUR.set(0));
        capture("air-no-blur");
        check(!ctx.computeOnClient(mc->GlassBackdrop.hasLayers()),"zero frost skips scene capture");
        ctx.runOnClient(mc->AirUi.material("Solid"));
        capture("air-solid");
        ctx.runOnClient(mc->{ AirStyle.reset(); AirUi.material("Glass"); });
        click("nav0");
    }

    private static DimensionLayout layout(Minecraft mc) {
        return (DimensionLayout)read(mc.gui.screen(),"layout");
    }

    private void spatial() {
        check(ctx.computeOnClient(mc->AirUi.spatial()),"opt in to spatial workspace");
        click("nav1");
        click("module/design");
        capture("air-dimension-style");
        click("design/3/edit");
        type("58");
        key(GLFW_KEY_ENTER,0);
        check(ctx.computeOnClient(mc->AirStyle.OPACITY.get()==58),"spatial opacity edit");
        key(GLFW_KEY_Z,EDIT_SHORTCUT_KEY_MODIFIER);
        click("nav0");
        click("preview/Stats");
        check(ctx.computeOnClient(mc->AirUi.preference("dimension.preview","").equals("Stats")),"stats tab");
        capture("air-dimension-stats");
        click("preview/Music");
        capture("air-dimension-music");
        terrain();
        click("preview/Player");
        click("arrange");
        ctx.runOnClient(mc->{
            var screen=(AirScreen)mc.gui.screen();
            var panel=layout(mc).panel(PREVIEW);
            float scale=(float)read(screen,"scale");
            for (var p:layout(mc).panels) {
                if (!p.enabled()) continue;
                var test=p.projection.toScreen(p.x+19,p.y+31);
                var back=p.projection.toPanel(test.x,test.y);
                check(back.distance(p.x+19,p.y+31)<.01,"panel inverse "+p.pane);
                var gpu=p.projection.modelView(scale).transformProject(new org.joml.Vector3f((p.x+19)*scale,(p.y+31)*scale,0));
                check(test.distance(gpu.x/scale,gpu.y/scale)<.01,"GPU projection "+p.pane);
            }
            var point=panel.projection.toScreen(panel.cx(),panel.cy()).mul(scale);
            for(int button=0;button<=1;button++) {
                var info=new MouseButtonInfo(button,0);
                var from=new MouseButtonEvent(point.x,point.y,info);
                var to=new MouseButtonEvent(point.x-12,point.y+12,info);
                screen.mouseClicked(from,false);
                screen.mouseDragged(to,-12,12);
                screen.mouseReleased(to);
            }
            screen.mouseScrolled(point.x,point.y,0,-3);
            check(panel.pose.x<panel.pane.offset && panel.pose.pitch>0 && panel.pose.scale<1,"move, rotate, resize");
        });
        capture("air-dimension-arrange");
        click("anchor");
        check(ctx.computeOnClient(mc->layout(mc).panel(PREVIEW).pose.pinned()),"world pin");
        click("done");
        ctx.setScreen(()->null);
        ctx.waitTicks(10);
        ctx.takeScreenshot("air-dimension-pin");
        walk(true);
        turnAway(true);
        ctx.setScreen(()->VoicechatClient.controls(null));
        ctx.waitTicks(8);
        ctx.runOnClient(mc->{
            var p=layout(mc).panel(PREVIEW);
            check(p.pose.pinned() && p.pose.visible && p.pose.scale<1 && p.projection!=null,"reload world pin");
            check(!new DimensionLayout("other").panel(PREVIEW).pose.pinned(),"other world has no pin");
        });
        click("arrange");
        click("anchor");
        check(ctx.computeOnClient(mc->layout(mc).panel(PREVIEW).pose.visible),"keep visibility on unpin");
        click("keep");
        check(ctx.computeOnClient(mc->!layout(mc).panel(PREVIEW).pose.visible),"menu only");
        click("keep");
        click("done");
        ctx.setScreen(()->null);
        ctx.waitTicks(10);
        ctx.takeScreenshot("air-dimension-follow");
        walk(false);
        turnAway(false);
        ctx.setScreen(()->VoicechatClient.controls(null));
        click("arrange");
        click("recenter");
        click("done");
        click("spatial");
        capture("air-world-flat");
        click("spatial");
        resize(854,480,2);
        capture("air-dimension-small");
        resize(1440,900,2);
    }

    private void windowButton(Object holder,String id) {
        ctx.waitTicks(4);
        ctx.runOnClient(mc->{
            var ui=holder instanceof SpatialPanel?read(holder,"controls"):read(holder,"ui");
            var hit=((List<?>)read(ui,"hits")).stream().map(AirControls.Hit.class::cast)
                    .filter(h->h.id().equals(id)).findFirst().orElseThrow(()->new AssertionError("Missing "+id));
            float scale=(float)read(holder,"scale");
            press(mc.gui.screen(),(hit.x()+hit.w()/2f)*scale,(hit.y()+hit.h()/2f)*scale);
        });
        ctx.waitTicks(3);
    }

    private void openHudPicker() {
        ctx.runOnClient(mc->{
            var s=mc.gui.screen();
            var b=(Button)read(s,"spatial");
            press(s,b.getX()+b.getWidth()/2.,b.getY()+b.getHeight()/2.);
        });
    }

    private void hudWindows() {
        openHudPicker();
        capture("air-spatial-hud");
        var picker=ctx.computeOnClient(mc->read(mc.gui.screen(),"windows"));
        windowButton(picker,"place/investment");
        var investment=ctx.computeOnClient(mc->(SpatialPanel)read(picker,"panel"));
        windowButton(investment,"anchor");
        check(ctx.computeOnClient(mc->investment.mode().equals("Pinned")),"inactive investment widget placement");
        windowButton(investment,"flat");
        ctx.runOnClient(mc->{
            var s=mc.gui.screen();
            var b=HudEditor.bounds("fps",s.width,s.height);
            var button=new MouseButtonEvent(b.x()+5,b.y()+5,new MouseButtonInfo(2,0));
            s.mouseClicked(button,false);
            s.mouseReleased(button);
        });
        var fps=ctx.computeOnClient(mc->(SpatialPanel)read(picker,"panel"));
        check(fps!=null,"middle-click opens spatial placement");
        windowButton(fps,"grow");
        windowButton(fps,"anchor");
        windowButton(fps,"done");
        check(ctx.computeOnClient(mc->fps.staysOn() && fps.mode().equals("Pinned")),"pin HUD");
        openHudPicker();
        windowButton(picker,"place/fps");
        windowButton(fps,"flat");
        check(ctx.computeOnClient(mc->!fps.enabled()),"restore flat HUD");
    }

    private void tracker() {
        ctx.setScreen(com.coflnet.ahflipper.AhInvestmentScreen::new);
        capture("air-investments");
        var panel=ctx.computeOnClient(mc->(SpatialPanel)readDialog(mc.gui.screen()));
        windowButton(panel,"spatial");
        windowButton(panel,"shrink");
        windowButton(panel,"anchor");
        capture("air-tracker-placement");
        windowButton(panel,"done");
        ctx.runOnClient(mc->{
            var dialog=mc.gui.screen();
            var close=dialog.children().stream().filter(c->c instanceof Button b && b.getMessage().getString().equals("Close"))
                    .map(Button.class::cast).findFirst().orElseThrow();
            var p=(DimensionLayout.Panel)read(panel,"panel");
            var pt=p.projection.toScreen(p.x+close.getX()+close.getWidth()/2f,p.y+close.getY()+close.getHeight()/2f)
                    .mul((float)read(panel,"scale"));
            press(dialog,pt.x,pt.y);
            check(mc.gui.screen()==null && panel.staysOn() && !AirUi.spatial(),"projected Close, independent pin");
        });
        capture("air-tracker-pinned");
        ctx.getInput().lookAt(180,0);
        ctx.waitTicks(8);
        check(ctx.computeOnClient(mc->((DimensionLayout.Panel)read(panel,"panel")).projection==null),"tracker pin behind player");
        ctx.setScreen(com.coflnet.ahflipper.AhInvestmentScreen::new);
        windowButton(panel,"spatial");
        windowButton(panel,"recenter");
        check(ctx.computeOnClient(mc->panel.mode().equals("Follow")),"recall tracker");
        windowButton(panel,"flat");
        ctx.getInput().lookAt(0,0);
    }

    private static Object readDialog(Screen screen) {
        try {
            var field=AirDialog.class.getDeclaredField("placement");
            field.setAccessible(true);
            return field.get(screen);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private void terrain() {
        // Give the isolated flat test level a small stepped hill for the relief view.
        ctx.runOnClient(mc->{
            for (int x=-3;x<=3;x++) for (int z=-3;z<=3;z++) {
                int height=5-Math.max(Math.abs(x),Math.abs(z));
                for (int y=0;y<height;y++) {
                    var block=y==height-1?Blocks.GRASS_BLOCK:Blocks.STONE;
                    mc.level.setBlock(mc.player.blockPosition().offset(x+5,y,z-5),block.defaultBlockState(),2);
                }
            }
        });
        click("preview/Map");
        capture("air-dimension-map");
        click("map/out");
        click("detach");
        click("keep");
        click("done");
        ctx.setScreen(()->null);
        ctx.waitTicks(10);
        ctx.runOnClient(mc->{
            var map=desktop().panel(MAP);
            check(map.enabled() && map.pose.visible && map.projection!=null,"persistent map");
        });
        ctx.setScreen(()->VoicechatClient.controls(null));
        capture("air-dimension-windows");
        click("map/in");
        check(ctx.computeOnClient(mc->"0".equals(AirUi.preference("dimension.map.zoom",""))),"overlapping window input");
        click("dock/Map");
        check(ctx.computeOnClient(mc->!layout(mc).panel(MAP).enabled()),"dock map");
    }

    private static DimensionLayout desktop() {
        var display=(AirScreen)read(AirScreen.class,"display");
        check(display!=null,"missing passive desktop");
        return (DimensionLayout)read(display,"layout");
    }

    private float previewX() {
        return ctx.computeOnClient(mc->{
            var p=desktop().panel(PREVIEW);
            check(p.projection!=null,"preview out of view");
            return p.projection.toScreen(p.cx(),p.cy()).x;
        });
    }

    private void walk(boolean pinned) {
        float start=previewX();
        var origin=ctx.computeOnClient(mc->mc.player.blockPosition());
        for (var block:List.of(Blocks.STONE,Blocks.AIR)) {
            ctx.runOnClient(mc->{
                for (int x=-3;x<=3;x++) for (int y=0;y<3;y++)
                    mc.level.setBlock(origin.offset(x,y,2),block.defaultBlockState(),2);
            });
            ctx.waitTicks(4);
            boolean hidden=ctx.computeOnClient(mc->desktop().panel(PREVIEW).projection==null);
            check(hidden==(pinned && block==Blocks.STONE),"wall should hide only a world pin");
        }
        double before=ctx.computeOnClient(mc->mc.player.getX());
        ctx.getInput().holdKey(options->options.keyRight);
        try { ctx.waitTicks(6); }
        finally { ctx.getInput().releaseKey(options->options.keyRight); }
        ctx.waitTicks(6);
        check(Math.abs(ctx.computeOnClient(mc->mc.player.getX())-before)>.3,"test player did not move");
        float drift=Math.abs(previewX()-start);
        check(pinned?drift>20:drift<.1,"panel movement with player, pinned="+pinned+", drift="+drift);
    }

    private void turnAway(boolean pinned) {
        ctx.getInput().lookAt(180,0);
        ctx.waitTicks(8);
        ctx.runOnClient(mc->{
            var p=desktop().panel(PREVIEW);
            check((p.projection==null)==pinned,"only pins should leave the view when turning");
        });
        ctx.getInput().lookAt(0,0);
        ctx.waitTicks(8);
    }

    private static void verifyMotion() {
        var low=new Motion(0);
        var high=new Motion(0);
        for (int i=0;i<15;i++) {
            double target=i<6?1:0;
            low.step(target,1./30,21);
            for (int j=0;j<8;j++) high.step(target,1./240,21);
            check(Math.abs(low.value()-high.value())<1e-5,"spring changed with frame rate");
        }
        check(high.step(1,1,21)==1,"reduced motion");
    }

    private void interactions() {
        boolean reduced=ctx.computeOnClient(mc->AirUi.reduced());
        click("motion");
        check(ctx.computeOnClient(mc->AirUi.reduced()!=reduced),"reduce motion");
        click("motion");
        key(GLFW_KEY_F,EDIT_SHORTCUT_KEY_MODIFIER);
        type("background");
        click("appearance/0");
        key(GLFW_KEY_RIGHT,0);
        check(ctx.computeOnClient(mc->AirUi.background()==AirArtwork.ATELIER),"gallery keyboard");
        key(GLFW_KEY_LEFT,0);
        key(GLFW_KEY_ESCAPE,0);
        key(GLFW_KEY_ESCAPE,0);
        click("nav7");
        String before=ctx.computeOnClient(mc->VoicechatClient.openGuiKey().saveString());
        click("clientkeys/0");
        key(GLFW_KEY_J,0);
        type("j");
        ctx.runOnClient(mc->mc.gui.screen().keyReleased(new KeyEvent(GLFW_KEY_J,0,0)));
        check(ctx.computeOnClient(mc->VoicechatClient.openGuiKey().saveString().endsWith(".j")),"record shortcut");
        key(GLFW_KEY_Z,EDIT_SHORTCUT_KEY_MODIFIER);
        check(ctx.computeOnClient(mc->VoicechatClient.openGuiKey().saveString().equals(before)),"undo shortcut");
        key(GLFW_KEY_F,EDIT_SHORTCUT_KEY_MODIFIER);
        type("MobESP");
        click("mobesp/0");
        type("zombie");
        capture("air-picker");
        key(GLFW_KEY_ESCAPE,0);
        key(GLFW_KEY_ESCAPE,0);
        click("nav0");
    }

    private void profiles() {
        ctx.runOnClient(mc->{
            var screen=(ProfilesScreen)mc.gui.screen();
            var name=(net.minecraft.client.gui.components.EditBox)read(screen,"name");
            var value="Air test "+System.nanoTime()%1000000;
            name.setValue(value);
            dialogButton(screen,"Create");
            check(!((String)read(screen,"selected")).isEmpty(),"create profile");
            dialogButton(screen,"Save");
            dialogButton(screen,"Load");
            name=(net.minecraft.client.gui.components.EditBox)read(screen,"name");
            name.setValue(value+"B");
            dialogButton(screen,"Rename");
            check(!((boolean)read(screen,"error")),"rename profile");
            dialogButton(screen,"Delete");
            dialogButton(screen,"Confirm");
            check(((String)read(screen,"selected")).isEmpty(),"delete new profile");
        });
    }

    private static void dialogButton(AirDialog screen,String label) {
        var b=screen.children().stream().filter(c->c instanceof Button button &&
                button.getMessage().getString().equals(label)).map(Button.class::cast).findFirst().orElseThrow();
        float k=screen.scale();
        var offset=(Minecraft.getInstance().getWindow().getGuiScaledHeight()-screen.height*k)/2;
        press(screen,(b.getX()+b.getWidth()/2.)*k,(b.getY()+b.getHeight()/2.)*k+offset);
    }

    private void controls() {
        var hud=CustomCrosshairHud.INSTANCE;
        int original=ctx.computeOnClient(mc->hud.size());
        click("crosshair/1/edit");
        type("NaN");
        key(GLFW_KEY_ENTER,0);
        check(ctx.computeOnClient(mc->hud.size()==original),"reject invalid number");
        key(GLFW_KEY_A,EDIT_SHORTCUT_KEY_MODIFIER);
        type("13");
        key(GLFW_KEY_ENTER,0);
        check(ctx.computeOnClient(mc->hud.size()==13),"edit size");
        key(GLFW_KEY_Z,EDIT_SHORTCUT_KEY_MODIFIER);
        check(ctx.computeOnClient(mc->hud.size()==original),"undo size");
        boolean favorite=ctx.computeOnClient(mc->AirUi.favorite("crosshair"));
        click("pin");
        check(ctx.computeOnClient(mc->AirUi.favorite("crosshair")!=favorite),"star");
        key(GLFW_KEY_D,EDIT_SHORTCUT_KEY_MODIFIER);
        check(ctx.computeOnClient(mc->AirUi.favorite("crosshair")==favorite),"unstar");
        key(GLFW_KEY_K,EDIT_SHORTCUT_KEY_MODIFIER);
        capture("air-palette");
        key(GLFW_KEY_ESCAPE,0);
        key(GLFW_KEY_F,EDIT_SHORTCUT_KEY_MODIFIER);
        type("bazaar");
        capture("air-search");
        key(GLFW_KEY_ESCAPE,0);
        click("nav-3");
        int count=ctx.computeOnClient(mc->((List<?>)read(mc.gui.screen(),"results")).size());
        for (int i=1;i<count;i++) {
            key(GLFW_KEY_DOWN,0);
            ctx.waitTicks(1);
        }
        System.out.println("Air module inspections = "+count);
        click("nav0");
        click("off");
        key(GLFW_KEY_ESCAPE,0);
    }

    private void switchModes() {
        boolean enabled=ctx.computeOnClient(mc->CustomCrosshairHud.INSTANCE.isEnabled());
        click("flip/module/crosshair");
        click("legacy");
        capture("air-legacy");
        check("true".equals(preferences().getProperty("legacy")),"saved legacy choice");
        ctx.runOnClient(mc->{
            var legacy=(ClickGuiScreen)mc.gui.screen();
            check(AirUi.legacy() && CustomCrosshairHud.INSTANCE.isEnabled()!=enabled,"shared toggle");
            var button=legacy.children().stream().filter(c->c instanceof Button b &&
                    b.getMessage().getString().equals("New UI")).map(Button.class::cast).findFirst().orElseThrow();
            float k=ClickGuiScreen.currentScale();
            press(legacy,(button.getX()+10)*k,(button.getY()+8)*k);
        });
        click("flip/module/crosshair");
        check(ctx.computeOnClient(mc->!AirUi.legacy() && CustomCrosshairHud.INSTANCE.isEnabled()==enabled),"return to Air");
        ctx.setScreen(TitleScreen::new);
        ctx.clickScreenButton("Legacy UI");
        ctx.waitTicks(5);
        check(ctx.computeOnClient(mc->AirUi.legacy()),"legacy title");
        ctx.clickScreenButton("New UI");
        check(ctx.computeOnClient(mc->!AirUi.legacy()),"Air title");
        check("false".equals(preferences().getProperty("legacy")),"saved return to Air");
    }

    private void resize(int w,int h,int guiScale) {
        ctx.getInput().resizeWindow(w,h);
        ctx.runOnClient(mc->{ mc.options.guiScale().set(guiScale); mc.resizeGui(); });
        ctx.waitTicks(4);
    }

    private void key(int key,int mod) {
        ctx.runOnClient(mc->mc.gui.screen().keyPressed(new KeyEvent(key,0,mod)));
    }

    private void type(String s) {
        ctx.runOnClient(mc->s.codePoints().forEach(cp->mc.gui.screen().charTyped(new CharacterEvent(cp))));
    }

    private void click(String id) {
        ctx.waitTicks(6);
        ctx.runOnClient(mc->{
            var s=(AirScreen)mc.gui.screen();
            float scale=(float)read(s,"scale");
            var hits=(List<?>)read(read(s,"ui"),"hits");
            var hit=hits.stream().map(AirControls.Hit.class::cast).filter(h->h.id().equals(id)).findFirst()
                    .orElseThrow(()->new AssertionError("Missing hit target "+id));
            float x=hit.x()+hit.w()/2f,y=hit.y()+hit.h()/2f;
            if (hit.plane()!=0) {
                var pos=layout(mc).panels.get(hit.plane()-1).projection.toScreen(x,y);
                x=pos.x; y=pos.y;
            }
            press(s,x*scale,y*scale);
        });
        ctx.waitTicks(3);
    }

    private static void press(Screen screen,double x,double y) {
        var event=new MouseButtonEvent(x,y,new MouseButtonInfo(0,0));
        check(screen.mouseClicked(event,false),"unhandled click");
        screen.mouseReleased(event);
    }

    private static Object read(Object object,String key) {
        try {
            var type=object instanceof Class<?> c ? c : object.getClass();
            var field=type.getDeclaredField(key);
            field.setAccessible(true);
            return field.get(object);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void profile(Minecraft mc,AirScreen s) {
        // CPU extraction only. Skip warmup and do not submit any duplicate frames to the GPU.
        long[] times=new long[120];
        for (int i=-24;i<times.length;i++) {
            var g=new GuiGraphicsExtractor(mc,new GuiRenderState(),0,0);
            long start=System.nanoTime();
            s.extractRenderStateWithTooltipAndSubtitles(g,0,0,0);
            if(i>=0) times[i]=System.nanoTime()-start;
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"Air workspace extraction (120 frames) median %.3f ms, p95 %.3f ms%n",
                times[60]/1e6,times[113]/1e6);
    }

    private static void check(boolean valid,String message) {
        if (!valid) throw new AssertionError(message);
    }

    private void capture(String name) {
        ctx.waitTicks(20);
        check(ctx.computeOnClient(mc -> AirUi.legacy() ? GlassBackdrop.hasLayers() :
                AirUi.glass() && AirStyle.BLUR.get()>0 || !GlassBackdrop.hasLayers()),"unexpected glass capture state on "+name);
        if (name.equals("air-world") || name.equals("air-title") || name.equals("air-controls"))
            check(ctx.computeOnClient(mc->GlassBackdrop.hasLayers()),"missing frost on "+name);
        ctx.takeScreenshot(name);
    }
}
