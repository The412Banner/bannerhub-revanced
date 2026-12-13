package app.revanced.patches.gamehub.steamchat

import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.util.getNode
import org.w3c.dom.Element

private const val ACTIVITY_CLASS =
    "com.xj.winemu.steamchat.BhRingtonePickerActivity"

@Suppress("unused")
val steamChatRingtonePickerManifestPatch = resourcePatch(
    name = "Steam chat ringtone-picker activity",
    description = "Registers BhRingtonePickerActivity so the in-game Steam chat call " +
        "settings can pick a custom MP3 ringtone (persistable URI), and adds the " +
        "VIBRATE permission for vibrate-on-incoming-call. Internal-only " +
        "(android:exported=\"false\"); no-ops if already present.",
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

            // VIBRATE permission (no-op if already declared).
            fun hasPermission(name: String): Boolean {
                val nodes = manifest.getElementsByTagName("uses-permission")
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as Element
                    if (el.getAttribute("android:name") == name) return true
                }
                return false
            }
            if (!hasPermission("android.permission.VIBRATE")) {
                val el = dom.createElement("uses-permission")
                el.setAttribute("android:name", "android.permission.VIBRATE")
                manifest.appendChild(el)
            }

            // Register the transparent picker activity (no-op if already present).
            val app = dom.getNode("application") as Element
            val existing = app.getElementsByTagName("activity")
            for (i in 0 until existing.length) {
                val node = existing.item(i) as Element
                if (node.getAttribute("android:name") == ACTIVITY_CLASS) return@use
            }
            val activity = dom.createElement("activity").apply {
                setAttribute("android:name", ACTIVITY_CLASS)
                setAttribute("android:exported", "false")
                setAttribute("android:theme", "@android:style/Theme.Translucent.NoTitleBar")
                setAttribute("android:configChanges", "orientation|screenSize|keyboardHidden")
            }
            app.appendChild(activity)
        }
    }
}
