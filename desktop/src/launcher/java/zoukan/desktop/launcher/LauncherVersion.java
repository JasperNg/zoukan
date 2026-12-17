package zoukan.desktop.launcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dotted numeric version parser and comparator matching {@code zoukan.desktop.app.Version}.
 */
public final class LauncherVersion implements Comparable<LauncherVersion> {

    private static final Pattern PATTERN = Pattern.compile("^v?(\\d+(?:\\.\\d+){0,3})$");

    private final int[] parts;

    private LauncherVersion(int[] parts) {
        this.parts = parts;
    }

    /**
     * Parses a dotted version string such as {@code 1.2.3} or {@code v1.2.3.4}.
     * Returns {@code null} when the input is null, malformed, or any segment overflows {@code int}.
     */
    public static LauncherVersion parse(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = PATTERN.matcher(text.trim());
        if (!matcher.matches()) {
            return null;
        }
        String digits = matcher.group(1);
        String[] segments = digits.split("\\.");
        int[] parsed = new int[segments.length];
        for (int i = 0; i < segments.length; i++) {
            try {
                parsed[i] = Integer.parseInt(segments[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return new LauncherVersion(parsed);
    }

    /** Returns an unmodifiable list of the parsed numeric parts. */
    public List<Integer> parts() {
        List<Integer> list = new ArrayList<>(parts.length);
        for (int part : parts) {
            list.add(part);
        }
        return Collections.unmodifiableList(list);
    }

    @Override
    public int compareTo(LauncherVersion other) {
        int max = Math.max(parts.length, other.parts.length);
        for (int i = 0; i < max; i++) {
            int a = i < parts.length ? parts[i] : 0;
            int b = i < other.parts.length ? other.parts[i] : 0;
            int cmp = Integer.compare(a, b);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof LauncherVersion other)) {
            return false;
        }
        return Arrays.equals(parts, other.parts);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(parts);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(parts[i]);
        }
        return sb.toString();
    }
}
