#pragma once
#include "gallery_viewer.h"

namespace gallery::video {
// Both backdrops can observe the same missing decoder buffer. Share a
// bounded retry budget per row, including on a paused or detached player.
struct Retry {
    uint32_t pid{},ticket{},row{},attempts{};
    int64_t last{};
    // Two videos can share the same semantic row and ticket. A successful
    // player draw closes this buffer gap, allowing a later handoff to retry.
    void submitted() { attempts=0; }
    bool request(const Footer& f,int64_t now) {
        if (!videoViewer(f) || !(f.playback.windowWidth>0 && f.playback.windowHeight>0)) return false;
        if (pid!=f.pid || ticket!=f.frame || row!=f.viewerId)
            *this={f.pid,f.frame,f.viewerId};
        if (attempts>=4 || (attempts && now-last<3000000)) return false;
        ++attempts;
        last=now;
        return true;
    }
};
// Native Impeller DrawImageRect takes two four-float rectangles by value
// and borrows the Paint, SamplerDescriptor and shared texture by reference.
// Resolve these together with the Canvas/PassBlur contract before use.
struct Extent { int64_t width,height; };
struct Sampler {
    uint8_t min=1,mag=1,mip=0,x=0,y=0,z=0,padding[2]{};
    const char* label="Gallery video";
    size_t length=sizeof("Gallery video")-1;
};
static_assert(sizeof(Sampler)==24 && offsetof(Sampler,label)==8 && sizeof(Box)==16);
using Draw=void(*)(void*,const void*,Box,Box,const void*,const Sampler*,unsigned);
using Size=Extent(*)(const void*);
using Import=void(*)(void*);

// The video SurfaceView is NOT in the Flutter controls' render target.
// Populate just this live G2 clip before its backdrop filter reads that
// target. Impeller owns both the image and the commands for their lifetime.
// No cached texture, detached overlay, second player, or GPU readback.
inline bool underlay(const RendererContract& api,void* canvas,const void* paint,
                     const Footer& f,const float* m,Box plate) {
    if (!api.videoDraw || !api.videoSize || !api.videoImport || !canvas || !paint ||
        !videoViewer(f) || !aligned(m) ||
        !(f.playback.windowWidth>0 && f.playback.windowHeight>0)) return false;
    auto* context=at<void*>(canvas,0);
    auto* owner=context?at<void*>(context,0):nullptr;
    auto* bridge=owner?at<void*>(owner,8):nullptr;
    auto* state=bridge?at<void*>(bridge,16):nullptr;
    if (!state) return false;
    // Same render-thread handoff as Canvas::SaveLayer. Only this canvas's
    // producer may supply the image. A fresh import can replace both fields.
    if (at<void*>(state,0x28) && at<void*>(state,0x60))
        reinterpret_cast<Import>(api.videoImport)(state);
    auto* texture=at<void*>(state,0);
    if (!texture || !at<void*>(state,8)) return false;
    auto* methods=at<void*>(texture,0);
    if (!methods || at<uintptr_t>(methods,0x28)!=api.videoSize) return false;
    const auto size=reinterpret_cast<Size>(api.videoSize)(texture);
    Box source{};
    if (!videoSource(f,plate,size.width,size.height,source)) return false;
    const Box destination=local(m,visibleVideo(f,plate));
    if (!(destination.width()>0 && destination.height()>0)) return false;
    static constexpr Sampler linear{};
    reinterpret_cast<Draw>(api.videoDraw)(canvas,state,source,destination,paint,&linear,0);
    return true;
}
}
