package com.guirecordmode.mixin;

import com.guirecordmode.recording.GuiRecordManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Minimal, non-invasive hooks into Minecraft's screen transitions, end-of-frame blit,
 * and client shutdown lifecycle.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Inject(method = "setScreen", at = @At("TAIL"))
    private void guirecordmode$onSetScreen(Screen screen, CallbackInfo ci) {
        GuiRecordManager.getInstance().onScreenChanged((Minecraft) (Object) this, screen);
    }

    @Inject(
            method = "runTick",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen()V",
                    shift = At.Shift.BEFORE
            )
    )
    private void guirecordmode$onBeforeBlitToScreen(boolean renderLevel, CallbackInfo ci) {
        GuiRecordManager.getInstance().onFrameReady((Minecraft) (Object) this);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void guirecordmode$onDestroy(CallbackInfo ci) {
        GuiRecordManager.getInstance().onShutdown();
    }
}
