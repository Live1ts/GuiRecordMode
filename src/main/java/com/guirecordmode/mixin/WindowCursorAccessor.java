package com.guirecordmode.mixin;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.cursor.CursorType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Zero-overhead accessor for Minecraft 1.21.11's currently active OS cursor shape.
 */
@Mixin(Window.class)
public interface WindowCursorAccessor {
    @Accessor("currentCursor")
    CursorType guirecordmode$getCurrentCursor();
}
