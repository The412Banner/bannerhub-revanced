package app.revanced.patches.gamehub.common

import app.revanced.patcher.firstImmutableMethod
import app.revanced.patcher.firstMethod
import app.revanced.patcher.patch.BytecodePatchContext
import app.revanced.util.getReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

// =========================================================================
// The three per-game menu builders, located WITHOUT R8 letters (7.0.0+).
//
// Every base bump so far re-pinned these sites by their full obfuscated
// parameter lists (6.3.1: Lwhd;->a(Lwed;…), Lxmk;->f(Lymk;…), Lbp20;->v(Ln1j;…))
// in three different patches. 7.0.0 changed all three signatures (the More Menu
// gained a Function2, the tile popup a second Function0, the list popup three
// params) on top of the usual reshuffle. What has NOT changed since 6.0.x is the
// Kotlin data-class toString() prefixes of the models involved, and those are
// plain string constants R8 never touches:
//
//   site  menu-data p0 (toString prefix)      row model (toString prefix)
//   ----  ----------------------------------  ---------------------------------
//   1     "GameDetailArgs(gameId="            "MoreMenuItem(iconRes="
//   2     "LocalGameDetailState(coverImage="  "LocalDetailMoreMenuItem(id="
//   3     "LandHeroMenuContext(gameInfo="     "MenuItemData(textRes="
//
// Each builder is then the static method whose FIRST parameter is the menu-data
// class and which constructs the row model at least MIN_ROWS times. Verified
// unique on 6.3.1 and 7.0.0:
//   6.3.1  site 1 Lwhd;->a  (Lcpm; ×12)   site 2 Lxmk;->f (Lblk; ×5)
//          site 3 Lbp20;->v (Ldzl; ×8)
//   7.0.0  site 1 Lg7e;->a(Lp4e;ILFunction0;ZLvse;LFunction2;Composer;I)V
//                 (Lx6p; ×10; Lg7e;->b(List,Lvse;Lx6p;) takes a List first)
//          site 2 Lpwm;->f(Lqwm;Function1;Function0;Function0;ZModifier;Composer;I)V
//                 (Lrum; ×6; Lpwm;->b(Lqwm;…) builds 0 rows)
//          site 3 Lj9l;->c(Le9l;ZZLhoe;Luam;Luam;Ltxh;Ltxh;Lq2h;Lqwj;Ltam;Luam;Z)List
//                 (Lxbo; ×9; the 5-row sibling Lj9l;->d takes Ldal; first)
// =========================================================================

internal const val MENU_ARGS_MORE = "GameDetailArgs(gameId="
internal const val MENU_ROW_MORE = "MoreMenuItem(iconRes="
internal const val MENU_ARGS_TILE = "LocalGameDetailState(coverImage="
internal const val MENU_ROW_TILE = "LocalDetailMoreMenuItem(id="
internal const val MENU_ARGS_LIST = "LandHeroMenuContext(gameInfo="
internal const val MENU_ROW_LIST = "MenuItemData(textRes="

private const val MIN_ROWS = 4

/** The class whose `toString()` loads [prefix] as a string constant. */
internal fun BytecodePatchContext.dataClassWithToString(prefix: String): String =
    firstImmutableMethod(prefix) { name == "toString" && parameterTypes.isEmpty() }.definingClass

/** How many times this method calls `<rowClass>.<init>` (any invoke-direct form). */
internal fun Method.rowCtorCount(rowClass: String): Int =
    implementation?.instructions?.count { ins ->
        (ins.opcode == Opcode.INVOKE_DIRECT || ins.opcode == Opcode.INVOKE_DIRECT_RANGE) &&
            ins.getReference<MethodReference>()?.let {
                it.definingClass == rowClass && it.name == "<init>"
            } == true
    } ?: 0

private fun BytecodePatchContext.menuBuilder(argsPrefix: String, rowPrefix: String, returns: String) =
    run {
        val argsClass = dataClassWithToString(argsPrefix)
        val rowClass = dataClassWithToString(rowPrefix)
        firstMethod {
            AccessFlags.STATIC.isSet(accessFlags) &&
                returnType == returns &&
                parameterTypes.firstOrNull()?.toString() == argsClass &&
                rowCtorCount(rowClass) >= MIN_ROWS
        }
    }

/** Site 1 — game-details "More" menu Composable. p0 = GameDetailArgs. */
internal fun BytecodePatchContext.moreMenuBuilder() =
    menuBuilder(MENU_ARGS_MORE, MENU_ROW_MORE, "V")

/** Site 2 — library-tile (local game detail) popup Composable. p0 = LocalGameDetailState. */
internal fun BytecodePatchContext.tileMenuBuilder() =
    menuBuilder(MENU_ARGS_TILE, MENU_ROW_TILE, "V")

/** Site 3 — library-LIST popup row-list builder. p0 = LandHeroMenuContext. */
internal fun BytecodePatchContext.listMenuBuilder() =
    menuBuilder(MENU_ARGS_LIST, MENU_ROW_LIST, "Ljava/util/List;")
