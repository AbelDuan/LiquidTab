#include "gallery_menu_draw.h"
#include <cassert>
#include <iostream>
using namespace gallery;
int main() {
    Footer f{};
    f.pid=17; f.generation=8; f.glass=f.home.active=1; f.density=3.10625f;
    f.search={809,2408,983,2582};
    f.home.header[0]={891,186,1015,288};
    f.home.header[1]={1071,204,1158,270};
    const Box sort{400,169,1021,815},more{561,169,1183,765};
    const Box left{0,0,200,208},right{0,0,200,192};
    MenuDraw c;
    int a,b;
    int64_t time=1000000000;
    const auto paint=[&](Box rect,Box local,unsigned side) {
        time+=16666667;
        const auto* clip=c.begin(&a,f,rect,local,time);
        assert(clip && clip->side==side);
        const auto card=clip->pose;
        assert(!c.filter(&b,f,rect,local,time+1));
        assert(!c.filter(&a,f,f.search,local,time+2));
        auto* drawn=c.filter(&a,f,rect,local,time+3);
        assert(drawn && drawn->side==side && drawn->pose.body.left==card.body.left);
        assert(card.kind==side && card.rx>0 && card.rx<=card.body.width()*.5f+.01f &&
               card.ry>0 && card.ry<=card.body.height()*.5f+.01f);
        assert(!c.pending(&a,time+4));
        return card;
    };
    paint(sort,left,1); paint(more,right,2);
    f.home.selectionProbe=0x10000004u;
    assert(c.acceptsProof(f,1,false) && c.acceptsProof(f,2,false));
    assert(!c.acceptsProof(f,1,true) && !c.acceptsProof(f,3,false));
    c.receipt=f.home.selectionProbe;
    assert(!c.acceptsProof(f,2,false));
    f.home.selectionProbe=0x1000000au;
    assert(!c.acceptsProof(f,2,false));
    f.home.menuKind=2;
    assert(c.acceptsProof(f,2,false) && !c.acceptsProof(f,1,false));
    f.home.menuKind=0;
    f.home.selectionProbe=85;
    assert(!c.acceptsProof(f,1,false));
    f.home.selectionProbe=0;
    assert(paint({860.34f,178.89f,1011.45f,330.74f},left,1).smoothing>0);
    paint({1017.56f,195.66f,1154.24f,332.34f},right,2);
    assert(!MenuCandidate::identify(f,sort,right));
    assert(!MenuCandidate::identify(f,more,left));
    assert(!MenuCandidate::identify(f,{1046,169,1183,306},{0,0,44,44}));
    assert(!MenuCandidate::identify(f,more,{0,0,200,200}));
    assert(!MenuCandidate::identify(f,f.search,right));
    assert(c.begin(&a,f,more,right,100));
    assert(c.filter(&a,f,more,right,16666800)); // stale clip, fresh full layout
    assert(c.begin(&a,f,more,right,100));
    ++f.generation;
    assert(!c.filter(&a,f,more,right,101));
    assert(c.begin(&a,f,more,right,100));
    ++f.pid;
    assert(!c.filter(&a,f,more,right,101));
    f.home.menuKind=2; f.home.menu={586,193,1158,740};
    paint(more,right,2);
    assert(MenuCandidate::matchesRows(f,more));
    assert(c.filter(&a,f,more,right,time+50000000)->side==2);
    assert(!c.filter(&a,f,sort,left,time+50000000));
    assert(!c.filter(&a,f,{561,169,1183,720},right,time+50000000));
    f.home.active=0;
    assert(!c.filter(&a,f,more,right,time+50000000));
    f.home.active=1;
    assert(!MenuCandidate::identify(f,sort,left));
    f.home.menuKind=3; f.home.menu={300,275,820,705};
    paint({275,250,845,730},{0,0,184,155},3);
    f.home.menuKind=0; f.home.menu={};
    assert(!MenuCandidate::matchesRows(f,more));
    assert(c.filter(&a,f,more,right,time+55000000)->side==2);
    f.viewerId=1; assert(!MenuCandidate::identify(f,sort,left));
    f.viewerId=0; f.glass=0; assert(!MenuCandidate::identify(f,sort,left));
    f.glass=1;
    c={};
    paint({860.34f,178.89f,1011.45f,330.74f},left,1);
    time+=10000000;
    float m[16]={3.10625f,0,0,0,0,3.10625f,0,0,0,0,1,0,406.04f,152.48f,0,1};
    const Box shadow{-96,-96,294,302};
    const auto* s=c.shadow(&a,f,shadow,m,time);
    assert(s && s->side==1 && s->moving);
    const Box raw=s->clip;
    auto pose=s->pose;
    assert(c.begin(&a,f,raw,{0,0,198,206},time+1000));
    assert(c.filter(&a,f,raw,left,time+2000));
    assert(s->pose.body.left==pose.body.left);
    const Box ink=screen(m,{20,21,180,186});
    assert(c.foreground(&a,f,ink,11,8,time+3000));
    assert(!c.foreground(&b,f,ink,11,8,time+3000));
    assert(!c.foreground(&a,f,f.search,11,8,time+3000));
    assert(!c.foreground(&a,f,ink,11,8,time+20000000));
    c.header(f,time+200000000);
    assert(!c.lastDraw);
    c={};
    // Optional captured rows: native width, height, then screen edges.
    int n=0;
    Box rect,local{};
    while (std::cin >> local.right >> local.bottom >> rect.left >> rect.top >> rect.right >> rect.bottom) {
        paint(rect,local,local.height()>local.width()?1:2);
        n++;
    }
    f.home.header[1]={};
    assert(!MenuCandidate::identify(f,sort,left));
    std::cout<<"menu geometry passed, "<<n<<" extra clipped frames\n";
}
