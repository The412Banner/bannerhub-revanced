package app.revanced.patches.gamehub.misc.analytics

import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.util.asSequence
import app.revanced.util.getNode
import org.w3c.dom.Element

// =============================================================================
// Vendor push SDKs + Firebase Cloud Messaging off — telemetry audit N10
// (TELEMETRY_700.md §3.5). "Disable Mob Push tracking" only covers com.mob.* /
// cn.fly.*; the vendor channels Mob plugs into ship under their own names and
// stay enabled in the 7.0 manifest. Kills:
//   • MiPush (XMPushService runs in :pushservice), Huawei HMS push + AGConnect
//     (incl. the EXPORTED PushProvider; HMS bundles HiAnalytics, which builds a
//     header with androidid/oaid/imei/sn/udid), Meizu, vivo, FCM receiver/service
//     → android:enabled="false";
//   • FCM auto-init and BigQuery delivery-metrics export → meta-data false;
//   • the push-only <uses-permission> entries below.
// Kept on purpose: the com.xiaoji.egggame.* permission declarations (component
// guards use them; the per-variant rewrite renames them) and the datatransport
// JobInfoSchedulerService / AlarmManagerSchedulerBroadcastReceiver (scheduling
// onto a disabled job service throws). BannerHub has no push features.
// =============================================================================

private val pushComponents = setOf(
    "com.xiaomi.push.service.XMPushService",
    "com.xiaomi.push.service.XMJobService",
    "com.xiaomi.mipush.sdk.PushMessageHandler",
    "com.xiaomi.mipush.sdk.MessageHandleService",
    "com.xiaomi.push.service.receivers.PingReceiver",
    "com.xiaomi.mipush.sdk.NotificationClickedActivity",
    "com.huawei.hms.support.api.push.PushProvider",
    "com.huawei.hms.support.api.push.service.HmsMsgService",
    "com.huawei.hms.support.api.push.PushMsgReceiver",
    "com.huawei.hms.support.api.push.PushReceiver",
    "com.huawei.hms.support.api.push.TransActivity",
    "com.huawei.hms.activity.BridgeActivity",
    "com.huawei.hms.activity.EnableServiceActivity",
    "com.huawei.agconnect.core.ServiceDiscovery",
    "com.meizu.cloud.pushsdk.MzPushSystemReceiver",
    "com.vivo.push.sdk.service.CommandClientService",
    "com.google.firebase.messaging.FirebaseMessagingService",
    "com.google.firebase.iid.FirebaseInstanceIdReceiver",
)

private val pushPermissions = setOf(
    "com.google.android.c2dm.permission.RECEIVE",
    "com.google.android.providers.gsf.permission.READ_GSERVICES",
    "com.meizu.c2dm.permission.RECEIVE",
    "com.meizu.flyme.permission.PUSH",
    "com.meizu.flyme.push.permission.RECEIVE",
    "com.hihonor.push.permission.READ_PUSH_NOTIFICATION_INFO",
)

private val pushMetaFlags = mapOf(
    "firebase_messaging_auto_init_enabled" to "false",
    "delivery_metrics_exported_to_big_query_enabled" to "false",
)

@Suppress("unused")
val disableVendorPushPatch = resourcePatch(
    name = "Disable vendor push",
    description = "Disables the Xiaomi, Huawei (HMS, incl. its exported push provider), Meizu, " +
        "vivo and Firebase Cloud Messaging push components, turns FCM auto-init off and removes " +
        "the push-only permissions. BannerHub does not use push notifications.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))

    apply {
        document("AndroidManifest.xml").use { dom ->
            val manifest = dom.getNode("manifest") as Element
            val app = dom.getNode("application") as Element

            listOf("activity", "service", "receiver", "provider").forEach { tag ->
                app.getElementsByTagName(tag).asSequence()
                    .map { it as Element }
                    .filter { it.getAttribute("android:name") in pushComponents }
                    .forEach { it.setAttribute("android:enabled", "false") }
            }

            manifest.getElementsByTagName("uses-permission").asSequence()
                .map { it as Element }
                .filter { it.getAttribute("android:name") in pushPermissions }
                .toList()
                .forEach { it.parentNode.removeChild(it) }

            val metas = app.getElementsByTagName("meta-data").asSequence()
                .map { it as Element }
                .filter { it.parentNode == app }
                .toList()
            pushMetaFlags.forEach { (name, value) ->
                val existing = metas.firstOrNull { it.getAttribute("android:name") == name }
                if (existing != null) {
                    existing.setAttribute("android:value", value)
                } else {
                    app.appendChild(dom.createElement("meta-data").apply {
                        setAttribute("android:name", name)
                        setAttribute("android:value", value)
                    })
                }
            }
        }
    }
}
