#pragma once
#include <atomic>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>

// Geometry is observed on the draw threads, while the reporting worker
// can apply several new settings before its one-shot deadline. Keep only
// observations from the revision used to describe the draw in the ACK.
class HomeDrawReceipts {
 std::atomic<int64_t> accepting{0};
 std::mutex mutex;
 char menu[560]{};
 int64_t menu_revision=0,dock_revision=0;
 struct Dock {unsigned generation;double actual,expected;} dock{};
public:
 // Initial preparation has no prior renderer. Keep its first draw. Later
 // transitions must not label in-flight observations with the new values.
 void preparing(int64_t revision,bool first){accepting.store(first?revision:0,std::memory_order_release);}
 void applied(int64_t revision,bool active){accepting.store(active?revision:0,std::memory_order_release);}
 bool observe_dock(unsigned generation,double actual,double expected){
  const auto revision=accepting.load(std::memory_order_acquire);
  if(!revision)return false;
  std::lock_guard<std::mutex> hold(mutex);
  if(revision!=accepting.load(std::memory_order_acquire))return false;
  dock={generation,actual,expected};
  dock_revision=revision;
  return true;
 }
 bool observe_menu(const char* record){
  const auto revision=accepting.load(std::memory_order_acquire);
  if(!revision||!record)return false;
  std::lock_guard<std::mutex> hold(mutex);
  if(revision!=accepting.load(std::memory_order_acquire))return false;
  snprintf(menu,sizeof(menu),"%s",record);
  menu_revision=revision;
  return true;
 }
 std::string take(int64_t revision,const int* config){
  char current[sizeof(menu)]{};
  Dock geometry{};
  bool measured;
  {
   std::lock_guard<std::mutex> hold(mutex);
   if(!revision||revision!=accepting.load(std::memory_order_acquire))return {};
   measured=dock_revision==revision;
   if(measured)geometry=dock;
   if(menu_revision==revision&&config[3])std::memcpy(current,menu,sizeof(menu));
   dock_revision=menu_revision=0;
  }
  std::string record;
  if(measured){
   char text[128];
   snprintf(text,sizeof(text)," dock_layout_generation=%u actual_h=%.3f expected_h=%.3f",
            geometry.generation,geometry.actual,geometry.expected);
   record=text;
  }
  if(current[0])record+=" menu_bg_blur="+std::to_string(config[1])+
   " menu_blur="+std::to_string(config[2])+" menu_dim="+std::to_string(config[7])+" "+current;
  return record;
 }
};
