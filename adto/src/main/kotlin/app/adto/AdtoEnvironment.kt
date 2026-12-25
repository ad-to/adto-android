package app.adto

/** Which of an account's two environments an API key belongs to. */
public enum class AdtoEnvironment {
    /** What release builds report to. */
    LIVE,

    /** For debug builds: its installs, events and links stay out of the live numbers. */
    TEST,
}
