package com.guirecordmode.recording;

import com.guirecordmode.cursor.CursorRenderer;
import com.guirecordmode.cursor.CursorShape;
import com.guirecordmode.ffmpeg.EncoderProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Self-contained asynchronous MP4 recording session.
 * Receives bottom-up RGBA frames from GPU readbacks, composites the real-time mouse cursor
 * on its dedicated background thread, paces frames to true wall-clock CFR timing, and streams
 * raw frames into FFmpeg to produce a universally compatible H.264 MP4 file.
 */
public final class RecordingSession {
    private static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");
    private static final AtomicLong SESSION_COUNTER = new AtomicLong(1);

    private final long sessionId;
    private final int width;
    private final int height;
    private final int fps;
    private final int frameBytes;
    private final Path outputPath;
    private final String ffmpegExecutable;
    private final EncoderProfile encoderProfile;
    private final int qualityCrf;
    private final boolean recordCursor;
    private final double cursorScale;
    private final CursorRenderer cursorRenderer;

    private final FrameBufferPool framePool;
    private final ArrayBlockingQueue<CapturedFrame> queue;
    private final AtomicInteger pendingGpuReadbacks = new AtomicInteger(0);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final AtomicBoolean eofSignaled = new AtomicBoolean(false);
    private final AtomicBoolean failed = new AtomicBoolean(false);
    private final AtomicLong writtenFrames = new AtomicLong(0);
    private final AtomicLong droppedFrames = new AtomicLong(0);

    private Process ffmpegProcess;
    private Thread encoderThread;
    private Thread stderrThread;
    private final StringBuilder stderrTail = new StringBuilder(512);

    private static final class CapturedFrame {
        static final CapturedFrame END_OF_STREAM = new CapturedFrame(null, 0, 0, false, CursorShape.ARROW, 0L);

        final byte[] rgba;
        final int cursorX;
        final int cursorY;
        final boolean cursorVisible;
        final CursorShape cursorShape;
        final long captureTimeNanos;

        CapturedFrame(byte[] rgba, int cursorX, int cursorY, boolean cursorVisible, CursorShape cursorShape, long captureTimeNanos) {
            this.rgba = rgba;
            this.cursorX = cursorX;
            this.cursorY = cursorY;
            this.cursorVisible = cursorVisible;
            this.cursorShape = cursorShape;
            this.captureTimeNanos = captureTimeNanos;
        }
    }

    public RecordingSession(
            int width,
            int height,
            int fps,
            int maxQueueFrames,
            Path outputPath,
            String ffmpegExecutable,
            EncoderProfile encoderProfile,
            int qualityCrf,
            boolean recordCursor,
            double cursorScale,
            CursorRenderer cursorRenderer
    ) {
        if ((width & 1) != 0 || (height & 1) != 0 || width < 2 || height < 2) {
            throw new IllegalArgumentException("Recording dimensions must be even and >= 2: " + width + "x" + height);
        }
        this.sessionId = SESSION_COUNTER.getAndIncrement();
        this.width = width;
        this.height = height;
        this.fps = Math.max(1, fps);
        this.frameBytes = width * height * 4;
        this.outputPath = outputPath;
        this.ffmpegExecutable = ffmpegExecutable;
        this.encoderProfile = encoderProfile;
        this.qualityCrf = qualityCrf;
        this.recordCursor = recordCursor;
        this.cursorScale = cursorScale;
        this.cursorRenderer = cursorRenderer != null ? cursorRenderer : new CursorRenderer();

        int qCap = Math.max(4, maxQueueFrames);
        this.framePool = new FrameBufferPool(this.frameBytes, qCap + 4);
        this.queue = new ArrayBlockingQueue<>(qCap);

        this.encoderThread = new Thread(this::runEncoderLoop, "GuiRecordMode-Encoder-" + sessionId);
        this.encoderThread.setDaemon(true);
        this.encoderThread.start();
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public Path getOutputPath() {
        return outputPath;
    }

    public boolean isFailed() {
        return failed.get();
    }

    public boolean isStopRequested() {
        return stopRequested.get();
    }

    public long getWrittenFrames() {
        return writtenFrames.get();
    }

    public long getDroppedFrames() {
        return droppedFrames.get();
    }

    public FrameBufferPool getFramePool() {
        return framePool;
    }

    public void onGpuReadbackQueued() {
        pendingGpuReadbacks.incrementAndGet();
    }

    /**
     * Submits a completed bottom-up RGBA frame buffer to the asynchronous encoder thread.
     * Ownership of {@code rgbaBuffer} transfers to this session (it will be returned to {@link #framePool}).
     * Never blocks the caller thread.
     */
    public void submitFrame(
            byte[] rgbaBuffer,
            int cursorX,
            int cursorY,
            boolean cursorVisible,
            CursorShape cursorShape,
            long captureTimeNanos
    ) {
        if (rgbaBuffer == null) {
            return;
        }
        if (failed.get() || eofSignaled.get()) {
            framePool.release(rgbaBuffer);
            return;
        }
        CapturedFrame frame = new CapturedFrame(rgbaBuffer, cursorX, cursorY, cursorVisible, cursorShape, captureTimeNanos);
        if (!queue.offer(frame)) {
            framePool.release(rgbaBuffer);
            droppedFrames.incrementAndGet();
        }
    }

    public void onGpuReadbackFinished() {
        if (pendingGpuReadbacks.decrementAndGet() <= 0 && stopRequested.get()) {
            signalEndOfStream();
        }
    }

    /**
     * Requests graceful asynchronous stop: waits for any remaining in-flight GPU readbacks
     * to finish delivering their frames, then finalizes the MP4 in the background.
     */
    public void requestStop() {
        stopRequested.set(true);
        if (pendingGpuReadbacks.get() <= 0) {
            signalEndOfStream();
        }
    }

    /**
     * Forces immediate EOF and blocks up to timeoutMs for FFmpeg to finalize the MP4.
     * Used during Minecraft shutdown so recordings are never truncated.
     */
    public void stopAndAwait(long timeoutMs) {
        stopRequested.set(true);
        signalEndOfStream();
        Thread t = this.encoderThread;
        if (t != null) {
            try {
                t.join(Math.max(100L, timeoutMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public boolean isFinished() {
        Thread t = this.encoderThread;
        return t == null || !t.isAlive();
    }

    private void signalEndOfStream() {
        if (eofSignaled.compareAndSet(false, true)) {
            queue.offer(CapturedFrame.END_OF_STREAM);
        }
    }

    private boolean startEncoderProcess() {
        try {
            Path parent = outputPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }

            List<String> cmd = buildFfmpegCommand();
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            this.ffmpegProcess = pb.start();

            this.stderrThread = new Thread(this::drainStderr, "GuiRecordMode-FFmpegLog-" + sessionId);
            this.stderrThread.setDaemon(true);
            this.stderrThread.start();

            LOGGER.info("[GuiRecordMode] Started recording {} ({}x{} @ {}fps, encoder={})",
                    outputPath.getFileName(), width, height, fps, encoderProfile.getCodecName());
            return true;
        } catch (IOException e) {
            failed.set(true);
            LOGGER.error("[GuiRecordMode] Failed to launch FFmpeg for {}: {}",
                    outputPath.getFileName(), e.getMessage());
            return false;
        }
    }

    private List<String> buildFfmpegCommand() {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegExecutable);
        cmd.add("-y");
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("warning");
        cmd.add("-f");
        cmd.add("rawvideo");
        cmd.add("-pix_fmt");
        cmd.add("rgba");
        cmd.add("-video_size");
        cmd.add(width + "x" + height);
        cmd.add("-framerate");
        cmd.add(Integer.toString(fps));
        cmd.add("-i");
        cmd.add("pipe:0");
        cmd.add("-vf");
        cmd.add("vflip");
        cmd.add("-r");
        cmd.add(Integer.toString(fps));
        cmd.addAll(encoderProfile.buildCodecArgs(qualityCrf));
        cmd.add("-colorspace");
        cmd.add("bt709");
        cmd.add("-color_primaries");
        cmd.add("bt709");
        cmd.add("-color_trc");
        cmd.add("bt709");
        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add(outputPath.toAbsolutePath().toString());
        return cmd;
    }

    private void runEncoderLoop() {
        byte[] lastWrittenFrame = null;
        long firstFrameTimeNanos = Long.MIN_VALUE;
        long maxDupPerGap = Math.max(2L, fps * 2L);

        // Wait for first real frame so 0-frame momentary screens never even spawn FFmpeg
        CapturedFrame firstFrame = pollNextFrame();
        if (firstFrame == null) {
            drainAndClearPool();
            return;
        }

        if (!startEncoderProcess()) {
            framePool.release(firstFrame.rgba);
            drainAndClearPool();
            return;
        }

        try (OutputStream stdin = ffmpegProcess.getOutputStream()) {
            CapturedFrame frame = firstFrame;
            while (frame != null) {
                try {
                    if (recordCursor && frame.cursorVisible) {
                        cursorRenderer.compositeBottomUp(
                                frame.rgba,
                                width,
                                height,
                                frame.cursorX,
                                frame.cursorY,
                                frame.cursorShape,
                                cursorScale
                        );
                    }

                    if (firstFrameTimeNanos == Long.MIN_VALUE) {
                        firstFrameTimeNanos = frame.captureTimeNanos;
                    } else if (lastWrittenFrame != null) {
                        long elapsedNanos = Math.max(0L, frame.captureTimeNanos - firstFrameTimeNanos);
                        long expectedIndex = Math.round((elapsedNanos * (double) fps) / 1_000_000_000.0);
                        long alreadyWritten = writtenFrames.get();
                        if (expectedIndex > alreadyWritten) {
                            long duplicates = Math.min(expectedIndex - alreadyWritten, maxDupPerGap);
                            for (long d = 0; d < duplicates; d++) {
                                stdin.write(lastWrittenFrame, 0, frameBytes);
                                writtenFrames.incrementAndGet();
                            }
                        }
                    }

                    stdin.write(frame.rgba, 0, frameBytes);
                    writtenFrames.incrementAndGet();

                    if (lastWrittenFrame != null) {
                        framePool.release(lastWrittenFrame);
                    }
                    lastWrittenFrame = frame.rgba;
                } catch (IOException writeErr) {
                    framePool.release(frame.rgba);
                    failed.set(true);
                    LOGGER.error("[GuiRecordMode] FFmpeg pipe write error for {}: {}",
                            outputPath.getFileName(), writeErr.getMessage());
                    break;
                }

                frame = pollNextFrame();
            }
            stdin.flush();
        } catch (IOException closeErr) {
            if (!failed.get()) {
                LOGGER.warn("[GuiRecordMode] Error flushing/closing FFmpeg stdin for {}: {}",
                        outputPath.getFileName(), closeErr.getMessage());
            }
        } finally {
            if (lastWrittenFrame != null) {
                framePool.release(lastWrittenFrame);
            }
            drainAndClearPool();
            finalizeProcess();
        }
    }

    private CapturedFrame pollNextFrame() {
        while (true) {
            CapturedFrame frame;
            try {
                frame = queue.poll(25, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
            if (frame == null) {
                if (eofSignaled.get() && queue.isEmpty()) {
                    return null;
                }
                continue;
            }
            if (frame == CapturedFrame.END_OF_STREAM) {
                return null;
            }
            return frame;
        }
    }

    private void drainAndClearPool() {
        CapturedFrame leftover;
        while ((leftover = queue.poll()) != null) {
            if (leftover.rgba != null) {
                framePool.release(leftover.rgba);
            }
        }
        framePool.clear();
    }

    private void finalizeProcess() {
        try {
            boolean exited = ffmpegProcess.waitFor(15, TimeUnit.SECONDS);
            if (!exited) {
                LOGGER.warn("[GuiRecordMode] FFmpeg did not exit within 15s for {}, terminating", outputPath.getFileName());
                ffmpegProcess.destroyForcibly();
            }
            if (stderrThread != null) {
                stderrThread.join(1000);
            }

            long frames = writtenFrames.get();
            if (frames == 0L) {
                Files.deleteIfExists(outputPath);
                LOGGER.debug("[GuiRecordMode] Discarded empty 0-frame recording {}", outputPath.getFileName());
                return;
            }

            int code = exited ? ffmpegProcess.exitValue() : -1;
            if (code == 0 && !failed.get()) {
                LOGGER.info("[GuiRecordMode] Saved {} ({} frames, {} dropped)",
                        outputPath.getFileName(), frames, droppedFrames.get());
            } else {
                String errText;
                synchronized (stderrTail) {
                    errText = stderrTail.toString().trim();
                }
                LOGGER.error("[GuiRecordMode] FFmpeg exited with code {} for {}. Details: {}",
                        code, outputPath.getFileName(), errText.isEmpty() ? "(none)" : errText);
            }
        } catch (Exception e) {
            LOGGER.error("[GuiRecordMode] Failed while finalizing {}", outputPath.getFileName(), e);
        }
    }

    private void drainStderr() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(ffmpegProcess.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (stderrTail) {
                    if (stderrTail.length() > 1500) {
                        stderrTail.delete(0, stderrTail.length() - 1000);
                    }
                    stderrTail.append(line).append('\n');
                }
            }
        } catch (IOException ignored) {
        }
    }
}
