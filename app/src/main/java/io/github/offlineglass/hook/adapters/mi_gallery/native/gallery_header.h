#pragma once
#include "gallery_curve.h"

namespace gallery {
// Photos has a pair of actions, Albums has just the More action. The
// foreground stays in its native display lists, including press animations.
struct HeaderPair {
    // The covered home already paints the linked footer in its own
    // filters. Only a confirmed, resting Albums pair may lend its prior
    // More anchor to this paint. Never turn this into an interactive
    // generation or reinterpret a player/editor union as a header.
    static constexpr unsigned albumPaint=3;
    static bool menuPass(unsigned active) { return active==1 || active==albumPaint; }
    static bool single(const Footer& f) {
        const auto& a=f.home.header[0];
        return f.home.selected==2 && !a.left && !a.top && !a.right && !a.bottom &&
            f.home.header[1].width()>0 && f.home.header[1].height()>0;
    }
    static bool returningAlbum(const Footer& f) {
        return f.home.active==albumPaint && gallery::covered(f) && CoveredRow::albumLayout(f) &&
            single(f) && !(f.frame&0x10000000u) && (!f.home.menuKind || f.home.menuKind==2);
    }
    static bool menuActive(const Footer& f) {
        return homeActive(f) || returningAlbum(f);
    }
    static float pitch(const Footer& f) {
        const auto& z=f.home.header[1];
        if (!single(f)) return z.x()-f.home.header[0].x();
        // Same two semantic envelopes as GalleryFooterBinding.
        return fabsf(z.width()-z.height())<.04f*z.width() ?
            (z.width()+z.height())*(26.f/44.f) : z.width()*(52.f/28.f);
    }
    static unsigned anchor(const Footer& f,Box b) {
        // 2 is the original, input-suspended Photos surface beneath a
        // system overlay. No menu, tab selection or gesture may use it.
        if (f.viewerId || !f.glass || (!returningAlbum(f) &&
            (!f.generation || (f.home.active!=1 && f.home.active!=2)))) return 0;
        const auto& a=f.home.header[0];
        const auto& z=f.home.header[1];
        const float gap=pitch(f), scale=f.search.height();
        if (single(f)) {
            if (!(scale>0 && gap>.74f*scale && gap<1.26f*scale &&
                  (fabsf(z.width()-z.height())<.04f*z.width() ||
                   (z.height()>.31f*gap && z.height()<.51f*gap)) &&
                  z.left>0 && z.top>0 && z.bottom<f.search.top)) return 0;
            return fabsf(z.x()-b.x())<.045f*gap && fabsf(z.y()-b.y())<.045f*gap ? 2u : 0u;
        }
        if (!(scale>0 && a.width()>0 && z.width()>0 && a.height()>0 && z.height()>0 &&
            a.right<=z.left && gap>.74f*scale && gap<1.26f*scale &&
            fabsf(a.y()-z.y())<.09f*scale)) return 0;
        for (unsigned i=0;i<2;i++) {
            const auto& box=f.home.header[i];
            if (fabsf(box.x()-b.x())<.045f*gap && fabsf(box.y()-b.y())<.045f*gap) return i+1;
        }
        return 0;
    }
    static bool valid(const Footer& f) {
        return anchor(f,f.home.header[1])==2 && (single(f) || anchor(f,f.home.header[0])==1);
    }
    static unsigned circle(const Footer& f,Box b) {
        const auto side=anchor(f,b);
        if (!side) return 0;
        const float d=b.height(), gap=pitch(f);
        return d>.72f*gap && d<gap && fabsf(b.width()-d)<.04f*d ? side : 0;
    }
    static Box plate(const Footer& f,Box b) {
        const float radius=b.height()*.5f;
        return {f.home.header[single(f)?1:0].x()-radius,b.top,f.home.header[1].x()+radius,b.bottom};
    }
    static Box surface(const Footer& f) {
        const auto& a=f.home.header[single(f)?1:0];
        const auto& z=f.home.header[1];
        const float r=.5f*roundf(pitch(f)*(44.f/52.f));
        const float y=.5f*(a.y()+z.y());
        return {a.x()-r,y-r,z.x()+r,y+r};
    }
    void* owner{};
    uint32_t pid{}, generation{}, pending{}, painted{};
    Box target{},source{};
    int64_t start{};
    unsigned covered{};
    bool sameSurface(void* canvas,const Footer& f) const {
        if (!owner || canvas!=owner || pid!=f.pid || generation!=routeTicket(f) ||
            !valid(f)) return false;
        const Box live=surface(f);
        return fabsf(target.left-live.left)<1 && fabsf(target.right-live.right)<1 &&
               fabsf(target.top-live.top)<1 && fabsf(target.bottom-live.bottom)<1;
    }
    // The full-width scene or toolbar behind the actions starts another
    // pass. Footer clips and a change of popup semantics do not.
    bool newPass(void* canvas,Box b) const {
        return painted && canvas==owner && fabsf(b.left)<2 && fabsf(b.top)<2 &&
               b.right>=target.right && b.bottom>=target.bottom;
    }
    bool current(void* canvas,const Footer& f,int64_t now) const {
        return now>=start && now-start<8000000 && sameSurface(canvas,f);
    }
    // Flutter paints the new toolbar before the footer endpoint, which in
    // turn precedes the accessibility row. The actual incoming Settings disk
    // can establish the pair within this paint, even on a cold Albums start.
    // Work on a callback-local copy; never publish a node or select a page.
    bool incomingPhotos(void* canvas,Footer& f,Box b,int64_t now,bool clip) const {
        if (!canvas || !single(f) || !valid(f) || f.home.active!=1 || f.home.menuKind ||
            f.home.selectionProbe>=0x10000000u) return false;
        const auto more=f.home.header[1];
        const float gap=pitch(f);
        f.home.header[0]={more.left-gap,more.top,more.right-gap,more.bottom};
        const bool first=clip && circle(f,b)==1 &&
            fabsf(b.height()-gap*(44.f/52.f))<.06f*gap;
        if (first || ((pending==1 || (painted&1)) && current(canvas,f,now))) return true;
        f.home.header[0]={};
        return false;
    }
    // One shared plate per pair. In the absence of a recorded background
    // pass a repeated outer button begins the next pair. A retained inset
    // of the same button or its as-yet unseen neighbour contributes ink.
    bool sibling(void* canvas,const Footer& f,Box b,int64_t now) const {
        if (!painted || now<start || now-start>=100000000 || !sameSurface(canvas,f)) return false;
        const unsigned side=circle(f,b);
        if (!side) return false;
        return !(painted&side) || (now-start<8000000 && b.height()<source.height()-1 &&
            source.height()-b.height()<.1f*target.height());
    }
    // Every clip of this pair gets the same physical contour, even when
    // the engine uses a different local origin for each native child.
    bool begin(void* canvas,const Footer& f,Box b,unsigned side,int64_t now,unsigned mask=0) {
        if (!sibling(canvas,f,b,now)) {
            *this={canvas,f.pid,routeTicket(f),side,0,surface(f),b,now,mask};
            return true;
        }
        // Coverage belongs to the native icons, never to the glass.
        covered=mask;
        start=now;
        pending=side;
        return false;
    }
    bool reuse(void* canvas,const Footer& f,Box b,int64_t now) {
        if (!sibling(canvas,f,b,now)) return false;
        const auto side=circle(f,b);
        if (!(painted&side)) source=b;
        painted|=side;
        start=now;
        pending=0;
        return true;
    }
    unsigned confirm(void* canvas,const Footer& f,Box b,int64_t now) {
        if (!pending || !current(canvas,f,now) || circle(f,b)!=pending ||
            fabsf(source.height()-b.height())>2) return 0;
        const auto side=pending;
        pending=0;
        painted|=side;
        return side;
    }
    static unsigned glyph(const Footer& f,Box b,unsigned ops,unsigned depth) {
        if (ops!=1 || depth!=1) return 0;
        const auto side=anchor(f,b);
        if (!side) return 0;
        // Only the glyph in this button's own layer. No menu labels,
        // check marks, disclosure arrows or moving trigger glyphs.
        const float scale=surface(f).height()/44.f;
        return fabsf(b.width()/scale-(side==1 ? 22.f : 4.f))<2.f &&
               fabsf(b.height()/scale-(side==1 ? 21.f : 20.f))<2.f ? side : 0u;
    }
    bool obscuredIcon(void* canvas,const Footer& f,Box b,unsigned ops,unsigned depth,int64_t now) const {
        return (covered&painted) && current(canvas,f,now) && (glyph(f,b,ops,depth)&covered&painted);
    }
    static unsigned decoration(const Footer& f,Box b,unsigned ops,unsigned depth) {
        // The icon, face and padded shadow are separate display lists.
        // The shadow can precede its clip. Require the semantic anchors
        // and resolve its own centre independently of traversal order.
        if (!ops || ops>8 || !depth || depth>4) return 0;
        const auto side=anchor(f,b);
        if (!side) return 0;
        const float gap=pitch(f);
        // Impeller's shadow bounds include the blur kernel. Its padding
        // changes independently of the button diameter. A centred,
        // square list extends past the adjacent button centre, whereas
        // the glyph and pressed face both fit within a single slot.
        // A menu opening from this very anchor can initially be almost
        // square. The tolerance follows the control pitch, not menu size.
        if (fabsf(b.width()-b.height())>.05f*gap) return 0;
        if (b.height()>2*gap && b.width()>2*gap) return side;
        // A disk-sized inner fill can be recorded separately from the
        // padded shadow. Both are larger than the 22x21 and 4x20 glyphs.
        const float disk=gap*(44.f/52.f);
        return fabsf(b.height()-disk)<.085f*disk ? side : 0;
    }
};
}
