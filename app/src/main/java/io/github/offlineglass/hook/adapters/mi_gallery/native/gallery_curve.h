#pragma once
#include "gallery_footer.h"

namespace gallery {
// Glasmio Capsule G2, in height units. The same controls are passed to
// Impeller for the optical normal and to the CPU for the actual clip.
inline constexpr float capsuleCubic[]={.1464466094f,.1464466094f,.2928932188f,0,
                                       .488195636f,0,.6982494125f,0};
inline constexpr float shoulderSlope=.0671976863f;
struct Shoulder {
    float end,control;
    explicit Shoulder(float ratio) :
        end(fminf(.5f*ratio,capsuleCubic[6])),
        control(capsuleCubic[4]+(end-capsuleCubic[6])*shoulderSlope) {}
    float x(float t) const {
        const float u=1-t;
        return u*u*u*capsuleCubic[0]+3*u*u*t*capsuleCubic[2]+3*u*t*t*control+t*t*t*end;
    }
    static float y(float t) {
        const float u=1-t;
        return u*u*u*capsuleCubic[1];
    }
    // Invert the monotone x coordinate only on the cubic shoulder.
    float top(float position) const {
        if (position>=end) return 0;
        float t=(position-capsuleCubic[0])/(end-capsuleCubic[0]);
        for (int i=0;i<3;i++) {
            const float u=1-t;
            const float slope=3*(u*u*(capsuleCubic[2]-capsuleCubic[0])+
                2*u*t*(control-capsuleCubic[2])+t*t*(end-control));
            t=fminf(1.f,fmaxf(0.f,t-(x(t)-position)/slope));
        }
        return y(t);
    }
};
inline constexpr int quarterSteps=64;
inline constexpr int capsuleVertices=4*quarterSteps+2;
inline int capsuleContour(Box b,float* xy) {
    const float h=b.height(),w=b.width();
    if (!(h>0 && w>0)) return 0;
    const bool circle=w<=h*1.00001f;
    const Shoulder shoulder(w/h);
    const bool meeting=circle || shoulder.end>=.5f*w/h;
    int count=0;
    for (int k=0;k<4;k++) {
        for (int j=0;j<=quarterSteps;j++) {
            const int i=(k&1)?quarterSteps-j:j;
            if ((k&1) && (i==0 || (meeting && i==quarterSteps))) continue;
            float x,y;
            if (circle || i<quarterSteps/2) {
                const float a=i*(1.57079632679f/quarterSteps);
                x=(.5f-.5f*cosf(a))*(circle?w:h);
                y=(.5f-.5f*sinf(a))*h;
            } else {
                const float t=2.f*i/quarterSteps-1.f;
                x=h*shoulder.x(t);
                y=h*Shoulder::y(t);
            }
            xy[count++]=(k==1 || k==2)?b.right-x:b.left+x;
            xy[count++]=k>=2?b.bottom-y:b.top+y;
        }
    }
    return count/2;
}
}
