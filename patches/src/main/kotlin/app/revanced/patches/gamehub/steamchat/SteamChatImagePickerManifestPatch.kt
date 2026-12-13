package app.revanced.patches.gamehub.steamchat

import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.util.getNode
import org.w3c.dom.Element

private const val ACTIVITY_CLASS =
    "com.xj.winemu.steamchat.BhSteamImagePickerActivity"

@Suppress("unused")
val steamChatImagePickerManifestPatch = resourcePatch(
    name = "Steam chat image-picker activity",
    description = "Registers BhSteamImagePickerActivity in the manifest so the in-game " +
        "Steam chat overlay can pick a gallery image and send it via " +
        "friends.upload_chat_image. Internal-only (android:exported=\"false\"); no " +
        "<intent-filter>.",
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
            val app = dom.getNode("application") as Element

            // Skip if a previous patch run already registered the activity.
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
