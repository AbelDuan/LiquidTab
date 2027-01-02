#pragma once
#include <cmath>
#include <cstdint>
#include <cstddef>

namespace gallery {
struct Box {
    float left,top,right,bottom;
    float width() const {return right-left;}
    float height() const {return bottom-top;}
    float x() const {return (left+right)*.5f;}
    float y() const {return (top+bottom)*.5f;}
};
struct Footer {
    uint32_t sequence,pid;
    int64_t elapsed;
    Box panel,search;
    float blur,refraction,lens[4],dynamic,tilt[2],ripple[4],rebound[2];
    float density;
    float contact,press,lensHeight;
    uint32_t generation;
    Box slots[2],main,action;
    struct PlaybackOptics {
        float lens[4],response[4],diffusion[4];
        uint32_t tint;
        float windowWidth,windowHeight;
        // 1 = window verified by host. 2 is local to one paired paint.
        uint32_t stage;
    };
    union { float panelPath[128]; PlaybackOptics playback; };
    float response[4]; // saturation, black, white, luminance roll-off
    float diffusion[4]; // darken, lighten, normal, independent fill radius (dp)
    struct Artwork { uint32_t selected,accent; float size,inset; };
    union { Box slider; Artwork icons; };
    float lift;
    uint32_t frame;
    struct Home {
        int64_t returnUntil;
        uint32_t active, selected;
        Box header[2];
        float width,height; // window-local layout, independent of decoder availability
        Box menu; // current Flutter menu row bounds, not a touch target
        uint32_t menuKind,selectionProbe;
    };
    union {
        Box buttons[5]; // viewer only, semantic bounds in window pixels
        Home home;
    };
    uint32_t viewerId, tint;
    float light, opacity, white;
    uint32_t glass;
};
static_assert(sizeof(Footer::PlaybackOptics)==64 && offsetof(Footer,playback)==192 &&
    offsetof(Footer::PlaybackOptics,stage)==60 &&
    offsetof(Footer::PlaybackOptics,windowWidth)==52 && offsetof(Footer::PlaybackOptics,windowHeight)==56);
static_assert(sizeof(Footer)==864 && offsetof(Footer,buttons)==760 && offsetof(Footer,viewerId)==840 &&
    offsetof(Footer,glass)==860 && offsetof(Footer,panelPath)==192 &&
    offsetof(Footer,slider)==736 && offsetof(Footer,frame)==756 &&
    offsetof(Footer,contact)==112 && offsetof(Footer,press)==116 && offsetof(Footer,lensHeight)==120 &&
    offsetof(Footer,response)==704 && offsetof(Footer,diffusion)==720 &&
    offsetof(Footer,lens)==56 && offsetof(Footer,density)==108 && offsetof(Footer,generation)==124);

enum Role { Other,Panel,Search };
static_assert(offsetof(Footer,home)+offsetof(Footer::Home,active)==768);
static_assert(offsetof(Footer,home)+offsetof(Footer::Home,header)==776);
static_assert(offsetof(Footer,home)+offsetof(Footer::Home,menu)==816 &&
    offsetof(Footer,home)+offsetof(Footer::Home,menuKind)==832 &&
    offsetof(Footer,home)+offsetof(Footer::Home,selectionProbe)==836);
static_assert(offsetof(Footer,home)+offsetof(Footer::Home,selected)==772 &&
              offsetof(Footer,home)+offsetof(Footer::Home,width)==808);
inline bool homeActive(const Footer& f) {
    return f.generation && f.home.active==1 && !f.viewerId && f.lift==0 && f.contact==0;
}
inline bool covered(const Footer& f) { return !f.generation && (f.frame & 0x80000000u); }
inline bool preview(const Footer& f) { return covered(f) && (f.frame & 0x40000000u); }
// Before the five actions exist the host can prove just the two opposite
// playback controls. Their boxes must never be treated as editor slots.
inline bool earlyVideo(const Footer& f) {
    return !f.viewerId && covered(f) && (f.frame&0x02000000u);
}
inline bool playerPair(const Footer& f) {
    if (!earlyVideo(f) || preview(f) || (f.frame&(0x04000000u|0x08000000u|0x20000000u)) ||
        !f.glass || !(f.lens[0]>0 && f.playback.lens[0]>0)) return false;
    for (int i=2;i<5;i++) {
        const auto& b=f.buttons[i];
        if (b.left || b.top || b.right || b.bottom) return false;
    }
    const auto& a=f.buttons[0];
    const auto& z=f.buttons[1];
    const float w=f.playback.windowWidth,h=f.playback.windowHeight;
    const float size=.5f*(a.height()+z.height());
    return w>0 && h>0 && w<=32768 && h<=32768 && size>0 &&
        a.left>=0 && z.right<=w && a.right<z.left &&
        a.top>.5f*h && z.top>.5f*h && a.bottom<h && z.bottom<h &&
        fabsf(a.height()-z.height())<.22f*size && fabsf(a.y()-z.y())<.15f*size &&
        fabsf(a.width()-size)<.35f*size && fabsf(z.width()-size)<.35f*size &&
        a.height()<=.2f*h && z.height()<=.2f*h &&
        fabsf(a.x()+z.x()-w)<.35f*size && z.x()-a.x()>=.55f*w && z.x()-a.x()>3.f*size;
}
inline bool resizingWide(const Footer& f) {
    if (!covered(f) || preview(f) || !(f.frame & 0x04000000u) || f.viewerId ||
        !f.glass || !(f.main.height()>0 && f.search.height()>0 && f.panel.width()>0) ||
        (f.icons.selected!=1 && f.icons.selected!=2)) return false;
    const auto& screen=f.buttons[0];
    return screen.right>screen.bottom && screen.bottom>f.main.height()*2;
}
// A fading viewer can submit its last backdrop after both home actions
// and the paired home filters have returned. It does not own that frame.
inline bool outgoingViewer(const Footer& f,int64_t now,int64_t downAt) {
    // Use the same elapsed clock as the first returning home pair. A new
    // touch can arrive while the host is still waiting for clickable tabs.
    return f.generation && !f.viewerId && f.home.returnUntil>now &&
        f.home.returnUntil-now<=280 && (!downAt || downAt<f.home.returnUntil-280);
}
inline bool redrawCovered(const Footer& f,uint32_t lastViewer,uint32_t consumed) {
    if (!covered(f) || (lastViewer==f.viewerId && consumed==f.frame)) return false;
    if (earlyVideo(f)) return playerPair(f);
    return f.viewerId || (f.panel.height()>0 && f.panel.width()>f.panel.height() &&
        f.search.height()>0 && f.search.width()>0 && f.search.left>=f.panel.right);
}
inline bool aligned(const float* m) {
    return m[0]>0 && m[5]>0 && !m[1] && !m[4] && !m[3] && !m[7] && m[15]==1;
}
inline Box screen(const float* m,Box b) {
    return {m[12]+m[0]*b.left,m[13]+m[5]*b.top,m[12]+m[0]*b.right,m[13]+m[5]*b.bottom};
}
inline Box local(const float* m,Box b) {
    return {(b.left-m[12])/m[0],(b.top-m[13])/m[5],(b.right-m[12])/m[0],(b.bottom-m[13])/m[5]};
}
inline Role homePlate(const Footer& f,Box b) {
    const float w=b.width(),h=b.height();
    if (!(w>0 && h>0)) return Other;
    const bool circle=fabsf(w-h)<h*.06f;
    if (!circle && (w<h*1.6f || w>h*8)) return Other;
    const Box& owner = circle?f.search:f.panel;
    const float tolerance=h*(circle?.06f:.18f)+1;
    if (!(owner.width()>0 && owner.height()>0 && fabsf(owner.width()-w)<=tolerance &&
          fabsf(owner.height()-h)<=tolerance && fabsf(b.x()-owner.x())<=h*.06f+1 &&
          fabsf(b.y()-owner.y())<=h*.06f+1)) return Other;
    return circle?Search:Panel;
}
inline Role match(const Footer& f,const float* m,const float* rect) {
    if ((!f.generation && !preview(f)) || !aligned(m)) return Other;
    return homePlate(f,screen(m,{rect[0],rect[1],rect[0]+rect[2],rect[1]+rect[3]}));
}

// Only suppress the isolated foreground lists that belong to the original
// hit regions. These coordinates are never used for the reconstructed row.
inline unsigned artwork(const Footer& f,Box b,unsigned ops,unsigned depth) {
    if ((!f.generation && !preview(f)) || b.width()<=0 || b.height()<=0) return 0;
    const auto a=f.slots[0],z=f.slots[1];
    const float h=a.height(),w=a.width();
    if ((depth==1 || depth==2) && ops==depth+4 &&
        fabsf(b.width()-w)<w*.23f && fabsf(b.height()-h)<h*.23f &&
        fabsf(b.y()-a.y())<h*.16f && b.x()>=a.x()-.08f*w && b.x()<=z.x()+.08f*w) return 4;
    if (ops!=1 || depth!=1) return 0;
    const auto& s=f.search;
    if (s.width()>0 && fabsf(b.x()-s.x())<s.width()*.1f && fabsf(b.y()-s.y())<s.height()*.1f &&
        b.width()>.28f*s.width() && b.width()<.68f*s.width() && fabsf(b.width()-b.height())<.12f*s.width()) return 8;
    for (int i=0;i<2;++i) {
        const auto slot=f.slots[i];
        if (fabsf(b.x()-slot.x())>.26f*w || fabsf(b.y()-slot.y())>.44f*h) continue;
        const bool icon=fabsf(b.width()-b.height())<.1f*h && b.height()>.38f*h && b.height()<.9f*h;
        const bool label=b.height()>.12f*h && b.height()<.42f*h && b.width()>.1f*w && b.width()<.86f*w;
        if (icon || label) return (icon?16:64)<<i;
    }
    return 0;
}

// The home bar shrinks around the centre of the whole group (including
// search) during a photo transition. Never use the active slot matcher
// directly on the viewer: Edit and Favourite overlap both home slots.
inline uint32_t routeTicket(const Footer& f) { return covered(f)?f.frame:f.generation; }
inline uint32_t routeBit(uint32_t ticket) {
    return 1u<<((ticket&7u)+8u*(ticket>>30));
}

// The selection display list also crosses both slots during a drag.
// Only the resting end of a verified panel traversal can report a page.
struct SelectionDraw {
    void* canvas{};
    uint32_t pid{},generation{},probe{},delivered{};
    int64_t at{};
    void panel(void* owner,const Footer& f,int64_t now) {
        canvas=owner; pid=f.pid; generation=f.generation;
        probe=f.home.selectionProbe; at=now;
    }
    bool endpoint(void* owner,const Footer& f,Box b,unsigned ops,unsigned depth,int64_t now) const {
        if (!owner || canvas!=owner || f.pid!=pid || !generation || f.generation!=generation ||
            !probe || probe>=0x10000000u || probe==delivered || probe!=f.home.selectionProbe || f.home.active!=1 ||
            f.viewerId || f.home.menuKind || now<at || now-at>8000000 ||
            artwork(f,b,ops,depth)!=4) return false;
        const auto& slot=f.slots[probe&1u];
        return f.slots[1].x()-f.slots[0].x()>.55f*slot.width() &&
            fabsf(b.x()-slot.x())<slot.width()*.065f &&
            fabsf(b.y()-slot.y())<slot.height()*.08f;
    }
};
inline uint32_t selectionBit(uint32_t probe) {
    return probe && probe<0x20000000u ? 1u<<(probe%31) : 0x80000000u;
}

// A covered home plate may also be visible *behind* the viewer. Require
// the two linked surfaces after the viewer has stopped drawing. A shrinking
// row during entry cannot initiate restoration.
struct ReturnMotion {
    int64_t viewerAt{},previousAt{};
    int64_t checkAt{};
    float previousScale{};
    uint32_t ticket{},toolbarTicket{},inkTicket{};
    unsigned inkChecks{};
    void viewer(int64_t now,uint32_t toolbar=0) {
        viewerAt=now;
        previousAt=0;
        toolbarTicket=toolbar;
    }
    // The five original actions are painted above the shrinking grid.
    // Let them keep the foreground until the grid reaches its resting
    // size. Never dim a held preview solely because its semantics lag.
    float homeInk(const Footer& f,float ratio,int64_t now) const {
        if (!covered(f) || preview(f) || toolbarTicket!=f.frame || !viewerAt ||
            (inkTicket==f.frame && inkChecks>=5) ||
            now<viewerAt || now-viewerAt>=24000000 || ratio>=1.f) return 1.f;
        const float t=fmaxf(0.f,(ratio-.94f)/.06f);
        return t*t*(3.f-2.f*t);
    }
    // A pinch may pause on a partial grid with no next Flutter frame.
    // Bound the follow-up draws even if both lists repeat indefinitely.
    bool finishInk(const Footer& f,float ink) {
        if (!covered(f) || preview(f) || toolbarTicket!=f.frame || ink>=1.f) return false;
        if (inkTicket!=f.frame) { inkTicket=f.frame; inkChecks=0; }
        if (inkChecks>=5) return false;
        ++inkChecks;
        return true;
    }
    // If the list stops at the first full-size pair, give it a second
    // traversal. Never use the presence of the cached tabs as draw proof.
    bool verify(const Footer& f,float scale,int64_t now) {
        if (preview(f) || !covered(f) || ticket!=f.frame || previousAt!=now ||
            scale<.97f || scale>1.03f || (viewerAt && now-viewerAt<24000000) ||
            (checkAt && now-checkAt<150000000)) return false;
        checkAt=now;
        return true;
    }
    bool home(const Footer& f,float scale,int64_t now,bool released=false) {
        // A toolbar can be hidden before its first paired filter is sampled.
        // Only a verified viewer row under this parent can replace that proof.
        if (!covered(f) || preview(f)) return false;
        const bool album=f.icons.selected==2 && !f.viewerId && !earlyVideo(f) && !(f.frame & 0x10000000u);
        if (!album && !viewerAt && !(f.frame & 0x10000000u)) return false;
        // A child album has no viewer strip. During entry the original
        // virtual tabs can remain alive throughout the contraction.
        if (album && scale<.97f) { previousAt=0; return false; }
        // A single full-size home sample may precede a viewer repaint in
        // the same Flutter frame. Require a following traversal as proof.
        const bool growing=ticket==f.frame && previousAt && now-previousAt>=4000000 &&
            now-previousAt<100000000 && (scale>previousScale+.001f ||
                (scale>=.97f && scale>=previousScale-.001f));
        previousAt=now;
        previousScale=scale;
        ticket=f.frame;
        // On release the first fully restored pair may also be the last
        // traversal before Flutter caches the stationary grid.
        return (released && scale>=.97f && scale<=1.03f) ||
            (growing && (!viewerAt || now-viewerAt>=24000000));
    }
};
// The viewer replaces both home surfaces with one centred, double-width
// action strip. Geometry alone is only a candidate for the paired filter.
inline bool viewerButtons(const Footer& f,Box b) {
    if (!f.viewerId || !covered(f) || preview(f) || !(b.height()>0 && b.width()>3*b.height())) return false;
    const float step=(f.buttons[4].x()-f.buttons[0].x())*.25f;
    if (step < .14f*b.width() || step > .215f*b.width()) return false;
    for(int i=0;i<5;i++) {
        const auto& a=f.buttons[i];
        // Semantics may describe the glyph, its label or the whole hit area.
        // Use horizontal centres for identity, the live plate for height.
        if (!(a.width()>0 && a.width()<1.3f*step && a.height()>0 && a.height()<1.6f*b.height() &&
              fabsf(a.y()-b.y())<.5f*b.height() && fabsf(a.x()-b.x()-(i-2)*step)<.25f*step &&
              (i==0 || a.x()-f.buttons[i-1].x()>.65f*step))) return false;
    }
    return true;
}
inline bool viewerPlate(const Footer& f,Box b) {
    if (viewerButtons(f,b)) return true;
    if (earlyVideo(f) && (!playerPair(f) || b.top<=f.buttons[0].bottom ||
        b.top<=f.buttons[1].bottom || b.bottom>f.playback.windowHeight ||
        b.left<0 || b.right>f.playback.windowWidth)) return false;
    const auto& p=f.panel;
    const auto& s=f.search;
    const float h=s.height(),pad=(h-p.height())*.5f;
    return (f.generation || covered(f)) && h>0 && p.width()>h && s.left>=p.right &&
        fabsf(b.height()-h)<.06f*h && fabsf(b.width()-2*(p.width()+2*pad))<.12f*h &&
        fabsf(b.x()-(p.left-pad+s.right)*.5f)<.05f*h && fabsf(b.y()-p.y())<.05f*h;
}
// Search can be submitted on another canvas or before the left row.
// Only carry the measured panel, never a canvas, filter or draw command.
struct WideAnchor {
    uint32_t pid{},ticket{};
    int64_t at{};
    Box panel{},screen{};
    bool remember(const Footer& f,Box plate,int64_t now) {
        if (!resizingWide(f) || plate.width()<=0) return false;
        const bool first=pid!=f.pid || ticket!=f.frame;
        *this={f.pid,f.frame,now,plate,f.buttons[0]};
        return first;
    }
    Box reference(const Footer& f,int64_t now) const {
        if (!resizingWide(f)) return {};
        const auto& view=f.buttons[0];
        if (pid==f.pid && ticket==f.frame && now>=at && now-at<120000000 &&
            screen.right==view.right && screen.bottom==view.bottom) return panel;
        // A previously verified landscape pair from this window can
        // identify Search even when the engine submits it first.
        const auto& p=f.panel;
        const auto& s=f.search;
        const float h=s.height(),pad=(h-p.height())*.5f;
        if (p.right<view.right*.5f && s.left>view.right*.5f &&
            s.bottom<=view.bottom+1 && s.bottom>=view.bottom-1.5f*h &&
            fabsf(s.y()-p.y())<.1f*h) return {p.left-pad,s.top,p.right+pad,s.bottom};
        return {};
    }
};
struct CoveredRow {
    void* canvas{};
    uint32_t ticket{},sequence{};
    int64_t start{};
    float scale{},cx{},cy{};
    Box clip{};
    Role pending=Other,confirmed=Other;
    uint32_t pid{};
    Box panel{},search{},slots[2]{};
    float ink=1.f;
    Box widePanel{},wideAction{};
    bool pageZoom{};
    float pageX{};
    bool pageMoving() const { return pageZoom || pageX!=0; }

    // The album card contracts around the application window, unlike a
    // photo pinch around the row. Both controls must belong to the original
    // centred layout. Never interpret player/editor slots as a viewport.
    static bool albumLayout(const Footer& f) {
        if (!f.glass || !(f.lens[0]>0) || f.viewerId || earlyVideo(f) || preview(f) ||
            (covered(f) && (f.frame&0x04000000u)) || f.home.selected!=2 ||
            !(covered(f) ? f.icons.selected==2 : homeActive(f))) return false;
        const auto& p=f.panel;
        const auto& s=f.search;
        const float w=f.home.width,h=f.home.height,d=s.height(),pad=.5f*(d-p.height());
        return w>0 && h>w && h<=32768 && d>0 && pad>=0 && p.height()>.75f*d &&
            p.width()>2*d && s.left>=p.right && s.right<=w && s.bottom<=h &&
            p.top>.75f*h && fabsf(s.width()-d)<.06f*d && fabsf(s.y()-p.y())<.06f*d &&
            fabsf(p.left-pad+s.right-w)<=6;
    }

    static bool same(Box a,Box b) {
        return a.left==b.left && a.top==b.top && a.right==b.right && a.bottom==b.bottom;
    }

    // Project only the replacement shapes. Keep hit regions, filter
    // recognition and the next route's layout in window coordinates.
    void project(Footer& f) const {
        if (widePanel.width()>0 && ticket==f.frame && resizingWide(f)) {
            const float radius=f.main.height()*.5f;
            const auto& screen=f.buttons[0];
            const float y=fmaxf(radius,fminf(widePanel.y(),screen.bottom-radius));
            f.main={widePanel.left,y-radius,widePanel.right,y+radius};
            if (wideAction.width()>0) {
                const float x=fminf(wideAction.x(),screen.right-radius);
                f.action={x-radius,y-radius,x+radius,y+radius};
            } else f.action={};
            return;
        }
        if (ticket!=routeTicket(f) || pid!=f.pid || preview(f) ||
            (!covered(f) && !(pageMoving() && homeActive(f))) || scale<=0 || (scale==1.f && !pageX)) return;
        auto transform=[&](Box b) -> Box {
            return {cx+(b.left-cx)*scale+pageX,cy+(b.top-cy)*scale,
                    cx+(b.right-cx)*scale+pageX,cy+(b.bottom-cy)*scale};
        };
        f.main=transform(f.main);
        f.action=transform(f.action);
        // On the interactive frame this union contains the slider, not ink.
        if (covered(f)) {
            f.icons.size*=scale;
            f.icons.inset*=scale;
        }
    }

    bool current(void* owner,const Footer& f,int64_t now) const {
        if (!canvas || canvas!=owner || ticket!=routeTicket(f) || pid!=f.pid ||
            now<start || now-start>=4000000 || (!covered(f) && !homeActive(f))) return false;
        // A posture sample can publish between clip, filter and glyphs.
        // Permit one complete write only if the full home geometry survived.
        return sequence==f.sequence || (!(f.sequence&1u) && f.sequence-sequence==2 &&
            same(panel,f.panel) && same(search,f.search) &&
            same(slots[0],f.slots[0]) && same(slots[1],f.slots[1]));
    }
    Role begin(void* owner,const Footer& f,Box b,int64_t now,const WideAnchor* anchor=nullptr) {
        const auto& p=f.panel;
        const auto& s=f.search;
        const float h=s.height(), pad=(h-p.height())*.5f;
        if ((!covered(f) && !homeActive(f)) ||
            !(h>0 && b.height()>0 && b.width()>0 && s.left>=p.right)) return Other;
        // During rotation the engine already has the new clips while the
        // accessibility tree still describes the portrait row. Use the
        // actual clip, never extrapolate a landscape hit target. The
        // composed blur and filter must independently confirm every clip.
        if (resizingWide(f)) {
            const auto& screen=f.buttons[0];
            const float d=b.height();
            if (b.left>=0 && b.left<1.5f*d && b.right<screen.right*.5f &&
                b.bottom<=screen.bottom+1 && screen.bottom-b.bottom<1.5f*d &&
                d>=.67f*h && d<=1.1f*h && b.width()>4.f*d && b.width()<5.3f*d &&
                b.width()>.88f*p.width() && b.width()<1.48f*p.width()) {
                *this={owner,routeTicket(f),f.sequence,now,1.f,b.x(),b.y(),b,Panel,Other,
                       f.pid,p,s,{f.slots[0],f.slots[1]}};
                widePanel=b;
                return Panel;
            }
            if (fabsf(b.width()-d)<=.06f*d && b.left>screen.right*.5f &&
                b.right>=screen.right-2.2f*d && b.right<=screen.right+1) {
                const Box ref=widePanel.width()>0 && confirmed==Panel && current(owner,f,now) ?
                    widePanel : (anchor ? anchor->reference(f,now) : Box{});
                if (!(ref.width()>0 && b.left>ref.right && fabsf(d-ref.height())<.12f*d &&
                      fabsf(b.y()-ref.y())<.15f*d)) return Other;
                // Start a new, short clip-to-filter transaction for the
                // button. A previous panel cannot validate its pixels.
                *this={owner,routeTicket(f),f.sequence,now,1.f,b.x(),b.y(),b,Search,Other,
                       f.pid,p,s,{f.slots[0],f.slots[1]}};
                widePanel=ref;
                wideAction=b;
                return Search;
            }
        }
        // A standalone round action cannot establish ownership.
        if (fabsf(b.width()-b.height())<b.height()*.06f) {
            if (current(owner,f,now) && confirmed==Panel &&
                ((!pageX && scale==1.f && homePlate(f,b)==Search) ||
                 (fabsf(b.height()-h*scale)<3 && fabsf(b.y()-(cy+(s.y()-cy)*scale))<3 &&
                  fabsf(b.x()-(cx+(s.x()-cx)*scale+pageX))<3))) {
                pending=Search;
                clip=b;
                return Search;
            }
            return Other;
        }
        // Memories pushes the entire Albums route sideways without the
        // zoom used by collection cards. Track the original *unclipped*
        // pill in window space. Search must independently travel by the
        // same amount before the child window can surrender ownership.
        const float dx=b.x()-p.x();
        if (dx < -3.f && albumLayout(f) && dx>=-f.home.width/3.f &&
            fabsf(b.y()-p.y())<3 && fabsf(b.height()-h)<3 &&
            fabsf(b.width()-(p.width()+2*pad))<4) {
            *this={owner,routeTicket(f),f.sequence,now,1.f,p.x(),p.y(),b,Panel,Other,
                   f.pid,p,s,{f.slots[0],f.slots[1]}};
            pageX=dx;
            return Panel;
        }
        // The parent card and its row can ease at slightly different
        // rates. Check window travel independently, but project using
        // the actual plate width and baseline (including its translation).
        if (b.y()<p.y()-3 && albumLayout(f)) {
            const float x=f.home.width*.5f,y=f.home.height*.5f;
            const float travel=(b.y()-y)/(p.y()-y);
            const float zoom=b.width()/(p.width()+2*pad);
            if (zoom>=.65f && zoom<.997f && fabsf(zoom-travel)<.018f &&
                fabsf(b.height()-h*zoom)<3 &&
                fabsf(b.x()-(x+(p.x()-x)*zoom))<3) {
                const float pivot=p.y()+(b.y()-p.y())/(1-zoom);
                *this={owner,routeTicket(f),f.sequence,now,zoom,x,pivot,b,Panel,Other,
                       f.pid,p,s,{f.slots[0],f.slots[1]}};
                pageZoom=true;
                return Panel;
            }
        }
        const float ratio=b.height()/h;
        if (f.generation && ratio>=.97f) return Other;
        const float centre=(p.left-pad+s.right)*.5f;
        // At rest use the same verified bounds as the interactive route.
        // Rounding of the hit region and clip need not be identical.
        const bool full=ratio>=.97f && ratio<=1.03f && homePlate(f,b)==Panel;
        if (!full && (ratio<.55f || ratio>1.08f || fabsf(b.y()-p.y())>3 ||
            fabsf(b.width()-(p.width()+2*pad)*ratio)>5 ||
            fabsf(b.x()-(centre+(p.x()-centre)*ratio))>3)) return Other;
        *this={owner,routeTicket(f),f.sequence,now,full?1.f:ratio,centre,p.y(),b,Panel,Other,
               f.pid,p,s,{f.slots[0],f.slots[1]}};
        return Panel;
    }
    void confirm(void* owner,const Footer& f,Box filter,int64_t now) {
        // The caller has checked the original compose / colour / single
        // blur chain. An unrelated backdrop invalidates the entire group.
        if (!current(owner,f,now) || pending==Other || fabsf(clip.x()-filter.x())>2 ||
            fabsf(clip.y()-filter.y())>2 || fabsf(clip.width()-filter.width())>2 ||
            fabsf(clip.height()-filter.height())>2) { *this={}; return; }
        confirmed=pending;
        pending=Other;
    }
    unsigned consume(void* owner,const Footer& f,Box b,unsigned ops,unsigned depth,int64_t now) {
        if (!current(owner,f,now) || confirmed==Other) return 0;
        const Box native{cx+(b.left-pageX-cx)/scale,cy+(b.top-cy)/scale,
                         cx+(b.right-pageX-cx)/scale,cy+(b.bottom-cy)/scale};
        auto reference=f;
        reference.generation=1;
        if (widePanel.width()>0) {
            // Match the two local icon lists and their moving selection
            // under this confirmed filter only. Never mute portrait slots
            // or claim a separate action from an adjacent surface.
            const auto& p=widePanel;
            reference.slots[0]={p.left,p.top,p.x(),p.bottom};
            reference.slots[1]={p.x(),p.top,p.right,p.bottom};
            reference.search=wideAction;
        }
        const unsigned role=artwork(reference,native,ops,depth);
        // A selected item can be emitted again under the moving highlight.
        // Both occurrences belong to this group until its scope ends.
        if (role==8 && confirmed!=Search) return 0;
        return role;
    }
};
}
