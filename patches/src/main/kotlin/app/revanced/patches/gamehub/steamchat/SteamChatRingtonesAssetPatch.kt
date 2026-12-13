package app.revanced.patches.gamehub.steamchat

import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE

// =========================================================================
// Bakes the bundled incoming-call ringtones into the APK as
// assets/bh_ringtones/<file>.mp3 so the Steam chat overlay's call-settings
// screen can offer them as built-in ringtone options (alongside the
// code-synthesized tones, a user-picked custom MP3, and Silent).
//
// Source: patches/src/main/resources/ringtones/*.mp3. The extension lists and
// plays them at runtime via the host AssetManager (BhRingtone). MP3 is on
// aapt's default no-compress list, so the assets stay seekable.
// =========================================================================

private const val SRC_DIR = "ringtones"
private const val DEST_DIR = "assets/bh_ringtones"

// Filename → also the menu label is derived from this in BhRingtone.
private val RINGTONES = listOf(
    "basic.mp3",
    "columns_enigma.mp3",
    "doom_classic.mp3",
    "super_mario_brothers.mp3",
    "tututu.mp3",
)

// Sentinel for classloader access — same trick as exploreManifestAssetPatch.
private object RingtoneResources

@Suppress("unused")
val steamChatRingtonesAssetPatch = resourcePatch(
    name = "Steam chat ringtone assets",
    description = "Bundles the built-in incoming-call ringtones " +
        "(assets/bh_ringtones/*.mp3) used by the in-game Steam chat overlay's " +
        "call settings.",
) {
    // 7.0.0: PINNED TO 6.3.1 (skipped with a WARNING on 7.0). GameHub 7 removed its
    // own Steam stack from the host (SteamKit `libsteamkit_core.so` + the
    // features.steam friends/chat UI are gone; Valve's real Steam client runs in the
    // separate Game Library plugin, :gamelibrary* processes). The relay service's
    // only target — the Koin SteamKit bridge singleton with executeRaw/listenJson —
    // no longer exists (e.g. its "SessionNotReady" error kind and the
    // friends.upload_chat_image call have 0 hits in the 7.0.0 dex), so the overlay
    // could never attach. Gated as a set (overlay + relay service + image picker +
    // voice permission + ringtone picker + ringtone assets) so 7.0 builds also stop
    // requesting RECORD_AUDIO for it. VIBRATE is already declared by 7.0 itself.
    // Friends/chat on 7.0 = Valve's own in-game Steam overlay ("Let Steam handle
    // launching"). Re-enabling needs a Game Library plugin-side bridge.
    compatibleWith(GAMEHUB_PACKAGE("6.3.1"))

    apply {
        val classLoader = RingtoneResources::class.java.classLoader
            ?: error("classloader unavailable for ringtone assets")

        for (file in RINGTONES) {
            classLoader.getResourceAsStream("$SRC_DIR/$file")?.use { input ->
                val dest = get("$DEST_DIR/$file")
                dest.parentFile?.mkdirs()
                dest.outputStream().use { input.copyTo(it) }
            } ?: error("missing $SRC_DIR/$file in patch bundle resources")
        }
    }
}
