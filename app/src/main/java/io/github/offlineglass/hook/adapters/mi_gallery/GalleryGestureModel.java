package io.github.offlineglass.hook.adapters.mi_gallery;

import java.util.Map;

/** Geometry and native actions only. No Android, renderer, sensors, or synthetic selection. */
public final class GalleryGestureModel {
    public enum Control { PHOTOS, ALBUMS, SEARCH, FILTER, MORE }

    public record Box(float left, float top, float right, float bottom) {
        public Box {
            if (!Float.isFinite(left) || !Float.isFinite(top) || !Float.isFinite(right)
                    || !Float.isFinite(bottom) || right <= left || bottom <= top) {
                throw new IllegalArgumentException("Invalid native bounds");
            }
        }
        public float width() { return right - left; }
        public float height() { return bottom - top; }
        public float centerX() { return (left + right) / 2; }
        public float centerY() { return (top + bottom) / 2; }
        public boolean contains(float x, float y) {
            return x >= left && x <= right && y >= top && y <= bottom;
        }
        public boolean containsCircle(float x, float y) {
            float dx = (x - centerX()) / (width() / 2);
            float dy = (y - centerY()) / (height() / 2);
            return dx * dx + dy * dy <= 1;
        }
        public boolean contains(Box other) {
            return contains(other.left, other.top) && contains(other.right, other.bottom);
        }
    }

    /** revision changes on navigation/geometry changes, not on every captured frame. */
    public record Layout(long revision, Box panel, Map<Control, Box> controls, int nativeSelected) {
        public Layout {
            if (nativeSelected < 0 || nativeSelected > 1) throw new IllegalArgumentException("Selection");
            controls = Map.copyOf(controls);
            Box photos = controls.get(Control.PHOTOS), albums = controls.get(Control.ALBUMS);
            if (panel == null || photos == null || albums == null || !panel.contains(photos)
                    || !panel.contains(albums) || albums.centerX() <= photos.centerX()
                    || panel.width() < panel.height() * 1.2f || panel.width() > panel.height() * 8f) {
                throw new IllegalArgumentException("Native tab geometry required");
            }
            for (Control key : new Control[]{Control.SEARCH, Control.FILTER, Control.MORE}) {
                Box circle = controls.get(key);
                if (circle != null && Math.abs(circle.width() - circle.height()) > 1f) {
                    throw new IllegalArgumentException("Use the painted circle, not accessibility hit bounds");
                }
            }
        }
        public Box tab(int index) { return controls.get(index == 0 ? Control.PHOTOS : Control.ALBUMS); }
    }

    private Layout layout;
    private Control pressed;
    private int pointer = -1;
    private float preview;
    private boolean dragging;

    public void bind(Layout value) {
        if (layout == null || layout.revision != value.revision || !layout.panel.equals(value.panel)
                || !layout.controls.equals(value.controls)) cancel();
        layout = value;
        if (pressed == null) preview = value.nativeSelected;
    }
    public void clear() { cancel(); layout = null; preview = 0; }
    public void cancel() {
        pressed = null; pointer = -1; dragging = false;
        if (layout != null) preview = layout.nativeSelected;
    }
    public Control hit(float x, float y) {
        if (layout == null || !Float.isFinite(x) || !Float.isFinite(y)) return null;
        for (Control key : Control.values()) {
            Box box = layout.controls.get(key);
            if (box != null && (isTab(key) ? box.contains(x, y) : box.containsCircle(x, y))) return key;
        }
        return null;
    }
    public boolean down(int id, float x, float y) {
        if (pressed != null || id < 0) return false;
        Control target = hit(x, y);
        if (target == null) return false;
        pressed = target; pointer = id; dragging = false;
        preview = isTab(target) ? (target == Control.PHOTOS ? 0 : 1) : layout.nativeSelected;
        return true;
    }
    public void move(int id, float x, float y) {
        if (id != pointer || pressed == null) return;
        if (!Float.isFinite(x) || !Float.isFinite(y)) { cancel(); return; }
        if (isTab(pressed)) {
            dragging = true;
            float left = layout.tab(0).centerX(), right = layout.tab(1).centerX();
            preview = Math.max(0, Math.min(1, (x - left) / (right - left)));
        } else if (hit(x, y) != pressed) {
            // A toolbar/search gesture cannot become a tab drag or another button click.
            cancel();
        }
    }
    public Control up(int id, float x, float y) {
        if (id != pointer || pressed == null) return null;
        Control action = null;
        if (isTab(pressed)) {
            // Keep ownership after DOWN: a horizontal thumb drag naturally
            // strays a few pixels past the visual pill on release.
            Box panel = layout.panel;
            float tolerance = dragging ? panel.height() * .6f : 0;
            boolean releaseInBar = x >= panel.left - tolerance && x <= panel.right + tolerance
                    && y >= panel.top - tolerance && y <= panel.bottom + tolerance;
            if (Float.isFinite(x) && Float.isFinite(y) && releaseInBar
                    && (dragging || hit(x, y) == pressed)) {
                if (dragging) move(id, x, y);
                action = preview < .5f ? Control.PHOTOS : Control.ALBUMS;
            }
        } else if (hit(x, y) == pressed) action = pressed;
        cancel();
        return action;
    }
    public Control pressed() { return pressed; }
    public float preview() { return preview; }
    public boolean active() { return pressed != null; }
    public static boolean isTab(Control key) { return key == Control.PHOTOS || key == Control.ALBUMS; }
}
