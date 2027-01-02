package io.github.offlineglass.hook.adapters.bilibili;

import java.util.*;

/** Locate the vertical staggered grid DSL, which may be repackaged by R8.
 * Use only the existing APK traversal. The trace belongs to Compose, not an app page. */
final class BilibiliHomeLayoutIndex {
    private static final String TRACE = "androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid (";
    private static final String STATE = "Landroidx/compose/foundation/lazy/staggeredgrid/LazyStaggeredGridState;";
    private static final String PADDING = "Landroidx/compose/foundation/layout/PaddingValues;";

    static boolean vertical(BilibiliCommentIndex.Ref method) {
        List<String> p = method.args();
        int n = p.size();
        return method.result().equals("V") && n >= 13 && n <= 19 &&
            p.get(1).equals("Landroidx/compose/ui/Modifier;") && p.get(2).equals(STATE) &&
            p.get(3).equals(PADDING) && p.contains("Landroidx/compose/foundation/layout/Arrangement$Horizontal;") &&
            p.subList(n-5,n).equals(List.of("Lkotlin/jvm/functions/Function1;",
                "Landroidx/compose/runtime/Composer;", "I", "I", "I"));
    }

    static void scan(BilibiliCommentIndex.Dex dex, Properties out) {
        if (!dex.hasStringPrefix(TRACE)) return;
        // Filter prototypes before decoding names or inspecting code.
        for (int i=0; i<dex.u4(88); i++) {
            int method = dex.methods + i*8;
            int p = dex.u4(dex.protos + dex.u2(method+2)*12 + 8);
            if (p == 0 || dex.u4(p)<13 || dex.u4(p)>19 || !STATE.equals(dex.type(dex.u2(p+8)))) continue;
            var ref = dex.ref(i);
            if (!vertical(ref)) continue;
            Integer code = dex.contractBodies(ref.owner()).get(ref);
            if (code == null || !hasTrace(dex, code)) continue;
            // Overloads delegate to one another. Resolve a single owning class;
            // the runtime hook recognizes its own already wrapped argument.
            String key = "homeVerticalGrid";
            String old = out.getProperty(key);
            out.setProperty(key, old == null || old.equals(ref.owner()) ? ref.owner() : "ambiguous");
        }
    }

    private static boolean hasTrace(BilibiliCommentIndex.Dex dex, int code) {
        int start = code+16, count = dex.u4(code+12);
        for (int i=0; i<count;) {
            int pos = start+2*i, word = dex.u2(pos), op = word & 255;
            if (op == 0 && word != 0) return false;
            if (op == 0x1a || op == 0x1b) {
                int id = op == 0x1a ? dex.u2(pos+2) : dex.u4(pos+2);
                if (dex.str(id).startsWith(TRACE)) return true;
            }
            i += BilibiliCommentIndex.Dex.width(op);
        }
        return false;
    }
}
