package app.revanced.patches.gamehub.misc.analytics

import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.util.asSequence
import app.revanced.util.getNode
import app.revanced.util.returnEarly
import org.w3c.dom.Element

// =============================================================================
// Google Mobile Ads (next-gen SDK) off — telemetry audit N9 (TELEMETRY_700.md §3.3).
// The English 7.0 build ships com.google.android.libraries.ads.mobile.sdk (native
// ads in search results). Kills:
//   1. GoogleSearchNativeAdInstaller.install()V (unobfuscated) → return. It installs
//      the ad-slot factory (Lnw3;->e); while that stays null the slot lookup returns
//      the empty slot, so every Google ad slot renders nothing — no UI code touched.
//   2. The SDK init + load helper, the method that loads GameHub's AdMob app id
//      "ca-app-pub-8800192836027480~2130991815" (7.0.0: Lxmh;->a()V, declared-
//      synchronized; returning at entry is valid) → return. No SDK init → no ad
//      requests, no install-referrer / AppSet ID reads, no OfflinePingSender jobs.
//   3. Manifest: AdActivity android:enabled="false".
// Not device-tested (search results should simply show no ad block).
// =============================================================================

private const val AD_INSTALLER = "Lcom/xiaoji/egggame/GoogleSearchNativeAdInstaller;"
private const val ADMOB_APP_ID = "ca-app-pub-8800192836027480~2130991815"
private const val AD_ACTIVITY = "com.google.android.libraries.ads.mobile.sdk.common.AdActivity"

private val disableGoogleAdsManifestPatch = resourcePatch {
    apply {
        document("AndroidManifest.xml").use { dom ->
            val app = dom.getNode("application") as Element
            app.getElementsByTagName("activity").asSequence()
                .map { it as Element }
                .filter { it.getAttribute("android:name") == AD_ACTIVITY }
                .forEach { it.setAttribute("android:enabled", "false") }
        }
    }
}

@Suppress("unused")
val disableGoogleAdsPatch = bytecodePatch(
    name = "Disable Google ads",
    description = "Stops the Google Mobile Ads SDK in the English build: the native-ad slot " +
        "factory is never installed, the SDK is never initialised with GameHub's AdMob app id, " +
        "and the ad activity is disabled. Search results show no ad block.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    dependsOn(disableGoogleAdsManifestPatch)

    apply {
        firstMethod {
            definingClass == AD_INSTALLER && name == "install" && returnType == "V"
        }.returnEarly()

        firstMethod(ADMOB_APP_ID) {
            returnType == "V" && !definingClass.startsWith("Lcom/google/")
        }.returnEarly()
    }
}
