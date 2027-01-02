#pragma once
#include <stdint.h>
#include <stddef.h>

// Only accept the wrapper whose own bypass branch returns the foreground
// unchanged. The spill slots and distance to that branch are compiler choices.
namespace home_widget_background {
template<class Word> bool bypass(Word read, uintptr_t entry, size_t size) {
 if(size<48 || size>2048 || size%4 || read(entry)!=0xa9bf79fd || read(entry+4)!=0xaa0f03fd)return false;
 uint32_t child=0,flag=0;
 unsigned matches=0;
 for(size_t i=8;i+24<=size && i<192;i+=4){
  const auto pc=entry+i;
  const auto op=read(pc);
  if(!child && (op&0xffe00fff)==0xf80003a3)child=op;
  if(!flag && (op&0xffe00fff)==0xf80003a5)flag=op;
  if(!child||!flag||((child^flag)&0x1ff000)==0)continue;
  // ldur xN, [fp,flag]; tbz wN,#4,build; ldur x0,[fp,child]; leave; ret
  if((op&~31u)!=((flag^0x00400000u)&~31u) || (op&31)==31)continue;
  if(read(pc+4)!=(0x362000a0u|(op&31u)) || read(pc+8)!=(child^0x00400003u) ||
     read(pc+12)!=0xaa1d03ef || read(pc+16)!=0xa8c179fd || read(pc+20)!=0xd65f03c0)continue;
  if(pc+24>=entry+size || ++matches!=1)return false;
 }
 return matches==1;
}
}
