
#include <link.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#ifdef LIQUIDTAB_LSP_INPROCESS
#include "interaction_state.h"
#else
#include "paged_semantic_contract_v5.h"
#include "provider_refresh.generated.h"
#include "paged_interaction_state_v5.h"
#include "semantics_provider.generated.h"
#include "interaction_contract_v3.generated.h"
#endif
using namespace home_semantics;
using InteractionState=home_interactions::State;
static InteractionState dump{};
static int (*legacy_bindings)(Snapshot*);
#ifdef LIQUIDTAB_LSP_INPROCESS
static int (*refresh_base)(Snapshot*,uint64_t*);
static int (*refresh_graph)(InteractionSnapshot*,uint64_t*);
static uint64_t (*refresh_legacy)(),(*semantic_packets)();
#else
static_assert(Model::legacy_prefix_bytes()==kProviderModelBytes,"owned semantic provider POD layout drift");
static Model model;static Snapshot paged_bindings{};static InteractionSnapshot published{};
static uint64_t paged_revision, interaction_revision;
static pthread_mutex_t model_mutex=PTHREAD_MUTEX_INITIALIZER,publication_mutex=PTHREAD_MUTEX_INITIALIZER;
static bool seeded;
static uint64_t packets,rejections;
#endif
extern "C" void mi_home_source_anchor_hook();extern "C" void mi_home_shortcut_blur_hook();
extern "C" {__attribute__((visibility("hidden"))) void *mi_home_source_anchor_resume,*mi_home_shortcut_blur_resume;
 __attribute__((visibility("hidden"))) uint64_t mi_home_source_anchor[4]{},mi_home_source_density=0,mi_home_native_blur_dp=0,mi_home_config_blur_bits=0,mi_home_config_blur_valid=0;}
static uintptr_t rust,dart,provider;static unsigned rm,dm,pm;static bool ready,enabled;
extern "C" void mi_home_interaction_semantics_hook();extern "C" void mi_home_folder_source_hook();extern "C" void mi_home_folder_source_clear_hook();
extern "C" {__attribute__((visibility("hidden"))) void *mi_home_interaction_previous,*mi_home_folder_source_resume,*mi_home_folder_source_clear_resume;__attribute__((visibility("hidden"))) uint64_t mi_home_folder_source_id=0,mi_home_folder_source_active=0;}
static int modules(dl_phdr_info*i,size_t,void*){
 if(i->dlpi_name&&strstr(i->dlpi_name,"/libapp_launcher.so")){rust=i->dlpi_addr;++rm;}
 if(i->dlpi_name&&strstr(i->dlpi_name,"/libapp.so")){dart=i->dlpi_addr;++dm;}
 if(i->dlpi_name&&strstr(i->dlpi_name,"/libliquidtab_home_semantic_provider.so")){provider=i->dlpi_addr;++pm;}
 return 0;
}
#ifndef LIQUIDTAB_LSP_INPROCESS
extern "C" __attribute__((visibility("hidden"))) void mi_home_interaction_observe(void*,uint64_t window,const void* bytes,uint64_t length,const StringView* strings,uint64_t count,const void*,uint64_t){
 if(!enabled||window!=0)return;
 pthread_mutex_lock(&model_mutex);
 if(!seeded){
  auto* legacy_lock=reinterpret_cast<pthread_mutex_t*>(provider+kProviderModelMutex);
  pthread_mutex_lock(legacy_lock);seeded=model.seed_legacy(reinterpret_cast<void*>(provider+kProviderModel),kProviderModelBytes);pthread_mutex_unlock(legacy_lock);
 }
 if(seeded){Snapshot unused{};InteractionSnapshot next{};model.update(bytes,length,strings,count,unused,&next,false);
  if(next.epoch){
  pthread_mutex_lock(&publication_mutex);
  published=next;
  __atomic_add_fetch(&interaction_revision,1,__ATOMIC_RELEASE);
  if(unused.epoch){
   paged_bindings=unused;
   __atomic_add_fetch(&paged_revision,1,__ATOMIC_RELEASE);
  }
  pthread_mutex_unlock(&publication_mutex);
 }
  else __atomic_add_fetch(&rejections,1,__ATOMIC_RELAXED);
 }
 __atomic_add_fetch(&packets,1,__ATOMIC_RELAXED);pthread_mutex_unlock(&model_mutex);
}
#endif
static int read_interaction_state(InteractionState* out,uint64_t* seen){
 if(!out||!__atomic_load_n(&enabled,__ATOMIC_ACQUIRE))return 0;
#ifdef LIQUIDTAB_LSP_INPROCESS
 refresh_graph(&out->graph,seen);
#else
 if(!seen||*seen!=__atomic_load_n(&interaction_revision,__ATOMIC_ACQUIRE)){
  pthread_mutex_lock(&publication_mutex);
  out->graph=published;
  if(seen)*seen=__atomic_load_n(&interaction_revision,__ATOMIC_RELAXED);
  pthread_mutex_unlock(&publication_mutex);
 }
#endif
 // These fields can change while the same page graph remains published.
 out->source_id=__atomic_load_n(&mi_home_folder_source_id,__ATOMIC_ACQUIRE);out->source_active=__atomic_load_n(&mi_home_folder_source_active,__ATOMIC_ACQUIRE);
 for(unsigned i=0;i<4;i++){uint64_t bits=__atomic_load_n(&mi_home_source_anchor[i],__ATOMIC_ACQUIRE);memcpy(&out->anchor[i],&bits,8);}
 uint64_t density=__atomic_load_n(&mi_home_source_density,__ATOMIC_ACQUIRE),blur=__atomic_load_n(&mi_home_native_blur_dp,__ATOMIC_ACQUIRE);memcpy(&out->density,&density,8);memcpy(&out->native_blur_dp,&blur,8);
 return out->graph.epoch!=0||out->source_id!=0;
}
extern "C" __attribute__((visibility("default"))) int mi_home_copy_interaction_state(InteractionState* out){
 return read_interaction_state(out,nullptr);
}
extern "C" __attribute__((visibility("default"))) int mi_home_refresh_interaction_state(InteractionState* out,uint64_t* seen){
 return read_interaction_state(out,seen);
}
struct Patch{uintptr_t address;void* replacement;void** resume;uint32_t saved;unsigned char* relay;bool chained;};
static Patch patches[5]{};
static void jump(unsigned char*p,void*t){const uint32_t code[]={0x58000051,0xd61f0220};memcpy(p,code,8);memcpy(p+8,&t,8);}
__attribute__((constructor))static void prepare(){
 char name[128]{};FILE*f=fopen("/proc/self/cmdline","r");if(!f)return;fread(name,1,127,f);fclose(f);if(strcmp(name,"com.miui.home"))return;
 dl_iterate_phdr(modules,nullptr);if(rm!=1||dm!=1||pm!=1)return;
 void*old=dlopen("/data/local/tmp/liquidtab-home-probe/libliquidtab_home_semantic_provider.so",RTLD_NOW|RTLD_NOLOAD);if(!old)return;legacy_bindings=(int(*)(Snapshot*))dlsym(old,"mi_home_copy_semantic_bindings");if(!legacy_bindings)return;
 uintptr_t sites[4]{};
#ifdef LIQUIDTAB_LSP_INPROCESS
 refresh_base=reinterpret_cast<decltype(refresh_base)>(dlsym(old,"mi_home_refresh_semantic_snapshot"));
 refresh_graph=reinterpret_cast<decltype(refresh_graph)>(dlsym(old,"mi_home_refresh_interaction_graph"));
 refresh_legacy=reinterpret_cast<decltype(refresh_legacy)>(dlsym(old,"mi_home_refresh_owned_semantics"));
 semantic_packets=reinterpret_cast<decltype(semantic_packets)>(dlsym(old,"mi_home_semantic_packets"));
 if(!refresh_base||!refresh_graph||!refresh_legacy||!semantic_packets)return;
 auto runtime=dlopen(home_runtime_path("libliquidtab_home_runtime.so"),RTLD_NOW|RTLD_NOLOAD);
 auto resolve=runtime?reinterpret_cast<bool(*)(uintptr_t*,size_t)>(dlsym(runtime,"mi_home_resolve_folder_sites")):nullptr;
 const bool resolved=resolve&&resolve(sites,4);
 if(runtime)dlclose(runtime);
 if(!resolved)return;
 auto owned_target=reinterpret_cast<uintptr_t(*)()>(dlsym(old,"mi_home_bridge_target"));
 auto owned_relay=reinterpret_cast<uintptr_t(*)()>(dlsym(old,"mi_home_owned_semantics_relay"));
 const auto semantics_site=owned_target?owned_target():0;
 auto* previous=reinterpret_cast<unsigned char*>(owned_relay?owned_relay():0);
 if(!semantics_site||!previous)return;
 // Keep the bridge identity, but let the provider alone own and decode the
 // window callback. Only install the four local input hooks below.
 patches[0].address=semantics_site;
#else
 if(memcmp(reinterpret_cast<void*>(dart+kSourceAnchorJoin),kSourceAnchorBytes,24)||memcmp(reinterpret_cast<void*>(dart+kShortcutBlurJoin),kShortcutBlurBytes,24))return;
 for(const auto&c:kInteractionChecks)if(memcmp(reinterpret_cast<void*>(dart+c.offset),c.bytes,c.length))return;
 if(memcmp(reinterpret_cast<void*>(rust+kRustSemantics+4),kSemanticsBytes+4,20))return;
 uint32_t branch=*reinterpret_cast<uint32_t*>(rust+kRustSemantics);if(branch>>26!=5)return;
 int64_t imm=branch&0x3ffffff;if(imm&(1<<25))imm-=1<<26;
 auto* previous=reinterpret_cast<unsigned char*>(rust+kRustSemantics+(imm<<2));const uint32_t expected[]={0x58000051,0xd61f0220};
 if(memcmp(previous,expected,8))return;void* destination{};memcpy(&destination,previous+8,8);if(reinterpret_cast<uintptr_t>(destination)!=provider+kProviderHook)return;
 const auto semantics_site=rust+kRustSemantics;
 sites[0]=dart+kFolderSource;sites[1]=dart+kFolderSourceClear;sites[2]=dart+kSourceAnchorJoin;sites[3]=dart+kShortcutBlurJoin;
 mi_home_interaction_previous=previous;
 patches[0]={semantics_site,reinterpret_cast<void*>(mi_home_interaction_semantics_hook),&mi_home_interaction_previous,branch,nullptr,true};
#endif
 patches[1]={sites[0],reinterpret_cast<void*>(mi_home_folder_source_hook),&mi_home_folder_source_resume,*reinterpret_cast<uint32_t*>(sites[0]),nullptr,false};
 patches[2]={sites[1],reinterpret_cast<void*>(mi_home_folder_source_clear_hook),&mi_home_folder_source_clear_resume,*reinterpret_cast<uint32_t*>(sites[1]),nullptr,false};
 patches[3]={sites[2],reinterpret_cast<void*>(mi_home_source_anchor_hook),&mi_home_source_anchor_resume,*reinterpret_cast<uint32_t*>(sites[2]),nullptr,false};
 patches[4]={sites[3],reinterpret_cast<void*>(mi_home_shortcut_blur_hook),&mi_home_shortcut_blur_resume,*reinterpret_cast<uint32_t*>(sites[3]),nullptr,false};ready=true;
}
extern "C" __attribute__((visibility("default"))) uintptr_t mi_home_bridge_target(){return ready?patches[0].address:0;}
extern "C" __attribute__((visibility("default"))) uint64_t mi_home_bridge_status(){
#ifdef LIQUIDTAB_LSP_INPROCESS
 const auto count=ready?semantic_packets():0;
#else
 const auto count=__atomic_load_n(&packets,__ATOMIC_RELAXED);
#endif
 return (count<<8)|(ready?1:0)|(__atomic_load_n(&enabled,__ATOMIC_ACQUIRE)?2:0);
}
extern "C" __attribute__((visibility("default"))) uint64_t mi_home_bridge_metrics(){mi_home_copy_interaction_state(&dump);return reinterpret_cast<uintptr_t>(&dump);}
extern "C" __attribute__((visibility("default"))) uint64_t mi_home_bridge_set_enabled(int v){
 if(!ready)return 0;size_t page=getpagesize();if(!v)__atomic_store_n(&enabled,false,__ATOMIC_RELEASE);
 for(auto&p:patches){
#ifdef LIQUIDTAB_LSP_INPROCESS
  if(&p==patches)continue;
#endif
  auto*t=reinterpret_cast<unsigned char*>(p.address);uintptr_t low=p.address&~(page-1);
  if(v&&!p.relay){
   for(uintptr_t delta=page;delta<0x7f00000&&!p.relay;delta+=page)for(int side=0;side<2;side++){
    void*m=mmap(reinterpret_cast<void*>(side?low-delta:low+delta),page,3,MAP_PRIVATE|MAP_ANONYMOUS|MAP_FIXED_NOREPLACE,-1,0);if(m!=MAP_FAILED){p.relay=static_cast<unsigned char*>(m);break;}}
   if(!p.relay)return 0;jump(p.relay,p.replacement);
   if(!p.chained){memcpy(p.relay+32,&p.saved,4);jump(p.relay+36,t+4);*p.resume=p.relay+32;}
   __builtin___clear_cache(reinterpret_cast<char*>(p.relay),reinterpret_cast<char*>(p.relay+64));if(mprotect(p.relay,page,5))return 0;
  }
  if(mprotect(reinterpret_cast<void*>(low),page,7))return 0;
  uint32_t word=v?0x14000000|(((p.relay-t)>>2)&0x3ffffff):p.saved;__atomic_store_n(reinterpret_cast<uint32_t*>(t),word,__ATOMIC_RELEASE);
  __builtin___clear_cache(reinterpret_cast<char*>(t),reinterpret_cast<char*>(t+4));if(mprotect(reinterpret_cast<void*>(low),page,5))return 0;
 }__atomic_store_n(&enabled,v!=0,__ATOMIC_RELEASE);return mi_home_bridge_status();
}

extern "C" __attribute__((visibility("default"))) uint64_t mi_home_set_menu_blur(uint64_t centi_dp){
 if(centi_dp>10000)return 0;double value=centi_dp?double(centi_dp)/100:.01;uint64_t bits;memcpy(&bits,&value,8);__atomic_store_n(&mi_home_config_blur_bits,bits,__ATOMIC_RELEASE);__atomic_store_n(&mi_home_config_blur_valid,1,__ATOMIC_RELEASE);return 1;
}
extern "C" __attribute__((visibility("default"))) uint64_t mi_home_menu_blur_default(){uint64_t bits=__atomic_load_n(&mi_home_native_blur_dp,__ATOMIC_ACQUIRE);double value;memcpy(&value,&bits,8);return value>=0&&value<=100?uint64_t(value*100+.5):0;}

extern "C" __attribute__((visibility("default"))) int mi_home_copy_semantic_bindings(Snapshot*out){
#ifdef LIQUIDTAB_LSP_INPROCESS
 return out&&__atomic_load_n(&enabled,__ATOMIC_ACQUIRE)?legacy_bindings(out):0;
#else
 if(!out||!enabled)return 0;pthread_mutex_lock(&publication_mutex);*out=paged_bindings;pthread_mutex_unlock(&publication_mutex);
 return out->epoch?1:legacy_bindings(out);
#endif
}

// A renderer holds its own thread-local copy. The atomic publication token
// avoids taking the producer mutex or copying all folder bounds per draw.
extern "C" __attribute__((visibility("default"))) int mi_home_refresh_semantic_snapshot(Snapshot*out,uint64_t* seen){
 if(!out||!seen||!__atomic_load_n(&enabled,__ATOMIC_ACQUIRE))return 0;
#ifdef LIQUIDTAB_LSP_INPROCESS
 return refresh_base(out,seen);
#else
 const uint64_t revision=__atomic_load_n(&paged_revision,__ATOMIC_ACQUIRE);
 if(!revision){
  *seen=0;
  return legacy_bindings(out);
 }
 // Base and paged counters can both start at 1. The first paged frame
 // must always replace the base snapshot even when their counters match.
 constexpr uint64_t paged_source=uint64_t{1}<<63;
 if((revision|paged_source)==*seen)return 1;
 pthread_mutex_lock(&publication_mutex);
 *out=paged_bindings;
 *seen=__atomic_load_n(&paged_revision,__ATOMIC_RELAXED)|paged_source;
 pthread_mutex_unlock(&publication_mutex);
 return 1;
#endif
}

// Called with peer threads RUNNING. The verified native Shell setter queues
// semantics changes on its own task runner; no Dart entry point is called.
extern "C" __attribute__((visibility("default"))) uint64_t mi_home_refresh_owned_semantics(){
#ifdef LIQUIDTAB_LSP_INPROCESS
 return __atomic_load_n(&enabled,__ATOMIC_ACQUIRE)&&refresh_legacy?refresh_legacy():0;
#else
 if(!enabled)return 0;void*owner=*reinterpret_cast<void**>(provider+kProviderOwnerPlatform);
 auto native=*reinterpret_cast<void(**)(void*,bool)>(provider+kProviderNativeSemanticsResume);
 if(!owner||!native)return 0;native(owner,false);native(owner,true);return 1;
#endif
}
