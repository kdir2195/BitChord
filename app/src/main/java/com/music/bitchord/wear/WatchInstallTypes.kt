package com.music.bitchord.wear

/**
 * What Settings → "BitChord for Wear OS" draws. The first-install pairing
 * states went with the ADB client they described.
 */
data class WatchEntry(
    /** The Wearable node id: what every message to this watch is addressed to. */
    val nodeId: String,
    /** What the watch calls itself — "Galaxy Watch4 Classic (WZTM)". */
    val name: String,
    val status: WatchAppStatus,
    /** The watch app's versionName, once it has said. */
    val versionName: String? = null,
)

enum class WatchAppStatus {
    /** Asked; no answer yet. */
    CHECKING,

    /** This build of BitChord (dev or prod) isn't on the watch. */
    NOT_INSTALLED,

    /** The watch has exactly the build this phone carries. */
    UP_TO_DATE,

    /** The watch has a different build from the one this phone carries. */
    UPDATE_AVAILABLE,

    /** Installed, but it didn't answer — an old build that predates the question, or asleep. */
    UNKNOWN,
}

/** Sending this phone's watch build to a watch that already has BitChord. */
sealed interface WatchUpdateState {
    data object Idle : WatchUpdateState
    data class Sending(val nodeId: String) : WatchUpdateState

    /** On the watch now; the installer may want a tap there. */
    data class Sent(val nodeId: String) : WatchUpdateState
    data class Failed(val nodeId: String, val reason: String) : WatchUpdateState
}
