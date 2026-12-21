package org.example.device;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Thin wrapper around the Android SDK's adb and emulator binaries. Arguments are passed as a list, never through a shell. */
final class Adb {
    record Result(int exit, String out) {
        boolean ok() {
            return exit == 0;
        }
    }

    private final Path adb;
    private final Path emulator;

    private Adb(Path adb, Path emulator) {
        this.adb = adb;
        this.emulator = emulator;
    }

    /** Finds the SDK from ANDROID_HOME / ANDROID_SDK_ROOT or the usual install folders. */
    static Optional<Adb> locate() {
        List<Path> roots = new ArrayList<>();
        for (String v : new String[]{"ANDROID_HOME", "ANDROID_SDK_ROOT"}) {
            String p = System.getenv(v);
            if (p != null && !p.isBlank()) roots.add(Path.of(p));
        }
        String home = System.getProperty("user.home");
        roots.add(Path.of(home, "Library", "Android", "sdk"));
        roots.add(Path.of(home, "Android", "Sdk"));
        for (Path r : roots) {
            Path adb = r.resolve("platform-tools").resolve("adb");
            if (Files.isExecutable(adb)) return Optional.of(new Adb(adb, r.resolve("emulator").resolve("emulator")));
        }
        return Optional.empty();
    }

    boolean hasEmulator() {
        return Files.isExecutable(emulator);
    }

    Path emulatorBinary() {
        return emulator;
    }

    Result run(String serial, int timeoutSec, String... args) {
        try {
            Process p = start(serial, args, true);
            CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> read(p));
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Result(-1, "timed out after " + timeoutSec + "s");
            }
            return new Result(p.exitValue(), new String(out.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new Result(-1, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Raw stdout, for screenshots (exec-out screencap -p). Returns null on failure. */
    byte[] bytes(String serial, int timeoutSec, String... args) {
        try {
            Process p = start(serial, args, false);
            CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> read(p));
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 ? out.get(5, TimeUnit.SECONDS) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Starts a long-running process (the emulator) with output discarded. */
    Process startDetached(List<String> command) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }

    private Process start(String serial, String[] args, boolean mergeErr) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(adb.toString());
        if (serial != null) {
            cmd.add("-s");
            cmd.add(serial);
        }
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(mergeErr);
        if (!mergeErr) pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        return pb.start();
    }

    private static byte[] read(Process p) {
        try {
            return p.getInputStream().readAllBytes();
        } catch (IOException e) {
            return new byte[0];
        }
    }
}
