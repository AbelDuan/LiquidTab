#pragma once
#include "engine_resolver.h"
#include "../payload/widget_animation_radius.h"

namespace home_widget_radius {
template<class Verify>
HomeWidgetAnimationRadius resolve(const home_engine::Elf& elf,const home_engine::Elf& metadata,Verify&& verify){
 const char* helper="GestureAnimHelper.getAniStartRadius";
 const char* radii="GestureAnimHelper.getIconRadii";
 const char* scalar="GestureAnimHelper.getStartRadius";
 const char* widget="RoundedCornerEnforcementUtils.computeEnforcedRadius";
 const char* icon="IconRadiusUtils.getIconRadius";
 const char* large="BigIconCornerRadius.resolve";
 const char* span="ItemInfoModel.fixInvalidSpan";
 std::unordered_map<std::string,home_engine::Definition> defs;
 if(!metadata.definitions({helper,radii,scalar,widget,icon,large,span},defs)||defs.size()!=7)return {};
 for(const auto& entry:defs){
  const auto& fn=entry.second;
  if(fn.kind!=2||fn.size<20||fn.size>8192||!elf.code(fn.address,fn.size))return {};
 }
 auto w=[&](uint64_t p){uint32_t v=0;if(auto* code=elf.code(p,4))memcpy(&v,code,4);return v;};
 auto edges=[&](const char* method,const char* target){
  const auto& fn=defs.at(method);
  std::vector<uint64_t> found;
  for(auto p=fn.address;p+4<=fn.address+fn.size;p+=4){
   const auto op=w(p);
   if(op>>26==0x25&&home_engine::destination(op,p)==int64_t(defs.at(target).address))
    found.push_back(p);
  }
  return found;
 };
 const auto& fn=defs.at(helper);
 const auto corner=edges(helper,widget),single=edges(helper,icon),big=edges(helper,large);
 const auto four=edges(radii,helper),one=edges(scalar,helper);
 if(corner.size()!=3||single.size()!=1||big.size()!=1||four.size()!=1||one.size()!=1||
    single[0]>=corner[0]||corner[2]>=big[0]||w(fn.address)!=0xa9bf79fd||
    w(fn.address+4)!=0xaa0f03fd||!verify(elf,fn.address,fn.size))return {};
 auto epilogue=[&](uint64_t p){
  return w(p)==0xaa1d03ef&&w(p+4)==0xa8c179fd&&w(p+8)==0xd65f03c0;
 };
 // Confirm the helper returns one logical double which is either propagated
 // as-is or replicated to all four corner fields by the animation driver.
 const auto q=four[0];
 if(!verify(elf,q,32)||!verify(elf,one[0],16)||!epilogue(one[0]+4)||
    (w(q+4)&0xffe00fff)!=0xfc0003a0||w(q+8)>>26!=0x25||
    w(q+12)!=(w(q+4)|0x00400000u))return {};
 for(unsigned i=0;i<4;++i)if(w(q+16+i*4)!=0xfc007000u+i*0x8000u)return {};
 // Verify the two grid-span loads against the model, not a class ID or a
 // package name. The 1x1 icon, transparent zero and large icon all return
 // separately. The app-widget default and sized calls share one epilogue.
 const auto fix=defs.at(span).address;
 const auto sx=w(fix),sy=w(fix+12);
 if((sx&0xffe00fff)!=0xf8400022||(sy&0xffe00fff)!=0xf8400023||
    w(fix+4)!=0xf100005f||w(fix+16)!=0xf100007f||!verify(elf,fix,20))return {};
 auto sized=[&](uint64_t begin,uint64_t end){
  unsigned matches=0;
  for(auto p=begin;p+8<=end;p+=4){
   const auto x=w(p),y=w(p+4);
   if((x&~32u)==(sx&~32u)&&(y&~32u)==(sy&~32u)&&((x^y)&32u)==0)++matches;
  }
  return matches==1&&w(end-12)==0xa90009e0;
 };
 const auto hop=w(corner[1]+4);
 if(!epilogue(single[0]+4)||!epilogue(corner[0]+4)||!epilogue(corner[2]+4)||
    !sized(single[0]+16,corner[0])||!sized(corner[0]+16,corner[1])||
    hop>>26!=5||home_engine::destination(hop,corner[1]+4)!=int64_t(corner[2]+4))return {};
 return {{corner[0]+4,corner[1]+4,corner[2]+4},{q+4,one[0]+4}};
}
}
