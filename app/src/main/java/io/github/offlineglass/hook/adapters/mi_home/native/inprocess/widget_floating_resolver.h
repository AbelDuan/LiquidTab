#pragma once
#include "../payload/widget_floating_sites.h"
#include "engine_resolver.h"

namespace home_widget_floating {
template<class Compare>
bool resolve(const home_engine::Elf& elf,const home_engine::Elf& metadata,Compare&& verify,HomeWidgetFloatingSites& out){
 const char* owners[]={"SfAnimIconCapture.buildLayersFromWidgetSnapshot","SfWindowAnimImplementor.prepareIconLayers"};
 const char* plain="IconCaptureUtil.fromImage";
 const char* fill="IconCaptureUtil.fromImageWithRoundCornerFill";
 const char* snapshot="WidgetSnapshotManager.getSnapshot";
 const char* clone="Image.clone";
 const char* top="BitmapUtils.fillTopEdge";
 const char* bottom="BitmapUtils.fillBottomEdge";
 std::unordered_map<std::string,home_engine::Definition> defs;
 if(!metadata.definitions({owners[0],owners[1],plain,fill,snapshot,clone,top,bottom},defs)||defs.size()!=8)return false;
 for(const auto& entry:defs)
  if(entry.second.kind!=2||entry.second.size<16||entry.second.size>8192)return false;
 auto w=[&](uint64_t address){uint32_t word=0;if(auto* code=elf.code(address,4))memcpy(&word,code,4);return word;};
 auto calls=[&](const home_engine::Definition& body,const char* target){
  uint64_t found=0;
  for(uint64_t p=body.address;p+4<=body.address+body.size;p+=4){
   const uint32_t op=w(p);
   if((op&0xfc000000)!=0x94000000||home_engine::destination(op,p)!=int64_t(defs.at(target).address))continue;
   if(found||!verify(elf,p,4))return uint64_t(0);
   found=p;
  }
  return found;
 };
 HomeWidgetFloatingSites next{};
 // A cache miss may rebuild the widget on demand. This function also
 // snapshots ordinary icons. Only follow the null arm of getSnapshot,
 // up to the verified merge with the cached image.
 auto liveWidget=[&](uint64_t source,uint64_t plainCall,uint64_t fillCall)->uint64_t{
  const auto branch=w(source+16);
  if((branch&0xff80001f)!=0x54000001)return 0; // forward B.NE (cache hit)
  const auto hit=source+16+((branch>>5)&0x7ffff)*4;
  if(hit<=source+20||hit+16>=std::min(plainCall,fillCall)||w(hit)!=w(source+4)||
     w(hit+4)!=0xf8716ba1||(w(hit+12)>>26)!=5)return 0;
  const auto merge=uint64_t(home_engine::destination(w(hit+12),hit+12));
  if(merge<hit+16||merge+48>=std::min(plainCall,fillCall)||
     w(merge)!=0xaa0103e2||w(merge+16)!=0xf8316ba2||w(merge+36)!=0x6b16005f)return 0;
  const char* owner="MamlWidgetGetxController.getByHeroTagPackageName";
  const char* boundary="Element.findRenderObject";
  const char* end="SchedulerBinding.endOfFrame";
  const char* capture="RenderRepaintBoundary.toImage";
  if(!metadata.definitions({owner,boundary,end,capture},defs))return 0;
  for(auto key:{owner,boundary,end,capture})
   if(!defs.count(key)||defs.at(key).kind!=2||!defs.at(key).size)return 0;
  const home_engine::Definition miss{source+20,hit-source-20,2};
  const auto widget=calls(miss,owner),node=calls(miss,boundary);
  const auto frame=calls(miss,end),image=calls(miss,capture);
  if(!widget||widget>=node||node>=frame||frame+20>image||image+32>hit)return 0;
  // Both waits must resume through the same async dispatcher. Observe
  // the resolved Image in x0, never the Future returned by toImage.
  auto awaitTarget=[&](uint64_t method)->int64_t{
   const auto call=w(method+16);
   if(w(method+4)!=0xaa0003e1||(w(method+8)&0xffe0001f)!=0x92800011||
      w(method+12)!=0xf8316ba1||(call>>26)!=0x25)return 0;
   return home_engine::destination(call,method+16);
  };
  const auto await=awaitTarget(image);
  if(await<=0||await!=awaitTarget(frame)||w(image+20)!=0xaa0003e1||
     (w(image+28)>>26)!=5||home_engine::destination(w(image+28),image+28)!=int64_t(merge))return 0;
  // x2 at the merge must be the image argument to both downstream calls.
  const auto slot=w(merge+12);
  if((slot&0xffe0001f)!=0x92800011||w(fillCall-20)!=slot||w(fillCall-16)!=0xf8716ba1||
     w(plainCall-16)!=slot||w(plainCall-12)!=0xf8716ba1)return 0;
  if(!verify(elf,frame,20)||!verify(elf,image,32)||!verify(elf,hit,16)||
     !verify(elf,merge,40)||!verify(elf,fillCall-20,12)||!verify(elf,plainCall-16,8))return 0;
  return image+20;
 };
 next.fill=defs.at(fill).address;next.plain=defs.at(plain).address;
 if(w(next.fill)!=0xa9bf79fd||w(next.plain)!=0xa9bf79fd||!verify(elf,next.fill,16)||
    !verify(elf,next.plain,16)||!calls(defs.at(fill),top)||!calls(defs.at(fill),bottom))return false;
 // Some launchers separate the pre-created icon path from creation on demand.
 // Only inspect direct callees of the verified animation owner, once. A helper's
 // name is irrelevant; it must own the snapshot read and BOTH image branches.
 auto mixed=defs.at(owners[1]);
 if(!calls(mixed,snapshot)){
  std::unordered_map<uint64_t,uint64_t> children;
  for(uint64_t p=mixed.address;p+4<=mixed.address+mixed.size;p+=4){
   const auto op=w(p);
   if((op>>26)!=0x25)continue;
   const auto dest=home_engine::destination(op,p);
   if(dest<=0||!children.emplace(dest,p).second)continue;
   if(children.size()>64)return false;
  }
  unsigned matches=0;
  metadata.visit_definitions([&](const char*,home_engine::Definition body){
   const auto it=children.find(body.address);
   if(it==children.end()||body.kind!=2||body.size<32||body.size>8192||
      !calls(body,snapshot)||!calls(body,plain)||!calls(body,fill))return;
   if(!verify(elf,it->second,4)){matches=2;return;}
   ++matches;
   mixed=body;
  });
  if(matches!=1)return false;
 }
 for(unsigned i=0;i<2;++i){
  const auto body=i?mixed:defs.at(owners[0]);
  const auto plain_call=calls(body,plain),fill_call=calls(body,fill),source=calls(body,snapshot);
  if(!plain_call||!fill_call||!source||source>=plain_call||source>=fill_call||
     !verify(elf,plain_call-8,16)||!verify(elf,fill_call-8,16))return false;
  const auto add=w(plain_call-8),load=w(plain_call-4);
  if((add&0xffc003ff)!=0x91400364||(load&0xffc003ff)!=0xf9400084||
     (w(fill_call-8)&0xffc003ff)!=0x91400364||(w(fill_call-4)&0xffc003ff)!=0xf9400084||
     w(plain_call+4)!=0xaa0003e1||w(fill_call+4)!=0xaa0003e1)return false;
  next.plain_args[i]=((add>>10)&4095)*4096+((load>>10)&4095)*8;
  next.caller[i]=fill_call+4;
  if(i==1){
   // This async frame spills the returned image before checking for null.
   // Hook only the relocatable first spill-address instruction after the call.
   const auto spill=w(source+4);
   const unsigned distance=((spill>>5)&65535)+1;
   if((spill&0xffe0001f)!=0x92800011||distance>4096||distance%8||
      w(source+8)!=0xf8316ba0||w(source+12)!=0x6b16001f||
      !verify(elf,source,20))return false;
   next.widget_return=source+4;
   next.maml_return=liveWidget(source,plain_call,fill_call);
  }
 }
 if(!calls(defs.at(owners[0]),clone))return false;
 const auto image=defs.at(clone).address;
 const auto peer=w(image+24),width=w(image+36),height=w(image+44),allocation=w(image+52);
 if((peer&0xffe00fff)!=0xb8400020||(width&0xffe00fff)!=0xf8400022||
    (height&0xffe00fff)!=0xf8400023||(allocation&0xfc000000)!=0x94000000||
    !verify(elf,image+24,36))return false;
 const auto target=home_engine::destination(allocation,image+52);
 if(target<=0||!verify(elf,target,12))return false;
 const auto low=w(target),high=w(target+4);
 if((low&0xffe0001f)!=0xd2800002||(high&0xffe0001f)!=0xf2a00002)return false;
 next.image_class=((((low>>5)&65535)|(((high>>5)&65535)<<16))>>12)&0xfffff;
 next.image_peer=(peer>>12)&511;
 next.image_width=(width>>12)&511;next.image_height=(height>>12)&511;
 if(!next.image_class||next.image_width!=next.image_peer+8||next.image_height!=next.image_width+8)return false;
 out=next;return true;
}
}
