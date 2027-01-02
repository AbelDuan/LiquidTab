#pragma once
#include "gallery_curve.h"

namespace gallery {
// The slider may rise beyond the resting panel. Clip the photograph once
// around the visible silhouette. In contact the two filters meet at a
// physical pixel boundary so neither filters an already filtered seam.
struct Surface {
    Box bounds;
    float smoothness;
    bool slider, joined, main;
    Surface(const Footer& f,bool panel) : bounds(panel?f.main:f.action),smoothness(0),
        slider(false),joined(false),main(panel) {
        const auto& b=f.slider;
        if (!(f.lens[0]>0 && f.density>0)) return;
        slider=panel && f.lift>0 && f.lift<=1 && b.width()>0 && b.height()>0 &&
            b.width()<f.main.width() && b.height()<2*f.main.height() &&
            fabsf(b.x()-f.main.x())<f.main.width()*.5f && fabsf(b.y()-f.main.y())<f.main.height()*.25f;
        if (slider) {
            bounds={fminf(bounds.left,b.left),fminf(bounds.top,b.top),
                    fmaxf(bounds.right,b.right),fmaxf(bounds.bottom,b.bottom)};
        }
        const float gap=f.action.left-f.main.right;
        if (!(f.contact>0 && f.contact<=1 && f.action.width()>0 &&
              fabsf(f.main.y()-f.action.y())<1.f && gap<6*f.density*f.contact)) return;
        smoothness=6*f.density*f.contact;
        joined=gap<.5f*smoothness;
        if (joined) {
            const float split=roundf((f.main.right+f.action.left)*.5f);
            if (panel) bounds.right=split;
            else bounds.left=split;
        }
    }
    static float span(const Box& b,float x) {
        const float r=b.height()*.5f;
        if (r>0 && b.width()>b.height()*1.00001f) {
            const float edge=fminf(x-b.left,b.right-x)/b.height();
            if (edge>=capsuleCubic[0]) {
                if (edge>=capsuleCubic[6]) return r;
                return r-b.height()*Shoulder(b.width()/b.height()).top(edge);
            }
        }
        const float dx=fmaxf(0,fabsf(x-b.x())-fmaxf(0,b.width()*.5f-r));
        return sqrtf(fmaxf(0,r*r-dx*dx));
    }
    // Glasmio NavigationNativeUnion.field, evaluated only at the junction.
    float field(const Footer& f,float x,float y) const {
        const float ra=f.main.height()*.5f,rb=f.action.height()*.5f;
        const float ax=x-f.main.right+ra,bx=x-f.action.left-rb;
        const float ay=y-f.main.y(),by=y-f.action.y();
        const float a=hypotf(ax,ay),b=hypotf(bx,by);
        const float da=a-ra,db=b-rb;
        const float k=smoothness*fminf(1.f,fmaxf(0,.5f-.5f*(ax*bx+ay*by)/fmaxf(a*b,.0001f)));
        if (k<.000001f) return fminf(da,db);
        const float h=fminf(1,fmaxf(0,.5f+.5f*(db-da)/k));
        return db+(da-db)*h-k*h*(1-h);
    }
    static constexpr int segments=192;
    static constexpr int vertices=2*(segments+1);
    static_assert(vertices>=capsuleVertices);
    void contour(const Footer& f,const float* m,float* xy) const {
        const Box& b=main?f.main:f.action;
        for (int i=0;i<=segments;i++) {
            // Cosine spacing concentrates samples at the outer ends and neck.
            const float x=bounds.x()-.5f*bounds.width()*cosf(3.14159265f*i/segments);
            const float half=span(b,x);
            float top=b.y()-half,bottom=b.y()+half;
            if (smoothness>0 && x>f.main.right-smoothness && x<f.action.left+smoothness) {
                float low=half,high=half+sqrtf(smoothness*b.height());
                for (int j=0;j<11;j++) {
                    const float mid=(low+high)*.5f;
                    if (field(f,x,b.y()+mid)<0) low=mid; else high=mid;
                }
                top=b.y()-low;
                bottom=b.y()+low;
            }
            if (slider && x>=f.slider.left && x<=f.slider.right) {
                float h=span(f.slider,x);
                top=fminf(top,f.slider.y()-h);
                bottom=fmaxf(bottom,f.slider.y()+h);
            }
            int a=2*i,z=2*(vertices-1-i);
            xy[a]=xy[z]=(x-m[12])/m[0];
            xy[a+1]=(top-m[13])/m[5];
            xy[z+1]=(bottom-m[13])/m[5];
        }
    }
};
}
