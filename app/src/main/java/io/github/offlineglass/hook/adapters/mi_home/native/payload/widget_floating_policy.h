#pragma once
#include <stdint.h>

namespace home_widget_floating {
// Opaque peer identity only. No pixel buffers or Dart objects are retained.
struct Snapshot {
 uint64_t identity=0;
 int64_t width=0,height=0;
 uint64_t frame=0;
 unsigned generation=0;
 bool valid() const {
  return identity&&width>0&&width<=4096&&height>0&&height<=4096;
 }
};

// The icon builder serves both icons and widgets. A matching widget snapshot
// must have passed through the verified manager call in this same generation.
struct Pending {
 Snapshot entries[8]{};
 unsigned cursor=0;
 void remember(Snapshot next){
  if(!next.valid())return;
  for(auto& s:entries)if(s.identity==next.identity){s=next;return;}
  entries[cursor++&7]=next;
 }
 bool take(Snapshot image){
  if(!image.valid())return false;
  for(auto& s:entries)if(s.identity==image.identity){
   const bool valid=image.generation==s.generation&&image.width==s.width&&
     image.height==s.height&&image.frame>=s.frame&&image.frame-s.frame<=180;
   s={};
   return valid;
  }
  return false;
 }
};
}
