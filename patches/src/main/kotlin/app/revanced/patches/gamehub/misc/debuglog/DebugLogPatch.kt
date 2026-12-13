package app.revanced.patches.gamehub.misc.debuglog

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patcher.patch.resourcePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.patches.gamehub.misc.extension.sharedGamehubExtensionPatch
import app.revanced.util.getNode
import app.revanced.util.getReference
import app.revanced.util.indexOfFirstInstructionOrThrow
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import org.w3c.dom.Element

// 7.0.0: OPT-IN, OFF BY DEFAULT, and no longer a dependency of "Debug logging".
// The 7.0 PC Engine plugin (200, schema 50) chooses GameHub's TEST backend when
// the host is debuggable: xjp/ybd.java:17 reads
// `(application.getApplicationInfo().flags & FLAG_DEBUGGABLE) != 0` and
// xjp/ae.java maps that to `dt9.Test`. Every game launch then fails with a 401
// from the test server. The logcat/file probes below do not need the flag
// (DebugTrace uses Log.i and an external-files log), so the manifest edit is
// split out as its own patch for anyone who explicitly wants a debuggable build
// (e.g. run-as access) and accepts that launches break.
@Suppress("unused")
val debuggableManifestPatch = resourcePatch(
    name = "Debuggable APK",
    description = "Sets android:debuggable=true. On GameHub 7.0 this makes the PC Engine " +
        "plugin use GameHub's test server, so game launches fail (401). Off by default.",
    use = false,
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    apply {
        document("AndroidManifest.xml").use { dom ->
            val app = dom.getNode("application") as Element
            app.setAttribute("android:debuggable", "true")
        }
    }
}

private const val DEBUG_TRACE = "Lapp/revanced/extension/gamehub/debug/DebugTrace;"

// =========================================================================
// R8-mangled class-letter map for the DebugLog probe targets, version-by-
// version. The probes trace the PC/GOG game-import → library-write path.
//
// Y2D_INTERFACE  : in-app error reporter interface. The catch handlers funnel
//                  caught Throwables here. The method + Function0 type were
//                  renamed in 6.0.7.
//                  6.0.0/6.0.1 Ly2d;  6.0.2 Lpgd;  6.0.4 Lxgd; (all `e(Throwable,Function0)`)
//                  6.0.7 Lt9c;  — method renamed `e` → `a(Ljava/lang/Throwable;Lev6;)V`
//                  (Function0 type Lmw6; → Lev6;).
// Y2D_IMPL       : the decorator impl whose body delegates to Y2D_INTERFACE
//                  then writes to a sink (Crashlytics in stock; a no-op with
//                  Crashlytics disabled). Anchor: the Lt9c; impl whose `a()`
//                  re-invokes Lt9c;->a on a wrapped field (the OTHER impl,
//                  `qua`, instead builds a Pua and calls Lfoa;->v — not it).
//                  6.0.0/6.0.1 Lodb;  6.0.2 Li86;  6.0.4 Lj86; (`e`)
//                  6.0.7 Lz86; — method `e` → `a`.
// SAVE_REPO      : the GAME_LIB_REPO class (same anchor BypassLoginPatch uses,
//                  GAME_LIB_REPO = Lam7; on 6.0.7). The 3-arg save method is
//                  still `v(GameInfo, LaunchMethod, Continuation)` — the two
//                  model param types are STABLE (non-obfuscated), so the method
//                  is anchored structurally. Its catch path invokes
//                  Y2D_INTERFACE (now Lt9c;->a) with the Throwable in p3.
//                  6.0.0 Lxm7;  6.0.1 Lhp7;  6.0.2 Luu7;  6.0.4 Lvu7;
//                  6.0.7 Lam7; (method still `v`)
// RETRO_REPO     : DROPPED on 6.0.7. The retro-game write path was rebuilt —
//                  RetroGameDao moved to
//                  com.xiaoji.egggame.retro_emulators.data.local and its
//                  `upsert` no longer exists (Room-generated *_Impl.a/b/f/g/h),
//                  so the old "retro upsert wrapper" probe has no equivalent
//                  target. The other three probes still cover the PC/GOG
//                  import path the patch was built to debug.
//                  6.0.0/6.0.1 Ly4i;  6.0.2 Lyji;  6.0.4 Lfki; (`b`)  6.0.7 —
// IMPORT_TXN     : the withTransaction body doing both
//                  GameLaunchMethodDao.insert and GameLibraryBaseDao.insert.
//                  In 6.0.7 R8 merged the import lambdas into one dispatch
//                  class `Lza;` (constructed inside Lam7;->v with discriminator
//                  0x17) and outlined this body into method `w` (no longer
//                  `invokeSuspend`); `w` is the sole method in `Lza;` holding
//                  both inserts. Anchored on the two STABLE DAO insert calls.
//                  6.0.0/6.0.1 Lel7;  6.0.2 Lvs7;  6.0.4 Lws7; (invokeSuspend)
//                  6.0.7 Lza; — method `invokeSuspend` → `w`.
// =========================================================================

// 6.0.8 re-derive (~/gh608-apktool-d): Y2D_INTERFACE Lt9c;->Lw9c; (= Ldm7;->x
// catch invoke target, a(Throwable,Ldv6;)); Y2D_IMPL Lz86;->Ly86; (its a()
// iget a:Lw9c; then invoke-interface Lw9c;->a — the delegator; sibling tua
// builds Lsua;+calls Lioa;->j = decoy); SAVE_REPO Lam7;->Ldm7; (= GAME_LIB_REPO,
// am7 now a lambda), SAVE_METHOD v->x; IMPORT_TXN class stays Lza; (coincidental)
// but method w->x (za.x(Object)Object outlined, holds both DAO inserts, dm7 refs it).
// 6.0.9 re-derive (~/gh609-apktool-d): full reshuffle from 6.0.8. Y2D_INTERFACE Lw9c;→Llsc;
// (= the Throwable+Function0 reporter invoked in SAVE_REPO catch as Llsc;->e(Throwable,Lr47;);
// Llsc; is now a 10-method logging iface, the caught-error method is `e`, so Y2D_ERR_METHOD a→e).
// Y2D_IMPL Ly86;→Lrh6; (the sole class IMPLEMENTING Llsc;; its e(Throwable,Lr47;) does
// iget a:Llsc; then invoke-interface Llsc;->e = delegator; Y2D_IMPL_METHOD a→e, p1=Throwable).
// SAVE_REPO Ldm7;→Lqv7; (= GAME_LIB_REPO, shared w/ BypassLogin), SAVE_METHOD x unchanged
// (x(GameInfo,LaunchMethod,Lpv3;)). IMPORT_TXN Lza;→Lcb; (super Luuk; continuation, referenced
// by qv7; the sole method holding BOTH DAO inserts is now w(Object)Object), IMPORT_TXN_METHOD x→w.
// 6.3.1 re-derive (~/gh631-apktool-d; 6.1.x never had this patch re-pinned, it
// SEVERE-failed there too). Y2D_INTERFACE Llsc;→Ljqk; (smali_classes3/jqk.smali —
// the ONLY interface in the APK declaring `k(Throwable,Function0)V` (it also has a
// sibling `j`); the repo's catch handlers all call `Ljqk;->k`, so Y2D_ERR_METHOD
// e→k). Y2D_IMPL Lrh6;→Lpec; (two classes implement Ljqk;: pec.k() does `iget
// a:Ljqk;` + `invoke-interface Ljqk;->k` = the delegator; bui.k() builds an Laui;
// and calls Ljhi;->u = the decoy). Y2D_IMPL_METHOD e→k, Throwable still p1.
// SAVE_REPO Lqv7;→Lq7e; (= GAME_LIB_REPO: the only ctor (GameLibraryDatabase, Lm62;)).
// SAVE_METHOD x→C: q7e.C(Ly1e;Lsgj;ContinuationImpl) — the model types are now
// R8 letters too (y1e toString "GameInfo(id=", sgj "LaunchMethod(id="); C is the
// only q7e method with that (GameInfo, LaunchMethod, Continuation) shape, reads
// q7e.k() (userId) and wraps the writes in RoomDatabaseKt.useWriterConnection.
// Its catch (q7e.smali:8528) is `invoke-interface {v1, v0, v3}, Ljqk;->k` — the
// Throwable is v0, NOT p3 as on 6.0.x (p3 is the continuation here), so the
// probe now reads the register off the invoke and traces AFTER the call via
// DebugTrace.writeCaught(Throwable), which needs no scratch register (v0 is the
// Throwable itself, so the old `const-string v0` would have clobbered it).
// IMPORT_TXN — DROPPED on 6.3.1: `GameLaunchMethodDao` / `GameLibraryBaseDao` have
// ZERO hits (com.xiaoji.egggame.game.database now holds only GameLibraryDatabase
// + _Impl; every DAO is an R8 letter), and the transaction body is an Ln4b;
// dispatch lambda handed to useWriterConnection. Without the stable DAO names
// there is nothing to place the two insert markers against, so probe 4 is gone
// the same way probe 3 went on 6.0.7. Probes 1 + 2 still cover the import path.
// 7.0.0 (vc144) re-derive — every probe target is now located STRUCTURALLY, so the
// letter constants are gone (6.3.1 values kept here for the record):
//   SAVE_REPO      Lq7e; → Luef;  = GAME_LIB_REPO (only ctor (GameLibraryDatabase,
//                  AUTH_INTERFACE, …)), shared with BypassLoginPatch.
//   SAVE_METHOD    C     → J      J(Lxze;Loel;ZZLContinuationImpl;) — GameInfo
//                  (Lxze;, toString "GameInfo(id=") + LaunchMethod (Loel;, toString
//                  "LaunchMethod(id=") gained two booleans. Located as the repo
//                  method whose first two params are those two model classes.
//   Y2D_INTERFACE  Ljqk; → Lx2n;  still the only interface declaring both
//                  j/k(Throwable,Function0)V; read off the save method's catch
//                  invoke (`invoke-interface {v1, v0, v3}, Lx2n;->k`, Throwable v0).
//   Y2D_IMPL       Lpec; → Le3d;  the implementer whose k() re-invokes Lx2n;->k on
//                  its wrapped field `a` (the other implementer, z3l, builds an Ly3l;
//                  and calls Lerk;->l — the decoy).

@Suppress("unused")
val debugLogPatch = bytecodePatch(
    name = "Debug logging",
    description = "Routes diagnostic probes along the game-import path through " +
        "DebugTrace (no longer marks the APK debuggable — see the separate opt-in " +
        "\"Debuggable APK\" patch). Writes to logcat with tag GH600-DEBUG at Log.i level (the device " +
        "filter strips app-tagged Log.e but lets Log.i through) and also appends to a " +
        "file on external storage at " +
        "/storage/emulated/0/Android/data/com.xiaoji.egggame/files/gh600-debug.log " +
        "as a backup channel.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))

    // Every probe calls into DebugTrace, which lives in the shared extension. Like
    // Bypass login / Explore hijack, this patch used to ride on some OTHER patch
    // pulling the extension in; declare it so it cannot silently become a no-op.
    dependsOn(sharedGamehubExtensionPatch)

    apply {
        // 7.0.0: everything below is located structurally (see the 7.0.0 map above).
        // The save method is the one whose first two params are the GameInfo and
        // LaunchMethod models (found by their data-class toString prefixes) and
        // which writes through RoomDatabaseKt.useWriterConnection.
        val gameInfoClass = firstMethod {
            name == "toString" && implementation?.instructions?.any {
                (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) &&
                    it.getReference<StringReference>()?.string == "GameInfo(id="
            } == true
        }.definingClass
        val launchMethodClass = firstMethod {
            name == "toString" && implementation?.instructions?.any {
                (it.opcode == Opcode.CONST_STRING || it.opcode == Opcode.CONST_STRING_JUMBO) &&
                    it.getReference<StringReference>()?.string == "LaunchMethod(id="
            } == true
        }.definingClass
        val saveMethod = firstMethod {
            parameterTypes.size >= 3 &&
                parameterTypes[0].toString() == gameInfoClass &&
                parameterTypes[1].toString() == launchMethodClass &&
                implementation?.instructions?.any {
                    it.opcode == Opcode.INVOKE_STATIC &&
                        it.getReference<MethodReference>()?.name == "useWriterConnection"
                } == true
        }
        // The catch handler's reporter call: the first interface invoke in the save
        // method with the (Throwable, Function0)V shape.
        val reporterRef = saveMethod.implementation!!.instructions.firstNotNullOf { insn ->
            if (insn.opcode != Opcode.INVOKE_INTERFACE && insn.opcode != Opcode.INVOKE_INTERFACE_RANGE) {
                null
            } else {
                insn.getReference<MethodReference>()?.takeIf { ref ->
                    ref.parameterTypes.map { it.toString() } ==
                        listOf("Ljava/lang/Throwable;", "Lkotlin/jvm/functions/Function0;")
                }
            }
        }
        val reporterIface = reporterRef.definingClass
        val reporterMethod = reporterRef.name

        // PROBE 1 — the in-app error reporter impl (Lz86;->a). Every release
        // catch handler funnels caught Throwables to the Lt9c; reporter, and
        // disabling Firebase Crashlytics turned its sink into a no-op. Trace
        // every Throwable that reaches it so silently-swallowed exceptions
        // surface. The Throwable is p1. 6.0.4: Lj86;->e → 6.0.7: Lz86;->a.
        // 6.3.1: Lpec;->k (`.locals 3`; v0 is free at entry — the body's first
        // write to it is the `iget a:Ljqk;` that follows).
        // 7.0.0: Le3d;->k (`.locals 3`, same shape: first write to v0 is
        // `iget-object v0, p0, Le3d;->a:Lx2n;`). Located as the non-interface
        // method with the reporter's name + signature whose body re-invokes the
        // reporter interface (the delegator, not the z3l decoy).
        firstMethod {
            definingClass != reporterIface &&
                name == reporterMethod &&
                returnType == "V" &&
                parameterTypes.map { it.toString() } ==
                listOf("Ljava/lang/Throwable;", "Lkotlin/jvm/functions/Function0;") &&
                implementation?.instructions?.any {
                    it.opcode == Opcode.INVOKE_INTERFACE &&
                        it.getReference<MethodReference>()?.let { r ->
                            r.definingClass == reporterIface && r.name == reporterMethod
                        } == true
                } == true
        }.apply {
            addInstructions(
                0,
                """
                    const-string v0, "y2d.e caught"
                    invoke-static {v0, p1}, $DEBUG_TRACE->write(Ljava/lang/String;Ljava/lang/Throwable;)V
                """,
            )
        }

        // PROBE 2 — the game-import save function (Lam7;->v(GameInfo,
        // LaunchMethod, Continuation)). Probe at:
        //   1. Entry — confirms the save use case reached this method.
        //   2. Catch path (right before the Lt9c;->a call) — independent of
        //      which Lt9c; impl is bound to Lam7;->c, so we capture exceptions
        //      even if it is not Lz86;. At that call site the Throwable is p3.
        // 6.0.4: SAVE_REPO Lvu7;, Y2D_INTERFACE Lxgd;->e →
        // 6.0.7: SAVE_REPO Lam7;, Y2D_INTERFACE Lt9c;->a.
        // 7.0.0: Luef;->J(Lxze;Loel;ZZ…), reporter Lx2n;->k at uef.smali J+614.
        saveMethod.apply {
            // Insert probe 2 first so its index doesn't shift when probe 1 inserts at 0.
            val y2dCallIdx = indexOfFirstInstructionOrThrow {
                (opcode == Opcode.INVOKE_INTERFACE || opcode == Opcode.INVOKE_INTERFACE_RANGE) &&
                    getReference<MethodReference>()?.let {
                        it.definingClass == reporterIface && it.name == reporterMethod
                    } == true
            }
            // 6.3.1: the Throwable is whatever register the reporter call passes
            // as its first argument (v0 at q7e.C:8528) — no longer p3. Read it off
            // the invoke, and trace AFTER the call so no scratch register is
            // needed (the registers are untouched by the callee).
            val y2dCall = getInstruction(y2dCallIdx)
            val throwableReg = when (y2dCall) {
                is FiveRegisterInstruction -> y2dCall.registerD
                is RegisterRangeInstruction -> y2dCall.startRegister + 1
                else -> error("DebugLogPatch: unexpected reporter invoke shape ${y2dCall.opcode}")
            }
            addInstructions(
                y2dCallIdx + 1,
                "invoke-static {v$throwableReg}, $DEBUG_TRACE->writeCaught(Ljava/lang/Throwable;)V",
            )

            addInstructions(
                0,
                """
                    const-string v0, "repo.save ENTRY"
                    invoke-static {v0}, $DEBUG_TRACE->write(Ljava/lang/String;)V
                """,
            )
        }

        // PROBE 3 (retro upsert marker) — DROPPED on 6.0.7. RetroGameDao.upsert
        // no longer exists (the retro-emulator persistence layer was rebuilt;
        // see RETRO_REPO in the map above). Nothing to anchor.

        // PROBE 4 (Room import-transaction markers) — DROPPED on 6.3.1. It was
        // anchored on the STABLE DAO names GameLaunchMethodDao / GameLibraryBaseDao,
        // which no longer exist (every DAO is an R8 letter now; see IMPORT_TXN in
        // the map above). Nothing stable to anchor — same fate as probe 3 on 6.0.7.
        // Up to 6.0.9 it was: Lcb;->w (6.0.8 Lza;->x, 6.0.7 Lza;->w, 6.0.4
        // Lws7;->invokeSuspend) with markEl7Entry + markLaunchInsert/markLibraryInsert
        // before each DAO insert.

        // PROBE 5 (7.0.0) - plugin-bridge failures. The 7.0 host logs a failed
        // capability call only as "code=..., category=..., traceId=..."; the reason
        // text lives in BridgeFailure.message and is dropped. Log it from the
        // exception constructor (class + field names are stable, not R8-renamed).
        // p1 is the BridgeFailure; the probe goes right before return-void, so no
        // scratch register is needed.
        firstMethod {
            definingClass == "Lcom/xiaoji/egggame/pluginbridge/api/generated/BridgeInvocationFailureException;" &&
                name == "<init>" &&
                parameterTypes.map { it.toString() } ==
                listOf("Lcom/xiaoji/egggame/pluginbridge/api/failure/BridgeFailure;")
        }.apply {
            val retIdx = indexOfFirstInstructionOrThrow { opcode == Opcode.RETURN_VOID }
            addInstructions(
                retIdx,
                "invoke-static {p1}, $DEBUG_TRACE->bridgeFailure(Ljava/lang/Object;)V",
            )
        }

        // PROBE 6 (7.0.0) - capability "plugin preparation" failures. The caller
        // invoker (pluginbridge.android.caller.a, stable name) asks the registry to
        // prepare the Provider plugin before every call; when that Result carries an
        // exception it returns CapabilityNotReady "Capability plugin preparation
        // failed for ..." and drops the exception. Log the exception right after
        // Result.exceptionOrNull-impl hands it back (null = success, ignored).
        firstMethod {
            definingClass == "Lcom/xiaoji/egggame/pluginbridge/android/caller/a;" &&
                name == "invoke" && parameterTypes.size == 2
        }.apply {
            val exIdx = indexOfFirstInstructionOrThrow {
                opcode == Opcode.INVOKE_STATIC &&
                    getReference<MethodReference>()?.let {
                        it.definingClass == "Lkotlin/Result;" && it.name == "exceptionOrNull-impl"
                    } == true
            }
            val moveRes = getInstruction(exIdx + 1)
            check(moveRes.opcode == Opcode.MOVE_RESULT_OBJECT) { "DebugLogPatch: no move-result after exceptionOrNull" }
            val exReg = (moveRes as com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction).registerA
            addInstructions(
                exIdx + 2,
                "invoke-static {v$exReg}, $DEBUG_TRACE->bridgePrepFailed(Ljava/lang/Throwable;)V",
            )
        }
    }
}
