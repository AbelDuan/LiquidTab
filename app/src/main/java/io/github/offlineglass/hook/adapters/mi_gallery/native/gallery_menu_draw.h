#pragma once
#include "gallery_menu_motion.h"
#include "gallery_menu_contour.h"

namespace gallery {
// Impeller sends the shadow, clip, backdrop and ink separately. They must
// share one pose even if the host publishes a semantics update in between.
struct MenuDraw {
    MenuMotion motion{};
    enum Phase { Empty, Shadow, Clip, Filter };
    struct Draw : MenuCandidate {
        MenuPaint pose{};
        Phase phase{};
        bool moving{};
    };
    Draw draws[3]{};
    int64_t lastDraw{};
    bool transforming{};
    uint32_t receipt{};
    // Kind zero is a one-shot question about a live, independently
    // identified panel while Flutter has not exposed any command rows.
    // It cannot select a tab, claim a side, or acknowledge a closing icon.
    bool acceptsProof(const Footer& f,unsigned kind,bool onHeader) const {
        const auto proof=f.home.selectionProbe;
        if ((proof&0xf0000000u)!=0x10000000u || proof==receipt ||
            (proof&3u)!=f.home.menuKind || !kind || kind>3) return false;
        if (f.home.menuKind) return f.home.menuKind==kind;
        return kind<3 && !onHeader && !motion.returning(f,kind);
    }
    // The ordinary button, bottom bar and returning menu are separate
    // paint groups. Only geometry survives between them, never a layer.
    MenuCandidate base{},visible{};
    Draw dock{};
    Box anchors[2]{};
    // One optical owner per paint. Flutter paints the free action before
    // the popup. Its clip can take the spring back when the popup shrinks,
    // then continue after Flutter drops the popup display list.
    MenuPaint absorption{};
    bool awaitingPanel{}, headerPainted{};

    static bool eligible(const Footer& f) {
        return HeaderPair::menuActive(f) && f.glass && f.density>0 &&
            HeaderPair::valid(f);
    }
    bool ownsMenu(const Footer& f,int64_t now) const {
        if (!visible.side || visible.pid!=f.pid || visible.generation!=routeTicket(f) ||
            now<visible.at || !eligible(f) || (f.home.menuKind && f.home.menuKind!=3 &&
            f.home.menuKind!=visible.side)) return false;
        for (unsigned i=0;i<2;++i)
            if (fabsf(anchors[i].x()-f.home.header[i].x())>1.f ||
                fabsf(anchors[i].y()-f.home.header[i].y())>1.f) return false;
        return true;
    }
    void header(const Footer& f,int64_t now,unsigned button=0) {
        if (!eligible(f)) { *this={}; return; }
        absorption={};
        headerPainted=false;
        if (visible.side && !ownsMenu(f,now)) {
            visible={};
            awaitingPanel=false;
        }
        if (button && visible.side) {
            const bool missing=awaitingPanel && !f.home.menuKind;
            const bool dismissed=!f.home.menuKind && button==visible.side && !motion.moving();
            if (motion.returning(f,visible.side) || missing || dismissed) {
                absorption=motion.advanceClose(f,visible.side,now);
                if (!absorption.kind || !motion.moving()) {
                    absorption={};
                    visible={};
                }
            }
            awaitingPanel=visible.side!=0;
        }
        if (lastDraw && !f.home.menuKind && now-lastDraw>100000000) {
            for (auto& d:draws) d={};
            lastDraw=0;
        }
    }
    void submitted(const Footer& f,const Draw& d) {
        if (d.side==3) return; // the disclosure does not replace its parent
        awaitingPanel=false;
        visible=d;
        anchors[0]=f.home.header[0];
        anchors[1]=f.home.header[1];
    }
    unsigned coverage(const Footer& f,int64_t now) const {
        // Both icons and the entire plate belong to the group portal.
        // This applies even when the panel no longer overlaps its anchor.
        return ownsMenu(f,now) ? 3u : 0u;
    }
    // At the top of Photos Flutter may omit the entire inactive button
    // background and replay only its icon. There is then no HeaderPair
    // filter to mark the icon covered. Use the submitted portal itself,
    // never a guessed position or a retained glyph on a different canvas.
    bool siblingGlyph(void* owner,const Footer& f,Box b,unsigned ops,unsigned depth,int64_t now) const {
        if (!owner || visible.canvas!=owner || !ownsMenu(f,now)) return false;
        // The row list can lag the native contraction by a second. Once
        // Flutter stops drawing the closing panel its sibling must return
        // even if the last accessibility snapshot still lists four rows.
        if (now-visible.at>80000000 && (!f.home.menuKind || motion.returning(f,visible.side))) return false;
        return HeaderPair::glyph(f,b,ops,depth)==3-visible.side;
    }
    bool returningIcon(void* owner,const Footer& f,Box ink,unsigned ops,unsigned depth,int64_t now) const {
        // Flutter can keep only the moving icon, with no clip or filter
        // in the final list. Require our live return on this canvas and
        // the selected glyph's dimensions and diagonal, not just its area.
        if (!absorption.kind || !headerPainted || base.canvas!=owner || !base.pending(owner,now) ||
            ops!=1 || depth!=1 || !ownsMenu(f,now) || !motion.returning(f,visible.side)) return false;
        const auto a=f.home.header[visible.side-1];
        const float dp=MenuCandidate::sceneScale(f);
        const float dx=(a.x()-ink.x())/dp,dy=(ink.y()-a.y())/dp;
        return dx>=-2 && dy>=-2 && dx<28 && dy<31 && fabsf(dx-dy)<9 &&
            fabsf(ink.width()/dp-(visible.side==1 ? 22.f:4.f))<2 &&
            fabsf(ink.height()/dp-(visible.side==1 ? 21.f:20.f))<2;
    }
    bool usesHeader(const Draw& d,void* owner,const Footer& f,int64_t now) const {
        if (d.side==3 || !headerPainted || base.canvas!=owner ||
            base.pid!=f.pid || base.generation!=routeTicket(f) || now<base.at ||
            now-base.at>=100000000) return false;
        // The very first contracted paint still coincides with the
        // just-drawn capsule. On return the header advances the same clock.
        if (HeaderPair::single(f) && !base.pending(owner,now)) return false;
        return absorption.kind || (d.moving && d.pose.opacity<=.001f);
    }
    void shared(void* owner,const Footer& f,Box plate,unsigned side,int64_t now) {
        base={owner,f.pid,routeTicket(f),now,plate,side};
        dock={};
    }
    void nextPass() {
        base={};
        headerPainted=false;
        absorption={};
        dock={};
        for (auto& d:draws) d={};
    }
    void sibling(void* owner,const Footer& f,Box b,int64_t now) {
        if (base.pending(owner,now) && base.pid==f.pid && base.generation==routeTicket(f))
            base.side|=HeaderPair::circle(f,b);
    }
    bool docked(void* owner,const Footer& f,Box b,int64_t now) const {
        return dock.side && dock.matches(owner,f,b,now) && eligible(f) &&
               (!f.home.menuKind || f.home.menuKind==dock.side) &&
               HeaderPair::circle(f,dock.pose.source)==dock.side;
    }
    // The shadow, clip and filter can be retained independently. A
    // button-sized return over an existing capsule contributes only ink.
    bool tryDock(void* owner,const Footer& f,Box b,Box local,int64_t now,Phase phase,
                 unsigned shadowSide=0) {
        // Albums has no free sibling. Suppressing its last filter can
        // remove the only surface still capable of drawing the return.
        if (!owner || !eligible(f) || HeaderPair::single(f)) return false;
        if (phase!=Shadow && dock.phase!=Filter && docked(owner,f,b,now)) {
            dock.phase=phase;
            if (phase==Filter) base={};
            return true;
        }
        const float diameter=44.f*MenuCandidate::sceneScale(f);
        if (!(fabsf(b.width()-diameter)<.035f*diameter &&
              fabsf(b.height()-diameter)<.035f*diameter)) return false;
        const unsigned circle=HeaderPair::circle(f,b);
        const unsigned layout=shadowSide ? shadowSide : MenuCandidate::identify(f,b,local);
        const bool tail=ownsMenu(f,now) && motion.returning(f,visible.side);
        const bool diskLayout=fabsf(local.width()-44.f)<1.f && fabsf(local.height()-44.f)<1.f;
        const unsigned side=layout ? layout : circle ? circle :
            (tail && diskLayout ? visible.side : 0u);
        if (!side || side>2 || (circle && circle!=side) ||
            (f.home.menuKind && f.home.menuKind!=side)) return false;
        const auto& a=f.home.header[side-1];
        const bool returning=tail && visible.side==side;
        const float dx=a.x()-b.x(),dy=b.y()-a.y();
        // The tall two-subtitle menu travels farther vertically. Verify
        // its closing diagonal against the pitch of the two live slots.
        const float pitch=HeaderPair::pitch(f);
        if (!circle && !(returning && (layout || diskLayout) && dx>-.07f*diameter &&
            dy>-.07f*diameter && dx<.52f*pitch && dy<.56f*pitch &&
            fabsf(dx-dy)<.2f*diameter)) return false;
        const bool sharedPlate=base.pending(owner,now) && base.pid==f.pid &&
            base.generation==routeTicket(f) && (base.side&(3-side)) &&
            fabsf(base.clip.y()-a.y())<.06f*diameter &&
            fabsf(base.clip.x()-HeaderPair::surface(f).x())<2.f &&
            fabsf(base.clip.height()-diameter)<.06f*diameter;
        // An on-anchor 44-unit control with no popup evidence is an
        // ordinary header callback, even when it follows the footer.
        if (!layout && circle) return false;
        // Without a fresh plate only the final physical contraction can
        // bridge the gap. A later press on the same anchor starts anew.
        if (!sharedPlate && !(returning && (layout || (!circle && diskLayout)) &&
            phase!=Shadow && visible.canvas==owner && now-visible.at<100000000))
            return false;
        const float r=(sharedPlate ? base.clip.height() : diameter)*.5f;
        const float y=sharedPlate ? base.clip.y() : a.y();
        MenuPaint p{};
        p.source={a.x()-r,y-r,a.x()+r,y+r};
        p.opacity=0;
        dock={{owner,f.pid,routeTicket(f),now,b,side},p,phase,true};
        if (phase==Filter) base={};
        return true;
    }
    const Draw* pending(void* owner,int64_t now) const {
        for (const auto& d:draws)
            if ((d.phase==Shadow || d.phase==Clip) && d.pending(owner,now)) return &d;
        return nullptr;
    }
    // During the return Flutter may change 200x192 into an already
    // projected clip and finally a translating 44x44 list. A live More
    // contraction can lend its spring to those lists, never start one.
    bool albumReturn(void* owner,const Footer& f,Box b,Box local,int64_t now) const {
        if (!owner || visible.canvas!=owner || visible.side!=2 || !HeaderPair::single(f) ||
            !ownsMenu(f,now) || now-visible.at>=100000000 || !motion.returning(f,2) ||
            !motion.moving()) return false;
        const float dp=MenuCandidate::sceneScale(f);
        const float w=b.width()/dp,h=b.height()/dp;
        const float dx=(b.right-f.home.header[1].x())/dp;
        const float dy=(f.home.header[1].y()-b.top)/dp;
        const bool terminal=fabsf(w-44.f)<1.6f && fabsf(h-44.f)<1.6f;
        // A centered, actual button is handled by header() itself.
        const bool panel=fabsf(local.width()-200.f)<1 && fabsf(local.height()-192.f)<1;
        if (!panel && HeaderPair::circle(f,b)) return false;
        return (panel || (fabsf(local.width()-w)<2 && fabsf(local.height()-h)<2)) &&
            w>=42 && w<=200 && (terminal || b.width()<=visible.clip.width()+2*dp) &&
            fabsf(h-w+(w-44.f)*(8.f/156.f))<4 && dx>=-6 && dx<28 &&
            dy>=-9 && dy<34 && fabsf(dx-dy)<9;
    }
    Draw* project(void* owner,const Footer& f,Box b,Box logical,unsigned side,Phase phase,int64_t now,
                  bool continuing=false) {
        if (!owner || !side || side>3 || !eligible(f)) return nullptr;
        // A retained clip can be expressed in pixels instead of the
        // unscaled local layout. Only a verified primary can get here.
        if (side<3 && (logical.width()<180 || logical.width()>221))
            logical=MenuCandidate::layoutFromShadow(f,b,side);
        auto& d=draws[side-1];
        if (d.phase==Clip && phase!=Shadow && d.matches(owner,f,b,now)) {
            d.phase=phase;
            d.clip=b;
            return &d;
        }
        // A shadow can have its own rounded extent, or be submitted
        // without a card at all. Preview it on a copy. Only the real
        // clip/filter may turn, settle or restart the menu spring.
        if (phase==Shadow) {
            auto preview=motion;
            auto pose=preview.sample(f,b,logical,side,now);
            if (!pose.kind) return nullptr;
            d={{owner,f.pid,routeTicket(f),now,b,side},pose,phase,preview.moving()};
            return &d;
        }
        const bool paired=d.phase==Shadow && d.matches(owner,f,b,now);
        const auto time=paired ? d.at : now;
        const auto pose=continuing ? motion.advanceClose(f,side,time,b.width()) :
            motion.sample(f,b,logical,side,time);
        if (!pose.kind) return nullptr;
        lastDraw=now;
        d={{owner,f.pid,routeTicket(f),now,b,side},pose,phase,motion.moving()};
        return &d;
    }
    Draw* shadow(void* owner,const Footer& f,Box bounds,const float* m,int64_t now) {
        const bool alone=HeaderPair::single(f) && visible.canvas==owner && now-visible.at<100000000;
        const auto closing=(alone || (absorption.kind && base.pending(owner,now))) &&
            ownsMenu(f,now) && motion.returning(f,visible.side) ? visible.side : 0u;
        const auto side=MenuContour::shadow(f,bounds,m,closing);
        if (!side) return nullptr;
        // The kernel list is measured AFTER reveal scaling. Reconstruct the
        // four rows at layout scale from the verified header pitch. Refine
        // the full target from measured bounds once the list comes to rest.
        const Box plate=MenuContour::shadowPlate(bounds,m);
        if (tryDock(owner,f,plate,{},now,Shadow,side)) return &dock;
        if (HeaderPair::circle(f,plate)==side) return nullptr;
        return project(owner,f,plate,MenuCandidate::layoutFromShadow(f,plate,side),side,Shadow,now);
    }
    Draw* begin(void* owner,const Footer& f,Box b,Box logical,int64_t now) {
        if (albumReturn(owner,f,b,logical,now)) return project(owner,f,b,logical,2,Clip,now,true);
        unsigned side=MenuCandidate::identify(f,b,logical);
        if (!side) {
            if (HeaderPair::circle(f,b)) return nullptr;
            // The outside clip may use post-scale width, unlike the
            // inner filter. Only a matching padded shadow can identify it.
            for (const auto& d:draws) {
                if (d.phase!=Shadow || !d.matches(owner,f,b,now)) continue;
                if (side || (f.home.menuKind && f.home.menuKind!=d.side)) return nullptr;
                side=d.side;
            }
            if (side) logical=MenuCandidate::layoutFromShadow(f,b,side);
        }
        return project(owner,f,b,logical,side,Clip,now);
    }
    Draw* filter(void* owner,const Footer& f,Box b,Box logical,int64_t now) {
        // A retained path may not emit a round-rect clip at all. Require
        // the complete local layout + anchor trajectory, or four semantic
        // edges. A shadow by itself never authorizes a backdrop replacement.
        const bool continuing=albumReturn(owner,f,b,logical,now);
        const unsigned side=continuing ? 2u : MenuCandidate::identify(f,b,logical);
        if (!side) return nullptr;
        auto& d=draws[side-1];
        if (d.phase==Clip && !d.matches(owner,f,b,now)) {
            // A stale clip must not discard a subsequent independently
            // identified filter. Still reject conflicts within one frame.
            const bool expired=now>=d.at && now-d.at>=16666667 &&
                d.pid==f.pid && d.generation==routeTicket(f) && d.canvas==owner;
            if (!expired) return nullptr;
            d={};
        }
        return project(owner,f,b,logical,side,Filter,now,continuing);
    }
    const Draw* foreground(void* owner,const Footer& f,Box b,unsigned ops,unsigned depth,int64_t now) const {
        if (!eligible(f)) return nullptr;
        if (dock.phase==Filter && docked(owner,f,dock.clip,now) &&
            MenuContour::triggerInk(dock.clip,b,ops,depth)) return &dock;
        const Draw* found=nullptr;
        for (const auto& d:draws) {
            if (d.phase!=Filter || !d.pending(owner,now) || d.generation!=routeTicket(f) ||
                d.pid!=f.pid || !d.moving || !MenuContour::foreground(d.clip,b,ops,depth)) continue;
            if (found) return nullptr;
            found=&d;
        }
        return found;
    }
};
}
