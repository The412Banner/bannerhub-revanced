package app.revanced.patches.gamehub.misc.login

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.extensions.getInstruction
import app.revanced.patcher.extensions.removeInstruction
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.patches.gamehub.misc.extension.sharedGamehubExtensionPatch
import app.revanced.util.getReference
import app.revanced.util.indexOfFirstInstructionOrThrow
import app.revanced.util.indexOfFirstLiteralInstructionOrThrow
import app.revanced.util.returnEarly
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

// =========================================================================
// 6.0.2 R8-mangled class letter map
//
// All names below are R8 outputs from the GameHub 6.0.2 base APK (r8-map-id
// 032c299c671f...). They WILL change on the next minor-version bump; treat
// this block as version config — update here, leave the patch body alone.
//
// To re-derive on a new base APK: decompile (`apktool d --no-res`) and find
// each by structural anchor:
//
//   AUTH_IMPL          : class with three instance fields of the same
//                        StateFlow-impl type AND a constructor accepting
//                        UserDao + AuthTokenDao.
//                        (Was `Los0;` in 6.0.0, `Lrs0;` in 6.0.1.)
//   AUTH_INTERFACE     : interface with abstract `h()`/`e()`/`d()` returning
//                        a StateFlow type. AUTH_IMPL implements it.
//                        (Was `Lis0;` in 6.0.0, `Lls0;` in 6.0.1.)
//   AUTH_TOKEN         : 10-field data class (S,S,S,S,Long,Long,J,Z,J,J)
//                        returned by AUTH_INTERFACE.f().
//                        (Was `Ll4m;` in 6.0.0, `Lfdm;` in 6.0.1.)
//   GAME_LIB_REPO      : class with `b:AUTH_INTERFACE` field AND constructor
//                        taking GameLibraryDatabase + AUTH_INTERFACE. Has
//                        a no-arg `String` getter that reads
//                        AUTH_INTERFACE.f().a (the user-id field). Method
//                        name renamed `f()` → `e()` between 6.0.1 and 6.0.2.
//                        (Was `Lxm7;` in 6.0.0, `Lhp7;` in 6.0.1.)
//   GAME_LIB_REPO_USERID_METHOD : the no-arg `()Ljava/lang/String;` method
//                        on GAME_LIB_REPO that returns the auth-token's
//                        user-id field. Verified by reading the body — it
//                        does `iget GAME_LIB_REPO->b:AUTH_INTERFACE` then
//                        `invoke-interface AUTH_INTERFACE->f()` then reads
//                        AUTH_TOKEN->a:String. Name changed across versions:
//                        6.0.0/6.0.1 → "f", 6.0.2 → "e".
//   NAVIGATOR          : class with `b:AUTH_INTERFACE` field AND two methods
//                        whose body somewhere matches `iget NAVIGATOR->b:AUTH_INTERFACE`
//                        + `invoke-interface AUTH_INTERFACE->a()Z` + `if-nez`
//                        + `new-instance L<Login intent>;`. The two methods
//                        are still called `i` and `r` in 6.0.2, but their
//                        single arg (the screen-route enum) is now `Lgi0;`
//                        (was `Lph0;` in 6.0.1). The Login intent class is
//                        `Lsa0;` in 6.0.2 (was `Lca0;` in 6.0.1). The patch
//                        anchors on the iget instruction, not the params.
//                        (Was `Lg8e;` in 6.0.0, `Lade;` in 6.0.1.)
//   NAV_INTERCEPTOR    : class implementing the host's NavigationInterceptor
//                        with `<init>(AUTH_INTERFACE)V` constructor and an
//                        `a(...)Object` method that calls AUTH_INTERFACE.a()
//                        before delegating to the next interceptor in chain.
//                        (Was `Lar0;` in 6.0.1; not present in 6.0.0.)
//
// MUTABLE_FLOW_FACTORY (6.0.0 / 6.0.1): a static `(Object) → StateFlow-impl`
//   method that was DIRECTLY assignable to AUTH_INTERFACE.h()'s return type.
//   In 6.0.2 the only one-arg factory (`Ltwo;->l(Object)Ltjk;`) returns a
//   type that is NOT a subtype of the abstract StateFlow interface declared
//   on h()/e(); the host wraps it in an `Lhzh;` adapter before exposing it.
//   To avoid growing patched-method `.locals` from 0 to 2, we route both
//   patches through the FakeStateFlow Java extension, which performs the
//   wrap via reflection and caches the result. Update the letter constants
//   inside FakeStateFlow.java on each base APK bump.
// 6.0.4 (r8-map-id 6a5cde6143fc...57b) — every anchor reshuffled from 6.0.2;
// see gamehub_reports/GH604_LETTER_MAP.md for the full delta and structural
// verification per anchor.
// 6.0.7 (r8-map-id 4551753f...) — full reshuffle from 6.0.4; re-derived against
// ~/gh607-apktool-d using the structural anchors above. Method names on the auth
// interface (a/b/c/d/e/f/g/h) are preserved; only class letters + the userid
// method (e→g) and the second navigator gate (r→s) changed.
// 6.0.8 — re-derived against ~/gh608-apktool-d. AUTH_IMPL/AUTH_INTERFACE are
// UNCHANGED (Lfw0; implements Lcw0;, 3× Lq4g; StateFlow fields, getters d/e/h
// return Lsdi;, f() returns the token — bodies byte-identical to 607). Reshuffled:
//   AUTH_TOKEN   Ln2l;→Lt2l;  (= return type of Lcw0;->f(); 10-field token, .a=userId)
//   GAME_LIB_REPO Lam7;→Ldm7;  (am7 is now a coroutine lambda; dm7 has b:Lcw0;,
//                  save x(GameInfo,LaunchMethod,Continuation), userid getter h())
//   USERID method g→h          (dm7.h(): iget b:Lcw0; → f()Lt2l; → Lt2l;->a:String)
//   NAVIGATOR    Lg8d;→Lj8d;   (j8d has b:Lcw0;, gates i/s with the auth-check+login)
// 6.0.9 — full reshuffle from 6.0.8; re-derived against ~/gh609-apktool-d via the
// structural anchors above (the 6.0.8 letters were all reassigned to unrelated
// classes by R8). Auth interface method names (a/b/c/d/e/f/g/h) and the save/userid
// method names are PRESERVED; only class letters changed:
//   AUTH_IMPL      Lfw0;→Lux0;  (implements Lrx0;, ctor (UserDao,AuthTokenDao,Li90;),
//                   3 StateFlow fields a/b/c:Lcrg;, getters d/e/h()Ly4j;)
//   AUTH_INTERFACE Lcw0;→Lrx0;  (interface; a()Z, d/e/h()Ly4j;, f()Lqbm; default)
//   AUTH_TOKEN     Lt2l;→Lqbm;  (= rx0.f() return; 10-field token S,S,S,S,Long,Long,J,Z,J,J; .a=userId)
//   GAME_LIB_REPO  Ldm7;→Lqv7;  (ctor (GameLibraryDatabase,Lrx0;); userid getter h()
//                   reads b:Lrx0;→f()Lqbm;→qbm.a; save x(GameInfo,LaunchMethod,Lpv3;))
//   NAVIGATOR      Lj8d;→Ljrd;  (b:Lrx0;; gates i/s = iget b:Lrx0;→invoke a()Z→if-nez→login)
// FakeStateFlow.java letters re-derived too (impl udi→a5j, wrapper q4g→crg, holder s3d→smd).
// 6.1.0 — the auth layer was RESTRUCTURED, not merely re-lettered. Full re-derivation
// against ~/gh610-apktool-d; every anchor below was verified by reading the smali body.
//
//   AUTH_INTERFACE  Lrx0;→Lrf1;  (smali_classes3/rf1.smali; 6 StateFlow getters
//                    b/f/h/l/m/n + DEFAULT methods c()Z k()Z d()Lhfr; i()Lpfr;)
//   AUTH_IMPL       Lux0;→Lyf1;  (implements Lrf1;; ctor (Ludr;Lqg1;Lui0;Lxdn;)V takes
//                    the AuthTokenDao Lqg1;; 4 StateFlow + 4 MutableStateFlow fields)
//   AUTH_TOKEN      Lqbm;→Lpfr;  (= "UserToken"; 10 fields S,S,S,S,Long,Long,J,Z,J,J —
//                    the SAME shape as 6.0.9, and .a is still userId)
//   USER model            →Lhfr;  (= "UserProfile", .a = userId)
//   GAME_LIB_REPO   Lqv7;→Lp5a;  (ctor (GameLibraryDatabase;Lrf1;Liwi;)V)
//   NAVIGATOR       Ljrd;→Lfch;  (ctor (Landroidx/navigation3/runtime/NavBackStack;Lrf1;…))
//
// 🔑 KEY CHANGES vs 6.0.x, beyond the letters:
// 1. The interface now declares the REAL kotlinx StateFlow, not an obfuscated one.
//    FakeStateFlow.java therefore no longer needs its 3 mangled letter constants —
//    it calls the un-obfuscated kotlinx factory. See that file.
// 2. Method roles moved: isLoggedIn was `a()Z`, now `k()Z` (backed by the `l()`
//    StateFlow). The token accessor was `f()`, now `i()Lpfr;` (backed by `f()`).
//    The user accessor was `e()`, now `d()Lhfr;` (backed by `h()`).
//    ⚠️ There is a SECOND boolean default `c()Z` (backed by `m()`) that is NOT the
//    login flag — do not patch it by mistake.
// 3. AUTH_IMPL does NOT override the interface defaults (it implements only the
//    abstract members), so patching the impl's StateFlow getters propagates to
//    k()/d()/i() automatically. We patch the impl getters, not both layers.
// 4. ⚠️ A DECORATOR `Llm;` also implements Lrf1; and wraps another instance of it.
//    It is NOT the DI-bound implementation — Koin binds Lrf1; → Lyf1;
//    (ia4.smali:1040-1124, ha4.smali:618-622 construct `new Lyf1;` under
//    `const-class Lrf1;`), while Llm; is built only inside abstract Lbmr;:456-460.
//    Patching Lyf1; is therefore correct. Re-check this on the next bump: if the
//    binding ever moves to the decorator, every getter patch here is bypassed.
//
// GAME_LIB_REPO and NAVIGATOR are now located STRUCTURALLY, on un-obfuscated
// framework/app types in their constructors (GameLibraryDatabase and NavBackStack).
// R8 cannot rename those, so those two anchors should never need re-pinning again.
// 🚨🚨 6.1.0 DECORATOR — DEVICE-PROVEN REQUIRED, not optional.
// `Llm;` also implements AUTH_INTERFACE and WRAPS another instance of it
// (`a:Lrf1;` + its own StateFlow fields b/c/d/e/f/g). I initially dismissed it
// because Koin binds Lrf1; -> Lyf1; (ia4.smali:1040-1124, ha4.smali:618-622) —
// that was WRONG. The decorator is what the UI actually consumes, and it
// OVERRIDES EVERY getter we patch, returning its OWN fields rather than
// delegating:  l() -> lm.e ,  h() -> lm.b ,  f() -> lm.c
// so patching AUTH_IMPL alone is silently bypassed.
//
// Device symptom that exposed it (pre8): the app entered the UI fine and was NOT
// stuck at a login gate — because `lm.k()` DOES delegate to the interface default
// we patch — but the Library tab rendered its logged-out empty state ("Log in to
// view your game library") because the USER StateFlow was never faked. Exactly
// the "patch applies 9/9, CI green, does nothing" shape this base keeps producing.
// Confirmed by the absence of any DebugTrace output: our injected calls never ran.
//
// To re-derive: it is the class that IMPLEMENTS AUTH_INTERFACE **and** takes
// AUTH_INTERFACE in its constructor. (Don't anchor on the ctor alone — two classes
// have `<init>(Lrf1;)V` on 6.1.0; only this one implements the interface.)
//
// 6.3.1 (r8-map-id e2596808…) — re-derived against ~/gh631-apktool-d. Same
// 6.1.0 SHAPE (interface + impl + decorator, 6 abstract StateFlow getters), new
// letters, and TWO semantic shifts worth knowing:
//   AUTH_INTERFACE  Lrf1;→Lm62;  (smali_classes3/m62.smali: abstract b/f/h/l/n/o()
//                    StateFlow; defaults c()Z = n().getValue(), d()Ljqz; = h(),
//                    i()Lxuz; = f(), k()Z — see below. NEW: a(Lj0g;Function0)Z, a
//                    "needs full account?" gate that reads d().D (isGuest) and, for
//                    a guest, queues a login request into the impl's MutableStateFlow
//                    f; a fake profile with D=false takes the non-guest path.)
//   AUTH_IMPL       Lyf1;→Lt62;  (the class implementing Lm62; whose ctor takes the
//                    RoomDatabase + an Ln72; token source; builds field b =
//                    stateIn(map(createFlow("user_account","auth_token"))) = profile,
//                    c = token, d = stateIn(combine(b,c), FALSE) = real session,
//                    e = stateIn(map(b, tag 8), FALSE) = guest; f/g/h/i are
//                    MutableStateFlow(null) — login-request plumbing, not ours.)
//   AUTH_DECORATOR  Llm;→Lh10;   (implements Lm62; AND takes Lm62; in its ctor;
//                    snapshots wrapped.h()/f()/l()/o()/b() into its own b/c/e/f/g
//                    and forces n() = MutableStateFlow(TRUE) (field d). k() delegates.)
//   AUTH_TOKEN      Lpfr;→Lxuz;  (= "UserToken", same 10-field S,S,S,S,Long,Long,J,Z,J,J
//                    ctor; .a = userId)
//   USER model      Lhfr;→Ljqz;  (= "UserProfile", 32 fields; .a = userId, .D:Z = isGuest)
//   GAME_LIB_REPO   Lp5a;→Lq7e;  (still structural: the ONLY ctor whose params start
//                    (GameLibraryDatabase, Lm62;) — 8 classes take the database first,
//                    only q7e takes the auth interface second)
//   NAVIGATOR       Lfch;→Lw3n;  (ctor (NavBackStack, Lm62;, …); three classes now take
//                    NavBackStack first — p61/q61 are synthetic Compose lambdas — so the
//                    navigator predicate below ALSO asserts params[1] == AUTH_INTERFACE)
// Semantic shift 1: the interface default k()Z no longer reads l().getValue(); it
//   reads d()?.D — i.e. isGuest now comes off the UserProfile row itself, not the
//   derived guest StateFlow. Our fake UserProfile (SyntheticModel zero-fills
//   booleans → D=false) plus the wholesale k() rewrite below both yield "not a
//   guest", and l() (= field e) is still the map-of-profile guest projection, so
//   faking it FALSE stays coherent.
// Semantic shift 2: the real-session flow getter was renamed m()→n() (impl field d;
//   the c()Z default reads n()). IMPL_REAL_SESSION_FLOW updated. The decorator's
//   own n() is a MutableStateFlow(TRUE) already, so patching it is a no-op there.
// Repo userId getter: h()→k() (q7e.k(): token.a trimmed, else profile.a — the only
//   no-arg String method on q7e).
// FakeAuthToken.java / FakeUserAccount.java letters updated to xuz / jqz.
//
// 7.0.0 English (vc144, r8-map-id 0b9909f5…) — re-derived against the 7.0.0
// apktool tree. The auth layer has the IDENTICAL 6.3.1 shape (interface method
// names a..p, impl fields a..i, decorator fields a..g, same getter bodies);
// only the letters moved:
//   AUTH_INTERFACE  Lm62;→Luy1;  (smali_classes4/uy1.smali: abstract b/f/h/l/n/o()
//                    StateFlow, defaults c()Z=n().getValue(), d()Lzh30;=h(),
//                    i()Lxm30;=f(), k()Z = d()?.D, gate a(Lwqh;Function0)Z)
//   AUTH_IMPL       Lt62;→Lbz1;  (smali_classes3/bz1.smali, implements Luy1;, ctor
//                    (Lqg30;Lvz1;Lcz0;Lblz;)V; Lvz1; = the RoomDatabase token source
//                    that builds createFlow("auth_token"); l/h/f/n read fields e/b/c/d)
//   AUTH_DECORATOR  Lh10;→Lix;   (smali_classes4/ix.smali: implements Luy1; and takes
//                    Luy1; in its ctor; l/h/f read e/b/c, n() = d:MutableStateFlow)
//   AUTH_TOKEN      Lxuz;→Lxm30; ("UserToken(userId=", same 10-field ctor)
//   USER model      Ljqz;→Lzh30; ("UserProfile(userId=", same 32 fields, .D = isGuest)
//   GAME_LIB_REPO   Lq7e;→Luef;  (only ctor (GameLibraryDatabase, Luy1;, …))
//   NAVIGATOR       Lw3n;→Lilp;  (only ctor (NavBackStack, Luy1;, …))
//   PROFILE_MODEL   Lfar;→Ld3v;  ("ProfileTabModel(isLoggedIn=", 39 fields, copy
//                    a(Ld3v;…II)Ld3v; with two flag ints)
//   PROFILE_COLLECTOR Ljar;→Lf3v; (FlowCollector over d4v.p0; the isGuest-only copy
//                    loads `const/16 v48, -0x3` + `const/16 v49, 0x1ff`, range
//                    {v6 .. v49}, guest = v8 = start + 2 — the only -0x3 in f3v)
// Repo userId getter renamed k()→g(). It is now located STRUCTURALLY (the repo's
// only no-arg instance method returning String) instead of by name — see below.
// The AppDatabase schema is unchanged (v20; user_account / auth_token DDL
// byte-identical to 6.3.1), and the 7.0 PC Engine plugin (200, schema 50) still
// builds its user/token flows from egggame.db via createFlow("user_account",
// "auth_token") (plugin xjp/yx.java), so the DB seeder (FakeAccountDbSeeder) is
// still required and still matches the schema.
private const val AUTH_DECORATOR         = "Lix;"
private const val AUTH_IMPL              = "Lbz1;"
private const val AUTH_INTERFACE         = "Luy1;"
@Suppress("unused")
private const val AUTH_TOKEN             = "Lxm30;"

// The ONE synthetic user id. Must equal FakeAuthToken.FAKE_USER_ID (which
// FakeUserAccount, FakeAccountDbSeeder and the GOG helpers reuse): on 7.0 the
// library read-key (h() profile .a), the library write-key (repo userId getter
// below), the seeded user_account/auth_token rows AND the Game Library plugin's
// user id (host capability Lhwi;: state().user_id = uy1.h().value?.a, write
// calls check expected_user_id against uy1.d()?.a) all have to be this string.
private const val FAKE_USER_ID = "99999"

// Structural anchors — unobfuscated ctor parameter types, immune to R8 renaming.
private const val GAME_LIB_DATABASE = "Lcom/xiaoji/egggame/game/database/GameLibraryDatabase;"
private const val NAV_BACK_STACK    = "Landroidx/navigation3/runtime/NavBackStack;"

// 6.1.0 impl getters (all `.locals 0`, body = iget-object p0 + return-object p0):
//   l() → field e = GUEST StateFlow<Boolean>        (backs the k()Z default)
//   h() → field b = UserProfile StateFlow<Lhfr;>    (backs the d() default)
//   f() → field c = UserToken   StateFlow<Lpfr;>    (backs the i() default)
//
// 🔧 pre20 POLARITY FIX. Earlier bases (and pre8–pre19) labelled this flow
// "isLoggedIn" and forced it TRUE. On 6.1.0 it is the GUEST flag: yf1's ctor
// builds field e as stateIn(map(userAccountFlow, tag 8), FALSE) and the app's own
// "logged in with a real account" signal lives in m()/c() instead (field d =
// stateIn(combine(userProfile, userToken), FALSE)). Forcing the guest flow TRUE
// therefore made the app a GUEST, and the navigation-layer full-account gate
// (fch.j(): reads k()=l().getValue(); "Navigate intercepted guest for
// full-account key=SteamLogin") dropped the Steam-QR navigation. So this flow is
// now faked FALSE (not a guest) while m()/c() is faked TRUE (has a full account) —
// one coherent "full, non-guest account" identity, not per-gate clamps.
private const val IMPL_IS_GUEST_FLOW = "l"
// h() = the UserProfile StateFlow (field b), backing the interface default
// d()Lhfr;. Faked pre8–pre18, REMOVED in pre19 (judged "off the Bind-Steam
// path" — true for that gate), and RESTORED in pre21 because it is the LIBRARY
// grid's READ-KEY, which is a different consumer entirely:
//   hzi (library VM) collects p5a.M() =
//     transformLatest(rf1.h()) { profile ->
//       SELECT * FROM t_game_library_base WHERE user_id = profile.a }
//   (a5a.invokeSuspend case 0: `String str = hfr.a` is bound as the `?`).
// Left unfaked, h() emitted the REAL DB user_account row, whose user_id is EMPTY
// on our bypassed session, so the grid queried user_id="" and matched nothing —
// while the WRITE path (p5a.h() = returnEarly("99999") below) stored every row
// under "99999". Device-proven: an imported local game sat in
// t_game_library_base under user_id='99999' but never rendered. Faking h() with
// FakeStateFlow.userFlow() (an hfr whose .a = "99999", the SAME constant
// FakeAuthToken and p5a.h() already use) makes read-key == write-key == "99999",
// so the existing row surfaces with no re-import.
private const val IMPL_USER_FLOW         = "h"
private const val IMPL_TOKEN_FLOW        = "f"
// The COMBINED user+token flow, read by the interface default c()Z. Distinct from
// k()Z (isLoggedIn): the ctor builds this one as
//   stateIn(combine(userAccountFlow, authTokenFlow, ...))
// i.e. it asserts BOTH a user AND a token, which is the app's notion of a real
// (non-guest) session. Left unpatched until now on the assumption that it "wasn't
// the login flag" -- true, but it turns out to be the GUEST flag, which is why the
// Profile screen kept saying "Guest Mode" even with the DB correctly seeded and the
// profile override removed.
// 6.3.1: renamed m()→n() (t62 field d = stateIn(combine(b, c), FALSE); Lm62;->c()Z
// reads n()). l()/h()/f() kept their names and field roles (e/b/c).
private const val IMPL_REAL_SESSION_FLOW = "n"

// The GUEST check the navigator gates call. k()Z = l().getValue() (interface
// default on Lrf1;). fch.i()/fch.j() gate on this: j() intercepts navigation to a
// full-account destination when k() is TRUE (guest). Forcing it FALSE (not a
// guest) is what lets the SteamLogin modal through. (Was mislabeled the
// "isLoggedIn" check pre20 and forced TRUE — the exact inversion that self-blocked
// Bind-Steam.)
private const val AUTH_IS_GUEST_METHOD = "k"
// NAV_INTERCEPTOR in 6.0.4 is Liod;, but its a(...) body no longer holds the
// auth check inline — it dispatches to coroutine continuation Lhod;->invokeSuspend
// where the iget+invoke+if-nez pattern actually lives. The apply block below
// is commented out for 6.0.4; if device testing reveals a login-redirect leak
// post-build, switch to option C (hook hod.invokeSuspend) — see GH604_LETTER_MAP.md.
@Suppress("unused")
private const val NAV_INTERCEPTOR        = "Liod;"

// Seeds the Room DB with a synthetic account -- the real gate on 6.1.0.
private const val AUTH_SEED = "Lcom/xj/winemu/login/BhAuthSeed;"
private const val FAKE_STATE_FLOW = "Lapp/revanced/extension/gamehub/login/FakeStateFlow;"

// -------------------------------------------------------------------------
// ProfileTab (Home > Profile) state — the ACTUAL Bind-Steam gate on 6.1.0.
//
//   PROFILE_MODEL     Lgek;  "ProfileTabModel". Its toString proves the field
//                     roles: .a = isLoggedIn, .b = isGuest.
//   PROFILE_COLLECTOR Lhfk;  the FlowCollector.emit() that reduces the auth
//                     StateFlows into PROFILE_MODEL (one packed-switch case per
//                     source flow). NOT pinned by letter below — located by the
//                     copy-mask literal instead.
//
// The gate (ofk, "ClickBindSteam") reads gek.b directly:
//   iget-boolean vN, Lgek;->b:Z  +  if-eqz -> real bind r()  /  else guest no-op.
// Device log: "HomeProfile: ProfileTab ClickBindSteam loggedIn=true guest=true".
//
// gek.b's SOLE writer is the emit() branch that copies one unboxed Boolean (from
// the auth guest StateFlow, rf1.l()) into Gek.a(state, ...) as arg2. That copy
// call's flags int is 0xFFFFFFD: every field is kept from the old state EXCEPT
// bit 1 (0x2 = arg2 = field b = isGuest), which is applied from the argument.
// The mask is unique to this branch, so it is our structural anchor.
//
// 6.3.1: PROFILE_MODEL Lgek;→Lfar; ("ProfileTabModel(isLoggedIn=", ", isGuest=" —
// still fields a/b). The model grew to 35 fields, so its copy `Lfar;->a(...)` now
// carries TWO flag ints (…ZZZII). The isGuest-only copy therefore passes
// flags1 = -0x3 (every bit set except bit 1 = arg2 = field b) and flags2 = 0x1f.
// GUEST_COPY_MASK is now -3 (`const/16 v45, -0x3`, smali_classes4/jar.smali:3625,
// the ONLY -0x3 literal in that class; the copy follows at :3743 as
// invoke-static/range {v8 .. v46} → guest arg = v10 = start + 2, unchanged).
// PROFILE_COLLECTOR Lhfk;→Ljar; (FlowCollector over sar.U, the ProfileTab VM's
// MutableStateFlow<far>). Because -3 is a far more common literal than 0xFFFFFFD,
// the emit() predicate below additionally requires an invoke of PROFILE_MODEL.a.
// 7.0.0: Lfar;→Ld3v; / Ljar;→Lf3v; (see the 7.0.0 block above).
private const val PROFILE_MODEL   = "Ld3v;"
@Suppress("unused")
private const val PROFILE_COLLECTOR = "Lf3v;"
private const val GUEST_COPY_MASK = -3L
// =========================================================================

@Suppress("unused")
val bypassLoginPatch = bytecodePatch(
    name = "Bypass login",
    description = "Bypasses the login requirement by replacing the auth-session StateFlow getters with synthetic always-true / always-non-null values, plus short-circuiting the navigator gates and the navigation interceptor.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    // This patch injects calls into our extension (FakeStateFlow, FakeAuthToken,
    // BhAuthSeed) but never declared the dependency that actually bundles the
    // extension into the APK -- it worked only because some OTHER selected patch
    // happened to pull it in. That is the same latent coupling found in the Explore
    // patch, and on 6.1.0 (where many bytecode patches fail) it is exactly how you
    // get "patch succeeded, runtime no-op". Declared explicitly.
    dependsOn(sharedGamehubExtensionPatch)

    apply {
        // -----------------------------------------------------------------
        // SEED THE DATABASE — the actual gate on 6.1.0.
        //
        // Device-proven: faking the auth interface's getters is NOT enough. The
        // auth impl builds its StateFlows from the Room `user_account` /
        // `auth_token` tables (FlowUtil.createFlow), and the Library consumes
        // DB-derived state — so with an empty DB it renders "Log in to view your
        // game library" no matter how convincing the accessors are. Hand-seeding
        // one row into each table unlocked the Library instantly.
        //
        // Anchored on the application class, whose name is NOT obfuscated
        // (com.xiaoji.egggame.AndroidApp) — the same anchor DisableMobPushPatch
        // has used across every base. onCreate runs before anything queries the
        // library, and the seeder itself polls because Room creates the file
        // lazily. p0 is the Application, i.e. a Context.
        //
        // The accessor patches below are KEPT as belt-and-braces: they are
        // device-proven to execute, and if a future base changes how the DB is
        // read they may carry the bypass on their own.
        // -----------------------------------------------------------------
        // 🚨 DB SEEDING IS DISABLED — IT CORRUPTED THE DATABASE ON DEVICE.
        //
        // pre14-pre16 shipped a seeder that opened egggame.db with the FRAMEWORK
        // SQLite (android.database.sqlite.SQLiteDatabase). Room 3 does not use the
        // framework SQLite: it ships its own BUNDLED engine
        // (androidx.sqlite.driver.bundled). Two different SQLite implementations
        // writing the same WAL-mode file produced, on device:
        //
        //   FATAL EXCEPTION: android.database.SQLException: Error code: 11,
        //   message: database disk image is malformed
        //       at androidx.sqlite.driver.bundled.BundledSQLiteStatementKt.nativeReset
        //
        // The app crashed on first launch after install and worked on relaunch only
        // because Room recovered the file. That is data corruption, not a cosmetic
        // crash, and it is not an acceptable cost for a login bypass.
        //
        // The seeder's own safety rules covered the wrong risk: they guarded against
        // CREATING the database, and said nothing about which SQLite implementation
        // writes it. BhAuthSeed is left in the tree (unreferenced) with that lesson
        // recorded, in case a bundled-driver rewrite is ever wanted.
        //
        // Not re-enabling without: using androidx.sqlite's BUNDLED driver so exactly
        // one engine touches the file, plus an on-device integrity_check afterwards.

        // -----------------------------------------------------------------
        // AUTH_IMPL.l() — GUEST StateFlow getter (field e). ⚠️ NOT isLoggedIn.
        //
        // Original body: `iget-object p0, p0, AUTH_IMPL->e:StateFlow` + return.
        // yf1's ctor builds field e as
        //   stateIn(map(createFlow(user_account, auth_token), tag 8), FALSE)
        // i.e. a Boolean projection of the user row = isGuest, default FALSE.
        //
        // pre20: fake it FALSE (boolFalse), not TRUE. This is the SOURCE of the
        // fix — it makes k()=l().getValue()=false, which:
        //   • passes the nav-layer full-account gate (fch.j(): intercepts when
        //     k() is TRUE) so SteamLogin is not dropped;
        //   • feeds the ProfileTab reducer (hfk reads rf1.k()) so gek.b (isGuest)
        //     reduces to false and Bind-Steam takes the real-bind path.
        // The login-skip does NOT ride this flow — it rides m()/c() (faked TRUE
        // below) — so making guest false does not re-introduce the login wall.
        // The helper handles StateFlow construction so we don't grow `.locals`.
        // -----------------------------------------------------------------
        firstMethod {
            definingClass == AUTH_IMPL && name == IMPL_IS_GUEST_FLOW
        }.apply {
            removeInstruction(0) // iget-object p0, p0, $AUTH_IMPL->e:StateFlow
            removeInstruction(0) // return-object p0
            // .locals is 0 in the original; we only use p0 so no register grow.
            addInstructions(
                0,
                """
                    invoke-static {}, $FAKE_STATE_FLOW->boolFalse()Ljava/lang/Object;
                    move-result-object p0
                    return-object p0
                """,
            )
        }

        // -----------------------------------------------------------------
        // ProfileTab isGuest belt-and-suspenders (pre19; KEPT in pre20).
        //
        // The Bind-Steam gate (ofk, "ClickBindSteam") reads gek.b == isGuest
        // directly and branches: isGuest -> a no-op guest prompt; else -> r(),
        // the real store bind. Device log: "ClickBindSteam loggedIn=true
        // guest=true", tap does nothing.
        //
        // gek.b is written in exactly one place: the ProfileTab reducer's
        // FlowCollector.emit() branch that copies the auth guest signal (rf1.k(),
        // = l().getValue()) into Gek.a(oldState, ..., flags=0xFFFFFFD). In that
        // copy the flags keep every field EXCEPT bit 1 (arg2 = isGuest), which is
        // taken from the passed register. Forcing that register to 0 makes every
        // emitted ProfileTabModel isGuest=false.
        //
        // ⚠️ pre20 makes this REDUNDANT but keeps it deliberately. Now that the
        // SOURCE guest flow (AUTH_IMPL.l() = boolFalse) and the k() seam are FALSE,
        // the reducer already emits gek.b=false — this clamp no longer contradicts
        // the source (as it did in pre19, which forced l()/k() TRUE and then
        // clamped here), it merely reinforces it. Kept as belt-and-suspenders: if a
        // future base changes how the reducer reads the guest signal, this still
        // pins isGuest=false at the single write site. Costs one const.
        //
        // Anchored structurally on the unique copy-mask literal, not on the
        // R8 letters of the collector or its emit index.
        // -----------------------------------------------------------------
        firstMethod {
            name == "emit" &&
                parameterTypes.size == 2 &&
                implementation?.instructions?.any {
                    (it as? WideLiteralInstruction)?.wideLiteral == GUEST_COPY_MASK
                } == true &&
                // 6.3.1: the mask is -3, which other emit() bodies may also load —
                // require the ProfileTabModel copy call in the same method.
                implementation?.instructions?.any {
                    it.opcode == Opcode.INVOKE_STATIC_RANGE &&
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == PROFILE_MODEL && ref.name == "a"
                        } == true
                } == true
        }.apply {
            val maskIdx = indexOfFirstLiteralInstructionOrThrow(GUEST_COPY_MASK)
            // The Gek.a(...) copy is the first range-invoke after the mask load.
            val copyIdx = indexOfFirstInstructionOrThrow(maskIdx) {
                opcode == Opcode.INVOKE_STATIC_RANGE &&
                    getReference<MethodReference>()?.let {
                        it.definingClass == PROFILE_MODEL && it.name == "a"
                    } == true
            }
            // Gek.a(Gek state, Z isLoggedIn, Z isGuest, ...): the range starts at
            // p0=state, so p2 (isGuest, field b) is startRegister + 2.
            val guestReg =
                getInstruction<RegisterRangeInstruction>(copyIdx).startRegister + 2
            addInstructions(copyIdx, "const v$guestReg, 0x0")
        }

        // -----------------------------------------------------------------
        // AUTH_IMPL.e() — current-user StateFlow getter.
        //
        // ❌ OVERRIDE REMOVED in pre19. h() backs the interface default
        // d()Lhfr; (UserProfile). The prior fix (d3ea3720) faked this flow so
        // d()'s UserProfile.isGuest (Lhfr;->z) would read false, on the theory
        // that the Bind-Steam gate consulted it. It does NOT: the gate reads
        // ProfileTabModel.isGuest (gek.b), fed by rf1.l() through the collector
        // patched above — the d()/UserProfile path is never on it. And the
        // decorator copy of it (Llm;) is off-path too: Koin binds Lrf1; -> Lyf1;
        // (ia4.smali:84), so the ProfileTab never holds the Llm; instance.
        // The override was therefore dead code and is gone; the token,
        // isLoggedIn and real-session flow patches below remain.
        // -----------------------------------------------------------------
        // AUTH_IMPL.f() — UserToken StateFlow getter. NEW EDIT FOR 6.1.0.
        //
        // On 6.0.x the token was only reachable through the interface's
        // default accessor, so patching that accessor was sufficient. On
        // 6.1.0 the token is its own StateFlow on the impl, and the default
        // `i()Lpfr;` simply reads it. Patching the flow at source covers BOTH
        // `i()` callers and anything collecting the flow directly — which the
        // old shape could not reach.
        // -----------------------------------------------------------------
        // AUTH_IMPL.m() — the combined user+token "real session" flow behind c()Z.
        firstMethod {
            definingClass == AUTH_IMPL && name == IMPL_REAL_SESSION_FLOW
        }.apply {
            removeInstruction(0) // iget-object p0, p0, $AUTH_IMPL->d:StateFlow
            removeInstruction(0) // return-object p0
            addInstructions(
                0,
                """
                    invoke-static {}, $FAKE_STATE_FLOW->boolTrue()Ljava/lang/Object;
                    move-result-object p0
                    return-object p0
                """,
            )
        }

        firstMethod {
            definingClass == AUTH_IMPL && name == IMPL_TOKEN_FLOW
        }.apply {
            removeInstruction(0) // iget-object p0, p0, $AUTH_IMPL->c:StateFlow
            removeInstruction(0) // return-object p0
            addInstructions(
                0,
                """
                    invoke-static {}, $FAKE_STATE_FLOW->tokenFlow()Ljava/lang/Object;
                    move-result-object p0
                    return-object p0
                """,
            )
        }

        // -----------------------------------------------------------------
        // AUTH_IMPL.h() — UserProfile StateFlow getter (field b). RESTORED pre21.
        //
        // This is the LIBRARY GRID's read-key (see IMPL_USER_FLOW note above):
        // hzi collects p5a.M() = transformLatest(rf1.h()){ profile -> query
        // t_game_library_base WHERE user_id = profile.a }. Unfaked, profile.a was
        // "" and the grid matched none of the rows the save path had written under
        // p5a.h()="99999". userFlow() emits an hfr with .a="99999" so read-key ==
        // write-key. Same 2-instruction .locals-0 shape as l()/m()/f().
        // -----------------------------------------------------------------
        firstMethod {
            definingClass == AUTH_IMPL && name == IMPL_USER_FLOW
        }.apply {
            removeInstruction(0) // iget-object p0, p0, $AUTH_IMPL->b:StateFlow
            removeInstruction(0) // return-object p0
            addInstructions(
                0,
                """
                    invoke-static {}, $FAKE_STATE_FLOW->userFlow()Ljava/lang/Object;
                    move-result-object p0
                    return-object p0
                """,
            )
        }

        // -----------------------------------------------------------------
        // GAME_LIB_REPO userId getter (name == GAME_LIB_REPO_USERID_METHOD).
        //
        // Returns the user-id string used by Save (xm7.u in 6.0.0 / hp7
        // equivalent in 6.0.1 / uu7.v in 6.0.2) to filter library queries.
        // Pinning it to "99999" matches the synthetic identity used
        // elsewhere. Method name was `f()` in 6.0.0/6.0.1 and renamed to
        // `e()` in 6.0.2; the parameterTypes/returnType filter prevents an
        // accidental match against a same-named overload.
        // -----------------------------------------------------------------
        // -----------------------------------------------------------------
        // THE DECORATOR — same three StateFlow getters, same 2-instruction shape
        // (`.locals 0` / iget-object p0 / return-object p0), but reading its own
        // fields (l()->e, h()->b, f()->c). This is the instance the UI consumes,
        // so WITHOUT these three edits the whole patch is a no-op on the library
        // screen even though it applies cleanly. See the AUTH_DECORATOR note above.
        //
        // Both layers are patched deliberately: whichever instance a given consumer
        // holds, it now yields synthetic values.
        // -----------------------------------------------------------------
        listOf(
            // GUEST flow -> FALSE (not a guest); real-session/full-account -> TRUE.
            IMPL_IS_GUEST_FLOW to "boolFalse",
            IMPL_REAL_SESSION_FLOW to "boolTrue",
            // IMPL_USER_FLOW ("h") RESTORED pre21 — it is the library grid's
            // read-key (p5a.M() -> rf1.h() -> UserProfile.a). userFlow() carries
            // hfr.a="99999" to match the write-key p5a.h()="99999". Patched on the
            // decorator too: whichever rf1 instance a consumer holds must agree, and
            // p5a's injected `b` may be either the impl or this wrapper.
            IMPL_USER_FLOW to "userFlow",
            IMPL_TOKEN_FLOW to "tokenFlow",
        ).forEach { (getterName, helper) ->
            firstMethod {
                definingClass == AUTH_DECORATOR &&
                    name == getterName &&
                    parameterTypes.isEmpty() &&
                    returnType == "Lkotlinx/coroutines/flow/StateFlow;"
            }.apply {
                removeInstruction(0) // iget-object p0, p0, $AUTH_DECORATOR-><field>
                removeInstruction(0) // return-object p0
                addInstructions(
                    0,
                    """
                        invoke-static {}, $FAKE_STATE_FLOW->$helper()Ljava/lang/Object;
                        move-result-object p0
                        return-object p0
                    """,
                )
            }
        }

        // GAME_LIB_REPO is located structurally: the only class whose constructor
        // takes the unobfuscated GameLibraryDatabase. Its userId getter is still
        // named h() on 6.1.0, and its body was verified as
        //   iget b:AUTH_INTERFACE -> invoke-interface i()AUTH_TOKEN -> iget AUTH_TOKEN.a
        // ⚠️ GameLibraryDatabase alone is NOT unique — 8 classes take it as their
        // first ctor param on 6.1.0 (aqb, bif, g1a, ic9, p5a, qhf, xf9, yhf), and
        // `firstMethod` returns the FIRST match, which is not the repo. That mistake
        // failed as "Required value was null" from the userId lookup below, several
        // steps removed from the actual cause. The (database, AUTH_INTERFACE) PAIR is
        // what identifies the repo uniquely — only p5a takes the auth interface second.
        // `.toString()` because dexlib2 exposes parameterTypes as CharSequence, which
        // does not compare equal to a String literal.
        val gameLibRepoClass = firstMethod {
            name == "<init>" &&
                parameterTypes.size >= 2 &&
                parameterTypes[0].toString() == GAME_LIB_DATABASE &&
                parameterTypes[1].toString() == AUTH_INTERFACE
        }.definingClass

        // 7.0.0: the getter was renamed again (6.3.1 k() → 7.0.0 g()). Its identity is
        // structural — the repo's ONLY no-arg instance method returning String (it
        // reads b:AUTH_INTERFACE → i() → token.a, else the profile id) — so match on
        // that instead of the name. Exactly one such method exists on 6.3.1 and 7.0.0.
        firstMethod {
            definingClass == gameLibRepoClass &&
                parameterTypes.isEmpty() &&
                returnType == "Ljava/lang/String;" &&
                !com.android.tools.smali.dexlib2.AccessFlags.STATIC.isSet(accessFlags) &&
                implementation?.instructions?.any {
                    it.opcode == Opcode.INVOKE_INTERFACE &&
                        it.getReference<MethodReference>()?.definingClass == AUTH_INTERFACE
                } == true
        }.returnEarly(FAKE_USER_ID)

        // -----------------------------------------------------------------
        // AUTH_INTERFACE.f() — default method returning the auth-token
        // wrapper (10-field data class).
        //
        // Original body (6 instructions): invoke-interface d() →
        // move-result-object → invoke-interface getValue() →
        // move-result-object → check-cast AUTH_TOKEN → return-object.
        //
        // Replace with `FakeAuthToken.get() as AUTH_TOKEN` so direct
        // callers (the various lambdas that read the auth-token's a/b
        // fields directly) see a consistent synthetic identity.
        // -----------------------------------------------------------------
        // ⚠️ 6.1.0: the old edit here patched AUTH_INTERFACE."f" as the token
        // accessor. On 6.1.0 `f()` is the ABSTRACT StateFlow getter and the token
        // accessor is the `i()Lpfr;` default — so that edit would now target the
        // wrong member entirely (and an abstract method has no body to rewrite).
        // It is intentionally gone: the token is instead faked at source by the
        // AUTH_IMPL.f() StateFlow patch above, which `i()` reads. That covers both
        // `i()` callers and direct flow collectors, which the old shape could not.

        // -----------------------------------------------------------------
        // AUTH_INTERFACE.k()Z — the GUEST check the navigator gates dispatch to.
        //
        // k() is a DEFAULT method on Lrf1; whose body is `l().getValue()` — so it
        // reports GUEST, not isLoggedIn. The navigator reads it directly:
        //   fch.i(): `if (keyReq && this.b.k()) j(key)`   (routes guests aside)
        //   fch.j(): `if (!k()) return false; … return a(...) || k()`
        //            → returns TRUE (⇒ "Navigate intercepted guest for
        //              full-account", navigation dropped) exactly when k() is TRUE.
        //
        // pre20 forces it to 0 (NOT a guest). Forcing it to 1 — as every prior base
        // did under the "isLoggedIn" mislabel — is precisely what made j() intercept
        // and swallow the SteamLogin modal. This is belt-and-braces with the
        // AUTH_IMPL.l() = boolFalse source patch above (k()'s own body reads
        // l().getValue(), already false once l() is faked); both layers are kept so
        // that if either anchor breaks on a future base the guest flag still reads
        // false. It does NOT affect login-skip, which rides c()/m() (faked TRUE),
        // a separate seam.
        //
        // Safe because AUTH_IMPL does NOT override k() (it implements only the
        // abstract members), so every invoke-interface k()Z lands on this body; and
        // the decorator's k() delegates to the wrapped instance's k(), inheriting it.
        // -----------------------------------------------------------------
        // NAVIGATOR is still resolved+asserted below so a future reshuffle that
        // removes the navigator seam fails loudly rather than shipping unguarded.
        firstMethod {
            definingClass == AUTH_INTERFACE &&
                name == AUTH_IS_GUEST_METHOD &&
                parameterTypes.isEmpty() &&
                returnType == "Z"
        }.apply {
            // Original body: invoke-interface l() -> getValue() -> check-cast
            // Boolean -> booleanValue -> return. Replace wholesale with `false`.
            // `.locals 0` in the original, and p0 is the receiver, so use p0 as the
            // return register to avoid growing the register count.
            repeat(implementation?.instructions?.count() ?: 0) { removeInstruction(0) }
            addInstructions(
                0,
                """
                    const/4 p0, 0x0
                    return p0
                """,
            )
        }

        // -----------------------------------------------------------------
        // 7.0.0: token manager onTokenInvalid → no-op.
        //
        // On a 401 with an invalid token the host deletes the current auth_token
        // row (7.0.0 La02;->b(Lru20;)Object: `DELETE FROM auth_token WHERE user_id
        // = ?` via an Luu0; lambda, else `DELETE FROM auth_token` via Lmb;), which
        // wipes the seeded synthetic token; the seeder only re-adds it within 60 s,
        // and anything keyed on the session in between sees "no user". Return
        // Unit at entry instead (the PC plugin's own copy, xjp/hy.b, is patched in
        // our plugin build). The class is the only one whose ctor takes
        // (AUTH_INTERFACE, <the token source AUTH_IMPL also takes>, …) — 7.0.0
        // La02;-><init>(Luy1;Lvz1;Lowx;)V — and b is its 1-param method that reads
        // AUTH_INTERFACE.i() and runs two DBUtil.performSuspending writes.
        // 6.3.1 had the same in Ls72;->b(Lx0z;) (never patched there).
        // -----------------------------------------------------------------
        val tokenSource = firstMethod {
            definingClass == AUTH_IMPL && name == "<init>" && parameterTypes.size >= 2
        }.parameterTypes[1].toString()
        val tokenManager = firstMethod {
            name == "<init>" &&
                parameterTypes.size == 3 &&
                parameterTypes[0].toString() == AUTH_INTERFACE &&
                parameterTypes[1].toString() == tokenSource
        }.definingClass
        firstMethod {
            definingClass == tokenManager &&
                parameterTypes.size == 1 &&
                returnType == "Ljava/lang/Object;" &&
                implementation?.instructions?.let { ins ->
                    ins.any {
                        it.opcode == Opcode.INVOKE_INTERFACE &&
                            it.getReference<MethodReference>()?.let { r ->
                                r.definingClass == AUTH_INTERFACE && r.name == "i"
                            } == true
                    } && ins.count {
                        it.opcode == Opcode.INVOKE_STATIC &&
                            it.getReference<MethodReference>()?.name == "performSuspending"
                    } >= 2
                } == true
        }.addInstructions(
            0,
            """
                sget-object v0, Lkotlin/Unit;->INSTANCE:Lkotlin/Unit;
                return-object v0
            """,
        )

        // NAVIGATOR is still resolved (and asserted to exist) so that a future base
        // reshuffle that removes the navigator seam fails loudly here rather than
        // silently shipping a build with an unguarded login path.
        // NavBackStack as first ctor param IS unique on 6.1.0 (only the navigator),
        // unlike GameLibraryDatabase above.
        // 6.3.1: no longer unique — two synthetic Compose lambdas (p61, q61) also
        // take NavBackStack first. The navigator (w3n) is the only one that takes
        // the auth interface second, so assert the (NavBackStack, AUTH_INTERFACE)
        // pair, mirroring the repo lookup above.
        firstMethod {
            name == "<init>" &&
                parameterTypes.size >= 2 &&
                parameterTypes[0].toString() == NAV_BACK_STACK &&
                parameterTypes[1].toString() == AUTH_INTERFACE
        }

        // -----------------------------------------------------------------
        // NAV_INTERCEPTOR.a(...) — SKIPPED FOR 6.0.4.
        //
        // In 6.0.0–6.0.2 this class held the auth check inline (iget +
        // invoke-interface a()Z + if-nez + new-instance redirect). In 6.0.4
        // Liod;->a(Lrdb;Lzzn;Laem;)V builds a coroutine continuation Lhod;
        // and dispatches to it; the pattern this block looks for now lives
        // in Lhod;->invokeSuspend instead, with a continuation state-machine
        // register window. Hooking that requires a different edit shape
        // (option C in GH604_LETTER_MAP.md). For now skip and rely on:
        //   - AUTH_IMPL h/e/d returning fake StateFlows
        //   - NAVIGATOR i/r gates short-circuiting
        //   - GAME_LIB_REPO.e returning "99999"
        //   - is0.f / AUTH_INTERFACE.f returning the fake token
        // If device testing surfaces a login-redirect leak that the above
        // doesn't cover, implement option C against Lhod;->invokeSuspend.
        // -----------------------------------------------------------------
        // 6.0.4 TODO: re-enable via option C if needed.
        // firstMethod {
        //     definingClass == NAV_INTERCEPTOR && name == "a"
        // }.apply {
        //     val igetIdx = indexOfFirstInstructionOrThrow {
        //         opcode == Opcode.IGET_OBJECT &&
        //             getReference<FieldReference>()?.let {
        //                 it.name == "a" && it.definingClass == NAV_INTERCEPTOR
        //             } == true
        //     }
        //     val reg = (getInstruction(igetIdx) as TwoRegisterInstruction).registerA
        //     removeInstruction(igetIdx + 2) // move-result vN
        //     removeInstruction(igetIdx + 1) // invoke-interface AUTH_INTERFACE->a()Z
        //     addInstructions(
        //         igetIdx + 1,
        //         """
        //             const/4 v$reg, 0x1
        //         """,
        //     )
        // }
    }
}
