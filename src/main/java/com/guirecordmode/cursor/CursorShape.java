package com.guirecordmode.cursor;

import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.platform.cursor.CursorTypes;

/**
 * Platform-independent cursor shapes mapped from Minecraft 1.21.11's native CursorTypes.
 */
public enum CursorShape {
    ARROW,
    POINTING_HAND,
    IBEAM,
    CROSSHAIR,
    RESIZE_NS,
    RESIZE_EW,
    RESIZE_ALL,
    NOT_ALLOWED;

    public static CursorShape fromCursorType(CursorType cursorType) {
        if (cursorType == null || cursorType == CursorType.DEFAULT || cursorType == CursorTypes.ARROW) {
            return ARROW;
        }
        if (cursorType == CursorTypes.POINTING_HAND) {
            return POINTING_HAND;
        }
        if (cursorType == CursorTypes.IBEAM) {
            return IBEAM;
        }
        if (cursorType == CursorTypes.CROSSHAIR) {
            return CROSSHAIR;
        }
        if (cursorType == CursorTypes.RESIZE_NS) {
            return RESIZE_NS;
        }
        if (cursorType == CursorTypes.RESIZE_EW) {
            return RESIZE_EW;
        }
        if (cursorType == CursorTypes.RESIZE_ALL) {
            return RESIZE_ALL;
        }
        if (cursorType == CursorTypes.NOT_ALLOWED) {
            return NOT_ALLOWED;
        }
        return ARROW;
    }
}
