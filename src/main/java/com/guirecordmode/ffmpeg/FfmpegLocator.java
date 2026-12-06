package com.guirecordmode.ffmpeg;

import com.guirecordmode.config.GuiRecordConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Locates a working FFmpeg executable across user config, local cache, system PATH,
 * game directory, and common platform installation paths. Can optionally download a
 * standalone static FFmpeg build on Windows when no local installation is found.
 */
public final class FfmpegLocator {
    private static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");
    private static final String WINDOWS_FFMPEG_ZIP_URL =
            "https://www.gyan.dev/ffmpeg/builds/ffmpeg-release-essentials.zip";

    private FfmpegLocator() {
    }

    public static Optional<String> locateOrDownload(Path gameDirectory, Path configDirectory, GuiRecordConfig config) {
        Optional<String> found = locateLocal(gameDirectory, configDirectory, config);
        if (found.isPresent()) {
            return found;
        }

        if (config != null && config.autoDownloadFfmpeg && isWindows()) {
            Path targetBinary = configDirectory.resolve("guirecordmode").resolve("bin").resolve("ffmpeg.exe");
            LOGGER.info("[GuiRecordMode] FFmpeg not found locally. Downloading standalone FFmpeg to {} ...", targetBinary);
            if (downloadWindowsFfmpeg(targetBinary) && verifyExecutable(targetBinary.toString())) {
                LOGGER.info("[GuiRecordMode] Downloaded standalone FFmpeg successfully.");
                return Optional.of(targetBinary.toString());
            }
        }
        return Optional.empty();
    }

    public static Optional<String> locateLocal(Path gameDirectory, Path configDirectory, GuiRecordConfig config) {
        boolean win = isWindows();
        String exeName = win ? "ffmpeg.exe" : "ffmpeg";

        List<String> candidates = new ArrayList<>();

        // 1. User-specified config path
        if (config != null && config.ffmpegPath != null && !config.ffmpegPath.isBlank()) {
            candidates.add(config.ffmpegPath.trim());
        }

        // 2. Mod's own cached FFmpeg directory
        if (configDirectory != null) {
            candidates.add(configDirectory.resolve("guirecordmode").resolve("bin").resolve(exeName).toString());
            candidates.add(configDirectory.resolve("guirecordmode").resolve(exeName).toString());
        }

        // 3. System PATH
        candidates.add("ffmpeg");
        if (win) {
            candidates.add("ffmpeg.exe");
        }

        // 4. Minecraft instance directory conventions
        if (gameDirectory != null) {
            candidates.add(gameDirectory.resolve("ffmpeg").resolve("bin").resolve(exeName).toString());
            candidates.add(gameDirectory.resolve("ffmpeg").resolve(exeName).toString());
            candidates.add(gameDirectory.resolve(exeName).toString());
            candidates.add(gameDirectory.resolve("flashback").resolve("ffmpeg").resolve("bin").resolve(exeName).toString());
            candidates.add(gameDirectory.resolve("flashback").resolve(exeName).toString());
        }

        // 5. Common OS installation locations
        if (win) {
            candidates.add("C:\\ffmpeg\\bin\\ffmpeg.exe");
            candidates.add("C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe");
            String userHome = System.getProperty("user.home", "");
            if (!userHome.isEmpty()) {
                candidates.add(Path.of(userHome, "scoop", "shims", "ffmpeg.exe").toString());
            }
            candidates.add("C:\\ProgramData\\chocolatey\\bin\\ffmpeg.exe");
            discoverWingetFfmpeg(candidates);
        } else {
            candidates.add("/opt/homebrew/bin/ffmpeg");
            candidates.add("/usr/local/bin/ffmpeg");
            candidates.add("/usr/bin/ffmpeg");
        }

        for (String candidate : candidates) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            if (!candidate.equals("ffmpeg") && !candidate.equals("ffmpeg.exe")) {
                Path p = Path.of(candidate);
                if (!Files.isRegularFile(p)) {
                    continue;
                }
            }
            if (verifyExecutable(candidate)) {
                LOGGER.info("[GuiRecordMode] Found FFmpeg at: {}", candidate);
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static void discoverWingetFfmpeg(List<String> candidates) {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || localAppData.isBlank()) {
            return;
        }
        Path packagesDir = Path.of(localAppData, "Microsoft", "WinGet", "Packages");
        if (!Files.isDirectory(packagesDir)) {
            return;
        }
        try (Stream<Path> dirs = Files.list(packagesDir)) {
            dirs.filter(p -> p.getFileName().toString().toLowerCase().contains("ffmpeg"))
                    .forEach(pkgDir -> {
                        try (Stream<Path> walk = Files.walk(pkgDir, 4)) {
                            walk.filter(f -> Files.isRegularFile(f)
                                            && f.getFileName().toString().equalsIgnoreCase("ffmpeg.exe"))
                                    .findFirst()
                                    .ifPresent(found -> candidates.add(found.toString()));
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    public static boolean verifyExecutable(String executable) {
        ProcessBuilder pb = new ProcessBuilder(executable, "-version");
        pb.redirectErrorStream(true);
        Process proc = null;
        try {
            proc = pb.start();
            try (InputStream in = proc.getInputStream()) {
                in.readAllBytes();
            }
            if (!proc.waitFor(4, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return false;
            }
            return proc.exitValue() == 0;
        } catch (Exception e) {
            if (proc != null) {
                proc.destroyForcibly();
            }
            return false;
        }
    }

    private static boolean downloadWindowsFfmpeg(Path destinationExe) {
        Path parent = destinationExe.getParent();
        Path tempZip = null;
        Path tempExe = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            tempZip = Files.createTempFile(parent, "ffmpeg-dl-", ".zip");
            tempExe = parent.resolve("ffmpeg.exe.tmp");

            HttpClient client = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(15))
                    .build();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(WINDOWS_FFMPEG_ZIP_URL))
                    .timeout(Duration.ofMinutes(4))
                    .header("User-Agent", "GuiRecordMode-MinecraftMod/1.0")
                    .GET()
                    .build();

            HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(tempZip));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn("[GuiRecordMode] Failed to download FFmpeg: HTTP {}", response.statusCode());
                return false;
            }

            boolean extracted = false;
            try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(tempZip))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.isDirectory() && entry.getName().toLowerCase().endsWith("/bin/ffmpeg.exe")) {
                        try (OutputStream out = Files.newOutputStream(tempExe)) {
                            zis.transferTo(out);
                        }
                        extracted = true;
                        break;
                    }
                }
            }
            if (!extracted) {
                LOGGER.warn("[GuiRecordMode] Downloaded FFmpeg archive did not contain bin/ffmpeg.exe");
                return false;
            }
            Files.move(tempExe, destinationExe, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception e) {
            LOGGER.warn("[GuiRecordMode] Auto-download of FFmpeg failed: {}", e.getMessage());
            return false;
        } finally {
            try {
                if (tempZip != null) Files.deleteIfExists(tempZip);
            } catch (IOException ignored) {
            }
            try {
                if (tempExe != null) Files.deleteIfExists(tempExe);
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
