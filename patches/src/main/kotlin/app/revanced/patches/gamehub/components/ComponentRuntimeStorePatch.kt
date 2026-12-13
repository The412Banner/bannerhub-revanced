package app.revanced.patches.gamehub.components

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.patches.gamehub.misc.extension.sharedGamehubExtensionPatch

// =============================================================================
// GameHub 7.0: injected DXVK / VKD3D / FEX / cross86 need an entry in the PC
// Engine plugin's runtime-component store (usr/runtime-components/v3/<id>-<sha256>/
// + .component.json). Without it the plugin's installed check (vic.O → vic.q →
// uc1.a) rewrites the injected row to None, the picker shows it grey and a tap
// fails with "Missing download URL". The Component Manager writes the entry at
// inject time; this index-0 hook in AndroidApp.onCreate (unobfuscated) runs
// BhRuntimeStore.onAppStart(this), which in the main process writes the entry
// for components injected by an older build, on a background thread, without
// restarting :pcengine. GPU drivers are not runtime components and are left alone.
// =============================================================================

private const val ANDROID_APP = "Lcom/xiaoji/egggame/AndroidApp;"
private const val STORE = "Lapp/revanced/extension/gamehub/components/BhRuntimeStore;"

@Suppress("unused")
val componentRuntimeStorePatch = bytecodePatch(
    name = "Component Manager runtime store",
    description = "Registers DXVK, VKD3D, FEX and cross86 components injected with the " +
        "Component Manager in GameHub 7's runtime-component store at app start, so the PC " +
        "engine treats them as installed and can launch with them.",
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
                invoke-static {v0}, $STORE->onAppStart(Landroid/content/Context;)V
            """.trimIndent(),
        )
    }
}
