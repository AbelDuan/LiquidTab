#pragma once
#include <stddef.h>
#include <stdint.h>
#include "role_cache_policy.h"

namespace home_widget_discovery {
// One scan can visit thousands of Elements with the same few child
// visitors. Index only the verified method offsets for this scan. The
// live dispatch entry is still read for every Element, including misses.
template<class Child,size_t N> class ChildVisitors {
 const Child (&rows)[N];
 home_role_cache::ObjectIndex<N,32,uint64_t> index;
 static uint64_t key(uintptr_t offset){return (offset>>2)+1;}
public:
 explicit ChildVisitors(const Child (&contracts)[N]):rows(contracts){
  // Bucket insertion prepends. Preserve the original contract order.
  for(unsigned i=N;i;--i)if(rows[i-1].pc)index.replace(i-1,0,key(rows[i-1].pc));
 }
 const Child* find(uintptr_t offset)const{
  if(!offset)return nullptr;
  const unsigned slot=index.find(key(offset),[&](unsigned i,uint64_t){return rows[i].pc==offset;});
  return slot==N?nullptr:&rows[slot];
 }
};

struct Owner {
 uintptr_t isolate=0;
 uint64_t next_scan=0,last_scan_ns=0;
 bool initial=true,waiting=false,ready=false;
 void expect_native(){waiting=true;}
 void native_ready(){if(waiting){waiting=false;ready=true;}}
 void layer_mounted(){ready=true;next_scan=0;}
 // Sleeping surfaces have no frame ticks. Do not drive seven additional
 // frames just to expire a scan budget after an idle return.
 static constexpr uint64_t scan_frames=8, idle_ns=scan_frames*1000000000ull/60;
 bool due(uint64_t frame,uint64_t now_ns=0)const{
  return initial||(ready&&(frame>=next_scan||
   (last_scan_ns&&now_ns>=last_scan_ns&&now_ns-last_scan_ns>=idle_ns)));
 }
 void scanned(uint64_t frame,uint64_t now_ns=0){
  initial=false;ready=false;
  next_scan=frame+scan_frames;last_scan_ns=now_ns;
 }
};

// A live Dart producer can assign its role before the lazy native getter.
// Keep only the verified identity and immutable primitive values for this
// frame. Never dereference an address retained from a previous callback.
template<class Stamp> struct PendingFilters {
 struct Entry{uintptr_t identity=0;Stamp stamp{};};
 Entry entries[64]{};
 uint64_t current=0;
 unsigned used=0;
 void advance(uint64_t frame){
  if(current==frame)return;
  while(used)entries[--used]={};
  current=frame;
 }
 void remove(unsigned index){
  --used;
  if(index!=used)entries[index]=entries[used];
  entries[used]={};
 }
 bool remember(uintptr_t identity,uint64_t frame,const Stamp& stamp){
  advance(frame);
  if(!identity)return false;
  for(unsigned i=0;i<used;++i)if(entries[i].identity==identity){
   entries[i].stamp=stamp;
   return true;
  }
  if(used==64)return false;
  entries[used++]={identity,stamp};
  return true;
 }
 void forget(uintptr_t identity,uint64_t frame){
  if(current!=frame)return;
  for(unsigned i=0;i<used;++i)if(entries[i].identity==identity){remove(i);return;}
 }
 template<class Matches>bool take(uintptr_t identity,uint64_t frame,Matches matches){
  if(current!=frame)return false;
  for(unsigned i=0;i<used;++i){
   if(entries[i].identity!=identity)continue;
   bool owned=matches(entries[i].stamp);
   remove(i);
   return owned;
  }
  return false;
 }
};
}
