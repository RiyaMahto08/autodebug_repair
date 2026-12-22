package com.autodebug.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Shared utility for locating Maven ({@code mvn}/{@code mvn.cmd}) and {@code javac}
 * executables reliably across Windows and Unix-like environments.
 */
public final class MavenLocator {

    private static final Logger log = LoggerFactory.getLogger(MavenLocator.class);

    private MavenLocator() {
    }

    /**
     * Returns the first working Maven command/executable path, or {@code null} if unavailable.
     */
    public static String findMvnCommand() {
        boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
        List<String> candidates = new ArrayList<>();

        String mavenHome = System.getenv("MAVEN_HOME");
        if (mavenHome == null || mavenHome.isBlank()) {
            mavenHome = System.getenv("M2_HOME");
        }
        if (mavenHome != null && !mavenHome.isBlank()) {
            String binExe = isWin ? "mvn.cmd" : "mvn";
            Path homeBin = Paths.get(mavenHome.trim(), "bin", binExe);
            if (Files.isRegularFile(homeBin)) {
                candidates.add(homeBin.toAbsolutePath().toString());
            }
        }

        if (isWin) {
            candidates.add("mvn.cmd");
            candidates.add("mvn");
            String userHome = System.getProperty("user.home", "");
            Path fallback = Paths.get(userHome, "Downloads", "apache-maven-3.10.0-bin",
                    "apache-maven-3.10.0", "bin", "mvn.cmd");
            if (Files.isRegularFile(fallback)) {
                candidates.add(fallback.toAbsolutePath().toString());
            }
        } else {
            candidates.add("mvn");
        }

        for (String cmd : candidates) {
            try {
                Process p = new ProcessBuilder(cmd, "--version")
                        .redirectErrorStream(true)
                        .start();
                boolean finished = p.waitFor(10, TimeUnit.SECONDS);
                if (!finished) {
                    p.destroyForcibly();
                    continue;
                }
                if (p.exitValue() == 0) {
                    log.debug("MavenLocator: selected '{}'", cmd);
                    return cmd;
                }
            } catch (Exception ignored) {
                // try next candidate
            }
        }
        return null;
    }

    /**
     * Returns the path to {@code javac} from {@code java.home} if executable, else {@code "javac"}.
     */
    public static String findJavacCommand() {
        String javaHome = System.getProperty("java.home");
        if (javaHome != null) {
            boolean isWin = System.getProperty("os.name", "").toLowerCase().contains("win");
            String exe = isWin ? "javac.exe" : "javac";
            Path javacPath = Paths.get(javaHome, "bin", exe);
            if (Files.isExecutable(javacPath)) {
                return javacPath.toAbsolutePath().toString();
            }
        }
        return "javac";
    }
}
