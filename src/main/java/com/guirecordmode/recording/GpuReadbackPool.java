package com.guirecordmode.recording;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Manages a small ring pool of persistent-mapped Blaze3D GpuBuffers for zero-stall
 * asynchronous GPU->CPU framebuffer readbacks. Must only be used on the Minecraft render thread.
 */
public final class GpuReadbackPool {
    private static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");
    private static final int READBACK_USAGE =
            GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_HINT_CLIENT_STORAGE;

    private final List<GpuSlot> slots = new ArrayList<>();
    private long currentBufferBytes = 0L;
    private long lastActivityNanos = 0L;
    private boolean closed = false;

    public static final class GpuSlot {
        public final GpuBuffer buffer;
        public final long capacityBytes;
        boolean inFlight;
        boolean retired;

        GpuSlot(GpuBuffer buffer, long capacityBytes) {
            this.buffer = buffer;
            this.capacityBytes = capacityBytes;
        }
    }

    /**
     * Acquires an idle GpuBuffer sized for the given texture byte size, or allocates one up to maxSlots.
     * Automatically retires mismatched-size buffers when the window is resized.
     * Returns null if all slots are currently awaiting GPU fences (avoiding any GPU stall).
     */
    public GpuSlot acquire(long requiredBytes, int maxSlots, long nowNanos) {
        if (closed || requiredBytes <= 0L) {
            return null;
        }
        lastActivityNanos = nowNanos;

        if (currentBufferBytes != requiredBytes) {
            retireAllSlots();
            currentBufferBytes = requiredBytes;
        }

        for (GpuSlot slot : slots) {
            if (!slot.inFlight && !slot.retired && !slot.buffer.isClosed()) {
                slot.inFlight = true;
                return slot;
            }
        }

        if (slots.size() < Math.max(2, maxSlots)) {
            try {
                GpuDevice device = RenderSystem.getDevice();
                GpuBuffer buffer = device.createBuffer(
                        () -> "GuiRecordMode PBO #" + slots.size(),
                        READBACK_USAGE,
                        requiredBytes
                );
                GpuSlot slot = new GpuSlot(buffer, requiredBytes);
                slot.inFlight = true;
                slots.add(slot);
                return slot;
            } catch (Exception e) {
                LOGGER.warn("[GuiRecordMode] Failed to allocate GPU readback buffer ({} bytes): {}",
                        requiredBytes, e.getMessage());
                return null;
            }
        }
        return null;
    }

    /**
     * Marks a slot as no longer in flight. If the slot was retired due to resize or shutdown,
     * its underlying GpuBuffer is immediately closed.
     */
    public void release(GpuSlot slot, long nowNanos) {
        if (slot == null) {
            return;
        }
        slot.inFlight = false;
        lastActivityNanos = nowNanos;
        if (slot.retired || closed) {
            closeSlotBuffer(slot);
            slots.remove(slot);
        }
    }

    /**
     * Releases idle VRAM buffers when no GUI has been recorded for idleTimeoutNanos.
     */
    public void trimIfIdle(long nowNanos, long idleTimeoutNanos) {
        if (slots.isEmpty() || lastActivityNanos == 0L) {
            return;
        }
        if (nowNanos - lastActivityNanos < idleTimeoutNanos) {
            return;
        }
        for (GpuSlot slot : slots) {
            if (slot.inFlight) {
                return;
            }
        }
        retireAllSlots();
        currentBufferBytes = 0L;
        lastActivityNanos = 0L;
    }

    public void closeAll() {
        closed = true;
        retireAllSlots();
        currentBufferBytes = 0L;
    }

    private void retireAllSlots() {
        Iterator<GpuSlot> it = slots.iterator();
        while (it.hasNext()) {
            GpuSlot slot = it.next();
            slot.retired = true;
            if (!slot.inFlight) {
                closeSlotBuffer(slot);
                it.remove();
            }
        }
    }

    private static void closeSlotBuffer(GpuSlot slot) {
        try {
            if (!slot.buffer.isClosed()) {
                slot.buffer.close();
            }
        } catch (Exception e) {
            LOGGER.debug("[GuiRecordMode] Ignored error while closing GpuBuffer", e);
        }
    }
}
