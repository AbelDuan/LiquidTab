package io.github.offlineglass.hook.adapters.securitycenter;

final class PermissionWindowGeometry {
    // Only a narrow, already inset sheet with symmetric native margins.
    static int bottom(int width, int height, int sheet, float verticalMargin, int navigation,
                      int tappable, boolean keyboard) {
        if (keyboard || navigation <= 0 || tappable != 0 || height <= width ||
            sheet >= width || sheet < width * .85f || !Float.isFinite(verticalMargin)) return -1;
        int side = (width - sheet + 1) / 2;
        if (side < 1 || Math.abs(verticalMargin * height - side) > Math.max(2f, side * .25f))
            return -1;
        return side;
    }
}
