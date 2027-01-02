#pragma once
#include <stdint.h>
#include <atomic>
#include <string_view>
#include <unordered_map>

// A missing capability has no callback that can become ready by drawing.
// Keep readiness strict for diagnostics, but only retry work that can make
// progress. A newly mounted role or Dock needs a frame, not another off/on
// cycle of the entire Flutter semantics tree after its first valid packet.
struct HomeStartupProgress {
 bool ready=false,waiting=false,frame=false,semantics=false;
 static bool ambiguous(uint64_t shell){return (shell&512)!=0;}
 static HomeStartupProgress inspect(uint64_t shell,uint64_t provider,uint64_t roles,
                                    uint64_t dock,bool legacy_owner){
  // A second Shell invalidates both routes, including the older cached
  // provider owner. A missing first frame can still use that route.
  if(ambiguous(shell))return {};
  const bool owner=(shell&768)==256;
  const bool shell_pending=shell&&!(shell&768);
  const bool packet=provider>>8;
  const bool role=roles>>8;
  const bool layout=!dock||(dock>>8);
  const bool semantics=provider&&!packet&&(owner||legacy_owner);
  const bool frame=owner&&((provider&&!packet)||(roles&&!role)||!layout);
  return {owner&&packet&&role&&layout,shell_pending||semantics||frame,frame,semantics};
 }
};

// Frame observers can wake the worker, but only their own deadline advances.
struct HomeWorkerTiming {
 static constexpr int64_t interval_ms=250;
 int64_t refresh_at=0,draw_at=0;

 bool refresh_due(int64_t now)const{return now>=refresh_at;}
 bool draw_due(int64_t now)const{return now>=draw_at;}
 void refreshed(int64_t now){refresh_at=now+interval_ms;}
 void reported(int64_t now){draw_at=now+interval_ms;}

 int timeout(int64_t now,bool refreshing,bool draw_pending)const{
  int64_t next=-1;
  if(refreshing)next=refresh_at;
  if(draw_pending&&(next<0||draw_at<next))next=draw_at;
  if(next<0)return -1;
  return next<=now?0:int(next-now);
 }
};

// Draw receipts are diagnostics only. A burst sets one non-sliding deadline
// and publishes all flags to the worker, even if no other frame follows.
// A failed timer setup falls back to the original eventfd + worker throttle.
class HomeDrawBatch {
 static constexpr unsigned fallback_bit=1u<<31;
 std::atomic<unsigned> pending{0};
public:
 template<class Arm> bool needs_wakeup(unsigned flags,Arm arm){
  if(pending.fetch_or(flags,std::memory_order_release))return false;
  if(arm(HomeWorkerTiming::interval_ms))return false;
  pending.fetch_or(fallback_bit,std::memory_order_release);
  return true;
 }
 bool fallback()const{return pending.load(std::memory_order_acquire)&fallback_bit;}
 unsigned take(){return pending.exchange(0,std::memory_order_acq_rel)&~fallback_bit;}
};

// Only module-owned reporting exports with permanent literal names. Keep
// missing exports negative for this handle and re-resolve on replacement.
class HomeMetricSymbols {
 struct Entry {void* owner=nullptr;void* address=nullptr;};
 std::unordered_map<std::string_view,Entry> entries;
public:
 template<class Lookup> void* resolve(void* owner,const char* name,Lookup lookup){
  if(!owner)return nullptr;
  auto& entry=entries[name];
  if(owner!=entry.owner)entry={owner,lookup(owner,name)};
  return entry.address;
 }
};
