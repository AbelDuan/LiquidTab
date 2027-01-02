#pragma once
#include "dock_layout_sites.h"
#include "dock_app_scaffold.h"
#include "dock_unlock_resolver.h"
#include "launcher_semantics_sites.h"
#include <string_view>

namespace home_dock_layout {
template<class Compare>
bool resolve(const home_engine::Elf& elf,const home_engine::Elf& metadata,Compare&& compare,HomeDockLayoutSites& out){
 using home_engine::Definition;
 using home_dock_app::word;
 out={};HomeDockLayoutSites next{};
 enum Role {Margin,Location,GridMargin,Config,Rx,Width,Height,LocationCalc,Center,Delegate,Relayout,
             CellHeight,Positioned,ApplyParent,RenderStack,PushClip,Background,CalculateX,Count};
 const char* names[Count]={
  "HotseatLayerGetxController._getTotalHotSeatsMarginBottom","HotseatLayerGetxController.getCenterLocation",
  "GridController.hotSeatsMarginBottom","GridController.currentConfig","RxObjectMixin.value",
  "GridController.realScreenWidth","GridController.hotSeatsHeight","WidgetLocationCalculator.calCenterLocation",
  "HotseatLayerGetxController.calHotseatCenterPosition","HotSeatLayoutDelegate.cellLayout","HotSeatLayoutDelegate.shouldRelayout",
  "GridController.dockCellHeight","PositionedDirectional.build","Positioned.applyParentData","RenderStack.paint",
  "PaintingContext.pushClipRect","HotseatLayerGetxController.backgroundLayout","HotseatLayerGetxController.calculatePositionX"};
 std::vector<Definition> candidates[Count];
 std::unordered_map<std::string_view,unsigned> indices;
 for(unsigned index=0;index<Count;index++)indices.emplace(names[index],index);
 metadata.visit_definitions([&](const char* name,Definition def){
  const auto found=indices.find(name);
  if(found==indices.end()||def.kind!=2||(found->second==Center&&def.size<=64))return;
  if(candidates[found->second].size()<4)candidates[found->second].push_back(def);
 });
 for(unsigned index=0;index<Count;index++){
  if(index==CalculateX||index==Background)continue;
  else if(candidates[index].size()!=1)return false;
  for(const auto& def:candidates[index])if(!def.size||def.size>16384||def.size%4||!elf.code(def.address,def.size))return false;
 }
 auto def=[&](Role which){return candidates[which].front();};
 auto verified=[&](uintptr_t pc,size_t size){return pc&&compare(elf,pc,size);};
 auto read=[&](uintptr_t pc){const auto* bytes=elf.code(pc,4);return bytes?word(bytes):0u;};
 struct Call {uintptr_t pc,target;};
 auto calls=[&](uintptr_t pc,size_t size){
  std::vector<Call> result;
  if(!elf.code(pc,size))return result;
  for(size_t off=0;off+4<=size;off+=4){const auto ins=read(pc+off);
   if(ins>>26==0x25)result.push_back({pc+off,uintptr_t(home_engine::destination(ins,pc+off))});
  }
  return result;
 };
 auto flow=[&](Role role){const auto owner=def(role);return calls(owner.address,owner.size);};
 auto unique_call=[&](const auto& flow,Role target){
  uintptr_t pc=0;
  for(const auto& call:flow)if(call.target==def(target).address){
   if(pc||!verified(call.pc,4))return uintptr_t(0);
   pc=call.pc;
  }
  return pc;
 };
 auto site=[&](Role owner,const auto& words){return home_launcher_sites::unique_window(elf,def(owner),words,compare);};
 const uint32_t margin_pattern[]={0xfc407000,0xaa1d03ef,0xa8c179fd,0xd65f03c0};
 const uint32_t center_pattern[]={0xfc5f03a0,0xfc00f000,0xaa1d03ef,0xa8c179fd};
 const uint32_t return_pattern[]={0xaa1d03ef,0xa8c179fd,0xd65f03c0};
 const auto margin=site(Margin,margin_pattern);
 next.center=site(Center,center_pattern);
 next.relayout=site(Relayout,return_pattern);
 uintptr_t height_read=0;
 for(const auto& call:flow(Delegate))if(call.target==def(CellHeight).address){
  const auto spill=read(call.pc+8);
  if(read(call.pc+4)!=0xf85f03a1||(spill&0xffe00fff)!=0xfc0003a0)continue;
  const int off=(spill>>12)&511;
  if(height_read||off<256||!verified(call.pc,12))return false;
  next.delegate_height_spill=off-512;
  height_read=call.pc;
 }
 const auto delegate=def(Delegate);
 const uint32_t width_pattern[]={0xb841b020,0x8b1c8000,0xfc40f000};
 if(!height_read||read(delegate.address+12)!=0xf81f83a1||!verified(delegate.address+12,4)||
    !site(Delegate,width_pattern))return false;
 for(auto pc=height_read+12;pc+20<=delegate.address+delegate.size;pc+=4){
  const auto load=read(pc),spill=read(pc+4);
  if((load&0xfffffc1f)!=0xfc42b000||(spill&0xffe00fff)!=0xfc0003a0)continue;
  const unsigned source=(load>>5)&31;
  if(source>=29)continue;
  const auto offset=unsigned(next.delegate_height_spill)&511;
  const auto height_load=0xfc4003a1|(offset<<12);
  if(read(pc+12)!=height_load&&read(pc+16)!=height_load)continue;
  bool receiver_proved=false;
  // The receiver is saved at entry. Prove the load from that very slot
  // without relying on a particular compiler-assigned temporary register.
  for(unsigned distance=4;distance<=40&&pc>=delegate.address+distance;distance+=4){
   const auto op=read(pc-distance);
   if(op==(0xf85f83a0|source)){
    receiver_proved=verified(pc-distance,distance+20);break;
   }
   // Only straight-line spills to other locals, reads and address extends
   // which leave both the receiver and its saved frame slot intact.
   if((op&0xffe00fe0)==0xf80003a0&&((op>>12)&511)!=504)continue;
   if((op&31)==source)break;
   if((op&0xffe00c00)!=0xb8400000&&(op&0xffe00c00)!=0xf8400000&&
      (op&0xffe0fc00)!=0x8b008000)break;
  }
  if(!receiver_proved||next.delegate)return false;
  next.delegate=pc;next.delegate_receiver=source;
 }
 if(!margin||!next.center||!next.delegate||!next.relayout)return false;
 next.margin=margin+4;
 const auto location=flow(Location);
 const auto outer=unique_call(location,GridMargin),calculator=unique_call(location,LocationCalc);
 const auto height=unique_call(location,Height),config=unique_call(location,Config);
 if(!outer||!calculator||(height!=0)==(config!=0)||(height?height:config)>=outer||outer>=calculator||
    read(outer+4)!=0x4ea01c03||read(outer+8)!=0xfc5f83a0||!verified(outer+4,8))return false;
 if(config){
  const auto reader=home_dock_app::grid_height_read(elf,def(Height),def(Config),def(Rx).address);
  if(!reader.accepts(read(config+4),32)||!verified(config+4,4)||
     !verified(reader.pc-(reader.via_rx?8:0),reader.via_rx?16:8))return false;
 }
 next.outer=outer+4;
 const auto sample=unique_call(flow(Margin),GridMargin);
 // The original bottom is spilled before any title/device branches. Replay
 // this exact spill after observing d0; never replace the native input here.
 if(sample&&sample+8<=def(Margin).address+def(Margin).size&&
    (read(sample+4)&0xffe00fff)==0xfc0003a0&&((read(sample+4)>>12)&511)>=256&&
    verified(sample,8))next.margin_sample=sample+4;
 const auto grid=def(Config);const auto grid_end=grid.address+grid.size;
 if(grid.size<44||read(grid.address+12)!=0xf9403f40||(read(grid.address+16)&0xffc003ff)!=0xf9400000||
    read(grid.address+20)!=0x6b16001f||!verified(grid.address+12,12)||
    (read(grid_end-24)&0xffe00fff)!=0xb8400001||read(grid_end-20)!=0x8b1c8021||
    unique_call(flow(Config),Rx)!=grid_end-16||!verified(grid_end-24,12))return false;
 next.grid_slot=(read(grid.address+16)>>10&4095)*8;
 next.grid_rx_field=read(grid_end-24)>>12&511;
 const auto rx=def(Rx);
 for(auto pc=rx.address;pc+12<=rx.address+rx.size;pc+=4)
  if((read(pc)&0xffe00fff)==0xb8400020&&read(pc+4)==0x8b1c8000&&read(pc+8)==0xf9402370){
   if(next.rx_value_field||!verified(pc,12))return false;
   next.rx_value_field=read(pc)>>12&511;
  }
 for(const auto& call:flow(Width))if(call.target==grid.address&&(read(call.pc+4)&0xffe00fe0)==0xfc400000){
  const auto field=read(call.pc+4)>>12&511;
  if((next.screen_width_field&&next.screen_width_field!=field)||!verified(call.pc,8))return false;
  next.screen_width_field=field;
 }
 if(!next.rx_value_field||!next.grid_slot||!next.grid_rx_field)return false;
 const auto pool=[](uint32_t add,uint32_t load){return (((add>>10)&4095)<<((add&(1u<<22))?12:0))+((load>>10)&4095)*8;};
 uintptr_t factory=0;
 for(const auto& call:flow(Positioned)){
  const auto* code=elf.code(call.target,0x240);if(!code)continue;
  unsigned stores=0;
  for(unsigned i=0;i<0x240;i+=4)switch(word(code+i)){
   case 0xb8027001:stores|=1;break;case 0xb8023001:stores|=2;break;
   case 0xb8013001:stores|=4;break;case 0xb800b001:stores|=8;break;
  }
  if(stores==15){if(factory||!verified(call.pc,4)||!verified(call.target,0x240))return false;factory=call.target;}
 }
 if(!factory||!verified(def(ApplyParent).address,24))return false;
 for(const auto& alloc:calls(factory,0x240)){
  const auto lo=read(alloc.target),hi=read(alloc.target+4);
  if((lo&0xffe0001f)!=0xd2800002||(hi&0xffe0001f)!=0xf2a00002||read(alloc.target+8)>>26!=5)continue;
  if(next.positioned_tag||!verified(alloc.pc-8,12)||!verified(alloc.target,12))return false;
  next.positioned_tag=(lo>>5&65535)|((hi>>5&65535)<<16);
  const auto add=read(alloc.pc-8),load=read(alloc.pc-4);
  if((add&0xffc003ff)!=0x91400361||(load&0xffc003ff)!=0xf9400021||((next.positioned_tag>>8)&15)!=3)return false;
  next.positioned_type=pool(add,load);
 }
 HomeDockScaffoldContract scaffold{};
 if(!next.positioned_tag||!home_dock_app::resolve_scaffold(elf,metadata,0,scaffold)||
    !verified(scaffold.stack_return-4,60))return false;
 next.build=scaffold.stack_return;next.clip_resume=next.build+32;next.glass_cid=scaffold.glass_tag>>12;
 next.stack_alignment=pool(read(next.build),read(next.build+4));
 next.stack_fit=pool(read(next.build+12),read(next.build+16));
 if(!unique_call(flow(RenderStack),PushClip))return false;
 const auto paint=def(RenderStack);
 for(auto pc=paint.address;pc+24<=paint.address+paint.size;pc+=4){
  const auto load=read(pc),hi=read(pc+8),lo=read(pc+12);
  if((load&0xffe00fff)!=0xb8400041||read(pc+4)!=0x8b1c8021||(hi&0xff8003ff)!=0x91000370||
     (lo&0xffc003ff)!=0xf9400210||read(pc+16)!=0x6b10003f||(read(pc+20)&0xff00001f)!=0x54000000)continue;
  bool copy=false;
  for(auto later=pc+24;later+8<=std::min(paint.address+paint.size,pc+320);later+=4)
   if(read(later)==(load&~(31u<<5))&&read(later+4)==0x8b1c8021)copy|=verified(later,8);
  if(!copy)continue;
  if(next.clip_none||!verified(pc,24))return false;
  next.clip_none=pool(hi,lo);
 }
 if(!next.clip_none||!next.stack_alignment||!next.stack_fit||!next.screen_width_field)return false;
 // Horizontal arithmetic is independent of the parent, height and margins.
 // Never publish half the branches of a changed layout.
 auto horizontal_sites=[&](HomeDockLayoutSites& result){
  if(candidates[Background].size()!=1||candidates[CalculateX].size()>=4)return false;
  const auto valid=[&](Definition fn){return fn.size&&fn.size<=16384&&!(fn.size%4)&&elf.code(fn.address,fn.size);};
  if(!valid(def(Background)))return false;
  Definition horizontal{};
  for(const auto& call:flow(Background))for(const auto& owner:candidates[CalculateX])if(call.target==owner.address){
   if(horizontal.size||!valid(owner)||!verified(call.pc,8))return false;
   horizontal=owner;result.drag_return=call.pc+4;
  }
  if(!horizontal.size)return false;
  const auto begin=horizontal.address,end=begin+horizontal.size;
  if(horizontal.size<36||read(begin)!=0xa9bf79fd||read(begin+4)!=0xaa0f03fd||
     read(begin+16)!=0xf81f03a2||read(begin+20)!=0xf81e83a3||!verified(begin,24))return false;
  uintptr_t exit=0;unsigned exits=0;
  for(auto pc=begin+4;pc+12<=end;pc+=4){
   if(read(pc)!=return_pattern[0]||read(pc+4)!=return_pattern[1]||read(pc+8)!=return_pattern[2])continue;
   if(!verified(pc-4,16))return false;
   ++exits;exit=pc;
   if(read(pc-4)==0x1e622860&&!result.x_full)result.x_full=pc;
   else if(read(pc-4)==0x1e612840&&!result.x_packed)result.x_packed=pc;
  }
  if(exits==2&&result.x_full&&result.x_packed){
   // The legacy hooks read these two specific stride locals.
   return read(result.x_full-32)==0xfc5c03a1&&read(result.x_packed-36)==0xfc5d83a0&&
          verified(result.x_full-32,32)&&verified(result.x_packed-36,36);
  }
  if(exits!=1||result.x_full||result.x_packed||exit+12!=end)return false;
  // The controller converts the logical index to a physical index (RTL:
  // count-1-index). Prove the join, then follow each scaled index into
  // the one double return. No dependency on helper names or stride slots.
  const uint32_t reverse[]={0xf85f03a1,0xf85e83a0,0xd1000422,0xcb000043,0xaa0303e2,
                            0x14000004,0xf85f03a1,0xf85e83a0,0xaa0003e2};
  const auto rtl=home_launcher_sites::unique_window(elf,horizontal,reverse,compare);
  if(!rtl||rtl<begin+4||(read(rtl-4)&0xfff8001f)!=0x37200000||
     ((read(rtl-4)>>5)&0x3fff)!=7||!verified(rtl-4,4))return false;
  const auto join=rtl+sizeof(reverse);
  if(join>=exit||exit-join>512||!verified(join,exit-join))return false;
  // Each path ends in SCVTF(index), FMUL(step), origin adds, move to
  // D0, then the shared epilogue. The instruction after FMUL is replayed
  // unchanged, so allow only a proven scalar add or boxed-double load.
  unsigned paths=1;
  for(auto pc=join;pc<exit;pc+=4){
   const auto op=read(pc);
   if((op>>26)==5){
    if(uintptr_t(home_engine::destination(op,pc))!=exit)return false;
    ++paths;continue;
   }
   if((op&0xfffffc00)!=0x9e620000||(op>>5&31)!=2){
    if((op>>26)==0x25||((op&31)==2&&((op&0xff000000)==0xf8000000||
       (op&0xff000000)==0xaa000000||(op&0xff000000)==0xcb000000)))return false;
    continue;
   }
   if(pc+16>exit||result.product_count>=3)return false;
   const auto mul=read(pc+4);
   if((mul&0xffe0fc00)!=0x1e600800)return false;
   const unsigned lhs=mul>>5&31,rhs=mul>>16&31,index=op&31;
   if((lhs==index)==(rhs==index))return false;
   const unsigned step=lhs==index?rhs:lhs,product=mul&31;
   if(step>=8||product>=8||step==product)return false;
   auto cursor=pc+8;
   if((read(cursor)&0xfffffc00)==0xfc407000){
    if((read(cursor)&31)==product)return false;
    cursor+=4;
   }
   unsigned value=product,adds=0;
   while(cursor<exit&&(read(cursor)&0xffe0fc00)==0x1e602800){
    const auto add=read(cursor);
    if(((add>>5&31)==value)==((add>>16&31)==value))return false;
    value=add&31;++adds;cursor+=4;
   }
   if(!adds||cursor>=exit||read(cursor)!=(0x4ea01c00u|(value<<16)|(value<<5)))return false;
   if(cursor+4!=exit&&read(cursor+4)>>26!=5)return false;
   result.products[result.product_count++]={pc+8,step,product};
  }
  return paths==result.product_count&&paths>=2;
 };
 HomeDockLayoutSites horizontal{};
 if(horizontal_sites(horizontal)){
  next.drag_return=horizontal.drag_return;
  next.x_full=horizontal.x_full;next.x_packed=horizontal.x_packed;
  next.product_count=horizontal.product_count;
  for(unsigned j=0;j<next.product_count;++j)next.products[j]=horizontal.products[j];
 }
 home_dock_unlock::resolve(elf,metadata,compare,next.unlock);
 out=next;return true;
}
}
