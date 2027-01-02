#pragma once
#include "gallery_header.h"

namespace gallery {
// Flutter keeps four action rows at layout size and applies the reveal
// matrix to the popup. Accessibility describes only the rows, without
// the padding, and can disappear before the final closing paint.
struct MenuPaint {
    Box plate{},source{};
    float rx{},ry{},smoothing{};
    unsigned kind{};
    float opacity{1.f};
    Box body{};
    float zoom{1.f},lensHeight{},portalBlur{};
};

struct MenuCandidate {
    void* canvas{};
    uint32_t pid{},generation{};
    int64_t at{};
    Box clip{};
    unsigned side{};

    // The last two settings rows can each acquire a second line. The
    // reveal scales out of a 44 dp disk on both axes, so the screen-space
    // aspect ratio alone does not describe the unscaled four rows.
    static unsigned layoutSide(float aspect) {
        if (aspect>.915f && aspect<.988f) return 2;
        if ((aspect>1.012f && aspect<1.085f) || fabsf(aspect-1.14f)<.036f ||
            fabsf(aspect-1.24f)<.036f) return 1;
        return 0;
    }
    // Android's display density need not be Flutter's scene scale. The
    // two verified 44-unit controls share a measured 52-unit pitch.
    static float sceneScale(const Footer& f) {
        return HeaderPair::pitch(f)/52.f;
    }
    static Box layoutFromShadow(const Footer& f,Box b,unsigned side) {
        const float scale=sceneScale(f);
        const float reach=b.width()-44.f*scale;
        float h=side==1 ? 208.f : 192.f;
        if (side==1 && reach>13.f*scale) {
            const float extra=156.f*(b.height()-b.width())/reach;
            if (extra>18.f) h=extra>38.f ? 248.f : 228.f;
        }
        return {0,0,200.f,h};
    }

    static bool matchesRows(const Footer& f,Box b) {
        const Box rows=f.home.menu;
        const float gap=HeaderPair::pitch(f);
        if (HeaderPair::single(f) && f.home.menuKind!=2) return false;
        if (!f.home.menuKind || f.home.menuKind>3 || !(gap>0 && rows.width()>gap &&
              rows.height()>.65f*gap)) return false;
        const float inset=gap*(8.f/52.f),tol=.10f*gap;
        return fabsf(rows.left-b.left-inset)<tol && fabsf(rows.top-b.top-inset)<tol &&
               fabsf(b.right-rows.right-inset)<tol && fabsf(b.bottom-rows.bottom-inset)<tol;
    }

    static unsigned identify(const Footer& f,Box b,Box local) {
        if (!HeaderPair::menuActive(f) || !f.glass || !(f.density>0) || f.home.menuKind>3 ||
            !(local.width()>0 && local.height()>0 && b.width()>0 && b.height()>0)) return 0;
        const Box* anchors=f.home.header;
        const float g=HeaderPair::pitch(f);
        const bool single=HeaderPair::single(f);
        if (single && f.home.menuKind && f.home.menuKind!=2) return 0;
        if (!(g>0 && b.width()>.76f*g && b.width()<5.4f*g &&
              b.height()>.73f*g && b.height()<9*g) ||
            !HeaderPair::valid(f)) return 0;
        // A child menu can be displaced to stay inside the viewport.
        if (matchesRows(f,b)) return f.home.menuKind;
        // Before semantics, require BOTH the untransformed four-row
        // layout (with or without a group separator) and the corresponding
        // anchor's diagonal reveal. A resting circular trigger has neither.
        const float scale=sceneScale(f);
        const float layout=local.width()*scale/g;
        const float aspect=local.height()/local.width();
        if (!(layout>3.45f && layout<4.25f)) return 0;
        const unsigned trigger=layoutSide(aspect);
        if (!trigger || (single && trigger!=2) ||
            (f.home.menuKind && f.home.menuKind!=3 && f.home.menuKind!=trigger))
            return 0;
        const auto& anchor=anchors[trigger-1];
        const float x=b.right-anchor.x(),y=anchor.y()-b.top;
        const float ratio=b.height()/b.width();
        if (trigger==1 && aspect>1.09f) {
            const float origin=g*(44.f/52.f);
            const float predicted=origin+(b.width()-origin)*
                (local.height()*scale-origin)/(local.width()*scale-origin);
            if (fabsf(predicted-b.height())>.12f*g) return 0;
        }
        // The status-bar avoidance inset can shift the whole Flutter
        // transform upward. Keep the diagonal test relative to the pitch.
        if (!(fabsf(x-y)<.165f*g && x>-.07f*g && x<.52f*g &&
              ratio>fminf(1.f,aspect)-.025f && ratio<fmaxf(1.f,aspect)+.025f &&
              b.width()<local.width()*scale*1.09f)) return 0;
        return trigger;
    }

    bool pending(void* owner,int64_t now) const {
        return canvas && canvas==owner && now>=at && now-at<16666667;
    }
    bool matches(void* owner,const Footer& f,Box b,int64_t now) const {
        return pending(owner,now) && pid==f.pid && generation==routeTicket(f) &&
            fabsf(b.left-clip.left)<3 && fabsf(b.right-clip.right)<3 &&
            fabsf(b.top-clip.top)<3 && fabsf(b.bottom-clip.bottom)<3;
    }
};
}
