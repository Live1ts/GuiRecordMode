package com.guirecordmode.recording;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lock-free reusable byte[] pool to prevent GC pauses when capturing high-resolution frames.
 */
public final class FrameBufferPool {
    private final int frameBytes;
    private final int maxBuffers;
    private final ConcurrentLinkedQueue<byte[]> freeBuffers = new ConcurrentLinkedQueue<>();
    private final AtomicInteger allocatedCount = new AtomicInteger(0);

    public FrameBufferPool(int frameBytes, int maxBuffers) {
        if (frameBytes <= 0) {
            throw new IllegalArgumentException("frameBytes must be positive");
        }
        this.frameBytes = frameBytes;
        this.maxBuffers = Math.max(2, maxBuffers);
    }

    public int getFrameBytes() {
        return frameBytes;
    }

    /**
     * Borrows a reusable byte[] of size frameBytes, or allocates a new one up to maxBuffers.
     * Returns null if the pool is exhausted (applying clean backpressure without OOM).
     */
    public byte[] acquire() {
        byte[] recycled = freeBuffers.poll();
        if (recycled != null) {
            return recycled;
        }
        while (true) {
            int current = allocatedCount.get();
            if (current >= maxBuffers) {
                return null;
            }
            if (allocatedCount.compareAndSet(current, current + 1)) {
                return new byte[frameBytes];
            }
        }
    }

    /**
     * Returns a frame buffer back to the pool for reuse.
     */
    public void release(byte[] buffer) {
        if (buffer != null && buffer.length == frameBytes) {
            freeBuffers.offer(buffer);
        }
    }

    public void clear() {
        freeBuffers.clear();
    }
}
