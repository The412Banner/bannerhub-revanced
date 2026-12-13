package app.revanced.patches.gamehub.misc.analytics

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstImmutableClassDefOrNull
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode

// =============================================================================
// "Plan 11" — stop the app re-enabling Firebase/Crashlytics collection at runtime.
//
// `com.xiaoji.egggame.AndroidApp` has a Firebase-setup helper (the `a()V` method,
// called from onCreate) that does TWO things, in order:
//
//   1. INITIALIZES FirebaseApp:
//        td6.h(context)  = FirebaseApp.initializeApp(context)
//        td6.d()         = FirebaseApp.getInstance()
//        td6.a()
//      Other app code (a background coroutine: hgf.a -> zo.j) later calls
//      FirebaseApp.getInstance(), so this init MUST stay — without it the app
//      crashes with "Default FirebaseApp is not initialized".
//
//   2. RE-ENABLES collection (the part we want gone): under a monitor it writes
//        firebase_data_collection_default_enabled = true   (o14 / DataCollectionConfigStorage)
//        firebase_crashlytics_collection_enabled  = true   (n14 / Crashlytics arbiter)
//      via SharedPreferences. A runtime setCrashlyticsCollectionEnabled(true)
//      OVERRIDES our manifest "...collection_enabled=false" kill switch — which is
//      why device traces still showed firebase-settings.crashlytics.com,
//      firebaselogging-pa.googleapis.com (datatransport/Firelog) and
//      firebaseinstallations.googleapis.com despite DisableCrashlyticsPatch.
//      (Firebase Analytics stayed dead the whole time because
//      firebase_analytics_collection_deactivated is a hard manifest flag the app
//      can't override — hence no app-measurement.com traffic.)
//
// Fix: insert `return-void` immediately BEFORE the first `monitor-enter` — i.e.
// after step 1 (FirebaseApp is initialized) and before step 2 (the collection
// re-enable, which lives inside that monitor). FirebaseApp init still runs (no
// "not initialized" crash; the later getInstance works), the runtime re-enable
// never executes (so the manifest `false` defaults finally hold -> Crashlytics
// stays off -> no settings fetch, no Firelog, no FID request), and the
// `requireNotNull(FirebaseApp.get(Crashlytics))` further down (which threw
// "FirebaseCrashlytics component is not present.") is skipped too.
//
// Inserting before the monitor-enter (not inside it) keeps the lock balanced.
// Method anchored on the app class + the stable, never-obfuscated string
// "FirebaseCrashlytics component is not present." so it survives R8 reshuffles;
// the cut point is the first MONITOR_ENTER, which is structural (not name-based).
// =============================================================================

// 6.1.0+: the helper no longer inlines the `requireNotNull(FirebaseApp.get(Crashlytics))`
// check — it calls FirebaseCrashlytics.getInstance() directly, so the "component is
// not present." string now lives ONLY inside com.google.firebase.crashlytics.
// FirebaseCrashlytics itself and the old anchor resolves to nothing (SEVERE on
// 6.1.x and 6.3.1 alike).
// 6.3.1 (~/gh631-apktool-d, smali_classes3/com/xiaoji/egggame/AndroidApp.smali):
// the helper is `a()V` (:206–585), called from onCreate (:5209). It still does
// FirebaseApp.g(ctx)/getInstance()/a() (:229–259), then `monitor-enter` (:280) and
// putBoolean("firebase_data_collection_default_enabled", true) (:304), then
// FirebaseCrashlytics.getInstance() (:392) + "firebase_crashlytics_collection_enabled"
// (:424) under further monitors. Re-anchored on the never-obfuscated
// SharedPreferences KEY "firebase_data_collection_default_enabled", which occurs
// in exactly one method of AndroidApp (app-wide it also appears in the Firebase
// SDK's own Lvw8;/Luw8; storage classes, which the definingClass check excludes).
// The cut is still the first MONITOR_ENTER: after the FirebaseApp init, before
// the re-enable, lock-balanced.
private const val ANCHOR_STRING = "firebase_data_collection_default_enabled"
private const val APP_CLASS = "Lcom/xiaoji/egggame/AndroidApp;"

@Suppress("unused")
val disableFirebaseAutoInitPatch = bytecodePatch(
    name = "Disable Firebase auto-init",
    description = "Stops the AndroidApp Firebase-setup helper from re-enabling Firebase/Crashlytics " +
        "data collection at runtime (it wrote firebase_data_collection_default_enabled=true and " +
        "firebase_crashlytics_collection_enabled=true, silently overriding the manifest kill " +
        "switches). Returns right after FirebaseApp init but before the collection re-enable, so " +
        "FirebaseApp still initializes (other code needs it) while Crashlytics stays off — removing " +
        "the residual firebase-settings.crashlytics.com / firebaselogging-pa.googleapis.com / " +
        "firebaseinstallations.googleapis.com traffic. Anchored on the app class + the stable " +
        "firebase_data_collection_default_enabled preference key; cut at the first monitor-enter.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))

    apply {
        // 7.0.0: the helper moved UP into AndroidApp's abstract base Application
        // class (7.0.0: Ltf2;->c()V, smali/tf2.smali:1312 — AndroidApp now
        // `.super Ltf2;`). Same body: FirebaseApp.g/getInstance/a(), then the first
        // `monitor-enter p0` (:≈1475) guards putBoolean(ANCHOR_STRING, true), then
        // FirebaseCrashlytics + "firebase_crashlytics_collection_enabled" (:1627).
        // So match the key in AndroidApp OR any app-owned superclass of it (walked
        // up to android.app.Application); the Firebase SDK's own storage class
        // (7.0.0 Ldp9;) is still excluded.
        val appChain = buildSet {
            var type: String? = APP_CLASS
            while (type != null && type != "Landroid/app/Application;" && add(type)) {
                type = firstImmutableClassDefOrNull(type)?.superclass
            }
        }
        firstMethod(ANCHOR_STRING) {
            definingClass in appChain
        }.apply {
            val cut = indexOfFirstInstructionOrThrow { opcode == Opcode.MONITOR_ENTER }
            addInstructions(cut, "return-void")
        }
    }
}
