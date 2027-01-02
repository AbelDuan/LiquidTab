#pragma once
#include <stdint.h>
#include <cmath>
#include <initializer_list>
#include "role_cache_policy.h"

namespace home_widget_clip {
// Owner addresses are only meaningful during one Dart traversal. Publish
// retained engine IDs, never the addresses, to the raster threads.
struct Candidate { uintptr_t owner=0; uint64_t layer=0; unsigned role=0; };
struct Scan {
 Candidate entries[64]{};
 unsigned count=0;
 bool overflow=false;
 void add(uintptr_t owner,uint64_t layer,unsigned role){
  if(!owner||!layer||layer>>62||!role||role>2)return;
  for(unsigned i=0;i<count;++i){
   auto& c=entries[i];
   if(c.owner==owner&&c.layer==layer&&c.role==role)return;
   if(c.owner==owner||c.layer==layer)c.role=role=0;
  }
  if(count==64){overflow=true;return;}
  entries[count++]={owner,layer,role};
 }
};

struct Published { uint64_t ids[64]{}; unsigned count=0; };
// Backdrop and clip layers have different engine IDs. Join them only
// inside one verified tree scan, then discard the transient Dart owner.
struct Backdrops {
 struct Entry {uintptr_t owner;uint64_t id;unsigned role;};
 Entry entries[64]{};
 unsigned count=0;
 bool overflow=false;
 void add(uintptr_t owner,uint64_t id,unsigned role=0){
  if(!owner||!id)return;
  if(count==64){overflow=true;return;}
  entries[count++]={owner,id,role};
 }
 uint64_t for_owner(uintptr_t owner)const{
  if(overflow)return 0;
  uint64_t id=0;
  for(unsigned i=0;i<count;++i)if(entries[i].owner==owner){
   if(id&&id!=entries[i].id)return 0;
   id=entries[i].id;
  }
  for(unsigned i=0;i<count;++i)if(entries[i].id==id&&entries[i].owner!=owner)return 0;
  return id;
 }
};
// A BackdropFilterLayer can keep its original filter even after the
// corresponding render object has been updated. Its native ID proves the
// material role independently of the presence of an outer clip.
// Publication and lookup share the scene mutex. Index by native ID so the
// raster thread only inspects one bucket while holding it. An ID can have
// multiple live owners during rebind, so never stop at the first hit.
using SceneIndex=home_role_cache::ObjectIndex<128,256,uint64_t>;
struct BackdropRoles {
 struct Binding {uint64_t id;unsigned role;uint64_t token;};
 Binding rows[128]{};
 SceneIndex byBackdrop;
 uint64_t sequence=0;
 unsigned lookup(uint64_t id)const{
  if(!id)return 0;
  unsigned role=0;
  auto conflict=byBackdrop.find(id,[&](unsigned i,uint64_t key){
   if(rows[i].id!=key)return false;
   if(role)return true;
   role=rows[i].role;
   return false;
  });
  return conflict==128?role:0;
 }
 void retire(Published& previous){
  for(unsigned i=0;i<previous.count;++i)for(auto& row:rows)
   if(row.token==previous.ids[i]){
    byBackdrop.replace(unsigned(&row-rows),row.id,0);
    row={};break;
   }
  previous={};
 }
 bool publish(Published& previous,const Backdrops& scenes){
  Binding next[64]{};
  unsigned count=0;
  if(!scenes.overflow)for(unsigned i=0;i<scenes.count;++i){
   const auto& entry=scenes.entries[i];
   if(!entry.role||scenes.for_owner(entry.owner)!=entry.id)continue;
   bool seen=false;
   for(unsigned j=0;j<count;++j)if(next[j].id==entry.id){
    seen=true;
    if(next[j].role!=entry.role)next[j].role=0;
   }
   if(!seen)next[count++]={entry.id,entry.role,0};
  }
  unsigned kept=0,total=0;
  for(unsigned i=0;i<count;++i)if(next[i].role){
   ++total;
   // Use the existing backdrop index while holding the scene mutex. A
   // matching ID can belong to another live tree, so still check ownership.
   byBackdrop.find(next[i].id,[&](unsigned slot,uint64_t key){
    const auto& row=rows[slot];
    if(row.id==key&&row.role==next[i].role)
     for(unsigned j=0;j<previous.count;++j)if(previous.ids[j]==row.token)++kept;
    return false;
   });
  }
  const unsigned oldCount=previous.count;
  if(total==kept&&kept==oldCount)return false;
  retire(previous);
  for(unsigned i=0;i<count;++i)if(next[i].role)for(auto& row:rows)if(!row.id){
   byBackdrop.replace(unsigned(&row-rows),0,next[i].id);
   row=next[i];row.token=++sequence;previous.ids[previous.count++]=row.token;break;
  }
  return kept!=previous.count||kept!=oldCount;
 }
 void clear(){byBackdrop={};for(auto& row:rows)row={};}
};
struct SceneLinks {
 struct Link {uint64_t clip,backdrop;};
 Link links[128]{};
 SceneIndex byBackdrop;
 void retire(const Published& old){
  for(auto& link:links)if(link.clip)
   for(unsigned i=0;i<old.count;i++)if(link.clip==old.ids[i]){
    byBackdrop.replace(unsigned(&link-links),link.backdrop,0);
    link={};break;
   }
 }
 void publish(const Scan& scan,const Backdrops& scenes,const Published& current){
  if(scan.overflow||!scenes.count)return;
  for(unsigned i=0;i<scan.count;++i){
   const auto& c=scan.entries[i];
   if(!c.role)continue;
   bool bound=false;
   for(unsigned j=0;j<current.count;++j)bound|=current.ids[j]==c.layer;
   if(!bound)continue;
   const auto id=scenes.for_owner(c.owner);
   if(id&&id!=c.layer)for(auto& link:links)if(!link.clip){
    byBackdrop.replace(unsigned(&link-links),0,id);
    link={c.layer,id};break;
   }
  }
 }
 uint64_t lookup(uint64_t backdrop)const{
  uint64_t id=0;
  if(!backdrop)return 0;
  auto conflict=byBackdrop.find(backdrop,[&](unsigned i,uint64_t key){
   if(links[i].backdrop!=key)return false;
   if(id&&id!=links[i].clip)return true;
   id=links[i].clip;
   return false;
  });
  return conflict==128?id:0;
 }
};
struct Registry {
 // Multiple live cards can have the same low bits after a scene rebuild.
 // Never evict another owner merely to install an unverified replacement.
 uint64_t slots[256][4]{};
 unsigned lookup(uint64_t id) const {
  if(!id||id>>62)return 0;
  for(const auto& slot:slots[id%256]){
   auto value=__atomic_load_n(&slot,__ATOMIC_ACQUIRE);
   if(value>>2==id)return value&3;
  }
  return 0;
 }
 void forget(uint64_t id){
  if(!id||id>>62)return;
  for(auto& slot:slots[id%256]){
   auto old=__atomic_load_n(&slot,__ATOMIC_ACQUIRE);
   if(old>>2==id)__atomic_compare_exchange_n(&slot,&old,0,false,__ATOMIC_ACQ_REL,__ATOMIC_ACQUIRE);
  }
 }
 void retire(Published& previous){
  for(unsigned i=0;i<previous.count;++i)forget(previous.ids[i]);
  previous={};
 }
 unsigned publish(Published& previous,const Scan& scan){
  Published next{};
  unsigned changed=0;
  for(unsigned i=0;i<previous.count;++i){
   const auto id=previous.ids[i];
   bool keep=false;
   for(unsigned j=0;j<scan.count;++j)
    keep|=scan.entries[j].layer==id&&scan.entries[j].role;
   if(!keep||scan.overflow)forget(id);
  }
  if(!scan.overflow)for(unsigned i=0;i<scan.count;++i){
   const auto& c=scan.entries[i];
   if(!c.role)continue;
   const auto before=lookup(c.layer);
   if(before!=c.role){
    if(before)forget(c.layer);
    for(auto& slot:slots[c.layer%256]){
     uint64_t empty=0;
     if(__atomic_compare_exchange_n(&slot,&empty,(c.layer<<2)|c.role,false,__ATOMIC_RELEASE,__ATOMIC_RELAXED)){
      ++changed;break;
     }
    }
   }
   if(lookup(c.layer)==c.role)next.ids[next.count++]=c.layer;
  }
  previous=next;
  return changed;
 }
 void clear(){for(auto& bucket:slots)for(auto& slot:bucket)__atomic_store_n(&slot,0,__ATOMIC_RELEASE);}
};

// Both the native clip and the glass shader must start with the unscaled
// logical radii. Keep square-card alignment independent of the slider.
template<class Radii> Radii scaled(Radii source,float width,float height,unsigned percent){
 const float limit=std::fmin(width,height)*.5f;
 for(auto* corner:{&source.tl,&source.tr,&source.bl,&source.br}){
  corner->x=std::fmin(corner->x*(percent*.01f),limit);
  corner->y=std::fmin(corner->y*(percent*.01f),limit);
 }
 return source;
}

template<class Radii> bool card(float width,float height,const Radii& r){
 if(!std::isfinite(width)||!std::isfinite(height)||width<=0||height<=0)return false;
 const float half=std::fmin(width,height)*.5f;
 bool rounded=false,circle=std::fabs(width-height)<.01f;
 for(auto corner:{r.tl,r.tr,r.bl,r.br}){
  if(!std::isfinite(corner.x)||!std::isfinite(corner.y)||corner.x<0||corner.y<0)return false;
  rounded|=corner.x>0&&corner.y>0;
  circle&=corner.x>=half-.01f&&corner.y>=half-.01f;
 }
 return rounded&&!circle;
}

// The verified glass filter's radius is in physical pixels, even when
// its SaveLayer is zooming. Never use an animated matrix for conversion.
template<class Radii> bool filter_base(float width,float height,float pixels,float density,Radii& result){
 if(!std::isfinite(density)||density<=0||density>16||!std::isfinite(pixels)||pixels<=0)return false;
 const float r=pixels/density;
 if(!(r>0&&r<std::fmin(width,height)*.5f-.01f))return false;
 const Radii raw{{r,r},{r,r},{r,r},{r,r}};
 if(!card(width,height,raw))return false;
 result=raw;
 return true;
}
}
