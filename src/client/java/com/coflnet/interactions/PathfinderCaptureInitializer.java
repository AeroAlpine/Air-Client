package com.coflnet.interactions;

import net.fabricmc.api.ClientModInitializer;

public final class PathfinderCaptureInitializer implements ClientModInitializer {
    @Override public void onInitializeClient() {
        PathfinderCapture.register();
    }
}
