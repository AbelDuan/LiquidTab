#include "gallery_renderer_contract.h"
#include "gallery_footer.h"
#include "gallery_header.h"
#include "gallery_surface.h"
#include "gallery_viewer.h"
#include <cassert>
#include <iostream>
#include <cstring>

using byte = unsigned char;
static gallery::RendererContract renderer{};
static void log(const char*) {}
template<class T> static T& at(void* p,size_t n){return *reinterpret_cast<T*>(static_cast<byte*>(p)+n);}
#include "gallery_shader.generated.h"
#include "gallery_material.h"
#include "gallery_video.h"

static void videoUnderlayTest(gallery::Footer f,gallery::Box player,gallery::Box actions) {
    using namespace gallery;
    Box src{};
    assert(!videoSource(f,player,305,664,src)); // old host, no current viewport
    f.playback.windowWidth=1220;
    f.playback.windowHeight=2656;
    video::Retry retry;
    for (int i=0;i<9;i++) {
        assert(retry.request(f,10000000LL*i)==(i<4));
        assert(!retry.request(f,10000000LL*i+1000));
    }
    retry.submitted();
    assert(retry.request(f,90000000));
    auto rebound=f; ++rebound.viewerId;
    assert(retry.request(rebound,91000000));
    rebound.frame&=~0x02000000u;
    assert(!retry.request(rebound,101000000));
    assert(videoSource(f,player,305,664,src) && src.left==18.75f && src.top==549 &&
        src.right==286.25f && src.bottom==583.25f);
    assert(videoSource(f,actions,305,664,src) && src.left==19 && src.top==602 &&
        src.right==286.25f && src.bottom==645.25f);
    // Window 13156. The player and the editor share a quarter-size
    // producer, but receive independent bounds and optical guard bands.
    f.density=3.25f; f.lens[3]=16.15f; f.diffusion[3]=8.f;
    for (const auto& bar:{actions,player}) {
        assert(videoSource(f,bar,305,664,src));
        assert(src.left*4==bar.left-68 && src.right*4==bar.right+68);
        assert(src.top*4==bar.top-68 && src.bottom*4==bar.bottom+68);
    }
    auto near=actions;
    near.bottom+=62; near.top+=62;
    assert(videoSource(f,near,305,664,src) && src.bottom==664 && src.top*4==near.top-68);
    assert(!videoSource(f,player,0,0,src) && !videoSource(f,player,664,305,src) &&
        !videoSource(f,player,720,720,src) && !videoSource(f,{-1,0,100,100},305,664,src));
    for (float dx : {-600.f,600.f}) {
        Box sliding=player;
        sliding.left+=dx; sliding.right+=dx;
        assert(videoSource(f,sliding,305,664,src));
        assert(src.left>=0 && src.right<=305 && src.right>src.left);
        auto visible=visibleVideo(f,sliding);
        assert(visible.left>=0 && visible.right<=1220 && visible.width()>sliding.height());
    }
    assert(!videoSource(f,{1300,2196,2370,2333},305,664,src));
    auto other=f;
    other.buttons[2].left-=200;
    assert(!videoSource(other,player,305,664,src));
    other=f; other.frame&=~0x02000000u;
    assert(!videoSource(other,player,305,664,src));
    other=f; other.viewerId=0;
    assert(!videoSource(other,player,305,664,src));
    // An imported frame belongs to the rendering canvas, not to the
    // decoder or the last player. Native painting retains the actual paint.
    static void *methods[6]{},*texture[]{methods},*state[14]{},*bridge[]{nullptr,nullptr,state},
        *owner[]{nullptr,bridge},*context[]{owner},*canvas[]{context};
    static int imports=0,draws=0,paint=0;
    RendererContract api{};
    api.videoImport=reinterpret_cast<uintptr_t>(+[](void* p){
        assert(p==state); ++imports; state[0]=texture; state[1]=texture; state[5]=nullptr;
    });
    api.videoSize=reinterpret_cast<uintptr_t>(+[](const void* p)->video::Extent{
        assert(p==texture); return {305,664};
    });
    api.videoDraw=reinterpret_cast<uintptr_t>(+[](void* c,const void* input,Box s,Box dst,
            const void* nativePaint,const video::Sampler* sampler,unsigned constraint){
        assert(c==canvas && input==state && state[0]==texture && nativePaint==&paint);
        assert(sampler->min==1 && sampler->mag==1 && !sampler->mip && !constraint);
        assert(dst.left==(s.left*4+68-15)/3 && dst.top==(s.top*4+68-12)/3);
        assert(dst.right==(s.right*4-68-15)/3 && dst.bottom==(s.bottom*4-68-12)/3);
        ++draws;
    });
    float matrix[]{3.f,0.f,0.f,0.f,0.f,3.f,0.f,0.f,0.f,0.f,1.f,0.f,15.f,12.f,0.f,1.f};
    auto submit=[&](Box b){return video::underlay(api,canvas,&paint,f,matrix,b);};
    assert(!submit(player) && imports==0);
    state[5]=state[12]=state;
    methods[5]=reinterpret_cast<void*>(api.videoSize);
    assert(submit(player) && submit(actions) && imports==1 && draws==2);
    bridge[2]=nullptr;
    assert(!submit(player));
    bridge[2]=state;
    methods[5]=nullptr;
    assert(!submit(actions) && draws==2);
    std::cout<<"PASS: window-space video crops, canvas ownership, native paint and shared frame\n";
}

// Exercise the installed shader parameter path with a synthetic holder. No
// Impeller calls here: the two real ELF contracts are verified separately.
static void materialTest() {
    Material mat{};
    float data[kGalleryUniformBytes / sizeof(float)]{};
    mat.uniforms = data;
    alignas(16) byte runtime[128]{}, filter[72]{}, saved[72]{};
    at<void*>(mat.holder,48) = runtime;
    at<float>(filter,16) = 206;
    at<float>(filter,20) = 44;
    std::memcpy(saved,filter,sizeof(filter));
    gallery::Footer settings{};
    settings.blur = 4; settings.refraction = -30; settings.dynamic = 1;
    settings.tilt[0] = .1f;
    auto* result = mat.apply(filter,settings,3,3);
    assert(result == mat.composite && at<float>(mat.blur,40) == 12);
    assert(data[kUniform_refractionHeight] < 66 && data[kUniform_refractionAmount] == -90);
    assert(data[kUniform_cornerRadii] == 66 && data[kUniform_tiltBias] == .1f);
    settings.blur = 0;
    assert(mat.apply(filter,settings,3,3) == runtime);
    assert(data[kUniform_refractionAmount] == -90);
    settings = {};
    assert(mat.apply(filter,settings,3,3) == runtime);
    assert(data[kUniform_materialTint+3] == 0 && data[kUniform_refractionHeight] == 0);
    settings.blur = 6;
    settings.density=3; settings.lens[0]=14.5; settings.lens[1]=29;
    assert(mat.apply(filter,settings,3,3) == mat.composite);
    assert(at<float>(mat.blur,40) == 18 && data[kUniform_tiltBias] == 0);
    assert(data[kUniform_navigationLens] == 43.5 && data[kUniform_navigationLens+1] == 87);
    assert(data[kUniform_navigationScale] == 3);
    assert(data[kUniform_continuousShape]==1 && data[kUniform_shapePoints+8]==gallery::shoulderSlope);
    assert(!memcmp(data+kUniform_shapePoints,gallery::capsuleCubic,sizeof(gallery::capsuleCubic)));
    settings.main={206,2391,785,2596};
    settings.slider={218,2399,530,2588};
    settings.lift=.8f;
    settings.press=1.03f;
    settings.lensHeight=175;
    mat.apply(filter,settings,3,3,true);
    assert(data[kUniform_tabOptics]==1.03f && data[kUniform_tabOptics+1]==189.f/175);
    assert(data[kUniform_tabLift]==.8f && data[kUniform_tabLens]==168);
    assert(data[kUniform_tabLens+1]==102.5f && data[kUniform_tabLens+2]==156);
    settings.action={812,2399,1001,2588};
    settings.main={194,2391,810,2596};
    settings.slider={467,2377,811,2610};
    settings.contact=1;
    const gallery::Surface left(settings,true),right(settings,false);
    assert(left.joined && right.joined && !right.slider);
    assert(left.bounds.right==right.bounds.left && left.bounds.top==2377);
    float identity[16]{1,0,0,0,0,1};
    constexpr int n=gallery::Surface::vertices;
    float a[2*n],b[2*n];
    left.contour(settings,identity,a);
    right.contour(settings,identity,b);
    assert(a[n-2]==b[0] && a[n-1]<2493 && std::abs(a[n-1]-b[1])<.1f);
    assert(left.field(settings,b[0],2493)<-2);
    settings.contact=0;
    assert(!gallery::Surface(settings,true).joined);
    mat.apply(filter,settings,3,3,false);
    assert(!data[kUniform_tabLift] && !data[kUniform_tabLens] && !data[kUniform_tabOptics]);
    Material viewer{};
    float vd[kGalleryUniformBytes/4]{};
    viewer.uniforms=vd;
    at<void*>(viewer.holder,48)=runtime;
    settings.tint=0x80123456; settings.light=.42f; settings.opacity=.92f;
    const gallery::Box plate{76,2408,1145,2581};
    viewer.viewer(filter,settings,identity,plate,{304,2417,506,2572},1);
    assert(!vd[kUniform_tabLift] && !vd[kUniform_contactRadius] && !vd[kUniform_tabLens]);
    assert(vd[kUniform_edge+1]==.42f && vd[kUniform_edge+2]==.92f);
    assert(vd[kUniform_materialTint]==18.f/255 && vd[kUniform_materialTint+3]==128.f/255);
    assert(vd[kUniform_actionGlow]==329 && vd[kUniform_actionGlow+3]==1);
    assert(vd[kUniform_continuousShape]==1 && vd[kUniform_viewerSurface]==1);
    assert(!memcmp(vd+kUniform_shapePoints,gallery::capsuleCubic,sizeof(gallery::capsuleCubic)));
    {
        Material menu{};
        float md[kGalleryUniformBytes/4]{};
        menu.uniforms=md;
        alignas(16) byte menuRuntime[128]{};
        at<void*>(menu.holder,48)=menuRuntime;
        auto face=settings;
        face.refraction=-15;
        gallery::MenuPaint card{};
        card.kind=1;
        card.plate={400,150,1040,800};
        card.body={400,180,1020,800};
        card.source={940,150,1040,250};
        card.rx=card.ry=102; card.smoothing=32; card.lensHeight=24;
        assert(menu.menu(filter,face,card)==menu.composite);
        assert(md[kUniform_platter]==310 && md[kUniform_platter+1]==340);
        assert(md[kUniform_neighbor]==590 && md[kUniform_neighbor+1]==50);
        assert(md[kUniform_region]==400 && md[kUniform_region+2]==640);
        assert(md[kUniform_menuRadii]==102 && md[kUniform_contactRadius]==32);
        assert(fabsf(md[kUniform_navigationLens]-hypotf(43.5f,24.f))<.001f);
        assert(fabsf(md[kUniform_navigationLens+1]-hypotf(87.f,12.f))<.001f);
        assert(md[kUniform_edge+1]==.42f && md[kUniform_edge+2]==.92f);
        assert(md[kUniform_materialTint+3]==128.f/255 && at<float>(menu.blur,40)==18);
        card.opacity=.25f; card.zoom=1.45f; card.portalBlur=6;
        menu.menu(filter,face,card);
        assert(md[kUniform_menuSource]==.75f && md[kUniform_menuSource+1]==1.45f &&
               md[kUniform_menuSource+2]==1.f && md[kUniform_menuSource+3]==6);
        auto albums=face;
        albums.home.selected=2; albums.home.header[0]={}; albums.home.header[1]={1071,204,1158,270};
        card.kind=2;
        menu.menu(filter,albums,card);
        assert(md[kUniform_menuSource+1]==-1.45f);
        card.kind=1;
        menu.menu(filter,face,card);
        assert(md[kUniform_menuSource+1]==1.45f);
        // Reuse the same material across the entire reveal and tail.
        // At no time can the inner ray fall below the configured profile.
        for (float strength : {0.f,.25f,1.f,2.f}) {
            face.lens[1]=29.f*strength;
            face.refraction=-15.f*strength;
            for (float impulse : {0.f,1.f,24.f,41.f,12.f,1.f,.011f,.009f,0.f}) {
                card.lensHeight=impulse;
                menu.menu(filter,face,card);
                auto* lens=md+kUniform_navigationLens;
                assert(lens[0]>=43.5f && lens[1]>=87.f*strength);
                if (impulse<=.011f) assert(fabsf(lens[1]-87.f*strength)<.0001f);
                assert(lens[2]==face.lens[2]*face.density && lens[3]==face.lens[3]*face.density);
                if (!strength) assert(lens[1]==0 && lens[0]==43.5f);
            }
        }
        face.lens[1]=0;
        face.refraction=0;
        card.lensHeight=24;
        menu.menu(filter,face,card);
        assert(md[kUniform_navigationLens+1]==0);
        face.lens[1]=settings.lens[1];
        face.refraction=-15;
        card.smoothing=card.lensHeight=0;
        card.body=card.plate;
        face.light=-1; face.blur=0;
        assert(menu.menu(filter,face,card)==menuRuntime);
        assert(md[kUniform_navigationLens]==43.5 && md[kUniform_navigationLens+1]==87);
        assert(md[kUniform_edge+1]==-1 && !md[kUniform_contactRadius] && !md[kUniform_tabLift]);
        assert(!md[kUniform_menuSource] && !md[kUniform_menuSource+3]);
        assert(!vd[kUniform_menuRadii] && vd[kUniform_actionGlow+3]==1);
        assert(!memcmp(filter,saved,sizeof(filter)));
        std::cout<<"PASS: Glasmio menu projection, spring lens, settings, steady lens and isolated viewer\n";
    }
    const gallery::Box playbackBar{75,2196,1145,2333};
    {
        Material playback{};
        float pd[kGalleryUniformBytes/4]{};
        alignas(16) byte playerRuntime[128]{},playerFilter[72]{};
        at<void*>(playback.holder,48)=playerRuntime;
        at<float>(playerFilter,16)=playbackBar.width();
        at<float>(playerFilter,20)=playbackBar.height();
        playback.uniforms=pd;
        auto f=settings;
        f.playback={{11,22,16,16},{1.2f,.3f,.4f,.5f},{.1f,.2f,.7f,8},0x47ffffff};
        gallery::applyPlaybackOptics(f);
        for (float tilt : {-.2f,.4f}) {
            f.tilt[0]=tilt;
            playback.viewer(playerFilter,f,identity,playbackBar,{},0);
            assert(pd[kUniform_tiltBias]==tilt && pd[kUniform_navigationLens]==11*f.density);
            assert(pd[kUniform_region+1]==playbackBar.top && pd[kUniform_region+3]==playbackBar.height());
            assert(pd[kUniform_navigationFace+3]==.5f && pd[kUniform_navigationFill+2]==.7f);
            assert(pd[kUniform_materialTint+3]==71.f/255 && !pd[kUniform_actionGlow+3]);
            assert(!pd[kUniform_tabLift] && !pd[kUniform_tabLens] && pd[kUniform_continuousShape]==1);
            assert(!memcmp(pd+kUniform_shapePoints,gallery::capsuleCubic,sizeof(gallery::capsuleCubic)));
            assert(vd[kUniform_region+1]==plate.top && vd[kUniform_actionGlow+3]==1 &&
                vd[kUniform_tiltBias]==settings.tilt[0] && vd[kUniform_navigationLens]==14.5f*settings.density);
        }
        auto live=f;
        live.frame=0x92000024; live.viewerId=8; live.glass=1; live.generation=0;
        live.blur=0;
        float videoMatrix[16]{3,0,0,0,0,3};
        // No decoder buffer: keep the lens and edge over the local canvas.
        assert(playback.viewer(playerFilter,live,videoMatrix,playbackBar,{},0)==playerRuntime);
        assert(!pd[kUniform_safeSampleBounds] && pd[kUniform_navigationLens]==11*live.density);
        assert(pd[kUniform_edge+1]==live.light && pd[kUniform_edge+2]==live.opacity);
        live.playback.windowWidth=1220; live.playback.windowHeight=2656;
        assert(playback.viewer(playerFilter,live,videoMatrix,playbackBar,{},0)==playerRuntime);
        assert(pd[kUniform_safeSampleBounds]<0 && pd[kUniform_safeSampleBounds+2]>playbackBar.width());
        const auto crop=gallery::videoCapture(live,playbackBar);
        const auto* projection=pd+kUniform_videoMap;
        for (float y : {-40.f,-10.f,0.f,17.f,60.f,150.f,187.f}) {
            float packed=y*projection[1]+projection[3];
            float screen=crop.top+packed*crop.height()/playbackBar.height();
            assert(packed>0 && packed<playbackBar.height());
            assert(fabsf(screen-playbackBar.top-y)<.001f);
        }
        assert(at<float>(playback.blur,40)==0 && pd[kUniform_navigationFill+3]==24.f);
        for (float dx:{-430.f,430.f}) {
            auto sliding=playbackBar;
            sliding.left+=dx; sliding.right+=dx;
            playback.viewer(playerFilter,live,videoMatrix,sliding,{},0);
            const auto clipped=gallery::visibleVideo(live,sliding);
            const auto source=gallery::videoCapture(live,sliding);
            for(float x:{clipped.left,clipped.x(),clipped.right}) {
                float dest=(x-sliding.left)*projection[0]+projection[2]+sliding.left;
                float restored=source.left+(dest-clipped.left)*source.width()/clipped.width();
                assert(fabsf(x-restored)<.001f);
            }
            playback.viewer(playerFilter,live,videoMatrix,sliding,{},0,true);
            assert(projection[0]==1 && projection[1]==1 && !projection[2] && !projection[3]);
            assert(!pd[kUniform_safeSampleBounds] && !pd[kUniform_safeSampleBounds+2]);
            assert(pd[kUniform_region]==sliding.left && pd[kUniform_continuousShape]==1);
        }
        live.blur=5;
        assert(playback.viewer(playerFilter,live,videoMatrix,playbackBar,{},0)==playback.composite);
        float sigma=at<float>(playback.blur,40)/projection[0], fill=pd[kUniform_navigationFill+3];
        assert(std::abs(at<float>(playback.blur,44)/projection[1]-15)<.001f);
        assert(std::abs(sigma-15)<.001f && std::abs(sigma*sigma+fill*fill-24.f*24.f)<.001f);
        live.frame&=~0x02000000u;
        playback.viewer(playerFilter,live,videoMatrix,plate,{},0);
        assert(!pd[kUniform_safeSampleBounds] && !pd[kUniform_safeSampleBounds+2] && !pd[kUniform_videoMap]);
        assert(!pd[kUniform_actionGlow+3] && pd[kUniform_continuousShape]==1);
        std::cout<<"PASS: independent player and action shader uniforms, G2, pose and press isolation\n";
    }
    constexpr int vertices=gallery::capsuleVertices;
    float xy[2*vertices];
    assert(gallery::capsuleContour(plate,xy)==vertices);
    assert(xy[0]==plate.left && xy[1]==plate.y());
    constexpr int shoulder=2*gallery::quarterSteps;
    assert(fabsf(xy[shoulder]-plate.left-.6982494125f*plate.height())<.001f && xy[shoulder+1]==plate.top);
    assert(xy[vertices]==plate.right && xy[vertices+1]==plate.y());
    float worst=0;
    for (gallery::Box box : {gallery::Box{0,0,189,189},{0,0,189.189f,189},
                            {0,0,245.7f,189},{0,0,555,189},plate,playbackBar}) {
        const int size=gallery::capsuleContour(box,xy);
        assert(size==vertices || size==vertices-2);
        for (int i=0;i<size;i++) {
            int j=(i+size/2)%size;
            float x=xy[2*i],y=xy[2*i+1],xx=xy[(2*i+2)%(2*size)],yy=xy[(2*i+3)%(2*size)];
            assert(fabsf(x+xy[2*j]-2*box.x())<.001f);
            assert(fabsf(y+xy[2*j+1]-2*box.y())<.001f);
            assert(x!=xx || y!=yy);
            // Project the difference from the animated curve onto the chord normal.
            float span=gallery::Surface::span(box,.5f*(x+xx));
            float error=fabsf(fabsf(.5f*(y+yy)-box.y())-span)*fabsf(x-xx)/hypotf(x-xx,y-yy);
            assert(error<.10f);
            worst=fmaxf(worst,error);
        }
    }
    std::cout<<"G2 clip midpoint max projected deviation: "<<worst<<" px\n";
    assert(vd[kUniform_platter+2]==plate.width()*.5f && vd[kUniform_region]==plate.left);
    assert(!data[kUniform_actionGlow+3] && data[kUniform_edge+1]<0 && !data[kUniform_materialTint+3]);
    viewer.viewer(filter,settings,identity,plate,{},0);
    assert(!vd[kUniform_actionGlow+3] && settings.lift>0);
    settings.lift=0;
    mat.apply(filter,settings,3,3,true);
    assert(!data[kUniform_tabLift]);
    assert(at<float>(runtime,16) == 0 && !std::memcmp(saved,filter,sizeof(filter)));
    assert(!std::memcmp(saved+8,mat.composite+8,32));
    auto under=settings;
    under.frame=0x80000024;
    under.generation=0;
    under.main={218,2399,773,2588};
    under.action={812,2399,1001,2588};
    under.icons={1,0xff0a84ff,78,13};
    gallery::CoveredRow projected{};
    projected.ticket=under.frame; projected.pid=under.pid;
    projected.scale=.75f; projected.cx=610; projected.cy=2493.5f;
    projected.project(under);
    assert(under.main.left==316 && under.main.y()==2493.5f);
    assert(under.action.x()==610+.75f*(906.5f-610));
    assert(under.icons.size==58.5f && under.icons.inset==9.75f);
    mat.apply(filter,under,3,3,true);
    mat.homeArtwork(under,gallery::Panel);
    assert(data[kUniform_homeGlyph]==1 && data[kUniform_homeGlyph+1]==58.5f/24);
    assert(data[kUniform_homeAccent]==10.f/255 && data[kUniform_homeAccent+2]==1);
    assert(data[kUniform_materialTint+3]==128.f/255 && data[kUniform_edge+1]==.42f);
    under.icons.selected=2;
    mat.homeArtwork(under,gallery::Panel);
    assert(data[kUniform_homeGlyph]==2);
    mat.homeArtwork(under,gallery::Search,.4f);
    assert(data[kUniform_homeGlyph]==3 && data[kUniform_homeAccent+3]==.4f);
    mat.homeArtwork(under,gallery::Panel);
    assert(data[kUniform_homeAccent+3]==1.f);
    viewer.viewer(filter,under,identity,plate,{},0);
    assert(!vd[kUniform_homeGlyph] && vd[kUniform_viewerSurface]==1);
    mat.apply(filter,settings,3,3,true);
    mat.homeArtwork(settings,gallery::Panel);
    assert(!data[kUniform_homeGlyph] && data[kUniform_edge+1]<0 && !data[kUniform_materialTint+3]);
    std::cout<<"PASS: covered home glyphs with plate transform, selection, no viewer or active copy\n";
    // 100% transparency still allows diffusion and dark luminance roll-off.
    settings.blur = 0;
    settings.response[0] = 1; settings.response[2] = 1; settings.response[3] = .4f;
    settings.diffusion[0] = .9f; settings.diffusion[2] = .875f; settings.diffusion[3] = 8;
    assert(mat.apply(filter,settings,3,3) == runtime);
    assert(!std::memcmp(data+kUniform_navigationFace,settings.response,16));
    assert(!std::memcmp(data+kUniform_navigationFill,settings.diffusion,12));
    assert(data[kUniform_navigationFill+3]==24);
    settings.blur=4;
    assert(mat.apply(filter,settings,3,3) == mat.composite);
    assert(std::abs(data[kUniform_navigationFill+3]-std::sqrt(432.f))<.0001f);
    settings={};
    mat.apply(filter,settings,3,3);
    for(int i=0;i<4;++i){
        assert(data[kUniform_navigationFace+i]==0 && data[kUniform_navigationFill+i]==0);
        assert(data[kUniform_navigationLens+i]==0);
    }
}

// A similarly named frame callback is not evidence of object ownership.
// Missing/ambiguous symbols, a wrong receiver and a truncated lifetime
// contract must disable the pair without retaining a previous binding.
static void schedulerTest(const char* file) {
    using namespace gallery;
    std::string reason;
    std::vector<unsigned char> bytes;
    home_dock_app::ImageFile image;
    home_engine::Elf elf;
    assert(image.load(file,bytes,reason) && elf.open(bytes));
    std::unordered_map<std::string,home_engine::Definition> defs;
    home_engine::engine_metadata(elf,{animatorDestroy,engineDestroy,engineDelete,engineSchedule,animatorRequest},defs);
    RendererContract contract{};
    std::unordered_set<std::string> names(std::begin(viewerApi),std::end(viewerApi));
    names.insert(viewerText); names.insert(viewerImage);
    names.insert(canvasSave);
    names.insert(canvasRestore);
    names.insert({signatures[0],videoImport,videoDraw,videoSize});
    std::unordered_map<std::string,home_engine::Definition> viewer;
    home_engine::engine_metadata(elf,names,viewer);
    for (auto name:{signatures[0],videoImport,videoDraw,videoSize,viewerImage}) {
        resolveVideo(elf,0,viewer,contract);
        assert(contract.videoImport && contract.videoSize && contract.videoDraw);
        auto changed=viewer;
        changed["renamed"]=changed.at(name); changed.erase(name);
        resolveVideo(elf,0,changed,contract);
        assert(!contract.videoImport && !contract.videoSize && !contract.videoDraw);
        changed[name]=viewer.at(canvasRestore);
        resolveVideo(elf,0,changed,contract);
        assert(!contract.videoImport && !contract.videoSize && !contract.videoDraw);
    }
    std::cout<<"PASS: Gallery window PassBlur GPU texture ownership, shape, draw and rebinding\n";
    contract.save=viewer.at(canvasSave).address;
    contract.restore=viewer.at(canvasRestore).address;
    for (auto key:{viewerText,viewerImage}) {
        resolveViewer(elf,0,viewer,contract);
        assert(contract.drawText && contract.drawImageRect);
        auto missing=viewer;
        missing.erase(key);
        resolveViewer(elf,0,missing,contract);
        assert(contract.dispatchPointer && contract.scale);
        assert(!contract.drawText != !contract.drawImageRect);
    }
    for (auto key:viewerApi) {
        resolveViewer(elf,0,viewer,contract);
        assert(contract.dispatchPointer && contract.scale);
        auto changed=viewer;
        changed["unrelated"]=changed.at(key);
        changed.erase(key);
        resolveViewer(elf,0,changed,contract);
        bool opticalOnly=key==viewerApi[4] || key==viewerApi[5] || key==viewerApi[6] || key==viewerApi[7];
        assert(bool(contract.dispatchPointer)==opticalOnly && !contract.push);
        changed[key]=viewer.at(viewerApi[key==viewerApi[1]?0:1]);
        resolveViewer(elf,0,changed,contract);
        assert(bool(contract.dispatchPointer)==opticalOnly && !contract.scale);
    }
    for (const auto* key:{animatorDestroy,engineDestroy,engineDelete,engineSchedule,animatorRequest}) {
        resolveFrameScheduler(elf,0,defs,contract);
        assert(contract.requestFrame && contract.destroyAnimator);
        auto bad=defs;
        bad["renamed"]=bad.at(key);
        bad.erase(key);
        resolveFrameScheduler(elf,0,bad,contract);
        assert(!contract.requestFrame && !contract.destroyAnimator);
        bad[key]=defs.at(key);
        bad[key].size=8;
        resolveFrameScheduler(elf,0,bad,contract);
        assert(!contract.requestFrame && !contract.destroyAnimator);
    }
    defs[animatorDestroy]=defs.at(engineDestroy);
    resolveFrameScheduler(elf,0,defs,contract);
    assert(!contract.requestFrame && !contract.destroyAnimator);
}

int main(int argc, char** argv) {
    using namespace gallery;
    RendererContract engine{};
    for (int i = 1; i < argc; ++i) {
        std::string reason;
        if (!discoverRenderer(argv[i], 0, engine, reason)) {
            std::cerr << argv[i] << ": " << reason << "\n";
            return 1;
        }
        std::cout << "SaveLayer " << std::hex << engine.saveLayer << " Compose " << engine.compose
            << " Path " << engine.pathTable << " Clip " << engine.clip << " List " << engine.drawList
            << " Ellipse " << engine.ellipse << "\n";
        assert(engine.pathTable && engine.clip && engine.drawList && engine.ellipse);
        assert(engine.requestFrame && engine.destroyAnimator && engine.requestFrame!=engine.destroyAnimator);
        assert(engine.dispatchPointer && engine.push && engine.pop && engine.translate && engine.scale);
        assert(engine.drawText && engine.drawImageRect);
        std::vector<unsigned char> source;
        home_dock_app::ImageFile image;
        home_engine::Elf elf;
        assert(image.load(argv[i],source,reason) && elf.open(source));
        if (metadata::source(elf)) {
            FILE* tmp=tmpfile();
            assert(tmp && metadata::prepare(tmp,elf));
            std::unordered_set<std::string> needed{animatorRequest,animatorDestroy};
            std::unordered_map<std::string,home_engine::Definition> defs;
            rewind(tmp);
            assert(metadata::read(tmp,elf,needed,defs) && defs.size()==2);
            rewind(tmp);
            RendererContract warm{};
            assert(discoverRenderer(argv[i],0,warm,reason,tmp));
            assert(!memcmp(&engine,&warm,sizeof(engine)));
            for (long offset:{long(sizeof(metadata::Record)),ftell(tmp)-1}) {
                fseek(tmp,offset,SEEK_SET);
                int old=fgetc(tmp);
                fseek(tmp,offset,SEEK_SET); fputc(old^1,tmp); rewind(tmp);
                defs.clear();
                assert(!metadata::read(tmp,elf,needed,defs) && defs.empty());
                rewind(tmp);
                assert(discoverRenderer(argv[i],0,warm,reason,tmp));
                assert(!memcmp(&engine,&warm,sizeof(engine)));
                fseek(tmp,offset,SEEK_SET); fputc(old,tmp);
            }
            fclose(tmp);
            std::cout<<"PASS: identical cold/warm renderer and fallback on changed or damaged data\n";
        }
        schedulerTest(argv[i]);
    }
    Footer portrait{1, 1, 1, {247,2417,762,2572}, {809,2408,983,2581}};
    Footer landscape{1, 1, 1, {84,1018,705,1136}, {2445,1009,2581,1145}};
    float m[16]{3.10625f,0,0,0,0,3.10625f,0,0,0,0,1,0,237.25f,2407.5f,0,1};
    float r[4]{0,0,172,56};
    portrait.generation=landscape.generation=1;
    {
        auto home=portrait;
        home.glass=home.home.active=1;
        home.home.header[0]={891,186,1015,288};
        home.home.header[1]={1071,204,1158,270};
        Box circles[]={{884.5f,168.5f,1021.5f,305.5f},{1046,168.5f,1183,305.5f}};
        // Chrome arrives before the pair, on a different canvas, or
        // after the backdrop group. No clip history is needed.
        Box moreRim{747.85f,-129.56f,1480.93f,603.51f};
        assert(HeaderPair::decoration(home,moreRim,4,2)==2);
        // A fixed shadow spread passed recordings of the older build
        // but missed both live plates. Vary padding without moving ink.
        for (unsigned side : {1u,2u}) {
            const auto& anchor=home.home.header[side-1];
            float x=anchor.x(), y=anchor.y();
            for (float r : {180.f,235.f,300.f,410.f,475.f}) {
                Box shade{x-r,y-r,x+r,y+r};
                assert(HeaderPair::decoration(home,shade,4,2)==side);
                assert(!HeaderPair::decoration(home,{x-r,y-r,x+r,y+r*.5f},4,2));
                assert(!HeaderPair::decoration(home,{x-r+40,y-r,x+r+40,y+r},4,2));
                assert(!HeaderPair::decoration(home,shade,11,8));
            }
            assert(!HeaderPair::decoration(home,{x-6,y-31,x+6,y+31},1,1));
            assert(!HeaderPair::decoration(home,{x-34,y-33,x+34,y+33},1,1));
        }
        auto off=home;
        off.glass=0;
        assert(!HeaderPair::decoration(off,moreRim,4,2));
        off=home;
        off.home.active=0;
        assert(!HeaderPair::decoration(off,moreRim,4,2));
        off=home;
        off.home.header[1]=off.home.header[0];
        assert(!HeaderPair::decoration(off,moreRim,4,2));
        assert(HeaderPair::decoration(home,{586,-130,1320,604},4,2)==1);
        assert(!HeaderPair::decoration(home,{1108,206,1121,268},1,1));
        assert(!HeaderPair::decoration(home,moreRim,11,8));
        assert(HeaderPair::decoration(home,circles[0],4,2)==1);
        assert(HeaderPair::decoration(home,{1049,171,1180,302},1,1)==2);
        assert(!HeaderPair::decoration(home,{919,204,987,269},1,1));
        assert(!HeaderPair::decoration(home,{920,37,1309,437},4,2));
        assert(!HeaderPair::decoration(home,{510,2110,1283,2882},4,2));
        for (unsigned first : {1u,2u}) {
            HeaderPair row{};
            const auto a=circles[first-1],b=circles[2-first];
            assert(HeaderPair::circle(home,a)==first && HeaderPair::circle(home,b)==3-first);
            assert(row.begin(&row,home,a,first,0));
            assert(row.target.left==884.5f && row.target.right==1183 && row.target.height()==137);
            assert(!row.confirm(&home,home,a,1) && !row.confirm(&row,home,b,1));
            assert(row.confirm(&row,home,a,1)==first && row.painted==first);
            assert(row.sibling(&row,home,b,2) && !row.sibling(&row,home,a,2));
            assert(!row.sibling(&home,home,b,2) && !row.sibling(&row,home,b,100000000));
            assert(!row.begin(&row,home,b,3-first,2));
            assert(row.reuse(&row,home,b,3) && row.painted==3);
            assert(!row.confirm(&row,home,b,3));
            const Box inset{b.left+3,b.top+3,b.right-3,b.bottom-3};
            assert(!row.begin(&row,home,inset,3-first,3));
            assert(row.reuse(&row,home,inset,3) && row.painted==3);
            for (auto x : {859.67f,1021.20f}) {
                float transform[16]{3.10625f,0,0,0,0,3.10625f,0,0,0,0,1,0,x,168.64f,0,1};
                auto contour=screen(transform,local(transform,row.target));
                assert(fabsf(contour.left-884.5f)<.01f && fabsf(contour.right-1183)<.01f);
            }
            assert(!row.confirm(&row,home,b,4));
            assert(row.newPass(&row,{0,0,1220,386}));
            row={}; // toolbar begins the next pass
            assert(row.begin(&row,home,a,first,5));
            assert(!row.confirm(&row,home,a,9000000));
            home.generation++;
            assert(!row.confirm(&row,home,a,6));
        }
        home.viewerId=1;
        assert(!HeaderPair::decoration(home,moreRim,4,2));
        assert(!HeaderPair::circle(home,circles[0]));
        home.viewerId=0;
        home.home.header[1]={};
        assert(!HeaderPair::decoration(home,moreRim,4,2));
        assert(!HeaderPair::circle(home,circles[0]));
    }
    assert(match(portrait,m,r) == Panel && match(landscape,m,r) == Other);
    portrait.generation=1;
    portrait.slots[0]={247,2417,520,2572};
    portrait.slots[1]={489,2417,762,2572};
    landscape.slots[0]={84,1018,410,1136};
    landscape.slots[1]={379,1018,705,1136};
    assert(artwork(portrait,portrait.slots[0],5,1)==4);
    assert(artwork(portrait,portrait.slots[1],6,2)==4);
    assert(!artwork(portrait,portrait.slots[1],6,1));
    assert(artwork(portrait,screen(m,{33,7.4f,61,35.4f}),1,1)==16);
    assert(artwork(portrait,{349,2520,417,2558},1,1)==64);
    assert(artwork(portrait,{862,2460,930,2530},1,1)==8);
    const Box moving{369,2417,642,2572};
    assert(artwork(portrait,moving,5,1)==4);
    {
        auto f=portrait; f.home.active=1; f.home.selectionProbe=3;
        SelectionDraw watch{};
        watch.panel(&f,f,1000);
        assert(watch.endpoint(&f,f,f.slots[1],6,2,2000));
        assert(!watch.endpoint(&f,f,f.slots[0],5,1,2000));
        auto halfway=f.slots[1]; halfway.left-=100; halfway.right-=100;
        assert(!watch.endpoint(&f,f,halfway,6,2,2000));
        assert(!watch.endpoint(&portrait,f,f.slots[1],6,2,2000));
        assert(!watch.endpoint(&f,f,f.slots[1],6,2,8100000));
        f.home.menuKind=1;
        assert(!watch.endpoint(&f,f,f.slots[1],6,2,2000));
        f.home.menuKind=0;
        f.home.selectionProbe=5;
        assert(!watch.endpoint(&f,f,f.slots[1],6,2,2000));
        watch.panel(&f,f,2000);
        watch.delivered=5;
        assert(!watch.endpoint(&f,f,f.slots[1],6,2,2001));
        assert(selectionBit(0)!=selectionBit(1) && selectionBit(2)!=selectionBit(5));
    }
    Footer hidden=portrait;
    hidden.generation=0;
    assert(!artwork(hidden,moving,5,1) && match(hidden,m,r)==Other);
    assert(!covered(hidden));
    hidden.frame=0x80000003;
    assert(redrawCovered(hidden,0,hidden.frame-1));
    assert(!redrawCovered(hidden,0,hidden.frame));
    auto missingPair=hidden;
    missingPair.search={};
    assert(!redrawCovered(missingPair,0,0));
    assert(!redrawCovered(portrait,0,0));
    std::cout<<"PASS: single repaint after task resume with hidden viewer actions\n";
    assert(covered(hidden) && match(hidden,m,r)==Other && !artwork(hidden,moving,5,1));
    ReturnMotion motion;
    assert(!motion.home(hidden,1,16000000));
    auto pinch=hidden;
    pinch.frame|=0x10000000u;
    ReturnMotion pop;
    assert(!pop.home(hidden,1,24000000));
    assert(!pop.home(pinch,1,32000000));
    assert(!pop.home(pinch,.78f,45000000)); // entry is shrinking
    assert(!pop.home(pinch,1,3000000000LL)); // held with no toolbar
    assert(pop.home(pinch,1,3010000000LL));
    pop.viewer(3012000000LL); // cancellation cuts off the old pair
    assert(!pop.home(pinch,1,3020000000LL));
    assert(!pop.home(pinch,1,3030000000LL));
    assert(pop.home(pinch,1,3040000000LL));
    motion.viewer(20000000);
    assert(!motion.home(hidden,1,34000000));
    assert(!motion.home(hidden,.85f,55000000));
    assert(!motion.home(hidden,.7f,71000000));
    assert(motion.home(hidden,.84f,87000000));
    motion.viewer(95000000);
    assert(!motion.home(hidden,.89f,125000000));
    assert(motion.home(hidden,1,141000000));
    assert(!motion.home(portrait,1,150000000));
    motion.viewer(155000000);
    assert(!motion.home(hidden,1,200000000));
    motion.viewer(203000000);
    assert(!motion.home(hidden,1,240000000));
    assert(motion.home(hidden,1,250000000));
    auto shown=hidden;
    shown.frame|=0x40000000;
    assert(preview(shown) && !motion.home(shown,1,167000000));
    assert(match(shown,m,r)==Panel && artwork(shown,moving,5,1)==4);
    assert(artwork(shown,{862,2460,930,2530},1,1)==8);
    assert(!artwork(hidden,{862,2460,930,2530},1,1));
    ReturnMotion lifted;
    assert(!lifted.home(hidden,1,50000000,true));
    lifted.viewer(60000000);
    assert(!lifted.home(hidden,.7f,61000000,true));
    assert(lifted.home(hidden,1,62000000,true));
    assert(!lifted.home(shown,1,63000000,true));
    assert(!lifted.home(portrait,1,64000000,true));
    ReturnMotion stationary;
    stationary.viewer(100000000);
    assert(!stationary.home(hidden,1,110000000));
    assert(!stationary.verify(hidden,1,110000000));
    stationary.viewer(112000000);
    assert(!stationary.home(hidden,1,300000000));
    assert(stationary.verify(hidden,1,300000000));
    assert(!stationary.verify(hidden,1,300000000));
    assert(stationary.home(hidden,1,310000000));
    assert(!stationary.verify(shown,1,310000000));
    ReturnMotion ink;
    assert(ink.homeInk(pinch,.85f,10000000)==1);
    ink.viewer(12000000,pinch.frame);
    assert(ink.homeInk(pinch,.90f,23000000)==0);
    assert(fabsf(ink.homeInk(pinch,.97f,23000000)-.5f)<.001f);
    assert(ink.homeInk(pinch,1.f,23000000)==1);
    assert(ink.homeInk(hidden,.90f,23000000)==1);
    assert(ink.homeInk(pinch,.90f,38000000)==1);
    for (int i=0;i<5;i++) assert(ink.finishInk(pinch,.3f));
    assert(!ink.finishInk(pinch,.3f) && ink.homeInk(pinch,.90f,23000000)==1);
    ink.viewer(40000000);
    assert(ink.homeInk(pinch,.90f,41000000)==1);
    std::cout<<"PASS: artwork follows a paired viewer only, never dims an idle held preview or album\n";
    assert(routeTicket(shown)!=routeTicket(hidden));
    assert(routeBit(routeTicket(shown))!=routeBit(routeTicket(hidden)));
    assert(routeBit(routeTicket(hidden))!=routeBit(routeTicket(portrait)));
    CoveredRow coveredRow;
    auto scale=[](Box b) -> Box {
        return {610+(b.left-610)*.8f,2494+(b.top-2494)*.8f,
                610+(b.right-610)*.8f,2494+(b.bottom-2494)*.8f};
    };
    Box row=scale({237,2407,772,2581}), action=scale(hidden.search);
    Box label=scale({349,2520,417,2558}), search=scale({862,2460,930,2530});
    pinch.sequence=4;
    CoveredRow transition;
    const Box full{237,2408,772,2581};
    // Recording 22:19, album entry: linked group shrinks to ~80% before
    // the tab tree disappears. Reject an isolated FAB and a changed ticket.
    auto albums=portrait;
    albums.home.active=1;
    CoveredRow entry;
    assert(entry.begin(&m,portrait,row,100)==Other);
    assert(entry.begin(&m,albums,full,100)==Other);
    assert(entry.begin(&m,albums,action,100)==Other);
    assert(entry.begin(&m,albums,row,100)==Panel);
    entry.confirm(&m,albums,row,110);
    assert(entry.consume(&m,albums,label,1,1,120)==64);
    assert(entry.begin(&m,albums,{1000,2408,1173,2581},130)==Other);
    assert(entry.begin(&m,albums,action,140)==Search);
    entry.confirm(&m,albums,action,150);
    assert(entry.confirmed==Search && entry.consume(&m,albums,search,1,1,160)==8);
    ++albums.generation;
    assert(!entry.current(&m,albums,170));
    albums.lift=.5f;
    assert(entry.begin(&m,albums,row,180)==Other);
    auto albumReturn=hidden;
    albumReturn.icons={2,0xff0a84ff,78,13};
    ReturnMotion albumMotion;
    assert(!albumMotion.home(albumReturn,.74f,10000000));
    assert(!albumMotion.home(albumReturn,.88f,26000000));
    assert(!albumMotion.home(albumReturn,1.f,42000000));
    assert(albumMotion.verify(albumReturn,1.f,42000000));
    assert(albumMotion.home(albumReturn,1.f,58000000));
    std::cout<<"PASS: contracted album artwork, independent Add button, return without viewer strip\n";
    {
        // 19:57:03.695, window 14147. Both the custom album and the
        // Video collection move the baseline, not just the tab widths.
        auto a=portrait;
        a.sequence=2;
        a.glass=a.home.active=1;
        a.lens[0]=1;
        a.home.selected=2;
        a.home.width=1220; a.home.height=2656;
        a.main={218,2399,773,2588}; a.action={812,2399,1001,2588};
        for (float baseline : {2482.f,2470.f,2456.f,2442.f,2401.f,2380.f}) {
            float factor=(baseline-1328.f)/(2494.5f-1328.f);
            auto zoom=[&](Box b)->Box {
                return {610+(b.left-610)*factor,1328+(b.top-1328)*factor,
                        610+(b.right-610)*factor,1328+(b.bottom-1328)*factor};
            };
            // Native clip is 172 x 56 dp, with outward rounding in the
            // three semantic boxes, so the height ratio alone would miss.
            Box p=zoom({237.25f,2407.525f,771.525f,2581.475f});
            Box s=zoom({809,2407.525f,982.95f,2581.475f});
            for (int coveredFrame=0;coveredFrame<=1;coveredFrame++) {
                auto f=a;
                if (coveredFrame) {
                    f.generation=0; f.frame=0x88000010;
                    f.home.active=0; f.icons={2,0xff0a84ff,78,13};
                }
                CoveredRow group;
                assert(group.begin(&m,f,s,1)==Other);
                assert(group.begin(&m,f,p,2)==Panel && group.pageZoom);
                assert(group.begin(&m,f,s,3)==Other);
                group.confirm(&m,f,p,4);
                assert(group.consume(&m,f,zoom({349,2520,417,2558}),1,1,5)==64);
                assert(group.begin(&m,f,{1000,2408,1173,2581},6)==Other);
                assert(group.begin(&a,f,s,7)==Other);
                auto mismatch=s; mismatch.top+=9; mismatch.bottom+=9;
                assert(group.begin(&m,f,mismatch,8)==Other);
                assert(group.begin(&m,f,s,9)==Search);
                group.confirm(&m,f,s,10);
                assert(group.confirmed==Search && group.consume(&m,f,zoom({862,2460,930,2530}),1,1,11)==8);
                auto stale=f; ++stale.pid;
                group.project(stale); assert(stale.main.left==a.main.left);
                group.project(f);
                assert(fabsf(f.action.y()-zoom(a.action).y())<.01f);
                assert(fabsf(f.main.left-zoom(a.main).left)<1.5f);
                if (coveredFrame) assert(fabsf(f.icons.size-78*factor)<.25f);
                else assert(!f.slider.right && !f.slider.bottom);
            }
            for (int i=0;i<7;i++) {
                auto bad=a;
                if (i==0) bad.home.width=0;
                if (i==1) bad.home.selected=1;
                if (i==2) bad.viewerId=2;
                if (i==3) bad.home.active=0;
                if (i==4) bad.lift=.5f;
                if (i==5) bad.contact=.2f;
                if (i==6) bad.search.left+=20;
                CoveredRow rejected;
                assert(rejected.begin(&m,bad,p,1)==Other);
            }
        }
        // Rounded rim samples in the recording at 1.678, 1.694, 1.709 s.
        // The first two plates shrink slightly ahead of the page itself.
        for (const auto& observed : {Box{244,2397,767,2567},Box{248,2386,765,2554},Box{251,2373,764,2539}}) {
            CoveredRow sampled;
            auto d=observed.height();
            float x=observed.left==244 ? 892.5f : observed.left==248 ? 888.5f : 885.5f;
            Box button{x-d*.5f,observed.top,x+d*.5f,observed.bottom};
            assert(sampled.begin(&m,a,observed,42)==Panel && sampled.pageZoom);
            sampled.confirm(&m,a,observed,43);
            assert(sampled.begin(&m,a,button,44)==Search);
            sampled.confirm(&m,a,button,45);
            assert(sampled.confirmed==Search);
        }
        CoveredRow unrelated;
        assert(unrelated.begin(&m,a,{237,2348,772,2521},1)==Other);
        std::cout<<"PASS: 14147 window-centred album push/pop, linked Search, no active drag or detached owner\n";

        // 15:19:55.365, frames 346–356 and 459–474. Memories slides
        // the entire page at constant width and baseline. Near the end
        // even the unshifted Search falls inside homePlate's tolerance.
        auto shift=[](Box b,float dx)->Box {
            return {b.left+dx,b.top,b.right+dx,b.bottom};
        };
        for (bool hiddenChild : {false,true}) {
            auto f=a;
            if (hiddenChild) {
                f.generation=0; f.frame=0x88000010;
                f.home.active=0; f.icons={2,0xff0a84ff,78,13};
            }
            CoveredRow slide;
            int64_t at=0;
            // The two label edges and magnifier in 346/347 and 463–473
            // were independently aligned against stationary frame 700.
            // Exercise the larger travel and sub-tolerance tail as well.
            for (float dx : {-9.f,-57.f,-142.f,-192.f,-229.f,-264.f,
                             -176.f,-104.f,-95.f,-78.f,-64.f,-52.f,-42.f,
                             -34.f,-27.f,-22.f,-17.f,-14.f,-8.f,-4.f}) {
                at+=16000000;
                Box p=shift(full,dx), s=shift(f.search,dx==-57.f ? -58.f : dx);
                if (dx==-9.f || dx==-57.f) {
                    p.top-=1; p.bottom-=1; s.top-=2; s.bottom-=2;
                }
                const Box title=shift({349,2520,417,2558},dx);
                const Box glyph=shift({862,2460,930,2530},dx);
                assert(slide.begin(&m,f,s,at)==Other);
                assert(slide.begin(&m,f,p,at+1)==Panel && slide.pageMoving());
                assert(!slide.pageZoom && slide.scale==1.f && slide.pageX==dx);
                assert(!slide.consume(&m,f,title,1,1,at+2));
                assert(slide.begin(&m,f,s,at+3)==Other);
                slide.confirm(&m,f,p,at+4);
                assert(slide.consume(&m,f,title,1,1,at+5)==64);
                assert(slide.consume(&m,f,shift(f.slots[1],dx),6,2,at+6)==4);
                assert(slide.begin(&m,f,f.search,at+7)==Other);
                assert(slide.begin(&a,f,s,at+8)==Other);
                assert(slide.begin(&m,f,shift(s,-9),at+9)==Other);
                assert(slide.begin(&m,f,s,at+10)==Search);
                assert(!slide.consume(&m,f,glyph,1,1,at+11));
                slide.confirm(&m,f,s,at+12);
                assert(slide.confirmed==Search && slide.pageMoving());
                assert(slide.consume(&m,f,glyph,1,1,at+13)==8);
                auto moved=f;
                slide.project(moved);
                assert(CoveredRow::same(moved.main,shift(f.main,dx)));
                assert(CoveredRow::same(moved.action,shift(f.action,dx)));
                assert(CoveredRow::same(moved.panel,f.panel) && CoveredRow::same(moved.search,f.search));
                if (hiddenChild) assert(moved.icons.size==78 && moved.icons.inset==13);
                else assert(CoveredRow::same(moved.slider,f.slider));
                auto stale=f;
                if (hiddenChild) ++stale.frame; else ++stale.generation;
                slide.project(stale);
                assert(CoveredRow::same(stale.main,f.main) && !slide.consume(&m,stale,glyph,1,1,at+14));
            }
            if (hiddenChild) {
                assert(slide.begin(&m,f,full,at+16000000)==Panel && !slide.pageMoving());
                slide.confirm(&m,f,full,at+16000001);
                assert(slide.begin(&m,f,f.search,at+16000002)==Search);
                slide.confirm(&m,f,f.search,at+16000003);
                assert(slide.confirmed==Search && !slide.pageMoving());
            }
        }
        const Box shifted=shift(full,-142);
        CoveredRow failed;
        assert(failed.begin(&m,a,shifted,1)==Panel);
        failed.confirm(&m,a,shift(shifted,9),2);
        assert(!failed.pageMoving() && failed.begin(&m,a,shift(a.search,-142),3)==Other);
        for (Box b : {shift(full,56),shift(full,-420),shift(full,-2),
                      Box{95,2417,630,2590},Box{95,2408,630,2550},Box{95,2408,596,2581}})
            assert(failed.begin(&m,a,b,4)==Other);
        auto photos=a; photos.home.selected=1;
        auto dragging=a; dragging.lift=.25f;
        auto detached=a; detached.home.active=0;
        auto noSearch=a; noSearch.search={};
        auto editor=a; editor.viewerId=42;
        for (const auto& wrong : {photos,dragging,detached,noSearch,editor})
            assert(failed.begin(&m,wrong,shifted,5)==Other);
        std::cout<<"PASS: Memories push/pop tracks linked horizontal clips and rejects stale artwork or unpaired Search\n";
    }
    {
        // The first landscape paint arrives with a portrait-only lease.
        auto turn=hidden;
        turn.sequence=4;
        turn.frame=0x84000003;
        turn.glass=1;
        turn.icons={2,0xff0077ff,78,13};
        turn.main={218,2399,773,2588};
        turn.action={812,2399,1001,2588};
        turn.buttons[0]={0,0,2656,1220};
        const Box bar{75,1009,714,1145},circle{2445,1009,2581,1145};
        CoveredRow resize;
        assert(resize.begin(&m,turn,circle,10)==Other);
        assert(resize.begin(&m,turn,{75,100,714,236},11)==Other);
        assert(resize.begin(&m,turn,{75,1009,1200,1145},12)==Other);
        assert(resize.begin(&m,turn,bar,20)==Panel);
        assert(!resize.consume(&m,turn,landscape.slots[0],5,1,25));
        resize.confirm(&m,turn,circle,30);
        assert(resize.confirmed==Other && !resize.consume(&m,turn,landscape.slots[0],5,1,35));
        assert(resize.begin(&m,turn,bar,40)==Panel);
        resize.confirm(&m,turn,bar,50);
        auto output=turn;
        resize.project(output);
        assert(output.main.x()==394.5f && output.main.height()==189 && output.main.width()==639);
        assert(output.main.y()==1077 && output.icons.selected==2 && output.action.width()==0);
        assert(resize.consume(&m,turn,landscape.slots[0],5,1,55)==4);
        assert(resize.consume(&m,turn,{218,1038,278,1098},1,1,56)==16);
        assert(resize.consume(&m,turn,{508,1093,564,1125},1,1,57)==128);
        assert(!resize.consume(&m,turn,{349,2520,417,2558},1,1,58));
        assert(resize.begin(&m,turn,{1200,1009,1336,1145},59)==Other);
        assert(resize.begin(&m,turn,circle,60)==Search);
        resize.confirm(&m,turn,circle,65);
        output=turn;
        resize.project(output);
        assert(output.action.x()==2513 && output.action.y()==1077 && output.action.width()==189);
        assert(resize.consume(&m,turn,{2484,1048,2542,1106},1,1,70)==8);
        WideAnchor anchor{};
        assert(anchor.remember(turn,bar,100));
        assert(!anchor.remember(turn,bar,101));
        CoveredRow delayed;
        const Box movingSearch{2295,1009,2431,1145};
        assert(delayed.begin(&r,turn,movingSearch,18000000,&anchor)==Search);
        assert(!delayed.consume(&r,turn,{2334,1048,2392,1106},1,1,18000100));
        delayed.confirm(&r,turn,movingSearch,18000200);
        assert(delayed.consume(&r,turn,{2334,1048,2392,1106},1,1,18000300)==8);
        assert(!delayed.consume(&m,turn,{2334,1048,2392,1106},1,1,18000300));
        assert(delayed.begin(&r,turn,circle,130000000,&anchor)==Other);
        auto stale=turn;
        ++stale.frame;
        assert(delayed.begin(&r,stale,circle,19000000,&anchor)==Other);
        auto cached=stale;
        cached.panel=landscape.panel;
        cached.search=landscape.search;
        assert(delayed.begin(&r,cached,circle,19000000,&anchor)==Search);
        delayed.confirm(&r,cached,movingSearch,19000001);
        assert(delayed.confirmed==Other);
        std::cout<<"PASS: independent landscape search, delayed or first paint, expiry and wrong filter\n";
        for (int i=0;i<5;++i) {
            auto off=turn;
            if (!i) off.frame=hidden.frame;
            if (i==1) off.buttons[0]={0,0,1220,2656};
            if (i==2) off.viewerId=1;
            if (i==3) off.generation=1;
            if (i==4) off.glass=0;
            CoveredRow rejected;
            assert(rejected.begin(&m,off,bar,80)==Other);
        }
        std::cout<<"PASS: first landscape paint from verified clips, split artwork and route isolation\n";
    }
    assert(transition.begin(&m,pinch,full,100)==Panel);
    auto pose=pinch;
    pose.sequence+=2;
    pose.tilt[0]=.6f;
    transition.confirm(&m,pose,full,200);
    assert(transition.consume(&m,pose,{349,2520,417,2558},1,1,300)==64);
    assert(transition.begin(&m,pose,pose.search,400)==Search);
    transition.confirm(&m,pose,pose.search,500);
    assert(transition.consume(&m,pose,{862,2460,930,2530},1,1,600)==8);
    CoveredRow rounded;
    Box clipped{237,2412,772,2585};
    assert(rounded.begin(&m,pose,clipped,1000)==Panel);
    rounded.confirm(&m,pose,clipped,1050);
    assert(rounded.begin(&m,pose,pose.search,1100)==Search);
    rounded.confirm(&m,pose,pose.search,1150);
    assert(rounded.confirmed==Search);
    for (int i=0;i<7;++i) {
        auto stale=pose;
        if (i==0) stale.pid++;
        if (i==1) stale.frame++;
        if (i==2) stale.panel.left++;
        if (i==3) stale.search.top++;
        if (i==4) stale.slots[1].bottom++;
        if (i==5) stale.sequence++;
        if (i==6) stale.sequence+=2;
        assert(!transition.current(&m,stale,700));
    }
    std::cout<<"PASS: pinch home pair without toolbar, posture write and stale owner rejection\n";
    Box tools{76,2408,1145,2581},edit{374,2442,436,2508};
    Footer viewer{};
    viewer.frame=hidden.frame; viewer.viewerId=17; viewer.glass=1;
    for (int i=0;i<5;i++) viewer.buttons[i]={110+200.f*i,2417,310+200.f*i,2572};
    assert(viewerButtons(viewer,tools) && viewerPlate(viewer,tools));
    assert(!viewerButtons(viewer,action) && !viewerButtons(viewer,row));
    {
        Footer video=viewer;
        const Box player{75,2196,1145,2333};
        {
            // The opening video can expose only Play and Mute. This is
            // never a five-key editor and must not carry press ownership.
            Footer early{};
            early.pid=viewer.pid;
            early.frame=0x82000003u;
            early.glass=1;
            early.lens[0]=early.playback.lens[0]=14;
            early.playback.windowWidth=1220;
            early.playback.windowHeight=2656;
            early.buttons[0]={99,2196,236,2333};
            early.buttons[1]={988,2196,1125,2333};
            assert(playerPair(early) && videoViewer(early) && visualOnly(early));
            assert(redrawCovered(early,0,0) && !redrawCovered(early,0,early.frame));
            assert(playbackPlate(early,player) && !playbackPlate(early,tools));
            assert(!playbackPlate(early,{254,2260,965,2268}));
            assert(!playbackPlate(early,{0,2196,1220,2333}));
            assert(!viewerButtons(early,tools) && !viewerPlate(early,tools));
            Box source{};
            assert(videoSource(early,player,305,664,source));
            assert(!videoSource(early,player,664,305,source));
            PlaybackCandidate candidate{};
            assert(!candidate.earlyEditor(&m,early,tools,90));
            candidate.begin(&m,early,player,player,100);
            assert(!candidate.accept(&m,early,tools,101));
            assert(!candidate.earlyEditor(&m,early,tools,101));
            assert(candidate.accept(&m,early,player,102));
            assert(candidate.earlyEditor(&m,early,tools,105) && !candidate.anchorRow);
            assert(!candidate.earlyEditor(&viewer,early,tools,105));
            assert(!candidate.earlyEditor(&m,early,tools,17000105));
            assert(!candidate.earlyEditor(&m,early,{100,2408,1145,2581},105));
            assert(!candidate.earlyEditor(&m,early,{75,2340,1145,2513},105));
            Footer stale=early;
            stale.frame++;
            assert(!candidate.earlyEditor(&m,stale,tools,105));
            stale=early;
            stale.pid++;
            assert(!candidate.earlyEditor(&m,stale,tools,105));
            early.panel=hidden.panel;
            early.search=hidden.search;
            assert(viewerPlate(early,tools) && !candidate.earlyEditor(&m,early,tools,105));
            assert(!viewerPlate(early,player) && !viewerButtons(early,tools));
            ViewerPress startup;
            startup.bind(early,tools);
            assert(!startup.active(early) && startup.hit(early,400,2490)<0);
            assert(!startup.sample(early,tools,110).amount);
            for (int k=0;k<13;k++) {
                auto bad=early;
                if (k==0) bad.buttons[1]={};
                if (k==1) bad.buttons[4]=tools;
                if (k==2) bad.playback.windowHeight=1220;
                if (k==3) bad.buttons[1]=bad.buttons[0];
                if (k==4) bad.buttons[0].top-=100;
                if (k==5) bad.frame|=0x04000000u;
                if (k==6) bad.frame|=0x08000000u;
                if (k==7) bad.frame|=0x40000000u;
                if (k==8) bad.generation=1;
                if (k==9) bad.glass=0;
                if (k==10) bad.frame|=0x20000000u;
                if (k==11) bad.playback.lens[0]=0;
                if (k==12) bad.playback.windowWidth=0;
                assert(!playerPair(bad) && !playbackPlate(bad,player));
                assert(!redrawCovered(bad,0,0) && !videoSource(bad,player,305,664,source));
                if (!bad.generation) assert(!viewerPlate(bad,tools));
            }
            std::cout<<"PASS: video opening pair, one redraw, editor ownership and no early presses\n";
        }
        video.lens[0]=14;
        video.playback={{11,22,16,16},{1.1f,.1f,.2f,.4f},{.1f,.2f,.7f,7},0x44ffffff};
        assert(!playbackPlate(video,player));
        video.frame|=0x02000000u;
        assert(playbackPlate(video,player) && !viewerPlate(video,player));
        assert(viewerPlate(video,tools) && !playbackPlate(video,tools));
        auto recorded=video;
        recorded.frame=0x92000024u;
        recorded.viewerId=8;
        const float starts[]{84,288,492,697,901},ends[]{319,523,728,932,1136};
        for (int j=0;j<5;++j) recorded.buttons[j]={starts[j],2417,ends[j],2572};
        assert(playbackPlate(recorded,player) && viewerButtons(recorded,tools));
        videoUnderlayTest(recorded,player,tools);
        {
            // First native pass in window 13645, before ANY control labels.
            Footer first{};
            first.pid=9; first.frame=0x800000a1u;
            first.panel={247,2417,762,2572};
            first.search={809,2408,983,2581};
            first.glass=1; first.lens[0]=14;
            first.playback=video.playback;
            first.playback.windowWidth=1220; first.playback.windowHeight=2656;
            first.playback.stage=1;
            assert(!videoViewer(first) && !playbackPlate(first,player));
            assert(openingPlayback(first,player) && !openingPlayback(first,tools));
            assert(!openingPlayback(first,{254,2260,965,2268}) &&
                !openingPlayback(first,{75,2020,1145,2157}) &&
                !openingPlayback(first,{0,2196,1070,2333}));
            Box src{};
            assert(!videoSource(first,tools,305,664,src));
            PlaybackLayers layers{};
            const auto index=layers.begin(&m,first,player,player,10);
            assert(layers.accept(&m,first,tools,15)<0);
            assert(layers.accept(&m,first,player,20)==int(index));
            // 18:36:01 recording. At frame 39 the old player leaves its
            // centre, then two pages travel 1282 px apart. Neither page
            // has a semantic row. A new ticket cannot borrow the anchor.
            // Signed distance of the nearer page from the centre, as
            // measured at frames 39–46, 96–110 and 160–174. Check the
            // second clip as well whenever it is on-screen.
            for (int near : {75,434,-523,-403,-229,-85,-39,-15,
                    -64,-96,-150,-214,-294,-552,529,374,259,173,112,70,41,23,17,
                    52,102,129,188,351,575,-528,-388,-279,-195,-134,-89,-57,-35,-20})
            for (float dx : {float(near),float(near+(near<0?1282:-1282))}) {
                const Box shifted{player.left+dx,player.top,player.right+dx,player.bottom};
                if (shifted.right<=0 || shifted.left>=1220) continue;
                assert(openingPlayback(first,shifted)==(fabsf(dx)<=20));
                assert(pagingPlayback(first,shifted)==(fabsf(dx)>20));
                assert(layers.follows(first,shifted,player));
                auto changed=first;
                ++changed.frame;
                assert(!layers.follows(changed,shifted,player));
                changed=first; ++changed.pid;
                assert(!layers.follows(changed,shifted,player));
                layers.begin(&m,first,shifted,player,21);
                assert(layers.accept(&m,first,visibleVideo(first,shifted),22)>=0);
            }
            assert(!pagingPlayback(first,player) && !layers.follows(first,tools,tools));
            std::cout<<"PASS: recorded two-page cover motion with no five-key row and return to live video\n";
            auto copy=first;
            applyPlaybackOptics(copy);
            assert(videoViewer(copy) && videoSource(copy,player,305,664,src));
            assert(!videoViewer(first) && !first.viewerId && !playerPair(first));
            // Window 13754 retained home tabs under a sub-album for
            // multiple seconds before the first semantic video row.
            auto album=first;
            album.frame|=0x08000000u;
            assert(openingPlayback(album,player) && !openingPlayback(album,tools));
            const Box entering{91,2155,1129,2288};
            assert(openingPlayback(album,entering));
            assert(!openingPlayback(album,{0,2196,1070,2333}));
            layers.begin(&m,album,entering,player,25);
            assert(layers.accept(&m,album,entering,28)>=0 && !videoViewer(album));
            album.search={};
            assert(!openingPlayback(album,player));
            auto home=first;
            home.generation=42; home.home.active=1;
            home.frame=11;
            assert(openingPlayback(home,player));
            layers.begin(&m,home,player,player,30);
            ++home.frame; // motion updates do not change window ownership
            assert(layers.accept(&m,home,player,35)>=0);
            layers.begin(&m,home,player,player,40);
            ++home.generation;
            assert(layers.accept(&m,home,player,42)<0);
            for (int k=0;k<9;++k) {
                auto off=first;
                if (k==0) off.playback.stage=0;
                if (k==1) off.playback.windowHeight=1220;
                if (k==2) off.playback.windowWidth=1100;
                if (k==3) off.glass=0;
                if (k==4) off.frame|=0x40000000u;
                if (k==5) off.frame|=0x04000000u;
                if (k==6) off.panel.top+=60;
                if (k==7) off.search={};
                if (k==8) off.lens[0]=0;
                assert(!openingPlayback(off,player));
            }
            // Neither incoming page has a previous anchor. Both layers
            // can arrive cropped in either order, with different origins.
            first.viewerId=recorded.viewerId;
            memcpy(first.buttons,recorded.buttons,sizeof(first.buttons));
            for (bool reverse:{false,true}) for (bool semantics:{false,true}) {
                auto route=first;
                if (semantics) route.frame|=0x02000000u;
                PlaybackLayers pages{};
                const Box clips[]{{-345,2196,725,2333},{875,2196,1945,2333}};
                for (int j=0;j<2;++j) {
                    assert(openingPlayback(route,clips[j]));
                    assert(pages.begin(&m,route,clips[j],clips[j],100+j)==unsigned(j));
                }
                assert(pages.accept(&m,route,{900,2196,1190,2333},150)<0);
                for (int j=0;j<2;++j) {
                    const int slot=reverse ? 1-j : j;
                    const auto visible=visibleVideo(route,clips[slot]);
                    assert(pages.accept(&m,route,visible,200+j)==slot);
                    assert(samePlate(pages.pages[slot].clip,clips[slot]));
                }
            }
            first.search=first.panel={};
            assert(openingPlayback(first,player));
            first.buttons[1]={};
            assert(!openingPlayback(first,player));
            std::cout<<"PASS: first paint before controls, verified owner, clipped adjacent players without anchors\n";
        }
        for (float s:{.6f,1.35f}) {
            auto scaled=recorded;
            auto scale=[s](Box b) { return Box{17+s*b.left,21+s*b.top,17+s*b.right,21+s*b.bottom}; };
            for (auto& b:scaled.buttons) b=scale(b);
            assert(playbackPlate(scaled,scale(player)) && !playbackPlate(scaled,scale(tools)));
            assert(viewerButtons(scaled,scale(tools)) && !viewerButtons(scaled,scale(player)));
        }
        assert(!playbackPlate(video,{254,2260,965,2268}));
        assert(!playbackPlate(video,{75,2020,1145,2157}));
        assert(!playbackPlate(video,{0,2196,1070,2333}));
        for (int k=0;k<9;++k) {
            PlaybackCandidate draw{&m,video.pid,video.frame,video.viewerId,player,100};
            Footer next=video;
            if (k==1) next.pid++;
            if (k==2) next.frame++;
            if (k==3) next.viewerId++;
            if (k==4) next.glass=0;
            if (k==5) next.frame|=0x40000000u;
            if (k==6) next.generation=4;
            if (k==7) next.buttons[2].left+=180;
            if (k==8) draw.clip.left+=10;
            assert(!draw.accept(&viewer,next,player,110));
            assert(draw.accept(&m,next,player,112)==(k==0));
            assert(!draw.accept(&m,video,player,113));
        }
        PlaybackCandidate late{&m,video.pid,video.frame,video.viewerId,player,100};
        assert(!late.accept(&m,video,player,17000100));
        PlaybackCandidate motion{};
        Box localPlayer{0,0,344,44},localTools{0,0,344,56};
        motion.begin(&m,video,player,localPlayer,100);
        assert(!motion.accept(&m,video,tools,104));
        assert(motion.accept(&m,video,player,110));
        assert(motion.current(&m,video,111) && !motion.current(&m,video,17000111));
        assert(!motion.current(&m,viewer,111) && !motion.current(&viewer,video,111));
        assert(!samePlate(tools,player) && samePlate(tools,tools));
        for (float dy:{140.f,170.f}) {
            Box moved{player.left,player.top+dy,player.right,player.bottom+dy};
            assert(!playbackPlate(video,moved) && motion.follows(video,moved,localPlayer));
            assert(!motion.follows(video,moved,localTools));
            motion.begin(&m,video,moved,localPlayer,200);
            assert(motion.accept(&m,video,moved,210) && motion.anchor.top==player.top);
            auto other=video;
            ++other.viewerId;
            assert(!motion.follows(other,moved,localPlayer));
            assert(!motion.follows(viewer,moved,localPlayer));
        }
        assert(!motion.follows(video,tools,localTools));
        auto page=video;
        page.playback.windowWidth=1220;
        PlaybackLayers pair;
        pair.begin(&m,page,player,localPlayer,10);
        assert(pair.accept(&m,page,player,20)>=0);
        for(bool reverse:{false,true}) {
            Box leaving=player, arriving=player;
            leaving.left-=540; leaving.right-=540;
            arriving.left+=680; arriving.right+=680;
            auto offsetLocal=localPlayer;
            offsetLocal.left+=680*localPlayer.width()/player.width();
            offsetLocal.right+=680*localPlayer.width()/player.width();
            assert(pair.follows(page,leaving,localPlayer));
            assert(pair.follows(page,arriving,offsetLocal));
            int old=pair.begin(&m,page,leaving,localPlayer,100);
            int next=pair.begin(&m,page,arriving,offsetLocal,105);
            assert(old!=next && pair.pending(&m));
            assert(pair.accept(&m,page,tools,106)==-1);
            assert(pair.accept(&m,page,reverse?arriving:leaving,110)==(reverse?next:old));
            assert(pair.accept(&m,page,reverse?leaving:arriving,115)==(reverse?old:next));
            assert(pair.current(&m,page,120) && !pair.pending(&m));
            assert(!pair.current(&m,page,17000120));
        }
        std::cout<<"PASS: outgoing and incoming video filters coexist in either order with distinct slots\n";
        for (float dx:{-650.f,650.f}) {
            Box translated=player;
            translated.left+=dx; translated.right+=dx;
            assert(motion.follows(page,translated,localPlayer));
            assert(!motion.follows(page,translated,{8,0,352,44}));
            translated.top+=140;translated.bottom+=140;
            assert(!motion.follows(page,translated,localPlayer));
        }
        std::cout<<"PASS: reverse submission, independently moving playback clip and no cross-route anchor\n";
        auto optical=video;
        applyPlaybackOptics(optical);
        assert(optical.lens[0]==11 && optical.response[3]==.4f && optical.diffusion[3]==7 &&
            optical.tint==0x44ffffff && video.lens[0]==14);
        std::cout<<"PASS: isolated video playback, editor, clip/filter ownership and Glasmio profiles\n";
    }
    ViewerGeometry trajectory;
    const Box translated{76,2548,1145,2721};
    const Box compact{182.9f,2530,1038.1f,2668.4f};
    auto passive=viewer;
    passive.frame|=0x20000000u;
    passive.viewerId|=0x80000000u;
    assert(visualOnly(passive) && needsViewerProof(passive));
    assert(!viewerPlate(passive,translated) && !trajectory.follows(passive,translated,tools));
    trajectory.confirm(viewer,tools,tools);
    assert(trajectory.follows(passive,translated,tools) && trajectory.follows(passive,compact,tools));
    assert(!trajectory.follows(passive,translated,row) && !trajectory.follows(passive,row,tools));
    assert(!trajectory.follows(passive,{76,120,1145,293},tools));
    auto other=passive;
    ++other.viewerId;
    assert(!trajectory.follows(other,translated,tools));
    other=passive; other.frame|=0x40000000;
    assert(!trajectory.follows(other,translated,tools) && !needsViewerProof(other));
    other=passive; other.panel=hidden.panel; other.search=hidden.search;
    other.frame|=0x08000000u;
    assert(needsViewerProof(other) && viewerButtons(other,tools));
    other.frame&=~0x20000000u;
    assert(!needsViewerProof(other));
    std::cout<<"PASS: verified viewer transforms and isolated drag proof\n";
    ViewerPress press;
    byte packet[ViewerPress::stride]{};
    // Window 2656. The fading five-action strip was submitted 6/13 ms
    // after a confirmed return, with another home scan at +218 ms.
    Footer restored=portrait;
    restored.generation=57;
    restored.home.returnUntil=43256263+280;
    for (auto delay : {0,6,13,218,279})
        assert(outgoingViewer(restored,43256263+delay,0));
    assert(!outgoingViewer(restored,43256262,0));
    assert(!outgoingViewer(restored,43256543,0));
    assert(!outgoingViewer(restored,43256270,restored.home.returnUntil));
    // Touch after first drawing but BEFORE the active window was restored.
    assert(outgoingViewer(restored,43256350,43256262));
    assert(!outgoingViewer(restored,43256350,43256295));
    restored.home.returnUntil=45196657+280;
    assert(!outgoingViewer(restored,45197107,0));
    assert(!outgoingViewer(hidden,43256270,0));
    assert(!outgoingViewer(viewer,43256270,0));
    assert(!outgoingViewer(portrait,43256270,0));
    int64_t down=4,up=6;
    memcpy(packet+16,&down,8);
    assert(PhotoContacts::startsTouch(packet,sizeof(packet)));
    assert(!PhotoContacts::startsTouch(packet,sizeof(packet)-1));
    memcpy(packet+16,&up,8);
    assert(!PhotoContacts::startsTouch(packet,sizeof(packet)));
    std::cout<<"PASS: outgoing viewer cannot undo a confirmed home return, new touch cancels guard\n";
    PhotoContacts fingers;
    auto contact=[&](int64_t change,int64_t id,int ms) {
        memcpy(packet+16,&change,8); memcpy(packet+48,&id,8);
        return fingers.update(pinch,packet,sizeof(packet),ms*1000000LL);
    };
    assert(!contact(4,1,1) && !contact(6,1,2));
    assert(!contact(4,1,3) && !contact(4,2,4));
    assert(!contact(0,1,5) && !contact(6,2,6));
    assert(!contact(4,3,7) && !contact(4,4,8) && !contact(5,3,30));
    ++pinch.frame;
    assert(contact(6,3,40) && !contact(6,4,42));
    assert(!contact(4,1,100) && !contact(4,2,110));
    pinch.frame+=3;
    assert(!contact(6,2,120));
    assert(!fingers.update(pinch,packet,sizeof(packet)-1,180000000));
    std::cout<<"PASS: two-contact release, cancellation, single static home pair and preview artwork\n";
    auto emit=[&](int64_t change,double x,int ms,int64_t id=10) {
        double y=2490;
        memcpy(packet+16,&change,8); memcpy(packet+48,&id,8);
        memcpy(packet+56,&x,8); memcpy(packet+64,&y,8);
        return press.update(viewer,packet,sizeof(packet),ms*1000000LL);
    };
    auto sample=[&](int ms){return press.sample(viewer,tools,ms*1000000LL);};
    assert(!emit(4,405,0)); // a semantic row alone cannot arm the renderer
    assert(!emit(4,21,0) && !sample(50).moving);
    assert(emit(4,405,100));
    ViewerPress drawingOnly=press;
    passive.contact=-2; passive.press=101;
    assert(!drawingOnly.sample(passive,tools,101000000).amount);
    assert(!drawingOnly.update(passive,packet,sizeof(packet),103000000));
    auto held=sample(200);
    assert(held.amount==1 && !held.moving && held.contains(edit));
    assert(held.label(374,2540) && !held.label(563,2540) && !held.label(374,2040));
    assert(!held.contains(tools) && !held.contains(viewer.buttons[2]));
    assert(!emit(6,404,201,11));
    assert(emit(5,615,210) && sample(260).amount>0 && !sample(370).amount);
    for (int i=0;i<5;i++) {
        assert(emit(4,210+200*i,400) && emit(6,210+200*i,404));
        assert(sample(450).amount>.5f && sample(450).button.x()==210+200*i);
        assert(!sample(645).amount);
    }
    assert(emit(4,400,700) && emit(0,400,755) && !sample(950).amount);
    assert(emit(4,400,1000) && emit(4,600,1050,12) && !sample(1250).amount);
    assert(emit(4,400,1300));
    viewer.viewerId++;
    viewer.buttons[1].top+=60; viewer.buttons[1].bottom-=42;
    assert(sample(1350).amount>0);
    ++viewer.frame;
    assert(!sample(1351).amount);
    viewer.panel=hidden.panel; viewer.search=hidden.search;
    viewer.viewerId=0;
    assert(emit(4,405,1352) && sample(1352).amount>.3f);
    viewer.viewerId=19;
    assert(sample(1360).button.x()==410);
    assert(emit(6,405,1365));
    viewer.contact=-2; viewer.press=1366;
    assert(sample(1366).amount>0 && press.start==1352000000);
    assert(!sample(1600).amount);
    viewer.contact=-4; viewer.press=1610;
    assert(sample(1620).button.x()==810 && sample(1620).amount>0);
    assert(!sample(1900).amount);
    viewer.buttons[1].right+=8; // overlapping hit boxes resolve via centres
    assert(emit(4,512,1910) && sample(1911).button.x()==610);
    viewer.frame|=0x40000000;
    assert(!sample(1912).amount);
    assert(!emit(4,400,1400) && !viewerButtons(viewer,tools));
    assert(!press.update(viewer,packet,sizeof(packet)-1,1500000000));
    std::cout<<"PASS: photo tools, five presses, fast release, cancel, multi-touch and ownership\n";
    assert(viewerPlate(portrait,tools) && viewerPlate(hidden,tools));
    assert(!viewerPlate(portrait,row) && !viewerPlate(portrait,action));
    assert(!viewerPlate(portrait,{76,120,1145,293}) && !viewerPlate(landscape,tools));
    assert(artwork(portrait,edit,1,1)); // naive reuse would erase the edit button
    coveredRow.begin(&m,hidden,tools,100);
    coveredRow.confirm(&m,hidden,tools,110);
    assert(!coveredRow.consume(&m,hidden,edit,1,1,130));
    coveredRow.begin(&m,hidden,action,140);
    coveredRow.confirm(&m,hidden,action,150);
    assert(!coveredRow.consume(&m,hidden,search,1,1,160));
    coveredRow.begin(&m,hidden,row,170);
    assert(!coveredRow.consume(&m,hidden,label,1,1,180));
    coveredRow.confirm(&m,hidden,tools,190);
    assert(!coveredRow.consume(&m,hidden,label,1,1,200));
    coveredRow.begin(&m,hidden,row,210);
    coveredRow.confirm(&m,hidden,row,220);
    assert(!coveredRow.consume(&r,hidden,label,1,1,230));
    ++hidden.sequence;
    assert(!coveredRow.consume(&m,hidden,label,1,1,230));
    --hidden.sequence;
    assert(coveredRow.consume(&m,hidden,label,1,1,230)==64);
    assert(coveredRow.consume(&m,hidden,label,1,1,240)==64);
    assert(!coveredRow.consume(&m,hidden,search,1,1,250));
    coveredRow.begin(&m,hidden,action,260);
    coveredRow.confirm(&m,hidden,action,270);
    assert(coveredRow.consume(&m,hidden,search,1,1,280)==8);
    assert(!coveredRow.consume(&m,hidden,scale(moving),5,1,5000000));
    coveredRow.confirm(&m,hidden,tools,290);
    assert(!coveredRow.consume(&m,hidden,edit,1,1,300));
    assert(!artwork(landscape,portrait.slots[0],5,1));
    assert(!artwork(portrait,{349,52,417,90},1,1));
    const Box centered{948,1015,1523,1189};
    const Box actual=screen(m,local(m,centered));
    assert(fabsf(actual.left-centered.left)<.01f && fabsf(actual.bottom-centered.bottom)<.01f);
    m[13]=2407.5f;
    m[12] = 808.8f; r[2] = 56;
    assert(match(portrait,m,r) == Search);
    m[12] = 74.5f; m[13] = 1009; r[2] = 206; r[3] = 44;
    assert(match(landscape,m,r) == Panel && match(portrait,m,r) == Other);
    r[2] = 44;
    assert(match(landscape,m,r) == Other);
    m[12] = 2445;
    assert(match(landscape,m,r) == Search);
    m[13] = 90;
    assert(match(landscape,m,r) == Other);
    m[13] = 1009; m[0] = NAN;
    assert(match(landscape,m,r) == Other);
    materialTest();
    std::cout << "native footer geometry and material switching OK\n";
}
