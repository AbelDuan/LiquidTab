#pragma once
#include <android/looper.h>
#include <jni.h>
#include <linux/futex.h>
#include <sys/eventfd.h>
#include <sys/syscall.h>
#include <pthread.h>
#include <mutex>

// The host and Gallery map the same lease. A futex needs no file watches,
// polling, writes to storage or permissions to modify the mapping in Gallery.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_offlineglass_hook_adapters_mi_1gallery_GalleryFramePulse_wake(JNIEnv* env,jclass,jobject buffer) {
    if (!buffer || env->GetDirectBufferCapacity(buffer)!=sizeof(gallery::Footer)) return -1;
    auto* f=static_cast<gallery::Footer*>(env->GetDirectBufferAddress(buffer));
    if (!f) return -1;
    return syscall(SYS_futex,&f->frame,FUTEX_WAKE,1,nullptr,nullptr,0);
}

// Reverse notification only. The mapping in Gallery remains read-only.
// No polling or Binder work on either render thread. Only a live, unchanged
// owner can consume an event. The host ends this wait with its process.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_offlineglass_hook_adapters_mi_1gallery_GalleryFramePulse_awaitDraw(JNIEnv* env,jclass,jobject buffer,jboolean viewer) {
    if (!buffer || env->GetDirectBufferCapacity(buffer)!=sizeof(gallery::Footer)) return -1;
    auto* f=static_cast<gallery::Footer*>(env->GetDirectBufferAddress(buffer));
    if (!f) return -1;
    const auto gen=__atomic_load_n(&f->generation,__ATOMIC_ACQUIRE);
    const auto ticket=gen?gen:__atomic_load_n(&f->frame,__ATOMIC_ACQUIRE);
    // Two independent words in the same read-only mapping. A covered page
    // can submit both surfaces during the same traversal.
    auto* word=viewer?&f->viewerId:&f->generation;
    const auto expected=viewer?__atomic_load_n(word,__ATOMIC_ACQUIRE):gen;
    int result=syscall(SYS_futex,word,FUTEX_WAIT_BITSET,expected,nullptr,nullptr,gallery::routeBit(ticket));
    if (result<0) return errno==EAGAIN || errno==EINTR ? 0 : -1;
    if ((viewer && __atomic_load_n(word,__ATOMIC_ACQUIRE)!=expected) ||
        __atomic_load_n(&f->generation,__ATOMIC_ACQUIRE)!=gen ||
        (!gen && __atomic_load_n(&f->frame,__ATOMIC_ACQUIRE)!=ticket)) return 0;
    return ticket;
}

// One sleeping observer. A selection has its own serial, independent
// of route generations, viewer proof and the frequently updated spring.
extern "C" JNIEXPORT jint JNICALL
Java_io_github_offlineglass_hook_adapters_mi_1gallery_GalleryFramePulse_awaitSelection(JNIEnv* env,jclass,jobject buffer) {
    if (!buffer || env->GetDirectBufferCapacity(buffer)!=sizeof(gallery::Footer)) return -1;
    auto* f=static_cast<gallery::Footer*>(env->GetDirectBufferAddress(buffer));
    if (!f) return -1;
    auto* word=&f->home.selectionProbe;
    const uint32_t probe=__atomic_load_n(word,__ATOMIC_ACQUIRE);
    const int r=syscall(SYS_futex,word,FUTEX_WAIT_BITSET,probe,nullptr,nullptr,gallery::selectionBit(probe));
    if (r<0) return errno==EAGAIN || errno==EINTR ? 0 : -1;
    if (!probe || probe>=0x20000000u || __atomic_load_n(word,__ATOMIC_ACQUIRE)!=probe) return 0;
    return probe;
}
extern "C" JNIEXPORT void JNICALL
Java_io_github_offlineglass_hook_adapters_mi_1gallery_GalleryFramePulse_watchSelection(JNIEnv* env,jclass,jobject buffer,jint probe) {
    if (!buffer || env->GetDirectBufferCapacity(buffer)!=sizeof(gallery::Footer)) return;
    auto* f=static_cast<gallery::Footer*>(env->GetDirectBufferAddress(buffer));
    if (f) syscall(SYS_futex,&f->home.selectionProbe,FUTEX_WAKE_BITSET,1,nullptr,nullptr,~gallery::selectionBit(probe));
}

// Hand off only the previous wait. A listener already armed on the new
// ticket is excluded so publishing cannot impersonate a drawing event.
extern "C" JNIEXPORT void JNICALL
Java_io_github_offlineglass_hook_adapters_mi_1gallery_GalleryFramePulse_rearm(JNIEnv* env,jclass,jobject buffer,jint ticket) {
    if (!buffer || env->GetDirectBufferCapacity(buffer)!=sizeof(gallery::Footer)) return;
    auto* f=static_cast<gallery::Footer*>(env->GetDirectBufferAddress(buffer));
    if (!f) return;
    const auto previous=~gallery::routeBit(ticket);
    syscall(SYS_futex,&f->generation,FUTEX_WAKE_BITSET,1,nullptr,nullptr,previous);
    if (uint32_t(ticket)&0x20000000u)
        syscall(SYS_futex,&f->viewerId,FUTEX_WAKE_BITSET,1,nullptr,nullptr,previous);
}

// A stationary Flutter route has no pending frame when the separate
// navigation window starts moving. Observe Animator on its UI looper and
// request a redraw of its existing layer tree, not a new Dart build.
namespace gallery_frame {
static void *originalRequest, *originalDestroy;
static std::mutex guard;
static void* animators[4]{};
static bool ambiguous;
static ALooper* attached;
static int watch = -1;
static uint32_t consumed;
static uint32_t lastViewer;
static std::atomic<int> pressFd{-1};
static std::atomic<bool> pressPending{false};
static void requestPressFrame() {
    const int fd=pressFd.load();
    if (fd>=0 && !pressPending.exchange(true)) eventfd_write(fd,1);
}
static bool reported;

// Only forward the latest committed frame number. This sleeper owns no UI
// object and cannot call Flutter. The fd and shared mapping have process life.
static void* relay(void*) {
    pthread_setname_np(pthread_self(),"Gallery-motion");
    auto last=__atomic_load_n(&shared->frame,__ATOMIC_ACQUIRE);
    for (;;) {
        auto result=syscall(SYS_futex,&shared->frame,FUTEX_WAIT,last,nullptr,nullptr,0);
        if (result<0 && errno!=EAGAIN && errno!=EINTR) { log("motion wait unavailable"); return nullptr; }
        auto frame=__atomic_load_n(&shared->frame,__ATOMIC_ACQUIRE);
        if (frame==last) {
            // An Albums header can begin painting after the linked home
            // pair, without changing the route ticket or rearming input.
            if (result==0 && (__atomic_load_n(&shared->viewerId,__ATOMIC_ACQUIRE) ||
                __atomic_load_n(&shared->home.active,__ATOMIC_ACQUIRE)==gallery::HeaderPair::albumPaint))
                requestPressFrame();
            continue;
        }
        last=frame;
        if (enabled.load(std::memory_order_relaxed)) eventfd_write(watch,1);
    }
}
static int signal(int fd, int events, void* context) {
    std::lock_guard<std::mutex> lock(guard);
    if (fd!=watch || ALooper_forThread()!=attached || !(events&ALOOPER_EVENT_INPUT)) return 0;
    eventfd_t count;
    if (eventfd_read(fd,&count)) return 1;
    const bool press=pressPending.exchange(false);
    if (ambiguous || !enabled.load(std::memory_order_acquire)) return 1;
    void* animator=nullptr;
    for (auto* candidate:animators) if (candidate) {
        if (animator) return 1;
        animator=candidate;
    }
    gallery::Footer footer;
    if (!animator || animator!=context || !snapshot(footer) || !footer.frame) return 1;
    if (!footer.generation) {
        if (!gallery::covered(footer) || !footer.glass) return 1;
        if (footer.frame & 0x08000000u) {
            // A new semantic pair needs independent draw confirmation.
            // Redraw once on the rising edge, never once per scan.
            if ((!press && consumed==footer.frame) || !footer.panel.width() || !footer.search.width()) return 1;
        } else if (!press) {
            // A screenshot can dismiss all five tool semantics. The linked
            // plates still need one repaint on resume, even on a still grid.
            if (!gallery::redrawCovered(footer,lastViewer,consumed)) return 1;
        }
    } else if (footer.frame==consumed && !(press && gallery::MenuDraw::eligible(footer))) return 1;
    lastViewer=footer.viewerId;
    consumed=footer.frame;
    reinterpret_cast<void(*)(void*,bool)>(originalRequest)(animator,false);
    if (!reported) { log("navigation motion redraw requested"); reported=true; }
    return 1;
}
static void detach() {
    if (!attached) return;
    pressFd.store(-1);
    pressPending.store(false);
    ALooper_removeFd(attached,watch);
    ALooper_release(attached);
    attached=nullptr;
    consumed=0;
}
static void observe(void* animator) {
    std::lock_guard<std::mutex> lock(guard);
    if (ambiguous) return;
    void** empty=nullptr;
    unsigned count=0;
    bool present=false;
    for (auto& p:animators) {
        if (!p) empty=&p;
        else { ++count; if (p==animator) present=true; }
    }
    if (!present) {
        if (!empty) { ambiguous=true; detach(); return; }
        *empty=animator;
        ++count;
    }
    if (count!=1 || attached) return;
    auto* loop=ALooper_forThread();
    if (!loop) { if (!present) log("engine has no UI looper"); return; }
    if (watch<0) {
        watch=eventfd(0,EFD_NONBLOCK|EFD_CLOEXEC);
        pthread_t thread;
        if (watch<0 || pthread_create(&thread,nullptr,relay,nullptr)) {
            if (watch>=0) close(watch);
            ambiguous=true;
            return;
        }
        pthread_detach(thread);
    }
    if (ALooper_addFd(loop,watch,ALOOPER_POLL_CALLBACK,ALOOPER_EVENT_INPUT,signal,animator)!=1) {
        log("motion notification unavailable");
        ambiguous=true; return;
    }
    ALooper_acquire(loop);
    attached=loop;
    pressFd.store(watch);
    log("navigation UI frame source attached");
}
static void request(void* animator,bool regenerate) {
    reinterpret_cast<decltype(&request)>(originalRequest)(animator,regenerate);
    if (enabled.load(std::memory_order_relaxed)) observe(animator);
}
static void destroy(void* animator) {
    {
        std::lock_guard<std::mutex> lock(guard);
        for (auto& p:animators) if (p==animator) { p=nullptr; detach(); }
    }
    reinterpret_cast<decltype(&destroy)>(originalDestroy)(animator);
}
static bool install() {
    return renderer.requestFrame &&
        installHook(renderer.destroyAnimator,reinterpret_cast<void*>(destroy),&originalDestroy) &&
        installHook(renderer.requestFrame,reinterpret_cast<void*>(request),&originalRequest);
}
}
