package app.revanced.patches.gamehub.misc.apiredirect

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference

// The static URL-path helper every GameHub API request flows through.
// Signature: `<helper>.<m>(<builder>, String path)` where `path` is a relative
// path like "simulator/v2/getAllComponentList" and the builder is Ktor's
// HttpRequestBuilder. Patching this single chokepoint with a "v6/" prefix is
// enough to tag every request from the patched APK.
//
// ─── Anchored STRUCTURALLY as of 6.1.0 — no more per-bump letter re-pins. ───
// This patch used to hardcode the R8-mangled class/builder/method triple and
// needed editing on every base APK bump:
//   6.0.0 → Lzdb;->b(Lqx9;Ljava/lang/String;)V
//   6.0.1 → Lohb;->b(Lj1a;Ljava/lang/String;)V
//   6.0.2 → Lvob;->b(Lm7a;Ljava/lang/String;)V
//   6.0.4 → Lcpb;->b(Ln7a;Ljava/lang/String;)V  (string-trim helper Lbml;->s1)
//   6.0.7 → Lzua;->a(Lgn9;Ljava/lang/String;)V  (method b->a; trim Lcxj;->G1)
//   6.0.8 → Ldva;->a(Ljn9;Ljava/lang/String;)V  (trim Ljxj;->G1)
//   6.0.9 → Lscb;->a(Lfy9;Ljava/lang/String;)V  (trim Lkpk;->o1)
//   6.1.0 → Lkee;->a(Ltgc;Ljava/lang/String;)V  (5 callers = the API client's
//            five request methods b/c/d/e/f; Lkee; is the client itself now)
//
// The anchor now exploits an invariant of what this helper IS: it is the one
// place that decides "absolute URL or relative path", so it is the only static
// (builder, String) -> void method in the APK carrying BOTH the "http://" and
// "https://" scheme literals. Verified on 6.1.0: 33 classes contain "https://",
// 15 contain both schemes, and across all of them exactly ONE method matches
// static + 2 params + param2 String + returns void — kee.a. The only near-misses
// are com.xiaomi.push.service.x's (Context, String)V methods, excluded by the
// non-framework first-parameter check below.
//
// Body shape on 6.1.0, for re-derivation if the anchor ever breaks:
//   g7r urlBuilder = builder.a;
//   String s = StringsKt.trim(path).toString();
//   if (s.isEmpty()) return;
//   if (s.startsWith("http://") || s.startsWith("https://")) {
//       h7r.b(urlBuilder, s); return;          // absolute URL: used verbatim
//   }
//   String rel = StringsKt.trimStart(s, '/');
//   if (rel.isNotEmpty()) m6v.e0(urlBuilder, rel);
// Re-derive from a surviving catalog path literal, e.g.
//   grep -rn "simulator/v2/getAllComponentList" smali*/   (6.1.0: ao4.smali:348)
// then follow the request through the client's request methods to the shared
// static helper they all call first.
//
// NOTE the useful consequence of that absolute-URL branch: any patch handing
// this helper a full https:// URL bypasses BOTH the host and this prefix. That
// is exactly how PcEnginePluginManifestRedirectPatch works, and it is why the
// two patches compose without double-prefixing the plugin manifest request.
private const val HTTP_SCHEME_LITERAL = "http://"
private const val HTTPS_SCHEME_LITERAL = "https://"

// ApiPathPrefix.prefix(String) (was V6PathPrefix) returns TAG + "/" + path for relative paths and
// passes full-URL paths (http://, https://) through unchanged. Implementing
// the conditional in Java keeps the smali edit tiny — single invoke-static.
// 7.0.0: the chokepoint is Lh5l;->a(Ly1j;Ljava/lang/String;)V (h5l is the API
// client; gva.smali is its only other caller). Same body shape, still the only
// match of the structural anchor below.
//
// 🚨 7.0.0 NEW: the "v3 route map". 7.0 adds a static table (Lm1h; on 7.0.0 —
// <clinit> registers ~110 (method, old path) → /<svc>/v3/<route> pairs, e.g.
// /card/getIndexList → /card/v3/getIndexList, /simulator/getAllComponentList →
// /simulator/v3/getAllComponentList). A Ktor request plugin (bx3/phi/tu20/jvz)
// calls the map's `f(method, host, path)` and, on a hit, REPLACES the path and
// signs it "Gin v3" with an MD5 over the params PLUS `__path`. Two consequences:
//   • tagging the path first ("v6/card/getIndexList") makes every lookup miss,
//     so the app silently falls back to the pre-v3 routes and their old JSON
//     shapes — a 7.0 deserializer regression waiting to happen;
//   • a tagged v3 path could not be forwarded anyway: the Worker would have to
//     rewrite the signed `__path`.
// So the lookup methods (`f` and the companion `a(host, path)Z` that tests
// membership) are hooked to strip the tag before they look. A mapped route then
// leaves the app as its real, signed /…/v3/… path (no tag); everything unmapped
// keeps the tag + the legacy signature (query/body only, path not covered).
//
// The tag itself is ONE constant: ApiPathPrefix.TAG ("v7" on this line, "v6" on
// 6.x) in the extension. Worker contract for 7.0 — see ApiPathPrefix's javadoc.
private const val PREFIX_HELPER = "Lapp/revanced/extension/gamehub/api/ApiPathPrefix;"

// A literal only the v3 route map's <clinit> carries (7.0.0: m1h.smali:1723).
private const val V3_ROUTE_ANCHOR = "/simulator/v3/getAllComponentList"

@Suppress("unused")
val prefixApiPathPatch = bytecodePatch(
    name = "Prefix API path with /v7",
    description = "Prepends \"v7/\" (ApiPathPrefix.TAG) to every relative API path emitted by the single static " +
        "(builder, path) helper through which GameHub funnels all simulator/v2/* and other " +
        "catalog requests. The BannerHub Worker strips the prefix and uses it to branch " +
        "6.0-only response variants (e.g. firmware 1.3.4 vs 1.3.3, base.fileType=0 vs " +
        "default 4). Pairs with Redirect catalog API — that patch swaps the host; this one " +
        "tags the path. Located structurally as the only static (builder, String) -> void " +
        "method carrying both URL scheme literals, so there is no R8 letter to re-pin on a " +
        "base bump. Full URLs (http://, https://) are passed through untouched so direct " +
        "downloads still work. On 7.0 the v3 route map is fed the untagged path, so routes " +
        "it maps reach the Worker as their real Gin-v3-signed /<svc>/v3/<route> path.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    dependsOn(redirectCatalogApiPatch)

    apply {
        // p0 is the builder, p1 is the path. Inject at the very head: rewrite p1
        // in place via the helper, then let the original body run unchanged. A
        // static helper means no register juggling beyond the move-result.
        firstMethod {
            AccessFlags.STATIC.isSet(accessFlags) &&
                returnType == "V" &&
                parameterTypes.size == 2 &&
                parameterTypes[1] == "Ljava/lang/String;" &&
                // Exclude framework-typed first params (com.xiaomi.push's
                // (Context, String)V helpers also carry both scheme literals).
                parameterTypes[0].let { it.startsWith("L") && !it.startsWith("Landroid/") } &&
                implementation?.instructions?.let { instructions ->
                    val literals = instructions.mapNotNull { instruction ->
                        ((instruction as? ReferenceInstruction)?.reference as? StringReference)?.string
                    }.toSet()
                    HTTP_SCHEME_LITERAL in literals && HTTPS_SCHEME_LITERAL in literals
                } == true
        }.addInstructions(
            0,
            """
                invoke-static {p1}, $PREFIX_HELPER->prefix(Ljava/lang/String;)Ljava/lang/String;
                move-result-object p1
            """.trimIndent(),
        )

        // 7.0.0: strip the tag at the head of the v3 route map's two lookups.
        // f(Lr0j; method, String host, String path)String — static, path = p2.
        // a(String host, String path)Z — static, path = p1.
        // Both are `.locals 0` and only reassign the p-register we overwrite after
        // their own null-checks, so rewriting the path at index 0 is safe.
        val routeMapClass = firstMethod {
            name == "<clinit>" &&
                implementation?.instructions?.any { instruction ->
                    ((instruction as? ReferenceInstruction)?.reference as? StringReference)
                        ?.string == V3_ROUTE_ANCHOR
                } == true
        }.definingClass

        firstMethod {
            definingClass == routeMapClass &&
                AccessFlags.STATIC.isSet(accessFlags) &&
                returnType == "Ljava/lang/String;" &&
                parameterTypes.size == 3 &&
                parameterTypes[1].toString() == "Ljava/lang/String;" &&
                parameterTypes[2].toString() == "Ljava/lang/String;"
        }.addInstructions(
            0,
            """
                invoke-static {p2}, $PREFIX_HELPER->unprefix(Ljava/lang/String;)Ljava/lang/String;
                move-result-object p2
            """.trimIndent(),
        )

        firstMethod {
            definingClass == routeMapClass &&
                AccessFlags.STATIC.isSet(accessFlags) &&
                returnType == "Z" &&
                parameterTypes.map { it.toString() } == listOf("Ljava/lang/String;", "Ljava/lang/String;")
        }.addInstructions(
            0,
            """
                invoke-static {p1}, $PREFIX_HELPER->unprefix(Ljava/lang/String;)Ljava/lang/String;
                move-result-object p1
            """.trimIndent(),
        )
    }
}
