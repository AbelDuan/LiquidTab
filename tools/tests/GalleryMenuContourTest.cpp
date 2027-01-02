#include "gallery_menu_draw.h"
#include <cassert>
#include <iostream>
using namespace gallery;
using C=MenuContour;

static void check(const MenuPaint& card,const float* m) {
    float xy[2*386]{};
    int n=C::polygon(card,m,xy);
    assert(n>=32 && n<=386);
    const Box body=card.body,other=card.smoothing>0 ? card.source : body;
    const float radius=.5f*fminf(other.width(),other.height());
    C::Union field{{body,card.rx,card.ry},{other,radius,radius},card.smoothing};
    if (card.kind==1 || card.kind==2) {
        // Flutter may use a different transform for ink than the clip.
        const Box clip{561,150,1183,747};
        const Box list{623,209,1121,688};
        const auto layer=C::ink(card,m[0]);
        const float zoom=C::contentZoom(card,clip,list,layer);
        assert(zoom>0 && zoom<=card.zoom);
        const float pad=layer.spread+1;
        for (float x:{list.left,list.right}) for (float y:{list.top,list.bottom}) {
            const float u=(x-clip.x())/clip.width()*body.width()*zoom;
            const float v=(y-clip.y())/clip.height()*body.height()*zoom;
            assert(field.a.distance({body.x()+u+copysignf(pad,u),
                                     body.y()+v+copysignf(pad,v)})<.02f);
        }
        if (card.opacity==1 && card.zoom==1 && card.smoothing==0)
            assert(zoom==1);
    }
    auto at=[&](int i)->C::Point {return {xy[2*i]*m[0]+m[12],xy[2*i+1]*m[5]+m[13]};};
    float area=0,err=0,segment=0;
    for (int i=0;i<n;++i) {
        C::Point a=at(i),b=at((i+1)%n);
        assert(std::isfinite(a.x) && std::isfinite(a.y));
        assert(a.x>=card.plate.left-.01f && a.x<=card.plate.right+.01f &&
               a.y>=card.plate.top-.01f && a.y<=card.plate.bottom+.01f);
        err=fmaxf(err,fabsf(field.distance(a)));
        segment=fmaxf(segment,fabsf(field.distance({(a.x+b.x)*.5f,(a.y+b.y)*.5f})));
        area+=a.x*b.y-b.x*a.y;
    }
    assert(area>0);
    if (err>.25f || segment>.75f) std::cerr<<"field error "<<err<<", chord error "<<segment<<"\n";
    assert(err<.25f && segment<.75f);
}
int main() {
    float m[16]={3.10625f,0,0,0,0,3.10625f,0,0,0,0,1,0,399.95f,150.f,0,1};
    Footer f{};
    f.pid=17; f.generation=8; f.glass=f.home.active=1; f.density=m[0];
    f.search={809,2408,983,2582};
    f.home.header[0]={891,186,1015,288};
    f.home.header[1]={1071,204,1158,270};
    // Albums can publish either the icon or the full disk. Verify every
    // contour through expansion and return, including delayed row removal.
    for (auto box:{Box{1071,204,1158,270},Box{1046,169,1183,305}}) {
        auto album=f;
        album.home.selected=2;
        album.home.header[0]={};
        album.home.header[1]=box;
        MenuMotion motion{};
        const Box menu{561,150,1183,747},layout{0,0,200,192};
        auto pose=motion.sample(album,{1021,179,1172,329},layout,2,0);
        check(pose,m);
        const Box disk=HeaderPair::surface(album);
        // A single Albums button has no sibling to absorb the other end.
        // Test the trajectory relative to the window as well as polygon accuracy.
        auto trajectory=[&](const MenuPaint& prev,const MenuPaint& next) {
            const auto b=next.plate;
            assert(fabsf(b.right-disk.right)<2.f);
            assert(b.top>=menu.top-2 && b.top<=disk.top+2);
            assert(b.bottom<=menu.bottom+16 && b.width()>=disk.width()-10);
            assert(fabsf(b.left-prev.plate.left)<6 && fabsf(b.bottom-prev.plate.bottom)<6);
            assert(next.body.left==b.left && next.body.right==b.right &&
                   next.body.top==b.top && next.body.bottom==b.bottom);
        };
        for (int ms=1;ms<=1000;++ms) {
            if (ms==840) {
                album.home.menuKind=2;
                album.home.menu={586,175,1158,722};
            }
            const auto prev=pose;
            pose=motion.sample(album,menu,layout,2,ms*1000000LL);
            trajectory(prev,pose);
            check(pose,m);
        }
        assert(pose.opacity==1);
        for (int ms=1001;ms<=2000;++ms) {
            if (ms==1830) album.home.menuKind=0;
            const auto prev=pose;
            pose=motion.advanceClose(album,2,ms*1000000LL);
            trajectory(prev,pose);
            check(pose,m);
        }
        assert(!motion.moving() && pose.opacity==0);
        assert(fabsf(pose.plate.width()-pose.plate.height())<.01f &&
               fabsf(pose.plate.x()-box.x())<.01f);
    }
    const Box local{-96,-96,296,304};
    const Box plate=C::shadowPlate(local,m);
    assert(fabsf(plate.width()-621.25f)<.01f && fabsf(plate.height()-646.1f)<.01f);
    assert(C::shadow(f,local,m)==1);
    for (float inset:{48.f,80.f,120.f,144.f}) {
        assert(C::shadow(f,{-inset,-inset,200+inset,208+inset},m)==1);
        assert(!C::shadow(f,{-inset+8,-inset,208+inset,208+inset},m));
    }
    assert(C::foreground(plate,screen(m,{20,21,180,186}),11,8));
    assert(!C::foreground(plate,screen(m,local),4,2));
    assert(!C::foreground(plate,screen(m,{0,0,200,208}),1,1));
    assert(!C::foreground(plate,f.home.header[1],1,1));
    assert(!C::foreground(plate,screen(m,{168,1,190,22}),1,1));
    assert(!C::shadow(f,{-88,-96,148,140},m));
    assert(!C::shadow(f,{-96,-96,296,288},m));
    f.home.menuKind=2;
    assert(!C::shadow(f,local,m));
    m[12]=561.475f;m[13]=168.6375f;
    assert(C::shadow(f,{-96,-96,296,288},m)==2);
    f.home.menuKind=0;
    f.home.header[1].top+=70;
    assert(!C::shadow(f,{-96,-96,296,288},m));
    f.home.header[1].top-=70;
    m[1]=.5f;
    assert(!C::shadow(f,{-96,-96,296,288},m));
    m[1]=0;
    MenuPaint card{};
    card.body=card.plate=plate; card.rx=card.ry=105.5f;
    check(card,m);
    card.body=card.plate={0,0,210,146}; card.rx=105;card.ry=73;
    check(card,m);
    card.body={50,50,170,150};card.plate=card.source={30,20,190,180};
    card.rx=60;card.ry=50;card.smoothing=12;
    check(card,m);
    for (int i=0;i<=20;i++) {
        float t=i/20.f;
        card.body={800-400*t,180,970,330+470*t};
        card.source={870,125,1030,285};
        card.plate={card.body.left,125,1030,card.body.bottom};
        card.rx=72+30*t; card.ry=69+33*t; card.smoothing=60;
        check(card,m);
    }
    for (int kind=1;kind<=3;kind++) {
        MenuMotion motion;
        const Box layout{0,0,200,kind==2?192.f:208.f};
        m[12]=kind==2?561.475f:399.95f;
        const Box dest=screen(m,layout);
        if (kind!=3) {
            const auto start=kind==1 ? Box{860,179,1011,331} : Box{1021,179,1172,329};
            check(motion.sample(f,start,layout,kind,1000000000LL),m);
        }
        for (int i=0;i<120;i++) {
            Box visible=dest;
            if (i>=100) {
                const float p=(i-99)/20.f;
                visible.left+=(dest.width()-44.f*m[0])*p;
                visible.bottom-=(dest.height()-44.f*m[5])*p;
            }
            const auto live=motion.sample(f,visible,layout,kind,1000000000LL+i*8333333LL);
            check(live,m);
        }
    }
    // Optional recorded DL rows: op count, depth, sx,sy,tx,ty, local bounds.
    unsigned ops,depth,shadows=0,content=0;
    Box r{},last{};
    MenuDraw menu;
    f.density=3.25f;
    int canvas{};
    int64_t now=1000000000LL;
    unsigned docked=0;
    while (std::cin>>ops>>depth>>m[0]>>m[5]>>m[12]>>m[13]>>r.left>>r.top>>r.right>>r.bottom) {
        if (ops==4 && depth==2 && r.left==r.top && r.left<0) {
            assert(C::shadow(f,r,m)==1);
            last=C::shadowPlate(r,m);
            ++shadows;
            // The recorded lists are deduplicated. Simulate the prior
            // sibling and filter, retaining each actual shadow and glyph.
            now+=10000000;
            menu.shared(&canvas,f,HeaderPair::plate(f,{1046,169,1183,305}),2,now);
            auto* layer=menu.shadow(&canvas,f,r,m,now+1000);
            if (r.right+r.left==44 && r.bottom+r.top==44) {
                assert(layer==&menu.dock && menu.docked(&canvas,f,last,now+2000));
                menu.dock.phase=MenuDraw::Filter;
            } else {
                assert(layer && layer!=&menu.dock);
                auto* card=menu.filter(&canvas,f,last,{0,0,200,208},now+2000);
                assert(card && card->side==1);
                menu.submitted(f,*card);
            }
        } else {
            assert(!C::shadow(f,r,m));
            if (shadows && ops!=4) {
                assert(C::foreground(last,screen(m,r),ops,depth));
                if (menu.docked(&canvas,f,last,now+3000)) {
                    auto* glyph=menu.foreground(&canvas,f,screen(m,r),ops,depth,now+3000);
                    assert(glyph==&menu.dock && HeaderPair::circle(f,glyph->pose.source)==1);
                    ++docked;
                }
                ++content;
            }
        }
    }
    if (shadows==39 && content==40) assert(docked==23);
    std::cout<<"pass: contour, "<<shadows<<" shadow and "<<content<<" foreground records, "
             <<docked<<" docked glyphs\n";
}
