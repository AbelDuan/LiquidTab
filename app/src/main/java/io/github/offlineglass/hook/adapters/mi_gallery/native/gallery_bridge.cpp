// Impeller supplies the live scene behind the home panels and the photo actions.
// The engine retains original clips, artwork, scene input, actions and animation.
#include <android/log.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <stdio.h>
#include <sys/stat.h>
#include <time.h>
#include <atomic>
#include <mutex>
#include <fcntl.h>
#include <linux/futex.h>
#include <sys/syscall.h>
#include <zlib.h>
#include "gallery_renderer_contract.h"
#include "gallery_footer.h"
#include "gallery_surface.h"
#include "gallery_viewer.h"
#include "gallery_shader.generated.h"

// The installed engine is a large uncompressed APK entry. Keep the reader's
// full CRC check but let Android's zlib process it in bulk. Only this library
// redirects the portable XZ reader's byte-at-a-time CRC32 implementation.
extern "C" uint32_t __wrap_xz_crc32(const uint8_t* data,size_t size,uint32_t seed) {
 return static_cast<uint32_t>(crc32(seed,data,static_cast<uInt>(size)));
}

using byte=unsigned char;
static gallery::RendererContract renderer;
static std::atomic<bool> ready;
static std::atomic<bool> enabled;
static std::atomic<uint64_t> evidence;
static const gallery::Footer* shared;
constexpr char kFooter[]="/data/local/tmp/liquidtab-gallery/footer-v6.bin";
constexpr uint64_t kAccepted = 0x474c0002;
extern "C" void gallery_save_layer_hook();
extern "C" {
__attribute__((visibility("hidden"))) void* gallery_save_layer_original=nullptr;
}
static void log(const char* event){__android_log_print(ANDROID_LOG_INFO,"LiquidTabGalleryNative","%s",event);}
template<class T> static T& at(void* p,size_t n){return *reinterpret_cast<T*>(static_cast<byte*>(p)+n);}
static bool snapshot(gallery::Footer& footer) {
 // Clip, filter and artwork arrive separately. A host write between these
 // callbacks must not restore native icons for a single cached display list.
 // Only carry a validated snapshot through the immediately following write.
 static thread_local gallery::Footer last{};
 auto seq = __atomic_load_n(&shared->sequence, __ATOMIC_ACQUIRE);
 if (!seq) { last.sequence=0; return false; }
 if (seq != last.sequence && !(seq & 1)) {
  memcpy(&footer, shared, sizeof(footer));
  __atomic_thread_fence(__ATOMIC_ACQUIRE);
  const auto after=__atomic_load_n(&shared->sequence, __ATOMIC_RELAXED);
  if (seq == after && footer.sequence == seq && footer.pid == getpid()) last=footer;
  seq=after;
 }
 if (!last.sequence || !seq || (seq != last.sequence && seq != last.sequence+1)) return false;
 footer=last;
 timespec now{};
 clock_gettime(CLOCK_BOOTTIME, &now);
 const auto age = now.tv_sec * 1000 + now.tv_nsec / 1000000 - footer.elapsed;
 return age >= 0 && age < 1500;
}
static bool matrix(void* canvas,float out[16]){
 if(!canvas)return false;
 uint64_t index=at<uint64_t>(canvas,0x138)+at<uint64_t>(canvas,0x140);
 if(!index||index>10000)return false;--index;
 void** blocks=at<void**>(canvas,0x120);if(!blocks)return false;
  if(!blocks[index/16])return false;
  byte* state=static_cast<byte*>(blocks[index/16])+(index%16)*0x260;
 memcpy(out,state,64);for(int i=0;i<16;i++)if(!isfinite(out[i]))return false;
 return true;
}
#include "gallery_material.h"
#include "gallery_video.h"
namespace gallery_frame { static void requestPressFrame(); }
#include "gallery_backdrop.h"
struct Layer { void* filter; void* bounds; };

static void videoInput(void* canvas,const void* paint,gallery::Footer& f,const float* m,
                       gallery::Box plate,bool playback) {
 // The previous video can still own a decoded image when the next photo
 // starts painting. A passive row alone cannot authorize importing it.
 const auto now=backdrop::timestamp();
 const bool proven=playback || (!gallery::visualOnly(f) && !(f.frame&0x01000000u)) || gallery::playerPair(f) ||
     backdrop::playback.current(canvas,f,now);
 const bool submitted=proven && gallery::video::underlay(renderer,canvas,paint,f,m,plate);
 const uint64_t flag=submitted?(playback?262144:524288):1048576;
 if (!(evidence.load()&flag) && !(evidence.fetch_or(flag)&flag)) {
  if (submitted) log(playback?"video playback PassBlur submitted":"video actions PassBlur submitted");
  else log("video window texture unavailable, using current canvas with Glasmio finish");
 }
 static thread_local gallery::video::Retry retry;
 if (submitted) {
  if (playback) retry.submitted();
 } else {
  if (proven && renderer.videoDraw && renderer.videoSize && renderer.videoImport && retry.request(f,now))
   gallery_frame::requestPressFrame();
  // Only the copied image needs a plate-sized sampling clamp. Keep the
  // original route ticket intact for press ownership and draw proofs.
  f.playback.windowWidth=f.playback.windowHeight=0;
 }
}

extern "C" __attribute__((visibility("hidden"))) Layer gallery_select_layer(void* canvas,void* filter,void* bounds,const void* paint){
 const Layer original{filter,bounds};
 if (!filter || !enabled.load(std::memory_order_acquire)) return original;
 const auto type=at<uintptr_t>(filter,0);
 const bool directBlur=type==renderer.blur;
 auto& header=backdrop::header;
 const bool pairing=(header.pending || header.painted) && header.owner==canvas;
 auto& menu=backdrop::menu;
 // A retained ClipPath doesn't guarantee a fresh round-rect callback.
 // Inspect eligible home filters even before Flutter publishes the rows.
 const bool home=gallery::HeaderPair::menuPass(__atomic_load_n(&shared->home.active,__ATOMIC_RELAXED));
 const bool player=backdrop::playback.pending(canvas);
 const bool editor=canvas && backdrop::viewerCandidate.canvas==canvas;
 if (type!=renderer.compose && !(directBlur && (pairing || home || player || editor))) return original;
 gallery::Footer footer;
 float m[16];
 if (!snapshot(footer) || !matrix(canvas,m)) return original;
 if (pairing && gallery::HeaderPair::single(footer))
    header.incomingPhotos(canvas,footer,{},backdrop::timestamp(),false);
 auto role = gallery::match(footer, m, &at<float>(filter,8));
 const bool popup=home && role==gallery::Other && !menu.transforming &&
     gallery::MenuDraw::eligible(footer) && gallery::aligned(m);
 const bool contracting=gallery::homeActive(footer) && backdrop::coveredRow.canvas==canvas &&
     backdrop::coveredRow.pending!=gallery::Other;
 if (role == gallery::Other && !pairing && !popup && !gallery::covered(footer) && !contracting && !editor && !player) return original;
 struct HeaderBounds {gallery::Box rect; uint32_t present;};
 const bool headerDraw=pairing && gallery::aligned(m);
 const auto* region=&at<float>(filter,8);
 const gallery::Box local{region[0],region[1],region[0]+region[2],region[1]+region[3]};
 const auto circle=(headerDraw || popup) ? gallery::screen(m,local) : gallery::Box{};
 // The popup returns its icon to the single existing plate. A footer
 // between the two callbacks must never cause another background read.
 if (popup && menu.tryDock(canvas,footer,circle,local,backdrop::timestamp(),gallery::MenuDraw::Filter)) {
    static thread_local HeaderBounds slot;
    slot={gallery::local(m,gallery::HeaderPair::surface(footer)),1};
    return {nullptr,&slot};
 }
 // No second disk, even for an inset pass with a different tint stack.
 // Keep the ordinary layer for the foreground, but replace BOTH its
 // clipping path and its local coverage. Nulling the blur alone leaves
 // the circular offscreen group composited over the first glass.
 const auto* pending=popup && headerDraw ? menu.pending(canvas,backdrop::timestamp()) : nullptr;
 if (headerDraw && (!pending || !gallery::samePlate(pending->clip,circle)) &&
     header.reuse(canvas,footer,circle,backdrop::timestamp())) {
  menu.sibling(canvas,footer,circle,backdrop::timestamp());
  static thread_local HeaderBounds children;
  children={gallery::local(m,header.target),1};
  if (!(evidence.load()&8192) && !(evidence.fetch_or(8192)&8192)) log("header second backdrop cleared");
  return {nullptr,&children};
 }
 void* blur=filter;
 if (directBlur) {
  // The editor can lead both the accessibility row and the player.
  // Only its pending clip on this canvas may proceed to accept(), which
  // rechecks the exact bounds, route ticket and paired home geometry.
  const bool openingEditor=editor && gallery::homeActive(footer) && !backdrop::outgoingViewer(footer);
  if (!pairing && !popup && !player && !openingEditor && (!gallery::covered(footer) || gallery::preview(footer) ||
      (!footer.viewerId && !gallery::playerPair(footer) && !editor))) return original;
 } else {
  void* outer=at<void*>(filter,40);
  blur=at<void*>(filter,56);
  if (!outer || !blur || at<uintptr_t>(blur,0)!=renderer.blur || !colorStack(outer)) return original;
 }
 if (popup) {
   if (auto* draw=menu.filter(canvas,footer,circle,local,backdrop::timestamp())) {
     const auto& card=draw->pose;
     const bool onHeader=menu.usesHeader(*draw,canvas,footer,backdrop::timestamp());
     // Parent and child may both be submitted during the same cascade.
     static thread_local Material panels[3]{};
     auto& panel=panels[card.kind-1];
     if (!onHeader && !panel.prepare(blur)) return original;
     // SaveLayer bounds and the runtime filter must follow the same
     // physical contour. Enlarging only the shader crops the spring.
     static thread_local HeaderBounds targets[3];
     auto& target=targets[card.kind-1];
     const auto box=gallery::local(m,card.plate);
     target={box,1};
     void* replacement=nullptr;
     if (!onHeader) {
       replacement=panel.menu(filter,footer,card);
       const float rect[]{box.left,box.top,box.width(),box.height()};
       memcpy(static_cast<byte*>(replacement)+8,rect,sizeof(rect));
     }
     menu.submitted(footer,*draw);
     if (draw->moving) gallery_frame::requestPressFrame();
     const auto proof=footer.home.selectionProbe;
     if (menu.acceptsProof(footer,card.kind,onHeader) &&
         syscall(SYS_futex,&shared->home.selectionProbe,FUTEX_WAKE_BITSET,
             1,nullptr,nullptr,gallery::selectionBit(proof))>0) menu.receipt=proof;
     const uint64_t flag=uint64_t(1)<<(32+card.kind);
     if (!(evidence.load()&flag) && !(evidence.fetch_or(flag)&flag))
       log(card.kind==1?"sort menu glass bound":card.kind==2?"more menu glass bound":"child menu glass bound");
     return {replacement,&target};
   }
 }
 const auto confirmed=headerDraw ? header.confirm(canvas,footer,circle,backdrop::timestamp()) : 0u;
 if (confirmed) {
   const auto& recovery=menu.absorption;
   const auto plate=recovery.kind ? recovery.plate : header.target;
   static thread_local Material sharedHeader{};
   const auto box=gallery::local(m,plate);
   static thread_local HeaderBounds target;
   target={box,1};
   menu.shared(canvas,footer,header.target,confirmed,backdrop::timestamp());
   // Retain the native child and its input. While open the popup owns
   // the whole source, including the unpressed end of the capsule.
   if (header.covered && !recovery.kind) return {nullptr,&target};
   if (!sharedHeader.prepare(blur)) {header={};return original;}
   void* replacement=recovery.kind ? sharedHeader.menu(filter,footer,recovery)
                                  : sharedHeader.viewer(filter,footer,m,plate,{},0);
   float rect[]{box.left,box.top,box.width(),box.height()};
   memcpy(static_cast<byte*>(replacement)+8,rect,sizeof(rect));
   menu.headerPainted=true;
   if (recovery.kind) gallery_frame::requestPressFrame();
   if (!(evidence.load()&4096) && !(evidence.fetch_or(4096)&4096)) log("header shared glass bound");
   return {replacement,&target};
 }
 if ((player || editor) && gallery::aligned(m)) {
  const auto* r=&at<float>(filter,8);
  const auto plate=gallery::screen(m,{r[0],r[1],r[0]+r[2],r[1]+r[3]});
  const int page=player?backdrop::playback.accept(canvas,footer,plate,backdrop::timestamp()):-1;
  if (page>=0) {
   if (gallery::needsViewerProof(footer)) backdrop::viewerCandidate.drawn(footer,backdrop::timestamp());
   // Each filter retains its own uniform block. Painting the action row
   // must not overwrite the player uniforms in the same Impeller frame.
   static thread_local Material playbackLayers[2]{};
   auto& playbackGlass=playbackLayers[page];
   if (!playbackGlass.prepare(blur)) return original;
   const auto playerClip=backdrop::playback.pages[page].clip;
   if (gallery::homeActive(footer) && !backdrop::outgoingViewer(footer))
    backdrop::viewerCandidate.notify(footer);
   gallery::applyPlaybackOptics(footer);
   // Both pages show their covers during horizontal travel. PassBlur
   // belongs to the decoder window and may still describe the last
   // stationary video. Never insert it over either moving cover.
   const bool movingCover=gallery::pagingPlayback(footer,playerClip);
   if (!movingCover) videoInput(canvas,paint,footer,m,playerClip,true);
   if (!(evidence.load()&65536) && !(evidence.fetch_or(65536)&65536)) log("video playback glass bound");
   return {playbackGlass.viewer(filter,footer,m,playerClip,{},0,movingCover),bounds};
  }
  if (editor && backdrop::viewerCandidate.accept(canvas,footer,plate,
      backdrop::playback.current(canvas,footer,backdrop::timestamp()))) {
   backdrop::coveredRow={};
   if (!footer.glass) return original;
   static thread_local Material viewer{};
   if (!viewer.prepare(blur)) return original;
   if (gallery::videoViewer(footer)) {
    videoInput(canvas,paint,footer,m,plate,false);
    if (!(evidence.load()&131072) && !(evidence.fetch_or(131072)&131072)) log("video action glass bound");
   } else if (!(evidence.fetch_or(256)&256)) log("photo action glass bound");
   auto& drawing=backdrop::viewerDraw;
   drawing.begin(canvas,footer,plate);
   return {viewer.viewer(filter,footer,m,plate,drawing.feedback.button,drawing.feedback.amount),bounds};
  }
 }
 if (directBlur) return original;
 if (gallery::covered(footer) || contracting) {
  const auto* r=&at<float>(filter,8);
  if (!gallery::aligned(m)) return original;
  auto& row=backdrop::coveredRow;
  const auto now=backdrop::timestamp();
  row.confirm(canvas,footer,gallery::screen(m,{r[0],r[1],r[0]+r[2],r[1]+r[3]}),now);
  // If the independent action painted first, one extra traversal now
  // has its matching left panel. Never poll for subsequent frames.
  if (row.confirmed==gallery::Panel && backdrop::wideAnchor.remember(footer,row.widePanel,now))
      gallery_frame::requestPressFrame();
  if (row.confirmed!=gallery::Other) role=row.confirmed;
  if (row.confirmed==gallery::Search) {
      if (backdrop::returning.finishInk(footer,row.ink)) gallery_frame::requestPressFrame();
      if (contracting) {
          // Both shrinking clips and their filters agree. The child
          // window must hand off before Gallery removes the tab nodes.
          backdrop::returning.viewer(now);
          backdrop::viewerCandidate.notify(footer);
      } else if (row.pageMoving()) {
          // The grid is visible underneath the album card in both
          // directions. A translated full-size row, a small growing
          // copy and a paused preview are all still non-interactive.
          backdrop::returning.previousAt=0;
      } else if (backdrop::returning.home(footer,row.scale,now,backdrop::justLifted(footer,now)))
          backdrop::viewerCandidate.notify(footer);
      else if (backdrop::returning.verify(footer,row.scale,now))
          gallery_frame::requestPressFrame();
  }
 }
 if (role!=gallery::Panel && role!=gallery::Search) return original;
 backdrop::pending[role-1].take(canvas,footer);
 if (gallery::covered(footer) || contracting) backdrop::coveredRow.project(footer);
 static thread_local Material materials[2]{};
 auto& material = materials[role - 1];
 if (!material.prepare(blur)) return original;
 const gallery::Surface surface(footer,role==gallery::Panel);
 const auto box=gallery::local(m,surface.bounds);
 struct OptionalRect {gallery::Box rect; uint32_t present;};
 static thread_local OptionalRect targets[2];
 auto& target=targets[role-1];
 target={box,1};
 void* replacement = material.apply(filter, footer, m[0], m[5], role==gallery::Panel);
 if (role==gallery::Panel && !contracting && footer.generation && footer.home.active==1 &&
     footer.home.selectionProbe && !footer.viewerId)
     backdrop::selection.panel(canvas,footer,backdrop::timestamp());
 if (gallery::covered(footer) && !gallery::preview(footer))
     material.homeArtwork(footer,role,backdrop::coveredRow.ink);
 float rect[]{box.left,box.top,box.width(),box.height()};
 memcpy(static_cast<byte*>(replacement)+8,rect,sizeof(rect));
 material.region(m,box.left,box.top,box.width(),box.height());
 if (!(footer.lens[0]>0))
     material.contour(role==gallery::Panel?footer.panelPath:nullptr,box.width()*m[0],box.height()*m[5]);
 for (int i=0;i<4;++i) material.uniforms[kUniform_cornerRadii+i]=box.height()*m[5]*.5f;
 if (!(evidence.fetch_or(role) & role)) log(role == gallery::Panel ? "tab backdrop bound" : "search backdrop bound");
 if (role==gallery::Panel && footer.frame) {
  static thread_local bool held=false,reported=false;
  if (!reported && footer.lift>.8f && !held) { log("lifted photo layer drawn"); held=true; }
  if (!reported && held && footer.lift==0) { log("resting photo layer restored"); reported=true; }
 }
 return {replacement,&target};
}
static void absoluteJump(byte* p,void* target){
 uint32_t code[2]={0x58000051,0xd61f0220};memcpy(p,code,8);memcpy(p+8,&target,8);
}
static bool installHook(uintptr_t address,void* hook,void** original){
 if (!address) return false;
 // The existing trampoline can replay a stack push/subtraction only.
 const uint32_t op=*reinterpret_cast<const uint32_t*>(address);
 if ((op&0xffc003e0)!=0x6d8003e0 && (op&0xffc003e0)!=0xa98003e0 &&
     (op&0xffc00fe0)!=0xfc000fe0 && (op&0xffc003ff)!=0xd10003ff) return false;
 byte* target=reinterpret_cast<byte*>(address);const size_t page=sysconf(_SC_PAGESIZE);
 uintptr_t base=reinterpret_cast<uintptr_t>(target)&~(page-1);byte* relay=nullptr;
 for(uintptr_t distance=page;distance<0x07f00000&&!relay;distance+=page){
  for(int attempt=0;attempt<2;attempt++){
   int direction=attempt?-1:1;
   uintptr_t hint=base+direction*distance;
   void* p=mmap(reinterpret_cast<void*>(hint),page,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS|MAP_FIXED_NOREPLACE,-1,0);
   if(p!=MAP_FAILED){relay=static_cast<byte*>(p);break;}
  }
 }
 if(!relay)return false;
 absoluteJump(relay,hook);
 memcpy(relay+32,target,4);absoluteJump(relay+36,target+4);
 if(mprotect(relay,page,PROT_READ|PROT_EXEC))return false;
 __builtin___clear_cache(reinterpret_cast<char*>(relay),reinterpret_cast<char*>(relay+64));
 *original=relay+32;
 if(mprotect(reinterpret_cast<void*>(base),page,PROT_READ|PROT_WRITE|PROT_EXEC))return false;
 intptr_t delta=relay-target;uint32_t branch=0x14000000|((delta>>2)&0x03ffffff);
 __atomic_store_n(reinterpret_cast<uint32_t*>(target),branch,__ATOMIC_RELEASE);
 __builtin___clear_cache(reinterpret_cast<char*>(target),reinterpret_cast<char*>(target+4));
 mprotect(reinterpret_cast<void*>(base),page,PROT_READ|PROT_EXEC);
 return true;
}
#include "gallery_frame.h"
static FILE* engineData(bool writing) {
 int fd=open("/data/local/tmp/liquidtab-gallery/engine-data",
    (writing?O_WRONLY:O_RDONLY)|O_CLOEXEC|O_NOFOLLOW|O_NONBLOCK);
 if (fd<0) return nullptr;
 struct stat st{};
 if (fstat(fd,&st) || !S_ISREG(st.st_mode) || st.st_uid || st.st_nlink!=1 ||
    (st.st_mode&022) || (writing && ftruncate(fd,0))) { close(fd); return nullptr; }
 auto* file=fdopen(fd,writing?"wb":"rb");
 if (!file) close(fd);
 return file;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_offlineglass_hook_adapters_mi_1gallery_GalleryFramePulse_prepareEngine(JNIEnv* env,jclass,jstring path) {
 if (getuid()!=0 || !path) return false;
 auto* value=env->GetStringUTFChars(path,nullptr);
 if (!value) return false;
 std::string fileName(value),reason;
 env->ReleaseStringUTFChars(path,value);
 std::vector<unsigned char> bytes;
 home_dock_app::ImageFile image;
 home_engine::Elf elf;
 if (!image.load(fileName.c_str(),bytes,reason) || !elf.open(bytes)) return false;
 FILE* file=engineData(true);
 if (!file) return false;
 bool ok=gallery::metadata::prepare(file,elf);
 fclose(file);
 return ok;
}
static int findEngine(dl_phdr_info* info,size_t,void*){
 if(!info->dlpi_name||!strstr(info->dlpi_name,"/libhyper_os_flutter.so"))return 0;
 std::string reason;
 FILE* file=engineData(false);
 if (!gallery::discoverRenderer(info->dlpi_name,info->dlpi_addr,renderer,reason,file)) log(reason.c_str());
 if (file) fclose(file);
 return 1;
}
extern "C" __attribute__((visibility("default"))) uint64_t gallery_bridge_set_enabled(int value){
 if(!value){enabled.store(false);return 0;}
 if(value!=3 || !ready.load())return 0;
 evidence.store(0);
 enabled.store(true,std::memory_order_release);
 return kAccepted;
}
extern "C" __attribute__((visibility("default"))) uint64_t gallery_bridge_status(){
 return enabled.load()?evidence.load():0;
}
__attribute__((constructor)) static void initialize(){
 char name[128]{};FILE* f=fopen("/proc/self/cmdline","r");if(!f)return;fread(name,1,sizeof(name)-1,f);fclose(f);
 if(strcmp(name,"com.miui.gallery"))return;
 int fd = open(kFooter, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
 struct stat st{};
 if (fd < 0 || fstat(fd,&st) || !S_ISREG(st.st_mode) || st.st_uid || (st.st_mode & 022) ||
     st.st_size != sizeof(gallery::Footer)) {
  if (fd >= 0) close(fd);
  log("footer lease unavailable"); return;
 }
 void* mapping = mmap(nullptr,sizeof(gallery::Footer),PROT_READ,MAP_SHARED,fd,0);
 if (mapping == MAP_FAILED) { close(fd); log("footer mapping unavailable"); return; }
 close(fd);
 shared = static_cast<const gallery::Footer*>(mapping);
 dl_iterate_phdr(findEngine,nullptr);
 if(!renderer.saveLayer){log("native renderer entry contract not verified");return;}
 if(!installHook(renderer.saveLayer,reinterpret_cast<void*>(gallery_save_layer_hook),&gallery_save_layer_original)){
  log("native material unavailable");return;
 }
 using namespace backdrop;
 if (!installHook(renderer.clip,reinterpret_cast<void*>(clip),&originalClip) ||
     !installHook(renderer.drawList,reinterpret_cast<void*>(displayList),&originalList)) {
  log("backdrop clip or foreground isolation unavailable");return;
 }
 if (!gallery_frame::install()) log("UI frame scheduler unavailable");
 if (!renderer.dispatchPointer || !installHook(renderer.dispatchPointer,
        reinterpret_cast<void*>(pointer),&originalPointer)) log("viewer pointer unavailable");
 if (!installHook(renderer.drawText,reinterpret_cast<void*>(drawText),&originalText))
    log("viewer grouped text unavailable");
 if (!installHook(renderer.drawImageRect,reinterpret_cast<void*>(drawImageRect),&originalImageRect))
    log("viewer grouped image unavailable");
 ready.store(true,std::memory_order_release);
 log("native footer material ready");
}
