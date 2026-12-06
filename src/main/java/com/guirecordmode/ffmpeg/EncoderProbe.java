package com.guirecordmode.ffmpeg;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Probes FFmpeg with a real single-frame encode test to select the fastest
 * verified hardware or software H.264 encoder available on the host system.
 */
public final class EncoderProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");
    private static final int PROBE_W = 256;
    private static final int PROBE_H = 256;

    private EncoderProbe() {
    }

    public static EncoderProfile selectBestEncoder(String ffmpegExecutable, String preference, int qualityCrf) {
        Set<String> availableEncoders = queryAvailableEncoders(ffmpegExecutable);
        List<EncoderProfile> candidates = EncoderProfile.orderedCandidates(preference);

        byte[] testFrame = new byte[PROBE_W * PROBE_H * 4];
        for (EncoderProfile candidate : candidates) {
            if (!availableEncoders.isEmpty() && !availableEncoders.contains(candidate.getCodecName())) {
                continue;
            }
            if (probeSingleFrame(ffmpegExecutable, candidate, qualityCrf, testFrame)) {
                LOGGER.info("[GuiRecordMode] Selected verified H.264 encoder: {} ({})",
                        candidate.name(), candidate.getCodecName());
                return candidate;
            }
        }
        LOGGER.warn("[GuiRecordMode] No probed encoder succeeded, defaulting to libx264");
        return EncoderProfile.X264;
    }

    private static Set<String> queryAvailableEncoders(String ffmpegExecutable) {
        Set<String> encoders = new HashSet<>();
        ProcessBuilder pb = new ProcessBuilder(ffmpegExecutable, "-hide_banner", "-encoders");
        pb.redirectErrorStream(true);
        try {
            Process proc = pb.start();
            String output = readAllText(proc.getInputStream());
            if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return encoders;
            }
            for (String line : output.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.startsWith("V") && trimmed.length() > 7) {
                    String[] parts = trimmed.split("\\s+");
                    if (parts.length >= 2) {
                        encoders.add(parts[1]);
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.debug("[GuiRecordMode] Could not list FFmpeg encoders", e);
        }
        return encoders;
    }

    static boolean probeSingleFrame(String ffmpegExecutable, EncoderProfile profile, int qualityCrf, byte[] probeFrame) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegExecutable);
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-f");
        cmd.add("rawvideo");
        cmd.add("-pix_fmt");
        cmd.add("rgba");
        cmd.add("-video_size");
        cmd.add(PROBE_W + "x" + PROBE_H);
        cmd.add("-framerate");
        cmd.add("60");
        cmd.add("-i");
        cmd.add("pipe:0");
        cmd.add("-frames:v");
        cmd.add("1");
        cmd.addAll(profile.buildCodecArgs(qualityCrf));
        cmd.add("-f");
        cmd.add("null");
        cmd.add("-");

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process proc = null;
        try {
            proc = pb.start();
            Process finalProc = proc;
            Thread drain = new Thread(() -> {
                try (InputStream in = finalProc.getInputStream()) {
                    in.readAllBytes();
                } catch (IOException ignored) {
                }
            }, "GuiRecordMode-ProbeDrain");
            drain.setDaemon(true);
            drain.start();

            try (OutputStream stdin = proc.getOutputStream()) {
                stdin.write(probeFrame);
                stdin.flush();
            } catch (IOException ignored) {
                // FFmpeg may exit early if hardware encoder is unavailable
            }

            boolean finished = proc.waitFor(5, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return false;
            }
            drain.join(500);
            return proc.exitValue() == 0;
        } catch (Exception e) {
            if (proc != null) {
                proc.destroyForcibly();
            }
            return false;
        }
    }

    private static String readAllText(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
