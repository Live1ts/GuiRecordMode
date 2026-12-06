package com.guirecordmode.recording;

import com.guirecordmode.config.GuiRecordConfig;
import com.guirecordmode.cursor.CursorRenderer;
import com.guirecordmode.cursor.CursorShape;
import com.guirecordmode.ffmpeg.EncoderProbe;
import com.guirecordmode.ffmpeg.EncoderProfile;
import com.guirecordmode.ffmpeg.FfmpegLocator;
import com.guirecordmode.mixin.WindowCursorAccessor;
import com.guirecordmode.screen.ScreenFilter;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.Screen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates automatic GUI recording on the Minecraft client render thread.
 * Hooks into Screen changes and end-of-frame rendering with zero-stall asynchronous GPU readbacks.
 */
public final class GuiRecordManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");
    private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final GuiRecordManager INSTANCE = new GuiRecordManager();

    private final CursorRenderer cursorRenderer = new CursorRenderer();
    private final GpuReadbackPool gpuPool = new GpuReadbackPool();
    private final List<RecordingSession> finalizingSessions = new CopyOnWriteArrayList<>();
    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final AtomicBoolean warnedMissingFfmpeg = new AtomicBoolean(false);

    private volatile GuiRecordConfig config = new GuiRecordConfig();
    private volatile Path gameDirectory;
    private volatile Path outputDirectory;
    private volatile String ffmpegExecutable;
    private volatile EncoderProfile encoderProfile = EncoderProfile.X264;
    private volatile boolean ffmpegReady = false;
    private volatile boolean ffmpegInitFinished = false;

    // Render-thread owned state (activeSession is volatile for safe JVM shutdown hook visibility)
    private volatile RecordingSession activeSession;
    private String activeBaseName;
    private int activePartNumber = 1;
    private long nextCaptureNanos = 0L;

    private GuiRecordManager() {
    }

    public static GuiRecordManager getInstance() {
        return INSTANCE;
    }

    public void initialize(Path gameDir, Path configDir) {
        if (!initialized.compareAndSet(false, true)) {
            return;
        }
        this.gameDirectory = gameDir;
        Path configFile = configDir.resolve("guirecordmode.json");
        this.config = GuiRecordConfig.loadOrCreate(configFile);
        this.outputDirectory = this.config.resolveOutputDirectory(gameDir);

        try {
            Files.createDirectories(this.outputDirectory);
        } catch (IOException e) {
            LOGGER.error("[GuiRecordMode] Failed to create output directory {}", this.outputDirectory, e);
        }

        Thread initThread = new Thread(() -> initFfmpegAsync(gameDir, configDir), "GuiRecordMode-Init");
        initThread.setDaemon(true);
        initThread.start();
    }

    private void initFfmpegAsync(Path gameDir, Path configDir) {
        try {
            Optional<String> found = FfmpegLocator.locateOrDownload(gameDir, configDir, config);
            if (found.isPresent()) {
                String exe = found.get();
                EncoderProfile selected = EncoderProbe.selectBestEncoder(exe, config.encoderPreference, config.qualityCrf);
                this.ffmpegExecutable = exe;
                this.encoderProfile = selected;
                this.ffmpegReady = true;
                LOGGER.info("[GuiRecordMode] Ready! Saving GUI recordings to: {} (encoder: {}, {}fps)",
                        outputDirectory, selected.getCodecName(), config.fps);
            } else {
                LOGGER.error("[GuiRecordMode] FFmpeg was not found! Place ffmpeg.exe in {}/ffmpeg/bin/ or install FFmpeg to PATH, or set ffmpegPath in config/guirecordmode.json.",
                        gameDir);
            }
        } catch (Exception e) {
            LOGGER.error("[GuiRecordMode] Unexpected error during FFmpeg initialization", e);
        } finally {
            this.ffmpegInitFinished = true;
        }
    }

    /**
     * Called on the render thread whenever Minecraft's active Screen changes.
     */
    public void onScreenChanged(Minecraft minecraft, Screen newScreen) {
        if (minecraft == null) {
            return;
        }
        boolean inWorld = minecraft.level != null;
        boolean shouldRecord = ScreenFilter.shouldRecord(newScreen, inWorld, config);
        if (!shouldRecord && activeSession != null) {
            stopActiveSessionAsync();
        }
    }

    /**
     * Called on the render thread right after GameRenderer finishes drawing the full frame
     * (world + transparent/opaque GUI + tooltips + overlays) and right before blitToScreen().
     */
    public void onFrameReady(Minecraft minecraft) {
        if (minecraft == null) {
            return;
        }
        long nowNanos = System.nanoTime();
        pruneFinishedSessions();

        Screen currentScreen = minecraft.screen;
        boolean inWorld = minecraft.level != null;
        boolean shouldRecord = ScreenFilter.shouldRecord(currentScreen, inWorld, config);

        if (!shouldRecord) {
            if (activeSession != null) {
                stopActiveSessionAsync();
            }
            gpuPool.trimIfIdle(nowNanos, config.idlePoolTimeoutSeconds * 1_000_000_000L);
            return;
        }

        if (!ffmpegReady) {
            if (ffmpegInitFinished && warnedMissingFfmpeg.compareAndSet(false, true)) {
                LOGGER.warn("[GuiRecordMode] Cannot record GUI because FFmpeg is not available.");
            }
            return;
        }

        RenderTarget target = minecraft.getMainRenderTarget();
        if (target == null) {
            return;
        }
        GpuTexture colorTexture = target.getColorTexture();
        if (colorTexture == null || colorTexture.isClosed()) {
            return;
        }

        int texW = colorTexture.getWidth(0);
        int texH = colorTexture.getHeight(0);
        int captureW = texW & ~1;
        int captureH = texH & ~1;
        if (captureW < 2 || captureH < 2) {
            return;
        }

        // Check active session health or resolution changes (e.g. toggling Fullscreen in Video Settings)
        if (activeSession != null) {
            if (activeSession.isFailed()) {
                stopActiveSessionAsync();
                return;
            }
            if (activeSession.getWidth() != captureW || activeSession.getHeight() != captureH) {
                LOGGER.info("[GuiRecordMode] Resolution changed {}x{} -> {}x{}, rolling to next MP4 segment",
                        activeSession.getWidth(), activeSession.getHeight(), captureW, captureH);
                stopActiveSessionAsync();
                activePartNumber++;
                startSession(captureW, captureH, currentScreen, true, nowNanos);
            }
        } else {
            activePartNumber = 1;
            startSession(captureW, captureH, currentScreen, false, nowNanos);
        }

        RecordingSession session = activeSession;
        if (session == null || session.isFailed()) {
            return;
        }

        // Drift-free frame rate pacing so high game FPS (e.g. 300 FPS) only captures at target FPS (e.g. 60 FPS)
        long frameIntervalNanos = Math.max(1L, 1_000_000_000L / config.fps);
        if (nextCaptureNanos != 0L && nowNanos < nextCaptureNanos) {
            return;
        }
        if (nextCaptureNanos == 0L || nowNanos - nextCaptureNanos > frameIntervalNanos * 4L) {
            nextCaptureNanos = nowNanos + frameIntervalNanos;
        } else {
            nextCaptureNanos += frameIntervalNanos;
        }

        captureFrameAsync(minecraft, session, colorTexture, texW, texH, captureW, captureH, nowNanos);
    }

    private void startSession(int captureW, int captureH, Screen initialScreen, boolean isContinuation, long nowNanos) {
        try {
            Path outDir = this.outputDirectory != null
                    ? this.outputDirectory
                    : config.resolveOutputDirectory(gameDirectory);
            Files.createDirectories(outDir);

            if (!isContinuation || activeBaseName == null) {
                String timestamp = LocalDateTime.now().format(FILE_TIMESTAMP);
                String tag = ScreenFilter.buildScreenFileTag(initialScreen);
                activeBaseName = timestamp + "_" + tag;
            }

            Path outputFile = resolveUniqueOutputPath(outDir, activeBaseName, activePartNumber);
            this.activeSession = new RecordingSession(
                    captureW,
                    captureH,
                    config.fps,
                    config.maxQueueFrames,
                    outputFile,
                    ffmpegExecutable,
                    encoderProfile,
                    config.qualityCrf,
                    config.recordCursor,
                    config.cursorScale,
                    cursorRenderer
            );
            this.nextCaptureNanos = nowNanos;
        } catch (Exception e) {
            LOGGER.error("[GuiRecordMode] Failed to start recording session", e);
            this.activeSession = null;
        }
    }

    private static Path resolveUniqueOutputPath(Path outDir, String baseName, int partNumber) {
        String partSuffix = partNumber > 1 ? "_part" + partNumber : "";
        Path candidate = outDir.resolve(baseName + partSuffix + ".mp4");
        int counter = 2;
        while (Files.exists(candidate)) {
            candidate = outDir.resolve(baseName + partSuffix + "_" + counter + ".mp4");
            counter++;
        }
        return candidate;
    }

    private void captureFrameAsync(
            Minecraft minecraft,
            RecordingSession session,
            GpuTexture colorTexture,
            int texW,
            int texH,
            int captureW,
            int captureH,
            long captureTimeNanos
    ) {
        int pixelSize = colorTexture.getFormat().pixelSize();
        if (pixelSize != 4) {
            return;
        }
        // GlCommandEncoder validates buffer.size >= texW * texH * pixelSize
        long requiredGpuBytes = (long) texW * (long) texH * (long) pixelSize;
        GpuReadbackPool.GpuSlot gpuSlot = gpuPool.acquire(requiredGpuBytes, config.gpuBufferPoolSize, captureTimeNanos);
        if (gpuSlot == null) {
            return;
        }

        // Latch exact real-time mouse cursor state for THIS frame before async GPU readback completes
        Window window = minecraft.getWindow();
        MouseHandler mouseHandler = minecraft.mouseHandler;
        int screenW = Math.max(1, window.getScreenWidth());
        int screenH = Math.max(1, window.getScreenHeight());
        int cursorX = (int) Math.round(mouseHandler.xpos() * (double) texW / (double) screenW);
        int cursorY = (int) Math.round(mouseHandler.ypos() * (double) texH / (double) screenH);
        boolean cursorVisible = !mouseHandler.isMouseGrabbed();
        CursorType rawCursor = ((WindowCursorAccessor) (Object) window).guirecordmode$getCurrentCursor();
        CursorShape cursorShape = CursorShape.fromCursorType(rawCursor);

        // Trim at most 1px from bottom edge (OpenGL y=0) when texH is odd so top-down cursorY stays 100% aligned
        int glReadY = texH - captureH;
        int expectedFrameBytes = captureW * captureH * 4;

        session.onGpuReadbackQueued();
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        try {
            encoder.copyTextureToBuffer(
                    colorTexture,
                    gpuSlot.buffer,
                    0L,
                    () -> onGpuReadbackComplete(
                            session,
                            gpuSlot,
                            expectedFrameBytes,
                            cursorX,
                            cursorY,
                            cursorVisible,
                            cursorShape,
                            captureTimeNanos
                    ),
                    0,
                    0,
                    glReadY,
                    captureW,
                    captureH
            );
        } catch (Exception e) {
            gpuPool.release(gpuSlot, System.nanoTime());
            session.onGpuReadbackFinished();
            LOGGER.warn("[GuiRecordMode] GPU frame readback failed: {}", e.getMessage());
        }
    }

    private void onGpuReadbackComplete(
            RecordingSession session,
            GpuReadbackPool.GpuSlot gpuSlot,
            int expectedFrameBytes,
            int cursorX,
            int cursorY,
            boolean cursorVisible,
            CursorShape cursorShape,
            long captureTimeNanos
    ) {
        try {
            if (!session.isFailed() && !gpuSlot.buffer.isClosed()) {
                byte[] frameBytes = session.getFramePool().acquire();
                if (frameBytes != null) {
                    CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
                    try (GpuBuffer.MappedView mapped = encoder.mapBuffer(gpuSlot.buffer, true, false)) {
                        ByteBuffer data = mapped.data();
                        if (data.limit() >= expectedFrameBytes) {
                            data.position(0);
                            data.get(frameBytes, 0, expectedFrameBytes);
                            session.submitFrame(frameBytes, cursorX, cursorY, cursorVisible, cursorShape, captureTimeNanos);
                        } else {
                            session.getFramePool().release(frameBytes);
                        }
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.debug("[GuiRecordMode] Error reading mapped GPU buffer", e);
        } finally {
            gpuPool.release(gpuSlot, System.nanoTime());
            session.onGpuReadbackFinished();
        }
    }

    private void stopActiveSessionAsync() {
        RecordingSession session = this.activeSession;
        this.activeSession = null;
        this.nextCaptureNanos = 0L;
        if (session != null) {
            session.requestStop();
            finalizingSessions.add(session);
        }
    }

    private void pruneFinishedSessions() {
        if (finalizingSessions.isEmpty()) {
            return;
        }
        Iterator<RecordingSession> it = finalizingSessions.iterator();
        while (it.hasNext()) {
            if (it.next().isFinished()) {
                it.remove();
            }
        }
    }

    /**
     * Called on Minecraft.destroy() and JVM shutdown hook to cleanly finalize all open MP4 files.
     */
    public void onShutdown() {
        RecordingSession current = this.activeSession;
        this.activeSession = null;
        if (current != null) {
            finalizingSessions.add(current);
        }
        for (RecordingSession session : finalizingSessions) {
            session.stopAndAwait(5000L);
        }
        finalizingSessions.clear();
        try {
            if (RenderSystem.isOnRenderThread()) {
                gpuPool.closeAll();
            }
        } catch (Exception ignored) {
        }
    }
}
