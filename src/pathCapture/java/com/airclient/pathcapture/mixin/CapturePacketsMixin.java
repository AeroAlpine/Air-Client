package com.airclient.pathcapture.mixin;

import com.coflnet.interactions.PathfinderCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class CapturePacketsMixin {
    @Unique private Vec3 pathfinderRecorder$previousPosition;

    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void pathfinderRecorder$beforeMove(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        var client = Minecraft.getInstance();
        if (client.isSameThread()) {
            pathfinderRecorder$previousPosition = client.player == null || !PathfinderCapture.isRecording()
                    ? null : client.player.position();
        }
    }

    @Inject(method = "handleMovePlayer", at = @At("TAIL"))
    private void pathfinderRecorder$afterMove(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        var previous = pathfinderRecorder$previousPosition;
        if (previous == null) return;
        pathfinderRecorder$previousPosition = null;
        try {
            PathfinderCapture.correction(Minecraft.getInstance(), packet, previous.x, previous.y, previous.z);
        } catch (RuntimeException error) {
            PathfinderCapture.recordingFailed(error);
        }
    }

    @Inject(method = "handleBlockUpdate", at = @At("HEAD"))
    private void pathfinderRecorder$block(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        try {
            PathfinderCapture.blockChange(Minecraft.getInstance(), packet.getPos(), packet.getBlockState());
        } catch (RuntimeException error) {
            PathfinderCapture.recordingFailed(error);
        }
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("HEAD"))
    private void pathfinderRecorder$blocks(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        try {
            PathfinderCapture.blockChanges(Minecraft.getInstance(), packet);
        } catch (RuntimeException error) {
            PathfinderCapture.recordingFailed(error);
        }
    }

    @Inject(method = "handleBlockEvent", at = @At("HEAD"))
    private void pathfinderRecorder$note(ClientboundBlockEventPacket packet, CallbackInfo ci) {
        try {
            PathfinderCapture.noteEvent(Minecraft.getInstance(), packet);
        } catch (RuntimeException error) {
            PathfinderCapture.recordingFailed(error);
        }
    }

    @Inject(method = "handleParticleEvent", at = @At("HEAD"))
    private void pathfinderRecorder$particle(ClientboundLevelParticlesPacket packet, CallbackInfo ci) {
        try {
            PathfinderCapture.particleEvent(Minecraft.getInstance(), packet);
        } catch (RuntimeException error) {
            PathfinderCapture.recordingFailed(error);
        }
    }
}
