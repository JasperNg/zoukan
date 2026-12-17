package zoukan.desktop.launcher;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Cryptographic hashing, Ed25519 release-signature verification, and symlink/reparse-point
 * path-safety checks for the pure-Java launcher.
 */
public final class LauncherCrypto {

    public static final int SIGNATURE_BYTES = 64;
    public static final String STATEMENT_PREFIX = "zoukan-release-v1";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final HexFormat HEX_LOWER = HexFormat.of();

    private LauncherCrypto() {}

    /** Computes the lowercase SHA-256 hex digest of {@code path} using a 64 KB buffer. */
    public static String sha256Hex(Path path) throws IOException {
        MessageDigest digest = sha256Digest();
        byte[] buffer = new byte[BUFFER_SIZE];
        try (InputStream in = Files.newInputStream(path)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
        }
        return HEX_LOWER.formatHex(digest.digest());
    }

    /** Computes the lowercase SHA-256 hex digest of {@code bytes}. */
    public static String sha256Hex(byte[] bytes) {
        return HEX_LOWER.formatHex(sha256Digest().digest(bytes));
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest unavailable", e);
        }
    }

    /**
     * Verifies a detached 64-byte Ed25519 signature over
     * {@code "zoukan-release-v1\n<fileName>\n<sha256Hex>\n"} (UTF-8) using the X.509 SPKI
     * public key in {@code publicKeyPem}. Returns {@code false} on any invalid input or error.
     */
    public static boolean verifyEd25519(
        String publicKeyPem,
        String fileName,
        String sha256Hex,
        byte[] sigBytes
    ) {
        if (publicKeyPem == null || publicKeyPem.isBlank()
            || fileName == null || fileName.isEmpty()
            || sha256Hex == null || !isSha256Hex(sha256Hex)
            || sigBytes == null || sigBytes.length != SIGNATURE_BYTES) {
            return false;
        }
        try {
            byte[] der = decodePem(publicKeyPem);
            PublicKey key = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(der));
            String statement = STATEMENT_PREFIX + "\n" + fileName + "\n" + sha256Hex + "\n";
            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(key);
            sig.update(statement.getBytes(StandardCharsets.UTF_8));
            return sig.verify(sigBytes);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] decodePem(String pem) {
        StringBuilder base64 = new StringBuilder();
        for (String line : pem.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("-----")) {
                base64.append(trimmed);
            }
        }
        return Base64.getMimeDecoder().decode(base64.toString());
    }

    /**
     * Returns {@code true} only when {@code path} exists as an ordinary regular file and is
     * neither a symbolic link nor a Windows reparse point / special file ({@code isOther()}).
     */
    public static boolean isSafeRegularFile(Path path) {
        if (path == null) {
            return false;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return attrs.isRegularFile() && !attrs.isSymbolicLink() && !attrs.isOther();
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /**
     * Returns {@code true} only when {@code path} exists as a directory and is neither a symbolic
     * link nor a Windows junction/reparse point pointing elsewhere. Cloud-sync placeholder folders
     * that carry {@code isOther()} while resolving to themselves are allowed, matching
     * {@code NoFollowDelete.isLink}.
     */
    public static boolean isSafeDirectory(Path path) {
        if (path == null) {
            return false;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isSymbolicLink()) {
                return false;
            }
            if (!attrs.isOther()) {
                return true;
            }
            return directoryResolvesToItself(path);
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    private static boolean directoryResolvesToItself(Path path) throws IOException {
        Path abs = path.toAbsolutePath();
        Path parent = abs.getParent();
        Path fileName = abs.getFileName();
        if (parent == null || fileName == null) {
            return false;
        }
        Path real = abs.toRealPath();
        Path expected = parent.toRealPath().resolve(fileName.toString());
        if (real.toString().equals(expected.toString())) {
            return true;
        }
        return real.getParent() != null
            && real.getParent().equals(expected.getParent())
            && real.toString().equalsIgnoreCase(expected.toString())
            && !parentListsExactName(parent, fileName.toString());
    }

    private static boolean parentListsExactName(Path parent, String name) {
        try (var children = Files.newDirectoryStream(parent)) {
            for (Path child : children) {
                Path childName = child.getFileName();
                if (childName != null && name.equals(childName.toString())) {
                    return true;
                }
            }
            return false;
        } catch (IOException | SecurityException e) {
            return true;
        }
    }

    /**
     * Checks that {@code root} is a safe directory, {@code target} is strictly underneath
     * {@code root}, every directory segment from {@code root} down to {@code target} is a safe
     * non-symlink/non-reparse directory, {@code target} itself is safe (directory or regular file
     * per {@code expectDirectory}), and {@code target.toRealPath()} stays within {@code root.toRealPath()}.
     */
    public static boolean isSafePathInside(Path root, Path target, boolean expectDirectory) {
        if (root == null || target == null || !isSafeDirectory(root)) {
            return false;
        }
        Path rootAbs = root.toAbsolutePath().normalize();
        Path targetAbs = target.toAbsolutePath().normalize();
        if (!targetAbs.startsWith(rootAbs) || targetAbs.equals(rootAbs)) {
            return false;
        }
        Path rel = rootAbs.relativize(targetAbs);
        Path current = rootAbs;
        int count = rel.getNameCount();
        for (int i = 0; i < count; i++) {
            current = current.resolve(rel.getName(i));
            boolean isLast = (i == count - 1);
            if (isLast && !expectDirectory) {
                if (!isSafeRegularFile(current)) {
                    return false;
                }
            } else {
                if (!isSafeDirectory(current)) {
                    return false;
                }
            }
        }
        try {
            Path rootReal = rootAbs.toRealPath();
            Path targetReal = targetAbs.toRealPath();
            return targetReal.startsWith(rootReal) && !targetReal.equals(rootReal);
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /**
     * Validates that {@code name} is a plain single-segment filename without path separators,
     * parent traversal ({@code ..}), NUL bytes, or empty/dot names.
     */
    public static boolean isPlainFileName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        if (".".equals(name) || "..".equals(name)) {
            return false;
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
            return false;
        }
        return !name.contains("..");
    }

    /** Validates that {@code hex} is exactly 64 ASCII hexadecimal characters. */
    public static boolean isSha256Hex(String hex) {
        if (hex == null || hex.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = hex.charAt(i);
            boolean isHex = (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F');
            if (!isHex) {
                return false;
            }
        }
        return true;
    }
}
