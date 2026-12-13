package app.revanced.patches.gamehub.misc.analytics

import app.revanced.patcher.firstImmutableMethod
import app.revanced.patcher.firstImmutableMethodOrNull
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.util.getReference
import app.revanced.util.returnEarly
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

// =============================================================================
// GameHub 7.0 analytics event paths, cut at the source (telemetry audit N1–N4,
// /root/work/bh7/docs/TELEMETRY_700.md §3.1 + §8). All four are fire-and-forget
// sinks; "Stub analytics events" (the /events URL → loopback) stays as the
// upload backstop because the plugins still write BI rows of their own.
//
//   N1  Honor "no Firebase Analytics" switch forced ON. 7.0.0: Ly5z;->z()Z
//       (smali_classes5/y5z.smali:19099) is true when the channel enum is Honor
//       and is read by exactly four callers, all Firebase Analytics: the event
//       sender Lic2;->c, the collection toggle Lt55;->H, the consent setter
//       Lt55;->I and FirebaseAnalyticsRelayProvider.call. Forcing it true =
//       GameHub's own Firebase-Analytics-off mode for host AND plugin-relayed
//       events. Located from the relay provider (stable class name): of its two
//       static ()Z callees, the one that does NOT read Application.getProcessName
//       (the other, Ltsk;->B()Z, is the main-process check).
//   N4  FirebaseAnalyticsRelayProvider.call → null. Plugin processes (:pcengine,
//       :gamelibrary) forward their Firebase events into the main process through
//       this provider; callers treat null as "provider unavailable".
//   N2  Host event facade Lic2;->b(String, Pair[], Z)V → return. Every host UI /
//       BI event is enriched here (gh_uid, device_id, device model, channel …)
//       before Firebase; static, carries "gh_uid" + "xj_channel".
//   N3  BI queue writer Ltwx;->a(Lulc;)V → return. Stops host events being
//       queued into bi_event_queue for upload to statistic-gamehub-api; the
//       one-param void method with "gh_uid" + "screen_orientation" in the class
//       that also runs "UPDATE bi_event_queue …".
// Not device-tested. Risk: low (sinks only, no return values consumed).
// =============================================================================

private const val RELAY_PROVIDER =
    "Lcom/xiaoji/egggame/common/bi/FirebaseAnalyticsRelayProvider;"
private const val GET_PROCESS_NAME = "Landroid/app/Application;->getProcessName()Ljava/lang/String;"

@Suppress("unused")
val disableAnalyticsEventsPatch = bytecodePatch(
    name = "Disable analytics events",
    description = "Cuts GameHub's analytics event paths at the source: forces the built-in " +
        "'no Firebase Analytics' channel switch on, closes the Firebase relay provider the " +
        "plugins report through, and no-ops the host event facade and the BI upload queue " +
        "writer. Complements 'Stub analytics events' (upload URL to loopback).",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))

    apply {
        val relayCall = firstMethod {
            definingClass == RELAY_PROVIDER &&
                name == "call" &&
                parameterTypes.size == 3 &&
                returnType == "Landroid/os/Bundle;"
        }

        // N1 — must be resolved from the relay body BEFORE N4 stubs it.
        val switchRef = relayCall.implementation!!.instructions.mapNotNull { insn ->
            if (insn.opcode != Opcode.INVOKE_STATIC) return@mapNotNull null
            insn.getReference<MethodReference>()?.takeIf { ref ->
                ref.parameterTypes.isEmpty() && ref.returnType.toString() == "Z"
            }
        }.distinctBy { it.toString() }.firstOrNull { ref ->
            val callee = firstImmutableMethodOrNull(ref) ?: return@firstOrNull false
            callee.implementation?.instructions?.none { insn ->
                insn.getReference<MethodReference>()?.toString() == GET_PROCESS_NAME
            } == true
        } ?: error("DisableAnalyticsEventsPatch: no non-process ()Z switch in the relay provider")
        firstMethod(switchRef).returnEarly(true)

        // N4
        relayCall.returnEarly()

        // N2
        firstMethod("gh_uid", "xj_channel") {
            AccessFlags.STATIC.isSet(accessFlags) &&
                returnType == "V" &&
                parameterTypes.map { it.toString() } ==
                listOf("Ljava/lang/String;", "[Lkotlin/Pair;", "Z")
        }.returnEarly()

        // N3
        val queueClass = firstImmutableMethod {
            implementation?.instructions?.any { insn ->
                insn.getReference<StringReference>()?.string?.contains("UPDATE bi_event_queue") == true
            } == true
        }.definingClass
        firstMethod("gh_uid", "screen_orientation") {
            definingClass == queueClass &&
                returnType == "V" &&
                parameterTypes.size == 1
        }.returnEarly()
    }
}
