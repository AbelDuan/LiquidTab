#pragma once
#include "gallery_footer.h"
#include <cstring>
#include <initializer_list>

namespace gallery {
inline bool visualOnly(const Footer& f) { return (f.viewerId&0x80000000u)!=0 || earlyVideo(f); }
inline bool videoViewer(const Footer& f) {
    if (!f.glass || !(f.lens[0]>0 && f.playback.lens[0]>0)) return false;
    if (f.playback.stage==2) return true; // confirmed playback draw, stack copy only
    if (!(f.frame&0x02000000u) || !covered(f) || preview(f)) return false;
    return f.viewerId || playerPair(f);
}

// A second, thinner backdrop above the editor. Reject the seek track,
// individual buttons, captions and the five-key surface itself.
inline bool playbackPlate(const Footer& f,Box b) {
    if (!videoViewer(f)) return false;
    if (!f.viewerId) {
        const auto& a=f.buttons[0];
        const auto& z=f.buttons[1];
        const float h=b.height();
        // Use only the real clip with both controls in its end caps.
        // A seek track, caption, footer or arbitrary full-width panel fails.
        return b.left>=0 && b.right<=f.playback.windowWidth &&
            b.top>=0 && b.bottom<=f.playback.windowHeight && h>0 &&
            fabsf(a.height()-h)<.22f*h && fabsf(z.height()-h)<.22f*h &&
            fabsf(a.y()-b.y())<.15f*h && fabsf(z.y()-b.y())<.15f*h &&
            fabsf(a.x()+z.x()-2*b.x())<.32f*h &&
            a.x()-b.left>.35f*h && a.x()-b.left<1.05f*h &&
            b.right-z.x()>.35f*h && b.right-z.x()<1.05f*h;
    }
    const float step=(f.buttons[4].x()-f.buttons[0].x())*.25f;
    const float row=f.buttons[2].y(), dy=row-b.y(), h=b.height();
    if (!(step>0 && h>.46f*step && h<.84f*step && dy>.84f*step && dy<1.52f*step &&
          fabsf(b.x()-f.buttons[2].x())<.14f*step)) return false;
    return viewerButtons(f,{b.left,row-.5f*step,b.right,row+.5f*step});
}

// Flutter paints the incoming page before publishing its accessibility
// children. Check the real round clip against the window's measured pair
// or its measured editor. Ratios are relative to those controls, not the
// display. This candidate still needs its own matching backdrop filter.
inline bool openingPlayback(const Footer& f,Box b) {
    const float w=f.playback.windowWidth,h=f.playback.windowHeight;
    if (f.playback.stage!=1 || !f.glass || !(f.lens[0]>0 && f.playback.lens[0]>0) ||
        (!covered(f) && !homeActive(f)) || preview(f) ||
        (covered(f) && (f.frame&0x04000000u)) ||
        !(w>0 && h>0 && w<=32768 && h<=32768 && b.top>.5f*h && b.bottom<h &&
          b.height()>0 && b.width()>5*b.height() && b.width()<=w &&
          b.right>0 && b.left<w)) return false;
    if (earlyVideo(f) && !playerPair(f)) return false;
    const auto& p=f.panel;
    const auto& s=f.search;
    const float unit=s.height(),pad=.5f*(unit-p.height());
    // The player and the action bar have the same width. The action
    // surface is twice the home panel including its measured insets.
    const float span=2*(p.width()+2*pad);
    const float scale=span>0 ? b.width()/span : 0.f;
    const float baseline=h*.5f+(p.y()-1.33f*unit-h*.5f)*scale;
    const bool paired=unit>0 && p.width()>unit && p.height()>.75f*unit && pad>=0 &&
        s.left>=p.right && s.right<=w && fabsf(s.width()-unit)<.06f*unit &&
        fabsf(p.y()-s.y())<.06f*unit && fabsf(p.left-pad+s.right-w)<.1f*unit &&
        scale>=.94f && scale<=1.02f && fabsf(b.height()-.79f*unit*scale)<.05f*unit &&
        fabsf(b.y()-baseline)<.16f*unit;
    // Stale accessible tabs under an album cannot confirm a return or
    // grant input. Accept only the centred player with the original pair.
    if (covered(f) && (f.frame&0x08000000u))
        return paired && fabsf(b.x()-.5f*w)<.15f*b.height();
    // An independent viewer may have no home pair. Check all five
    // actual action slots before using their pitch and baseline.
    if (!paired) {
        if (!f.viewerId) return false;
        const float pitch=(f.buttons[4].x()-f.buttons[0].x())*.25f;
        const float row=f.buttons[2].y();
        if (!(pitch>0 && fabsf(f.buttons[2].x()-w*.5f)<.14f*pitch &&
              fabsf(b.width()-5.24f*pitch)<.16f*pitch &&
              fabsf(b.height()-.67f*pitch)<.05f*pitch &&
              fabsf(row-b.y()-1.12f*pitch)<.10f*pitch &&
              viewerButtons(f,{(w-b.width())*.5f,row-.5f*pitch,(w+b.width())*.5f,row+.5f*pitch})))
            return false;
    }
    // Before the viewer exists, only a centred full plate qualifies.
    // The subsequent pager can translate either page, even before one
    // of them has ever submitted a centred clip on this render thread.
    return fabsf(b.x()-.5f*w)<.15f*b.height() ||
        (covered(f) && (f.viewerId || playerPair(f)));
}
inline bool samePlate(Box a,Box b) {
    return fabsf(a.x()-b.x())<3 && fabsf(a.y()-b.y())<3 &&
        fabsf(a.width()-b.width())<4 && fabsf(a.height()-b.height())<4;
}
inline bool pagingPlayback(const Footer& f,Box b) {
    return covered(f) && f.playback.windowWidth>0 && b.height()>0 &&
        fabsf(b.x()-.5f*f.playback.windowWidth)>.15f*b.height();
}
struct PlaybackCandidate {
    void* canvas{};
    uint32_t pid{},ticket{},row{};
    Box clip{};
    int64_t start{};
    Box anchor{},localAnchor{},localClip{};
    uint32_t anchorPid{},anchorRow{};
    void* acceptedCanvas{};
    int64_t acceptedAt{};
    uint32_t anchorTicket{};
    bool samePlayer(const Footer& f,Box b) const {
        // A sub-album may never publish the five keys. In that case we
        // have a real centred player, not a row ID. Only that proven
        // clip+filter on this route can authorize horizontal travel.
        return anchorTicket && anchorTicket==routeTicket(f) && anchorPid==f.pid &&
            covered(f) && !f.viewerId && !anchorRow && openingPlayback(f,anchor) &&
            b.right>0 && b.left<f.playback.windowWidth &&
            fabsf(b.width()-anchor.width())<4 && fabsf(b.height()-anchor.height())<4 &&
            fabsf(b.y()-anchor.y())<3;
    }
    bool current(void* owner,const Footer& f,int64_t now) const {
        return owner && owner==acceptedCanvas && pid==f.pid && ticket==routeTicket(f) &&
            row==f.viewerId && now>=acceptedAt && now-acceptedAt<16666667;
    }
    // Standalone player: only a second real clip+filter immediately below
    // this canvas's confirmed player can supply an editor. A known home
    // pair has stricter geometry and must never be bypassed here.
    bool earlyEditor(void* owner,const Footer& f,Box b,int64_t now) const {
        if (!earlyVideo(f) || !current(owner,f,now) || f.panel.width() || f.search.width() ||
            !playbackPlate(f,clip)) return false;
        const float h=clip.height(), gap=b.top-clip.bottom;
        return b.left>=0 && b.right<=f.playback.windowWidth && b.bottom<=f.playback.windowHeight &&
            fabsf(b.left-clip.left)<3 && fabsf(b.right-clip.right)<3 &&
            gap>.26f*h && gap<.82f*h && b.height()>1.12f*h && b.height()<1.46f*h;
    }
    bool follows(const Footer& f,Box b,Box local) const {
        if (samePlayer(f,b)) return true;
        if (!anchorRow || anchorPid!=f.pid || anchorRow!=(f.viewerId&0x7fffffffu) ||
            !playbackPlate(f,anchor)) return false;
        const float h=anchor.height(),scale=b.height()/h;
        // The player moves with the pager. For a lateral handoff require
        // the same local rectangle and baseline, and a visible part of
        // the exact anchored clip. A label translated by the same amount
        // cannot substitute for the playback layer.
        const float dx=fabsf(b.x()-anchor.x()),dy=fabsf(b.y()-anchor.y());
        // The incoming page can carry its offset in the clip or in the matrix.
        const float offset=(local.x()-localAnchor.x())*b.width()/fmaxf(1.f,local.width());
        const bool paging=dy<=.30f*h && fabsf(scale-1.f)<.05f &&
            (fabsf(local.left-localAnchor.left)<1.f || fabsf(offset-(b.x()-anchor.x()))<3.f) &&
            fabsf(local.top-localAnchor.top)<1.f &&
            f.playback.windowWidth>0 && b.right>h && b.left<f.playback.windowWidth-h;
        return scale>=.65f && scale<=1.1f &&
            fabsf(b.width()-anchor.width()*scale)<=4.f &&
            fabsf(local.width()-localAnchor.width())<=1.f &&
            fabsf(local.height()-localAnchor.height())<=1.f &&
            ((dx<=.55f*h && dy<=1.5f*h) || paging);
    }
    void begin(void* owner,const Footer& f,Box b,Box local,int64_t now) {
        acceptedCanvas=nullptr;
        canvas=owner; pid=f.pid; ticket=routeTicket(f); row=f.viewerId;
        clip=b; localClip=local; start=now;
    }
    bool accept(void* owner,const Footer& f,Box plate,int64_t now) {
        if (!canvas || owner!=canvas) return false;
        if (pid!=f.pid || ticket!=routeTicket(f) || row!=f.viewerId || now<start || now-start>=16666667) {
            canvas=nullptr;
            return false;
        }
        // Nested clips can submit their filters in reverse order. A sibling
        // filter must not consume the player's still-pending clip.
        const bool opening=openingPlayback(f,clip) || samePlayer(f,clip);
        if (!samePlate(clip,plate)) {
            // The pager can crop the filter's coverage to the visible
            // edge. Preserve the original clip for the G2 optical origin.
            if (!opening || !(clip.left<0 || clip.right>f.playback.windowWidth) ||
                !samePlate({fmaxf(0,clip.left),clip.top,fminf(f.playback.windowWidth,clip.right),clip.bottom},plate))
                return false;
        }
        canvas=nullptr;
        const bool anchored=playbackPlate(f,clip);
        if (!anchored && !opening && !follows(f,clip,localClip)) return false;
        acceptedCanvas=owner; acceptedAt=now;
        if (opening && !f.viewerId && covered(f) && !pagingPlayback(f,clip) && openingPlayback(f,clip)) {
            anchor=clip; localAnchor=localClip; anchorPid=pid; anchorRow=0; anchorTicket=ticket;
        } else if (anchored && !visualOnly(f) && localClip.height()>0 &&
            (pid!=anchorPid || row!=anchorRow || !playbackPlate(f,anchor))) {
            anchor=clip; localAnchor=localClip; anchorPid=pid; anchorRow=row;
            anchorTicket=0;
        }
        return true;
    }
};
// An incoming page can paint before its neighbour submits the filter.
// Separate the two pending clips and their uniforms. Never save images.
struct PlaybackLayers {
    PlaybackCandidate pages[2]{};
    unsigned next{};
    bool pending(void* canvas) const {
        return canvas && (pages[0].canvas==canvas || pages[1].canvas==canvas);
    }
    bool follows(const Footer& f,Box b,Box rect) const {
        return pages[0].follows(f,b,rect) || pages[1].follows(f,b,rect);
    }
    const PlaybackCandidate* current(void* owner,const Footer& f,int64_t now) const {
        for (auto i:{next^1u,next})
            if (pages[i].current(owner,f,now)) return &pages[i];
        return nullptr;
    }
    bool earlyEditor(void* owner,const Footer& f,Box b,int64_t now) const {
        const auto* page=current(owner,f,now);
        return page && page->earlyEditor(owner,f,b,now);
    }
    unsigned begin(void* canvas,const Footer& f,Box b,Box rect,int64_t now) {
        unsigned i=next;
        const auto occupied=[&](const PlaybackCandidate& p) {
            return p.canvas && p.ticket==routeTicket(f) && p.pid==f.pid && p.row==f.viewerId &&
                now>=p.start && now-p.start<16666667;
        };
        if (occupied(pages[i]) && !occupied(pages[i^1])) i^=1;
        next=i^1;
        auto& page=pages[i];
        const auto& other=pages[next];
        if (other.follows(f,b,rect) && !page.follows(f,b,rect)) {
            page.anchor=other.anchor; page.localAnchor=other.localAnchor;
            page.anchorPid=other.anchorPid; page.anchorRow=other.anchorRow;
            page.anchorTicket=other.anchorTicket;
        }
        page.begin(canvas,f,b,rect,now);
        return i;
    }
    int accept(void* canvas,const Footer& f,Box b,int64_t now) {
        for (auto i:{next^1u,next})
            if (pages[i].accept(canvas,f,b,now)) return int(i);
        return -1;
    }
};
inline void applyPlaybackOptics(Footer& f) {
    if (f.playback.stage==1) f.playback.stage=2;
    memcpy(f.lens,f.playback.lens,sizeof(f.lens));
    memcpy(f.response,f.playback.response,sizeof(f.response));
    memcpy(f.diffusion,f.playback.diffusion,sizeof(f.diffusion));
    f.tint=f.playback.tint;
}
inline Box visibleVideo(const Footer& f,Box plate) {
    return {fmaxf(0,plate.left),fmaxf(0,plate.top),
        fminf(f.playback.windowWidth,plate.right),fminf(f.playback.windowHeight,plate.bottom)};
}
// Pack the optical neighbourhood into the existing clip. The shader
// inverts this projection before reading the backdrop. Without a guard
// band every outward ray terminates on the same pixel at the plate edge.
inline Box videoCapture(const Footer& f,Box plate) {
    const float ray=fabsf(f.lens[3])*f.density;
    const float fill=2.6f*f.diffusion[3]*f.density;
    const float guard=fminf(.75f*plate.height(),ceilf(fmaxf(ray+2.f,fill)));
    if (!(guard>0 && f.density>0 && plate.width()>0 && plate.height()>0)) return visibleVideo(f,plate);
    return {fmaxf(0,plate.left-guard),fmaxf(0,plate.top-guard),
        fminf(f.playback.windowWidth,plate.right+guard),
        fminf(f.playback.windowHeight,plate.bottom+guard)};
}
// PassBlur is already in window space. The decoder's crop and rotation have
// been applied by the producer. Do not transform the G2 clip or foreground.
inline bool videoSource(const Footer& f,Box plate,int64_t w,int64_t h,Box& source) {
    const float width=f.playback.windowWidth,height=f.playback.windowHeight;
    const bool confirmed=f.playback.stage==2;
    const bool centered=confirmed || (f.viewerId ?
        fabsf(f.buttons[2].x()-.5f*width)<=.06f*width &&
        f.buttons[2].y()>.5f*height && f.buttons[2].y()<height : playerPair(f));
    if (!videoViewer(f) || !(width>0 && height>0 && width<=32768 && height<=32768 &&
        w>0 && h>0 && w<=width && h<=height &&
        fabsf(w*height-h*width)<=fmaxf(width,height) &&
        centered &&
        plate.width()>0 && plate.height()>0 && plate.top>=0 && plate.bottom<=height &&
        ((plate.left>=0 && plate.right<=width) || ((f.viewerId || confirmed) && plate.width()>.55f*width &&
         plate.width()<=width && visibleVideo(f,plate).width()>(confirmed?1.f:plate.height()) &&
         plate.y()>.5f*height)))) return false;
    const float x=w/width,y=h/height;
    const auto capture=videoCapture(f,plate);
    source={capture.left*x,capture.top*y,capture.right*x,capture.bottom*y};
    return true;
}
inline bool needsViewerProof(const Footer& f) {
    return covered(f) && !preview(f) && visualOnly(f) && (f.viewerId&0x7fffffffu) &&
        (f.frame&0x20000000u);
}

// Learn the toolbar only from a paired clip/filter and a real five-button
// row. Flutter can translate or scale this group separately from the
// accessibility tree during a photo drag. Never extrapolate a new anchor
// from another extrapolated sample.
struct ViewerGeometry {
    uint32_t row{};
    Box anchor{},localBounds{};
    void confirm(const Footer& f,Box screenBox,Box localBox) {
        if (!visualOnly(f) && viewerButtons(f,screenBox)) {
            row=f.viewerId;
            anchor=screenBox;
            localBounds=localBox;
        }
    }
    bool follows(const Footer& f,Box b,Box rect) const {
        if (!row || row!=(f.viewerId&0x7fffffffu) || !covered(f) || preview(f) || !f.glass ||
            !viewerButtons(f,anchor) || !(b.height()>0 && b.width()>3*b.height())) return false;
        const float h=anchor.height(), scale=b.height()/h;
        return scale>=.65f && scale<=1.10f &&
            fabsf(b.width()-anchor.width()*scale)<=4.f &&
            fabsf(rect.width()-localBounds.width())<=1.f &&
            fabsf(rect.height()-localBounds.height())<=1.f &&
            fabsf(b.x()-anchor.x())<=.55f*h && fabsf(b.y()-anchor.y())<=1.5f*h;
    }
};

struct Feedback {
    Box button{};
    float amount{};
    bool moving{};
    bool label(float x,float y) const {
        return amount>0 && x>=button.left+.03f*button.width() &&
            x<=button.x()+.12f*button.width() && y>=button.top+.06f*button.height() &&
            y<=button.bottom;
    }

    // The native list may group the label with the icon, or draw them
    // separately. Do not transform an ancestor spanning multiple actions.
    bool contains(Box b) const {
        return amount>0 && b.width()>0 && b.height()>0 &&
            b.width()<=button.width()*1.09f && b.height()<=button.height()*1.08f &&
            fabsf(b.x()-button.x())<.30f*button.width() &&
            fabsf(b.y()-button.y())+.5f*b.height()<=.57f*button.height();
    }
};

// Only two contact identities, no coordinates. A lift can request a paint
// but cannot reveal anything without a verified home panel AND search.
struct PhotoContacts {
    static constexpr size_t stride=312;
    // During a confirmed return a fresh touch cancels the outgoing
    // toolbar guard. No pointer identities or positions are needed.
    static bool startsTouch(const unsigned char* bytes,size_t length) {
        if (!bytes || !length || length%stride || length>stride*32) return false;
        for (size_t pos=0;pos<length;pos+=stride) {
            int64_t change,kind;
            memcpy(&change,bytes+pos+16,8);
            memcpy(&kind,bytes+pos+24,8);
            if (kind==0 && change==4) return true;
        }
        return false;
    }
    int64_t first{},second{};
    unsigned count{};
    uint32_t ticket{};
    int64_t last{};
    bool update(const Footer& f,const unsigned char* bytes,size_t length,int64_t now) {
        if (!bytes || !length || length%stride || length>stride*32 ||
            !covered(f) || preview(f) || !(f.panel.width()>0 && f.search.width()>0)) {
            *this={};
            return false;
        }
        // A five-key row becoming non-interactive can change the ticket
        // once between down and up. Never cross a different page session.
        if (now-last>1500000000 || (ticket!=f.frame && f.frame-ticket!=1)) count=0;
        last=now;
        ticket=f.frame;
        bool released=false;
        for (size_t pos=0;pos<length;pos+=stride) {
            int64_t change,kind,id;
            memcpy(&change,bytes+pos+16,8);
            memcpy(&kind,bytes+pos+24,8);
            if (kind!=0) continue;
            memcpy(&id,bytes+pos+48,8);
            if (change==0) { count=0; released=false; }
            else if (change==4) {
                released=false;
                if (!count) { first=id; count=1; }
                else if (first!=id && count==1) { second=id; count=2; }
                else if (first!=id && second!=id) count=3;
            } else if (change==6 || change==2) {
                if (count==2 && (id==first || id==second)) {
                    released=change==6;
                    first=id==first?second:first;
                    count=1;
                } else if (count==1 && first==id) count=0;
                else if (count==3) count=0;
            }
        }
        return released;
    }
};

// Visual state only. The pointer packet is borrowed synchronously and never
// retained, changed, logged or forwarded to the host.
struct ViewerPress {
    uint32_t route{};
    Box plate{};
    int slot=-1;
    int64_t finger{},start{},end{};
    float center{};
    int lastClick=-1;
    static constexpr size_t stride=312;
    static bool inside(Box b,double x,double y) {
        return x>=b.left && x<b.right && y>=b.top && y<b.bottom;
    }
    bool active(const Footer& f) const {
        return f.glass && !visualOnly(f) && covered(f) && !preview(f) && route==f.frame && plate.height()>0;
    }
    // Called only after the native clip AND composed backdrop agree. Keep
    // geometry and animation ownership separate from mutable label bounds.
    void bind(const Footer& f,Box b) {
        if (!f.glass || visualOnly(f) || !covered(f) || preview(f) || !viewerPlate(f,b)) { *this={}; return; }
        if (route!=f.frame || fabsf(plate.x()-b.x())>.1f*b.height() ||
            fabsf(plate.y()-b.y())>.1f*b.height() ||
            fabsf(plate.width()-b.width())>.1f*b.height()) *this={};
        route=f.frame; plate=b;
    }
    int hit(const Footer& f,double x,double y) const {
        if (visualOnly(f) || !inside(plate,x,y)) return -1;
        if (!f.viewerId) return 5; // pending semantics: local optical feedback only
        if (!viewerButtons(f,plate)) return -1;
        for (int i=0;i<4;i++) if (x<.5f*(f.buttons[i].x()+f.buttons[i+1].x())) return i;
        return 4;
    }
    Box target(const Footer& f) const {
        float pitch=plate.width()/5.f, x=center;
        if (viewerButtons(f,plate)) {
            int index=slot==5?hit(f,center,plate.y()):slot;
            if (index>=0 && index<5) {
                pitch=(f.buttons[4].x()-f.buttons[0].x())*.25f;
                x=f.buttons[index].x();
            }
        }
        return {x-pitch*.5f,plate.top,x+pitch*.5f,plate.bottom};
    }
    bool update(const Footer& f,const unsigned char* bytes,size_t length,int64_t now) {
        if (!active(f) || !bytes ||
            length%stride || length>stride*32) return false;
        bool changed=false;
        for (size_t pos=0;pos<length;pos+=stride) {
            int64_t change,kind,id;
            memcpy(&change,bytes+pos+16,8);
            memcpy(&kind,bytes+pos+24,8);
            if (kind!=0 || (change!=4 && (slot<0 || end))) continue;
            memcpy(&id,bytes+pos+48,8);
            if (change==4 && slot>=0 && !end && finger!=id) {
                end=now; changed=true; continue;
            }
            if (change!=4 && finger!=id) continue;
            if (change==6 || change==0 || change==2) {
                end=now;
                changed=true;
                continue;
            }
            if (change!=4 && change!=5) continue;
            double x,y;
            memcpy(&x,bytes+pos+56,8); memcpy(&y,bytes+pos+64,8);
            if (change==5) {
                if (!inside(target(f),x,y)) { end=now; changed=true; }
                continue;
            }
            const int index=hit(f,x,y);
            if (index>=0) {
                slot=index; finger=id; start=now; end=0;
                center=index<5?f.buttons[index].x():float(x);
                changed=true;
            }
        }
        return changed;
    }
    Feedback sample(const Footer& f,Box b,int64_t now) {
        bind(f,b);
        // A semantic click can be the only event for an accessibility
        // action. Never replay it on top of the physical down/up animation.
        if (route && f.contact>=-5 && f.contact<=-1 && f.press>=0 && f.press<8388608 &&
            viewerButtons(f,b)) {
            const int stamp=int(f.press), index=int(-f.contact)-1;
            const int age=int((now/1000000-stamp)&0x7fffff);
            if (age<=160 && stamp!=lastClick) {
                lastClick=stamp;
                if (slot<0 || (end && now-end>250000000)) {
                    slot=index; center=f.buttons[index].x(); start=end=now;
                }
            }
        }
        if (slot<0 || now<start) return {};
        // Match the separate search action's 90/150 ms press and release.
        // Give a quick tap time to register even between two display frames.
        const auto release=end ? (end<start+90000000 ? start+90000000 : end) : start+8000000000LL;
        if (now>=release+150000000) { slot=-1; return {}; }
        const float t=fminf(1.f,float((now<release?now:release)-start)/90000000.f);
        const float u=fmaxf(0.f,float(now-release)/150000000.f);
        return {target(f),(.7f-.3f*cosf(3.14159265f*t))*(.5f+.5f*cosf(3.14159265f*u)),
                t<1.f || now>=release || (end && now<release)};
    }
};
}
