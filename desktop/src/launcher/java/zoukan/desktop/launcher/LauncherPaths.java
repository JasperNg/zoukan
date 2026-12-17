package zoukan.desktop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Function;

/**
 * Resolves the {@code app-updates} directory using the exact precedence and safety rules of
 * {@code ZoukanDirs} and {@code DataFolderLocation}.
 */
public final class LauncherPaths {

    public static final String APP_UPDATES_DIR_NAME = "app-updates";
    public static final String POINTER_FILE_NAME = "data-folder.txt";
    public static final String PORTABLE_DIR_NAME = "data";
    public static final String MACOS_PORTABLE_DIR_NAME = "Zoukan-data";
    private static final long MAX_POINTER_BYTES = 4096L;

    private enum Os {
        WINDOWS,
        MACOS,
        LINUX;

        static Os fromOsName(String osName) {
            String lower = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
            if (lower.startsWith("windows")) {
                return WINDOWS;
            }
            if (lower.startsWith("mac")) {
                return MACOS;
            }
            return LINUX;
        }
    }

    private LauncherPaths() {}

    /** Resolves {@code hotUpdatesDir} from the live JVM system properties and environment. */
    public static Path resolveHotUpdatesDir() {
        String appPath = nonBlank(System.getProperty("jpackage.app-path"));
        if (appPath == null) {
            appPath = ProcessHandle.current().info().command().orElse(null);
        }
        return resolveHotUpdatesDir(
            System.getProperty("os.name"),
            System.getProperty("zoukan.hotUpdateDir"),
            System.getProperty("zoukan.dataDir"),
            System::getenv,
            System.getProperty("user.home"),
            "true".equals(System.getProperty("zoukan.packaged")),
            appPath
        );
    }

    /**
     * Resolves the app's data folder (where {@code zoukan.lock} lives), or {@code null} when
     * {@code -Dzoukan.hotUpdateDir} is set without a data-folder override (isolated tests).
     */
    public static Path resolveDataDir() {
        String dataDirProp = System.getProperty("zoukan.dataDir");
        String hotOverride = nonBlank(System.getProperty("zoukan.hotUpdateDir"));
        String envDataDir = System.getenv("ZOUKAN_DATA_DIR");
        if (hotOverride != null && nonBlank(dataDirProp) == null && nonBlank(envDataDir) == null) {
            return null;
        }
        String appPath = nonBlank(System.getProperty("jpackage.app-path"));
        if (appPath == null) {
            appPath = ProcessHandle.current().info().command().orElse(null);
        }
        return resolveDataDir(
            System.getProperty("os.name"),
            dataDirProp,
            System::getenv,
            System.getProperty("user.home"),
            "true".equals(System.getProperty("zoukan.packaged")),
            appPath
        );
    }

    static Path resolveDataDir(
        String osName,
        String dataDirProp,
        Function<String, String> env,
        String home,
        boolean packaged,
        String appPath
    ) {
        String dataOverride = nonBlank(dataDirProp);
        if (dataOverride == null && env != null) {
            dataOverride = nonBlank(env.apply("ZOUKAN_DATA_DIR"));
        }
        if (dataOverride != null) {
            return Path.of(dataOverride).toAbsolutePath().normalize();
        }

        Path portableDir = portableFolder(osName, packaged, appPath);
        if (portableDir != null && Files.isDirectory(portableDir, LinkOption.NOFOLLOW_LINKS)
            && LauncherCrypto.isSafeDirectory(portableDir)) {
            return portableDir.toAbsolutePath().normalize();
        }

        Path defaultRoot = platformDefaultRoot(osName, env, home);
        Path configured = readConfiguredDataDir(defaultRoot, Os.fromOsName(osName) == Os.WINDOWS);
        if (configured != null) {
            return configured;
        }

        return defaultRoot.toAbsolutePath().normalize();
    }

    /**
     * Resolves {@code hotUpdatesDir} with explicit inputs:
     * <ol>
     *   <li>{@code hotUpdateDirProp} ({@code -Dzoukan.hotUpdateDir}) directly</li>
     *   <li>{@code dataDirProp} ({@code -Dzoukan.dataDir}) or {@code ZOUKAN_DATA_DIR} + {@code /app-updates}</li>
     *   <li>Portable folder beside the packaged app when it exists as a real directory + {@code /app-updates}</li>
     *   <li>Configured folder from {@code data-folder.txt} in platform default root + {@code /app-updates}</li>
     *   <li>Platform default local updates directory</li>
     * </ol>
     */
    public static Path resolveHotUpdatesDir(
        String osName,
        String hotUpdateDirProp,
        String dataDirProp,
        Function<String, String> env,
        String home,
        boolean packaged,
        String appPath
    ) {
        String directOverride = nonBlank(hotUpdateDirProp);
        if (directOverride != null) {
            return Path.of(directOverride).toAbsolutePath().normalize();
        }

        String dataOverride = nonBlank(dataDirProp);
        if (dataOverride == null && env != null) {
            dataOverride = nonBlank(env.apply("ZOUKAN_DATA_DIR"));
        }
        if (dataOverride != null) {
            return Path.of(dataOverride).toAbsolutePath().normalize().resolve(APP_UPDATES_DIR_NAME);
        }

        Path portableDir = portableFolder(osName, packaged, appPath);
        if (portableDir != null && Files.isDirectory(portableDir, LinkOption.NOFOLLOW_LINKS)
            && LauncherCrypto.isSafeDirectory(portableDir)) {
            return portableDir.toAbsolutePath().normalize().resolve(APP_UPDATES_DIR_NAME);
        }

        Path defaultRoot = platformDefaultRoot(osName, env, home);
        Path configured = readConfiguredDataDir(defaultRoot, Os.fromOsName(osName) == Os.WINDOWS);
        if (configured != null) {
            return configured.resolve(APP_UPDATES_DIR_NAME);
        }

        return platformDefaultLocalUpdatesDir(osName, env, home);
    }

    /** Returns the platform default root where {@code data-folder.txt} is stored. */
    public static Path platformDefaultRoot(String osName, Function<String, String> env, String home) {
        String safeHome = home == null ? "" : home;
        return switch (Os.fromOsName(osName)) {
            case WINDOWS -> {
                String appData = env == null ? null : nonBlank(env.apply("APPDATA"));
                Path base = appData != null ? Path.of(appData) : Path.of(safeHome, "AppData", "Roaming");
                yield base.resolve("Zoukan");
            }
            case MACOS -> Path.of(safeHome, "Library", "Application Support", "Zoukan");
            case LINUX -> {
                String xdg = env == null ? null : nonBlank(env.apply("XDG_DATA_HOME"));
                Path base = xdg != null ? Path.of(xdg) : Path.of(safeHome, ".local", "share");
                yield base.resolve("zoukan");
            }
        };
    }

    /** Returns the platform default local {@code app-updates} directory. */
    public static Path platformDefaultLocalUpdatesDir(String osName, Function<String, String> env, String home) {
        String safeHome = home == null ? "" : home;
        return switch (Os.fromOsName(osName)) {
            case WINDOWS -> {
                String localAppData = env == null ? null : nonBlank(env.apply("LOCALAPPDATA"));
                Path base = localAppData != null
                    ? Path.of(localAppData)
                    : Path.of(safeHome, "AppData", "Local");
                yield base.resolve("Zoukan-local").resolve(APP_UPDATES_DIR_NAME);
            }
            case MACOS -> Path.of(safeHome, "Library", "Application Support", "Zoukan", APP_UPDATES_DIR_NAME);
            case LINUX -> {
                String xdg = env == null ? null : nonBlank(env.apply("XDG_DATA_HOME"));
                Path base = xdg != null ? Path.of(xdg) : Path.of(safeHome, ".local", "share");
                yield base.resolve("zoukan").resolve(APP_UPDATES_DIR_NAME);
            }
        };
    }

    /** Resolves the portable data folder beside the packaged app, or {@code null} when unpackaged. */
    public static Path portableFolder(String osName, boolean packaged, String appPath) {
        if (!packaged || appPath == null || appPath.isBlank()) {
            return null;
        }
        Path exe = Path.of(appPath).toAbsolutePath();
        return switch (Os.fromOsName(osName)) {
            case WINDOWS -> {
                Path parent = exe.getParent();
                yield parent != null ? parent.resolve(PORTABLE_DIR_NAME) : null;
            }
            case MACOS -> {
                Path cur = exe;
                while (cur != null) {
                    Path fileName = cur.getFileName();
                    if (fileName != null && fileName.toString().endsWith(".app")) {
                        Path bundleParent = cur.getParent();
                        yield bundleParent != null ? bundleParent.resolve(MACOS_PORTABLE_DIR_NAME) : null;
                    }
                    cur = cur.getParent();
                }
                yield null;
            }
            case LINUX -> {
                Path parent = exe.getParent();
                if (parent == null) {
                    yield null;
                }
                Path parentName = parent.getFileName();
                if (parentName != null && "bin".equals(parentName.toString())) {
                    parent = parent.getParent();
                }
                yield parent != null ? parent.resolve(PORTABLE_DIR_NAME) : null;
            }
        };
    }

    /** Reads and validates {@code data-folder.txt} inside {@code defaultRoot}, returning {@code null} if invalid. */
    public static Path readConfiguredDataDir(Path defaultRoot) {
        return readConfiguredDataDir(defaultRoot, Os.fromOsName(System.getProperty("os.name")) == Os.WINDOWS);
    }

    private static Path readConfiguredDataDir(Path defaultRoot, boolean isWindows) {
        if (defaultRoot == null) {
            return null;
        }
        Path pointer = defaultRoot.resolve(POINTER_FILE_NAME);
        try {
            if (!Files.exists(pointer, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (!LauncherCrypto.isSafeDirectory(defaultRoot) || !LauncherCrypto.isSafeRegularFile(pointer)) {
                return null;
            }
            if (Files.size(pointer) > MAX_POINTER_BYTES) {
                return null;
            }
            String raw = Files.readString(pointer, StandardCharsets.UTF_8);
            if (raw.startsWith("\uFEFF")) {
                raw = raw.substring(1);
            }
            if (raw.indexOf('\u0000') >= 0) {
                return null;
            }
            raw = raw.strip();
            if (raw.isEmpty()) {
                return null;
            }
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == '\r' || c == '\n') {
                    return null;
                }
            }
            Path candidate = Path.of(raw);
            if (!candidate.isAbsolute()) {
                return null;
            }
            Path normalized = candidate.toAbsolutePath().normalize();
            if (samePath(normalized, defaultRoot, isWindows)) {
                return null;
            }
            return normalized;
        } catch (IOException | InvalidPathException | SecurityException e) {
            return null;
        }
    }

    private static boolean samePath(Path a, Path b, boolean caseInsensitive) {
        String pa = canonicalOrNormalized(a);
        String pb = canonicalOrNormalized(b);
        return caseInsensitive ? pa.equalsIgnoreCase(pb) : pa.equals(pb);
    }

    private static String canonicalOrNormalized(Path path) {
        Path abs = path.toAbsolutePath().normalize();
        if (Files.exists(abs)) {
            try {
                return abs.toRealPath().toString();
            } catch (IOException | SecurityException ignored) {
                return abs.toString();
            }
        }
        return abs.toString();
    }

    private static String nonBlank(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }
}
