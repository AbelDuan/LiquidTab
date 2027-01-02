#pragma once
#include "gallery_menu.h"

namespace gallery {
// Native clock for Glasmio 0.1.6 LiquidMenuMorphMotion and the disclosure
// springs in IosCascadingMenu. The Flutter display list owns the lifetime,
// actions and final geometry. No overlay, allocations or independent timer.
class MenuMotion {
    static float unit(float p) { return fminf(1.f,fmaxf(0.f,p)); }
    static Box centered(float x,float y,float w,float h) {
        return {x-.5f*w,y-.5f*h,x+.5f*w,y+.5f*h};
    }
    static Box united(Box a,Box b) {
        return {fminf(a.left,b.left),fminf(a.top,b.top),
                fmaxf(a.right,b.right),fmaxf(a.bottom,b.bottom)};
    }
    static bool drawable(Box b) {
        return b.width()>0 && b.height()>0 && std::isfinite(b.width()) && std::isfinite(b.height());
    }
    // Exact damped oscillator transfer, shared by channels of equal response.
    // Changing the destination preserves both displacement and velocity.
    struct Channel { float value{},speed{}; };
    struct Step {
        float xx,xv,vx,vv;
        Step(float seconds,float damping,float response) {
            const float w=6.28318530718f/response,a=damping*w;
            const float d=expf(-a*seconds),k=w*sqrtf(1.f-damping*damping);
            const float c=k ? cosf(k*seconds) : 1.f;
            xv=d*(k ? sinf(k*seconds)/k : seconds);
            xx=d*c+a*xv; vx=-w*w*xv; vv=d*c-a*xv;
        }
        void drive(Channel& q,float target) const {
            const float offset=q.value-target;
            q.value=target+xx*offset+xv*q.speed;
            q.speed=vx*offset+vv*q.speed;
        }
    };
    struct Track {
        unsigned kind{};
        int64_t last{};
        float elapsed{},dp{},scale{},disk{},extreme{},zoomHeight{};
        Box trigger{},group{},target{};
        bool opening{},active{},single{};
        Channel x,y,width,height,incomingScale,sourceX,sourceY,sourceWidth;
        Channel recoil,merge,growth,radius,kick,sourceKick,blend,portal,lens;
        // The recoil peaks at 250ms. Its clock changes speed on reversal.
        static constexpr float recoilRate=1.400280084f;

        float diameter() const {
            return fmaxf(1.f,.5f*disk*target.width()/fmaxf(target.width(),target.height()));
        }
        float align(float position,float side) const {
            return roundf((position-.5f*side)/dp)*dp+.5f*side;
        }
        float pivot(float from,float lo,float hi) const {
            const float p=.75f*from+.125f*(lo+hi),inset=group.height()*.125f;
            return align(fmaxf(lo+inset,fminf(p,hi-inset)),group.height());
        }
        float initial(float from,float lo,float hi) const {
            // The projected through button can be a fraction of a pixel
            // taller than the integer-aligned shared toolbar.
            const float inset=.5f*disk;
            return align(hi-lo<disk ? .5f*(lo+hi) : fmaxf(lo+inset,fminf(from,hi-inset)),
                         target.width());
        }
        float impulse(float amount) const {
            const float factor=fmaxf(.5f,unit((target.height()/dp-60.f)/140.f));
            return dp*amount*factor*(2.f*unit((trigger.y()-target.top)/target.height())-1.f);
        }
        void settle(Box b) {
            target=b;
            x={b.x(),0};
            y=recoil={b.y(),0};
            width={b.width(),0};
            height={b.height(),0};
            incomingScale={1.f,0};
            sourceX={pivot(trigger.x(),b.left,b.right),0};
            sourceY={pivot(trigger.y(),b.top,b.bottom),0};
            sourceWidth={group.height(),0};
            growth={1.f,0};
            radius={34.f*dp,0};
            merge=kick=sourceKick=blend=portal=lens={};
            active=false;
        }
        void begin(const Footer& f,Box b,Box layout,unsigned side,int64_t now) {
            *this={};
            kind=side; dp=f.density; last=now; opening=active=true;
            const auto* pair=f.home.header;
            scale=MenuCandidate::sceneScale(f);
            disk=scale*44.f;
            trigger=pair[side==2 ? 1 : 0];
            extreme=b.width();
            if (side==3) { target=b; return; }
            // The connected visual run is the source. Only the incoming
            // droplet uses the individual button as its through anchor.
            group=HeaderPair::surface(f);
            single=HeaderPair::single(f);
            // A retained display list may be submitted for the first time
            // after an idle interval, semantics change or window rebind.
            // Start at rest if Flutter already painted the whole layout.
            // A real reveal starts with the contracted layout at its anchor.
            const float band=settleBand(layout);
            if (fabsf(b.width()-layout.width()*scale)<=band &&
                fabsf(b.height()-layout.height()*scale)<=band) {
                settle(b);
                return;
            }
            const float right=trigger.x()+disk*.5f,top=trigger.y()-disk*.5f;
            target={right-layout.width()*scale,top,right,top+layout.height()*scale};
            zoomHeight=target.height();
            if (single) {
                x.value=group.x(); y.value=group.y();
                width.value=group.width(); height.value=group.height();
                radius.value=.5f*group.height();
                lens.value=1.f;
                return;
            }
            x.value=initial(trigger.x(),group.left,group.right);
            y.value=recoil.value=initial(trigger.y(),group.top,group.bottom);
            width.value=height.value=target.width();
            incomingScale.value=diameter()/width.value;
            sourceX.value=group.x();
            sourceY.value=group.y();
            sourceWidth.value=group.width();
            radius.value=.5f*target.width();
            lens.value=1.f;
        }
        float settleBand(Box layout) const {
            return fmaxf(2.f*scale,.027f*(layout.width()*scale-disk));
        }
        void turn(bool expand,float width) {
            opening=expand;
            const float rate=opening ? recoilRate : 1.f/recoilRate;
            recoil.speed*=rate;
            merge.speed*=rate;
            elapsed=0;
            active=true;
            zoomHeight=target.height();
            extreme=width;
        }
        bool observe(Box b,Box layout,bool fullRows=false) {
            const float w=b.width(),full=layout.width()*scale,h=layout.height()*scale;
            // Flutter rounds the shadow in logical units but projects the
            // card in physical pixels. The rebound crosses full size twice.
            // Demand contraction on both axes past that settling band.
            const float band=settleBand(layout);
            const bool expanded=fullRows || (w>=full-band && b.height()>=h-band);
            if (expanded && w<=full+band && b.height()<=h+band) target=b;
            const bool shrinking=!expanded && w<full-band && b.height()<h-band &&
                w<extreme-band;
            const bool reverse=opening ? shrinking : (expanded || w>extreme+band);
            if (reverse) turn(!opening,w);
            else extreme=opening ? fmaxf(extreme,w) : fminf(extreme,w);
            return reverse;
        }
        void integrate(float dt) {
            if (single) {
                // One button has no second end to absorb the lateral kick.
                // Integrate all four edges with the same response, including
                // a late status-bar inset and reversals with live velocity.
                const Step edge(dt,.80f,opening ? .35f : .385f);
                const Box end=opening ? target : group;
                edge.drive(x,end.x()); edge.drive(y,end.y());
                edge.drive(width,end.width()); edge.drive(height,end.height());
                edge.drive(radius,opening ? 34.f*dp : .5f*group.height());
                edge.drive(growth,opening ? 1.f : 0.f);
                optics(dt);
                return;
            }
            // Geometry response includes Glasmio's 0.7 playback factor.
            const Step eject(dt,.75f,.35f),absorb(dt,.8f,.49f),collapse(dt,1.f,.21f);
            const Step bounce(dt,1.f,.14f),gravity(dt,.7f,.5f);
            const Step returning(dt*recoilRate,.7f,.5f);
            const float destX=opening ? target.x() : group.x();
            const float destY=opening ? target.y() : group.y();
            const auto& horizontal=opening ? eject : collapse;
            horizontal.drive(x,destX);
            horizontal.drive(sourceX,opening ? pivot(trigger.x(),target.left,target.right) : group.x());
            (opening ? eject : absorb).drive(sourceY,opening ? pivot(trigger.y(),target.top,target.bottom) : group.y());
            // The base width collapses faster than the transform. Reversing
            // either channel keeps its live value and velocity.
            (opening ? collapse : absorb).drive(sourceWidth,opening ? group.height() : group.width());
            (opening ? eject : gravity).drive(y,destY);
            (opening ? eject : returning).drive(recoil,destY);
            (opening ? eject : returning).drive(merge,opening ? 0.f : 1.f);
            // Measured geometry may refine the inferred layout mid-flight.
            // Retarget the live square and its separate scale without a jump.
            const auto& content=opening ? eject : absorb;
            content.drive(width,target.width());
            content.drive(height,opening ? target.height() : target.width());
            content.drive(incomingScale,opening ? 1.f : diameter()/target.width());
            // Source transform and content share one normalized response.
            content.drive(growth,opening ? 1.f : 0.f);
            const float r=opening ? (elapsed<.07f ? target.width() : 34.f*dp) : target.width()*.5f;
            content.drive(radius,r);
            bounce.drive(kick,elapsed<.07f ? impulse(-80.f) : 0.f);
            bounce.drive(sourceKick,!opening && elapsed<.105f ? impulse(40.f) : 0.f);
            if (elapsed<(opening ? .21f : .07f))
                (opening ? collapse : Step(dt,1.f,.07f)).drive(blend,20.f*dp);
            else Step(dt,1.f,.42f).drive(blend,0.f);
            optics(dt);
        }
        void optics(float dt) {
            if (elapsed<(opening ? .084f : .07f)) {
                Step(dt,1.f,.21f).drive(portal,1.f);
                Step(dt,1.f,.14f).drive(lens,1.f);
            } else {
                Step(dt,.8f,.315f).drive(portal,0.f);
                Step(dt,1.f,opening ? .42f : .28f).drive(lens,0.f);
            }
        }
        void advance(float seconds) {
            if (!active) return;
            const float end=elapsed+seconds;
            // Split long frames on exact event boundaries. A delayed draw
            // cannot skip the kick release, radius correction, or optical tail.
            while (elapsed<end) {
                const float next=elapsed<.07f ? .07f : elapsed<.084f ? .084f :
                    elapsed<.105f ? .105f : elapsed<.21f ? .21f : end;
                const float until=fminf(next,end);
                integrate(until-elapsed);
                elapsed=until;
            }
            if (elapsed<.21f) return;
            const auto settled=[](Channel c,float target,float valueTol=.2f,float speedTol=3.f) {
                return fabsf(c.value-target)<valueTol && fabsf(c.speed)<speedTol;
            };
            if (single) {
                const Box end=opening ? target : group;
                active=!(settled(x,end.x()) && settled(y,end.y()) &&
                    settled(width,end.width()) && settled(height,end.height()) &&
                    settled(radius,opening ? 34.f*dp : .5f*group.height()) &&
                    settled(growth,opening ? 1.f : 0.f,.0005f,.01f) &&
                    settled(lens,0,.001f,.01f) && settled(portal,0,.001f,.01f));
                return;
            }
            const float ty=opening ? target.y() : group.y();
            const bool alignedX=settled(x,opening ? target.x() : group.x());
            const bool sized=settled(sourceWidth,opening ? group.height() : group.width()) &&
                settled(growth,opening ? 1.f : 0.f,.0005f,.01f);
            active=!(alignedX && sized && settled(y,ty) &&
                settled(width,target.width()) && settled(height,opening ? target.height() : target.width()) &&
                settled(incomingScale,opening ? 1.f : diameter()/target.width(),.0005f,.01f) &&
                settled(recoil,ty) && settled(merge,opening ? 0.f : 1.f,.001f,.01f) &&
                settled(sourceX,opening ? pivot(trigger.x(),target.left,target.right) : group.x()) &&
                settled(sourceY,opening ? pivot(trigger.y(),target.top,target.bottom) : group.y()) &&
                settled(radius,opening ? 34.f*dp : .5f*target.width()) &&
                settled(kick,0) && settled(sourceKick,0) && settled(blend,0,.05f,1.f) &&
                settled(lens,0,.001f,.01f) && settled(portal,0,.001f,.01f));
            // The synthetic incoming square can keep oscillating after
            // it is wholly buried in the source. End on Glasmio's subpixel
            // landing instead of requesting draws for invisible motion.
            if (!opening && active && alignedX && sized &&
                (settled(recoil,ty) || (merge.speed<0 && fabsf(recoil.speed)<=30.f)) &&
                fabsf(kick.value)<.25f && fabsf(sourceKick.value)<.25f &&
                blend.value<.25f && lens.value<.02f) {
                const auto p=paint(target);
                const auto& s=p.source;
                const auto& b=p.body;
                if (fabsf(s.left-group.left)<=.25f && fabsf(s.right-group.right)<=.25f &&
                    fabsf(s.top-group.top)<=.25f && fabsf(s.bottom-group.bottom)<=.25f &&
                    b.left>=group.left-.25f && b.top>=group.top-.25f &&
                    b.right<=group.right+.25f && b.bottom<=group.bottom+.25f) active=false;
            }
        }
        MenuPaint paint(Box b) const {
            MenuPaint out{};
            out.kind=kind;
            if (!active && opening) {
                out.body=out.plate=b;
                out.rx=out.ry=fminf(34.f*dp,.5f*fminf(b.width(),b.height()));
                return out;
            }
            if (!active) {
                out.plate=out.source=out.body=group;
                out.rx=out.ry=.5f*group.height();
                out.opacity=0;
                return out;
            }
            const float w=target.width(),h=target.height(),p=growth.value;
            if (single) {
                // The three-dot glyph shrinks inside the same rounded surface.
                // Never let a second lobe punch through the moving corner.
                out.plate=out.body=centered(x.value,y.value,width.value,height.value);
                const float size=fminf(width.value,height.value);
                out.rx=out.ry=fminf(radius.value,.5f*size);
                const float icon=fminf(size,group.height()*(1.f-.75f*unit(p)));
                out.source=centered(x.value,y.value,icon,icon);
                out.smoothing=.001f;
                finishOptics(out,p,group.height());
                return out;
            }
            const float scale=fmaxf(.001f,incomingScale.value);
            const float offset=kick.value*scale;
            out.body=centered(x.value,y.value+offset,fmaxf(1.f,width.value*scale),
                fmaxf(1.f,height.value*scale));
            out.rx=fminf(radius.value*scale,out.body.width()*.5f);
            out.ry=fminf(radius.value*scale,out.body.height()*.5f);
            const float shrink=fmaxf(.01f,1.f-.75f*p);
            const float m=unit(merge.value),weight=m*m*m;
            const float sy=sourceY.value+sourceKick.value*shrink;
            const float dir=target.y()<group.y() ? -1.f : 1.f;
            const float correction=dir*fmaxf(0.f,60.f*dp-dir*(target.y()-group.y()))*(1.f-merge.value);
            out.source=centered(sourceX.value+(x.value-sourceX.value)*weight,
                sy+(recoil.value+offset+correction-sy)*weight,sourceWidth.value*shrink,group.height()*shrink);
            out.plate=united(out.body,out.source);
            // A zero contact radius in the native shader means one lobe.
            // At t=0 the shared source completely covers the small droplet.
            out.smoothing=fmaxf(.001f,blend.value);
            finishOptics(out,p,opening ? group.height() : fminf(w,h));
            return out;
        }
        void finishOptics(MenuPaint& out,float p,float extent) const {
            out.opacity=unit(p);
            const float optical=unit(out.opacity*10.f);
            out.lensHeight=75.f*dp*unit(lens.value)*unit(extent/(250.f*dp))*optical;
            out.portalBlur=4.f*dp*fmaxf(0.f,portal.value)*optical;
            out.zoom=1.f+(.65f-.45f*unit((zoomHeight/dp-215.f)/305.f))*portal.value;
        }
        MenuPaint disclosure(Box b,float seconds) {
            // A confirmed child is already positioned by Flutter. Its first
            // row, not the original toolbar disk, is the disclosure source.
            if (active) {
                Step(seconds,.85f,.4f).drive(growth,1.f);
                Step(seconds,1.f,.2f).drive(blend,1.f);
                active=fabsf(growth.value-1.f)>.001f || fabsf(growth.speed)>.01f ||
                       fabsf(blend.value-1.f)>.001f || fabsf(blend.speed)>.01f;
            }
            const float p=active ? growth.value : 1.f,g=unit(p);
            const float inset=10.f*dp;
            const float dx=inset*(1.f-p)-inset*(1.f-g)*p;
            const float left=b.left+dx,top=b.top+inset*(1.f-g);
            MenuPaint out{};
            out.kind=kind;
            out.body=out.plate=active ? Box{left,top,left+b.width()-2.f*inset*(1.f-p),
                top+disk+(b.height()-disk)*g} : b;
            out.rx=out.ry=fminf(32.f*dp,.5f*fminf(out.body.width(),out.body.height()));
            out.opacity=active ? unit(blend.value) : 1.f;
            return out;
        }
    };
    Track tracks[3]{};
    uint32_t pid{},generation{},current{};
    Box anchors[2]{};
    static bool valid(const Footer& f) {
        return HeaderPair::menuActive(f) && f.glass && f.density>0 && std::isfinite(f.density) &&
            HeaderPair::valid(f) &&
            drawable(HeaderPair::surface(f));
    }
    bool sameHeader(const Footer& f) const {
        if (f.pid!=pid || routeTicket(f)!=generation) return false;
        for (unsigned i=0;i<2;i++) {
            const Box a=f.home.header[i];
            if (fabsf(anchors[i].x()-a.x())>1.f || fabsf(anchors[i].y()-a.y())>1.f) return false;
        }
        return true;
    }

public:
    bool moving() const { return current && tracks[current-1].active; }
    bool returning(const Footer& f,unsigned side) const {
        return side && side<=2 && side==current && sameHeader(f) && valid(f) &&
               !tracks[side-1].opening && tracks[side-1].dp==f.density;
    }

    // The native popup may stop submitting before the first recoil.
    // Its verified toolbar can continue this exact track on the same clock.
    MenuPaint advanceClose(const Footer& f,unsigned side,int64_t now,float submittedWidth=0.f) {
        if (!side || side>2 || current!=side || (f.home.menuKind && f.home.menuKind!=side) ||
            !valid(f) || !sameHeader(f)) return {};
        auto& track=tracks[side-1];
        if (track.kind!=side || track.dp!=f.density || now<track.last) return {};
        track.group=HeaderPair::surface(f);
        if (track.opening) track.turn(false,track.disk);
        else track.advance(fminf(2.f,float(now-track.last)*1.e-9f));
        // Refining the turning point is independent of the spring.
        // Flutter can reuse the same popup while recoil is still active.
        if (submittedWidth>0) track.extreme=fminf(track.extreme,submittedWidth);
        track.last=now;
        return track.paint(track.target);
    }

    MenuPaint sample(const Footer& f,Box b,Box local,unsigned kind,int64_t now) {
        if (!kind || kind>3 || now<0 || !valid(f) || !drawable(b) || !drawable(local) ||
            (HeaderPair::single(f) && kind!=2)) {
            *this={}; return {};
        }
        if (!sameHeader(f)) {
            *this={};
            pid=f.pid; generation=routeTicket(f);
            anchors[0]=f.home.header[0]; anchors[1]=f.home.header[1];
        }
        if (kind!=3 && f.home.menuKind!=3) tracks[2]={};
        current=kind;
        auto& track=tracks[kind-1];
        const bool newReveal=kind!=3 && ((!track.active && !track.opening) ||
            (track.opening && now-track.last>100000000 &&
             b.width()<1.5f*track.disk && track.extreme>2.f*track.disk));
        if (track.kind!=kind || track.dp!=f.density || now<track.last || newReveal)
            track.begin(f,b,local,kind,now);
        const float dt=fminf(2.f,float(now-track.last)*1.e-9f);
        track.last=now;
        if (kind==3) return track.disclosure(b,dt);
        // Never charge a stopped popup's unobserved idle interval to
        // the first closing frame.
        const bool measured=f.home.menuKind==kind && MenuCandidate::matchesRows(f,b) &&
            b.width()>=.98f*local.width()*track.scale && b.height()>=.98f*local.height()*track.scale;
        const bool turned=track.observe(b,local,measured);
        track.advance(turned ? fminf(dt,1.f/60.f) : dt);
        if (!track.active && track.opening) track.settle(b);
        return track.paint(b);
    }
};
}
