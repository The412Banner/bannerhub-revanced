package app.revanced.patches.gamehub.misc.apiredirect

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.patches.gamehub.misc.extension.sharedGamehubExtensionPatch
import app.revanced.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val INTL_HOST = "api-international-gamehub.xiaoji.com"
private const val CN_HOST = "api-cn-gamehub.xiaoji.com"
private const val PATH_TAG = "Lapp/revanced/extension/gamehub/api/ApiPathPrefix;"

// 7.0.0: the host's "Nanjing"/Gin gateway picker Lcv0;->b()Ljava/lang/String;
// returns api-international-gamehub.xiaoji.com (cn channel: api-cn-gamehub,
// dev: gamehub-dev*.mx520.com). Every gateway URL is built from it:
// cv0.d(path) = "https://" + b() + "/" + path (community/mobile, mall task-mall,
// moderation, feature-release snapshot, Steam accelerator rules, public config),
// plus wss://<b()>/game/v1/user/websocket/... and the desktop-login sessions.
// The app signs only for hosts in cv0.c, so with the Worker host it sends the
// calls unsigned, without clientparams and without the Bearer token; the
// Worker's /v7g route signs them itself with one generic identity (user IP,
// device model, device id and RAM never reach XiaoJi) and blocks presence,
// playtime events, feature flags and the accelerator rules.
// Located structurally: the only static no-arg String method carrying both
// production gateway literals.
@Suppress("unused")
val redirectGinGatewayPatch = bytecodePatch(
    name = "Route GameHub gateway through BannerHub API",
    description = "Sends GameHub 7's direct api-international/cn-gamehub.xiaoji.com calls " +
        "(community, task mall, feature flags, Steam accelerator rules, public config, " +
        "presence socket) to the BannerHub Worker, which signs them with a generic identity " +
        "or blocks them, so XiaoJi never sees the user's IP or device details.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    dependsOn(sharedGamehubExtensionPatch)

    apply {
        firstMethod {
            returnType == "Ljava/lang/String;" &&
                parameterTypes.isEmpty() &&
                (accessFlags and 0x0008) != 0 &&
                implementation?.instructions?.mapNotNull {
                    if (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) {
                        it.getReference<StringReference>()?.string
                    } else {
                        null
                    }
                }?.let { INTL_HOST in it && CN_HOST in it } == true
        }.addInstructions(
            0,
            """
                invoke-static {}, $PATH_TAG->ginHost()Ljava/lang/String;
                move-result-object v0
                return-object v0
            """,
        )
    }
}
