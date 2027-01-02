package io.github.offlineglass.hook.adapters.dialogs;

/** Window-local pixels. Never write a second inset or change native animation properties. */
final class DialogPlacement {
    private int offset;
    private int placedBottom;

    // A native layout pass can replace our position even when the view is reused.
    int move(boolean enabled, int width, int height, int left, int right, int bottom,
             int paddingBelowButtons, int nav, int tappable, boolean ime) {
        int previous = bottom == placedBottom ? offset : 0;
        int nativeBottom = bottom - previous;
        int target = 0;
        if (enabled && height > width && width > 0 && left > 0 && right > left && nativeBottom > 0 &&
                paddingBelowButtons >= 0 &&
                Math.abs(left - (width - right)) <= 1 && nav > 0 && tappable == 0 && !ime) {
            int gap = height - nativeBottom;
            int excess = gap - left;
            // Require the measured discrepancy to be exactly one gesture inset,
            // allowing pixel rounding. Only the panel background may enter it.
            if (excess > 0 && Math.abs(excess - nav) <= 1 && left + paddingBelowButtons >= nav) {
                target = excess;
            }
        }
        offset = target;
        placedBottom = nativeBottom + target;
        return target - previous;
    }

    int restore(int bottom) {
        int delta = bottom == placedBottom ? -offset : 0;
        offset = 0;
        return delta;
    }
}
