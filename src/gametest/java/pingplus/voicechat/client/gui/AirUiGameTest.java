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
import pingplus.voicechat.client.VoicechatClient;
import pingplus.voicechat.client.gui.air.*;
import pingplus.voicechat.client.gui.glass.GlassBackdrop;
import pingplus.voicechat.client.hud.CustomCrosshairHud;
import pingplus.voicechat.client.hud.editor.HudEditor;
import pingplus.voicechat.client.hud.editor.HudEditorScreen;

import static org.lwjgl.glfw.GLFW.*;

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
            if (AirUi.impasto()) AirUi.toggleImpasto();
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
        key(GLFW_KEY_F,GLFW_MOD_CONTROL);
        type("background");
        capture("air-wide");
        context.setScreen(TitleScreen::new);
        resize(1440,900,2);
        try (var world=context.worldBuilder().create()) {
            context.waitFor(mc -> mc.player!=null && mc.gui.overlay()==null);
            context.setScreen(()->VoicechatClient.controls(null));
            capture("air-world");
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
                screen.keyPressed(new KeyEvent(GLFW_KEY_Z,0,GLFW_MOD_CONTROL));
                check(HudEditor.layoutSnapshot().equals(before),"HUD undo");
            });
            key(GLFW_KEY_ESCAPE,0);
            context.setScreen(com.coflnet.ahflipper.AhInvestmentScreen::new);
            capture("air-investments");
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
            for (var item:catalog.items) {
                check(!item.name().toLowerCase(Locale.ROOT).contains("glass"),item.name());
                for (var group:item.groups()) for(var s:group.settings())
                    check(!s.name().toLowerCase(Locale.ROOT).contains("glass"),s.name());
            }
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
        key(GLFW_KEY_F,GLFW_MOD_CONTROL);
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
        key(GLFW_KEY_Z,GLFW_MOD_CONTROL);
        check(ctx.computeOnClient(mc->VoicechatClient.openGuiKey().saveString().equals(before)),"undo shortcut");
        key(GLFW_KEY_F,GLFW_MOD_CONTROL);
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
        key(GLFW_KEY_A,GLFW_MOD_CONTROL);
        type("13");
        key(GLFW_KEY_ENTER,0);
        check(ctx.computeOnClient(mc->hud.size()==13),"edit size");
        key(GLFW_KEY_Z,GLFW_MOD_CONTROL);
        check(ctx.computeOnClient(mc->hud.size()==original),"undo size");
        boolean favorite=ctx.computeOnClient(mc->AirUi.favorite("crosshair"));
        click("pin");
        check(ctx.computeOnClient(mc->AirUi.favorite("crosshair")!=favorite),"star");
        key(GLFW_KEY_D,GLFW_MOD_CONTROL);
        check(ctx.computeOnClient(mc->AirUi.favorite("crosshair")==favorite),"unstar");
        key(GLFW_KEY_K,GLFW_MOD_CONTROL);
        capture("air-palette");
        key(GLFW_KEY_ESCAPE,0);
        key(GLFW_KEY_F,GLFW_MOD_CONTROL);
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
            press(s,(hit.x()+hit.w()/2.)*scale,(hit.y()+hit.h()/2.)*scale);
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
            var field=object.getClass().getDeclaredField(key);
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
        check(ctx.computeOnClient(mc -> AirUi.legacy()==GlassBackdrop.hasLayers()),"unexpected glass capture state on "+name);
        ctx.takeScreenshot(name);
    }
}
