package com.guirecordmode;

import com.guirecordmode.config.GuiRecordConfig;
import com.guirecordmode.cursor.CursorRenderer;
import com.guirecordmode.cursor.CursorShape;
import com.guirecordmode.ffmpeg.EncoderProbe;
import com.guirecordmode.ffmpeg.EncoderProfile;
import com.guirecordmode.ffmpeg.FfmpegLocator;
import com.guirecordmode.recording.FrameBufferPool;
import com.guirecordmode.recording.RecordingSession;
import com.guirecordmode.screen.ScreenFilter;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class GuiRecordModeTest {

    private static final class MockModdedGuiScreen extends Screen {
        MockModdedGuiScreen() {
            super(Component.literal("Modded Workbench"));
        }
    }

    private static final class MockCustomChatScreen extends ChatScreen {
        MockCustomChatScreen() {
            super("", false);
        }
    }

    @Test
    void configSavesLoadsAndNormalizes(@TempDir Path tempDir) {
        Path cfgFile = tempDir.resolve("guirecordmode.json");
        GuiRecordConfig cfg = GuiRecordConfig.loadOrCreate(cfgFile);
        assertTrue(Files.isRegularFile(cfgFile));
        assertTrue(cfg.enabled);
        assertEquals("GuiRecordMode", cfg.outputFolder);
        assertEquals(60, cfg.fps);
        assertEquals(24, cfg.maxQueueFrames);
        assertTrue(cfg.recordCursor);
        assertTrue(cfg.excludeChat);

        cfg.fps = 999;
        cfg.qualityCrf = 2;
        cfg.cursorScale = 99.0;
        cfg.maxQueueFrames = 1;
        cfg.outputFolder = "   ";
        GuiRecordConfig.save(cfgFile, cfg);

        GuiRecordConfig reloaded = GuiRecordConfig.loadOrCreate(cfgFile);
        assertEquals(240, reloaded.fps);
        assertEquals(10, reloaded.qualityCrf);
        assertEquals(4.0, reloaded.cursorScale, 1e-6);
        assertEquals(4, reloaded.maxQueueFrames);
        assertEquals("GuiRecordMode", reloaded.outputFolder);
    }

    @Test
    void screenFilterRecordsAllGuisExceptChatAndLoadingScreens() {
        GuiRecordConfig cfg = new GuiRecordConfig();

        assertFalse(ScreenFilter.shouldRecord(null, true, cfg));
        assertFalse(ScreenFilter.shouldRecordClass(MockModdedGuiScreen.class, false, cfg));

        // Vanilla GUIs, pause menu, settings, and modded GUIs MUST all be recorded
        assertTrue(ScreenFilter.shouldRecordClass(InventoryScreen.class, true, cfg));
        assertTrue(ScreenFilter.shouldRecordClass(CraftingScreen.class, true, cfg));
        assertTrue(ScreenFilter.shouldRecordClass(FurnaceScreen.class, true, cfg));
        assertTrue(ScreenFilter.shouldRecordClass(PauseScreen.class, true, cfg));
        assertTrue(ScreenFilter.shouldRecordClass(OptionsScreen.class, true, cfg));
        assertTrue(ScreenFilter.shouldRecordClass(VideoSettingsScreen.class, true, cfg));
        assertTrue(ScreenFilter.shouldRecordClass(MockModdedGuiScreen.class, true, cfg));

        // Chat, sleeping chat, and modded chat subclasses must NEVER be recorded
        assertFalse(ScreenFilter.shouldRecordClass(ChatScreen.class, true, cfg));
        assertFalse(ScreenFilter.shouldRecordClass(InBedChatScreen.class, true, cfg));
        assertFalse(ScreenFilter.shouldRecordClass(MockCustomChatScreen.class, true, cfg));

        // System loading transition screens excluded by default
        assertFalse(ScreenFilter.shouldRecordClass(LevelLoadingScreen.class, true, cfg));
        assertFalse(ScreenFilter.shouldRecordClass(ProgressScreen.class, true, cfg));

        // Custom class exclusion works for any modded screen if configured
        cfg.excludedScreenClasses.add("MockModdedGuiScreen");
        assertFalse(ScreenFilter.shouldRecordClass(MockModdedGuiScreen.class, true, cfg));

        // Clean human-readable filenames even under intermediary obfuscation
        assertEquals("Inventory", ScreenFilter.buildScreenFileTagForClass(InventoryScreen.class));
        assertEquals("CraftingTable", ScreenFilter.buildScreenFileTagForClass(CraftingScreen.class));
        assertEquals("Furnace", ScreenFilter.buildScreenFileTagForClass(FurnaceScreen.class));
        assertEquals("PauseMenu", ScreenFilter.buildScreenFileTagForClass(PauseScreen.class));
        assertEquals("Options", ScreenFilter.buildScreenFileTagForClass(VideoSettingsScreen.class));
        assertEquals("MockModdedGui", ScreenFilter.buildScreenFileTagForClass(MockModdedGuiScreen.class));
        assertEquals("GUI", ScreenFilter.sanitizeClassName("$$$"));
    }

    @Test
    void cursorRendererDrawsExactBottomUpCoordinatesAndClipsSafely() {
        CursorRenderer renderer = new CursorRenderer();
        int width = 128;
        int height = 96;
        byte[] frame = new byte[width * height * 4];
        for (int i = 0; i < frame.length; i += 4) {
            frame[i] = 10;
            frame[i + 1] = 20;
            frame[i + 2] = 40;
            frame[i + 3] = (byte) 255;
        }

        renderer.compositeBottomUp(frame, width, height, 40, 20, CursorShape.ARROW, 1.0);

        boolean foundWhiteCursorPixel = false;
        for (int py = 20; py < 45; py++) {
            int bufY = (height - 1) - py;
            for (int px = 40; px < 58; px++) {
                int off = (bufY * width + px) * 4;
                int r = frame[off] & 0xFF;
                int g = frame[off + 1] & 0xFF;
                int b = frame[off + 2] & 0xFF;
                if (r > 230 && g > 230 && b > 230) {
                    foundWhiteCursorPixel = true;
                    break;
                }
            }
        }
        assertTrue(foundWhiteCursorPixel, "Expected white cursor interior pixels at mapped bottom-up rows");

        for (CursorShape shape : CursorShape.values()) {
            assertDoesNotThrow(() -> renderer.compositeBottomUp(frame, width, height, 0, 0, shape, 1.0));
            assertDoesNotThrow(() -> renderer.compositeBottomUp(frame, width, height, width - 1, height - 1, shape, 1.0));
            assertDoesNotThrow(() -> renderer.compositeBottomUp(frame, width, height, -50, -50, shape, 1.0));
            assertDoesNotThrow(() -> renderer.compositeBottomUp(frame, width, height, width + 50, height + 50, shape, 1.0));
        }
    }

    @Test
    void frameBufferPoolReusesArraysAndRespectsCap() {
        FrameBufferPool pool = new FrameBufferPool(1024, 2);
        byte[] a = pool.acquire();
        byte[] b = pool.acquire();
        assertNotNull(a);
        assertNotNull(b);
        assertNull(pool.acquire(), "Pool should return null when exhausted");

        pool.release(a);
        byte[] c = pool.acquire();
        assertSame(a, c, "Pool must recycle released array without reallocation");
    }

    @Test
    void endToEndRealMp4RecordingWithCursorAndTiming(@TempDir Path tempDir) throws Exception {
        GuiRecordConfig cfg = new GuiRecordConfig();
        Optional<String> ffmpegOpt = FfmpegLocator.locateLocal(tempDir, tempDir, cfg);
        assertTrue(ffmpegOpt.isPresent(), "Expected local FFmpeg installation for end-to-end test");
        String ffmpeg = ffmpegOpt.get();

        EncoderProfile encoder = EncoderProbe.selectBestEncoder(ffmpeg, "auto", 18);
        assertNotNull(encoder);

        int width = 320;
        int height = 240;
        int fps = 30;
        Path outMp4 = tempDir.resolve("test_gui_recording.mp4");

        RecordingSession session = new RecordingSession(
                width, height, fps, 24, outMp4, ffmpeg, encoder, 18, true, 1.0, new CursorRenderer()
        );

        long baseTime = System.nanoTime();
        long frameStep = 1_000_000_000L / fps;
        int frameBytes = width * height * 4;

        // Stream 20 frames (with a simulated 150ms FPS dip between frame 10 and 11)
        for (int i = 0; i < 20; i++) {
            session.onGpuReadbackQueued();
            byte[] buf = session.getFramePool().acquire();
            assertNotNull(buf, "Buffer pool should not exhaust with queue capacity 24");
            Arrays.fill(buf, (byte) 0);
            for (int y = 0; y < height; y++) {
                boolean isTopStripe = y >= height - 20;
                for (int x = 0; x < width; x++) {
                    int off = (y * width + x) * 4;
                    buf[off] = 20;
                    buf[off + 1] = isTopStripe ? (byte) 220 : 30;
                    buf[off + 2] = 45;
                    buf[off + 3] = (byte) 255;
                }
            }
            long ts = baseTime + (i * frameStep) + (i >= 11 ? 150_000_000L : 0L);
            int cursorX = 40 + i * 10;
            int cursorY = 60 + i * 4;
            CursorShape shape = (i % 2 == 0) ? CursorShape.ARROW : CursorShape.POINTING_HAND;
            session.submitFrame(buf, cursorX, cursorY, true, shape, ts);
            session.onGpuReadbackFinished();
        }

        session.stopAndAwait(10_000L);
        assertFalse(session.isFailed(), "Recording session must complete without error");
        assertEquals(0L, session.getDroppedFrames(), "Zero frames should be dropped during burst with queue cap 24");
        assertTrue(session.getWrittenFrames() >= 23,
                "CFR pacer should fill the 150ms gap (~4 duplicate frames), wrote: " + session.getWrittenFrames());
        assertTrue(Files.isRegularFile(outMp4), "Output MP4 must exist");
        assertTrue(Files.size(outMp4) > 1024, "Output MP4 must be non-trivial valid video");

        // Decode back frame 0 from the generated MP4 with FFmpeg to verify vertical orientation & baked cursor
        ProcessBuilder pb = new ProcessBuilder(
                ffmpeg, "-hide_banner", "-loglevel", "error",
                "-i", outMp4.toAbsolutePath().toString(),
                "-frames:v", "1",
                "-f", "rawvideo", "-pix_fmt", "rgba", "pipe:1"
        );
        Process proc = pb.start();
        byte[] decoded;
        try (InputStream in = proc.getInputStream()) {
            decoded = in.readAllBytes();
        }
        assertTrue(proc.waitFor(5, TimeUnit.SECONDS));
        assertEquals(0, proc.exitValue(), "FFmpeg must cleanly decode generated MP4");
        assertEquals(frameBytes, decoded.length, "Decoded frame size must match 320x240 RGBA");

        // Verify vflip worked: top-down row y=5 should have the bright green stripe
        int topStripeOff = (5 * width + 10) * 4;
        int topG = decoded[topStripeOff + 1] & 0xFF;
        assertTrue(topG > 160, "Expected green top stripe at top of decoded MP4 (vflip check), got G=" + topG);

        // Verify cursor was rendered near top-down (40, 60) in frame 0
        boolean foundCursorInMp4 = false;
        for (int y = 58; y < 82; y++) {
            for (int x = 38; x < 56; x++) {
                int off = (y * width + x) * 4;
                int r = decoded[off] & 0xFF;
                int g = decoded[off + 1] & 0xFF;
                int b = decoded[off + 2] & 0xFF;
                if (r > 200 && g > 200 && b > 200) {
                    foundCursorInMp4 = true;
                    break;
                }
            }
        }
        assertTrue(foundCursorInMp4, "Cursor must be visibly baked into the encoded MP4 video at (40, 60)");

        // Verify 0-frame session never spawns FFmpeg and leaves no file behind
        Path emptyMp4 = tempDir.resolve("empty_gui.mp4");
        RecordingSession emptySession = new RecordingSession(
                width, height, fps, 8, emptyMp4, ffmpeg, encoder, 18, true, 1.0, new CursorRenderer()
        );
        emptySession.stopAndAwait(5_000L);
        assertFalse(Files.exists(emptyMp4), "0-frame recording must not create an empty MP4 file");
    }
}
