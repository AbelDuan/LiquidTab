#include "gallery_menu_motion.h"
#include <cassert>
#include <iostream>
using namespace gallery;

static constexpr int64_t ms=1000000;
static constexpr Box sort{400,169,1021,815},more{561,169,1183,765};
static constexpr Box left{0,0,200,208},right{0,0,200,192};
static bool near(float a,float b,float tolerance=.02f) { return fabsf(a-b)<tolerance; }
static bool same(Box a,Box b) {
    return a.left==b.left && a.top==b.top && a.right==b.right && a.bottom==b.bottom;
}
static void check(MenuPaint p) {
    assert(p.kind && p.body.width()>0 && p.body.height()>0);
    assert(p.rx>0 && p.ry>0 && p.rx<=.5f*p.body.width() && p.ry<=.5f*p.body.height());
    assert(p.opacity>=0 && p.opacity<=1 && p.lensHeight>=0 && p.portalBlur>=0 && p.zoom>0);
    auto inside=[&](Box b) { return p.plate.left<=b.left && p.plate.top<=b.top &&
        p.plate.right>=b.right && p.plate.bottom>=b.bottom; };
    assert(inside(p.body));
    if (p.smoothing>0) assert(inside(p.source) && p.source.width()>0);
}

int main() {
    Footer f{};
    f.pid=17; f.generation=8; f.glass=f.home.active=1; f.density=3.10625f;
    f.search={809,2408,983,2582};
    f.home.header[0]={891,186,1015,288};
    f.home.header[1]={1071,204,1158,270};
    f.home.menuKind=1;
    f.home.menu={425,194,996,790};
    MenuMotion m;
    assert(!m.moving());
    const Box group=HeaderPair::surface(f);
    assert(near(group.width(),298.5f) && near(group.height(),137.f));
    assert(!m.advanceClose(f,1,0).kind);
    // A real reveal starts with a contracted paint at the trigger. The
    // semantics may already describe all four rows at layout size.
    const Box incoming{860.34f,178.89f,1011.45f,330.74f};
    auto frame=[&](int t) { auto p=m.sample(f,sort,left,1,t*ms); check(p); return p; };
    m.sample(f,incoming,left,1,0);
    auto start=frame(0);
    assert(m.moving() && start.opacity==0 && start.zoom==1);
    assert(same(start.source,group) && same(start.plate,group));
    assert(near(start.body.x(),953.571f) && near(start.body.y(),236.027f));
    assert(near(start.body.width(),65.699f));
    assert(same(start.plate,frame(0).plate));
    // Reference values from the closed-form 0.1.6 eject, kick and lens
    // responses from a 161.5 px pitch to the 621 x 646 px layout.
    auto a=frame(50);
    assert(near(a.body.x(),891.915f) && near(a.body.y(),343.760f));
    assert(near(a.opacity,.253652f,.0001f) && near(a.lensHeight,41.1f));
    assert(near(a.source.width(),184.063f) && near(a.source.height(),110.937f));
    assert(a.zoom>1 && a.portalBlur>0 && a.smoothing>0);
    // Reversing at the same timestamp cannot inject a geometry jump.
    // The live source still has inward velocity on the next millisecond.
    auto reverse=m;
    const auto beforeTurn=reverse.advanceClose(f,1,50*ms);
    assert(same(a.source,beforeTurn.source) && same(a.body,beforeTurn.body));
    const auto afterTurn=reverse.advanceClose(f,1,51*ms);
    assert(afterTurn.source.width()<a.source.width() && afterTurn.body.width()>a.body.width());
    auto refreshed=m;
    auto resized=refreshed.sample(f,{394,164,1021,817},left,1,50*ms);
    assert(same(resized.source,a.source) && same(resized.body,a.body) && resized.zoom==a.zoom);
    auto b=frame(100);
    assert(near(b.body.width(),415.061f) && near(b.body.height(),425.572f));
    assert(near(b.body.y(),469.006f) && near(b.lensHeight,40.094f));
    assert(near(b.source.width(),89.452f) && near(b.source.height(),72.362f));
    auto c=frame(250);
    assert(near(c.rx,136.511f) && near(c.body.width(),636.144f));
    assert(c.body.width()>sort.width() && c.opacity==1);
    MenuMotion skipped;
    skipped.sample(f,incoming,left,1,0);
    skipped.sample(f,sort,left,1,0);
    auto delayed=skipped.sample(f,sort,left,1,250*ms);
    assert(near(delayed.body.y(),c.body.y()) && near(delayed.rx,c.rx));
    assert(near(delayed.portalBlur,c.portalBlur) && near(delayed.smoothing,c.smoothing));
    for (int t=251;t<=1200;t++) frame(t);
    auto end=frame(1201);
    assert(!m.moving() && same(end.body,sort) && same(end.plate,sort));
    assert(end.opacity==1 && end.zoom==1 && end.smoothing==0 && near(end.rx,34*f.density));
    assert(same(frame(60000).plate,sort) && !m.moving());

    // Independent channels for both anchors and the disclosure, only the
    // currently sampled channel schedules a follow-up frame.
    auto other=m.sample(f,{1021,179,1172,329},right,2,60001*ms);
    assert(same(other.source,group) && near(other.body.x(),1115.096f) && m.moving());
    assert(same(frame(60002).plate,sort) && !m.moving());
    f.home.menuKind=3;
    const Box options{275,250,845,730},rows{0,0,184,155};
    auto child=m.sample(f,options,rows,3,60003*ms);
    assert(child.body.height()<options.height() && child.smoothing==0 && m.moving());
    assert(same(frame(60004).plate,sort) && !m.moving());
    auto partial=m.sample(f,options,rows,3,60085*ms);
    assert(partial.body.height()>child.body.height() && partial.opacity>0);
    auto open=m.sample(f,options,rows,3,61100*ms);
    assert(!m.moving() && same(open.body,options) && near(open.rx,32*f.density));
    f.home.menuKind=1;
    auto changed=frame(62000);
    assert(same(changed.plate,sort));

    // Real descending widths below the layout size reverse the running
    // springs. A long idle gap must not skip the entire absorption.
    auto close=[&](Box rect,int t) { auto p=m.sample(f,rect,left,1,t*ms); check(p); return p; };
    auto first=close({408,185,1006,806},74000);
    assert(m.moving() && first.opacity>.9f && first.body.width()<sort.width());
    auto mid=close({560,242,951,646},74030);
    assert(mid.opacity<first.opacity && mid.body.width()<first.body.width());
    auto reversed=close({484,230,963,726},74030);
    assert(near(reversed.body.width(),mid.body.width()) && near(reversed.opacity,mid.opacity));
    assert(same(reversed.source,mid.source));
    assert(same(frame(75500).plate,sort) && !m.moving());

    // Either button can disappear without one native closing frame. The
    // shared plate then owns exactly the same oscillator until it lands.
    for (unsigned side:{1u,2u}) {
        auto footer=f;
        footer.home.menuKind=0;
        footer.home.menu={};
        MenuMotion tail;
        const Box rect=side==1 ? sort : more,layout=side==1 ? left : right;
        tail.sample(footer,rect,layout,side,0);
        const auto afterIdle=30000*ms;
        assert(!tail.advanceClose(footer,0,afterIdle).kind);
        assert(!tail.advanceClose(footer,3,afterIdle).kind);
        assert(!tail.advanceClose(footer,3-side,afterIdle).kind);
        auto wrong=footer; wrong.home.menuKind=3-side;
        assert(!tail.advanceClose(wrong,side,afterIdle).kind);
        wrong=footer; ++wrong.generation;
        assert(!tail.advanceClose(wrong,side,afterIdle).kind);
        wrong=footer; ++wrong.pid;
        assert(!tail.advanceClose(wrong,side,afterIdle).kind);
        wrong=footer; wrong.home.header[2-side].left+=4;
        assert(!tail.advanceClose(wrong,side,afterIdle).kind);
        wrong=footer; wrong.glass=0;
        assert(!tail.advanceClose(wrong,side,afterIdle).kind);
        wrong=footer; wrong.home.active=2;
        assert(!tail.advanceClose(wrong,side,afterIdle).kind);
        assert(!tail.moving());
        const auto at=[&](int t) {
            auto p=tail.advanceClose(footer,side,afterIdle+t*ms);
            check(p);
            assert(p.kind==side);
            return p;
        };
        const auto begin=at(0);
        assert(tail.moving() && tail.returning(footer,side) && same(begin.body,rect));
        assert(!tail.advanceClose(footer,side,afterIdle-1).kind);
        auto continuous=tail;
        for(int t=1;t<=250;++t) continuous.advanceClose(footer,side,afterIdle+t*ms);
        const auto half=at(100);
        assert(near(half.opacity,.590065f,.0001f) && near(half.source.width(),113.277f));
        assert(same(half.source,at(100).source));
        auto resume=tail;
        const auto reopen=resume.sample(footer,rect,layout,side,afterIdle+100*ms);
        assert(!resume.returning(footer,side) && same(reopen.source,half.source) && same(reopen.body,half.body));
        const auto nextTick=resume.sample(footer,rect,layout,side,afterIdle+101*ms);
        assert(nextTick.source.width()>half.source.width() && nextTick.body.width()<half.body.width());
        const auto peak=at(250);
        assert(near(peak.opacity,.069713f,.0001f) && near(peak.source.width(),272.223f));
        assert(peak.source.y()<group.y() && tail.moving());
        const auto dense=continuous.advanceClose(footer,side,afterIdle+250*ms);
        assert(near(dense.source.x(),peak.source.x()) && near(dense.source.y(),peak.source.y()));
        assert(near(dense.source.width(),peak.source.width()));
        assert(at(400).source.width()>group.width() && tail.moving());
        const auto landed=at(1200);
        assert(!tail.moving() && same(landed.source,group) && same(landed.plate,group));
        assert(same(landed.body,group) && landed.opacity==0 && landed.smoothing==0);
        assert(landed.zoom==1 && landed.portalBlur==0 && landed.lensHeight==0);
        assert(same(at(1300).source,group));
        auto next=tail.sample(footer,side==1 ? incoming : Box{1021,179,1172,329},
                              layout,side,afterIdle+1301*ms);
        assert(next.opacity==0 && same(next.source,group) && tail.moving());
    }

    // A new window, anchor pair or process may not reuse settled channels.
    f.generation++;
    assert(m.sample(f,incoming,left,1,75510*ms).opacity==0);
    frame(77000);
    f.home.header[1].left+=4; f.home.header[1].right+=4;
    assert(m.sample(f,incoming,left,1,77010*ms).opacity==0);
    frame(79000);
    f.pid++;
    assert(m.sample(f,incoming,left,1,79010*ms).opacity==0);
    auto original=f;
    f.home.header[1]={};
    assert(!m.sample(f,sort,left,1,80*ms).kind && !m.moving());
    f=original;
    f.viewerId=1;
    assert(!m.sample(f,sort,left,1,90*ms).kind);
    f=original; f.home.header[1]={1071,204,1158,270};
    assert(!m.sample(f,sort,left,4,100*ms).kind);
    assert(!m.sample(f,{0,0,INFINITY,500},left,1,100*ms).kind);
    assert(!m.sample(f,sort,{},1,100*ms).kind && !m.moving());

    // Optional native-world-trace rows, in recorded order: 12 right close
    // frames followed by 24 left open frames (including native overshoot).
    MenuMotion trace;
    trace.sample(f,more,right,2,0);
    trace.sample(f,more,right,2,1500*ms);
    Box rect,layout{};
    int n=0;
    MenuPaint final{};
    while (std::cin >> layout.right >> layout.bottom >> rect.left >> rect.top >> rect.right >> rect.bottom) {
        final=trace.sample(f,rect,layout,layout.height()>layout.width()?1:2,(1510+n*10)*ms);
        check(final);
        if (n==11) {
            // The recorded native width is already 44 units. The spring
            // has only consumed 110 ms and must not jump to its last frame.
            assert(final.opacity>.52f && final.opacity<.56f && trace.moving());
            auto tail=trace;
            auto footer=f;
            footer.home.menuKind=0;
            assert(same(tail.advanceClose(footer,2,1620*ms).source,final.source));
            auto recoil=tail.advanceClose(footer,2,1760*ms);
            assert(near(recoil.opacity,.069713f,.0001f) && recoil.source.y()<group.y());
            assert(same(tail.advanceClose(footer,2,2900*ms).source,group) && !tail.moving());
        }
        if (n==12) assert(final.opacity==0 && same(final.source,group) && near(final.body.x(),953.571f));
        ++n;
    }
    if (n) {
        assert(n==36 && final.opacity>.98f && final.body.width()>615);
        auto stable=trace.sample(f,rect,layout,1,4000*ms);
        assert(!trace.moving() && same(stable.plate,rect));
    }
    std::cout<<"Glasmio menu motion passed, "<<n<<" captured frames\n";
}
