package dev.moddersdream.port.engine;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MinecraftVersion implements Comparable<MinecraftVersion> {
    private static final Pattern RELEASE = Pattern.compile(
        "^(\\d+)\\.(\\d+)(?:\\.(\\d+))?(?:[-+]([A-Za-z0-9._-]+))?$");
    private static final Pattern SNAPSHOT = Pattern.compile(
        "^(\\d{2})w(\\d{2})([a-z])(?:[-+]([A-Za-z0-9._-]+))?$",
        Pattern.CASE_INSENSITIVE);

    private final String value;
    private final Kind kind;
    private final int major;
    private final int minor;
    private final int patch;
    private final String qualifier;

    private MinecraftVersion(String value, Kind kind, int major, int minor, int patch,
                             String qualifier) {
        this.value = value;
        this.kind = kind;
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.qualifier = qualifier == null ? "" : qualifier.toLowerCase(Locale.ROOT);
    }

    public static MinecraftVersion parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Minecraft version must not be blank");
        }
        String trimmed = value.trim();
        Matcher release = RELEASE.matcher(trimmed);
        if (release.matches()) {
            return new MinecraftVersion(trimmed, Kind.RELEASE,
                Integer.parseInt(release.group(1)),
                Integer.parseInt(release.group(2)),
                release.group(3) == null ? 0 : Integer.parseInt(release.group(3)),
                release.group(4));
        }
        Matcher snapshot = SNAPSHOT.matcher(trimmed);
        if (snapshot.matches()) {
            return new MinecraftVersion(trimmed, Kind.SNAPSHOT,
                Integer.parseInt(snapshot.group(1)),
                Integer.parseInt(snapshot.group(2)),
                snapshot.group(3).toLowerCase(Locale.ROOT).charAt(0) - 'a',
                snapshot.group(4));
        }
        return new MinecraftVersion(trimmed, Kind.CUSTOM, 0, 0, 0, trimmed);
    }

    public String value() {
        return value;
    }

    @Override
    public int compareTo(MinecraftVersion other) {
        int kindOrder = Integer.compare(kind.ordinal(), other.kind.ordinal());
        if (kindOrder != 0) {
            return kindOrder;
        }
        int comparison = Integer.compare(major, other.major);
        if (comparison == 0) comparison = Integer.compare(minor, other.minor);
        if (comparison == 0) comparison = Integer.compare(patch, other.patch);
        if (comparison != 0) {
            return comparison;
        }
        if (kind == Kind.RELEASE && qualifier.isEmpty() != other.qualifier.isEmpty()) {
            return qualifier.isEmpty() ? 1 : -1;
        }
        comparison = qualifier.compareTo(other.qualifier);
        if (comparison != 0) {
            return comparison;
        }
        return value.compareTo(other.value);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof MinecraftVersion version && compareTo(version) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, major, minor, patch, qualifier, value);
    }

    @Override
    public String toString() {
        return value;
    }

    private enum Kind {
        RELEASE,
        SNAPSHOT,
        CUSTOM
    }
}
