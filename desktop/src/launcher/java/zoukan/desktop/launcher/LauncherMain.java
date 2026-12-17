package zoukan.desktop.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Pure-Java split bootstrapper for Zoukan desktop.
 *
 * <p>Selects between a pending/trial hot-updated version, an active hot-updated version, a
 * rollback previous version, and the bundled baseline; verifies the Ed25519 manifest signature
 * and every JAR's SHA-256 on disk before loading any class; and launches {@code mainClass} in an
 * isolated {@link URLClassLoader}.
 */
public final class LauncherMain {

    public static final int MAX_TRIAL_FAILURES = 2;
    public static final long MAX_MANIFEST_BYTES = 4L * 1024L * 1024L;
    public static final String EXPECTED_MAIN_CLASS = "zoukan.desktop.MainKt";
    private static final long WAIT_PID_TIMEOUT_SECONDS = 10L;

    public static final String PROP_HOT_UPDATE_DIR = "zoukan.hotUpdate.dir";
    public static final String PROP_ACTIVE_VERSION = "zoukan.hotUpdate.activeVersion";
    public static final String PROP_BUNDLED_VERSION = "zoukan.hotUpdate.bundledVersion";
    public static final String PROP_HOST_VERSION = "zoukan.hotUpdate.hostVersion";
    public static final String PROP_TRIAL_VERSION = "zoukan.hotUpdate.trialVersion";

    private static final String RESOURCE_PROPERTIES = "/zoukan-launcher.properties";
    private static final String RESOURCE_RELEASE_KEY = "/zoukan-release-key.pem";

    public record Config(
        String bundledVersionRaw,
        LauncherVersion bundledVersion,
        int hostVersion,
        String platform,
        String mainClass,
        String publicKeyPem,
        Path hotUpdatesDir,
        Path bundledDir
    ) {
        public Config {
            if (bundledVersionRaw == null || bundledVersion == null) {
                throw new IllegalArgumentException("bundledVersion is required");
            }
            if (hostVersion < 1) {
                throw new IllegalArgumentException("hostVersion must be >= 1");
            }
            if (platform == null || platform.isBlank()) {
                throw new IllegalArgumentException("platform is required");
            }
            if (mainClass == null || mainClass.isBlank()) {
                throw new IllegalArgumentException("mainClass is required");
            }
            if (hotUpdatesDir == null) {
                throw new IllegalArgumentException("hotUpdatesDir is required");
            }
        }
    }

    public record LaunchPlan(
        String version,
        boolean isTrial,
        boolean isBundled,
        List<Path> jarPaths,
        String mainClass
    ) {}

    public record WaitPidArgs(long waitPid, String[] remainingArgs) {}

    private LauncherMain() {}

    public static void main(String[] args) throws Throwable {
        WaitPidArgs parsed = parseWaitPid(args);
        if (parsed.waitPid() > 0 && parsed.waitPid() != ProcessHandle.current().pid()) {
            waitForPidExit(parsed.waitPid());
        }
        Config config = loadConfig();
        launch(config, parsed.remainingArgs());
    }

    private static final Set<String> NON_UI_CLI_COMMANDS = Set.of(
        "version", "--version",
        "selftest",
        "status",
        "backup",
        "library",
        "browser",
        "convert",
        "help", "--help", "-h"
    );

    /** Returns {@code true} when {@code remainingArgs} does not invoke a known CLI utility subcommand. */
    static boolean isUiInvocation(String[] remainingArgs) {
        return remainingArgs == null || remainingArgs.length == 0 || !NON_UI_CLI_COMMANDS.contains(remainingArgs[0]);
    }

    private static boolean isAnotherInstanceRunning() {
        Path dataDir = LauncherPaths.resolveDataDir();
        if (dataDir == null || !LauncherCrypto.isSafeDirectory(dataDir)) {
            return false;
        }
        Path lockPath = dataDir.resolve("zoukan.lock");
        if (!LauncherCrypto.isSafeRegularFile(lockPath)) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            try (FileLock lock = channel.tryLock()) {
                return lock == null;
            }
        } catch (OverlappingFileLockException e) {
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /** Parses and strips {@code --wait-pid <pid>} (or {@code --wait-pid=<pid>}) from {@code args}. */
    public static WaitPidArgs parseWaitPid(String[] args) {
        if (args == null || args.length == 0) {
            return new WaitPidArgs(-1L, new String[0]);
        }
        List<String> remaining = new ArrayList<>(args.length);
        long waitPid = -1L;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--wait-pid".equals(arg)) {
                if (i + 1 < args.length) {
                    long candidate = parsePositiveLong(args[++i]);
                    if (candidate > 0) {
                        waitPid = candidate;
                    }
                }
            } else if (arg != null && arg.startsWith("--wait-pid=")) {
                long candidate = parsePositiveLong(arg.substring("--wait-pid=".length()));
                if (candidate > 0) {
                    waitPid = candidate;
                }
            } else {
                remaining.add(arg);
            }
        }
        return new WaitPidArgs(waitPid, remaining.toArray(String[]::new));
    }

    private static long parsePositiveLong(String text) {
        try {
            long value = Long.parseLong(text.trim());
            return value > 0 ? value : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void waitForPidExit(long pid) {
        ProcessHandle.of(pid).ifPresent(process -> {
            try {
                process.onExit().get(WAIT_PID_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // Proceed after timeout or interruption
            }
        });
    }

    /** Loads launcher configuration from embedded JAR resources (or test property fallbacks if absent). */
    public static Config loadConfig() throws IOException {
        Properties props = new Properties();
        boolean hasEmbeddedProps = false;
        try (InputStream in = LauncherMain.class.getResourceAsStream(RESOURCE_PROPERTIES)) {
            if (in != null) {
                props.load(in);
                hasEmbeddedProps = true;
            }
        }

        String bundledVersionRaw = hasEmbeddedProps
            ? props.getProperty("bundledVersion")
            : System.getProperty("zoukan.launcher.bundledVersion");
        LauncherVersion bundledVersion = LauncherVersion.parse(bundledVersionRaw);
        if (bundledVersion == null) {
            throw new IllegalStateException("Invalid or missing bundledVersion in launcher properties: " + bundledVersionRaw);
        }

        String hostVersionRaw = hasEmbeddedProps
            ? props.getProperty("hostVersion")
            : System.getProperty("zoukan.launcher.hostVersion", "1");
        int hostVersion;
        try {
            hostVersion = Integer.parseInt(hostVersionRaw == null ? "" : hostVersionRaw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("Invalid hostVersion in launcher properties: " + hostVersionRaw, e);
        }
        if (hostVersion < 1) {
            throw new IllegalStateException("hostVersion must be >= 1, got " + hostVersion);
        }

        String platform = hasEmbeddedProps
            ? props.getProperty("platform")
            : System.getProperty("zoukan.launcher.platform");
        if (platform == null || platform.isBlank()) {
            throw new IllegalStateException("Missing platform in launcher properties");
        }

        String mainClass = hasEmbeddedProps
            ? props.getProperty("mainClass")
            : System.getProperty("zoukan.launcher.mainClass", EXPECTED_MAIN_CLASS);
        if (mainClass == null || mainClass.isBlank()) {
            throw new IllegalStateException("Missing mainClass in launcher properties");
        }

        String publicKeyPem = loadPublicKeyPem(hasEmbeddedProps);
        Path hotUpdatesDir = LauncherPaths.resolveHotUpdatesDir();
        Path bundledDir = resolveBundledDir();

        return new Config(
            bundledVersionRaw.trim(),
            bundledVersion,
            hostVersion,
            platform.trim(),
            mainClass.trim(),
            publicKeyPem,
            hotUpdatesDir,
            bundledDir
        );
    }

    private static String loadPublicKeyPem(boolean hasEmbeddedProps) throws IOException {
        try (InputStream in = LauncherMain.class.getResourceAsStream(RESOURCE_RELEASE_KEY)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        if (!hasEmbeddedProps) {
            String pathProp = System.getProperty("zoukan.launcher.publicKeyFile");
            if (pathProp != null && !pathProp.isBlank()) {
                return Files.readString(Path.of(pathProp), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    /** Locates the bundled jars directory next to the launcher JAR or via {@code -Dzoukan.bundledDir}. */
    public static Path resolveBundledDir() {
        String override = System.getProperty("zoukan.bundledDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        Path launcherJarDir = resolveLauncherJarDir();
        if (launcherJarDir == null) {
            return null;
        }
        Path parentBundled = launcherJarDir.getParent() != null
            ? launcherJarDir.getParent().resolve("bundled")
            : null;
        if (parentBundled != null && Files.isDirectory(parentBundled, LinkOption.NOFOLLOW_LINKS)) {
            return parentBundled;
        }
        return launcherJarDir.resolve("bundled");
    }

    private static Path resolveLauncherJarDir() {
        try {
            var codeSource = LauncherMain.class.getProtectionDomain().getCodeSource();
            if (codeSource == null || codeSource.getLocation() == null) {
                return null;
            }
            Path location = Path.of(codeSource.getLocation().toURI()).toAbsolutePath().normalize();
            if (Files.isRegularFile(location)) {
                return location.getParent();
            }
            return location;
        } catch (URISyntaxException | IllegalArgumentException | SecurityException e) {
            return null;
        }
    }

    /**
     * Executes candidate selection, verification, and classloader launch, rolling back and
     * immediately relaunching if a {@code trialVersion} boot throws synchronously before returning.
     */
    public static void launch(Config config, String[] remainingArgs) throws Throwable {
        boolean allowTrialMutation = isUiInvocation(remainingArgs) && !isAnotherInstanceRunning();
        LaunchPlan plan = prepareLaunch(config, allowTrialMutation);
        try {
            invokePlan(config, plan, remainingArgs);
        } catch (Throwable t) {
            if (!plan.isTrial()) {
                throw t;
            }
            System.err.println(
                "Launcher: trial version " + plan.version()
                    + " failed synchronously on launch, rolling back: " + t
            );
            Path statePath = config.hotUpdatesDir().resolve("state.json");
            LauncherManifest.State current = LauncherManifest.loadState(statePath);
            LauncherManifest.State rolledBack = markTrialFailedAndRestorePrevious(current, plan.version(), config.bundledVersion());
            writeStateBestEffort(statePath, rolledBack);
            LaunchPlan fallback = prepareLaunchWithState(config, false, rolledBack);
            invokePlan(config, fallback, remainingArgs);
        }
    }

    private static void invokePlan(Config config, LaunchPlan plan, String[] remainingArgs) throws Throwable {
        applySystemProperties(config, plan);
        URL[] urls = toJarUrls(plan.jarPaths());
        URLClassLoader appLoader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        Thread currentThread = Thread.currentThread();
        ClassLoader previousTccl = currentThread.getContextClassLoader();
        try {
            currentThread.setContextClassLoader(appLoader);
            Class<?> entryClass = Class.forName(plan.mainClass(), true, appLoader);
            Method mainMethod = entryClass.getMethod("main", String[].class);
            mainMethod.invoke(null, (Object) (remainingArgs == null ? new String[0] : remainingArgs));
        } catch (Throwable t) {
            currentThread.setContextClassLoader(previousTccl);
            if (plan.isTrial()) {
                try {
                    appLoader.close();
                } catch (IOException ignored) {
                    // Best effort before fallback relaunch
                }
            }
            throw t;
        }
    }

    private static void applySystemProperties(Config config, LaunchPlan plan) {
        System.setProperty(PROP_HOT_UPDATE_DIR, config.hotUpdatesDir().toAbsolutePath().normalize().toString());
        System.setProperty(PROP_ACTIVE_VERSION, plan.version());
        System.setProperty(PROP_BUNDLED_VERSION, config.bundledVersionRaw());
        System.setProperty(PROP_HOST_VERSION, Integer.toString(config.hostVersion()));
        if (plan.isTrial()) {
            System.setProperty(PROP_TRIAL_VERSION, plan.version());
        } else {
            System.clearProperty(PROP_TRIAL_VERSION);
        }
    }

    private static URL[] toJarUrls(List<Path> jarPaths) throws MalformedURLException {
        URL[] urls = new URL[jarPaths.size()];
        for (int i = 0; i < jarPaths.size(); i++) {
            urls[i] = jarPaths.get(i).toAbsolutePath().normalize().toUri().toURL();
        }
        return urls;
    }

    /**
     * Applies candidate selection and rollback rules against {@code state.json}, performs fail-closed
     * cryptographic verification, and returns the verified {@link LaunchPlan}.
     */
    public static LaunchPlan prepareLaunch(Config config) {
        return prepareLaunch(config, true);
    }

    /**
     * Applies candidate selection and verification. When {@code allowTrialMutation} is {@code false}
     * (CLI subcommands or a second instance that will signal an already-running UI), {@code state.json}
     * is never mutated and pending/trial versions are not promoted or failed.
     */
    public static LaunchPlan prepareLaunch(Config config, boolean allowTrialMutation) {
        Path hotUpdatesDir = config.hotUpdatesDir();
        Path statePath = hotUpdatesDir.resolve("state.json");
        if (!allowTrialMutation) {
            LauncherManifest.State state = LauncherManifest.loadState(statePath);
            return prepareLaunchWithState(config, false, state);
        }
        Path lockPath = hotUpdatesDir.resolve(".lock");
        if (LauncherCrypto.isSafeDirectory(hotUpdatesDir)
            && (!Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS) || LauncherCrypto.isSafeRegularFile(lockPath))) {
            try (FileChannel channel = FileChannel.open(
                lockPath, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE
            ); FileLock ignored = channel.lock()) {
                LauncherManifest.State state = LauncherManifest.loadState(statePath);
                return prepareLaunchWithState(config, true, state);
            } catch (IOException | OverlappingFileLockException | SecurityException e) {
                // Fall back to unlocked atomic state load/write
            }
        }
        LauncherManifest.State state = LauncherManifest.loadState(statePath);
        return prepareLaunchWithState(config, true, state);
    }

    private static LaunchPlan prepareLaunchWithState(
        Config config,
        boolean allowTrialMutation,
        LauncherManifest.State initialState
    ) {
        Path hotUpdatesDir = config.hotUpdatesDir();
        Path statePath = hotUpdatesDir.resolve("state.json");
        LauncherManifest.State state = initialState;

        if (!allowTrialMutation) {
            if (isEligibleCandidate(state.activeVersion(), state.activeManifestName(), config.bundledVersion(), state.failedVersions())) {
                List<Path> activeJars = tryVerifyVersion(config, state.activeVersion(), state.activeManifestName());
                if (activeJars != null) {
                    return new LaunchPlan(state.activeVersion(), false, false, activeJars, config.mainClass());
                }
            }
            if (isEligibleCandidate(state.previousVersion(), state.previousManifestName(), config.bundledVersion(), state.failedVersions())) {
                List<Path> prevJars = tryVerifyVersion(config, state.previousVersion(), state.previousManifestName());
                if (prevJars != null) {
                    return new LaunchPlan(state.previousVersion(), false, false, prevJars, config.mainClass());
                }
            }
            List<Path> bundledJars = resolveBundledJars(config.bundledDir());
            return new LaunchPlan(config.bundledVersionRaw(), false, true, bundledJars, config.mainClass());
        }

        // Clear obsolete active/previous/failed entries once bundledVersion catches up (e.g. after MSI/DMG upgrade)
        LauncherManifest.State cleaned = clearObsoleteEntries(state, config.bundledVersion());
        if (!cleaned.equals(state)) {
            state = cleaned;
            writeStateBestEffort(statePath, state);
        }

        // 1. Pending -> trial promotion
        if (state.pendingVersion() != null) {
            if (isEligibleCandidate(state.pendingVersion(), state.pendingManifestName(), config.bundledVersion(), state.failedVersions())) {
                boolean hasActive = isEligibleCandidate(
                    state.activeVersion(),
                    state.activeManifestName(),
                    config.bundledVersion(),
                    state.failedVersions()
                );
                String prevVer = hasActive ? state.activeVersion() : state.previousVersion();
                String prevMan = hasActive ? state.activeManifestName() : state.previousManifestName();
                state = new LauncherManifest.State(
                    state.activeVersion(),
                    state.activeManifestName(),
                    prevVer,
                    prevMan,
                    null,
                    null,
                    state.pendingVersion(),
                    state.pendingManifestName(),
                    0,
                    state.failedVersions()
                );
            } else {
                state = new LauncherManifest.State(
                    state.activeVersion(),
                    state.activeManifestName(),
                    state.previousVersion(),
                    state.previousManifestName(),
                    null,
                    null,
                    state.trialVersion(),
                    state.trialManifestName(),
                    state.trialFailures(),
                    state.failedVersions()
                );
            }
            writeStateBestEffort(statePath, state);
        }

        // 2. Trial handling
        if (state.trialVersion() != null) {
            boolean trialValid = isEligibleCandidate(
                state.trialVersion(),
                state.trialManifestName(),
                config.bundledVersion(),
                state.failedVersions()
            );
            if (state.trialFailures() >= MAX_TRIAL_FAILURES || !trialValid) {
                state = markTrialFailedAndRestorePrevious(state, state.trialVersion(), config.bundledVersion());
                writeStateBestEffort(statePath, state);
            } else {
                LauncherManifest.State incremented = new LauncherManifest.State(
                    state.activeVersion(),
                    state.activeManifestName(),
                    state.previousVersion(),
                    state.previousManifestName(),
                    state.pendingVersion(),
                    state.pendingManifestName(),
                    state.trialVersion(),
                    state.trialManifestName(),
                    state.trialFailures() + 1,
                    state.failedVersions()
                );
                if (writeStateBestEffort(statePath, incremented)) {
                    state = incremented;
                    List<Path> trialJars = tryVerifyVersion(
                        config,
                        state.trialVersion(),
                        state.trialManifestName()
                    );
                    if (trialJars != null) {
                        return new LaunchPlan(state.trialVersion(), true, false, trialJars, config.mainClass());
                    }
                    // Trial verification failed: mark failed, restore previous, and fall through to previous/bundled
                    state = markTrialFailedAndRestorePrevious(state, state.trialVersion(), config.bundledVersion());
                    writeStateBestEffort(statePath, state);
                } else {
                    // Do not launch an unrecorded trial attempt that could loop endlessly if state.json is unwritable
                    state = markTrialFailedAndRestorePrevious(state, state.trialVersion(), config.bundledVersion());
                }
            }
        }

        // 3. Active version
        if (isEligibleCandidate(state.activeVersion(), state.activeManifestName(), config.bundledVersion(), state.failedVersions())) {
            List<Path> activeJars = tryVerifyVersion(config, state.activeVersion(), state.activeManifestName());
            if (activeJars != null) {
                return new LaunchPlan(state.activeVersion(), false, false, activeJars, config.mainClass());
            }
            // Active verification failed: fall back to previousVersion if valid & verifies, else clear activeVersion
            if (isEligibleCandidate(state.previousVersion(), state.previousManifestName(), config.bundledVersion(), state.failedVersions())) {
                List<Path> prevJars = tryVerifyVersion(config, state.previousVersion(), state.previousManifestName());
                if (prevJars != null) {
                    String chosenVersion = state.previousVersion();
                    state = new LauncherManifest.State(
                        chosenVersion,
                        state.previousManifestName(),
                        null,
                        null,
                        state.pendingVersion(),
                        state.pendingManifestName(),
                        null,
                        null,
                        0,
                        state.failedVersions()
                    );
                    writeStateBestEffort(statePath, state);
                    return new LaunchPlan(chosenVersion, false, false, prevJars, config.mainClass());
                }
            }
            state = new LauncherManifest.State(
                null,
                null,
                null,
                null,
                state.pendingVersion(),
                state.pendingManifestName(),
                null,
                null,
                0,
                state.failedVersions()
            );
            writeStateBestEffort(statePath, state);
        } else if (isEligibleCandidate(state.previousVersion(), state.previousManifestName(), config.bundledVersion(), state.failedVersions())) {
            List<Path> prevJars = tryVerifyVersion(config, state.previousVersion(), state.previousManifestName());
            if (prevJars != null) {
                String chosenVersion = state.previousVersion();
                state = new LauncherManifest.State(
                    chosenVersion,
                    state.previousManifestName(),
                    null,
                    null,
                    state.pendingVersion(),
                    state.pendingManifestName(),
                    null,
                    null,
                    0,
                    state.failedVersions()
                );
                writeStateBestEffort(statePath, state);
                return new LaunchPlan(chosenVersion, false, false, prevJars, config.mainClass());
            }
            state = new LauncherManifest.State(
                null,
                null,
                null,
                null,
                state.pendingVersion(),
                state.pendingManifestName(),
                null,
                null,
                0,
                state.failedVersions()
            );
            writeStateBestEffort(statePath, state);
        }

        // 4. Fallback to bundled
        List<Path> bundledJars = resolveBundledJars(config.bundledDir());
        return new LaunchPlan(config.bundledVersionRaw(), false, true, bundledJars, config.mainClass());
    }

    private static LauncherManifest.State clearObsoleteEntries(
        LauncherManifest.State state,
        LauncherVersion bundledVersion
    ) {
        boolean keepActive = state.activeVersion() == null
            || isEligibleCandidate(state.activeVersion(), state.activeManifestName(), bundledVersion, state.failedVersions());
        boolean keepPrevious = state.previousVersion() == null
            || isEligibleCandidate(state.previousVersion(), state.previousManifestName(), bundledVersion, state.failedVersions());
        List<String> filteredFailed = state.failedVersions() == null
            ? List.of()
            : state.failedVersions().stream()
                .filter(v -> isNewerThanBundled(v, bundledVersion))
                .toList();
        if (keepActive && keepPrevious && filteredFailed.equals(state.failedVersions())) {
            return state;
        }
        return new LauncherManifest.State(
            keepActive ? state.activeVersion() : null,
            keepActive ? state.activeManifestName() : null,
            keepPrevious ? state.previousVersion() : null,
            keepPrevious ? state.previousManifestName() : null,
            state.pendingVersion(),
            state.pendingManifestName(),
            state.trialVersion(),
            state.trialManifestName(),
            state.trialFailures(),
            List.copyOf(filteredFailed)
        );
    }

    private static LauncherManifest.State markTrialFailedAndRestorePrevious(
        LauncherManifest.State state,
        String failedTrialVersion,
        LauncherVersion bundledVersion
    ) {
        List<String> failed = new ArrayList<>(state.failedVersions() == null ? List.of() : state.failedVersions());
        if (failedTrialVersion != null && isNewerThanBundled(failedTrialVersion, bundledVersion) && !failed.contains(failedTrialVersion)) {
            failed.add(failedTrialVersion);
        }
        boolean canRestorePrevious = isEligibleCandidate(
            state.previousVersion(),
            state.previousManifestName(),
            bundledVersion,
            failed
        );
        return new LauncherManifest.State(
            canRestorePrevious ? state.previousVersion() : null,
            canRestorePrevious ? state.previousManifestName() : null,
            null,
            null,
            state.pendingVersion(),
            state.pendingManifestName(),
            null,
            null,
            0,
            List.copyOf(failed)
        );
    }

    private static boolean isEligibleCandidate(
        String version,
        String manifestName,
        LauncherVersion bundledVersion,
        List<String> failedVersions
    ) {
        if (version == null || manifestName == null) {
            return false;
        }
        if (!LauncherCrypto.isPlainFileName(version) || !LauncherCrypto.isPlainFileName(manifestName)) {
            return false;
        }
        if (failedVersions != null && failedVersions.contains(version)) {
            return false;
        }
        return isNewerThanBundled(version, bundledVersion);
    }

    private static boolean isNewerThanBundled(String version, LauncherVersion bundledVersion) {
        LauncherVersion parsed = LauncherVersion.parse(version);
        return parsed != null && parsed.compareTo(bundledVersion) > 0;
    }

    private static List<Path> tryVerifyVersion(Config config, String expectedVersion, String manifestName) {
        try {
            return verifyAndResolveVersion(
                config.hotUpdatesDir(),
                config.bundledDir(),
                expectedVersion,
                manifestName,
                config
            );
        } catch (IOException | RuntimeException e) {
            System.err.println(
                "Launcher: verification failed for version " + expectedVersion + ": " + e.getMessage()
            );
            return null;
        }
    }

    /**
     * Verifies a candidate hot-update version fail-closed: Ed25519 signature over the manifest,
     * manifest schema/constraints, path safety (no symlinks/reparse points), and SHA-256 + byte
     * size of every JAR on disk.
     */
    public static List<Path> verifyAndResolveVersion(
        Path hotUpdatesDir,
        Path bundledDir,
        String expectedVersion,
        String manifestName,
        Config config
    ) throws IOException {
        if (!LauncherCrypto.isPlainFileName(expectedVersion) || !LauncherCrypto.isPlainFileName(manifestName)) {
            throw new SecurityException("Unsafe version or manifest filename");
        }
        LauncherVersion expectedParsed = LauncherVersion.parse(expectedVersion);
        if (expectedParsed == null || expectedParsed.compareTo(config.bundledVersion()) <= 0) {
            throw new SecurityException("Candidate version is not newer than bundled: " + expectedVersion);
        }
        if (config.publicKeyPem() == null || config.publicKeyPem().isBlank()) {
            throw new SecurityException("Missing release public key");
        }
        if (!LauncherCrypto.isSafeDirectory(hotUpdatesDir)) {
            throw new SecurityException("Unsafe hotUpdatesDir: " + hotUpdatesDir);
        }

        Path versionsDir = hotUpdatesDir.resolve("versions");
        Path versionDir = versionsDir.resolve(expectedVersion);
        Path manifestPath = versionDir.resolve(manifestName);
        Path sigPath = versionDir.resolve(manifestName + ".sig");

        if (!LauncherCrypto.isSafePathInside(hotUpdatesDir, manifestPath, false)
            || !LauncherCrypto.isSafePathInside(hotUpdatesDir, sigPath, false)) {
            throw new SecurityException("Unsafe manifest or signature path");
        }
        long manifestSize = Files.size(manifestPath);
        if (manifestSize <= 0 || manifestSize > MAX_MANIFEST_BYTES) {
            throw new SecurityException("Manifest size out of range: " + manifestSize);
        }
        if (Files.size(sigPath) != LauncherCrypto.SIGNATURE_BYTES) {
            throw new SecurityException("Invalid manifest signature length");
        }

        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        byte[] sigBytes = Files.readAllBytes(sigPath);
        String manifestSha = LauncherCrypto.sha256Hex(manifestBytes);
        if (!LauncherCrypto.verifyEd25519(config.publicKeyPem(), manifestName, manifestSha, sigBytes)) {
            throw new SecurityException("Manifest Ed25519 signature verification failed");
        }

        LauncherManifest.Manifest manifest = LauncherManifest.parseManifest(
            new String(manifestBytes, StandardCharsets.UTF_8)
        );
        validateManifestMetadata(manifest, expectedVersion, expectedParsed, config);

        Path jarsDir = hotUpdatesDir.resolve("jars");
        boolean hasJarsDir = Files.exists(jarsDir, LinkOption.NOFOLLOW_LINKS);
        if (hasJarsDir && !LauncherCrypto.isSafePathInside(hotUpdatesDir, jarsDir, true)) {
            throw new SecurityException("Unsafe jars directory: " + jarsDir);
        }
        boolean hasBundledDir = bundledDir != null && Files.exists(bundledDir, LinkOption.NOFOLLOW_LINKS);
        if (hasBundledDir && !LauncherCrypto.isSafeDirectory(bundledDir)) {
            throw new SecurityException("Unsafe bundled directory: " + bundledDir);
        }

        List<Path> resolvedJars = new ArrayList<>(manifest.jars().size());
        Set<String> seenNames = new HashSet<>();
        for (LauncherManifest.JarEntry entry : manifest.jars()) {
            if (!LauncherCrypto.isPlainFileName(entry.name())) {
                throw new SecurityException("Unsafe jar filename in manifest: " + entry.name());
            }
            if (!seenNames.add(entry.name())) {
                throw new SecurityException("Duplicate jar filename in manifest: " + entry.name());
            }
            if (!LauncherCrypto.isSha256Hex(entry.sha256())) {
                throw new SecurityException("Invalid sha256 in manifest for " + entry.name());
            }
            String expectedShaLower = entry.sha256().toLowerCase(Locale.ROOT);
            Path jarPath = resolveSafeJar(hotUpdatesDir, jarsDir, hasJarsDir, bundledDir, hasBundledDir, entry.name(), expectedShaLower);
            if (Files.size(jarPath) != entry.size()) {
                throw new SecurityException("Size mismatch for " + entry.name());
            }
            String actualSha = LauncherCrypto.sha256Hex(jarPath);
            if (!actualSha.equals(expectedShaLower)) {
                throw new SecurityException("SHA-256 mismatch for " + entry.name());
            }
            resolvedJars.add(jarPath);
        }
        return Collections.unmodifiableList(resolvedJars);
    }

    private static void validateManifestMetadata(
        LauncherManifest.Manifest manifest,
        String expectedVersion,
        LauncherVersion expectedParsed,
        Config config
    ) {
        if (manifest.formatVersion() != 1) {
            throw new SecurityException("Unsupported manifest formatVersion: " + manifest.formatVersion());
        }
        if (!config.platform().equals(manifest.platform())) {
            throw new SecurityException("Manifest platform mismatch: " + manifest.platform());
        }
        if (manifest.minHostVersion() < 1 || manifest.minHostVersion() > config.hostVersion()) {
            throw new SecurityException(
                "Manifest requires hostVersion " + manifest.minHostVersion() + ", running " + config.hostVersion()
            );
        }
        LauncherVersion manifestParsed = LauncherVersion.parse(manifest.version());
        if (manifestParsed == null
            || !expectedVersion.equals(manifest.version())
            || manifestParsed.compareTo(expectedParsed) != 0
            || manifestParsed.compareTo(config.bundledVersion()) <= 0) {
            throw new SecurityException("Manifest version mismatch: " + manifest.version());
        }
        if (!config.mainClass().equals(manifest.mainClass())) {
            throw new SecurityException("Manifest mainClass mismatch: " + manifest.mainClass());
        }
        if (manifest.jars().isEmpty()) {
            throw new SecurityException("Manifest contains no jars");
        }
    }

    private static Path resolveSafeJar(
        Path hotUpdatesDir,
        Path jarsDir,
        boolean hasJarsDir,
        Path bundledDir,
        boolean hasBundledDir,
        String name,
        String sha256Lower
    ) {
        if (hasJarsDir) {
            Path hotJar = jarsDir.resolve(sha256Lower + ".jar");
            if (Files.exists(hotJar, LinkOption.NOFOLLOW_LINKS)) {
                if (!LauncherCrypto.isSafePathInside(hotUpdatesDir, hotJar, false)) {
                    throw new SecurityException("Unsafe hot-update jar path: " + hotJar);
                }
                return hotJar;
            }
        }
        if (hasBundledDir) {
            Path bundledJar = bundledDir.resolve(name);
            if (Files.exists(bundledJar, LinkOption.NOFOLLOW_LINKS)) {
                if (!LauncherCrypto.isSafePathInside(bundledDir, bundledJar, false)) {
                    throw new SecurityException("Unsafe bundled jar path: " + bundledJar);
                }
                return bundledJar;
            }
        }
        throw new SecurityException("Missing jar " + name + " (sha256=" + sha256Lower + ")");
    }

    /**
     * Resolves JARs from {@code bundledDir}. When {@code bundled/manifest.json} is present,
     * validates and preserves its classpath order; otherwise loads all safe {@code .jar} files in
     * {@code bundledDir} sorted by filename.
     */
    public static List<Path> resolveBundledJars(Path bundledDir) {
        if (bundledDir == null || !LauncherCrypto.isSafeDirectory(bundledDir)) {
            throw new IllegalStateException("Bundled directory is missing or unsafe: " + bundledDir);
        }
        Path bundledManifest = bundledDir.resolve("manifest.json");
        if (Files.exists(bundledManifest, LinkOption.NOFOLLOW_LINKS)) {
            if (!LauncherCrypto.isSafePathInside(bundledDir, bundledManifest, false)) {
                throw new IllegalStateException("Unsafe bundled manifest.json: " + bundledManifest);
            }
            try {
                if (Files.size(bundledManifest) > MAX_MANIFEST_BYTES) {
                    throw new IllegalStateException("Bundled manifest.json exceeds size limit");
                }
                LauncherManifest.Manifest manifest = LauncherManifest.parseManifest(
                    Files.readString(bundledManifest, StandardCharsets.UTF_8)
                );
                if (manifest.formatVersion() != 1 || manifest.jars().isEmpty()) {
                    throw new IllegalStateException("Invalid bundled manifest.json");
                }
                List<Path> ordered = new ArrayList<>(manifest.jars().size());
                for (LauncherManifest.JarEntry entry : manifest.jars()) {
                    if (!LauncherCrypto.isPlainFileName(entry.name()) || !LauncherCrypto.isSha256Hex(entry.sha256())) {
                        throw new IllegalStateException("Invalid bundled manifest jar entry: " + entry.name());
                    }
                    Path jar = bundledDir.resolve(entry.name());
                    if (!LauncherCrypto.isSafePathInside(bundledDir, jar, false)) {
                        throw new IllegalStateException("Missing or unsafe bundled jar: " + jar);
                    }
                    if (Files.size(jar) != entry.size()) {
                        throw new IllegalStateException("Bundled jar size mismatch: " + entry.name());
                    }
                    String actualSha = LauncherCrypto.sha256Hex(jar);
                    if (!actualSha.equals(entry.sha256().toLowerCase(Locale.ROOT))) {
                        throw new IllegalStateException("Bundled jar SHA-256 mismatch: " + entry.name());
                    }
                    ordered.add(jar);
                }
                return Collections.unmodifiableList(ordered);
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("Failed to verify bundled manifest.json: " + e.getMessage(), e);
            }
        }

        List<Path> jars;
        try (Stream<Path> stream = Files.list(bundledDir)) {
            jars = stream
                .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                .filter(p -> LauncherCrypto.isSafePathInside(bundledDir, p, false))
                .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                .toList();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to list bundled directory: " + bundledDir, e);
        }
        if (jars.isEmpty()) {
            throw new IllegalStateException("No bundled jars found in " + bundledDir);
        }
        return jars;
    }

    private static boolean writeStateBestEffort(Path statePath, LauncherManifest.State state) {
        try {
            LauncherManifest.writeStateAtomic(statePath, state);
            return true;
        } catch (IOException e) {
            System.err.println("Launcher: could not update state.json: " + e.getMessage());
            return false;
        }
    }
}
