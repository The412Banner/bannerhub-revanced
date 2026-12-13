package app.revanced.patches.gamehub.misc.analytics

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.patches.gamehub.misc.extension.sharedGamehubExtensionPatch

// =============================================================================
// Privacy defaults seeded at app start (telemetry audit N5 + N6 + N13).
// One index-0 hook in AndroidApp.onCreate (unobfuscated; runs before super.onCreate
// → Ltf2;->e(), i.e. before Firebase/Mob start and before any screen) calls
// BhPrivacyDefaults.apply(this), which writes into <package>_preferences, only
// when the key is absent:
//   N5  privacy_product_experience_improvement=false — kills host BI/Firebase
//       events, the Firebase relay provider and the PC plugin's BI/Firebase events
//       (the plugin reads this file itself); also clears clientparams bit 2.
//   N6  persistent_device_id=<16 random hex> — replaces the ANDROID_ID GameHub
//       would otherwise store and attach to every event / clientparams header.
//   N13 debug_steam_network_acceleration_enabled=false — Steam "acceleration"
//       (default on) pulls routing rules + a TLS proxy from xiaoji.com. Switched
//       off, NOT redirected: a loopback endpoint makes the plugin fall back to
//       XiaoJi's own.
//   +   server_environment=online in prefs xj_server_environment (main process,
//       only when unset) — host Lav0; and the PC Engine plugin (xjp/ae) honour a
//       saved env before their debug fallback, so neither can land on XiaoJi's
//       TEST servers (dev2-gamehub-api, 401).
// Pref keys + defaults: Lenu;->b()Z / Ljnu;-><init> / Lysi;-><init> (product
// experience), Lzna;->a() (device id), Lysi;-><init> ysi.smali:246-254
// (acceleration) on 7.0.0. Not device-tested.
// =============================================================================

private const val ANDROID_APP = "Lcom/xiaoji/egggame/AndroidApp;"
private const val DEFAULTS = "Lapp/revanced/extension/gamehub/privacy/BhPrivacyDefaults;"

@Suppress("unused")
val privacyDefaultsPatch = bytecodePatch(
    name = "Privacy defaults",
    description = "On first start, turns GameHub's 'product experience improvement' data " +
        "sharing off, uses a random device ID instead of the Android ID, and switches the Steam " +
        "network acceleration (XiaoJi routing rules) off, and pins the server environment to " +
        "Online. Values are only written when unset, " +
        "so changing them later in GameHub's settings sticks.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    dependsOn(sharedGamehubExtensionPatch)

    apply {
        firstMethod {
            definingClass == ANDROID_APP &&
                name == "onCreate" &&
                parameterTypes.isEmpty() &&
                implementation != null
        }.addInstructions(
            0,
            """
                move-object/from16 v0, p0
                invoke-static {v0}, $DEFAULTS->apply(Landroid/content/Context;)V
            """.trimIndent(),
        )
    }
}
