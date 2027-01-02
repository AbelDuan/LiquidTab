#pragma once
#include "gallery_menu.h"

namespace gallery {
struct MenuContour {
    // Shadow lists are recorded at display scale. Their negative local
    // origin is the paint outset, not a part of the animated popup.
    static Box shadowPlate(Box local,const float* m) {
        return screen(m,{0,0,local.right+local.left,local.bottom+local.top});
    }
    static unsigned shadow(const Footer& f,Box local,const float* m,unsigned returning=0) {
        if (!m || !aligned(m) || !HeaderPair::menuActive(f) || !(f.density>0) ||
            f.home.menuKind>3 || !HeaderPair::valid(f)) return 0;
        const float gap=HeaderPair::pitch(f);
        const float a=-local.left*m[0],b=-local.top*m[5];
        // The resting header buttons have an asymmetric horizontal inset.
        // The card has an equal kernel on all four sides as it contracts.
        const auto scale=MenuCandidate::sceneScale(f);
        if (!(a>.5f*gap && a<4.f*gap && fabsf(a-b)<.04f*gap &&
              fabsf(m[0]-scale)<.10f*scale &&
              fabsf(m[5]-scale)<.10f*scale)) return 0;
        const Box p=shadowPlate(local,m);
        const float w=p.width()/gap,h=p.height()/gap;
        if (!(w>.78f && w<4.3f && h>.78f && h<5.1f)) return 0;
        for (unsigned i=HeaderPair::single(f)?1:0;i<2;i++) {
            if (f.home.menuKind && (f.home.menuKind==2)!=(i==1)) continue;
            const Box anchor=f.home.header[i];
            const float dx=(p.right-anchor.x())/gap,dy=(anchor.y()-p.top)/gap;
            // Both morphs end in a circle. The separated sorting groups
            // expand taller than wide; the compact more menu does not.
            const bool landing=returning==i+1 && fabsf(w-44.f/52.f)<.03f && fabsf(h-w)<.03f;
            if (dx>(landing?-.12f:-.08f) && dx<.54f && dy>(landing?-.17f:-.08f) &&
                dy<.65f && fabsf(dx-dy)<.17f &&
                (i ? (h>.9f*w && h<w+.035f) : (w>.78f*h && w<h+.035f))) {
                const Box layout=MenuCandidate::layoutFromShadow(f,p,i+1);
                const float projected=(p.width()-44.f*scale)*
                    (layout.height()-layout.width())/(layout.width()-44.f);
                if (fabsf(p.height()-p.width()-projected)<.075f*gap) return i+1;
            }
        }
        return 0;
    }

    // Called only following a matched backdrop on this same canvas.
    // The menu content and the collapsing trigger use different matrices.
    // Test their projected ink relative to the live native plate.
    static bool triggerInk(Box p,Box ink,unsigned ops,unsigned depth) {
        if (ops!=1 || depth!=1 || !(p.width()>0 && p.height()>0)) return false;
        const float w=ink.width()/p.width(),h=ink.height()/p.height();
        return fabsf(ink.x()-p.x())<p.width()*.052f &&
            fabsf(ink.y()-p.y())<p.height()*.052f && h>.38f && h<.56f &&
            ((w>.39f && w<.58f) || (w>.05f && w<.16f));
    }
    static bool foreground(Box p,Box ink,unsigned ops,unsigned depth) {
        if (!ops || !depth || depth>ops || ops>64 || depth>32 ||
            !(p.width()>0 && p.height()>0 && ink.width()>0 && ink.height()>0)) return false;
        const float l=(ink.left-p.left)/p.width(),t=(ink.top-p.top)/p.height();
        const float w=ink.width()/p.width(),h=ink.height()/p.height();
        if (!(l>.025f && t>.025f && l+w<.975f && t+h<.975f)) return false;
        if (triggerInk(p,ink,ops,depth)) return true;
        if (!(l>.05f && l<.22f && w>.28f)) return false;
        if (ops>=3 && depth>=2 && t<.23f && h>.52f) return true;
        return ops<=8 && depth<=5 && h>.055f && h<.25f && w>1.5f*h;
    }

    // Glasmio scales the full content around its centre and then clips it
    // to the physical field. Fitting each row separately defeats the zoom.
    struct Ink { float zoom,opacity,spread; };
    static Ink ink(const MenuPaint& pose,float dp) {
        const float progress=unit(pose.opacity);
        if (pose.kind==3) return {1.f,progress,0};
        const float blur=4.f*dp*(1.f-progress);
        const float sigma=hypotf(blur,pose.portalBlur);
        // Use a bounded footprint on transient Flutter text. The full
        // glass radius applies only to the sampled scene, never the text.
        const float spread=fminf(dp*1.05f,sigma*unit((1.f-progress)*4.f));
        return {pose.zoom,progress,spread>.7f ? spread : 0.f};
    }

    struct Point { float x,y; };
    static float unit(float x) { return fminf(1.f,fmaxf(0.f,x)); }
    static Point normal(float x,float y) {
        const float s=1.f/sqrtf(fmaxf(x*x+y*y,1.e-12f));
        return {x*s,y*s};
    }
    // Glasmio LiquidMorphFieldShader.nativeGlassRoundedField. Prepare
    // axis scales and curvature once per shape, not for every vertex.
    struct Field {
        float x,y,sx,sy,hx,hy,expanded,cx,cy,base;
        Field(Box b,float rx,float ry) {
            x=b.x(); y=b.y();
            const float radius=fminf(rx,ry);
            sx=radius/rx; sy=radius/ry;
            hx=.5f*b.width()*sx; hy=.5f*b.height()*sy;
            expanded=radius*1.52866494656f;
            cx=unit(2.89155703517f*(1.f-hx/expanded));
            cy=unit(2.89155703517f*(1.f-hy/expanded));
            base=expanded+(radius-expanded)*fmaxf(cx,cy);
        }
        Point gradient(Point p) const {
            const float px=(p.x-x)*sx,py=(p.y-y)*sy;
            const float qx=fabsf(px)-hx+base,qy=fabsf(py)-hy+base;
            const Point n=qx>0 || qy>0 ? normal(fmaxf(qx,0),fmaxf(qy,0)) :
                (qx>qy?Point{1,0}:Point{0,1});
            const Point oval=normal(px,py*hx/hy);
            const Point mix=normal((px<0?-n.x:n.x)+oval.x,(py<0?-n.y:n.y)+oval.y);
            return {mix.x*sx,mix.y*sy};
        }
        float distance(Point p) const {
            const float px=(p.x-x)*sx,py=(p.y-y)*sy;
            if (hx==base && hy==base) return sqrtf(px*px+py*py)-base;
            const float ex=fabsf(px)-hx,ey=fabsf(py)-hy;
            const float qx=ex+base,qy=ey+base;
            const float zx=fmaxf(0,1.f+ex/expanded),zy=fmaxf(0,1.f+ey/expanded);
            const float d=sqrtf(zx*zx+zy*zy),maxZ=fmaxf(zx,zy);
            const float t=maxZ>0 ? fminf(zx,zy)/maxZ : 0;
            const float poly=((((-.926054f*t+3.15601f)*t-3.64122f)*t+1.26803f)*t+.268531f)*t*t;
            float corrected=d+1.f-1.f/(1.f-poly*unit(d));
            if (cx>0 || cy>0) {
                const float u=fmaxf(1.52866494656f*zx-.528665f,0);
                const float v=fmaxf(1.52866494656f*zy-.528665f,0);
                const float alt=.34583443403f+.65416556597f*sqrtf(u*u+v*v);
                const float k=unit((zy>zx?1.f:-1.f)*(t-1.f)+.5f);
                corrected+=(alt-corrected)*(cx+(cy-cx)*k);
            }
            return fminf(0,fmaxf(qx,qy))+expanded*(corrected-1.f);
        }
    };
    // Impeller can restore its native clip before replaying the text.
    // Bound the whole group's zoom against the current Glasmio body.
    // Split rows use the same envelope as the measured four-row list.
    // This affects only transient ink, never the spring or the refraction.
    static float contentZoom(const MenuPaint& pose,Box clip,Box list,Ink layer) {
        const auto& b=pose.body;
        if (pose.kind==3 || !(clip.width()>0 && clip.height()>0 &&
            b.width()>0 && b.height()>0 && pose.rx>0 && pose.ry>0)) return layer.zoom;
        const float x=fmaxf(.4f,(fabsf(list.x()-clip.x())+.5f*list.width())/clip.width());
        const float y=fmaxf(.4f,(fabsf(list.y()-clip.y())+.5f*list.height())/clip.height());
        const Field body(b,pose.rx,pose.ry);
        const float pad=layer.spread+1.f;
        const auto fits=[&](float zoom) {
            return body.distance({b.x()+x*b.width()*zoom+pad,b.y()+y*b.height()*zoom+pad})<=0;
        };
        if (fits(layer.zoom)) return layer.zoom;
        float lo=0,hi=layer.zoom;
        for (int i=0;i<10;i++) {
            const float mid=(lo+hi)*.5f;
            if (fits(mid)) lo=mid; else hi=mid;
        }
        return lo;
    }
    struct Union {
        Field a,b;
        float smoothing;
        float distance(Point p) const {
            if (smoothing<=0) return a.distance(p);
            const float da=a.distance(p),db=b.distance(p);
            // The normal-dependent union can only reach this band.
            if (fabsf(db-da)>=smoothing) return fminf(da,db);
            const Point n=a.gradient(p),m=b.gradient(p);
            const float k=smoothing*unit(.5f-.5f*(n.x*m.x+n.y*m.y));
            if (k<=.000001f || fabsf(db-da)>=k) return fminf(da,db);
            const float t=.5f+.5f*(db-da)/k;
            return db+(da-db)*t-k*t*(1.f-t);
        }
        // Rays start in the common part of the two lobes. If the two
        // paints are disjoint, do not draw a chord over an unrelated gap.
        Point pivot() {
            Point lo{a.x,a.y},hi{b.x,b.y};
            if (smoothing<=0 || b.distance(lo)<=0) return lo;
            if (a.distance(hi)<=0) return hi;
            for (int i=0;i<12;++i) {
                Point p{(lo.x+hi.x)*.5f,(lo.y+hi.y)*.5f};
                if (a.distance(p)<b.distance(p)) lo=p; else hi=p;
            }
            if (distance(lo)<0) return lo;
            smoothing=0;
            return {a.x,a.y};
        }
        Point edge(Point from,Point to,float lo) const {
            float hi=distance(to);
            if (hi<=.01f) return to;
            int previous=0;
            for (int j=0;j<18;++j) {
                const float t=lo/(lo-hi);
                Point p{from.x+t*(to.x-from.x),from.y+t*(to.y-from.y)};
                const float v=distance(p);
                if (fabsf(v)<.015f) return p;
                // Modified false position, halving the stationary end's
                // weight to keep the solve bounded next to a narrow neck.
                if (v>0) { to=p; hi=v; if (previous==1) lo*=.5f; previous=1; }
                else { from=p; lo=v; if (previous==-1) hi*=.5f; previous=-1; }
            }
            return {(from.x+to.x)*.5f,(from.y+to.y)*.5f};
        }
    };

    static int polygon(const MenuPaint& card,const float* m,float* xy) {
        if (!m || !xy || !aligned(m) || !(card.plate.width()>0 && card.plate.height()>0 &&
            card.rx>0 && card.ry>0)) return 0;
        const Box body=card.body.width()>0 && card.body.height()>0 ? card.body : card.plate;
        const bool joined=card.smoothing>0 && card.source.width()>0 && card.source.height()>0;
        const Box other=joined ? card.source : body;
        const float sourceRadius=.5f*fminf(other.width(),other.height());
        Union field{{body,card.rx,card.ry},{other,sourceRadius,sourceRadius},
                    joined?card.smoothing:0.f};
        const Point center=field.pivot();
        const float start=field.distance(center);
        if (!(start<0)) return 0;
        const Box bounds=field.smoothing>0 ? card.plate : body;
        // Uniform samples over the outer rectangle avoid undersampling
        // the far corners of a large card when the pivot is near a trigger.
        const Point corners[]={{bounds.left,bounds.top},{bounds.right,bounds.top},
            {bounds.right,bounds.bottom},{bounds.left,bounds.bottom},{bounds.left,bounds.top}};
        int count=0;
        constexpr int steps=56;
        int spare=384-4*steps;
        const auto emit=[&](Point p) {
            xy[2*count]=(p.x-m[12])/m[0];
            xy[2*count+1]=(p.y-m[13])/m[5];
            ++count;
        };
        // When the two skins almost separate a ray from the neck can
        // skip the length of a straight side. Resolve those chords along
        // their own outward normals, not more rays from the same pivot.
        const auto segment=[&](auto& recurse,Point a,Point b,int depth)->void {
            if (spare && depth>0) {
                Point mid{(a.x+b.x)*.5f,(a.y+b.y)*.5f};
                float d=field.distance(mid);
                if (fabsf(d)>.12f) {
                    const auto n=normal(b.y-a.y,a.x-b.x);
                    for (int j=0;j<5 && fabsf(d)>.02f;++j) {
                        mid.x=fminf(bounds.right,fmaxf(bounds.left,mid.x-n.x*d));
                        mid.y=fminf(bounds.bottom,fmaxf(bounds.top,mid.y-n.y*d));
                        d=field.distance(mid);
                    }
                    if (fabsf(d)<.08f) {
                        --spare;
                        recurse(recurse,a,mid,depth-1);
                        recurse(recurse,mid,b,depth-1);
                        return;
                    }
                }
            }
            emit(a);
        };
        Point first=field.edge(center,corners[0],start),prev=first;
        for (int k=0;k<4;k++) {
            const auto a=corners[k],b=corners[k+1];
            for (int i=1;i<=steps;i++) {
                const float t=float(i)/steps;
                const auto p=k==3 && i==steps ? first :
                    field.edge(center,{a.x+(b.x-a.x)*t,a.y+(b.y-a.y)*t},start);
                segment(segment,prev,p,6);
                prev=p;
            }
        }
        return count;
    }
};
}
