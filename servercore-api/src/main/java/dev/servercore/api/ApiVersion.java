package dev.servercore.api;

/**
 * Semantic version of the public API. A higher minor version only adds to the API. A higher major
 * version may break it.
 *
 * @param major incremented on incompatible changes
 * @param minor incremented on compatible additions
 */
public record ApiVersion(int major, int minor) {

    /** The version of the API on the classpath. */
    public static final ApiVersion CURRENT = new ApiVersion(0, 1);

    public ApiVersion {
        if (major < 0 || minor < 0) {
            throw new IllegalArgumentException("Version numbers must not be negative");
        }
    }

    /**
     * Tells whether code written against {@code required} works with this version. While the major version
     * is {@code 0}, a different minor version counts as incompatible.
     *
     * @param required the version the code was written against
     * @return true if it is compatible
     */
    public boolean supports(ApiVersion required) {
        return major == required.major && (major == 0 ? minor == required.minor : minor >= required.minor);
    }

    @Override
    public String toString() {
        return major + "." + minor;
    }
}
