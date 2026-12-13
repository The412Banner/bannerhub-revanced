package app.revanced.extension.gamehub.api;

/**
 * Tags every relative GameHub API path with a BannerHub base-version segment
 * ("v7/" on the GameHub 7.0 line) so the BannerHub Cloudflare Worker can branch
 * per-base response variants off the URL path without a second host.
 *
 * {@link #TAG} is the ONE place the segment is defined. The "Prefix API path"
 * patch and the "Redirect PC engine plugin manifest" patch both read it from
 * here (the manifest URL is built by {@link #pluginManifestUrl()}), so bumping
 * the base only means changing this constant and teaching the Worker the new
 * segment. History: "v6" on the 6.0.x–6.3.1 line.
 *
 * Two hooks use this class:
 *
 * 1. {@link #prefix(String)} — head of the single static (request builder,
 *    path) helper every host API call passes through. Full URLs (http://,
 *    https://) pass through untouched so direct downloads keep working.
 *
 * 2. {@link #unprefix(String)} — head of the 7.0 "v3 route map" lookups
 *    (the class whose static map rewrites e.g. /card/getIndexList →
 *    /card/v3/getIndexList and whose routes are then signed with the "Gin v3"
 *    scheme). That signature covers the request PATH (`__path`), so a mapped
 *    route must reach the Worker exactly as signed, without our tag: the
 *    lookup is fed the untagged path, and when it returns a v3 route that
 *    route replaces the whole (tagged) path. Unmapped routes keep the tag and
 *    the legacy signature, which covers only the query/body, so the Worker may
 *    strip the tag before forwarding.
 *
 * Net effect on 7.0 — what the Worker sees:
 *   /v7/&lt;path&gt;          legacy-signed host calls (strip "/v7", serve or forward)
 *   /&lt;svc&gt;/v3/&lt;route&gt;   Gin-v3-signed routes (forward the path VERBATIM)
 */
public final class ApiPathPrefix {
    /** BannerHub base-version tag. 6.x line: "v6"; GameHub 7.0 line: "v7". */
    public static final String TAG = "v7";

    private static final String SLASH_TAG = "/" + TAG + "/";
    private static final String TAG_SLASH = TAG + "/";

    private static final String WORKER = "https://bannerhub-api.the412banner.workers.dev";

    public static String prefix(String path) {
        if (path == null) return null;
        if (path.startsWith("http://") || path.startsWith("https://")) return path;
        if (path.startsWith(TAG_SLASH) || path.startsWith(SLASH_TAG)) return path;
        return TAG_SLASH + path;
    }

    /** Removes the tag again so the host's own route tables see the real path. */
    public static String unprefix(String path) {
        if (path == null) return null;
        if (path.startsWith(SLASH_TAG)) return path.substring(SLASH_TAG.length() - 1);
        if (path.startsWith(TAG_SLASH)) return path.substring(TAG_SLASH.length());
        return path;
    }

    /** Absolute URL of the plugin-delivery manifest on the Worker. */
    public static String pluginManifestUrl() {
        return WORKER + SLASH_TAG + "game/mobile/v1/plugin/latest";
    }

    private ApiPathPrefix() {}
}
