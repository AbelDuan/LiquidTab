package io.github.offlineglass.hook.adapters.mi_gallery;

import java.util.List;
import static java.lang.Math.*;
import io.github.offlineglass.hook.adapters.mi_gallery.GalleryGestureModel.Box;

/** Native action ownership and window-local anchors. Glass height belongs to the host. */
public record GalleryFooterBinding(Box tabs, Box search, Box leftSlot, Box rightSlot, int selected) {
    public record Node(String label, Box bounds, boolean selected, boolean clickable) {}

    // The same More action can expose its 28-unit icon container or its
    // whole 44-unit button. Both share a centre. Measure the latter on
    // both axes to avoid magnifying single-pixel rounding at the edges.
    static float albumHeaderPitch(Box more, Box frame) {
        if (more == null || frame == null || !frame.contains(more)) return 0;
        boolean disk = abs(more.width()-more.height()) < .04f*more.width();
        float gap = disk ? (more.width()+more.height())*(26f/44f) : more.width()*(52f/28f);
        float inset = frame.right() - more.centerX();
        if (!Float.isFinite(gap) || more.left() < frame.centerX() ||
                more.centerY() > frame.top() + frame.height()*.3f ||
                (!disk && (more.height() < .32f*gap || more.height() > .5f*gap)) ||
                inset < .42f*gap || inset > gap) return 0;
        return gap;
    }

    // Native hit bounds have different sizes. Keep the actual centre.
    public List<Box> headerActions(List<Node> nodes, Box frame) {
        if ((selected != 0 && selected != 1) || search == null || frame == null ||
                nodes == null || nodes.size() > 192) return List.of();
        Box settings = null, more = null;
        for (Node node : nodes) {
            if (node == null) return List.of();
            if (selected == 0 && !node.clickable) continue;
            if ("点击首页显示设置".equals(node.label)) {
                if (selected == 1 || settings != null || !node.clickable || node.bounds == null)
                    return List.of();
                settings = node.bounds;
            } else if ("更多选项".equals(node.label)) {
                if (more != null || !node.clickable || node.bounds == null) return List.of();
                more = node.bounds;
            }
        }
        if (selected == 1) {
            float gap = albumHeaderPitch(more, frame);
            return frame.contains(search) && gap >= .75f*search.height() && gap <= 1.25f*search.height()
                    ? List.of(more) : List.of();
        }
        if (settings == null || more == null) return List.of();
        float scale = search.height(), gap = more.centerX() - settings.centerX();
        if (settings.left() < frame.centerX() || more.right() > frame.right() ||
                settings.right() > more.left() || gap < .75f*scale || gap > 1.25f*scale ||
                abs(settings.centerY()-more.centerY()) > .08f*scale) return List.of();
        var pair = List.of(settings, more);
        for (Box b : pair) {
            if (b.top() < frame.top() || b.centerY() > frame.top()+frame.height()*.3f ||
                    min(b.width(), b.height()) < .25f*scale || max(b.width(), b.height()) > scale)
                return List.of();
        }
        return pair;
    }

    // Worker-owned. Planning an asynchronous reversal is NOT delivery.
    // Only a successful dispatch updates pending. Native paint can lead
    // accessibility by several seconds, and an old ACK must never tap again.
    public static final class Requests {
        private int pending = -1, painted = -1;
        private boolean staleAtDispatch;
        public int pending() { return pending; }
        public boolean confirmed(int index) { return pending < 0 && painted == index; }
        public int display(int selected) { return pending >= 0 ? pending : painted >= 0 ? painted : selected; }
        // The tab highlight can already be on Albums while accessibility
        // still publishes Photos. Both pages own the *same* More action.
        // Only a committed paint may carry that centre across, never an
        // unacknowledged click. Do not synthesize a filter in reverse.
        public List<Box> headerFor(GalleryFooterBinding row, List<Box> actions, Box frame) {
            if (display(row.selected)==row.selected) return actions;
            if (pending>=0 || painted!=1 || row.selected!=0 || row.search==null ||
                    actions.size()!=2) return List.of();
            Box more=actions.get(1);
            float pitch=albumHeaderPitch(more,frame);
            return abs(pitch-(more.centerX()-actions.get(0).centerX()))<.07f*pitch
                    ? List.of(more) : List.of();
        }
        // Paint only. Do not lend the previous page's command nodes or
        // selection to the new one. Until a tab actually paints, both pages
        // can share More; only a confirmed Photos frame can lend its pitch
        // to a missing left slot. The renderer still requires a real plate.
        public List<Box> transitionHeader(GalleryFooterBinding row, List<Box> actions, Box frame) {
            if (row.selected<0 || row.selected>1 || row.search == null || display(row.selected)==row.selected ||
                    actions.size()!=2-row.selected) return List.of();
            Box more=actions.get(actions.size()-1);
            float gap=albumHeaderPitch(more,frame);
            if (!(gap>=.75f*row.search.height() && gap<=1.25f*row.search.height()) ||
                    !frame.contains(row.search) || (actions.size()==2 &&
                    abs(more.centerX()-actions.get(0).centerX()-gap)>=.07f*gap)) return List.of();
            if (!confirmed(0)) return List.of(more);
            Box left=new Box(more.left()-gap,more.top(),more.right()-gap,more.bottom());
            return left.left()>=frame.centerX() ? List.of(left,more) : List.of();
        }
        public int watch(int selected) { return pending >= 0 ? pending : 1-display(selected); }
        // Only an unacknowledged opposite dispatch can still own the
        // incoming route. Bound the wait from that dispatch, not from
        // the latest touch. A draw acknowledgement releases it earlier.
        public long reversalDelay(int target, long elapsedMs) {
            if (pending < 0 || target != 1-pending || elapsedMs < 0) return 0;
            return max(0L,120L-elapsedMs);
        }
        public void clear() { pending = painted = -1; staleAtDispatch = false; }
        public void sent(int index, int previous) {
            pending = index;
            staleAtDispatch = index == previous;
        }
        public void drawn(int index) {
            // A reversal can paint before either semantic update. Its old
            // matching node remains stale even after the click is settled.
            if (index != display(index)) staleAtDispatch = false;
            pending = -1;
            painted = index;
        }
        public int request(int index, int selected) {
            if (index < 0 || index > 1) return -1;
            // ACTION_CLICK can return true without switching. An explicit
            // second tap must not be swallowed by an unconfirmed dispatch.
            return pending < 0 && index == display(selected) ? -1 : index;
        }
        public void observe(int selected, boolean expired) {
            if (expired) { clear(); return; }
            // In A -> B -> A, wait for the node to leave A before its
            // return can release either the pending or the painted A.
            if (selected != display(selected)) staleAtDispatch = false;
            else if (!staleAtDispatch) clear();
        }
    }

    // A refused DOWN never entered Gallery. Keep only its intent, not a
    // node or coordinates to replay. Only the exact same pair may consume
    // it when the previously selected slot becomes a real action.
    public record Unsent(GalleryFooterBinding row, long serial, long until) {
        public static final int CANCEL=-2, WAIT=-1;
        public int resolve(GalleryFooterBinding current, long latest, long now) {
            if (latest!=serial || now>=until || current==null ||
                    !row.equals(current.withSelection(row.selected))) return CANCEL;
            return current.selected==row.selected ? WAIT : row.selected;
        }
    }

    // During recents HyperOS can transform even virtual nodes' window bounds.
    // Recognize one shared affine change, never reuse the old boxes when the
    // row or independent action has actually moved relative to the other.
    public boolean transformedFrom(GalleryFooterBinding other) {
        if (other == null || search == null || other.search == null) return false;
        float s = tabs.width() / other.tabs.width();
        if (s < .25f || s > 1.25f) return false;
        float x = tabs.left() - s * other.tabs.left(), y = tabs.top() - s * other.tabs.top();
        if (abs(tabs.left()-other.tabs.left()) <= 2 && abs(tabs.top()-other.tabs.top()) <= 2 &&
                abs(tabs.width()-other.tabs.width()) <= 2) return false;
        return follows(leftSlot,other.leftSlot,s,x,y) && follows(rightSlot,other.rightSlot,s,x,y) &&
                follows(search,other.search,s,x,y);
    }

    private static boolean follows(Box a, Box b, float s, float x, float y) {
        return abs(a.left()-s*b.left()-x)<=3 && abs(a.right()-s*b.right()-x)<=3 &&
               abs(a.top()-s*b.top()-y)<=3 && abs(a.bottom()-s*b.bottom()-y)<=3;
    }

    // The Memories route translates BOTH tab slots and the separate search
    // action horizontally. A task resize, displaced search result or a
    // different selection must not be classified as an Albums push.
    public boolean albumSlideFrom(GalleryFooterBinding rest, Box frame) {
        if (rest == null || frame == null || selected != 1 || rest.selected != 1 ||
                search == null || rest.search == null || frame.left() != 0 || frame.top() != 0 ||
                !rest.centeredIn(Math.round(frame.width()), Math.round(frame.height()))) return false;
        float dx = tabs.centerX() - rest.tabs.centerX();
        return dx < -3 && dx >= -frame.width()/3 && follows(tabs,rest.tabs,1,dx,0) &&
                follows(leftSlot,rest.leftSlot,1,dx,0) && follows(rightSlot,rest.rightSlot,1,dx,0) &&
                follows(search,rest.search,1,dx,0);
    }

    public boolean fitsRotation(int width, int height) {
        // A landscape row with a delayed search node can fit within the
        // portrait width. Its old vertical position is still invalid.
        return width > 0 && height > 0 && tabs.left() >= 0 && tabs.right() <= width &&
                tabs.centerY() > height * .75f && tabs.bottom() <= height &&
                (search == null || search.left() >= tabs.right() && search.right() <= width &&
                        search.top() >= 0 && search.bottom() <= height);
    }

    // The module's window context may still have its creation orientation
    // after Gallery was closed. Only a full-size Gallery root plus the two
    // independent controls can correct it, never a lone or scaled tab.
    public boolean transposedDisplay(int width, int height, Box root) {
        if (root == null || search == null || width <= 0 || height <= 0 ||
                fitsRotation(width,height) || !fitsRotation(height,width)) return false;
        float sx=root.width()/height, sy=root.height()/width;
        return sx>=.80f && sx<=1.05f && sy>=.80f && sy<=1.05f && abs(sx-sy)<.10f;
    }

    // The launcher can transform even getBoundsInWindow() for virtual
    // descendants. Only the artwork matcher needs the pre-zoom rectangles.
    // Never store an action, a node or an inferred selection here.
    public boolean centeredIn(int width, int height) {
        if (width <= 0 || height <= width || search == null || search.left() < tabs.right()) return false;
        float pad = (search.height()-tabs.height())*.5f;
        return tabs.left() >= pad && search.right() <= width && search.bottom() <= height &&
                search.top() > height*.8f && abs(tabs.left()-pad+search.right()-width) <= 6;
    }

    private static Box unproject(Box b, Box frame, float sx, float sy) {
        return new Box((b.left()-frame.left())/sx, (b.top()-frame.top())/sy,
                (b.right()-frame.left())/sx, (b.bottom()-frame.top())/sy);
    }

    public GalleryFooterBinding openingArtwork(int width, int height, Box frame, GalleryFooterBinding stable) {
        if (search == null || width <= 0 || height <= width) return this;
        if (stable != null && stable.centeredIn(width,height) && transformedFrom(stable))
            return stable.withSelection(selected);
        if (frame == null || centeredIn(width,height) || !frame.contains(tabs) || !frame.contains(search))
            return this;
        float sx = frame.width()/width, sy = frame.height()/height;
        if (sx < .5f || sx > 1.1f || abs(sx-sy) > .003f) return this;
        var local = new GalleryFooterBinding(unproject(tabs,frame,sx,sy),unproject(search,frame,sx,sy),
                unproject(leftSlot,frame,sx,sy),unproject(rightSlot,frame,sx,sy),selected);
        return local.centeredIn(width,height) && transformedFrom(local) ? local : this;
    }

    public GalleryFooterBinding withSelection(int slot) {
        if (slot != 0 && slot != 1) throw new IllegalArgumentException("Invalid Gallery slot");
        return slot == selected ? this : new GalleryFooterBinding(tabs, search, leftSlot, rightSlot, slot);
    }

    // The initial Flutter tree can announce Photos while restoring Albums.
    // Only lend it a prior selection for the same validated pair and action.
    public boolean isRestoring(GalleryFooterBinding previous) {
        return previous != null && search != null && search.equals(previous.search)
                && leftSlot.equals(previous.leftSlot) && rightSlot.equals(previous.rightSlot)
                && selected != previous.selected;
    }

    // The same three independently resolved actions can still be moving
    // together during the return zoom. A moved or missing sibling fails.
    public boolean sameControls(GalleryFooterBinding previous) {
        return previous != null && ((tabs.equals(previous.tabs) && leftSlot.equals(previous.leftSlot) &&
                rightSlot.equals(previous.rightSlot) && java.util.Objects.equals(search,previous.search))
                || transformedFrom(previous));
    }

    // An accepted tap may be followed by entry to a sub-album before
    // Flutter acknowledges it. Keep its deadline, never an action node.
    public static final class ReturnTab {
        private GalleryFooterBinding sent;
        private int process,window,rotation;
        private long until;
        private Object token;
        private boolean armed;
        public void clear() { sent=null; token=null; armed=false; until=0; }
        public boolean armed() { return armed; }
        public void sent(GalleryFooterBinding row,int pid,int id,int turn,Object owner,long deadline) {
            clear();
            if (pid<=0 || id<0 || row.search==null || owner==null) return;
            sent=row; process=pid; window=id; rotation=turn; token=owner; until=deadline;
        }
        private boolean matches(GalleryFooterBinding row,int pid,int id,int turn,Object owner,long now) {
            return sent!=null && row!=null && pid==process && id==window && turn==rotation &&
                    owner==token && now<until && row.sameControls(sent);
        }
        public void arm(GalleryFooterBinding reference,int pid,int id,int turn,Object owner,long now) {
            armed=matches(reference,pid,id,turn,owner,now) && reference.selected==sent.selected;
            if (!armed) clear();
        }
        public int consume(GalleryFooterBinding live,int pid,int id,int turn,Object owner,long now) {
            int selection=armed && matches(live,pid,id,turn,owner,now) &&
                    live.selected!=sent.selected ? sent.selected : -1;
            clear();
            return selection;
        }
    }

    private enum Role { PHOTOS, ALBUMS, SEARCH, OTHER }
    private static final java.util.regex.Pattern PREFIX =
            java.util.regex.Pattern.compile("^(?:未选中|未選取|Not selected)[,，] *");
    private static Role role(String label) {
        return switch (PREFIX.matcher(label).replaceFirst("")) {
            case "照片", "Photos" -> Role.PHOTOS;
            case "影集", "Albums" -> Role.ALBUMS;
            case "点击搜索", "點擊搜尋", "Search", "Tap to search" -> Role.SEARCH;
            default -> Role.OTHER;
        };
    }
    public static boolean isFooterLabel(String label) { return role(label) != Role.OTHER; }

    public static boolean isMediaItem(String label) {
        return label.startsWith("照片，") || label.startsWith("视频，") ||
                label.startsWith("照片, ") || label.startsWith("视频, ") ||
                label.startsWith("Photo, ") || label.startsWith("Video, ");
    }

    // During a route animation both sets of actions can be accessible. Only
    // reject the home row for a competing, aligned photo action strip. Never
    // bind to these buttons or suppress their text.
    public static boolean viewerCovers(List<Node> nodes, Box row) {
        int roles = 0;
        for (Node n : nodes) {
            if (!n.clickable || abs(n.bounds.centerY()-row.centerY()) > .5f*row.height()) continue;
            int index = viewerActionIndex(n.label);
            if (index >= 0 && index != 2) roles |= 1 << index;
        }
        return Integer.bitCount(roles) >= 3;
    }

    private static boolean clipAction(String action) {
        return switch (action) {
            case "剪辑", "剪輯", "视频剪辑", "Clip" -> true;
            default -> false;
        };
    }

    private static int playbackRole(String label) {
        return switch (label) {
            case "播放视频", "暂停播放", "播放影片", "暫停播放", "Play video", "Pause video" -> 1;
            case "静音", "关闭静音", "靜音", "關閉靜音", "Mute", "Unmute" -> 2;
            default -> 0;
        };
    }
    public static boolean playbackControl(String label) { return playbackRole(label) != 0; }

    // The editor is reused across items, but playback nodes can overlap
    // or disappear before the new page settles. Carry only the right to
    // match a real player clip, never the outgoing texture or an action.
    public static final class PlaybackHandoff {
        private long until;
        public void clear() { until=0; }
        public boolean probe(boolean confirmed, boolean sameRow, long sample) {
            if (confirmed) { until=sample+1000L; return false; }
            if (!sameRow || sample>=until) clear();
            return until>0;
        }
    }

    // A visible app underneath a smaller focused window can still paint.
    // Geometry is a final check after the ID, application, layer and display.
    public static boolean partiallyCovered(Box target, Box front) {
        if (target == null || front == null) return false;
        float w = min(target.right(),front.right()) - max(target.left(),front.left());
        float h = min(target.bottom(),front.bottom()) - max(target.top(),front.top());
        return w > 0 && h > 0 && (w < .9f*target.width() || h < .9f*target.height());
    }

    // A short, paint-only handoff may precede the editor semantics. These
    // are the player's actual two bounds, never estimated action slots.
    public static List<Box> openingPlayer(List<Node> nodes, Box window) {
        if (window == null || nodes.size()!=2) return List.of();
        Node a=nodes.get(0), b=nodes.get(1);
        if (playbackRole(a.label)==2) { Node swap=a; a=b; b=swap; }
        if (playbackRole(a.label)!=1 || playbackRole(b.label)!=2) return List.of();
        Box play=a.bounds, mute=b.bounds;
        float h=max(play.height(),mute.height()), w=window.width();
        if (!window.contains(play) || !window.contains(mute) ||
            play.centerY() < window.centerY() || mute.centerX()-play.centerX() < .55f*w ||
            abs(play.centerX()+mute.centerX()-2*window.centerX()) > .09f*w ||
            abs(play.centerY()-mute.centerY()) > .18f*h ||
            min(play.height(),mute.height()) < .72f*h || h > .2f*window.height()) return List.of();
        return List.of(play,mute);
    }

    // Some builds merge the player subtree. In that case only the video
    // editor at the verified second slot may authorize an upper backdrop.
    // Its actual shape still has to match a live clip AND backdrop filter.
    public static boolean videoViewer(List<Node> nodes, List<Box> row) {
        if (row.size() != 5) return false;
        float pitch = (row.get(4).centerX() - row.get(0).centerX()) * .25f;
        if (!(pitch > 0)) return false;
        Box middle = row.get(2), play = null, mute = null;
        boolean clip = false;
        for (Node n : nodes) {
            Box b = n.bounds;
            if (b.equals(row.get(1)) && clipAction(PREFIX.matcher(n.label.strip()).replaceFirst(""))) clip = true;
            int role = playbackRole(n.label);
            if (role == 0) continue;
            float above = (middle.centerY() - b.centerY()) / pitch;
            if (above < .6f || above > 1.8f) continue;
            if (role == 1) {
                if (play != null) return false;
                play = b;
            } else {
                if (mute != null) return false;
                mute = b;
            }
        }
        if (play == null || mute == null) return clip;
        return abs(play.centerY() - mute.centerY()) < .18f*pitch &&
                abs((play.centerX() + mute.centerX())*.5f - middle.centerX()) < .25f*pitch &&
                mute.centerX() - play.centerX() > 3.4f*pitch &&
                mute.centerX() - play.centerX() < 5.2f*pitch;
    }

    // Drawing bounds only. Never keep or invoke the viewer's native commands.
    public static int viewerActionIndex(String label) {
        String action = PREFIX.matcher(label.strip()).replaceFirst("");
        if (clipAction(action)) return 1;
        return switch (action) {
                case "发送", "傳送", "分享", "Send", "Share" -> 0;
                case "编辑", "編輯", "Edit" -> 1;
                case "收藏", "已收藏", "取消收藏", "添加到收藏", "Added to favorites", "Favorite", "Favourite",
                     "Remove from favorites", "Add to favorites", "Unfavorite" -> 2;
                case "删除", "刪除", "Delete" -> 3;
                case "更多", "More" -> 4;
                default -> -1;
        };
    }
    public static List<Box> viewerActions(List<Node> nodes, Box window) {
        return viewerActions(nodes,window,true);
    }

    // A gesture arena can disable every action while leaving its artwork in
    // the scene. A drawing-only row must still identify all five labels.
    public static List<Box> viewerArtwork(List<Node> nodes, Box window) {
        return viewerActions(nodes,window,false);
    }

    public static boolean competingRows(List<Node> nodes, Box window) {
        if (window==null) return true;
        int seen=0;
        for (Node n:nodes) {
            if (n.bounds.centerY()<window.top()+.72f*window.height()) continue;
            int role=viewerActionIndex(n.label);
            if (role<0) continue;
            int bit=1<<role;
            if ((seen&bit)!=0) return true;
            seen|=bit;
        }
        return false;
    }

    private static List<Box> viewerActions(List<Node> nodes, Box window, boolean interactive) {
        if (window == null) return List.of();
        Box[] row = new Box[5];
        for (Node n : nodes) {
            Box b = n.bounds;
            if ((interactive && !n.clickable) || b.centerY() < window.top()+.72f*window.height()) continue;
            int i = viewerActionIndex(n.label);
            if (i < 0) continue;
            if (row[i] != null) return List.of();
            row[i] = b;
        }
        // A filled favourite sometimes only announces its state. Accept
        // that single middle action if the other four uniquely bracket it.
        if (row[0]==null || row[1]==null || row[3]==null || row[4]==null) return List.of();
        float dx=(row[4].centerX()-row[0].centerX())/4, h=row[0].height();
        if (dx < .6f*h || dx > 3*h) return List.of();
        if (row[2]==null) {
            if (!interactive) return List.of();
            for (Node n : nodes) {
                if (!n.clickable || abs(n.bounds.centerX()-row[0].centerX()-2*dx)>.12f*dx ||
                        abs(n.bounds.centerY()-row[0].centerY())>.1f*h) continue;
                if (row[2]!=null) return List.of();
                row[2]=n.bounds;
            }
        }
        for (int i=0;i<5;i++) {
            Box b=row[i];
            if (b==null || abs(b.centerY()-row[0].centerY())>.1f*h ||
                    abs(b.centerX()-row[0].centerX()-i*dx)>.12f*dx ||
                    abs(b.height()-h)>.2f*h || b.width()>1.25f*dx || b.width()<.36f*dx) return List.of();
        }
        return List.of(row);
    }

    // The viewer's five actions can disappear for the entire pinch. Their
    // lifetime must not decide whether we can match the home plates below.
    // This state never owns a node, a button or a window. The caller must
    // revalidate the original parent and the foreground route on every scan.
    public static final class PhotoReturn {
        private long homeAt = -1, windowAt = -1, pairAt = -1, firstPairAt = -1;
        private boolean photo, toolbar, drawn;
        private GalleryFooterBinding reference;
        public void clear() { homeAt = windowAt = -1; obscured(); photo = toolbar = drawn = false; reference = null; }
        public void home(GalleryFooterBinding pair, long now) {
            clear();
            if (pair != null && pair.search != null) {
                reference = pair;
                homeAt = windowAt = now;
            }
        }
        public GalleryFooterBinding reference() { return reference; }
        public boolean toolbarSeen() { return toolbar; }
        public void viewer(long now, boolean rendered) {
            photo = true;
            drawn |= rendered;
            obscured();
            windowAt = now;
        }
        public void pairDrawn(long now) {
            // The return animation starts with the first linked draw. A
            // second proof after accessibility catches up must not extend it.
            if (firstPairAt < 0) firstPairAt = now;
            pairAt = now;
        }
        public long transitionStart() { return firstPairAt; }
        // The native linked draw can lead the return of the virtual actions
        // by several seconds. Only the old Albums button may paint during
        // that gap. No click or row confirmation can consume this permission.
        public boolean albumPaint(long now, long budget) {
            return reference != null && reference.selected == 1 && !toolbar &&
                    firstPairAt >= 0 && pairAt >= firstPairAt && now >= pairAt && now - firstPairAt < budget;
        }
        // A screenshot or another task can obscure the app for an arbitrary
        // time. A new foreground scan must not consume an old return drawing.
        public void obscured() { firstPairAt = pairAt = -1; }
        public boolean confirmed(GalleryFooterBinding live, long scan) {
            return reference != null && live != null && live.search != null &&
                pairAt >= 0 && scan >= pairAt && scan-pairAt <= 800 &&
                live.leftSlot.centerX() < live.rightSlot.centerX() &&
                live.search.left() >= live.tabs.right();
        }
        // Flutter can keep reporting the underlying home tabs indefinitely.
        // After a real viewer draw or action row, only a paired return draw
        // can give those nodes ownership again in this same window.
        public boolean blocksTabs(boolean sameParent, boolean returning) {
            return sameParent && reference != null && !returning && (drawn || toolbar);
        }
        public boolean keep(boolean sameParent, boolean incomplete, boolean viewer, long now) {
            return keep(sameParent,incomplete,viewer,now,viewer);
        }
        public boolean keep(boolean sameParent, boolean incomplete, boolean viewer, long now, boolean liveToolbar) {
            if (reference == null || !sameParent || (incomplete && (windowAt < 0 || now-windowAt >= 1500))) {
                clear();
                return false;
            }
            if (!incomplete) {
                windowAt = now;
                if (viewer) {
                    photo = toolbar = true;
                    pairAt = -1;
                    // Disabled labels can linger throughout the exit. They
                    // revoke input proof but cannot restart the visual clock.
                    if (liveToolbar) firstPairAt = -1;
                }
            }
            // Opening an album from Albums hides the tabs without ever
            // creating the photo viewer's five-button strip. Keep the
            // drawing reference for this verified parent, with no input.
            // A standalone Add button cannot match the linked home pair.
            return photo || reference.selected == 1 || (homeAt >= 0 && now-homeAt < 1000);
        }
    }

    // Geometry only. The cache never owns a node or a command. Neither a
    // timer tick nor a repeat of a missing scan renews the reference.
    public static final class ViewerAnchor {
        private List<Box> row = List.of();
        private Object token;
        private int pid, window, rotation;
        private long verified;
        public void clear() { row=List.of(); token=null; verified=0; }
        public boolean matchesOwner(int process,int id,int orientation,Object current) {
            return current!=null && token==current && pid==process && window==id && rotation==orientation;
        }
        public boolean owns(int process,int id,int orientation,Object current,long scan) {
            return matchesOwner(process,id,orientation,current) && scan-verified<1500;
        }
        public void drawn(long now) {
            if (!row.isEmpty() && now>=verified && now-verified<1500) verified=now;
        }
        public List<Box> resolve(List<Box> live, int process, int id, int orientation,
                                 Object current, boolean eligible, long scan) {
            if (!eligible || process<=0 || id<0) { clear(); return List.of(); }
            if (!owns(process,id,orientation,current,scan)) clear();
            if (live.size()==5) {
                if (current==null) return live;
                row=List.copyOf(live);
                pid=process; window=id; rotation=orientation; token=current;
                verified=Math.max(scan,verified);
            }
            return row;
        }
    }

    public static GalleryFooterBinding resolve(List<Node> nodes) {
        Node photos = null, albums = null, action = null;
        boolean ambiguousAction = false;
        for (Node n : nodes) {
            if (!n.selected && !n.clickable) continue; // e.g. the Photos page heading
            switch (role(n.label)) {
                case PHOTOS -> {
                    if (photos != null) return null;
                    photos = n;
                }
                case ALBUMS -> {
                    if (albums != null) return null;
                    albums = n;
                }
                case SEARCH -> {
                    if (action != null) ambiguousAction = true;
                    action = n;
                }
            }
        }
        if (photos == null || albums == null || photos.selected == albums.selected) return null;
        Box a = photos.bounds, b = albums.bounds;
        float h = max(a.height(), b.height());
        float dx = abs(a.centerX() - b.centerX());
        if (abs(a.centerY() - b.centerY()) > .08f*h || abs(a.height() - b.height()) > .1f*h ||
                abs(a.width() - b.width()) > .15f*max(a.width(), b.width()) ||
                dx < .6f*a.width() || dx > 1.2f*a.width()) return null;
        Box pair = new Box(min(a.left(), b.left()), min(a.top(), b.top()),
                max(a.right(), b.right()), max(a.bottom(), b.bottom()));
        if (viewerCovers(nodes, pair)) return null;
        Box button = null;
        if (action != null && !ambiguousAction && action.clickable) {
            Box r = action.bounds;
            if (abs(r.centerY() - pair.centerY()) < .1f*h &&
                    abs(r.width() - r.height()) < .1f*h && r.height() >= .9f*h && r.height() <= 1.3f*h &&
                    (r.left() >= pair.right() || r.right() <= pair.left())) button = r;
        }
        boolean normal = a.centerX() < b.centerX();
        return new GalleryFooterBinding(pair, button, normal ? a : b, normal ? b : a,
                normal == photos.selected ? 0 : 1);
    }
}
