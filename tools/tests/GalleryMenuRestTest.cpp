#include "gallery_menu_draw.h"
#include <cassert>
#include <cmath>
#include <iostream>

using namespace gallery;

// Synthetic display-list callback replay. The two anchors come from
// integer semantic bounds, while the filter matrix is subpixel accurate.
struct Replay {
    Footer f{};
    MenuDraw draw{};
    int canvas{};
    static constexpr float dp=3.10625f;
    static constexpr Box more{0,0,200,192};
    static constexpr Box rows{586,193,1158,740};

    explicit Replay(float pitch) {
        f.pid=17; f.generation=8; f.glass=f.home.active=1; f.density=dp;
        f.search={809,2408,983,2582};
        f.home.header[0]={891,186,1015,288};
        f.home.header[1]={909+pitch,204,997+pitch,270};
    }

    MenuPaint paint(int ms,Box b,Box layout,unsigned side) {
        const int64_t now=1000000000LL+ms*1000000LL;
        draw.header(f,now);
        float m[16]={dp,0,0,0,0,dp,0,0,0,0,1,0,b.left,b.top,0,1};
        Box padded{-96,-96,96+roundf(b.width()/dp),96+roundf(b.height()/dp)};
        const auto* shadow=draw.shadow(&canvas,f,padded,m,now);
        if (b.width()>600) assert(shadow && shadow->side==side);
        const auto* clip=draw.begin(&canvas,f,b,layout,now+1000);
        assert(clip && clip->side==side);
        const auto pose=clip->pose;
        const auto* filter=draw.filter(&canvas,f,b,layout,now+2000);
        assert(filter && filter->side==side && filter->pose.body.left==pose.body.left);
        draw.submitted(f,*filter);
        const Box ink{b.left+.1f*b.width(),b.top+.1f*b.height(),
                      b.right-.1f*b.width(),b.bottom-.1f*b.height()};
        const auto* group=draw.foreground(&canvas,f,ink,11,8,now+3000);
        if (filter->moving && b.width()>600) assert(group==filter);
        if (filter->moving && pose.opacity>.001f) {
            const auto layer=MenuContour::ink(pose,dp);
            assert(layer.zoom==pose.zoom && layer.opacity==pose.opacity);
            assert(layer.spread>=0 && layer.spread<=1.05f*dp);
        }
        return pose;
    }

    void rebound(bool undershoot) {
        // The rounded shadow can step from 202 to 199 to 200 dp.
        // The menu never closes and its action rows stay in the same window.
        for (int ms=0;ms<=3600;ms+=10) {
            const bool confirmed=ms<1400 || ms>=1480;
            f.home.menuKind=confirmed?2:0;
            f.home.menu=confirmed?rows:Box{};
            const float w=ms<240?621.f:ms<320?628.f:
                (undershoot && ms<360)?618.4f:ms<400?620.f:200*dp;
            const auto p=paint(ms,{1183-w,169,1183,169+.96f*w},more,2);
            if (ms>=400) {
                assert(p.body.width()>600 && p.body.height()>570);
                assert(p.opacity>.95f);
            }
        }
        assert(!draw.motion.moving());
    }

    void closeAndReopen() {
        f.home.menuKind=0;
        f.home.menu={};
        MenuPaint p{};
        for (int i=1;i<=12;++i) {
            const float t=i/12.f;
            const float w=dp*(200-156*t),h=dp*(192-148*t);
            const float right=1183-29*t,top=169+27*t;
            p=paint(3600+i*10,{right-w,top,right,top+h},more,2);
        }
        assert(p.opacity>.25f && p.opacity<.85f && p.plate.width()>160);
        // The resting icon after dismissal belongs to the shared header
        // and must never receive the last disappearing menu transform.
        const Box disk{1046,169,1183,306};
        float m[16]={dp,0,0,0,0,dp,0,0,0,0,1,0,disk.left,disk.top,0,1};
        const int64_t now=4724000000LL;
        assert(!draw.shadow(&canvas,f,{-96,-96,140,140},m,now));
        assert(!draw.begin(&canvas,f,disk,{0,0,44,44},now));
        assert(!draw.filter(&canvas,f,disk,{0,0,44,44},now));
        assert(HeaderPair::circle(f,disk)==2);
        f.home.menuKind=2; f.home.menu=rows;
        for (int ms=3730;ms<=4930;ms+=10)
            p=paint(ms,{561,169,1183,765},more,2);
        assert(p.opacity==1 && p.body.width()==622 && !draw.motion.moving());
    }

    // Android reports 520 dpi. The Flutter scene has a different logical
    // scale. Both menus finish above the original trigger's top edge.
    void interrupted(unsigned side) {
        f.density=3.25f;
        const Box target=side==1 ? Box{400,150,1021,920} : Box{561,150,1183,746};
        const Box layout=side==1 ? Box{0,0,200,248} : more;
        const Box row={target.left+25,target.top+25,target.right-25,target.bottom-25};
        const Box trigger=side==1 ? Box{860,179,1011,334.5f} : Box{1021,179,1172,329};
        const auto first=paint(0,trigger,layout,side);
        assert(first.opacity==0 && first.body.width()<80);
        const auto expanded=[&](int ms) {
            auto p=paint(ms,target,layout,side);
            if (ms>=580) {
                assert(fabsf(p.body.width()-target.width())<1);
                assert(fabsf(p.body.top-target.top)<1);
                assert(fabsf(p.body.bottom-target.bottom)<1);
            }
            return p;
        };
        for (int ms=10;ms<=1000;ms+=10) {
            if (ms==200) { f.home.menuKind=side; f.home.menu=row; }
            auto p=expanded(ms);
            assert(draw.coverage(f,1000002000LL+ms*1000000LL)&side);
            if (ms==80) assert(p.opacity>0 && p.opacity<1);
        }
        assert(!draw.motion.moving());
        const int64_t pause=2200000000LL;
        auto mask=draw.coverage(f,pause);
        assert(mask==3u);
        HeaderPair pair{};
        const Box left{885,169,1021,305}, right{1046,169,1183,305};
        for (unsigned s:{1u,2u}) {
            Box button=s==1 ? left : right;
            Box icon=s==1 ? Box{919,204,987,269} : Box{1108,204,1121,266};
            assert(draw.siblingGlyph(&canvas,f,icon,1,1,pause)==(s!=side));
            auto closed=draw;
            assert(closed.motion.advanceClose(f,side,pause).kind);
            assert(!closed.siblingGlyph(&canvas,f,icon,1,1,pause+100000000));
            assert(!draw.siblingGlyph(this,f,icon,1,1,pause));
            assert(!draw.siblingGlyph(&canvas,f,button,1,1,pause));
            assert(!draw.siblingGlyph(&canvas,f,icon,4,2,pause));
            Footer different=f;
            ++different.generation;
            assert(!draw.siblingGlyph(&canvas,different,icon,1,1,pause));
            different=f; different.home.menuKind=0;
            assert(!draw.siblingGlyph(&canvas,different,icon,1,1,pause));
            assert(pair.begin(&canvas,f,button,s,pause,mask)==(s==1));
            assert(pair.target.width()==HeaderPair::surface(f).width());
            if (s==1) assert(pair.confirm(&canvas,f,button,pause)==s);
            else assert(pair.reuse(&canvas,f,button,pause));
            assert(pair.obscuredIcon(&canvas,f,icon,1,1,pause)==bool(mask&s));
            assert(!pair.obscuredIcon(&canvas,f,icon,11,8,pause));
            assert(!pair.obscuredIcon(&canvas,f,button,1,1,pause));
            assert(!pair.obscuredIcon(this,f,icon,1,1,pause));
            assert(!pair.obscuredIcon(&canvas,f,icon,1,1,pause+9000000));
        }
        Footer other=f;
        ++other.generation;
        assert(!draw.coverage(other,pause));
        other=f; other.glass=0;
        assert(!draw.coverage(other,pause));
        // 2.42, 7.48 and 12.24 seconds in the December 29 clip. A retained
        // full-size paint after an idle interval is not a new launch.
        f.home.menuKind=0;
        f.home.menu={};
        // 5.206 s: the free button repaints before the retained popup.
        // Missing semantics and a stale row inset must not unmask the
        // native trigger beneath the open menu.
        draw.header(f,pause,3-side);
        assert(draw.coverage(f,pause)==mask);
        auto dismissed=draw;
        dismissed.header(f,pause+1,side);
        assert(dismissed.coverage(f,pause+2)==3 && dismissed.absorption.kind==side);
        dismissed.header(f,pause+1500000000,side);
        assert(!dismissed.coverage(f,pause+1500000001) && !dismissed.absorption.kind);
        other=f; other.home.menuKind=side; other.home.menu=row;
        other.home.menu.top+=19; other.home.menu.bottom+=19;
        assert(!MenuCandidate::matchesRows(other,target));
        assert(draw.coverage(other,pause)==mask);
        other.home.menuKind=3-side;
        assert(!draw.coverage(other,pause));
        other=f; ++other.pid;
        assert(!draw.coverage(other,pause));
        other=f;
        for (auto& anchor:other.home.header) { anchor.left+=4; anchor.right+=4; }
        assert(!draw.coverage(other,pause));
        const auto steady=expanded(1350);
        assert(steady.opacity==1 && steady.body.width()==target.width());
        assert(!draw.motion.moving());
        f.home.menuKind=side;
        f.home.menu=row;
        ++f.generation;
        auto rebound=expanded(1540);
        assert(rebound.opacity==1 && !draw.motion.moving());
        ++f.generation;
        auto* repaint=draw.filter(&canvas,f,target,{0,0,target.width(),target.height()},2700000000LL);
        assert(repaint && !repaint->moving && repaint->pose.opacity==1);
        // A closing paint may also be the first callback after an idle gap.
        f.home.menuKind=0;
        f.home.menu={};
        const auto closing=paint(2500,{target.left+22,target.top+7,target.right-8,
            target.bottom-(side==1 ? 32 : 21)},layout,side);
        assert(closing.opacity>.9f && closing.body.width()<target.width());
        // The native popup is now just a 44-unit button, still travelling
        // after the Glasmio surface has merged with the shared capsule.
        auto sibling=side==2 ? Box{885,169,1021,305} : Box{1046,169,1183,305};
        const int64_t t=3600000000LL;
        float m[16]={dp,0,0,0,0,dp,0,0,0,0,1,0,side==1 ? 824.7f : 991.2f,
            side==1 ? 226.9f : 220.6f,0,1};
        draw.shared(&canvas,f,HeaderPair::plate(f,sibling),3-side,t);
        for (Box logical:{layout,Box{0,0,44,44}}) {
            auto retained=draw;
            Box moving=screen(m,{0,0,44,44});
            assert(retained.tryDock(&canvas,f,moving,logical,t+10,MenuDraw::Clip));
            assert(retained.tryDock(&canvas,f,moving,logical,t+20,MenuDraw::Filter));
            assert(HeaderPair::circle(f,retained.dock.pose.source)==side);
            assert(!retained.tryDock(this,f,moving,logical,t+21,MenuDraw::Filter));
            retained.dock={};
            retained.base={};
            assert(retained.tryDock(&canvas,f,moving,logical,t+30,MenuDraw::Filter));
            assert(!retained.tryDock(&canvas,f,moving,logical,t+1000000000,MenuDraw::Clip));
            if (side==1) {
                // Tall sorting sheet, 2.269 s in the 15:19 video.
                const Box displaced{822,247,958,383};
                retained.dock={};
                assert(retained.tryDock(&canvas,f,displaced,logical,t+31,MenuDraw::Clip));
                assert(retained.tryDock(&canvas,f,displaced,logical,t+32,MenuDraw::Filter));
                assert(retained.dock.pose.source.x()==f.home.header[0].x());
                assert(retained.dock.pose.source.y()==f.home.header[0].y());
            }
            moving.left+=120; moving.right+=120;
            assert(!retained.tryDock(&canvas,f,moving,logical,t+40,MenuDraw::Filter));
        }
        const auto* tail=draw.shadow(&canvas,f,{-96,-96,140,140},m,t+10);
        assert(tail==&draw.dock && draw.docked(&canvas,f,screen(m,{0,0,44,44}),t+11));
        assert(HeaderPair::circle(f,tail->pose.source)==side);
        draw.dock.phase=MenuDraw::Filter;
        const Box glyph=side==1 ? Box{11,11.5f,33,32.5f} : Box{20,12,24,32};
        assert(draw.foreground(&canvas,f,screen(m,glyph),1,1,t+12)==tail);
        assert(!draw.foreground(this,f,screen(m,glyph),1,1,t+12));
        assert(!draw.foreground(&canvas,f,screen(m,glyph),11,8,t+12));
    }

    void handoff(unsigned side) {
        f.density=3.25f;
        const Box button=side==1 ? Box{885,169,1021,305} : Box{1046,169,1183,305};
        const Box sibling=side==2 ? Box{885,169,1021,305} : Box{1046,169,1183,305};
        float m[16]={dp,0,0,0,0,dp,0,0,0,0,1,0,button.left,button.top,0,1};
        const Box kernel{-96,-96,140,140};
        const auto plate=HeaderPair::plate(f,sibling);
        const Box disk{0,0,44,44};
        const Box layout=side==1 ? Box{0,0,200,248} : more;
        // Simulate the native 44-unit return tail with an intervening
        // bottom-bar pass. The tail lasts many frames, each independent.
        for (int i=0;i<42;i++) {
            const int64_t t=3000000000LL+i*10000000LL;
            draw.shared(&canvas,f,plate,3-side,t);
            assert(!draw.docked(&canvas,f,button,t+1));
            // Dec 29 14:20 clip: the shared surface has already been
            // painted when the last popup filter reaches the button.
            auto retained=draw;
            assert(!retained.tryDock(&canvas,f,button,disk,t+1,MenuDraw::Clip));
            assert(!retained.tryDock(&canvas,f,sibling,disk,t+3,MenuDraw::Clip));
            assert(!retained.tryDock(this,f,button,disk,t+3,MenuDraw::Clip));
            assert(!retained.tryDock(&canvas,f,button,{0,0,65,65},t+3,MenuDraw::Clip));
            assert(!retained.tryDock(&canvas,f,button,disk,t+20000000,MenuDraw::Clip));
            Footer next=f; ++next.generation;
            assert(!retained.tryDock(&canvas,next,button,disk,t+4,MenuDraw::Clip));
            for (Box logical:{layout,disk}) {
                auto frame=retained;
                if (logical.width()==44) {
                    assert(!frame.tryDock(&canvas,f,button,logical,t+5000,MenuDraw::Clip));
                    assert(!frame.tryDock(&canvas,f,button,logical,t+6000,MenuDraw::Filter));
                    continue;
                }
                if (i%2) assert(frame.tryDock(&canvas,f,button,logical,t+5000,MenuDraw::Clip));
                assert(frame.tryDock(&canvas,f,button,logical,t+6000,MenuDraw::Filter));
                const Box glyph=side==1 ? Box{11,11.5f,33,32.5f} : Box{20,12,24,32};
                assert(frame.foreground(&canvas,f,screen(m,glyph),1,1,t+7000)==&frame.dock);
                assert(!frame.foreground(&canvas,f,sibling,1,1,t+8000));
                assert(!frame.tryDock(&canvas,f,button,disk,t+8333333,MenuDraw::Clip));
                assert(!frame.tryDock(&canvas,f,sibling,disk,t+8333334,MenuDraw::Clip));
            }
            retained.shared(&canvas,f,plate,side,t+1);
            retained.sibling(&canvas,f,sibling,t+2);
            assert(!retained.tryDock(&canvas,f,button,disk,t+4,MenuDraw::Filter));
            assert(!retained.tryDock(&canvas,f,sibling,disk,t+8333333,MenuDraw::Clip));
            assert(retained.tryDock(&canvas,f,button,layout,t+8333334,MenuDraw::Filter));
            assert(draw.shadow(&canvas,f,kernel,m,t+6000000)==&draw.dock);
            assert(draw.docked(&canvas,f,button,t+6200000));
            assert(!draw.docked(&canvas,f,sibling,t+6200000));
            assert(!draw.docked(this,f,button,t+6200000));
            assert(!draw.docked(&canvas,f,button,t+24000000));
            Footer changed=f; changed.generation++;
            assert(!draw.docked(&canvas,changed,button,t+6200000));
        }
        const int64_t t=5000000000LL;
        draw.shared(&canvas,f,plate,3-side,t);
        m[12]-=8*dp;
        assert(!draw.shadow(&canvas,f,{-88,-96,148,140},m,t+1));
        assert(!draw.docked(&canvas,f,button,t+2));
        m[12]+=8*dp;
        assert(!draw.shadow(&canvas,f,kernel,m,t+20000000));
        assert(!draw.docked(&canvas,f,button,t+20000001));
    }
    // The free button is drawn first and the native popup is drawn after
    // the footer. Only one of those callbacks may submit the glass.
    void portal(unsigned side) {
        const Box layout=side==1 ? Box{0,0,200,248} : more;
        const Box target=side==1 ? Box{400,150,1021,920} : Box{561,150,1183,746};
        const Box trigger=side==1 ? Box{860,179,1011,334.5f} : Box{1021,179,1172,329};
        const auto group=HeaderPair::surface(f);
        constexpr int64_t ms=1000000;
        auto header=[&](int64_t t) {
            draw.nextPass();
            draw.header(f,t,3-side);
            draw.shared(&canvas,f,group,3-side,t+1);
            draw.headerPainted=draw.absorption.kind || !draw.coverage(f,t+1);
        };
        auto frame=[&](int64_t t,Box b) {
            header(t);
            auto* clip=draw.begin(&canvas,f,b,layout,t+100);
            assert(clip && clip->side==side);
            auto* d=draw.filter(&canvas,f,b,layout,t+200);
            assert(d && d->side==side);
            assert(!draw.usesHeader(*d,this,f,t+201));
            const bool reused=draw.usesHeader(*d,&canvas,f,t+201);
            assert(int(draw.headerPainted)+int(!reused)==1);
            draw.submitted(f,*d);
            return d->pose;
        };
        const auto first=frame(0,trigger);
        assert(first.source.width()==group.width() && first.opacity==0);
        const auto growing=frame(70*ms,target);
        assert(!draw.headerPainted && draw.coverage(f,71*ms)==3);
        const auto ink=MenuContour::ink(growing,dp);
        assert(ink.zoom>1.2f && ink.spread>0 && ink.opacity>0 && ink.opacity<1);
        f.home.menuKind=side;
        const auto steady=frame(1500*ms,target);
        assert(!draw.headerPainted && steady.opacity==1 && !MenuContour::ink(steady,dp).spread);
        f.home.menuKind=0;
        frame(1800*ms,{target.left+42,target.top+6,target.right-7,
            target.bottom-(side==1 ? 58.f:40.f)});
        assert(draw.motion.returning(f,side));
        frame(1850*ms,{target.left+150,target.top+24,target.right-24,
            target.bottom-(side==1 ? 204.f:141.f)});
        assert(draw.headerPainted && draw.absorption.kind==side);
        // 6.20 s. Only the displaced trigger survives. The capsule must
        // already contain both glyphs while the original one vanishes.
        header(1960*ms);
        assert(draw.headerPainted && draw.absorption.kind==side);
        const auto a=f.home.header[side-1];
        const float x=a.x()-70,y=a.y()+87,r=(side==1?11.f:2.f)*dp;
        const Box orphan{x-r,y-10*dp,x+r,y+10*dp};
        assert(draw.returningIcon(&canvas,f,orphan,1,1,1961*ms));
        assert(!draw.returningIcon(this,f,orphan,1,1,1961*ms));
        assert(!draw.returningIcon(&canvas,f,orphan,2,1,1961*ms));
        assert(!draw.returningIcon(&canvas,f,orphan,1,1,1980*ms));
        auto changed=f; ++changed.generation;
        assert(!draw.returningIcon(&canvas,changed,orphan,1,1,1961*ms));
        auto stale=draw;
        stale.header(changed,1962*ms,side);
        assert(!stale.absorption.kind && !stale.coverage(changed,1962*ms));
        header(2050*ms);
        assert(draw.absorption.source.width()>260 && draw.absorption.source.y()<group.y());
        header(3000*ms);
        assert(!draw.coverage(f,3000*ms) && !draw.absorption.kind && draw.headerPainted);
    }

    void albumsHeader(bool whole=false,bool returning=false) {
        // Albums keeps the same right-hand action as Photos, with no
        // neighbouring filter button. Test the icon and whole-disk bounds.
        f.home.selected=2;
        f.home.header[0]={};
        f.home.header[1]=whole ? Box{1046,169,1183,305} : Box{1071,204,1158,270};
        if (returning) {
            f.generation=0; f.frame=0x8000000au; f.home.active=3;
            f.panel={247,2417,762,2572};
            f.home.width=1220; f.home.height=2656; f.lens[0]=1;
            f.icons={2,0xff0a84ff,78,13};
            assert(!homeActive(f) && HeaderPair::returningAlbum(f) && MenuDraw::eligible(f));
            for (int i=0;i<9;i++) {
                auto bad=f;
                if (i==0) bad.home.active=0;
                if (i==1) bad.viewerId=5;
                if (i==2) bad.frame|=0x02000000u;
                if (i==3) bad.frame|=0x04000000u;
                if (i==4) bad.frame|=0x10000000u;
                if (i==5) bad.home.header[0]={891,186,1015,288};
                if (i==6) bad.icons.selected=1;
                if (i==7) bad.home.width=0;
                if (i==8) bad.home.menuKind=1;
                assert(!MenuDraw::eligible(bad) && !HeaderPair::valid(bad));
            }
        }
        const Box disk{1046,168.5f,1183,305.5f}, left{885,169,1021,305};
        const Box target{561,150,1183,747}, trigger{1021,179,1172,329};
        const auto plate=HeaderPair::surface(f);
        assert(fabsf(plate.x()-1114.5f)<1 && fabsf(plate.y()-237)<1);
        assert(fabsf(plate.width()-137)<2 && fabsf(plate.height()-plate.width())<1);
        assert(HeaderPair::circle(f,disk)==2 && !HeaderPair::circle(f,left));
        if (!returning) {
            HeaderPair handoff{};
            auto frame=f;
            assert(!handoff.incomingPhotos(&canvas,frame,disk,1,true));
            assert(!handoff.incomingPhotos(&canvas,frame,trigger,1,true));
            assert(!handoff.incomingPhotos(&canvas,frame,{885,155,1002,292},1,true));
            assert(HeaderPair::single(frame));
            assert(handoff.incomingPhotos(&canvas,frame,left,2,true));
            assert(handoff.begin(&canvas,frame,left,1,2));
            assert(fabsf(handoff.target.width()-298.5f)<2);
            frame=f;
            assert(handoff.incomingPhotos(&canvas,frame,left,3,false));
            assert(handoff.confirm(&canvas,frame,left,3)==1);
            frame=f;
            assert(handoff.incomingPhotos(&canvas,frame,disk,4,true));
            assert(handoff.reuse(&canvas,frame,disk,5));
            for (int test=0;test<6;++test) {
                frame=f;
                if (test==0) ++frame.generation;
                if (test==1) ++frame.pid;
                if (test==2) frame.home.menuKind=2;
                if (test==3) frame.home.active=2;
                assert(!handoff.incomingPhotos(test==4?static_cast<void*>(this):&canvas,frame,
                    disk,test==5?9000000:6,false));
                assert(HeaderPair::single(frame));
            }
        }
        assert(HeaderPair::circle(f,f.home.header[1])==(whole?2u:0u));
        assert(MenuCandidate::identify(f,target,more)==2);
        assert(MenuCandidate::identify(f,trigger,more)==2);
        assert(!MenuCandidate::identify(f,{400,150,1021,920},{0,0,200,248}));
        assert(!MenuCandidate::identify(f,{561,150,1183,797},{0,0,200,208}));
        auto wrong=f;
        wrong.home.selected=0;
        assert(!HeaderPair::circle(wrong,disk) && !MenuCandidate::identify(wrong,target,more));
        const auto first=paint(0,trigger,more,2);
        assert(draw.motion.moving() && first.kind==2 && first.opacity==0);
        assert(fabsf(first.source.width()-plate.width())<1 && fabsf(first.source.x()-plate.x())<1);
        f.home.menuKind=2;
        f.home.menu={586,175,1158,722};
        assert(MenuCandidate::matchesRows(f,target) && MenuCandidate::identify(f,target,more)==2);
        for (unsigned invalid:{1u,3u}) {
            wrong=f;
            wrong.home.menuKind=invalid;
            assert(!MenuCandidate::identify(wrong,target,more));
        }
        const auto steady=paint(1500,target,more,2);
        assert(!draw.motion.moving() && steady.opacity==1);
        assert(steady.body.width()==target.width() && steady.body.height()==target.height());
        constexpr int64_t t=2510000000LL;
        assert(draw.coverage(f,t)&2u);
        assert(!draw.siblingGlyph(&canvas,f,{919,204,987,269},1,1,t));
        // Only More is present on Albums. There is no sibling filter to
        // take over if Flutter swaps the closing popup for a local disk.
        auto landing=draw;
        auto page=f;
        const Box shrinking{660,150,1183,653};
        auto* firstClose=landing.filter(&canvas,page,shrinking,more,t);
        assert(firstClose && landing.motion.returning(page,2));
        landing.submitted(page,*firstClose);
        auto reference=landing.motion;
        for (int i=1;i<=11;++i) {
            const int64_t at=t+i*16000000LL;
            landing.nextPass();
            if (i==6 && !whole) page.home.menuKind=0;
            const float w=i<=4 ? 505.f-i*80.f : plate.width();
            const float h=w-(w-plate.width())*(8.f/156.f);
            const float shift=i<5 ? 0.f : (12-i)*8.f;
            Box projected{plate.right-w-shift,plate.top+shift,plate.right-shift,plate.top+h+shift};
            Box local=i==2 ? Box{0,0,w/dp,h/dp} : i<=5 ? more : Box{0,0,44,44};
            assert(!landing.tryDock(&canvas,page,projected,local,at,MenuDraw::Clip));
            if (i==7) {
                auto wrong=page; ++wrong.pid;
                assert(!landing.filter(&canvas,wrong,projected,local,at));
                assert(!landing.begin(this,page,projected,local,at));
                assert(!landing.filter(&canvas,page,projected,local,at+110000000));
                assert(!landing.filter(&canvas,page,left,local,at));
            }
            const bool withClip=i%3!=0;
            const auto expected=reference.advanceClose(page,2,at);
            if (withClip) {
                auto* clip=landing.begin(&canvas,page,projected,local,at);
                assert(clip && fabsf(clip->pose.body.width()-expected.body.width())<.1f);
            }
            assert(!landing.tryDock(&canvas,page,projected,local,at+1000,MenuDraw::Filter));
            auto* card=landing.filter(&canvas,page,projected,local,at+(withClip?1000:0));
            assert(card && card->moving && !landing.usesHeader(*card,&canvas,page,at+1000));
            assert(fabsf(card->pose.body.width()-expected.body.width())<.1f);
            assert(fabsf(card->pose.source.x()-expected.source.x())<.1f);
            assert(card->pose.smoothing>0 && card->pose.plate.width()>=.85f*plate.width());
            landing.submitted(page,*card);
        }
        // A new reveal before the rebound finishes must turn at the
        // last submitted size, not the full width of the previous panel.
        auto reopen=landing;
        reopen.nextPass();
        const Box rising{998,169,1183,351};
        const auto* up=reopen.filter(&canvas,page,rising,more,t+192000000);
        assert(up && up->moving && !reopen.motion.returning(page,2));
        assert(up->pose.body.width()<.5f*target.width());
        landing.nextPass();
        landing.header(page,t+192000000,2);
        assert(landing.absorption.kind==2 && landing.motion.returning(page,2));
        const auto continued=reference.advanceClose(page,2,t+192000000);
        assert(fabsf(landing.absorption.source.y()-continued.source.y())<.1f);
        landing.header(page,t+1500000000,2);
        assert(!landing.absorption.kind && !landing.coverage(page,t+1500000000));
        if (returning) {
            auto stale=f;
            ++stale.frame;
            assert(!draw.coverage(stale,t));
            assert(!draw.motion.advanceClose(stale,2,t+1).kind);
            assert(!homeActive(f) && !f.generation);
            f.home.menuKind=0;
            auto closing=draw.motion.advanceClose(f,2,t+2);
            assert(closing.kind==2 && draw.motion.returning(f,2));
            return;
        }
        // The process, generation and More anchor can all stay unchanged
        // across a page switch. The old single-button portal must not.
        const auto albums=f;
        f.home.selected=0;
        f.home.header[0]={891,186,1015,288};
        f.home.menuKind=0;
        f.home.menu={};
        draw.header(f,t+1);
        assert(!draw.coverage(f,t+2) && !draw.coverage(albums,t+2));
        assert(!draw.motion.advanceClose(f,2,t+3).kind);
        const auto photos=paint(1520,trigger,more,2);
        assert(photos.kind==2 && photos.opacity==0 && draw.motion.moving());
        assert(photos.source.width()==HeaderPair::surface(f).width() && photos.source.width()>260);
    }

    void unifiedHeader(unsigned first) {
        const auto plate=HeaderPair::surface(f);
        const auto button=[&](unsigned side,float size) {
            const Box anchor=f.home.header[side-1];
            const float r=size*.5f;
            return Box{anchor.x()-r,anchor.y()-r,anchor.x()+r,anchor.y()+r};
        };
        // Count backdrop submissions, not just the area of their union.
        // A pair clipped into left/right halves could pass an area test.
        for (unsigned active:{1u,2u}) for (unsigned mask:{0u,1u,2u,3u})
        for (int delay:{0,6700000,12000000}) for (float size:{122.f,137.f,151.f}) {
            f.home.active=active;
            if (active==2) assert(!homeActive(f) && !MenuDraw::eligible(f));
            HeaderPair pair{};
            draw.nextPass();
            unsigned samples=0;
            const auto paintButton=[&](unsigned side,Box b,int64_t now,unsigned coverage) {
                const bool fresh=pair.begin(&canvas,f,b,side,now,coverage);
                const auto bounds=pair.target;
                assert(bounds.left==plate.left && bounds.right==plate.right &&
                       bounds.top==plate.top && bounds.bottom==plate.bottom);
                float m[16]={dp,0,0,0,0,dp,0,0,0,0,1,0,b.left,b.top,0,1};
                const auto projected=screen(m,local(m,bounds));
                assert(fabsf(projected.left-plate.left)<.01f && fabsf(projected.right-plate.right)<.01f);
                if (pair.reuse(&canvas,f,b,now+1)) {
                    assert(!fresh);
                    draw.sibling(&canvas,f,b,now+1);
                } else {
                    assert(fresh && pair.confirm(&canvas,f,b,now+1)==side);
                    ++samples;
                    draw.shared(&canvas,f,bounds,side,now+1);
                }
            };
            const auto a=button(first,137), b=button(3-first,size);
            paintButton(first,a,0,mask);
            assert(!pair.newPass(&canvas,{219,2400,772,2583}));
            assert(!pair.newPass(this,{0,0,1220,2656}));
            auto next=f;
            ++next.generation;
            assert(!pair.sibling(&canvas,next,b,2));
            next=f; ++next.pid;
            assert(!pair.sibling(&canvas,next,b,2));
            next=f; next.home.header[1].right+=10;
            assert(!pair.sibling(&canvas,next,b,2));
            assert(!pair.sibling(this,f,b,2));
            paintButton(3-first,b,delay+2,3u^mask);
            assert(samples==1 && pair.painted==3 && pair.covered==(3u^mask));
            paintButton(3-first,button(3-first,size-4),delay+4,mask);
            assert(samples==1);
            assert(pair.newPass(&canvas,{0,0,1220,386}));
            assert(pair.newPass(&canvas,{0,0,1220,2656}));
            pair={};
            draw.nextPass();
            paintButton(3-first,b,delay+6,0);
            assert(samples==2);
            // No scene callback: repeating the outer button starts a pass.
            paintButton(3-first,b,delay+9,0);
            paintButton(first,a,delay+12,mask);
            assert(samples==3);
        }
        f.home.active=0;
        assert(!HeaderPair::circle(f,button(1,137)));
    }
};

int main() {
    Replay(161.5f).albumsHeader();
    Replay(161.5f).albumsHeader(true);
    Replay(161.5f).albumsHeader(false,true);
    Replay(161.5f).albumsHeader(true,true);
    std::cout<<"PASS: returning Albums glass and menu use one draw-only route, no viewer or old ticket\n";
    for (float pitch:{161.5f,162.f}) for (unsigned side:{1u,2u}) {
        Replay(pitch).interrupted(side);
        Replay(pitch).handoff(side);
        Replay(pitch).portal(side);
        Replay(pitch).unifiedHeader(side);
    }
    for (float pitch : {162.f,161.5f}) for (bool dip : {false,true}) {
        Replay replay(pitch);
        replay.rebound(dip);
        replay.closeAndReopen();
    }
    // The settings menu in the recording has two secondary labels.
    // It needs to bind even before the row descriptions become available.
    Replay sort(161.5f);
    assert(!MenuContour::triggerInk({400,150,1021,920},{464,199,796,270},1,1));
    assert(!MenuCandidate::identify(sort.f,{400,150,1021,795},{0,0,200,248}));
    assert(!MenuCandidate::identify(sort.f,{561,169,1183,939},{0,0,200,248}));
    MenuPaint p{};
    for (int ms=0;ms<=1200;ms+=10) {
        if (ms==120) {
            sort.f.home.menuKind=1;
            sort.f.home.menu={425,175,996,895};
        }
        p=sort.paint(ms,{400,150,1021,920},{0,0,200,248},1);
    }
    assert(p.body.width()==621 && p.body.height()==770 && p.opacity==1);
    std::cout<<"PASS: menu rebound, subtitles, mixed DPI, retained repaint, dismissal and paired icon handoff\n";
}
