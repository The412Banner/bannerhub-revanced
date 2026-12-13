package app.revanced.extension.gamehub.api;

/**
 * The BannerHub Worker address for the GameHub 7.0 line, with the base-version
 * tag ({@link #TAG}, "v7") that lets the Worker branch per-base behaviour.
 * {@link #TAG} is the ONE place the tag is defined; the "Redirect catalog API"
 * and "Redirect PC engine plugin manifest" patches both read it from here.
 * History: the 6.x line used "v6", added in front of each relative path by a
 * separate "Prefix API path with /v6" patch.
 *
 * <h3>Why the tag now sits in the HOST field (7.0)</h3>
 * 7.0 signs its v3 routes ("Gin v3": /card/v3/…, /game/v3/…, /jwt/v3/…,
 * /simulator/v3/… — rewritten from the old paths by the host's v3 route map)
 * with an MD5 that covers the request PATH ({@code __path}), and only does so
 * for requests whose host equals an environment host. Putting the tag into the
 * Online environment's host value ("bannerhub-api.the412banner.workers.dev/v7",
 * see {@link #workerHost()}) gives exactly what the Worker branch
 * feat/v7-plugin-200 expects and what our PC Engine plugin 201-50 already does
 * with "/v7p":
 * <ul>
 * <li>every host API call goes to {@code https://<worker>/v7/<path>};</li>
 * <li>the host still recognises its env host, so v3 rewriting and Gin-v3 signing
 *     happen as in stock, and the signed path is the path WITHOUT the tag;</li>
 * <li>the Worker strips "/v7" and forwards that exact path with the caller's
 *     headers (signature intact), or answers it itself.</li>
 * </ul>
 * A path prefix (the 6.x scheme) cannot do this: the tag would either break the
 * v3 lookup or be part of the signed path.
 */
public final class ApiPathPrefix {
    /** BannerHub base-version tag. 6.x line: "v6"; GameHub 7.0 line: "v7". */
    public static final String TAG = "v7";

    private static final String WORKER_HOST = "bannerhub-api.the412banner.workers.dev";

    /** Value for the Online environment's cn + overseas host slots. */
    public static String workerHost() {
        return WORKER_HOST + "/" + TAG;
    }

    /**
     * 7.0 "Gin" gateway host (api-international/cn-gamehub.xiaoji.com) replacement:
     * the Worker's /v7g route signs and forwards these calls with a generic
     * identity (see "Route GameHub gateway through BannerHub API").
     */
    public static String ginHost() {
        return WORKER_HOST + "/v7g";
    }

    /** Absolute URL of the plugin-delivery manifest on the Worker. */
    public static String pluginManifestUrl() {
        return "https://" + WORKER_HOST + "/" + TAG + "/game/mobile/v1/plugin/latest";
    }

    private ApiPathPrefix() {}
}
