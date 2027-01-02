#pragma once
#include "gallery_header.h"
#include "gallery_menu_draw.h"

namespace backdrop {
using gallery::Box;
using gallery::Footer;
static void *originalList, *originalClip;
// Keep the contour and filter of one draw together when a new gesture
// sample lands between ClipGeometry and SaveLayer. Never carry it across
// a canvas, a different window generation or a disabled lease.
struct DrawSample {
    void* canvas{};
    Footer footer{};
    void take(void* owner,Footer& current) {
        if (owner==canvas && gallery::routeTicket(current)==gallery::routeTicket(footer) &&
            current.pid==footer.pid && current.elapsed>=footer.elapsed &&
            current.elapsed-footer.elapsed<=32 && current.sequence-footer.sequence<=6)
            current=footer;
        canvas=nullptr;
    }
};
static thread_local DrawSample pending[2];
static thread_local gallery::HeaderPair header;
static thread_local gallery::MenuDraw menu;
static thread_local gallery::SelectionDraw selection;
static thread_local gallery::CoveredRow coveredRow;
static thread_local gallery::WideAnchor wideAnchor;
static thread_local gallery::ReturnMotion returning;
static int64_t timestamp() {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC,&now);
    return now.tv_sec*1000000000LL + now.tv_nsec;
}

static std::mutex pressLock;
static gallery::ViewerPress press;
static gallery::PhotoContacts contacts;
// One atomic value so a lift from another route cannot be paired with this one.
static std::atomic<uint64_t> lifted{};
static std::atomic<int64_t> lastDownAt{};
static int64_t elapsedMs() {
    timespec now{};
    clock_gettime(CLOCK_BOOTTIME,&now);
    return now.tv_sec*1000+now.tv_nsec/1000000;
}
static bool outgoingViewer(const Footer& f) {
    return f.generation && f.home.returnUntil &&
        gallery::outgoingViewer(f,elapsedMs(),lastDownAt.load(std::memory_order_relaxed));
}
static bool justLifted(const Footer& f,int64_t now) {
    const auto value=lifted.load(std::memory_order_relaxed);
    return uint32_t(value>>32)==f.frame && uint32_t(now/1000000)-uint32_t(value)<350;
}
static void* originalPointer;
static void pointer(void* configuration,const void* packet) {
    Footer f;
    const bool active=packet && enabled.load(std::memory_order_relaxed);
    if (active && __atomic_load_n(&shared->generation,__ATOMIC_ACQUIRE)) {
        if (__atomic_load_n(&shared->home.returnUntil,__ATOMIC_RELAXED) && snapshot(f) && f.generation) {
            uintptr_t span[2];
            memcpy(span,packet,sizeof(span));
            if (gallery::PhotoContacts::startsTouch(reinterpret_cast<const byte*>(span[0]),span[1]-span[0]))
                lastDownAt.store(elapsedMs(),std::memory_order_relaxed);
        }
    } else if (active && snapshot(f) && f.glass && gallery::covered(f) && !gallery::preview(f)) {
        uintptr_t span[2];
        memcpy(span,packet,sizeof(span));
        if (f.panel.width()>0 && f.search.width()>0 &&
            gallery::PhotoContacts::startsTouch(reinterpret_cast<const byte*>(span[0]),span[1]-span[0]))
            lastDownAt.store(elapsedMs(),std::memory_order_relaxed);
        bool changed,released;
        {
            std::lock_guard<std::mutex> lock(pressLock);
            const auto now=timestamp();
            const auto* data=reinterpret_cast<const byte*>(span[0]);
            released=contacts.update(f,data,span[1]-span[0],now);
            if (released) lifted.store((uint64_t(f.frame)<<32)|uint32_t(now/1000000),std::memory_order_relaxed);
            changed=press.update(f,data,span[1]-span[0],now);
        }
        if (changed && !(evidence.fetch_or(512)&512)) log("photo action press accepted");
        if (changed || released) gallery_frame::requestPressFrame();
    }
    reinterpret_cast<decltype(&pointer)>(originalPointer)(configuration,packet);
}

struct ViewerDraw {
    void* canvas{};
    uint32_t epoch{};
    int64_t at{};
    gallery::Feedback feedback{};
    bool scaling{};
    void begin(void* owner,const Footer& f,Box plate) {
        canvas=owner;
        epoch=f.frame;
        {
            std::lock_guard<std::mutex> lock(pressLock);
            at=timestamp();
            feedback=press.sample(f,plate,at);
        }
        if (feedback.amount && !(evidence.fetch_or(1024)&1024)) log("photo action glow sampled");
        if (feedback.moving) gallery_frame::requestPressFrame();
    }
    template<class Paint>
    bool draw(void* dispatcher,const void* bounds,bool text,Paint paint) {
        if (!feedback.amount || scaling || !bounds || !renderer.push ||
            !enabled.load(std::memory_order_relaxed)) return false;
        if (timestamp()-at>16666667) { feedback={}; return false; }
        Footer f;
        if (!snapshot(f) || epoch!=f.frame || !f.glass || !gallery::covered(f) || gallery::preview(f)) return false;
        auto get=backdropCanvas(dispatcher);
        float m[16];
        if (!get || get!=canvas || !matrix(canvas,m) || !gallery::aligned(m)) return false;
        Box b;
        memcpy(&b,bounds,sizeof(b));
        b=gallery::screen(m,b);
        if (text ? !feedback.label(b.left,b.top) : !feedback.contains(b)) return false;
        // Save/restore on the actual dispatcher so siblings, input and the
        // native business state retain their original geometry.
        const auto pivot=gallery::local(m,feedback.button);
        const float factor=1.f+.16f*feedback.amount;
        using Transform=void(*)(void*,float,float);
        auto shift=reinterpret_cast<Transform>(renderer.translate);
        scaling=true;
        reinterpret_cast<void(*)(void*,unsigned)>(renderer.push)(dispatcher,0);
        shift(dispatcher,pivot.x(),pivot.y());
        reinterpret_cast<Transform>(renderer.scale)(dispatcher,factor,factor);
        shift(dispatcher,-pivot.x(),-pivot.y());
        paint();
        reinterpret_cast<void(*)(void*)>(renderer.pop)(dispatcher);
        scaling=false;
        if (!(evidence.fetch_or(2048)&2048)) log("photo action artwork scaled");
        return true;
    }
    static void* backdropCanvas(void* dispatcher) {
        auto get=::at<uintptr_t>(::at<void*>(dispatcher,0),0x3a0);
        if (get<renderer.beginCode || get>=renderer.endCode) return nullptr;
        return reinterpret_cast<void*(*)(void*)>(get)(dispatcher);
    }
};
static thread_local ViewerDraw viewerDraw;
// A shared parent list can contain five independent text/image operations.
// Borrow the original arguments once. Nested leaves of a scaled list see
// scaling=true, so the transform is never applied twice.
static void *originalText, *originalImageRect;
static void drawText(void* dispatcher,const void* text,float x,float y) {
    auto paint=[&] { reinterpret_cast<decltype(&drawText)>(originalText)(dispatcher,text,x,y); };
    Box origin{x,y,x,y};
    if (!viewerDraw.draw(dispatcher,&origin,true,paint)) paint();
}
static void drawImageRect(void* dispatcher,void* image,const Box* src,const Box* dst,
                          unsigned sampling,bool attributes,unsigned constraint) {
    auto paint=[&] { reinterpret_cast<decltype(&drawImageRect)>(originalImageRect)(
        dispatcher,image,src,dst,sampling,attributes,constraint); };
    if (!viewerDraw.draw(dispatcher,dst,false,paint)) paint();
}
struct ViewerCandidate {
    void* canvas{};
    Box clip{},localClip{};
    gallery::ViewerGeometry geometry{};
    uint32_t ticket{},delivered{},proofTicket{};
    int64_t start{},proofAt{};
    // The editor and the player invalidate independently. A paired
    // playback clip alone can prove the current, already verified row
    // is still being drawn. It can never re-enable input or the grid.
    void drawn(const Footer& f,int64_t now) {
        const auto id=gallery::routeTicket(f);
        if (!gallery::needsViewerProof(f) || (proofTicket==id && now-proofAt<400000000)) return;
        if (syscall(SYS_futex,&shared->viewerId,FUTEX_WAKE_BITSET,1,nullptr,nullptr,gallery::routeBit(id))>0) {
            proofTicket=id; proofAt=now;
        }
    }
    void notify(const Footer& f) {
        const auto id=gallery::routeTicket(f);
        if (id && delivered!=id && syscall(SYS_futex,&shared->generation,FUTEX_WAKE_BITSET,
                1,nullptr,nullptr,gallery::routeBit(id))>0) delivered=id;
    }
    bool accept(void* owner,const Footer& f,Box plate,const gallery::PlaybackCandidate* player=nullptr) {
        const auto now=timestamp();
        if (!canvas || owner!=canvas) return false;
        if (gallery::routeTicket(f)!=ticket || now<start || now-start>=16666667) {
            canvas=nullptr;
            return false;
        }
        // Nested playback or caption filters can arrive before the editor.
        // Only its own filter consumes the pending clip.
        if (!gallery::samePlate(clip,plate)) return false;
        canvas=nullptr;
        const bool moved=geometry.follows(f,plate,localClip);
        const bool ok=gallery::viewerPlate(f,plate) || moved ||
            (player && player->earlyEditor(owner,f,plate,now));
        if (ok) {
            geometry.confirm(f,plate,localClip);
            returning.viewer(now,gallery::routeTicket(f));
            if ((f.generation && !outgoingViewer(f)) || gallery::preview(f)) notify(f);
            // A match inferred only from home dimensions cannot renew a row.
            if (moved || gallery::viewerButtons(f,plate)) drawn(f,now);
        }
        return ok;
    }
};
static thread_local ViewerCandidate viewerCandidate;
static thread_local gallery::PlaybackLayers playback;
struct Path {
    struct Geometry { uintptr_t table; byte state[40], dlPath[24]; } geometry{};
    float points[2*gallery::Surface::vertices]{};
    int count=0;
    Box cached{};
    float cachedRatio=0;
    bool capsule(Box rect,float ratio) {
        if (!(rect.width()>0 && rect.height()>0 && ratio>0)) return false;
        if (geometry.table && cachedRatio==ratio && !memcmp(&cached,&rect,sizeof(rect))) return true;
        float xy[2*gallery::capsuleVertices];
        const int n=gallery::capsuleContour({0,0,ratio,1},xy);
        for (int i=0;i<2*n;i+=2) {
            xy[i]=rect.left+xy[i]*(rect.width()/ratio);
            xy[i+1]=rect.top+xy[i+1]*rect.height();
        }
        if (!polygon(xy,n)) return false;
        cached=rect;
        cachedRatio=ratio;
        return true;
    }
    static_assert(offsetof(Geometry,dlPath)==48 && sizeof(Geometry)==72);
    bool set(Box rect,const float* curve) {
        float xy[128];
        for (int i=0;i<64;++i) {
            float angle=6.28318531f*i/64;
            xy[2*i]=rect.left+rect.width()*(curve?curve[2*i]:.5f+.5f*cosf(angle));
            xy[2*i+1]=rect.top+rect.height()*(curve?curve[2*i+1]:.5f+.5f*sinf(angle));
        }
        return polygon(xy,64);
    }
    bool polygon(const float* xy,int n) {
        if (n<3 || n>gallery::Surface::vertices) return false;
        cachedRatio=0;
        if (geometry.table && count==n && !memcmp(points,xy,n*2*sizeof(float))) return true;
        struct {void* data;uint64_t flags;} sk{};
        reinterpret_cast<void(*)(void*,const float*,size_t,bool)>(renderer.polygon)(&sk,xy,n,true);
        if (!sk.data) return false;
        clear();
        reinterpret_cast<void(*)(void*,const void*)>(renderer.init)(geometry.dlPath,&sk);
        reinterpret_cast<void(*)(void*)>(renderer.release)(sk.data);
        geometry.table=renderer.pathTable;
        count=n;
        memcpy(points,xy,n*2*sizeof(float));
        return true;
    }
    void clear() {
        if (geometry.table) reinterpret_cast<void(*)(void*)>(renderer.destroy)(&geometry);
        geometry={};
    }
    ~Path(){clear();}
};

using Clip=void(*)(void*,void*,unsigned,bool,bool,unsigned);
static void clip(void* canvas,void* shape,unsigned operation,bool antialias,bool difference,unsigned aa) {
    if (enabled.load(std::memory_order_relaxed) && operation==1 && shape) {
        const auto table=at<uintptr_t>(shape,0);
        if (table==renderer.round || table==renderer.superellipse || table==renderer.ellipse) {
            Box rect;
            memcpy(&rect,static_cast<byte*>(shape)+8,sizeof(rect));
            float bounds[]{rect.left,rect.top,rect.width(),rect.height()},m[16];
            Footer f;
            if (snapshot(f) && matrix(canvas,m)) {
                auto role=gallery::match(f,m,bounds);
                if (gallery::aligned(m)) {
                    const Box b=gallery::screen(m,rect);
                    if (role==gallery::Other && !menu.transforming &&
                        gallery::HeaderPair::menuPass(f.home.active) && f.home.header[1].right>0) {
                        const auto now=timestamp();
                        header.incomingPhotos(canvas,f,b,now,true);
                        if (menu.tryDock(canvas,f,b,rect,now,gallery::MenuDraw::Clip)) {
                            static thread_local Path slot;
                            const auto plate=gallery::HeaderPair::surface(f);
                            if (slot.capsule(gallery::local(m,plate),plate.width()/plate.height()))
                                shape=&slot.geometry;
                            reinterpret_cast<Clip>(originalClip)(canvas,shape,operation,antialias,difference,aa);
                            return;
                        }
                        if (auto* d=menu.begin(canvas,f,b,rect,now)) {
                            static thread_local Path paths[3];
                            auto& path=paths[d->side-1];
                            static_assert(gallery::Surface::vertices>=384);
                            float xy[2*384];
                            if (path.polygon(xy,gallery::MenuContour::polygon(d->pose,m,xy))) {
                                shape=&path.geometry;
                            }
                            reinterpret_cast<Clip>(originalClip)(canvas,shape,operation,antialias,difference,aa);
                            return;
                        }
                    }
                    if (const auto side=gallery::HeaderPair::circle(f,b)) {
                        const auto now=timestamp();
                        if (!header.sibling(canvas,f,b,now)) menu.header(f,now,side);
                        header.begin(canvas,f,b,side,now,menu.coverage(f,now));
                        static thread_local Path sharedPaths[2];
                        auto& path=sharedPaths[side-1];
                        const auto plate=header.target;
                        if (menu.absorption.kind) {
                            float xy[2*384];
                            if (path.polygon(xy,gallery::MenuContour::polygon(menu.absorption,m,xy)))
                                shape=&path.geometry;
                            else header={};
                        } else if (path.capsule(gallery::local(m,plate),plate.width()/plate.height()))
                            shape=&path.geometry;
                        else header={};
                        reinterpret_cast<Clip>(originalClip)(canvas,shape,operation,antialias,difference,aa);
                        return;
                    } else if (gallery::playbackPlate(f,b) || gallery::openingPlayback(f,b) ||
                               playback.follows(f,b,rect)) {
                        static thread_local Path playerPaths[2];
                        const auto index=playback.begin(canvas,f,b,rect,timestamp());
                        auto& path=playerPaths[index];
                        if (path.capsule(rect,b.width()/b.height())) shape=&path.geometry;
                        else playback.pages[index]={};
                    } else if (gallery::viewerPlate(f,b) || viewerCandidate.geometry.follows(f,b,rect) ||
                               (gallery::earlyVideo(f) && playback.earlyEditor(canvas,f,b,timestamp()))) {
                        coveredRow={};
                        wideAnchor={};
                        if (f.glass) {
                            static thread_local Path path;
                            if (path.capsule(rect,b.width()/b.height())) shape=&path.geometry;
                        }
                        viewerCandidate.canvas=canvas;
                        viewerCandidate.clip=b;
                        viewerCandidate.localClip=rect;
                        viewerCandidate.ticket=gallery::routeTicket(f);
                        viewerCandidate.start=timestamp();
                    } else if (gallery::covered(f) || (gallery::homeActive(f) && !outgoingViewer(f))) {
                        const auto now=timestamp();
                        const auto linked=coveredRow.begin(canvas,f,b,now,&wideAnchor);
                        if (linked==gallery::Panel)
                            coveredRow.ink=returning.homeInk(f,b.height()/f.search.height(),now);
                        if (linked!=gallery::Other) role=linked;
                    }
                }
                if (role!=gallery::Other) {
                    // Popup and sibling ink can follow the bottom bar on
                    // this canvas. Keep the shared plate until the next pass.
                    auto projected=f;
                    if (coveredRow.canvas==canvas && coveredRow.pending==role)
                        coveredRow.project(projected);
                    static thread_local Path paths[2];
                    auto& path=paths[role-1];
                    const bool main=role==gallery::Panel;
                    const gallery::Surface surface(projected,main);
                    if (surface.slider || surface.smoothness>0) {
                        float xy[2*gallery::Surface::vertices];
                        surface.contour(projected,m,xy);
                        if (path.polygon(xy,gallery::Surface::vertices)) shape=&path.geometry;
                    } else if (f.lens[0]>0) {
                        const auto& b=surface.bounds;
                        if (path.capsule(gallery::local(m,b),b.width()/b.height())) shape=&path.geometry;
                    } else if (path.set(gallery::local(m,surface.bounds),main?f.panelPath:nullptr))
                        shape=&path.geometry;
                    if (shape==&path.geometry) pending[role-1]={canvas,f};
                }
            }
        }
    }
    reinterpret_cast<Clip>(originalClip)(canvas,shape,operation,antialias,difference,aa);
}

static bool suppress(void* dispatcher,void* list) {
    if (!list || !enabled.load(std::memory_order_relaxed)) return false;
    const auto ops=at<uint32_t>(list,0x40),depth=at<uint32_t>(list,0x54);
    const bool standard=ops==1 || ops==5 || ops==6;
    const bool background=header.painted && (ops==1 || ops==2) && depth==ops;
    if (!standard && (!ops || ops>8 || !depth || depth>4)) return false;
    Box b;
    memcpy(&b,static_cast<byte*>(list)+0x5c,sizeof(b));
    const bool square=b.height()>0 && fabsf(b.width()-b.height())<.08f*b.height();
    if (!standard && !square && !background) return false;
    auto* canvas=ViewerDraw::backdropCanvas(dispatcher);
    float m[16];
    if (!matrix(canvas,m) || !gallery::aligned(m)) return false;
    const auto screen=gallery::screen(m,b);
    if (background && header.newPass(canvas,screen)) {
        header={};
        menu.nextPass();
        return false;
    }
    Footer f;
    if (!snapshot(f)) return false;
    if (header.owner==canvas && gallery::HeaderPair::single(f))
        header.incomingPhotos(canvas,f,screen,timestamp(),false);
    if (ops==1 && depth==1 && (header.covered || menu.visible.side)) {
        const auto now=timestamp();
        if (header.obscuredIcon(canvas,f,screen,ops,depth,now) ||
            menu.siblingGlyph(canvas,f,screen,ops,depth,now)) return true;
    }
    if (const auto side=square ? gallery::HeaderPair::decoration(f,screen,ops,depth) : 0u) {
        const unsigned flag=side<<14;
        if (!(evidence.load()&flag) && !(evidence.fetch_or(flag)&flag)) log(side==1 ?
            "header settings background removed" : "header more background removed");
        return true;
    }
    if (!standard) return false;
    // A contracting home row can move outside the resting hit boxes
    // before the semantics update. Use only its own confirmed filters.
    auto role=(gallery::covered(f) || gallery::homeActive(f)) && coveredRow.canvas ?
        coveredRow.consume(canvas,f,screen,ops,depth,timestamp()) : 0u;
    if (!role && (f.generation || gallery::preview(f))) {
        if (viewerCandidate.delivered==gallery::routeTicket(f)) return false;
        role=gallery::artwork(f,screen,ops,depth);
        if (role==4 && selection.endpoint(canvas,f,screen,ops,depth,timestamp()) &&
            syscall(SYS_futex,&shared->home.selectionProbe,FUTEX_WAKE_BITSET,1,nullptr,nullptr,
                    gallery::selectionBit(selection.probe))>0) selection.delivered=selection.probe;
    }
    if (!role) return false;
    if (!(evidence.load()&role)) evidence.fetch_or(role);
    return true;
}
using ListPaint=void(*)(void*,void**,float);
static bool menuArtwork(void* dispatcher,void** list,float opacity) {
    if (menu.transforming || !renderer.push || !enabled.load(std::memory_order_relaxed) ||
        !gallery::HeaderPair::menuPass(__atomic_load_n(&shared->home.active,__ATOMIC_RELAXED))) return false;
    const auto ops=at<uint32_t>(*list,0x40),depth=at<uint32_t>(*list,0x54);
    const bool shadow=ops>=2 && ops<=8 && depth<=4 && depth<=ops;
    if ((!shadow && !menu.lastDraw && !menu.dock.side && !menu.absorption.kind) ||
        !ops || ops>64 || !depth || depth>32) return false;
    Box local;
    memcpy(&local,static_cast<byte*>(*list)+0x5c,sizeof(local));
    const bool kernel=shadow && local.left<0 && local.top<0;
    const auto now=timestamp();
    if (!kernel && now-menu.lastDraw>=16666667 && now-menu.dock.at>=16666667 &&
        !(menu.absorption.kind && ops==1 && depth==1)) return false;
    auto* canvas=ViewerDraw::backdropCanvas(dispatcher);
    float m[16];
    Footer f;
    if (!matrix(canvas,m) || !gallery::aligned(m) || !snapshot(f)) return false;
    // A native kernel tracks Flutter's rectangular reveal, while the
    // Glasmio contour follows the spring. Never replay a verified kernel
    // as foreground: it draws a second moving plate behind the text.
    if (kernel) return menu.shadow(canvas,f,local,m,now)!=nullptr;
    const Box ink=gallery::screen(m,local);
    if (menu.returningIcon(canvas,f,ink,ops,depth,now)) return true;
    const auto* d=menu.foreground(canvas,f,ink,ops,depth,now);
    if (!d || !d->moving) return false;
    const auto& pose=d->pose;
    const bool glyph=gallery::MenuContour::triggerInk(d->clip,ink,ops,depth);
    const bool firstIcon=glyph && menu.usesHeader(*d,canvas,f,now) &&
        !menu.absorption.kind && !(menu.base.side&d->side);
    if (glyph && !firstIcon && menu.coverage(f,now)) return true; // both icons live in the morph
    const auto from=gallery::local(m,d->clip);
    Box target=glyph && pose.source.width()>0 ? pose.source : pose.body;
    if (firstIcon) {
        const Box a=f.home.header[d->side-1];
        const float r=.5f*menu.base.clip.height();
        target={a.x()-r,a.y()-r,a.x()+r,a.y()+r};
    }
    const auto to=gallery::local(m,target);
    const auto layer=gallery::MenuContour::ink(pose,f.density);
    const float alpha=opacity*(glyph ? 1.f-layer.opacity : layer.opacity);
    if (alpha<=.001f) return true;
    const float zoom=glyph ? 1.f : gallery::MenuContour::contentZoom(pose,d->clip,ink,layer);
    if (zoom<=.001f) return true;
    // Transform the complete group together. Flutter still draws the
    // checked state, dividers, private-font arrows and native action labels.
    using Transform=void(*)(void*,float,float);
    auto shift=reinterpret_cast<Transform>(renderer.translate);
    menu.transforming=true;
    reinterpret_cast<void(*)(void*,unsigned)>(renderer.push)(dispatcher,0);
    shift(dispatcher,to.x(),to.y());
    reinterpret_cast<Transform>(renderer.scale)(dispatcher,zoom*to.width()/from.width(),zoom*to.height()/from.height());
    shift(dispatcher,-from.x(),-from.y());
    const auto paint=reinterpret_cast<ListPaint>(originalList);
    if (!glyph && layer.spread>0 && alpha<.98f && ops>=3 && depth>=2) {
        // Impeller gives us the native foreground as one display list,
        // not a texture. A short symmetric filter keeps its private font,
        // tick and arrows together. No picture survives this callback.
        const float dx=layer.spread*from.width()/(zoom*to.width()*m[0]);
        const float dy=layer.spread*from.height()/(zoom*to.height()*m[5]);
        const float pass=1.f-powf(1.f-alpha,.2f);
        const auto picture=*list;
        const float taps[][2]={{-dx,0},{dx,0},{0,-dy},{0,dy},{0,0}};
        float x=0,y=0;
        for (const auto& tap:taps) {
            shift(dispatcher,tap[0]-x,tap[1]-y);
            x=tap[0]; y=tap[1];
            paint(dispatcher,list,pass);
            if (*list!=picture) break;
        }
    } else paint(dispatcher,list,alpha);
    reinterpret_cast<void(*)(void*)>(renderer.pop)(dispatcher);
    menu.transforming=false;
    return true;
}
static void displayList(void* dispatcher,void** list,float opacity) {
    if (list && *list && menuArtwork(dispatcher,list,opacity)) return;
    if (list && *list && viewerDraw.draw(dispatcher,static_cast<byte*>(*list)+0x5c,false,[&] {
        reinterpret_cast<decltype(&displayList)>(originalList)(dispatcher,list,opacity);
    })) return;
    if (list && suppress(dispatcher,*list)) return;
    reinterpret_cast<decltype(&displayList)>(originalList)(dispatcher,list,opacity);
}
}
