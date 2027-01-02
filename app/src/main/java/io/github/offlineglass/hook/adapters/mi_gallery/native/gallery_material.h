#pragma once
#include "gallery_menu.h"

// Observed HyperMaterial: an outer color stack composed over a single inner
// blur. Reject a second source (e.g. a nested effect or another backdrop).
static bool colorStack(void* filter, int depth = 0) {
    if (!filter || depth > 4) return false;
    const auto type = at<uintptr_t>(filter, 0);
    return type == renderer.color || (type == renderer.compose &&
        colorStack(at<void*>(filter,40),depth+1) && colorStack(at<void*>(filter,56),depth+1));
}

// The same Impeller RuntimeStage / ImageFilter ABI as the native desktop
// material. The immutable program and its non-owning mapping live with the
// process. Each surface has its own mutable uniforms.
struct GalleryProgram {
    alignas(16) byte mapping[64]{}, stage[1024]{}, effect[32]{}, program[64]{};
    bool valid = false;

    GalleryProgram() {
        alignas(16) static byte blob[sizeof(kGalleryShader)];
        memcpy(blob, kGalleryShader, sizeof(blob));
        auto* root = blob + at<uint32_t>(blob,0);
        auto* table = root - at<int32_t>(root,0);
        constexpr int vulkan = 4 + 4 * 2;
        if (at<uint16_t>(table,0) <= vulkan || !at<uint16_t>(table,vulkan)) return;
        auto* field = root + at<uint16_t>(table,vulkan);
        at<uintptr_t>(mapping,0) = renderer.mapping;
        at<void*>(mapping,8) = blob;
        at<size_t>(mapping,16) = sizeof(blob);
        void* ref[2]{mapping,nullptr};
        reinterpret_cast<void(*)(void*,void*,void*)>(renderer.stage)(
            stage,field + at<uint32_t>(field,0),ref);
        at<uintptr_t>(effect,0) = renderer.effect;
        at<int32_t>(effect,8) = 1;
        at<void*>(effect,16) = stage;
        at<void*>(program,48) = effect;
        valid = true;
    }
};

struct Material {
    alignas(16) byte holder[72]{}, composite[72]{}, blur[320]{};
    float* uniforms = nullptr;
    bool attempted = false;

    bool prepare(void* nativeBlur) {
        if (attempted) return uniforms != nullptr;
        attempted = true;
        static GalleryProgram program;
        if (!program.valid) { log("missing Vulkan material stage"); return false; }
        alignas(16) byte data[kGalleryUniformBytes]{}, meta[48]{}, sampler[16]{}, shader[96]{};
        at<void*>(meta,32) = data;
        at<size_t>(meta,40) = sizeof(data);
        at<void*>(shader,48) = program.program;
        at<void*>(shader,56) = meta;
        at<void*>(shader,64) = sampler;
        at<void*>(shader,72) = at<void*>(shader,80) = sampler + sizeof(sampler);
        reinterpret_cast<void(*)(void*,void*)>(renderer.initShader)(holder, shader);
        void* runtime = at<void*>(holder,48);
        if (!runtime || at<uintptr_t>(runtime,0) != renderer.runtime || !at<void*>(runtime,72)) {
            log("unexpected runtime shader filter"); return false;
        }
        if (nativeBlur) {
            reinterpret_cast<void(*)(void*,void*)>(renderer.copyBlur)(blur,nativeBlur);
            if (at<uintptr_t>(blur,0) != renderer.blur) { log("unexpected blur copy"); return false; }
        }
        at<uintptr_t>(composite,0) = renderer.compose;
        memcpy(composite+40, holder+48, 16);
        at<void*>(composite,56) = blur;
        uniforms = at<float*>(at<void*>(runtime,72),0);
        return uniforms != nullptr;
    }

    void region(const float* matrix,float left,float top,float width,float height) {
        auto* box = uniforms+kUniform_region;
        box[0]=left*matrix[0]+matrix[12];
        box[1]=top*matrix[5]+matrix[13];
        box[2]=width*matrix[0];
        box[3]=height*matrix[5];
    }
    void capsule() {
        uniforms[kUniform_continuousShape]=1.f;
        memcpy(uniforms+kUniform_shapePoints,gallery::capsuleCubic,sizeof(gallery::capsuleCubic));
        uniforms[kUniform_shapePoints+8]=gallery::shoulderSlope;
    }
    void contour(const float* points, float w, float h) {
        uniforms[kUniform_continuousShape] = points ? 1.f : 0.f;
        if (!points) return;
        float area = 0;
        for (int i=0; i<128; i+=2) {
            int j = (i+2)%128;
            uniforms[kUniform_shapePoints+i] = points[i]*w;
            uniforms[kUniform_shapePoints+i+1] = points[i+1]*h;
            area += points[i]*points[j+1]-points[j]*points[i+1];
        }
        uniforms[kUniform_shapeOrientation] = area >= 0 ? 1.f : -1.f;
    }

    void* apply(void* original, const gallery::Footer& f, float sx, float sy, bool main=false) {
        auto* runtime = at<byte*>(holder,48);
        // Copy the native filter's complete bounds metadata, never rewrite the
        // caller's paint, layout, clip, blur or foreground display list.
        byte* result = f.blur > 0 ? composite : runtime;
        if (result != runtime) memset(runtime+8, 0, 32);
        memcpy(result+8, static_cast<byte*>(original)+8, 32);
        at<float>(blur,40) = f.blur * sx;
        at<float>(blur,44) = f.blur * sy;
        const float radius = .5f * fminf(at<float>(original,16)*sx, at<float>(original,20)*sy);
        for (int i=0; i<4; ++i) uniforms[kUniform_cornerRadii+i] = radius;
        uniforms[kUniform_refractionHeight] = f.refraction == 0 ? 0 : fmaxf(.5f, fminf(24 * sy, radius - sy));
        uniforms[kUniform_refractionAmount] = f.refraction * sy;
        uniforms[kUniform_refractionReduction] = 1 + f.refraction / 30.f;
        for (int i=0;i<4;++i) uniforms[kUniform_navigationLens+i]=f.lens[i]*f.density;
        uniforms[kUniform_navigationScale]=f.density;
        if (f.lens[0]>0) capsule();
        const gallery::Surface surface(f,main);
        auto shape=[&](unsigned offset,const gallery::Box& b) {
            uniforms[offset]=b.x()-surface.bounds.left;
            uniforms[offset+1]=b.y()-surface.bounds.top;
            uniforms[offset+2]=b.width()*.5f;
            uniforms[offset+3]=b.height()*.5f;
        };
        shape(kUniform_platter,main?f.main:f.action);
        shape(kUniform_neighbor,main?f.action:f.main);
        uniforms[kUniform_contactRadius]=surface.smoothness;
        uniforms[kUniform_tabLift]=surface.slider ? f.lift : 0.f;
        const bool measured=surface.slider && f.lensHeight>0 && f.press>0 && f.press<2;
        uniforms[kUniform_tabOptics]=measured ? f.press : uniforms[kUniform_tabLift];
        uniforms[kUniform_tabOptics+1]=measured ? f.slider.height()/f.lensHeight : 1.f;
        if (surface.slider) shape(kUniform_tabLens,f.slider);
        else memset(uniforms+kUniform_tabLens,0,4*sizeof(float));
        memcpy(uniforms+kUniform_navigationFace,f.response,sizeof(f.response));
        memcpy(uniforms+kUniform_navigationFill,f.diffusion,sizeof(f.diffusion));
        // The Impeller blur child is shared by the two rays and the fill.
        // Add only the missing variance at the undistorted fill coordinate.
        const float mainRadius=f.blur*(gallery::videoViewer(f)?fminf(sx,sy):f.density);
        const float fillRadius=f.diffusion[3]*f.density;
        uniforms[kUniform_navigationFill+3]=sqrtf(fmaxf(0.f,fillRadius*fillRadius-mainRadius*mainRadius));
        uniforms[kUniform_flowingLiquidEnabled] = uniforms[kUniform_flowMotionEnabled] = 1;
        uniforms[kUniform_fullSurfaceWeight] = f.dynamic;
        memcpy(uniforms+kUniform_tiltBias,f.tilt,sizeof(f.tilt));
        memcpy(uniforms+kUniform_flowRipple,f.ripple,sizeof(f.ripple));
        memcpy(uniforms+kUniform_flowRebound,f.rebound,sizeof(f.rebound));
        // Reset the covered artwork on the first interactive traversal.
        // A material is reused across the two routes, including still grids.
        uniforms[kUniform_homeGlyph]=0;
        memset(uniforms+kUniform_menuSource,0,4*sizeof(float));
        uniforms[kUniform_menuRadii]=uniforms[kUniform_menuRadii+1]=0;
        memset(uniforms+kUniform_videoMap,0,4*sizeof(float));
        uniforms[kUniform_materialTint+3]=0;
        uniforms[kUniform_edge+1] = -1;
        return result;
    }

    void homeArtwork(const gallery::Footer& f,gallery::Role role,float ink=1.f) {
        if (!gallery::covered(f) || gallery::preview(f) ||
            (role!=gallery::Panel && role!=gallery::Search)) return;
        const auto& a=f.icons;
        const bool panel=role==gallery::Panel;
        const auto& b=panel?f.main:f.action;
        if ((a.selected!=1 && a.selected!=2) || !(a.size>0 && a.inset>0 &&
            a.inset<b.height()*.25f && a.size<b.height()*1.5f)) return;
        auto* glyph=uniforms+kUniform_homeGlyph;
        glyph[0]=panel?float(a.selected):3.f;
        glyph[1]=fminf(a.size,panel?b.height()-2.25f*a.inset:b.height()*.54f)/24.f;
        glyph[2]=a.inset;
        glyph[3]=f.white;
        auto* accent=uniforms+kUniform_homeAccent;
        constexpr unsigned shift[]={16,8,0,24};
        for (int i=0;i<4;i++) {
            accent[i]=((a.accent>>shift[i])&255)/255.f;
            uniforms[kUniform_materialTint+i]=((f.tint>>shift[i])&255)/255.f;
        }
        // Alpha is shared by both glyph colours and the selection fill.
        accent[3]=ink;
        auto* edge=uniforms+kUniform_edge;
        edge[0]=a.inset*.25f; edge[1]=f.light; edge[2]=f.opacity; edge[3]=f.white;
    }

    // The viewer has no Compose foreground. Shade the actual single native
    // plate, without borrowing either the grid's lens or its search button.
    void* viewer(void* original,gallery::Footer f,const float* m,gallery::Box plate,
                 gallery::Box pressed,float amount,bool movingCover=false) {
        f.main=plate;
        f.action=f.slider={};
        f.lift=f.contact=f.press=f.lensHeight=0;
        auto* result=apply(original,f,m[0],m[5],true);
        auto* area=uniforms+kUniform_region;
        area[0]=plate.left; area[1]=plate.top; area[2]=plate.width(); area[3]=plate.height();
        // Both stages use the exact same window crop, even when one edge
        // has less room (bottom gesture area, inset, or moving toolbar).
        auto* safe=uniforms+kUniform_safeSampleBounds;
        if (movingCover) {
            // The pager paints its cover in the live canvas. Identity
            // mapping keeps the shader's window-space test even when
            // the right cap is still outside the display.
            memset(safe,0,4*sizeof(float));
            auto* map=uniforms+kUniform_videoMap;
            map[0]=map[1]=1.f; map[2]=map[3]=0.f;
        } else if (gallery::videoViewer(f) && f.playback.windowWidth>0 && f.playback.windowHeight>0) {
            const auto crop=gallery::videoCapture(f,plate);
            safe[0]=crop.left-plate.left;
            safe[1]=crop.top-plate.top;
            safe[2]=crop.right-plate.left;
            safe[3]=crop.bottom-plate.top;
            auto* map=uniforms+kUniform_videoMap;
            const auto visible=gallery::visibleVideo(f,plate);
            map[0]=visible.width()/crop.width(); map[1]=visible.height()/crop.height();
            map[2]=visible.left-plate.left-safe[0]*map[0];
            map[3]=visible.top-plate.top-safe[1]*map[1];
            // The blur child runs before the inverse projection. Preserve
            // the configured screen-space radius on both axes.
            if (f.blur>0) {
                at<float>(blur,40)*=map[0];
                at<float>(blur,44)*=map[1];
            }
        } else memset(safe,0,4*sizeof(float));
        capsule();
        auto* tint=uniforms+kUniform_materialTint;
        constexpr unsigned argbShift[]={16,8,0,24};
        for (int i=0;i<4;i++) tint[i]=((f.tint>>argbShift[i])&255)/255.f;
        uniforms[kUniform_viewerSurface]=1.f;
        auto* edge=uniforms+kUniform_edge;
        edge[0]=f.density; edge[1]=f.light; edge[2]=f.opacity; edge[3]=f.white;
        auto* glow=uniforms+kUniform_actionGlow;
        glow[0]=pressed.x()-plate.left;
        glow[1]=pressed.y()-plate.top;
        glow[2]=fminf(pressed.width(),plate.height())*.68f;
        glow[3]=amount;
        return result;
    }

    void* menu(void* original,const gallery::Footer& f,const gallery::MenuPaint& card) {
        // Share the configured live background, fill, lens, motion, tint
        // and edge transfer. Native content remains above this filter.
        // Flutter's reveal matrix shrinks with the popup. The optical
        // values in the module are in dp, independent of that matrix.
        float optical[16]{};
        optical[0]=optical[5]=f.density;
        auto* result=viewer(original,f,optical,card.plate,{},0);
        auto* body=uniforms+kUniform_platter;
        body[0]=card.body.x()-card.plate.left;
        body[1]=card.body.y()-card.plate.top;
        body[2]=card.body.width()*.5f;
        body[3]=card.body.height()*.5f;
        // The transient lens is an impulse on top of the existing glass.
        // Replacing the inner ray with it collapses that ray to zero for
        // the entire spring tail, followed by a hard jump at rest.
        // Combine lengths continuously without scaling the preset twice.
        if (card.lensHeight>0 && f.lens[0]>0 && f.lens[1]>0) {
            auto* lens=uniforms+kUniform_navigationLens;
            const float impulse=card.lensHeight*fabsf(f.refraction)/30.f;
            lens[0]=hypotf(lens[0],card.lensHeight);
            lens[1]=hypotf(lens[1],impulse);
        }
        uniforms[kUniform_menuRadii]=card.rx;
        uniforms[kUniform_menuRadii+1]=card.ry;
        if (card.smoothing>0) {
            auto* source=uniforms+kUniform_neighbor;
            source[0]=card.source.x()-card.plate.left;
            source[1]=card.source.y()-card.plate.top;
            source[2]=card.source.width()*.5f;
            source[3]=card.source.height()*.5f;
            uniforms[kUniform_contactRadius]=card.smoothing;
            if (card.kind<=2) {
                auto* ink=uniforms+kUniform_menuSource;
                ink[0]=1.f-card.opacity;
                // The sign selects the source artwork without changing
                // the runtime uniform layout. Zoom itself stays positive.
                ink[1]=gallery::HeaderPair::single(f) ? -card.zoom : card.zoom;
                ink[2]=4.f*card.opacity;
                ink[3]=card.portalBlur;
            }
        }
        return result;
    }
};
