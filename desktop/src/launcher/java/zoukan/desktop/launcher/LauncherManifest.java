package zoukan.desktop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java data model, strict recursive-descent JSON parser/serializer, and atomic persistence
 * for hot-update {@code manifest.json} and {@code state.json}.
 */
public final class LauncherManifest {

    private static final long MAX_STATE_BYTES = 1024L * 1024L;
    private static final int MAX_JSON_DEPTH = 64;

    public record JarEntry(
        String name,
        String sha256,
        long size,
        String archive
    ) {}

    public record Manifest(
        int formatVersion,
        String version,
        String platform,
        int minHostVersion,
        String mainClass,
        String appArchive,
        String depsArchive,
        List<JarEntry> jars
    ) {}

    public record State(
        String activeVersion,
        String activeManifestName,
        String previousVersion,
        String previousManifestName,
        String pendingVersion,
        String pendingManifestName,
        String trialVersion,
        String trialManifestName,
        int trialFailures,
        List<String> failedVersions
    ) {
        public static State empty() {
            return new State(null, null, null, null, null, null, null, null, 0, List.of());
        }
    }

    private LauncherManifest() {}

    /** Parses a {@code manifest.json} document strictly, throwing {@link IllegalArgumentException} on error. */
    public static Manifest parseManifest(String json) {
        Map<String, Object> root = asObject(parseJson(json), "manifest");
        int formatVersion = requiredInt(root, "formatVersion");
        String version = requiredNonBlankString(root, "version");
        String platform = requiredNonBlankString(root, "platform");
        int minHostVersion = requiredInt(root, "minHostVersion");
        String mainClass = requiredNonBlankString(root, "mainClass");
        String appArchive = requiredNonBlankString(root, "appArchive");
        String depsArchive = optionalString(root, "depsArchive");

        Object jarsObj = root.get("jars");
        if (!(jarsObj instanceof List<?> rawJars)) {
            throw new IllegalArgumentException("manifest.jars must be an array");
        }
        List<JarEntry> jars = new ArrayList<>(rawJars.size());
        for (int i = 0; i < rawJars.size(); i++) {
            Map<String, Object> item = asObject(rawJars.get(i), "manifest.jars[" + i + "]");
            String name = requiredNonBlankString(item, "name");
            String sha256 = requiredNonBlankString(item, "sha256");
            long size = requiredLong(item, "size");
            if (size < 0) {
                throw new IllegalArgumentException("manifest.jars[" + i + "].size must be non-negative");
            }
            String archive = requiredNonBlankString(item, "archive");
            jars.add(new JarEntry(name, sha256, size, archive));
        }

        return new Manifest(
            formatVersion,
            version,
            platform,
            minHostVersion,
            mainClass,
            appArchive,
            depsArchive,
            Collections.unmodifiableList(jars)
        );
    }

    /** Serializes {@code manifest} to formatted JSON. */
    public static String toJson(Manifest manifest) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        appendField(sb, 2, "formatVersion", manifest.formatVersion(), false);
        appendStringField(sb, 2, "version", manifest.version(), false);
        appendStringField(sb, 2, "platform", manifest.platform(), false);
        appendField(sb, 2, "minHostVersion", manifest.minHostVersion(), false);
        appendStringField(sb, 2, "mainClass", manifest.mainClass(), false);
        appendStringField(sb, 2, "appArchive", manifest.appArchive(), false);
        appendStringField(sb, 2, "depsArchive", manifest.depsArchive(), false);
        sb.append("  \"jars\": [");
        List<JarEntry> jars = manifest.jars();
        if (!jars.isEmpty()) {
            sb.append('\n');
            for (int i = 0; i < jars.size(); i++) {
                JarEntry entry = jars.get(i);
                sb.append("    {\n");
                appendStringField(sb, 6, "name", entry.name(), false);
                appendStringField(sb, 6, "sha256", entry.sha256(), false);
                appendField(sb, 6, "size", entry.size(), false);
                appendStringField(sb, 6, "archive", entry.archive(), true);
                sb.append("    }");
                if (i + 1 < jars.size()) {
                    sb.append(',');
                }
                sb.append('\n');
            }
            sb.append("  ");
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /** Parses a {@code state.json} document strictly, throwing {@link IllegalArgumentException} on error. */
    public static State parseState(String json) {
        Map<String, Object> root = asObject(parseJson(json), "state");
        String activeVersion = optionalString(root, "activeVersion");
        String activeManifestName = optionalString(root, "activeManifestName");
        String previousVersion = optionalString(root, "previousVersion");
        String previousManifestName = optionalString(root, "previousManifestName");
        String pendingVersion = optionalString(root, "pendingVersion");
        String pendingManifestName = optionalString(root, "pendingManifestName");
        String trialVersion = optionalString(root, "trialVersion");
        String trialManifestName = optionalString(root, "trialManifestName");
        int trialFailures = optionalNonNegativeInt(root, "trialFailures", 0);
        List<String> failedVersions = optionalStringList(root, "failedVersions");

        return new State(
            activeVersion,
            activeManifestName,
            previousVersion,
            previousManifestName,
            pendingVersion,
            pendingManifestName,
            trialVersion,
            trialManifestName,
            trialFailures,
            failedVersions
        );
    }

    /** Serializes {@code state} to formatted JSON. */
    public static String toJson(State state) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        appendStringField(sb, 2, "activeVersion", state.activeVersion(), false);
        appendStringField(sb, 2, "activeManifestName", state.activeManifestName(), false);
        appendStringField(sb, 2, "previousVersion", state.previousVersion(), false);
        appendStringField(sb, 2, "previousManifestName", state.previousManifestName(), false);
        appendStringField(sb, 2, "pendingVersion", state.pendingVersion(), false);
        appendStringField(sb, 2, "pendingManifestName", state.pendingManifestName(), false);
        appendStringField(sb, 2, "trialVersion", state.trialVersion(), false);
        appendStringField(sb, 2, "trialManifestName", state.trialManifestName(), false);
        appendField(sb, 2, "trialFailures", state.trialFailures(), false);
        sb.append("  \"failedVersions\": [");
        List<String> failed = state.failedVersions() == null ? List.of() : state.failedVersions();
        for (int i = 0; i < failed.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            appendJsonString(sb, failed.get(i));
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * Loads {@code state.json}, returning {@link State#empty()} if the file is missing, is a
     * symlink or Windows reparse point, exceeds the size limit, or contains malformed JSON.
     */
    public static State loadState(Path statePath) {
        if (statePath == null || !Files.exists(statePath, LinkOption.NOFOLLOW_LINKS)) {
            return State.empty();
        }
        Path parent = statePath.toAbsolutePath().normalize().getParent();
        if (parent != null && !LauncherCrypto.isSafeDirectory(parent)) {
            System.err.println("Launcher: ignoring state.json in unsafe directory " + parent);
            return State.empty();
        }
        if (!LauncherCrypto.isSafeRegularFile(statePath)) {
            System.err.println("Launcher: ignoring unsafe state.json " + statePath);
            return State.empty();
        }
        try {
            if (Files.size(statePath) > MAX_STATE_BYTES) {
                System.err.println("Launcher: ignoring oversized state.json " + statePath);
                return State.empty();
            }
            String json = Files.readString(statePath, StandardCharsets.UTF_8);
            return parseState(json);
        } catch (IOException | RuntimeException e) {
            System.err.println("Launcher: ignoring corrupt state.json " + statePath + ": " + e.getMessage());
            return State.empty();
        }
    }

    /**
     * Atomically writes {@code state} to {@code statePath} using a sibling temporary file and
     * {@code ATOMIC_MOVE} (with fallback to {@code REPLACE_EXISTING}), refusing symlinks and
     * Windows reparse points.
     */
    public static void writeStateAtomic(Path statePath, State state) throws IOException {
        Path normalized = statePath.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null) {
            throw new IOException("state.json has no parent directory: " + normalized);
        }
        if (Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
            if (!LauncherCrypto.isSafeDirectory(parent)) {
                throw new IOException("Refusing to write state into unsafe directory: " + parent);
            }
        } else {
            Files.createDirectories(parent);
            if (!LauncherCrypto.isSafeDirectory(parent)) {
                throw new IOException("Created directory is unsafe: " + parent);
            }
        }
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS) && !LauncherCrypto.isSafeRegularFile(normalized)) {
            throw new IOException("Refusing to overwrite unsafe state.json: " + normalized);
        }

        Path tmp = Files.createTempFile(parent, "state-", ".json.tmp");
        try {
            Files.writeString(tmp, toJson(state), StandardCharsets.UTF_8);
            moveWithRetry(tmp, normalized);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best-effort temp cleanup
            }
        }
    }

    private static void moveWithRetry(Path source, Path target) throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException e) {
                if (attempt == 2) {
                    throw e;
                }
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private static Map<String, Object> asObject(Object value, String name) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException(name + " must be a JSON object");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            result.put((String) entry.getKey(), entry.getValue());
        }
        return result;
    }

    private static String requiredNonBlankString(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("Missing or invalid string field '" + key + "'");
        }
        return s;
    }

    private static String optionalString(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException("Field '" + key + "' must be a string or null");
        }
        return s.isBlank() ? null : s;
    }

    private static int requiredInt(Map<String, Object> obj, String key) {
        long val = requiredLong(obj, key);
        if (val < Integer.MIN_VALUE || val > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Field '" + key + "' out of int range: " + val);
        }
        return (int) val;
    }

    private static long requiredLong(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof Long l)) {
            throw new IllegalArgumentException("Missing or invalid integer field '" + key + "'");
        }
        return l;
    }

    private static int optionalNonNegativeInt(Map<String, Object> obj, String key, int defaultValue) {
        Object value = obj.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Long l) || l < 0 || l > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Field '" + key + "' must be a non-negative integer");
        }
        return l.intValue();
    }

    private static List<String> optionalStringList(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> raw)) {
            throw new IllegalArgumentException("Field '" + key + "' must be an array");
        }
        List<String> list = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            Object item = raw.get(i);
            if (!(item instanceof String s) || s.isBlank()) {
                throw new IllegalArgumentException("Field '" + key + "[" + i + "]' must be a non-blank string");
            }
            list.add(s);
        }
        return Collections.unmodifiableList(list);
    }

    private static void appendField(StringBuilder sb, int indent, String key, long value, boolean last) {
        appendIndent(sb, indent);
        appendJsonString(sb, key);
        sb.append(": ").append(value);
        if (!last) {
            sb.append(',');
        }
        sb.append('\n');
    }

    private static void appendStringField(StringBuilder sb, int indent, String key, String value, boolean last) {
        appendIndent(sb, indent);
        appendJsonString(sb, key);
        sb.append(": ");
        if (value == null) {
            sb.append("null");
        } else {
            appendJsonString(sb, value);
        }
        if (!last) {
            sb.append(',');
        }
        sb.append('\n');
    }

    private static void appendIndent(StringBuilder sb, int indent) {
        for (int i = 0; i < indent; i++) {
            sb.append(' ');
        }
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    /** Parses an arbitrary JSON value strictly; exposed for unit testing. */
    static Object parseJson(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON input is null");
        }
        JsonParser parser = new JsonParser(text);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (parser.hasMore()) {
            throw parser.error("Unexpected trailing characters");
        }
        return value;
    }

    private static final class JsonParser {
        private final String input;
        private final int length;
        private int pos;

        JsonParser(String input) {
            this.input = input;
            this.length = input.length();
        }

        boolean hasMore() {
            return pos < length;
        }

        void skipWhitespace() {
            while (pos < length) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        Object parseValue(int depth) {
            if (depth > MAX_JSON_DEPTH) {
                throw error("JSON nesting exceeds maximum depth");
            }
            skipWhitespace();
            if (pos >= length) {
                throw error("Unexpected end of JSON input");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw error("Unexpected character '" + c + "'");
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++; // '{'
            skipWhitespace();
            Map<String, Object> map = new LinkedHashMap<>();
            if (pos < length && input.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (pos >= length || input.charAt(pos) != '"') {
                    throw error("Expected object key string");
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object val = parseValue(depth);
                map.put(key, val);
                skipWhitespace();
                if (pos >= length) {
                    throw error("Unterminated JSON object");
                }
                char next = input.charAt(pos++);
                if (next == '}') {
                    return map;
                }
                if (next != ',') {
                    throw error("Expected ',' or '}' in object");
                }
            }
        }

        private List<Object> parseArray(int depth) {
            pos++; // '['
            skipWhitespace();
            List<Object> list = new ArrayList<>();
            if (pos < length && input.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (pos >= length) {
                    throw error("Unterminated JSON array");
                }
                char next = input.charAt(pos++);
                if (next == ']') {
                    return list;
                }
                if (next != ',') {
                    throw error("Expected ',' or ']' in array");
                }
            }
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < length) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw error("Unescaped control character in string");
                }
                if (c == '\\') {
                    if (pos >= length) {
                        throw error("Unterminated escape sequence");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > length) {
                                throw error("Incomplete Unicode escape");
                            }
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                char h = input.charAt(pos++);
                                int digit = Character.digit(h, 16);
                                if (digit < 0) {
                                    throw error("Invalid hex digit in Unicode escape");
                                }
                                code = (code << 4) | digit;
                            }
                            sb.append((char) code);
                        }
                        default -> throw error("Invalid escape sequence '\\" + esc + "'");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw error("Unterminated JSON string");
        }

        private Object parseLiteral(String literal, Object value) {
            if (!input.startsWith(literal, pos)) {
                throw error("Invalid literal");
            }
            pos += literal.length();
            return value;
        }

        private Number parseNumber() {
            int start = pos;
            if (input.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= length) {
                throw error("Invalid JSON number");
            }
            if (input.charAt(pos) == '0') {
                pos++;
                if (pos < length && input.charAt(pos) >= '0' && input.charAt(pos) <= '9') {
                    throw error("Leading zero in JSON number");
                }
            } else if (input.charAt(pos) >= '1' && input.charAt(pos) <= '9') {
                while (pos < length && input.charAt(pos) >= '0' && input.charAt(pos) <= '9') {
                    pos++;
                }
            } else {
                throw error("Invalid JSON number");
            }
            boolean isFloat = false;
            if (pos < length && input.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (pos >= length || input.charAt(pos) < '0' || input.charAt(pos) > '9') {
                    throw error("Missing fractional digits in JSON number");
                }
                while (pos < length && input.charAt(pos) >= '0' && input.charAt(pos) <= '9') {
                    pos++;
                }
            }
            if (pos < length && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < length && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= length || input.charAt(pos) < '0' || input.charAt(pos) > '9') {
                    throw error("Missing exponent digits in JSON number");
                }
                while (pos < length && input.charAt(pos) >= '0' && input.charAt(pos) <= '9') {
                    pos++;
                }
            }
            String num = input.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(num);
                }
                return Long.parseLong(num);
            } catch (NumberFormatException e) {
                throw error("Number out of range: " + num);
            }
        }

        private void expect(char expected) {
            if (pos >= length || input.charAt(pos) != expected) {
                throw error("Expected '" + expected + "'");
            }
            pos++;
        }

        IllegalArgumentException error(String message) {
            return new IllegalArgumentException(message + " at position " + pos);
        }
    }
}
