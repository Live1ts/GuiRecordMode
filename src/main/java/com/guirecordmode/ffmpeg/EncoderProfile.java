package com.guirecordmode.ffmpeg;

import java.util.ArrayList;
import java.util.List;

/**
 * Defines optimized H.264 MP4 encoder profiles ordered from fastest hardware-accelerated
 * encoders down to universal software fallback encoders.
 */
public enum EncoderProfile {
    NVENC("nvenc", "h264_nvenc", true),
    NVENC_COMPAT("nvenc_compat", "h264_nvenc", true),
    AMF("amf", "h264_amf", true),
    QSV("qsv", "h264_qsv", true),
    VIDEOTOOLBOX("videotoolbox", "h264_videotoolbox", true),
    X264("x264", "libx264", false),
    MEDIA_FOUNDATION("mf", "h264_mf", true),
    OPENH264("openh264", "libopenh264", false);

    private final String configKey;
    private final String codecName;
    private final boolean hardware;

    EncoderProfile(String configKey, String codecName, boolean hardware) {
        this.configKey = configKey;
        this.codecName = codecName;
        this.hardware = hardware;
    }

    public String getConfigKey() {
        return configKey;
    }

    public String getCodecName() {
        return codecName;
    }

    public boolean isHardware() {
        return hardware;
    }

    /**
     * Builds the encoder-specific FFmpeg output arguments for the given quality (CRF/CQ).
     */
    public List<String> buildCodecArgs(int qualityCrf) {
        int q = Math.max(10, Math.min(40, qualityCrf));
        List<String> args = new ArrayList<>();
        switch (this) {
            case NVENC -> {
                args.add("-c:v");
                args.add("h264_nvenc");
                args.add("-preset");
                args.add("p4");
                args.add("-rc");
                args.add("vbr");
                args.add("-cq");
                args.add(Integer.toString(q));
                args.add("-b:v");
                args.add("0");
            }
            case NVENC_COMPAT -> {
                args.add("-c:v");
                args.add("h264_nvenc");
                args.add("-preset");
                args.add("fast");
                args.add("-cq");
                args.add(Integer.toString(q));
            }
            case AMF -> {
                args.add("-c:v");
                args.add("h264_amf");
                args.add("-usage");
                args.add("transcoding");
                args.add("-quality");
                args.add("speed");
                args.add("-rc");
                args.add("cqp");
                args.add("-qp_i");
                args.add(Integer.toString(q));
                args.add("-qp_p");
                args.add(Integer.toString(q));
            }
            case QSV -> {
                args.add("-c:v");
                args.add("h264_qsv");
                args.add("-preset");
                args.add("veryfast");
                args.add("-global_quality");
                args.add(Integer.toString(q));
            }
            case VIDEOTOOLBOX -> {
                // VideoToolbox quality: 1 (worst) .. 100 (best)
                int vtQuality = Math.max(30, Math.min(90, 100 - q * 2));
                args.add("-c:v");
                args.add("h264_videotoolbox");
                args.add("-q:v");
                args.add(Integer.toString(vtQuality));
            }
            case X264 -> {
                args.add("-c:v");
                args.add("libx264");
                args.add("-preset");
                args.add("ultrafast");
                args.add("-crf");
                args.add(Integer.toString(q));
                args.add("-threads");
                args.add("0");
            }
            case MEDIA_FOUNDATION -> {
                args.add("-c:v");
                args.add("h264_mf");
                args.add("-b:v");
                args.add("12000k");
            }
            case OPENH264 -> {
                args.add("-c:v");
                args.add("libopenh264");
                args.add("-b:v");
                args.add("12000k");
            }
        }
        args.add("-pix_fmt");
        args.add("yuv420p");
        return args;
    }

    /**
     * Returns candidate encoders ordered according to the user's preference and platform.
     */
    public static List<EncoderProfile> orderedCandidates(String preference) {
        String pref = preference == null ? "auto" : preference.trim().toLowerCase();
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean isWindows = os.contains("win");
        boolean isMac = os.contains("mac");

        List<EncoderProfile> result = new ArrayList<>();
        if (!pref.equals("auto") && !pref.isEmpty()) {
            for (EncoderProfile profile : values()) {
                if (profile.configKey.equals(pref) || profile.codecName.equals(pref)) {
                    result.add(profile);
                }
            }
            if (pref.equals("nvenc") && !result.contains(NVENC_COMPAT)) {
                result.add(NVENC_COMPAT);
            }
        }

        if (isMac) {
            addUnique(result, VIDEOTOOLBOX);
            addUnique(result, X264);
            addUnique(result, OPENH264);
        } else if (isWindows) {
            addUnique(result, NVENC);
            addUnique(result, NVENC_COMPAT);
            addUnique(result, AMF);
            addUnique(result, QSV);
            addUnique(result, X264);
            addUnique(result, MEDIA_FOUNDATION);
            addUnique(result, OPENH264);
        } else {
            addUnique(result, NVENC);
            addUnique(result, NVENC_COMPAT);
            addUnique(result, QSV);
            addUnique(result, X264);
            addUnique(result, OPENH264);
        }
        return result;
    }

    private static void addUnique(List<EncoderProfile> list, EncoderProfile profile) {
        if (!list.contains(profile)) {
            list.add(profile);
        }
    }
}
