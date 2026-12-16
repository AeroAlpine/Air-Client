package pingplus.voicechat.mixin.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Shadow;
import com.mojang.realmsclient.gui.screens.RealmsNotificationsScreen;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pingplus.voicechat.client.gui.UpdateScreen;
import pingplus.voicechat.client.gui.air.AirTitle;
import pingplus.voicechat.client.gui.air.AirGallery;
import pingplus.voicechat.client.gui.air.AirUi;
import pingplus.voicechat.client.VoicechatClient;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import pingplus.voicechat.client.updater.ClientUpdater;

@Mixin(TitleScreen.class)
public abstract class TitleScreenUpdateMixin extends Screen {
    @Shadow private RealmsNotificationsScreen realmsNotificationsScreen;
    @Shadow private boolean realmsNotificationsEnabled() { throw new AssertionError(); }
    @Shadow private Component getMultiplayerDisabledReason() { throw new AssertionError(); }
    @Unique private Button airclient$updateButton;
    @Unique private AirTitle airclient$title;

    protected TitleScreenUpdateMixin(Component title) { super(title); }

    @Inject(method = "init", at = @At("TAIL"))
    private void airclient$addUpdater(CallbackInfo ci) {
        Component version = Component.literal("Air Client v" + ClientUpdater.get().version()).withColor(0xD0D0D0);
        if (AirUi.legacy()) addRenderableWidget(new StringWidget(6, 32, font.width(version), 10, version, font));
        airclient$updateButton = addRenderableWidget(Button.builder(Component.literal("Update"),
                button -> minecraft.gui.setScreen(new UpdateScreen(this)))
                .bounds(Math.max(4, width - 86), 6, 80, 20).build());
        airclient$refreshUpdate();
        var mode = addRenderableWidget(Button.builder(Component.literal(AirUi.legacy() ? "New UI" : "Legacy UI"), b -> {
            AirUi.setLegacy(!AirUi.legacy());
            minecraft.gui.setScreen(new TitleScreen());
        }).bounds(6, 48, 75, 20).build());
        if (!AirUi.legacy()) {
            var controls = addRenderableWidget(Button.builder(Component.literal("Client settings"),
                    b -> minecraft.gui.setScreen(VoicechatClient.controls(this))).bounds(0,0,100,20).build());
            var background = addRenderableWidget(Button.builder(Component.literal("Background"),
                    b -> minecraft.gui.setScreen(new AirGallery(this))).bounds(0,0,100,20).build());
            airclient$title = new AirTitle((TitleScreen)(Object)this,mode,controls,airclient$updateButton,background,getMultiplayerDisabledReason());
        } else airclient$title = null;
    }

    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void airclient$draw(GuiGraphicsExtractor graphics, int mx, int my, float delta, CallbackInfo ci) {
        if (airclient$title != null) {
            airclient$title.draw(graphics,mx,my,delta);
            if (realmsNotificationsEnabled() && realmsNotificationsScreen!=null)
                airclient$title.drawNotifications(graphics,realmsNotificationsScreen,mx,my,delta);
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void airclient$tickUpdate(CallbackInfo ci) { airclient$refreshUpdate(); }

    @Unique
    private void airclient$refreshUpdate() {
        if (airclient$updateButton == null) return;
        var state = ClientUpdater.get().snapshot();
        airclient$updateButton.visible = state.showButton();
        airclient$updateButton.setMessage(Component.literal(switch (state.state()) {
            case READY -> "Restart";
            case DOWNLOADING -> "Updating...";
            default -> "Update";
        }));
        airclient$updateButton.setTooltip(Tooltip.create(Component.literal(state.message())));
    }
}
