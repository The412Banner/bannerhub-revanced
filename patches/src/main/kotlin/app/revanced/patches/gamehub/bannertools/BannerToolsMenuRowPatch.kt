package app.revanced.patches.gamehub.bannertools

import app.revanced.patcher.extensions.addInstructions
import app.revanced.patcher.patch.bytecodePatch
import app.revanced.patches.gamehub.GAMEHUB_PACKAGE
import app.revanced.patches.gamehub.GAMEHUB_VERSION
import app.revanced.patches.gamehub.common.listMenuBuilder
import app.revanced.patches.gamehub.common.menuGameIdCapturePatch
import app.revanced.patches.gamehub.common.moreMenuBuilder
import app.revanced.patches.gamehub.common.tileMenuBuilder
import app.revanced.patches.gamehub.components.componentManagerManifestPatch
import app.revanced.patches.gamehub.vibration.vibrationMenuRowPatch
import app.revanced.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

// =========================================================================
// "Banner Tools" — single per-game menu row that consolidates the four
// previously-standalone BannerHub rows (PC Vibration, GPU Spoof, Renderer,
// Show Game ID) into one entry. Click opens an AlertDialog whose 4 items
// dispatch into the existing per-feature handlers — so all settings
// activities / dialogs / prefs are reused unchanged.
//
// Structural clone of GpuSpoofMenuRowPatch — same 3 injection sites:
//   1. Game-details More Menu     — Lx57;->a(Lf37;Lpo7;Lv83;I)V (Liae rows)
//   2. Library-tile popup (ted.f) — 7-arg, Lscd rows via Lqs2;->H
//   3. Library-list popup (Lpzc;->j0) — Lz4e(Lell,Lnw6,int) rows
//
// Injection 3 uses an Lell sentinel key "string:bh_banner_tools_label"
// that the SINGLE shared Lxd3;->l1 resolver hook (owned by
// vibrationMenuRowPatch's BhMenuRowClick.maybeResolveCustomLabel) maps to
// the literal "Banner Tools". dependsOn(vibrationMenuRowPatch) guarantees
// that hook is applied; a second l1 head-block would ANR cold start
// (regression observed 2026-05-17), so we never inject our own.
//
// On the feature/banner-tools-menu branch, the 4 standalone *MenuRow
// patches are wrapped in `if (false)` — their row injections do not run,
// only the resolver hook (in vibration) does. This patch then renders the
// sole BannerHub-added row at each of the 3 sites.
// =========================================================================

// 6.0.7: More-Menu row data Liae→Ltyc; list builder (kotlin ListBuilder,
// implements java.util.List) Lx9d→Lj3c.
// 6.0.8 (shared keystone More-Menu map): ROW_DATA Ltyc;->Lwyc;, LIST_BUILDER
// Lj3c;->Lm3c; (a37.a calls Lm3c;->add; Lny2;->C returns Lm3c;). Llp0;->R and
// Lny2;->C class+method UNCHANGED on 608 (patch doesn't check their return types).
// 6.0.9 (shared keystone map): ROW_DATA Lwyc;->Luhd;, LIST_BUILDER Lm3c;->Lbmc;
// (lc7.a calls Lbmc;->add ×12; xdc.b0 finalizes via Lv33;->u(List)Lbmc;). M2
// collector Llp0;->R([Object)List → Lxq0;->a0([Object)ArrayList (name R→a0); M3
// finalize Lny2;->C → Lv33;->u. Patch checks neither's return type.
// 6.3.1 (~/gh631-apktool-d, keystone map in MenuGameIdCapturePatch): ROW_DATA
// Luhd;->Lcpm;(DrawableResource,String,Function1) ×12 in Lwhd;->a. The list
// builder is no longer a lettered class: whd.a does CollectionsKt.createListBuilder()
// → java.util.List.add(Object)Z (invoke-INTERFACE ×13) → CollectionsKt.build(List).
// M2 (Lxmk;->f) collects rows via CollectionsKt.listOfNotNull([Object)List; M3
// (Lbp20;->v) finalizes via CollectionsKt.build(List)List. All three collector
// anchors are now un-obfuscated kotlin stdlib names → stable across R8 reshuffles.
// 7.0.0: the three builders are located by MenuSites (string anchors), so the
// ROW_DATA letter is gone; the collector anchors stay the stdlib names above.
private const val COLLECTIONS   = "Lkotlin/collections/CollectionsKt;"
private const val CLICK_HANDLER =
    "Lcom/xj/winemu/bannertools/BhBannerToolsMenuRowClick;"

@Suppress("unused")
val bannerToolsMenuRowPatch = bytecodePatch(
    name = "Banner Tools menu row",
    description = "Adds a single 'Banner Tools' row to GameHub's per-game " +
        "menus. Tapping it opens a dialog with PC Vibration / GPU Spoof / " +
        "Renderer / Show Game ID entries that dispatch into the existing " +
        "per-feature handlers. Replaces the 4 standalone BannerHub rows " +
        "to keep the per-game menu short.",
) {
    compatibleWith(GAMEHUB_PACKAGE(GAMEHUB_VERSION))
    // vibrationMenuRowPatch owns the SINGLE Lxd3;->l1 resolver head-block
    // (BhMenuRowClick.maybeResolveCustomLabel) that resolves our Injection-3
    // sentinel key. menuGameIdCapturePatch populates BhMenuGameId so the
    // per-feature handlers' invoke() can read the active gameId.
    // bannerToolsDrawablesPatch ships the bh_bt_* vector drawables that the
    // dialog tile row inflates via Resources.getIdentifier().
    // componentManagerManifestPatch registers the two activities behind the
    // "Components" tile (a dead-launch of an unregistered Activity would
    // crash the dialog's dispatch).
    dependsOn(
        menuGameIdCapturePatch,
        vibrationMenuRowPatch,
        bannerToolsDrawablesPatch,
        componentManagerManifestPatch,
    )

    apply {
        // ── Injection 1: game-details More Menu (6.0.7 Lc37;->a) ────────────
        // 6.0.4 Lx57;->a(Lf37;Lpo7;Lv83;I)V → Lc37;->a(Lf17;ILev6;Ljh7;Leh3;I)V
        // (Steam restructure; row ctor Liae(Lo05,String,Lpw6)→Ltyc(Ln55,
        // String,Lgv6); 6.0.4 Lwhl;->S label sget anchor dropped). The Ltyc
        // ctor anchor uniquely picks c37 (param sig is shared by su/v90 too).
        // 6.3.1: Lwhd;->a(Lwed;ILkotlin/jvm/functions/Function0;ZLj0e;Composer;I)V
        // (same anchor as the keystone). Rows go through a kotlin buildList:
        // createListBuilder() → List.add ×13 (every one inside a per-row gate)
        // → CollectionsKt.build(vBuilder). We inject right BEFORE that single
        // unconditional build() call, so our row is appended regardless of
        // which native rows were gated off (the old "after the last add()"
        // site sat inside the last row's if-block).
        // 7.0.0: Lg7e;->a (keystone site 1, MenuSites.moreMenuBuilder()). Still a
        // buildList: createListBuilder() → List.add ×10 → one unconditional
        // CollectionsKt.build(v10) at g7e.smali:5075, right before which we inject.
        val menuMethod = moreMenuBuilder()

        val instructions = menuMethod.implementation!!.instructions.toList()
        val buildIdx = instructions.indexOfLast { ins ->
            ins.opcode == Opcode.INVOKE_STATIC &&
                (ins as? ReferenceInstruction)?.getReference<MethodReference>()
                    ?.let {
                        it.definingClass == COLLECTIONS &&
                            it.name == "build" &&
                            it.parameterTypes.toList() == listOf("Ljava/util/List;")
                    } == true
        }
        require(buildIdx >= 0) {
            "BannerToolsMenuRowPatch: no CollectionsKt.build(List) in menu method body"
        }
        // The list builder is the sole argument register of build() — either
        // invoke form, depending on how high R8 allocated the register.
        val builderReg = when (val buildIns = instructions[buildIdx]) {
            is FiveRegisterInstruction -> buildIns.registerC
            is RegisterRangeInstruction -> buildIns.startRegister
            else -> error("BannerToolsMenuRowPatch: unexpected build() invoke form ${buildIns.opcode}")
        }
        // 7.0.0: inject AFTER build()'s move-result, on the finished list. A call
        // inserted BEFORE build() is skipped on the imported-game path: the
        // branch label (:goto_67 at g7e.smali a:5070) stays on the build
        // instruction, so jumps to it bypass anything placed in front of it
        // (device-proven pre11: no row, no log). Nothing branches between
        // build() and its move-result-object.
        val moveRes = instructions[buildIdx + 1]
        require(moveRes.opcode == Opcode.MOVE_RESULT_OBJECT) {
            "BannerToolsMenuRowPatch: expected move-result-object after build()"
        }
        val resultReg = (moveRes as OneRegisterInstruction).registerA
        val site1Call = if (resultReg <= 15) {
            "invoke-static {v$resultReg}, $CLICK_HANDLER->withBannerToolsRow(Ljava/lang/Object;)Ljava/util/List;"
        } else {
            "invoke-static/range {v$resultReg .. v$resultReg}, $CLICK_HANDLER->withBannerToolsRow(Ljava/lang/Object;)Ljava/util/List;"
        }
        menuMethod.addInstructions(
            buildIdx + 2,
            """
                $site1Call
                move-result-object v$resultReg
            """.trimIndent(),
        )

        // ── Injection 2: library-tile popup (6.0.7 Ly7c;->f) ───────────────
        // 6.0.4 Lted;->f(Lued;..Lv83;I)V → Ly7c;->f(Lz7c;Lgv6;Lev6;ZLfyc;Leh3;I)V
        // (same method name f, 7-arg shape). Rows: Lscd→Lg6c (×5). The 6.0.4
        // asList collector Lqs2;->H([Object)List is GONE — 6.0.7 builds the
        // row list via filled-new-array {…},[Lg6c; then Llp0;->R([Object)
        // ArrayList. We inject right after that R() call (same shape as the
        // old Lqs2;->H site: move-result-object holds the row list).
        // 6.3.1: Lxmk;->f(Lymk;Function1;Function0;ZModifier;Composer;I)V (keystone
        // M2). Tile rows Lxoc;→Lblk;(String,String,Function0,DrawableResource) ×5,
        // collected via CollectionsKt.listOfNotNull([Object)List (the lettered
        // Lxq0;->a0 collector is gone). We inject right after that call's
        // move-result-object, same shape as before.
        // 7.0.0: Lpwm;->f (keystone site 2, MenuSites.tileMenuBuilder()). The tile
        // list is now listOf(settingsRow) + listOfNotNull(row, row, row, row): our
        // row is appended to the listOfNotNull group (pwm.smali f+1821, result v3,
        // then CollectionsKt.plus(v2, v3)), so it still lands at the end.
        val libraryMenuMethod = tileMenuBuilder()

        val libInstructions = libraryMenuMethod.implementation!!.instructions.toList()
        val arraysAsListIdx = libInstructions.indexOfFirst { ins ->
            ins.opcode == Opcode.INVOKE_STATIC &&
                (ins as? ReferenceInstruction)?.getReference<MethodReference>()
                    ?.let {
                        it.definingClass == COLLECTIONS && it.name == "listOfNotNull" &&
                            it.parameterTypes.toList() == listOf("[Ljava/lang/Object;")
                    } == true
        }
        require(arraysAsListIdx >= 0) {
            "BannerToolsMenuRowPatch: CollectionsKt.listOfNotNull row-list build not found in xmk.f()"
        }
        val moveResultIns = libInstructions[arraysAsListIdx + 1]
        require(moveResultIns.opcode == Opcode.MOVE_RESULT_OBJECT) {
            "BannerToolsMenuRowPatch: expected move-result-object after listOfNotNull"
        }
        val listReg = (moveResultIns as OneRegisterInstruction).registerA
        val callSmali = if (listReg <= 15) {
            "invoke-static {v$listReg}, $CLICK_HANDLER->appendScdRowToTedList(Ljava/lang/Object;)Ljava/util/List;"
        } else {
            "invoke-static/range {v$listReg .. v$listReg}, $CLICK_HANDLER->appendScdRowToTedList(Ljava/lang/Object;)Ljava/util/List;"
        }
        libraryMenuMethod.addInstructions(
            arraysAsListIdx + 2,
            """
                $callSmali
                move-result-object v$listReg
            """.trimIndent(),
        )

        // ── Injection 3: library-list popup (6.0.7 Levb;->b0) ──────────────
        // 6.0.4 Lpzc;->j0(Laub;..)List → Levb;->b0(Loza;..11 params)List. The
        // (L,Z,9xL)->List signature is globally unique (1 method in the apk),
        // so it pins b0 alone — NO inner instruction anchor (per the capture-
        // patch lesson, an inner MethodReference.returnType compare silently
        // fails). 6.0.4 finalized via virtual Lx9d;->i()Lx9d;; 6.0.7 uses the
        // STATIC Lny2;->C(Ljava/util/List;)Lj3c; (row builder Lx9d→Lj3c),
        // followed by move-result-object + return-object.
        // 6.3.1: Lbp20;->v(Ln1j;ZLy7k;Ly7k;Lj7j;Lj7j;Lhnh;Lxv;Lx7k;Ly7k;)List (keystone
        // M3, globally-unique shape). Rows Lctg;→Ldzl;(StringResource,Function0,I) ×8
        // into a buildList; finalize is CollectionsKt.build(List)List → move-result
        // → return-object, so the old Lv33;->u anchor becomes the stdlib name.
        // 7.0.0: Lj9l;->c (keystone site 3, MenuSites.listMenuBuilder()); same
        // createListBuilder() → build(List) → move-result → return-object tail.
        val pzcMethod = listMenuBuilder()

        val pzcInstructions = pzcMethod.implementation!!.instructions.toList()
        val finalizeIdx = pzcInstructions.indexOfLast { ins ->
            ins.opcode == Opcode.INVOKE_STATIC &&
                (ins as? ReferenceInstruction)?.getReference<MethodReference>()
                    ?.let { it.definingClass == COLLECTIONS && it.name == "build" } == true
        }
        require(finalizeIdx >= 0) {
            "BannerToolsMenuRowPatch: no CollectionsKt.build() finalize call in bp20.v()"
        }
        val pzcReturnIdx = (finalizeIdx until pzcInstructions.size).firstOrNull { i ->
            pzcInstructions[i].opcode == Opcode.RETURN_OBJECT
        }
        require(pzcReturnIdx != null && pzcReturnIdx > finalizeIdx) {
            "BannerToolsMenuRowPatch: no return-object after Lx9d;->i() in pzc.j0()"
        }
        val pzcReturnReg =
            (pzcInstructions[pzcReturnIdx] as OneRegisterInstruction).registerA
        val pzcCallSmali = if (pzcReturnReg <= 15) {
            "invoke-static {v$pzcReturnReg}, $CLICK_HANDLER->appendLibraryPopupRow(Ljava/lang/Object;)Ljava/util/List;"
        } else {
            "invoke-static/range {v$pzcReturnReg .. v$pzcReturnReg}, $CLICK_HANDLER->appendLibraryPopupRow(Ljava/lang/Object;)Ljava/util/List;"
        }
        pzcMethod.addInstructions(
            pzcReturnIdx,
            """
                $pzcCallSmali
                move-result-object v$pzcReturnReg
            """.trimIndent(),
        )
    }
}
