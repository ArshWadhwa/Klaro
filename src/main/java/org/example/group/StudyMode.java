package org.example.group;

/**
 * Controls how the AI grounds its answers during document chat.
 */
public enum StudyMode {
    STRICT_NOTES,
    NOTES_AND_WEB,
    WEB_ONLY;

    public static StudyMode fromRequest(String rawMode, boolean webSearchFlag) {
        if (rawMode != null && !rawMode.isBlank()) {
            String normalized = rawMode.trim().toUpperCase().replace('-', '_');
            for (StudyMode mode : values()) {
                if (mode.name().equals(normalized)) {
                    return mode;
                }
            }
        }
        return webSearchFlag ? NOTES_AND_WEB : STRICT_NOTES;
    }
}
