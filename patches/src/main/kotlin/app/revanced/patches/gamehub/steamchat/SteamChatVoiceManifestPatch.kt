package app.revanced.patches.gamehub.steamchat

import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import org.w3c.dom.Element

@Suppress("unused")
val steamChatVoiceManifestPatch = resourcePatch(
    name = "Steam chat voice permission",
    description = "Adds RECORD_AUDIO (+ MODIFY_AUDIO_SETTINGS) so the in-game Steam " +
        "chat overlay can run a WebRTC voice call (WebView getUserMedia). No-op if " +
        "the permissions are already present.",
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
        document("AndroidManifest.xml").use { dom ->
            val manifest = dom.documentElement

            fun hasPermission(name: String): Boolean {
                val nodes = manifest.getElementsByTagName("uses-permission")
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as Element
                    if (el.getAttribute("android:name") == name) return true
                }
                return false
            }

            for (perm in listOf(
                "android.permission.RECORD_AUDIO",
                "android.permission.MODIFY_AUDIO_SETTINGS",
            )) {
                if (hasPermission(perm)) continue
                val el = dom.createElement("uses-permission")
                el.setAttribute("android:name", perm)
                manifest.appendChild(el)
            }
        }
    }
}
