package app.revanced.patches.gamehub.misc.ota

import app.revanced.patcher.extensions.addInstruction
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

// =============================================================================
// Port of 5.3.5 BannerHub's DisableOtaUpdatesPatch with one adjustment for
// 6.0.4: the URL string lost its trailing slash between versions. 5.3.5 had
// "https://www.xiaoji.com/firmware/update/x1/" (trailing slash);
// 6.0.4 has "https://www.xiaoji.com/firmware/update/x1" (no trailing slash) at
// smali_classes4/ki4.smali:6451 inside method
//     ki4.d(Ljava/lang/String;Ljava/lang/String;ILci3;)Ljava/lang/Object;
// (suspending fn — `ci3` is the Continuation parameter).
//
// Strategy: leave the const-string in place but overwrite the same register
// immediately after, so the HTTP client sees the loopback URL. The OTA call
// then fails silently (connection refused on 127.0.0.1) without altering
// the host code's control flow or try-catch structure.
//
// JieLi cleanup: the 5.3.5 patch also strips libJieLiUsbOta.so and
// libjl_ota_auth.so — both are present in 6.0.4 (1 arch dir each). JieLi is
// the firmware vendor for XiaoJi's hardware gamepad line; these native libs
// are dead weight on a phone install but otherwise harmless. Stripped here
// for parity and to remove a vendor-fingerprint from the APK.
// =============================================================================

// 6.3.1 / 7.0.0 (telemetry audit N15) — RE-ANCHORED and un-pinned from 6.0.4.
// The URL is no longer one literal: 7.0.0 Lhsa;->d(ILjava/lang/String;Ljava/lang/
// String;Lkotlin/coroutines/jvm/internal/ContinuationImpl;)Ljava/lang/Object;
// (smali_classes3/hsa.smali) picks the host — const-string "ota-test.xiaoji.com"
// (:7079, debug env) or "www.xiaoji.com" (:7087) — and joins it with the path
// "firmware/update/x1" (:7107). 6.3.1 had the identical shape (Lf0a;->d). So the
// method is found by the path literal and EVERY host literal in it is overwritten
// with 127.0.0.1 right after its load (same register), keeping control flow and
// try/catch untouched; the XiaoJi gamepad-firmware check then fails with a
// connection refused. Effect: XiaoJi pad firmware updates are lost.
// The JieLi lib strip is DROPPED: libJieLiUsbOta.so / libjl_ota_auth.so are loaded
// by Lcom/jieli/jl_bt_ota/impl/RcspAuth;->loadLibrariesOnce, which is not stubbed,
// so deleting them would risk an UnsatisfiedLinkError on the pad-settings screen.
private const val OTA_PATH = "firmware/update/x1"
private val OTA_HOSTS = setOf("www.xiaoji.com", "ota-test.xiaoji.com")
private const val LOOPBACK_HOST = "127.0.0.1"

@Suppress("unused")
val disableOtaUpdatesPatch = bytecodePatch(
    name = "Disable OTA updates",
    description = "Points the XiaoJi gamepad-firmware update check " +
        "(https://www.xiaoji.com/firmware/update/x1) at 127.0.0.1 by overwriting the host " +
        "register right after each host literal. The check fails silently with a " +
        "connection-refused; XiaoJi pad firmware updates are no longer offered.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))

    apply {
        firstMethod(OTA_PATH) {
            implementation?.instructions?.any { ins ->
                ((ins as? ReferenceInstruction)?.reference as? StringReference)?.string?.let { it in OTA_HOSTS } == true
            } == true
        }.apply {
            val hostIdxs = implementation!!.instructions.withIndex().filter { (_, ins) ->
                ((ins as? ReferenceInstruction)?.reference as? StringReference)?.string?.let { it in OTA_HOSTS } == true
            }.map { it.index }
            hostIdxs.reversed().forEach { i ->
                val reg = getInstruction<OneRegisterInstruction>(i).registerA
                addInstruction(i + 1, "const-string v$reg, \"$LOOPBACK_HOST\"")
            }
        }
    }
}
