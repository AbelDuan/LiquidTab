#pragma once
#include "folder_resize_resolver.h"
#include <atomic>
#include <cmath>
#include <cstdio>

namespace home_folder_resize {
struct Span {
 int64_t x=0,y=0;
 bool valid()const{return x>=1&&x<=64&&y>=1&&y<=64;}
 bool operator==(Span b)const{return x==b.x&&y==b.y;}
 unsigned style()const{return x==1?(y==1?0:2):y==1?1:x>=4&&y==2?4:3;}
 Span preset()const{
  constexpr Span sizes[]={{1,1},{2,1},{1,2},{2,2},{4,2}};
  return sizes[style()];
 }
 bool custom()const{return valid()&&!(*this==preset());}
};
struct Delta {double x,y;};
static Delta extension(Span size,double cw,double ch){
 if(!size.custom()||!(cw>1&&ch>1&&cw<8192&&ch<8192))return {};
 auto native=size.preset();
 return {(size.x-native.x)*cw,(size.y-native.y)*ch};
}
// Only the native frame can have spare space. All icons share the same
// pitch and the same inset on all four sides of the painted folder.
struct Grid {
 Span axes{};
 double side=0,gap=0,edge=0;
 double width()const{return 2*edge+side+(axes.x-1)*(side+gap);}
 double height()const{return 2*edge+side+(axes.y-1)*(side+gap);}
 static Grid fit(Span size,double w,double h,double side,double ratio,Span native={},Span bounds={}){
  if(!size.custom()||!(w>1&&h>1&&w<65536&&h<65536&&side>1&&side<8192&&ratio>=0&&ratio<=1))return {};
  // Very large grids must not allocate an unbounded list of animation
  // controllers. Increase the target pitch smoothly at the capacity limit
  // instead of snapping back to the tiny built-in preview.
  ratio=std::clamp(ratio,.14,.25);
  constexpr int looseLimit=84;
  const int limit=native.y==2?looseLimit:128;
  double floorSide=std::sqrt(w*h/limit)/(1+ratio);
  if(floorSide>side*2.5)return {};
  const double t=std::min(std::max(side,floorSide),std::min(w,h)*.8);
  const double gap=t*ratio,pitch=t+gap;
  const double margin=std::max(4.,.24*t);
  auto estimate=[&](double length,int64_t span){
   if(span==1)return 1;
   return std::clamp(int((length-2*margin+gap)/pitch+.5),2,64);
  };
  auto preset=size.preset();
  const int cx=estimate(w,size.x),cy=estimate(h,size.y);
  if(cx*cy>160)return {};
  Grid best;
  double cost=1e30;
  // A single outer edge can be pinned by translating the complete frame.
  // Opposite edges need the frame to fill that axis, so include the
  // boundary pitches and nearby icon counts in the same fit.
  const bool known=bounds.valid()&&size.x<=bounds.x&&size.y<=bounds.y;
  const bool fullX=known&&size.x==bounds.x,fullY=known&&size.y==bounds.y;
  const bool constrained=fullX||fullY;
  const int radius=constrained?2:1;
  const double minSide=(constrained?.70:.76)*t,maxSide=1.17*t;
  const double minGap=(constrained?.06:.085)*t,maxGap=(constrained?.48:.40)*t;
  constexpr double tolerance=.12;
  double bestMiss=1e30;
  bool balanced=false;
  for(int x=std::max(1,cx-radius);x<=std::min(64,cx+radius);++x){
   if((x==1)!=(size.x==1))continue;
   if(native.valid()&&(size.x==preset.x?x!=native.x:x<=native.x))continue;
   for(int y=std::max(1,cy-radius);y<=std::min(64,cy+radius);++y){
    if((y==1)!=(size.y==1)||x*y>limit||x*y<3)continue;
    if(native.valid()&&(size.y==preset.y?y!=native.y:y<=native.y))continue;
    auto consider=[&](double p){
     if(!(p>0&&p<=maxSide+maxGap))return;
     double a=w-(x-1)*p,b=h-(y-1)*p,z=std::min(a,b);
     const bool even=a-z<=w*tolerance+1e-6&&b-z<=h*tolerance+1e-6;
     const double miss=(fullX?a-z:0)+(fullY?b-z:0);
     if(miss>bestMiss+1e-6||z<=8)return;
     double mismatch=std::abs(a-b);
     const double low=std::max(minSide,p-maxGap);
     const double high=std::min({maxSide,p-minGap,z-8.});
     if(high<low)return;
     const double s=std::clamp((10*t+6*(p-gap)+2*(z-2*margin))/18.,low,high);
     auto sq=[](double v){return v*v;};
     double score=10*sq(s-t)+6*sq(p-s-gap)+2*sq(z-s-2*margin)+
                  .8*sq(mismatch)+.08*t*mismatch;
     // Near the controller limit, avoid collapsing the dense layout to
     // the exact same capacity as the loose one.
     if(constrained&&native.y==3&&floorSide>side&&x*y<=looseLimit)score+=3*t*t;
     if(miss<bestMiss-1e-6||(even!=balanced?even:score<cost)){
      best={{x,y},s,p-s,(z-s)*.5};
      bestMiss=miss;
      balanced=even;
      cost=score;
     }
    };
    // Check the exact full-frame solution and the least-squares minimum
    // on either side of it. Constant work, no iteration over icon records.
    if(x!=y){
     consider((w-h)/(x-y));
     consider((w*(1-tolerance)-h)/(x-y));
     consider((w-h*(1-tolerance))/(x-y));
    }
    int diff=x-y;
    for(unsigned axis=0;axis<2;++axis){
     int k=axis?y-1:x-1;
     double b=(axis?h:w)-k*pitch-t-2*margin;
     double cross=2*k-6,den=6+2*k*k+.8*diff*diff-cross*cross/18.;
     consider(pitch+(2*k*b+.8*diff*(w-h-diff*pitch)-cross*b/9.)/den);
    }
    consider(std::min(w/(x+.22),h/(y+.22)));
    if(constrained){
     // Feasible endpoints from the minimum inset and the side/gap bounds.
     auto upper=[&](double length,int n){
      double cap=(length-8.+maxGap)/n;
      return n>1?std::min(cap,(length-8.-minSide)/(n-1)):cap;
     };
     consider(minSide+minGap+1e-7);
     consider(std::min({maxSide+maxGap,upper(w,x),upper(h,y)})-1e-7);
    }
   }
  }
  return best;
 }
};
// Native grid dimensions are sampled once per layout, never from a screen
// estimate or by walking the hierarchy. No managed reference is retained.
struct WorkspaceGrid {
 Span cells{};
 double cw=0,ch=0;
 Span bounds(double w,double h)const{return w==cw&&h==ch?cells:Span{};}
};
static thread_local WorkspaceGrid workspace{};
struct Trim {Delta start{},end{};};
static Trim frameTrim(Span bounds,Span cell,Span size,double dx,double dy){
 auto leading=[](int64_t n,int64_t pos,int64_t extent,double extra){
  if(n>extent&&pos>=0&&pos<=n-extent){
   if(!pos)return 0.;
   if(pos==n-extent)return extra;
  }
  return extra*.5;
 };
 Delta start{leading(bounds.x,cell.x,size.x,dx),leading(bounds.y,cell.y,size.y,dy)};
 return {start,{dx-start.x,dy-start.y}};
}
// A single icon measurement per native template on the UI thread.
struct Metrics {
 double cw=0,ch=0,insetX=0,insetY=0,side=0,ratio=0;
 Span native{},last{};
 Grid grid{};
 Span bounds{};
 Grid get(Span span){
  auto screen=workspace.bounds(cw,ch);
  if(!(last==span&&bounds==screen)){
   last=span;bounds=screen;
   grid=Grid::fit(span,span.x*cw-insetX,span.y*ch-insetY,side,ratio,native,bounds);
  }
  return grid;
 }
};
static thread_local Metrics measurements[5][2]{};
// The sheet gets an independent controller. Its editable copy can
// change type without changing the live desktop or its measured metrics.
static constexpr unsigned denseRow=7,looseRow=8;
static bool extraRow(uintptr_t index){return index==denseRow||index==looseRow;}
static bool hasDensity(Span size){return size.valid()&&size.x>1&&size.y>1;}
#include "folder_sheet_grid.h"
struct SheetPreview {
 Span size{};
 uintptr_t id=0;
 unsigned row=0;
};
static thread_local SheetPreview previewChoice{};
// Class identities are resolved anew for each image. Only retain the two
// original counts, never a moving heap address or mutable per-folder state.
struct TemplateAxes {
 std::atomic<uint32_t> value{};
 void record(unsigned cid,Span native){
  auto bits=(cid<<12)|(unsigned(native.x-1)<<6)|unsigned(native.y-1);
  if(value.load(std::memory_order_relaxed)!=bits)value.store(bits,std::memory_order_relaxed);
 }
 Span get(unsigned cid)const{
  auto bits=value.load(std::memory_order_relaxed);
  if(!bits||(bits>>12)!=cid)return {};
  return {1+int((bits>>6)&63),1+int(bits&63)};
 }
};
static TemplateAxes templates[12]{};
struct Frame {uintptr_t x[31],flags;struct {double d,hi;} q[32];};
static_assert(sizeof(Frame)==768);
template<class T=uintptr_t> static inline T read(uintptr_t p){
 T a;memcpy(&a,reinterpret_cast<const void*>(p),sizeof a);return a;
}
template<class T> static inline void put(uintptr_t p,T a){
 memcpy(reinterpret_cast<void*>(p),&a,sizeof a);
}
static inline int64_t snap(double value,double step){
 if(!(step>1&&step<8192&&value>-65536&&value<65536))return 0;
 return value<step?1:int64_t(value/step+0.5);
}
// Only initialize a fresh object in the mutator's allocation buffer. The next
// instruction transfers it to the original managed path and its write barrier.
static uintptr_t allocate(uintptr_t* top,uintptr_t end,uint64_t tag,Span size,uintptr_t nil){
 auto start=*top;
 if(!size.valid()||!start||(start&7)||end<=start||end-start<=32)return 0;
 put(start,tag);put(start+8,size);
 put(start+24,uint64_t(uint32_t(nil))*0x100000001ull);
 __atomic_store_n(top,start+32,__ATOMIC_RELEASE);
 return start+1;
}
struct Context {
 const Sites& sites;
 uintptr_t base;
 Frame& f;
 uintptr_t fp()const{return f.x[29];}
 bool object(uintptr_t a)const{
  return (a&1)&&a!=f.x[22]&&uint32_t(a)>65535&&(a>>32)==uint32_t(f.x[28]);
 }
 uintptr_t ref(uintptr_t a,unsigned offset)const{
  if(!object(a))return 0;
  auto p=(f.x[28]<<32)|read<uint32_t>(a+offset);
  return object(p)?p:0;
 }
 Span span(uintptr_t a)const{
  if(!object(a)||(read<uint32_t>(a-1)>>12)!=(sites.tag>>12))return {};
  return read<Span>(a+7);
 }
 Span event(uintptr_t parent)const{
  if(!parent)return {};
  auto e=ref(read(parent-24),0x13);
  return span(ref(e,sites.eventSpan));
 }
 Span model(uintptr_t controller)const{
  auto info=ref(controller,0x83);
  if(!info||read<int64_t>(info+0x47)!=-100)return {};
  if(extraRow(previewChoice.row)&&read<uint32_t>(controller+0x87)==uint32_t(f.x[22]+0x20)&&
     read(info+7)==previewChoice.id)return previewChoice.size;
  return read<Span>(info+0x1f);
 }
 uintptr_t parent(uintptr_t frame,uintptr_t expected)const{
  if(!frame||!expected||read(frame+8)!=base+expected)return 0;
  auto next=read(frame);
  return next>frame&&next-frame<=4096&&!(next&7)?next:0;
 }
 uintptr_t resizing(uintptr_t frame)const{
  auto p=parent(frame,sites.resize[0]);return p?p:parent(frame,sites.resize[1]);
 }
 // Distinguish per-folder strategies from cached global templates. Resolve the
 // owner only while the validated call chain is live, including after restart.
 Span preview(bool padding)const{
  auto big=padding?parent(fp(),sites.padding):fp();
  return owner(parent(big,sites.reset));
 }
 Span changeTarget(uintptr_t change,uintptr_t controller)const{
  if(auto end=resizing(change))return event(end);
  if(auto drag=parent(parent(change,sites.changeDuringDrag),sites.animUpdate))
   return span(ref(read(drag-8),sites.eventSpan));
  return model(controller);
 }
 Span owner(uintptr_t reset,uintptr_t* source=nullptr)const{
  // Only pass the owner up the current stack. Events supply the requested
  // size, while the controller still owns the workspace coordinates.
  auto capture=[&](uintptr_t controller){
   if(source)*source=controller;
   return controller;
  };
  if(auto recount=parent(reset,sites.recount)){
   if(auto p=parent(recount,sites.load)){
    auto controller=capture(read(p-8));
    if(auto change=parent(parent(p,sites.loadItems),sites.changeLoad))
     if(read(change-48)==controller)return changeTarget(change,controller);
    return model(controller);
   }
   if(auto p=parent(recount,sites.drop))return model(capture(read(p-16)));
  }
  if(auto p=parent(reset,sites.update))return model(capture(read(p-8)));
  if(auto p=parent(reset,sites.noLabel))return model(capture(read(p-8)));
  if(auto p=parent(reset,sites.reflow))return model(capture(read(p-16)));
  auto ctor=parent(parent(reset,sites.baseCtor),sites.bigCtor);
  if(!ctor)return {};
  uintptr_t factory=0;
  for(unsigned k=0;k<sites.factories&&!factory;k++)factory=parent(ctor,sites.factory[k]);
  if(auto p=parent(factory,sites.end)){if(source)capture(read(p-8));return event(p);}
  if(auto p=parent(factory,sites.thresholdAnim))return model(capture(read(p-8)));
  if(auto p=parent(parent(factory,sites.typeAnim),sites.animUpdate)){
   if(source)capture(read(p-16));
   return span(ref(read(p-8),sites.eventSpan));
  }
  if(auto p=parent(factory,sites.init))return model(capture(read(p-16)));
  if(auto p=parent(factory,sites.change))return changeTarget(p,capture(read(p-48)));
  return {};
 }
 bool propose(){
  auto state=read(fp()-8),cell=ref(state,0x93),current=ref(state,0x1b);
  auto info=ref(ref(state,0x17),7);
  if(!info||read<int64_t>(info+0x47)!=-100||!cell)return false;
  auto old=span(current);
  if(!old.valid())return false;
  Span desired{snap(read<double>(fp()-64),read<double>(cell+7)),
               snap(read<double>(fp()-48),read<double>(cell+15))};
  if(!desired.valid()||span(f.x[0])==desired)return false;
  auto next=current;
  if(!(desired==old)){
   auto thread=f.x[26];
   next=allocate(reinterpret_cast<uintptr_t*>(thread+96),read(thread+104),sites.tag,desired,f.x[22]);
   if(!next)next=current;
  }
  // Native bounds, RTL, make-empty-cells and cancel logic still run below.
  f.x[0]=next;return true;
 }
 unsigned templateIndex(uintptr_t s)const{
  if(!object(s))return sites.factories;
  auto cid=read<uint32_t>(s-1)>>12;
  for(unsigned j=0;j<sites.factories;j++)if(cid&&cid==sites.cid[j])return j;
  return sites.factories;
 }
 // The seven native choices keep their meanings. The two extra indices
 // only exist in the scroll view and selected index, never in a Dart
 // collection, a folder type or a database record.
 bool seven(uintptr_t list)const{return object(list)&&read<uint32_t>(list+11)==14;}
 bool sevenChoices(uintptr_t context)const{
  return seven(ref(context,0x17))&&seven(ref(context,0x1b))&&seven(ref(ref(context,15),0x1f));
 }
 Span sheetSize(uintptr_t sheet)const{
  auto info=ref(sheet,0x3b);
  if(!info||read<int64_t>(info+0x47)!=-100||!seven(ref(sheet,0x1f)))return {};
  Span size=read<Span>(info+0x1f);
  return hasDensity(size)?size:Span{};
 }
 unsigned selectedRow(uintptr_t sheet)const{
  auto index=ref(sheet,0x2b);
  auto value=index?read<uint32_t>(index+0x13):~0u;
  return (value&1)?~0u:value/2;
 }
 // The selector's physical order can change. Resolve indices by the
 // unboxed item type consumed by select(), once per sheet interaction.
 int templateRow(uintptr_t sheet,Span size,uintptr_t row)const{
  if(!hasDensity(size)||!extraRow(row))return -1;
  auto choices=ref(sheet,0x1f),items=ref(choices,15);
  if(!seven(choices)||!items||read<uint32_t>(items+11)<14)return -1;
  auto pair=size.style()==4?sites.wide:sites.square;
  int slots[]={-1,-1};
  for(int i=0;i<7;i++){
   auto item=ref(items,15+i*4);
   if(!item)return -1;
   auto type=read(item+0x13);
   for(int j=0;j<2;j++)if(type==pair[j]){
    if(slots[j]!=-1)return -1;
    slots[j]=i;
   }
  }
  return slots[0]>=0&&slots[1]>=0?slots[row==denseRow]:-1;
 }
 unsigned mappedRow(uintptr_t sheet,uintptr_t row)const{
  int slot=templateRow(sheet,sheetSize(sheet),row);
  // A closing sheet may already have lost its model. Its remaining
  // rows still need an in-range image while Flutter removes them.
  return slot>=0?unsigned(slot):0;
 }
 void rememberRow(uintptr_t sheet,Span size,uintptr_t row){
  previewChoice={};
  if(size.custom()&&hasDensity(size)&&extraRow(row))
   previewChoice={size,read(ref(sheet,0x3b)+7),unsigned(row)};
 }
 // Keep the original tile widget, gesture, outline and accessibility
 // wrapper. The two-character names belong to semantics, not its child.
 void sheetSemantics(uintptr_t index){
  constexpr size_t bytes=32;
  if(!extraRow(index)||!f.x[26]||!sites.labelTag)return;
  auto top=reinterpret_cast<uintptr_t*>(f.x[26]+96);
  auto start=*top,end=read(f.x[26]+104);
  if(!start||(start&7)||end<=start||end-start<=bytes||!object(start+1))return;
  auto label=start+1;
  put(start,uint64_t(sites.labelTag|0x200));
  put(start+8,uint64_t(4)); // Smi length, zero hash
  memset(reinterpret_cast<void*>(start+16),0,16);
  memcpy(reinterpret_cast<void*>(start+16),index==denseRow?u"密集":u"宽松",4);
  __atomic_store_n(top,start+bytes,__ATOMIC_RELEASE);
  put(fp()-40,label);put(fp()-48,label);
 }
 #include "folder_sheet_artwork.h"
 #include "folder_sheet_heading.h"
 bool editor(Role role){
  switch(role){
   case SheetRestore:{
    auto sheet=f.x[0],row=f.x[1];
    auto size=sheetSize(sheet);
    if(size.valid()){
     auto type=read(ref(sheet,0x3b)+15);
     auto pair=size.style()==4?sites.wide:sites.square;
     auto choice=type==pair[1]?denseRow:looseRow;
     int native=templateRow(sheet,size,choice);
     if(type==pair[choice==denseRow]&&native>=0&&row==unsigned(native))f.x[1]=choice;
    }
    rememberRow(sheet,size,f.x[1]);
    break;
   }
   case SheetCount:{
    auto sheet=ref(f.x[2],15);
    if(f.x[5]==14&&templateRow(sheet,sheetSize(sheet),denseRow)>=0&&seven(ref(sheet,0x23))&&
       seven(ref(sheet,0x27))&&seven(ref(f.x[2],0x1b)))f.x[5]=18;
    break;
   }
   case SheetAsset:
    // The tap closure has already captured its true (tagged) index.
    if((f.x[1]==2*denseRow||f.x[1]==2*looseRow)&&sevenChoices(f.x[0]))
     f.x[1]=2*mappedRow(ref(f.x[0],15),f.x[1]/2);
    break;
   case SheetIdentifier:
    // Keep x4 as-is for the following selected-index comparison.
    if(extraRow(f.x[4])&&sevenChoices(read(fp()-8))){put(fp()-32,uintptr_t(0));return true;}
    break;
   case SheetLabel:
    if(extraRow(f.x[6])&&sevenChoices(f.x[2]))f.x[6]=mappedRow(ref(f.x[2],15),f.x[6]);
    break;
   case SheetHeading:mountHeading();break;
   case SheetValue:return selectHeading();
   case SheetArtwork:sheetArtwork();break;
   case SheetLoader:return sheetLoader();
   case SheetSemantics:{
    auto tag=read<uint32_t>(f.x[2]+15);
    if((tag==2*denseRow||tag==2*looseRow)&&sevenChoices(ref(f.x[2],11)))sheetSemantics(tag/2);
    break;
   }
   case SheetPrevious:
    if(extraRow(f.x[3])&&seven(f.x[2]))f.x[3]=mappedRow(read(fp()-8),f.x[3]);
    break;
   case SheetSelected:{
    auto sheet=read(fp()-8),row=f.x[3];
    auto size=sheetSize(sheet);
    rememberRow(sheet,size,row);
    // Only the physical list lookup uses the alias. The original
    // comparison, reactive value setter and scroll position use 7/8.
    if(extraRow(row)&&seven(ref(sheet,0x1f))){
     put(fp()-56,uintptr_t(mappedRow(sheet,row)));return true;
    }
    break;
   }
   case SheetConfirm:
    // Choosing the matching native template still changes the span.
    if(f.x[1]==f.x[3]&&selectedRow(f.x[0])<denseRow&&sheetSize(f.x[0]).custom()&&
       templateRow(f.x[0],sheetSize(f.x[0]),denseRow)>=0){
     setEqual(false);return true;
    }
    break;
   default:break;
  }
  return false;
 }
 // Preserve a custom span only for a virtual choice. Keep the paired
 // template behavior on launchers without the verified seven-slot list.
 bool keepEditedSpan(){
  auto caller=parent(fp(),sites.editCaller);
  if(!sites.active(EditSpan)||!caller)return false;
  auto ctx=read(fp()-40),copy=ref(ctx,0xf),info=ref(ctx,0x13);
  if(!info||!copy||copy==info||read(info+7)!=read(copy+7)||
     read<int64_t>(info+0x47)!=-100||read<int64_t>(copy+0x47)!=-100)return false;
  Span size=read<Span>(info+0x1f);
  if(!size.custom()||size.x==1||size.y==1)return false;
  auto preset=size.preset();
  auto pair=size.style()==4?sites.wide:sites.square;
  auto from=read(info+0xf),to=read(fp()-32);
  if(sites.active(SheetRestore)){
   auto sheet=read(caller-8);
   if(sheetSize(sheet).valid()){
    auto row=selectedRow(sheet);
    if(!extraRow(row)||ref(sheet,0x3b)!=info||ref(sheet,0x37)!=copy||to!=pair[row==denseRow])return false;
   }
  }
  if(!pair[0]||read(copy+0xf)!=to||
     !((from==pair[0]&&to==pair[1])||(from==pair[1]&&to==pair[0]))||
     read<int64_t>(fp()-48)!=preset.x||int64_t(f.x[0])!=preset.y)return false;
  put(fp()-48,size.x);f.x[0]=size.y;
  return true;
 }
 Grid sheetGrid(Span size,Span native,double cw,double ch,double boxW,double boxH,double side,double ratio)const{
  const bool dense=native.y==3;
  if(!extraRow(previewChoice.row)||!(size==previewChoice.size)||dense!=(previewChoice.row==denseRow)||
     !(boxW>1&&boxH>1))return {};
  // Use a copy: resizing the sheet must not change the desktop's last
  // snapped target. On the first preview of the other density borrow
  // only the measured frame and use the sheet's native icon proportion.
  auto m=measurements[size.style()][dense];
  if(m.cw!=cw||m.ch!=ch||!(m.native==native)){
   m=measurements[size.style()][!dense];
   if(m.cw!=cw||m.ch!=ch)return {};
   auto preset=size.preset();
   m.side=side*std::min((preset.x*cw-m.insetX)/boxW,(preset.y*ch-m.insetY)/boxH);
   m.native=native;m.last={};m.ratio=ratio;
  }
  auto g=m.get(size);
  if(!g.axes.valid())return {};
  const double scale=std::min(boxW/g.width(),boxH/g.height());
  if(!(scale>0&&scale*g.side>1))return {};
  g.side*=scale;g.gap*=scale;g.edge*=scale;
  return g;
 }
 void gridMetrics(){
  workspace={};
  auto config=f.x[0];
  if(!object(config))return;
  auto bounds=read<Span>(config+0x1b);
  auto cw=read<double>(config+0x2b),ch=read<double>(config+0x33);
  if(bounds.valid()&&cw>1&&ch>1&&cw<8192&&ch<8192&&cw==read<double>(fp()-32))
   workspace={bounds,cw,ch};
 }
 Trim trim(uintptr_t info,Span size,double cw,double ch,double dx,double dy)const{
  auto screen=workspace.bounds(cw,ch);
  Span cell{-1,-1};
  if(screen.valid()&&info&&read<int64_t>(info+0x47)==-100)
   cell=read<Span>(info+0x37);
  return frameTrim(screen,cell,size,std::max(0.,dx),std::max(0.,dy));
 }
 void body(){
  auto big=parent(fp(),sites.padding);
  uintptr_t controller=0;
  auto size=owner(parent(big,sites.reset),sites.active(GridMetrics)?&controller:nullptr);
  auto s=f.x[2];
  if(!size.custom()||!object(s)||s!=read(fp()-8))return;
  // The edit sheet uses its own miniature dimensions, not desktop cells.
  bool sheet=read<uint32_t>(s+0x43)==uint32_t(f.x[22]+0x20);
  if(sheet&&(!sites.active(SheetRestore)||!extraRow(previewChoice.row)))return;
  double cw=read<double>(fp()-32),ch=read<double>(fp()-40);
  const auto extra=extension(size,cw,ch);
  if(!extra.x&&!extra.y)return;
  double w=read<double>(s+15)+extra.x,h=read<double>(s+23)+extra.y;
  if(!(w>1&&h>1&&w<65536&&h<65536))return;
  auto left=read<double>(s+0x6f),top=read<double>(s+0x77);
  auto j=templateIndex(s);
  Grid grid;
  if(sites.length==Count&&j<sites.factories&&read(big-8)==s){
   auto nx=read(big-sites.colSpill),ny=read(big-sites.rowSpill);
   if(nx<64&&ny<64){
    Span native{int64_t(nx+1),int64_t(ny+1)};
    double side=read<double>(s+0x4f),mini=read<double>(s+0x5f),mg=read<double>(s+0x8f);
    double gx=read<double>(s+0x7f),gy=read<double>(s+0x87);
    // A partially updated strategy must not publish new list limits.
    if(native.x*native.y<=64&&side>1&&side<8192&&mini>0&&mg>=0&&
       read<double>(s+0x57)==side&&read<double>(s+0x67)==mini&&
       std::abs(2*mini+mg-side)<.00001&&gx>=0&&gy>=0&&left>=0&&top>=0&&
       std::abs(w-extra.x-(side+nx*(side+gx)+2*left))<.01&&
       std::abs(h-extra.y-(side+ny*(side+gy)+2*top))<.01){
     templates[j].record(sites.cid[j],native);
     const double gap=nx&&ny?std::min(gx,gy):nx?gx:gy;
     if(sheet){
      grid=sheetGrid(size,native,cw,ch,w-extra.x,h-extra.y,side,gap/side);
     }else{
      auto& m=measurements[size.style()][ny>=2&&size.x>1&&size.y>1];
      double ix=size.x*cw-w,iy=size.y*ch-h;
      if(m.cw!=cw||m.ch!=ch||m.insetX!=ix||m.insetY!=iy||m.side!=side||
         m.ratio!=gap/side||!(m.native==native))
       m={cw,ch,ix,iy,side,gap/side,native};
      grid=m.get(size);
     }
     if(grid.axes.valid()){
      if(!sheet&&controller){
       // calItemSize centers (available - body - label) / 2. Adjust only
       // its two local operands. The actual cells, label and hit grid
       // keep their native dimensions, including the no-label layout.
       auto t=trim(ref(controller,0x83),size,cw,ch,w-grid.width(),h-grid.height());
       if(t.start.x!=t.end.x)put(fp()-32,cw+(t.start.x-t.end.x)/size.x);
       if(t.start.y!=t.end.y)put(fp()-40,ch+(t.start.y-t.end.y)/size.y);
      }
      w=grid.width();h=grid.height();
      double smallGap=mg*grid.side/side,small=(grid.side-smallGap)*.5;
      put(s+0x4f,grid.side);put(s+0x57,grid.side);
      put(s+0x5f,small);put(s+0x67,small);put(s+0x8f,smallGap);
      put(s+0x7f,grid.gap);put(s+0x87,grid.gap);
     }
    }
   }
  }
  // With an unknown controller layout, center its intact native preview.
  if(sheet&&!grid.axes.valid())return;
  put(s+0x6f,grid.axes.valid()?grid.edge:left+extra.x*.5);
  put(s+0x77,grid.axes.valid()?grid.edge:top+extra.y*.5);
  put(s+15,w);put(s+39,w);put(s+23,h);put(s+31,h);
  if(sheet)return;
  f.x[0]=size.x;f.x[1]=size.y;put(fp()-24,size.x);
 }
 // Use the strategy itself as the source of truth for old/new previews
 // coexisting during a drag. No frame walk or retained Dart pointer.
 Span geometry(uintptr_t s)const{
  auto j=templateIndex(s);
  if(j==sites.factories)return {};
  auto native=templates[j].get(sites.cid[j]);
  if(!native.valid())return {};
  auto side=read<double>(s+0x4f),mini=read<double>(s+0x5f);
  if(!(side>1&&side<8192&&mini>0&&mini<=side*.5)||
     read<double>(s+0x57)!=side||read<double>(s+0x67)!=mini||
     !(std::abs(2*mini+read<double>(s+0x8f)-side)<0.00001))return {};
  auto count=[&](unsigned extent,unsigned inset,unsigned spacing){
   double gap=read<double>(s+spacing),pad=read<double>(s+inset);
   double inner=read<double>(s+extent)-2*pad+gap,step=side+gap;
   if(!(gap>=0&&pad>=0&&inner>0&&inner<73728&&step<16384))return int64_t(0);
   auto n=int64_t(inner/step+.5);
   return std::abs(inner-step*n)<0.00001?n:int64_t(0);
  };
  Span axes{count(15,0x6f,0x7f),count(23,0x77,0x87)};
  if(!axes.valid()||axes.x*axes.y>128||axes.x<native.x||axes.y<native.y||axes==native||
     read<double>(s+0x6f)!=read<double>(s+0x77)||read<double>(s+0x7f)!=read<double>(s+0x87))return {};
  return axes;
 }
 void desktopTitle()const{
  auto controller=f.x[0],strategy=f.x[1];
  if(!object(controller)||ref(controller,sites.strategyOffset)!=strategy||
     templateIndex(strategy)==sites.factories||
     read<uint32_t>(strategy+0x43)==uint32_t(f.x[22]+0x20))return;
  auto info=ref(controller,0x83);
  if(!info||read<int64_t>(info+0x47)!=-100||
     (!read<Span>(info+0x1f).custom()&&!geometry(strategy).valid()))return;
  auto list=read(fp()-40),ctx=read(fp()-8);
  auto title=ref(ref(list,15),15);
  if(!title||!ref(ctx,23)||ref(title,39)!=ref(ctx,23))return;
  auto width=ref(title,31),shift=read(fp()-16);
  auto boxed=[&](uintptr_t p){return object(p)&&(read<uint32_t>(p-1)>>12)==sites.titleDoubleCid;};
  if(!boxed(width)||!boxed(shift)||width==shift||width==ref(title,11))return;
  // The title is positioned at logical start zero. Keep that origin and
  // its native text, shadow and padding. A symmetric envelope about the
  // actual body center also follows pinned edges and mirrors in RTL.
  double w=read<double>(strategy+15),h=read<double>(strategy+23);
  double start=f.q[0].d+read<double>(shift+7),bottom=read<double>(fp()-80)+h;
  double extent=w+2*start;
  if(!(w>1&&w<65536&&h>1&&h<65536&&extent>1&&extent<65536&&
       bottom>0&&bottom<65536&&f.q[0].d==read<double>(strategy+0x37)))return;
  // Only this builder's newly boxed width and inline top. Never write
  // the pooled zero, modify references or retain a Dart pointer.
  put(width+7,extent);
  put(title+15,bottom);
 }
 void layout(){
  // The default birth point is computed before the list, using the last
  // template icon. Move that origin to the actual overflow tile.
  auto s=f.x[0];
  auto axes=geometry(s);
  if(!axes.valid()||s!=read(fp()-8))return;
  auto side=read<double>(s+0x4f);
  put(fp()-32,read<double>(s+0x37)+read<double>(s+0x6f)+(axes.x-1)*(side+read<double>(s+0x7f))+side*.5);
  f.q[4].d=read<double>(s+0x2f)+read<double>(s+0x77)+(axes.y-1)*(side+read<double>(s+0x87))+side*.5;
 }
 bool capacity(Role role){
  auto s=f.x[1];
  auto axes=geometry(s);
  if(!axes.valid()||f.x[0]!=(read<uint32_t>(s-1)>>12))return false;
  int64_t slots=axes.x*axes.y;
  if(role==PreviewLimit||role>=PreviewLarge){
   // The same list is still growing here. All its own large/miniature
   // branches and both row/column divisions must see the new capacity.
   if(s!=read(fp()-8))return false;
  }else{
   // Do not expand controller arrays for a partial or unrecognized list.
   auto list=ref(s,0x4b);
   if(!list||read<int32_t>(list+11)!=2*(slots+3))return false;
  }
  // Four miniatures share the last slot. The launcher promotes that slot
  // to a full, clickable icon when the folder has exactly slots items.
  f.x[0]=(role==ColumnCount||role>=PreviewColumns)?axes.x:role<=CaptureLimit?slots+3:slots-1;
  f.x[30]=base+sites.pc[role]+8;
  return true;
 }
 bool exactlyFull(Role role){
  for(unsigned k=0;k<3;k++){
   auto caller=parent(fp(),sites.animations[k]);
   if(!caller)continue;
   auto cling=ref(read(caller-(k==2?8:16)),0x6f);
   auto info=ref(cling,0x33),controller=ref(cling,0x2f);
   if(!info||!controller||!f.x[27]||uint32_t(controller)==read<uint32_t>(f.x[27]+0x40)||
      ref(controller,0x83)!=info||read<int64_t>(info+0x47)!=-100)return false;
   auto strategy=ref(controller,sites.strategyOffset);
   if(!strategy||uint32_t(strategy)==read<uint32_t>(f.x[27]+0x40))return false;
   auto axes=geometry(strategy);
   if(!axes.valid())return false;
   auto native=templates[templateIndex(strategy)].get(read<uint32_t>(strategy-1)>>12);
   if(native.x*native.y!=sites.nativeSlots[role-FullA])return false;
   // Only EQ is consumed, by the following boolean select.
   setEqual(uint32_t(f.x[0])==2*axes.x*axes.y);
   return true;
  }
  return false;
 }
 void setEqual(bool eq){
  constexpr uintptr_t z=uintptr_t(1)<<30;
  f.flags=eq?f.flags|z:f.flags&~z;
 }
 bool changeGrid(uintptr_t anim)const{
  if(!anim)return false;
  auto controller=read(anim-16),progress=read(anim-24);
  auto target=span(ref(read(anim-8),sites.eventSpan));
  auto strategy=ref(controller,sites.strategyOffset);
  if(!target.valid()||!object(progress)||!strategy)return false;
  if(!target.custom()&&!geometry(strategy).valid())return false;
  // Only start a new transition when crossing an actual cell boundary.
  // The spring's live size varies every frame, its snapped target does not.
  auto differs=[](double old,double next){
   return old>1&&old<65536&&next>1&&next<65536&&(old-next>0.5||next-old>0.5);
  };
  return differs(read<double>(strategy+15),read<double>(progress+0x27))||
         differs(read<double>(strategy+23),read<double>(progress+0x2f));
 }
 // Keep the finger and the painted body together while the controller
 // is still displaying the previous grid size. Do not scale twice when
 // the new strategy has already replaced it.
 void controllerScale(Role role){
  auto controller=read(fp()-16);
  auto target=span(ref(read(fp()-8),sites.eventSpan));
  if(!target.valid()||(!target.custom()&&!model(controller).custom()))return;
  auto strategy=ref(controller,sites.strategyOffset);
  if(!strategy)return;
  auto w=read<double>(strategy+15),h=read<double>(strategy+23);
  if(!(w>1&&h>1&&w<65536&&h<65536))return;
  if(role==DragScale){
   f.q[1].d*=f.q[2].d/w;
   put(fp()-40,w);f.q[3].d=h;
  }else{
   // d1 already holds the height divisor. Recover the numerator
   // from the same event that supplied the native scale.
   f.q[2].d=read<double>(f.x[3]+7)/w;f.q[1].d=h;
  }
 }
 Trim measuredTrim(uintptr_t state,Span size,double cw,double ch)const{
  auto info=ref(ref(state,0x17),7);
  if(!info||read<int64_t>(info+0x47)!=-100)return {};
  auto type=read(info+0xf);
  const bool dense=hasDensity(size)&&sites.active(EditSpan)&&
                    (type==sites.square[1]||type==sites.wide[1]);
  auto& m=measurements[size.style()][dense];
  if(!m.side||m.cw!=cw||m.ch!=ch)return {};
  auto g=m.get(size);
  if(!g.axes.valid())return {};
  return trim(info,size,cw,ch,size.x*cw-m.insetX-g.width(),size.y*ch-m.insetY-g.height());
 }
 void handleInset(Role role){
  uintptr_t state;
  Span size;
  if(role==BodyInset){
   state=read(fp()-16);size=span(ref(state,0x1b));
  }else{
   auto caller=parent(fp(),sites.currentPoint);
   if(!caller)caller=parent(fp(),sites.eventPoint);
   if(!caller)return;
   state=read(caller-8);size=read<Span>(fp()-16);
  }
  if(!size.custom())return;
  auto cell=ref(state,0x93);
  if(!cell)return;
  auto t=measuredTrim(state,size,read<double>(cell+7),read<double>(cell+15));
  if(role==BodyInset){
   if(!sites.active(GridMetrics)){f.q[0].d+=t.start.x;return;}
   const bool rtl=(f.x[0]&0x10)==0;
   put(fp()-32,read<double>(fp()-32)+(rtl?t.end.x:t.start.x));
  }else if(object(f.x[0])){
   auto x=read<double>(fp()-40);
   const bool rtl=x==read<double>(f.x[0]+7);
   put(fp()-40,x+(rtl?t.start.x:-t.end.x));
   f.q[2].d-=t.end.y;
  }
 }
 void dimensions(Role role){
  uintptr_t state=0;
  Span size;
  if(role==Scale){
   if(auto p=parent(fp(),sites.scaleDrag)){
    state=read(p-8);size=span(read(p-16));
   }else if(auto p=parent(fp(),sites.scaleDown))state=read(p-144);
   else return;
  }else state=read(fp()-(role==Finish?112:role==BodyWidth?16:8));
  if(!size.valid())size=span(ref(state,0x1b));
  if(!size.custom())return;
  auto cell=ref(state,0x93);
  if(!cell)return;
  double cw=read<double>(cell+7),ch=read<double>(cell+15);
  auto d=extension(size,cw,ch);
  auto t=measuredTrim(state,size,cw,ch);
  d.x-=t.start.x+t.end.x;
  d.y-=t.start.y+t.end.y;
  switch(role){
   case RestX:case BodyWidth:f.q[0].d+=d.x;break;
   case RestY:case HandleTop:f.q[1].d+=d.y;break;
   // Keep the original spring displacement relative to the full-size body.
   case OffsetX:f.q[1].d+=d.x;break;
   case OffsetY:f.q[2].d+=d.y;break;
   case Scale:{
    double factor=f.q[4].d*0.5;
    double sign=f.x[2]==1?1.0:-1.0;
    put(fp()-24,read<double>(fp()-24)+sign*d.x*factor);
    f.q[0].d+=d.y*factor;break;
   }
   case EventTarget:case AnimTarget:{
    auto slot=fp()-(role==EventTarget?sites.eventWidth:64);
    put(slot,read<double>(slot)+d.x);f.q[0].d+=d.y;break;
   }
   case Follow:case Finish:
    f.q[2].d+=d.x;f.q[3].d+=d.y;
    if(role==Finish)put(fp()-160,f.q[2].d);
    break;
   default:break;
  }
 }
 // True means the original instruction was emulated, not to be replayed.
 bool apply(Role role){
  if(role==DesktopTitle){desktopTitle();return false;}
  if(role>=SheetRestore)return editor(role);
  if(getter(role))return capacity(role);
  if(role>=FullA&&role<=FullE)return exactlyFull(role);
  switch(role){
   case GridMetrics:gridMetrics();break;
   case BodyInset:case PointInset:handleInset(role);break;
   case EditSpan:keepEditedSpan();break;
   case Snap:propose();break;
   case Threshold:case Template:{
    auto size=span(f.x[1]);if(!size.custom())break;
    f.x[0]=read(f.x[27]+sites.pool[role==Template][size.style()]);return true;
   }
   case Width:case Height:{
    auto size=event(fp());if(size.custom())f.x[0]=role==Width?size.x:size.y;
    break;
   }
   case Rebuild:{
    auto p=resizing(fp());
    if(f.x[1]!=f.x[2])break;
    if(!p){
     if(sites.active(SheetRestore)){
      // Equal item types may describe either the preset or a fitted
      // grid. In both controllers the factory must see that transition.
      if(auto sheet=parent(fp(),sites.previewChange)){
       if(sheetSize(read(sheet-8)).custom()){setEqual(false);return true;}
      }
      if(parent(fp(),sites.workspaceChange)){
       auto strategy=ref(read(fp()-48),sites.strategyOffset);
       if(geometry(strategy).valid()){setEqual(false);return true;}
      }
     }
     if(sites.active(DragType)&&changeGrid(parent(parent(fp(),sites.changeDuringDrag),sites.animUpdate))){
      setEqual(false);return true;
     }
     break;
    }
    auto controller=read(fp()-48);
    auto next=event(p),old=model(controller);
    // A drag may return to its starting span while a different preview
    // is still installed. The saved model alone cannot decide this.
    if(next.valid()&&old.valid()&&
       (next.custom()||old.custom()||geometry(ref(controller,sites.strategyOffset)).valid())){
     f.flags&=~(uintptr_t(1)<<30);return true;
    }
    break;
   }
   case DragThreshold:case DragType:
    if((role==DragThreshold?uint32_t(f.x[0])==uint32_t(f.x[1]):f.x[1]==f.x[3])&&changeGrid(fp())){
     setEqual(false);return true;
    }
    break;
   case DragScale:case SettleScale:controllerScale(role);break;
   case Padding:body();break;
   case Birth:layout();break;
   case Anchor:case BodyAnchor:{
    Span size{int64_t(f.x[2]),int64_t(f.x[3])};
    if(size.custom()){auto style=size.preset();f.x[2]=style.x;f.x[3]=style.y;}
    break;
   }
   default:dimensions(role);break;
  }
  return false;
 }
};
}
