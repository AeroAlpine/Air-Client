package com.coflnet.mixin;

import com.coflnet.flipper.trading.SignInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LocalPlayer.class)
public class FlipperSignFillMixin {
    @Unique private long flipperSignCloseDelay;
    @Inject(method = "openTextEdit", at = @At("HEAD"))
    private void flipperFillSign(SignBlockEntity sign, boolean front, CallbackInfo ci) {
        String text = SignInput.takeIfFresh(10_000L);
        if (text == null) {
            return;
        }
        long closeDelay = SignInput.closeDelayMs();
        try {
            Component[] lines = sign.getFrontText().getMessages(Minecraft.getInstance().isTextFilteringEnabled());
            lines[0] = Component.literal(text);
            lines[1] = Component.literal("");
            lines[2] = Component.literal("");
            lines[3] = Component.literal("");
            sign.updateText(signText -> new SignText(
                    lines, lines,
                    signText.getColor(),
                    signText.hasGlowingText()
            ), front);
            flipperSignCloseDelay = closeDelay;
        } catch (Exception ignored) {
        }
    }

    @Inject(method = "openTextEdit", at = @At("RETURN"))
    private void flipperScheduleClose(SignBlockEntity sign, boolean front, CallbackInfo ci) {
        long delay = flipperSignCloseDelay;
        flipperSignCloseDelay = 0;
        Minecraft client = Minecraft.getInstance();
        if (delay == 0 || !(client.gui.screen() instanceof AbstractSignEditScreen editor)) return;
        Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(delay);
                client.execute(() -> {
                    if (client.gui.screen() == editor) editor.onClose();
                });
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
