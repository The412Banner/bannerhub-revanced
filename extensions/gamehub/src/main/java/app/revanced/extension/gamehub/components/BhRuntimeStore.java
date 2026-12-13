package app.revanced.extension.gamehub.components;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * GameHub 7.0 runtime-component store for injected DXVK / VKD3D / FEX / cross86.
 *
 * <h3>Why</h3>
 * The 7.0 PC Engine plugin (200-50+) no longer runs these four kinds from
 * {@code usr/home/components/<name>/}. A registry row whose {@code entry.type}
 * is 3 (DXVK), 4 (VKD3D) or 1 with {@code subType} Fex / cross86 is a "runtime
 * component" ({@code xjp/jhc.h()}), and both the settings picker and the launch
 * resolve it through the v3 store:
 * <ul>
 *   <li>picker: {@code vic.A} → {@code whc} → {@code vic.P} → {@code vic.O}: an
 *       {@code Extracted} COMPONENT row is checked with {@code vic.q}, which for a
 *       runtime kind asks only {@code uc1.a(name, kind, version)} (store lookup,
 *       {@code xjp/ah9} case 1). No store entry → the row is rewritten to
 *       {@code None} and persisted, the item turns grey, and a tap tries to
 *       download it ({@code g21.p0}: "Missing download URL").</li>
 *   <li>launch: {@code ej1.b} resolves the selected component with the same
 *       {@code uc1.a} lookup and links the payload files into the prefix
 *       ({@code a09.c}: FEX {@code libarm64ecfex.dll}/{@code libwow64fex.dll},
 *       cross86 {@code cross86-arm64ec.dll}/{@code cross86-wow64.dll}).</li>
 * </ul>
 * GPU drivers are not runtime components ({@code jhc.l()}) and keep working
 * from the component folder, so they are not touched here.
 *
 * <h3>Store entry (what {@code ah9}/{@code ch9.j}/{@code yg9} accept)</h3>
 * {@code <filesDir>/usr/runtime-components/v3/<id>-<sha256>/} holding the files
 * plus {@code .component.json}:
 * <pre>
 * {"schema":3,"id":"&lt;registry name&gt;","kind":"DXVK|VKD3D|FEX|CROSS86",
 *  "version":"&lt;registry version&gt;","sha256":"&lt;64 lower-case hex&gt;",
 *  "files":{"&lt;path&gt;":{"architecture":"&lt;np8&gt;","headerMachine":"&lt;np8&gt;"}}}
 * </pre>
 * The lookup takes every directory starting with {@code <id>-}, needs
 * id / kind / version to match the registry row, the JSON to equal its own
 * re-serialisation exactly (no extra keys), every listed file to be a regular
 * non-linked file whose PE machine is {@code headerMachine}, and the kind's
 * file set: DXVK/VKD3D {@code system32|syswow64/*.dll}; FEX both
 * {@code libarm64ecfex.dll} + {@code libwow64fex.dll}; cross86 both
 * {@code cross86-arm64ec.dll} + {@code cross86-wow64.dll} (+ optional
 * {@code cross86-cache-service.exe}) and nothing else. {@code architecture} is
 * the header machine except {@code libarm64ecfex.dll} (FEX) and
 * {@code cross86-arm64ec.dll} (cross86), which are ARM64EC — as the plugin's own
 * installer ({@code ah9} case 0 / {@code gc3}) writes them. The sha256 is only an
 * identity in the lookup; ours is a digest over (path, file sha256) pairs, like
 * the plugin's directory import ({@code gc3}).
 *
 * <p>Translator DLLs get the 17-byte {@code "Wine builtin DLL\0"} tag at offset 64
 * zeroed, exactly as the plugin does on install ({@code ch9.g}, FEX/cross86 only),
 * so Wine loads them as native. Files that need that edit are copied; the rest
 * are hard-linked to the component folder when the filesystem allows it.
 *
 * <p>Our entries carry a {@value #OWN_MARKER} file so removal and orphan cleanup
 * never touch a catalog entry with the same id. A cross86 build packaged for the
 * FEX slot ({@code libarm64ecfex.dll}/{@code libwow64fex.dll}, e.g. the
 * Cross86-0.1.0 .wcp) is stored under the cross86 file names.
 */
public final class BhRuntimeStore {

    private static final String TAG = "BhRuntimeStore";

    /** {@code uc1.c()} = {@code <filesDir>/usr/runtime-components}; the lookup reads its {@code v3/}. */
    static final String RUNTIME_SUBDIR = "usr/runtime-components";
    static final String STORE_SUBDIR = RUNTIME_SUBDIR + "/v3";
    static final String META_FILE = ".component.json";
    static final String OWN_MARKER = ".bh_injected";
    private static final String TMP_PREFIX = ".bh-component-";
    private static final long TMP_STALE_MS = 60L * 60 * 1000;

    static final String KIND_DXVK = "DXVK";
    static final String KIND_VKD3D = "VKD3D";
    static final String KIND_FEX = "FEX";
    static final String KIND_CROSS86 = "CROSS86";

    /** {@code yg9} id rule. */
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private static final String FEX_EC = "libarm64ecfex.dll";
    private static final String FEX_WOW = "libwow64fex.dll";
    private static final String X86_EC = "cross86-arm64ec.dll";
    private static final String X86_WOW = "cross86-wow64.dll";
    private static final String X86_CACHE = "cross86-cache-service.exe";

    private static final byte[] BUILTIN_TAG = "Wine builtin DLL\u0000".getBytes(StandardCharsets.US_ASCII);

    private static final Object LOCK = new Object();

    private BhRuntimeStore() {}

    // ── Kinds ─────────────────────────────────────────────────────────────

    /**
     * The 7.0 runtime kind of an injected row, or null when the row is not a
     * runtime component (GPU driver, library, Box64 — which 7.0 hides).
     * Translators follow the same name rule as the record's {@code subType}.
     */
    static String kindFor(int type, String name) {
        switch (type) {
            case BhComponentType.TYPE_DXVK:  return KIND_DXVK;
            case BhComponentType.TYPE_VKD3D: return KIND_VKD3D;
            case BhComponentType.TYPE_TRANSLATOR: {
                String sub = BhComponentType.translatorSubType(name);
                if ("cross86".equals(sub)) return KIND_CROSS86;
                if ("Fex".equals(sub)) return KIND_FEX;
                return null;
            }
            default: return null;
        }
    }

    static File storeRoot(Context ctx) {
        return new File(ctx.getFilesDir(), STORE_SUBDIR);
    }

    // ── App start ─────────────────────────────────────────────────────────

    /**
     * {@code AndroidApp.onCreate} hook (main process only): publishes a store
     * entry for every injected runtime component that has none yet — the
     * migration for components injected before this build. Runs on its own
     * thread and never restarts {@code :pcengine} (a game may be running in it);
     * the plugin picks the entries up at its next start.
     */
    public static void onAppStart(Context app) {
        try {
            if (app == null || !isMainProcess(app)) return;
            final Context ctx = app.getApplicationContext() != null ? app.getApplicationContext() : app;
            new Thread(() -> {
                try {
                    int n = migrate(ctx);
                    if (n > 0) Log.i(TAG, "app start: published " + n + " runtime component(s)");
                } catch (Throwable t) {
                    Log.w(TAG, "app start migration failed", t);
                }
            }, "bh-runtime-store").start();
        } catch (Throwable t) {
            Log.w(TAG, "onAppStart failed", t);
        }
    }

    private static boolean isMainProcess(Context app) {
        String name = null;
        try {
            name = Application.getProcessName();
        } catch (Throwable ignored) { }
        return name == null || name.equals(app.getPackageName());
    }

    // ── Migration / cleanup ───────────────────────────────────────────────

    /**
     * Publishes every injected {@code Extracted} runtime component whose store
     * entry is missing, and drops our entries whose component is no longer in
     * the index. Returns how many entries were written.
     */
    public static int migrate(Context ctx) {
        int published = 0;
        try {
            List<BhInjectedRegistry.Entry> all = BhInjectedRegistry.list(ctx);
            java.util.HashSet<String> live = new java.util.HashSet<>();
            for (BhInjectedRegistry.Entry e : all) {
                live.add(e.name);
                if (!BhInjectedRegistry.STATE_EXTRACTED.equals(e.state)) continue;
                String kind = kindFor(e.type, e.name);
                if (kind == null) continue;
                if (findOwn(ctx, e.name, kind, e.version) != null) continue;
                String err = publish(ctx, e.name, e.version, e.type);
                if (err == null) published++;
                else Log.w(TAG, "migrate " + e.name + ": " + err);
            }
            removeOrphans(ctx, live);
        } catch (Throwable t) {
            Log.w(TAG, "migrate failed", t);
        }
        return published;
    }

    /** Deletes our entries (marker present) whose id is not in {@code live}. */
    private static void removeOrphans(Context ctx, java.util.Set<String> live) {
        File[] dirs = storeRoot(ctx).listFiles();
        if (dirs == null) return;
        long now = System.currentTimeMillis();
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            if (d.getName().startsWith(TMP_PREFIX)) {
                if (now - d.lastModified() > TMP_STALE_MS) BhInjectedRegistry.deleteTree(d);
                continue;
            }
            if (!new File(d, OWN_MARKER).isFile()) continue;
            String id = jsonString(readText(new File(d, META_FILE)), "id");
            if (id != null && !live.contains(id)) {
                Log.i(TAG, "removing orphan store entry " + d.getName());
                BhInjectedRegistry.deleteTree(d);
            }
        }
    }

    /** Removes every store entry of ours for {@code name}. Returns how many directories went. */
    static int removeAll(Context ctx, String name) {
        int n = 0;
        synchronized (LOCK) {
            File[] dirs = storeRoot(ctx).listFiles();
            if (dirs == null) return 0;
            for (File d : dirs) {
                if (!d.isDirectory()) continue;
                boolean tmpOfName = d.getName().startsWith(TMP_PREFIX + name + "-");
                if (!tmpOfName) {
                    if (!d.getName().startsWith(name + "-")) continue;
                    if (!new File(d, OWN_MARKER).isFile()) continue;
                    if (!name.equals(jsonString(readText(new File(d, META_FILE)), "id"))) continue;
                }
                BhInjectedRegistry.deleteTree(d);
                n++;
            }
        }
        if (n > 0) Log.i(TAG, "removed " + n + " store entr" + (n == 1 ? "y" : "ies") + " for " + name);
        return n;
    }

    /**
     * True when the store holds a component with this id that is NOT ours —
     * a catalog install. Injecting the same name would shadow it.
     */
    static boolean hasForeignEntry(Context ctx, String name) {
        File[] dirs = storeRoot(ctx).listFiles();
        if (dirs == null) return false;
        for (File d : dirs) {
            if (!d.isDirectory() || !d.getName().startsWith(name + "-")) continue;
            if (new File(d, OWN_MARKER).isFile()) continue;
            if (name.equals(jsonString(readText(new File(d, META_FILE)), "id"))) return true;
        }
        return false;
    }

    /** Our entry for id/kind/version whose listed files are all present, or null. */
    static File findOwn(Context ctx, String name, String kind, String version) {
        File[] dirs = storeRoot(ctx).listFiles();
        if (dirs == null) return null;
        for (File d : dirs) {
            if (!d.isDirectory() || !d.getName().startsWith(name + "-")) continue;
            if (!new File(d, OWN_MARKER).isFile()) continue;
            String json = readText(new File(d, META_FILE));
            if (json == null) continue;
            try {
                org.json.JSONObject o = new org.json.JSONObject(json);
                if (o.optInt("schema", 0) != 3) continue;
                if (!name.equals(o.optString("id")) || !kind.equals(o.optString("kind"))
                        || !version.equals(o.optString("version"))) continue;
                org.json.JSONObject files = o.optJSONObject("files");
                if (files == null || files.length() == 0) continue;
                boolean ok = true;
                java.util.Iterator<String> it = files.keys();
                while (it.hasNext()) {
                    File f = new File(d, it.next());
                    if (!f.isFile() || Files.isSymbolicLink(f.toPath())) { ok = false; break; }
                }
                if (ok) return d;
            } catch (Throwable ignored) { }
        }
        return null;
    }

    // ── Publish ───────────────────────────────────────────────────────────

    /**
     * Writes (or rewrites) the store entry for an injected component from its
     * folder {@code usr/home/components/<name>/}. Null on success or when the
     * type is not a runtime kind; otherwise a short reason. Never throws.
     */
    public static String publish(Context ctx, String name, String version, int type) {
        String kind = kindFor(type, name);
        if (kind == null) return null;
        if (name == null || !ID.matcher(name).matches()) return "name is not a valid 7.0 component id";
        if (version == null || version.trim().isEmpty()) return "version is empty";
        File src = BhInjectedRegistry.componentDir(ctx, name);
        if (!src.isDirectory()) return "component folder missing";

        synchronized (LOCK) {
            File root = storeRoot(ctx);
            File tmp = null;
            try {
                TreeMap<String, File> plan = planFiles(kind, src);
                String missing = missingRequired(kind, plan);
                if (missing != null) return missing;

                if (!root.isDirectory() && !root.mkdirs()) return "cannot create " + root;
                tmp = new File(root, TMP_PREFIX + name + "-" + System.currentTimeMillis());
                if (!tmp.mkdirs()) return "cannot create " + tmp;

                // dst → {architecture, headerMachine}
                TreeMap<String, String[]> arch = new TreeMap<>();
                boolean translator = KIND_FEX.equals(kind) || KIND_CROSS86.equals(kind);
                for (Map.Entry<String, File> f : plan.entrySet()) {
                    String dst = f.getKey();
                    int machine = peMachine(f.getValue());
                    String header = machineName(machine);
                    if (header == null) {
                        Log.w(TAG, name + ": skipping " + dst + " (PE machine 0x"
                                + Integer.toHexString(machine) + ")");
                        continue;
                    }
                    File out = new File(tmp, dst);
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        return "cannot create " + parent;
                    }
                    boolean strip = translator && dst.toLowerCase(Locale.ROOT).endsWith(".dll")
                            && hasBuiltinTag(f.getValue());
                    if (strip) {
                        copy(f.getValue(), out);
                        clearBuiltinTag(out);
                    } else {
                        linkOrCopy(f.getValue(), out);
                    }
                    String architecture = (KIND_FEX.equals(kind) && FEX_EC.equals(dst))
                            || (KIND_CROSS86.equals(kind) && X86_EC.equals(dst)) ? "ARM64EC" : header;
                    arch.put(dst, new String[] { architecture, header });
                }
                missing = missingRequired(kind, arch);
                if (missing != null) return missing + " (unreadable PE header)";

                String sha = contentSha(tmp, arch.keySet());
                writeText(new File(tmp, META_FILE), metaJson(name, kind, version, sha, arch));
                new File(tmp, OWN_MARKER).createNewFile();

                File target = new File(root, name + "-" + sha);
                // Older entries of ours for this name (another version / content).
                File[] dirs = root.listFiles();
                if (dirs != null) {
                    for (File d : dirs) {
                        if (d.equals(tmp) || !d.isDirectory()) continue;
                        if (!d.getName().startsWith(name + "-")) continue;
                        if (!new File(d, OWN_MARKER).isFile()) continue;
                        if (!name.equals(jsonString(readText(new File(d, META_FILE)), "id"))) continue;
                        BhInjectedRegistry.deleteTree(d);
                    }
                }
                if (target.exists()) BhInjectedRegistry.deleteTree(target);
                if (!tmp.renameTo(target)) return "cannot move the entry into " + target;
                tmp = null;
                Log.i(TAG, "published " + kind + " " + name + " v" + version + " -> " + target
                        + " files=" + arch.keySet());
                return null;
            } catch (Throwable t) {
                Log.w(TAG, "publish " + name + " failed", t);
                return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            } finally {
                if (tmp != null) BhInjectedRegistry.deleteTree(tmp);
            }
        }
    }

    /** Store path → source file in the component folder, sorted. */
    private static TreeMap<String, File> planFiles(String kind, File src) {
        TreeMap<String, File> plan = new TreeMap<>();
        switch (kind) {
            case KIND_DXVK:
            case KIND_VKD3D:
                for (String sub : new String[] { "system32", "syswow64" }) {
                    File dir = childIgnoreCase(src, sub);
                    File[] kids = dir == null ? null : dir.listFiles();
                    if (kids == null) continue;
                    Arrays.sort(kids);
                    for (File k : kids) {
                        String lower = k.getName().toLowerCase(Locale.ROOT);
                        if (!lower.endsWith(".dll") || !isPlainFile(k)) continue;
                        String dst = sub + "/" + lower;
                        if (!plan.containsKey(dst)) plan.put(dst, k);
                    }
                }
                break;
            case KIND_FEX: {
                File[] kids = src.listFiles();
                if (kids != null) {
                    Arrays.sort(kids);
                    for (File k : kids) {
                        String lower = k.getName().toLowerCase(Locale.ROOT);
                        if (lower.endsWith(".dll") && isPlainFile(k) && !plan.containsKey(lower)) plan.put(lower, k);
                    }
                }
                // A folder injected as-is may keep the .wcp's system32/.
                for (String need : new String[] { FEX_EC, FEX_WOW }) {
                    if (plan.containsKey(need)) continue;
                    File f = findTranslatorFile(src, need);
                    if (f != null) plan.put(need, f);
                }
                break;
            }
            case KIND_CROSS86: {
                File ec = findTranslatorFile(src, X86_EC);
                if (ec == null) ec = findTranslatorFile(src, FEX_EC);
                File wow = findTranslatorFile(src, X86_WOW);
                if (wow == null) wow = findTranslatorFile(src, FEX_WOW);
                File cache = findTranslatorFile(src, X86_CACHE);
                if (ec != null) plan.put(X86_EC, ec);
                if (wow != null) plan.put(X86_WOW, wow);
                if (cache != null) plan.put(X86_CACHE, cache);
                break;
            }
            default:
                break;
        }
        return plan;
    }

    private static String missingRequired(String kind, Map<String, ?> files) {
        switch (kind) {
            case KIND_FEX:
                if (!files.containsKey(FEX_EC) || !files.containsKey(FEX_WOW)) {
                    return "FEX needs both " + FEX_EC + " and " + FEX_WOW;
                }
                return null;
            case KIND_CROSS86:
                if (!files.containsKey(X86_EC) || !files.containsKey(X86_WOW)) {
                    return "cross86 needs an ARM64EC and a WOW64 dll (" + X86_EC + " / " + X86_WOW
                            + ", or " + FEX_EC + " / " + FEX_WOW + ")";
                }
                return null;
            default:
                return files.isEmpty() ? "no .dll in system32/ or syswow64/" : null;
        }
    }

    /** Root first, then {@code system32/}; case-insensitive. */
    private static File findTranslatorFile(File src, String name) {
        File f = childIgnoreCase(src, name);
        if (f != null && isPlainFile(f)) return f;
        File s32 = childIgnoreCase(src, "system32");
        if (s32 != null) {
            f = childIgnoreCase(s32, name);
            if (f != null && isPlainFile(f)) return f;
        }
        return null;
    }

    private static File childIgnoreCase(File dir, String name) {
        File exact = new File(dir, name);
        if (exact.exists()) return exact;
        File[] kids = dir.listFiles();
        if (kids == null) return null;
        for (File k : kids) if (k.getName().equalsIgnoreCase(name)) return k;
        return null;
    }

    private static boolean isPlainFile(File f) {
        return f.isFile() && !Files.isSymbolicLink(f.toPath());
    }

    // ── PE ────────────────────────────────────────────────────────────────

    /** COFF machine of a PE file (as {@code ch9.h} reads it), or -1. */
    static int peMachine(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            if (len < 64) return -1;
            if ((raf.readUnsignedByte() | (raf.readUnsignedByte() << 8)) != 0x5A4D) return -1;
            raf.seek(60);
            long off = Integer.reverseBytes(raf.readInt()) & 0xFFFFFFFFL;
            if (off + 6 > len) return -1;
            raf.seek(off);
            if (Integer.reverseBytes(raf.readInt()) != 0x4550) return -1;
            return raf.readUnsignedByte() | (raf.readUnsignedByte() << 8);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Plugin enum {@code xjp/np8} name for a machine, or null. */
    static String machineName(int machine) {
        switch (machine) {
            case 0x014c: return "X86";
            case 0x8664: return "X86_64";
            case 0xaa64: return "ARM64";
            case 0xa641: return "ARM64EC";
            case 0xa64e: return "ARM64X";
            default:     return null;
        }
    }

    private static boolean hasBuiltinTag(File f) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            if (raf.length() < 64 + BUILTIN_TAG.length) return false;
            raf.seek(60);
            long off = Integer.reverseBytes(raf.readInt()) & 0xFFFFFFFFL;
            if (off < 64 + BUILTIN_TAG.length) return false;
            byte[] b = new byte[BUILTIN_TAG.length];
            raf.seek(64);
            raf.readFully(b);
            return Arrays.equals(b, BUILTIN_TAG);
        } catch (Throwable t) {
            return false;
        }
    }

    /** {@code ch9.g}: zero the builtin tag so Wine treats the dll as native. */
    private static void clearBuiltinTag(File f) throws IOException {
        if (!hasBuiltinTag(f)) return;
        try (RandomAccessFile raf = new RandomAccessFile(f, "rw")) {
            raf.seek(64);
            raf.write(new byte[BUILTIN_TAG.length]);
        }
    }

    // ── Files ─────────────────────────────────────────────────────────────

    private static void linkOrCopy(File src, File dst) throws IOException {
        try {
            Files.createLink(dst.toPath(), src.toPath());
            return;
        } catch (Throwable t) {
            // SELinux or the filesystem refused a hard link: fall through to a copy.
            if (dst.exists()) dst.delete();
        }
        copy(src, dst);
    }

    private static void copy(File src, File dst) throws IOException {
        byte[] buf = new byte[1 << 18];
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    /** sha256 over (path, 0x00, sha256-hex of the stored file) in path order. */
    private static String contentSha(File dir, Iterable<String> paths) throws Exception {
        MessageDigest all = MessageDigest.getInstance("SHA-256");
        for (String p : paths) {
            all.update(p.getBytes(StandardCharsets.UTF_8));
            all.update((byte) 0);
            all.update(fileSha(new File(dir, p)).getBytes(StandardCharsets.US_ASCII));
        }
        return hex(all.digest());
    }

    private static String fileSha(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[1 << 18];
        try (InputStream in = new FileInputStream(f)) {
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }

    // ── JSON ──────────────────────────────────────────────────────────────

    /**
     * Exactly the keys {@code ch9.f} writes ({@code schema} as a number), no
     * extras — the lookup compares the parsed file with its own rebuild.
     */
    static String metaJson(String id, String kind, String version, String sha, Map<String, String[]> files) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"schema\":3,\"id\":").append(q(id))
                .append(",\"kind\":").append(q(kind))
                .append(",\"version\":").append(q(version))
                .append(",\"sha256\":").append(q(sha))
                .append(",\"files\":{");
        boolean first = true;
        for (Map.Entry<String, String[]> e : files.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(q(e.getKey())).append(":{\"architecture\":").append(q(e.getValue()[0]))
                    .append(",\"headerMachine\":").append(q(e.getValue()[1])).append('}');
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String q(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\').append(c);
            else if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.append('"').toString();
    }

    private static String jsonString(String json, String key) {
        if (json == null) return null;
        try {
            return new org.json.JSONObject(json).optString(key, null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readText(File f) {
        if (f == null || !f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 1 << 20)];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return new String(b, 0, off, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeText(File f, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }
}
