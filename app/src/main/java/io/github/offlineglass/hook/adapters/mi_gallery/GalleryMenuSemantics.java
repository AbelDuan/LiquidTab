package io.github.offlineglass.hook.adapters.mi_gallery;

import io.github.offlineglass.hook.adapters.mi_gallery.GalleryFooterBinding.Node;
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Box;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Native menus own their actions, labels and private font. Only identify the
 * union of their live rows. The actual rounded clip is part of the paint. */
public final class GalleryMenuSemantics {
    public record Menu(int kind, Box bounds) {}
    private static final List<String> SORT = List.of("按拍摄时间排序", "按添加时间排序", "视图", "筛选");
    private static final List<String> MORE = List.of("地图相册", "释放空间", "最近删除", "设置");
    private static final Pattern STATE = Pattern.compile("^(?:未选中|已选中|已收起|已展开)[,，]\\s*");
    private static final Pattern TRAILING = Pattern.compile("[\\s\\p{Co}\\p{Cf}\\uFE0F]+$");
    private static final Pattern DETAIL = Pattern.compile("^(视图|筛选)[\\r\\n,，][\\s\\p{Co}\\p{Cf}\\uFE0F]*([^\\r\\n\\p{Co}]{1,24})$");

    private static String text(String description) {
        if (description == null || description.length() > 80) return "";
        var value = TRAILING.matcher(description.strip()).replaceFirst("");
        value = STATE.matcher(value).replaceFirst("").strip();
        // A disclosure row may announce a secondary value before its
        // private-font arrow. Only these two headings accept a detail.
        if (value.startsWith("视图") || value.startsWith("筛选")) {
            var detail = DETAIL.matcher(value);
            if (detail.matches() && !SORT.contains(detail.group(2)) && !MORE.contains(detail.group(2)))
                return detail.group(1);
        }
        return value;
    }

    public static String label(String description) {
        if (description != null && (SORT.contains(description) || MORE.contains(description))) return description;
        String value = text(description);
        return SORT.contains(value) || MORE.contains(value) ? value : null;
    }

    private static float pitch(List<Node> nodes, List<Box> anchors, Box frame) {
        if (frame == null || anchors == null || nodes == null || nodes.size() > 192)
            return 0;
        if (anchors.size() == 1) return GalleryFooterBinding.albumHeaderPitch(anchors.get(0),frame);
        if (anchors.size() != 2) return 0;
        Box a = anchors.get(0), b = anchors.get(1);
        if (a == null || b == null) return 0;
        float gap = b.centerX() - a.centerX();
        if (!(gap > 0) || !frame.contains(a) || !frame.contains(b) || a.right() > b.left() ||
                a.centerX() < frame.centerX() || Math.abs(a.centerY()-b.centerY()) > .12f*gap ||
                b.centerY() > frame.top() + frame.height()*.3f) return 0;
        return gap;
    }

    // Only Photos has the left-hand trigger. More is always the last
    // actual action, including after the Albums page rebuilds its header.
    private static Box trigger(List<Box> anchors, boolean sort) {
        if (sort) return anchors.size() == 2 ? anchors.get(0) : null;
        return anchors.get(anchors.size()-1);
    }

    // The caller supplies only the previous menu in this very same window,
    // process, orientation and verified header. Never keep a node across scans.
    public static Menu resolve(List<Node> nodes, List<Box> anchors, Box frame, int previousKind) {
        float gap = pitch(nodes,anchors,frame);
        if (gap<=0) return null;
        Box a = trigger(anchors,true), b = trigger(anchors,false);
        var sort = new ArrayList<Node>();
        var more = new ArrayList<Node>();
        var options = new ArrayList<Node>();
        boolean submenu = a != null && (previousKind == 1 || previousKind == 3);
        for (Node n : nodes) {
            if (n == null) return null;
            if (!n.clickable() && !n.selected()) continue;
            Box r = n.bounds();
            if (r == null || !frame.contains(r) || r.width() < 2.3f*gap || r.width() > 5f*gap ||
                    r.height() < .5f*gap || r.height() > 1.4f*gap ||
                    r.width() < 2.5f*r.height() || r.width() > 6f*r.height()) continue;
            String s = text(n.label());
            if (SORT.contains(s)) sort.add(n);
            else if (MORE.contains(s)) more.add(n);
            else if (submenu && !s.isEmpty() && r.top() < frame.centerY() &&
                     r.right() <= a.centerX()+.65f*gap) options.add(n);
        }
        if (a == null) return sort.isEmpty() ? primary(more,MORE,b,gap,2) : null;
        if (!sort.isEmpty() && !more.isEmpty()) return null;
        if (!more.isEmpty()) return primary(more, MORE, b, gap, 2);
        Menu parent = primary(sort, SORT, a, gap, 1);
        if (!sort.isEmpty() && parent == null) return null;
        if (submenu && !options.isEmpty()) {
            boolean view = parent != null && sort.get(2).label().strip().startsWith("已展开");
            boolean filter = parent != null && sort.get(3).label().strip().startsWith("已展开");
            if (view && filter) return null;
            if (parent != null && !view && !filter) return parent;
            return choices(options, view, filter);
        }
        return parent;
    }

    // An empty root is not evidence of a menu. Its only use is to pause
    // input for a bounded re-read under the already verified home header.
    // Even a single unrelated action must end this grace period.
    public static boolean awaitingRows(List<Node> nodes, List<Box> anchors, Box frame) {
        float g = pitch(nodes, anchors, frame);
        if (g<=0 || nodes.size()>4) return false;
        if (nodes.isEmpty()) return true;
        int side = -1;
        Set<String> seen = new HashSet<>();
        for (Node n : nodes) {
            if (n == null) return false;
            String s = label(n.label());
            if (s==null || !seen.add(s) || (!n.clickable() && !n.selected())) return false;
            int index = SORT.contains(s) ? 0 : 1;
            if (side>=0 && side!=index) return false;
            side = index;
            Box box = n.bounds(), anchor = trigger(anchors,index==0);
            if (anchor==null || box==null || !frame.contains(box) || Math.abs(box.right()-anchor.centerX())>.65f*g ||
                    box.top()<anchor.centerY()-.7f*g || box.bottom()>anchor.centerY()+4.6f*g ||
                    box.width()<.55f*g || box.width()>4.25f*g || box.width()<2.45f*box.height())
                return false;
        }
        return true;
    }

    // During a reveal the second group may not yet have its final labels
    // or bounds. A verified command pair can keep the current child visible
    // and input suspended, but cannot publish a popup kind or a guessed box.
    public static boolean revealing(List<Node> nodes, List<Box> anchors, Box frame) {
        float g = pitch(nodes,anchors,frame);
        if (g<=0 || nodes.size()<2 || nodes.size()>4) return false;
        for (Node n : nodes) if (n == null || n.bounds() == null) return false;
        var rows = new ArrayList<Node>(nodes);
        rows.sort(Comparator.comparingDouble(n -> n.bounds().top()));
        String first = label(rows.get(0).label());
        boolean sort = SORT.get(0).equals(first);
        var labels = sort ? SORT : MORE;
        for (int i=0;i<rows.size();i++) {
            Node n=rows.get(i);
            if (!n.clickable() || !frame.contains(n.bounds()) || !labels.get(i).equals(label(n.label())))
                return false;
        }
        if (sort && rows.get(0).selected() == rows.get(1).selected()) return false;
        Box anchor=trigger(anchors,sort), r=rows.get(0).bounds();
        if (anchor==null || r.width()<.69f*g || r.width()>4.25f*g ||
                r.width()<3.3f*r.height() || r.width()>5.9f*r.height() ||
                Math.abs(r.right()-anchor.centerX())>.6f*g ||
                Math.abs(r.top()-anchor.centerY())>.65f*g) return false;
        return column(rows,sort)!=null;
    }

    private static Menu primary(List<Node> rows, List<String> labels, Box anchor, float gap, int kind) {
        if (rows.size() != labels.size()) return null;
        Box rect = column(rows, kind == 1);
        if (rect == null || Math.abs(rect.right()-anchor.centerX()) > .6f*gap ||
                Math.abs(rect.top()-anchor.centerY()) > .65f*gap) return null;
        for (int i = 0; i < rows.size(); i++)
            if (!rows.get(i).clickable() || !labels.get(i).equals(text(rows.get(i).label()))) return null;
        if (kind == 1 && rows.get(0).selected() == rows.get(1).selected()) return null;
        return new Menu(kind, rect);
    }

    // A menu choice group needs a live selection, distinct actions and a
    // verified sorting menu immediately preceding it. A grid of media items
    // with names like "照片" or "视频" must never establish a popup.
    private static Menu choices(List<Node> rows, boolean expectView, boolean expectFilter) {
        if (rows.size() < 2 || rows.size() > 12) return null;
        Box rect = column(rows, false);
        if (rect == null) return null;
        Set<String> names = new HashSet<>();
        int selected = 0, views = 0;
        for (Node n : rows) {
            String name = text(n.label());
            if (!names.add(name) || GalleryFooterBinding.isMediaItem(name)) return null;
            if (n.selected()) ++selected;
            if (name.equals("切换到年视图") || name.equals("切换到月视图") ||
                    name.equals("切换到日视图") || name.equals("切换到平铺视图")) ++views;
        }
        boolean view = views >= 2 && views == rows.size();
        boolean filter = views == 0 && names.contains("全部") && names.contains("视频") && names.contains("照片");
        if (selected != 1 || !(view || filter) || expectView && !view || expectFilter && !filter) return null;
        return new Menu(3, rect);
    }

    private static Box column(List<Node> rows, boolean divider) {
        rows.sort(Comparator.comparingDouble(n -> n.bounds().top()));
        Box first = rows.get(0).bounds(), last = first;
        float h = first.height(), left = first.left(), right = first.right();
        float expected = h;
        for (int i = 1; i < rows.size(); i++) {
            Box r = rows.get(i).bounds();
            float space = r.top()-last.bottom();
            // The two detail rows are taller than the two sort commands.
            // They must still form a single aligned, equally sized pair.
            if (divider && i==2) {
                if (r.height()<.82f*h || r.height()>1.65f*h) return null;
                expected=r.height();
            }
            if (Math.abs(r.left()-first.left()) > .12f*h || Math.abs(r.right()-first.right()) > .12f*h ||
                    Math.abs(r.height()-expected) > .18f*h || space < -.08f*h ||
                    space > (divider && i == 2 ? .65f : .14f)*h) return null;
            left = Math.min(left, r.left());
            right = Math.max(right, r.right());
            last = r;
        }
        return new Box(left, first.top(), right, last.bottom());
    }
}
