#pragma once
#include <atomic>
#include "folder_resize_logic.h"
// build.py links the cold-page guard into this runtime. Part 0 deliberately
// has no dlopen handle. Use the same batch registration as the Dock adapter.
extern "C" bool mi_home_guard_protect_dock(const uintptr_t*,unsigned);
namespace home_folder_resize {
static_assert(Count==81,"keep the assembly entry table in sync");
static Sites sites;
static uintptr_t imageBase,relay[Count];
static std::atomic<bool> enabled{false};
static std::atomic<unsigned> proposals{},commits{},previews{};
// Write only at list completion and controller handoff, never per frame.
static std::atomic<unsigned> generatedGrid{},publishedGrid{};
static const char* rejection=nullptr;
static bool prepared=false;
extern "C" __attribute__((visibility("hidden"))) void mi_home_folder_entries();
extern "C" __attribute__((visibility("hidden"))) uintptr_t mi_home_folder_dispatch(Frame* frame){
 auto role=Role(frame->x[17]);
 bool skip=false;
 // Finish mapping already-mounted virtual rows if the module is turned
 // off with an editor open. Never create a new row while disabled.
 if(enabled.load(std::memory_order_acquire)||(role>=SheetAsset&&role<=SheetSelected)||
    role==SheetLoader||role==SheetValue){
  Context ctx{sites,imageBase,*frame};
  auto before=frame->x[0],arg=frame->x[1];
  skip=ctx.apply(role);
  if(skip&&(role==NewLimit||role==InitLimit||role==EndLimit||
      (role==PreviewLimit&&read(ctx.fp()-16)==frame->x[0]))){
   auto axes=ctx.geometry(arg);
   unsigned value=unsigned(axes.x<<16)|unsigned(axes.y);
   (role==PreviewLimit?generatedGrid:publishedGrid).store(value,std::memory_order_relaxed);
  }
  if(role==Snap&&before!=frame->x[0])proposals.fetch_add(1,std::memory_order_relaxed);
  if(role==Height&&ctx.event(ctx.fp()).custom())commits.fetch_add(1,std::memory_order_relaxed);
  if(role==Padding&&(arg!=frame->x[1]||before!=frame->x[0]))previews.fetch_add(1,std::memory_order_relaxed);
 }
 return relay[role]+(skip?48:32);
}
static uint32_t branch(uintptr_t from,uintptr_t to){
 return 0x14000000u|uint32_t(((to-from)>>2)&0x3ffffff);
}
struct Pages {
 uintptr_t list[Count]{};
 unsigned count=0;
 bool add(uintptr_t p){
  const size_t page=getpagesize();
  p&=~(page-1);
  for(unsigned k=0;k<count;k++)if(list[k]==p)return true;
  if(mprotect(reinterpret_cast<void*>(p),page,PROT_READ|PROT_WRITE|PROT_EXEC))return false;
  list[count++]=p;return true;
 }
 ~Pages(){
  while(count)mprotect(reinterpret_cast<void*>(list[--count]),getpagesize(),PROT_READ|PROT_EXEC);
 }
};
// Called only under the runtime configuration lock. Until every site is ready
// all published branches are transparent. Never rewrite active relays.
static const char* prepare(){
 LauncherImage image{"libapp.so"};
 const char* reason="image";
 if(!image.discover([&](const auto& elf,const auto& meta,const auto& compare){
    reason=resolve(elf,meta,compare,sites);return !reason;
 }))return reason;
 uintptr_t pcs[Count];
 unsigned n=0;
 for(unsigned k=0;k<sites.length;k++){
  if(!sites.active(k))continue;
  if(!sites.pc[k]||std::find(pcs,pcs+n,sites.pc[k])!=pcs+n)return "alias";
  pcs[n++]=sites.pc[k];
 }
 if(!mi_home_guard_protect_dock(pcs,n))return "guard-pages";
 imageBase=image.base;
 Pages code,slots;
 uint32_t jump[Count];
 for(unsigned k=0;k<sites.length;k++){
  if(!sites.active(k))continue;
  uintptr_t pc=imageBase+sites.pc[k];
  if(!code.add(pc))return "page";
  auto r=reinterpret_cast<uintptr_t>(mi_home_allocate_relay(pc));
  if(!r||!slots.add(r)||!home_arena::reachable(pc,r))return "relay";
  relay[k]=r;jump[k]=branch(pc,r);
  put(r,0xf81f0ff1u); // str x17,[sp,#-16]!
  put(r+4,0x58000071u);put(r+8,0xd61f0220u);
  put(r+16,reinterpret_cast<uintptr_t>(&mi_home_folder_entries)+16*k);
  put(r+32,0xf84107f1u); // ldr x17,[sp],#16
  put(r+36,read<uint32_t>(pc));put(r+40,branch(r+40,pc+4));
  // A getter hit emulates both the table lookup and its call. The miss path
  // replays the lookup, with the original blr still at its native address.
  // Only the private SVG and heading contexts take these continuations.
  // The native allocator returns to the caller's unmodified stack map.
  auto dest=k==SheetLoader?imageBase+sites.artwork.loader:
            k==SheetValue?imageBase+sites.heading.exit:pc+(getter(k)?8:4);
  if(!home_arena::reachable(r+52,dest))return "relay-range";
  put(r+48,0xf84107f1u);put(r+52,branch(r+52,dest));
  __builtin___clear_cache(reinterpret_cast<char*>(r),reinterpret_cast<char*>(r+56));
 }
 for(unsigned k=0;k<sites.length;k++){
  if(!sites.active(k))continue;
  auto pc=imageBase+sites.pc[k];
  __atomic_store_n(reinterpret_cast<uint32_t*>(pc),jump[k],__ATOMIC_RELEASE);
  __builtin___clear_cache(reinterpret_cast<char*>(pc),reinterpret_cast<char*>(pc+4));
 }
 return nullptr;
}
static void prepare_once(){
 if(!prepared){rejection=prepare();prepared=true;}
}
static void configure(bool on){
 if(on)prepare_once();
 enabled.store(on&&!rejection,std::memory_order_release);
}
static std::string status(){
 if(rejection)return std::string("rejected-")+rejection;
 if(!enabled.load())return "off";
 auto shape=[](unsigned value){return std::to_string(value>>16)+"x"+std::to_string(value&65535);};
 return "ready/"+std::to_string(proposals.load())+"/"+std::to_string(commits.load())+"/"+std::to_string(previews.load())+
   " folder_grid="+shape(generatedGrid.load())+"/"+shape(publishedGrid.load())+
   (sites.gridIssue?std::string(" grid_disabled=")+sites.gridIssue:"")+
   (sites.editIssue?std::string(" grid_edit_disabled=")+sites.editIssue:"")+
   (sites.insetIssue?std::string(" grid_inset_disabled=")+sites.insetIssue:"")+
   (sites.boundsIssue?std::string(" grid_bounds_disabled=")+sites.boundsIssue:"")+
   (sites.desktopTitleIssue?std::string(" folder_title_disabled=")+sites.desktopTitleIssue:"")+
   (sites.sheetIssue?std::string(" grid_sheet_disabled=")+sites.sheetIssue:"")+
   (sites.artworkIssue?std::string(" grid_art_disabled=")+sites.artworkIssue:"")+
   (sites.headingIssue?std::string(" grid_title_disabled=")+sites.headingIssue:"")+
   (sites.fullIssue?std::string(" grid_anim_disabled=")+sites.fullIssue:"")+
   (sites.dragIssue?std::string(" grid_drag_disabled=")+sites.dragIssue:"");
}
}
