package io.github.rohithv16.aem.jobmanager.security;

/**
 * Console roles, ordered from least to most privileged.
 */
public enum Role {
    NONE(0),
    VIEWER(1),
    OPERATOR(2),
    ADMIN(3);

    private final int rank;

    Role(int rank) {
        this.rank = rank;
    }

    public boolean atLeast(Role other) {
        return rank >= other.rank;
    }

    public String id() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
