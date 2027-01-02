#pragma once

// Share the bounded ELF + mini-debug reader, not the launcher's binding or layout.
#include "../../mi_home/native/inprocess/engine_resolver.h"
#include "gallery_metadata.h"

namespace gallery {
struct RendererContract {
    uintptr_t saveLayer, stage, initShader, copyBlur;
    uintptr_t mapping, effect, runtime, compose, color, blur;
    uintptr_t drawList, clip, round, superellipse, dispatcherSave, save, restore;
    uintptr_t pathTable, polygon, release, init, destroy;
    uintptr_t beginCode, endCode;
    uintptr_t ellipse;
    uintptr_t requestFrame, destroyAnimator;
    uintptr_t dispatchPointer, push, pop, translate, scale;
    uintptr_t drawText, drawImageRect;
    uintptr_t videoImport, videoDraw, videoSize;
};

// Unstripped engine API signatures describe roles. Never resolve application AOT names.
static constexpr const char* signatures[] = {
    "_ZN8impeller6Canvas9SaveLayerERKNS_5PaintENSt3_fl8optionalINS_5TRectIfEEEEPKN7flutter13DlImageFilterENS_20ContentBoundsPromiseEjbNS5_IlEENS5_ImEE",
    "_ZN8impeller12RuntimeStageC2EPKNS_2fb12RuntimeStageERKNSt3_fl10shared_ptrIN3fml7MappingEEE",
    "_ZN5tonic13FfiDispatcherIN7flutter11ImageFilterEMS2_FvPNS1_22ReusableFragmentShaderEEXadL_ZNS2_10initShaderES4_EEE4CallEPNS_13DartWrappableES9_",
    "_ZN7flutter17DlBlurImageFilterC2EPKS0_",
    "_ZTVN3fml15NonOwnedMappingE",
    "_ZTVN7flutter23DlRuntimeEffectImpellerE",
    "_ZTVN7flutter26DlRuntimeEffectImageFilterE",
    "_ZTVN7flutter20DlComposeImageFilterE",
    "_ZTVN7flutter24DlColorFilterImageFilterE",
    "_ZTVN7flutter17DlBlurImageFilterE",
    "_ZN8impeller16DlDispatcherBase15drawDisplayListE5sk_spIN7flutter11DisplayListEEf",
};

// Geometry is optional: a different Path ABI must not disable the independent
// backdrop or cause us to suppress the original selection.
static constexpr char dispatcherSave[] = "_ZN8impeller16DlDispatcherBase9saveLayerERKNS_5TRectIfEERKN7flutter16SaveLayerOptionsEjNS_9BlendModeEPKNS5_13DlImageFilterENSt3_fl8optionalIlEENSE_ImEE";
static constexpr char canvasSave[] = "_ZN8impeller6Canvas4SaveEj";
static constexpr char canvasRestore[] = "_ZN8impeller6Canvas7RestoreEv";
static constexpr char roundTable[] = "_ZTVN8impeller17RoundRectGeometryE";
static constexpr char superellipseTable[] = "_ZTVN8impeller25RoundSuperellipseGeometryE";
static constexpr char ellipseTable[] = "_ZTVN8impeller15EllipseGeometryE";

// Frame requests are optional. Only expose them together with observation of
// a successful Animator request and teardown of that very same receiver.
// Engine::BeginFrame can be specialized to take a different object under
// link-time optimization. Never use that call's first argument as Engine.
static constexpr char animatorDestroy[] = "_ZN7flutter8AnimatorD2Ev";
static constexpr char engineDestroy[] = "_ZN7flutter6EngineD2Ev";
static constexpr char engineDelete[] = "_ZN7flutter6EngineD0Ev";
static constexpr char engineSchedule[] = "_ZN7flutter6Engine13ScheduleFrameEb";
static constexpr char animatorRequest[] = "_ZN7flutter8Animator12RequestFrameEb";

// Public engine roles, independent of Gallery's AOT program. The viewer
// decoration is optional and has no role in dispatching a button action.
static constexpr const char* viewerApi[] = {
    "_ZN7flutter6Engine16DoDispatchPacketENSt3_fl10unique_ptrINS_17PointerDataPacketENS1_14default_deleteIS3_EEEEm",
    "_ZN7flutter26PointerDataPacketConverter7ConvertERKNS_17PointerDataPacketE",
    "_ZN7flutter26PointerDataPacketConverter19UpdateDeltaAndStateERNS_11PointerDataERNS_12PointerStateE",
    "_ZN7flutter21PlatformConfiguration25DispatchPointerDataPacketERKNS_17PointerDataPacketE",
    "_ZN8impeller16DlDispatcherBase4saveEj", "_ZN8impeller16DlDispatcherBase7restoreEv",
    "_ZN8impeller16DlDispatcherBase9translateEff", "_ZN8impeller16DlDispatcherBase5scaleEff"
};

// Optional leaf operations for a whole toolbar recorded as a single list.
static constexpr const char* viewerText="_ZN8impeller16DlDispatcherBase8drawTextERKNSt3_fl10shared_ptrIN7flutter6DlTextEEEff";
static constexpr const char* viewerImage="_ZN8impeller16DlDispatcherBase13drawImageRectE5sk_spIN7flutter7DlImageEERKNS_5TRectIfEES8_NS2_15DlImageSamplingEbNS2_19DlSrcRectConstraintE";

// Only use the window's existing PassBlur input when its owner, import,
// texture size and image draw path all agree. No Gallery AOT names.
static constexpr const char* videoImport="_ZN8impeller13PassBlurState17ConsumePendingAHBEv";
static constexpr const char* videoDraw="_ZN8impeller6Canvas13DrawImageRectERKNSt3_fl10shared_ptrINS_7TextureEEENS_5TRectIfEES8_RKNS_5PaintERKNS_17SamplerDescriptorENS_20SourceRectConstraintE";
static constexpr const char* videoSize="_ZNK8impeller9TextureVK7GetSizeEv";
static void resolveVideo(const home_engine::Elf& elf,uintptr_t base,
        const std::unordered_map<std::string,home_engine::Definition>& defs,RendererContract& r) {
    r.videoImport=r.videoDraw=r.videoSize=0;
    using namespace home_engine;
    auto validated=[&](const char* name)->Binding {
        auto it=defs.find(name);
        if (it==defs.end()) return {};
        const auto& d=it->second;
        if (d.kind!=2 || !d.address || d.address%4 || d.size%4 || d.size<12 || d.size>32768) return {};
        const auto* code=elf.code(d.address,d.size);
        if (!code || (base && memcmp(code,reinterpret_cast<void*>(base+d.address),d.size))) return {};
        return {d.address,d.address,d.address+d.size};
    };
    const auto save=validated(signatures[0]),importer=validated(videoImport),
        draw=validated(videoDraw),size=validated(videoSize),image=validated(viewerImage);
    if (!save.address || !importer.address || !draw.address || !size.address || !image.address) return;
    Resolver layout;
    layout.resolve_wallpaper_layout(elf,save,importer);
    if (!layout.wallpaper_save.address || !layout.wallpaper_import.address) return;
    const uint32_t extent[]{0xa9420408,0xaa0803e0,0xd65f03c0};
    if (size.limit-size.address!=sizeof(extent) || memcmp(elf.code(size.address,sizeof(extent)),extent,sizeof(extent))) return;
    // Confirm the image dispatcher uses this exact texture draw, and that
    // DrawImageRect obtains the texture's size through the same virtual slot.
    auto count=[&](const Binding& method,auto matches) {
        int n=0;
        const auto* bytes=elf.code(method.address,method.limit-method.address);
        for (size_t pc=method.address;pc<method.limit;pc+=4) {
            uint32_t op;
            memcpy(&op,bytes+pc-method.address,4);
            if (matches(op,pc)) ++n;
        }
        return n;
    };
    if (!count(image,[&](uint32_t op,size_t pc) { return op>>26==0x25 &&
            destination(op,pc)==int64_t(draw.address); }) ||
        !count(draw,[](uint32_t op,size_t){return op==0xf9401529;}) ||
        !count(image,[](uint32_t op,size_t){return op==0x52802009;})) return;
    r.videoImport=base+importer.address;
    r.videoDraw=base+draw.address;
    r.videoSize=base+size.address;
}
static void resolveViewer(const home_engine::Elf& elf, uintptr_t base,
        const std::unordered_map<std::string,home_engine::Definition>& defs, RendererContract& r) {
    r.dispatchPointer=r.push=r.pop=r.translate=r.scale=0;
    r.drawText=r.drawImageRect=0;
    uintptr_t addr[8]{};
    const unsigned char* code[8]{};
    size_t length[8]{};
    auto resolve=[&](unsigned i)->bool {
        auto it=defs.find(viewerApi[i]);
        if (it==defs.end()) return false;
        const auto& d=it->second;
        if (d.kind!=2 || !d.address || d.address%4 || d.size%4 || d.size<16 || d.size>32768) return false;
        addr[i]=base+d.address;
        for (unsigned j=0;j<i;j++) if (addr[i]==addr[j]) return false;
        length[i]=d.size;
        code[i]=elf.code(d.address,d.size);
        return code[i] && (!base || !memcmp(code[i],reinterpret_cast<void*>(addr[i]),length[i]));
    };
    for (unsigned i=0;i<4;i++) if (!resolve(i)) return;
    auto find=[&](int i,uint32_t value,uintptr_t callee=0)->int {
        for (unsigned n=0;n<length[i];n+=4) {
            uint32_t op;
            memcpy(&op,code[i]+n,4);
            if (!callee ? op==value : (op>>26)==value &&
                    uintptr_t(home_engine::destination(op,addr[i]+n))==callee) return int(n);
        }
        return -1;
    };
    // Confirm conversion -> dispatch, packet stride, X/Y loads, and the
    // argument's begin/end pair used to pass the converted bytes to Dart.
    int convert=find(0,0x25,addr[1]);
    uint32_t entry;
    memcpy(&entry,code[3],4);
    if (convert<0 || find(0,0x25,addr[3])<=convert || find(1,0x52802709)<0 ||
        find(2,0x6d438821)<0 || find(2,0xfd002420)<0 || find(2,0xfd002820)<0 ||
        (entry&0xffc003ff)!=0xd10003ff || find(3,0xaa0103f8)<0 ||
        find(3,0xa9402300)<0 || find(3,0xcb000101)!=find(3,0xa9402300)+4) return;
    r.dispatchPointer=addr[3];
    for (int i=4;i<8;i++) if (!resolve(i) || find(i,0xf941d108)<0 || find(i,0xd63f0100)<0) return;
    if (!r.save || !r.restore || find(4,5,r.save)<0 || find(5,5,r.restore)<0 ||
        find(6,0xa953a40a)<0 || find(7,0xa953a40a)<0) return;
    r.push=addr[4]; r.pop=addr[5]; r.translate=addr[6]; r.scale=addr[7];
    auto leaf=[&](const char* name,uint32_t arg1,uint32_t arg2)->uintptr_t {
        auto it=defs.find(name);
        if (it==defs.end()) return 0;
        const auto& d=it->second;
        if (d.kind!=2 || !d.address || d.address%4 || d.size<128 || d.size>32768 || d.size%4) return 0;
        auto entry=base+d.address;
        for (auto other:addr) if (entry==other) return 0;
        uint32_t words[32];
        auto data=elf.code(d.address,d.size);
        if (!data || (base && memcmp(data,reinterpret_cast<void*>(entry),sizeof(words)))) return 0;
        memcpy(words,data,sizeof(words));
        auto has=[&](uint32_t op) { return std::find(words,words+32,op)!=words+32; };
        return (words[0]&0xffc003e0)==0x6d8003e0 && has(0xf941d108) && has(0xd63f0100) &&
            has(arg1) && has(arg2) ? entry : 0;
    };
    r.drawText=leaf(viewerText,0xad1107e0,0xaa0103f3);
    r.drawImageRect=leaf(viewerImage,0xaa0303f8,0xaa0203f9);
}

static void resolveFrameScheduler(const home_engine::Elf& elf, uintptr_t base,
        const std::unordered_map<std::string,home_engine::Definition>& defs, RendererContract& result) {
    result.requestFrame = result.destroyAnimator = 0;
    struct Entry {
        uint64_t address;
        uint32_t words[256];
        size_t count;
        bool relocatable() const {
            // Same pre-indexed STP or SUB sp prologue supported by installHook.
            return (words[0] & 0xffc003e0) == 0xa98003e0 || (words[0] & 0xffc003ff) == 0xd10003ff;
        }
        size_t callTo(const Entry& callee) const {
            size_t call = 0;
            for (size_t i = 0; i < count; ++i) {
                auto op = words[i];
                if (op >> 26 != 0x25 ||
                    home_engine::destination(op,address+4*i) != int64_t(callee.address)) continue;
                if (!i || call) return 0;
                call = i;
            }
            return call;
        }
    };
    auto read = [&](const char* name, Entry& entry, bool entire = false) {
        auto it = defs.find(name);
        if (it == defs.end()) return false;
        const auto& d = it->second;
        if (d.kind != 2 || !d.address || d.address % 4 || d.size % 4 ||
            d.size < 16 || d.size > 32768 || (entire && d.size > sizeof(entry.words))) return false;
        const auto* code = elf.code(d.address,d.size);
        const size_t size = std::min<size_t>(sizeof(entry.words),d.size);
        if (!code || (base && memcmp(code,reinterpret_cast<void*>(base+d.address),size))) return false;
        entry.address = d.address;
        entry.count = size/4;
        memcpy(entry.words,code,size);
        return true;
    };
    Entry release, destroy, deleting, schedule, request;
    if (!read(animatorDestroy,release) || !read(engineDestroy,destroy,true) ||
        !read(engineDelete,deleting,true) || !read(engineSchedule,schedule,true) ||
        !read(animatorRequest,request) || !request.relocatable() || !release.relocatable() ||
        request.address == release.address || !deleting.callTo(destroy)) return;

    // The tracing wrapper must forward the original regeneration flag, and
    // load the Animator from this Engine. Neither field offset nor register
    // allocation is assumed. A constant true here would rebuild the Dart UI.
    const auto call = schedule.callTo(request);
    if (call < 4) return;
    const auto load = schedule.words[call-2], flag = schedule.words[call-1];
    if ((load & 0xffc0001f) != 0xf9400000 || (flag & 0xffe0ffff) != 0x2a0003e1) return;
    const auto ownerReg = (load >> 5) & 31u, flagReg = (flag >> 16) & 31u;
    if (ownerReg == flagReg || ownerReg < 19 || ownerReg > 28 || flagReg < 19 || flagReg > 28) return;
    bool ownerSaved = false, flagSaved = false;
    for (size_t i = 0; i < call-2; ++i) {
        ownerSaved |= schedule.words[i] == (0xaa0003e0 | ownerReg);
        flagSaved |= schedule.words[i] == (0x2a0103e0 | flagReg);
    }
    if (!ownerSaved || !flagSaved) return;
    // Verify the Engine releases this same Animator member, including its
    // null guard and the argument passed to the destructor. Never load the
    // member from runtime memory or infer this from a neighbouring method.
    const size_t end=destroy.callTo(release);
    if (end<4) return;
    const auto take=destroy.words[end-4], clear=destroy.words[end-3], check=destroy.words[end-2];
    const auto member=take & 31u;
    if ((take & 0xfffffc00)!=(load & 0xfffffc00) || member<19 || member>28 ||
        clear!=((take & 0x003fffe0)|0xf900001f) ||
        (check&0xff00001f)!=(0xb4000000|member) ||
        destroy.words[end-1]!=(0xaa0003e0|(member<<16))) return;
    result.requestFrame=base+request.address;
    result.destroyAnimator=base+release.address;
}

static bool discoverRenderer(const char* fileName, uintptr_t base, RendererContract& result,
                             std::string& reason, FILE* prepared=nullptr) {
    using namespace home_engine;
    home_dock_app::ImageFile image;
    std::vector<unsigned char> bytes;
    if (!image.load(fileName, bytes, reason)) return false;
    Elf elf;
    if (!elf.open(bytes)) { reason = "engine ELF"; return false; }
    std::unordered_map<std::string, Definition> defs;
    std::unordered_set<std::string> needed(std::begin(signatures), std::end(signatures));
    needed.insert(std::begin(viewerApi),std::end(viewerApi));
    needed.insert(viewerText);
    needed.insert(viewerImage);
    needed.insert(videoImport);
    needed.insert(videoDraw);
    needed.insert(videoSize);
    for (const auto* name : {contour_polygon,contour_polygon_builder,contour_polygon_detach,
            contour_release,contour_init,contour_destroy,contour_geometry,contour_source,
            contour_dispatch,clip_geometry_with_aa,clip_geometry,dispatcherSave,canvasSave,
            canvasRestore,roundTable,superellipseTable,ellipseTable,animatorDestroy,engineDestroy,
            engineDelete,engineSchedule,animatorRequest}) needed.insert(name);
    if (!metadata::read(prepared,elf,needed,defs)) engine_metadata(elf, needed, defs);
    uintptr_t addr[std::size(signatures)]{};
    for (size_t i = 0; i < std::size(signatures); ++i) {
        const auto found = defs.find(signatures[i]);
        reason = std::string("missing/ambiguous ABI: ") + signatures[i];
        if (found == defs.end()) return false;
        const auto& d = found->second;
        if (i >= 4 && i < 10) {
            if (d.kind != 1 || d.size != (i < 6 ? 56 : 208) || !elf.data(d.address, d.size)) return false;
            addr[i] = base + d.address + 16;
        } else {
            auto code = elf.code(d.address, d.size);
            if (d.kind != 2 || !code || d.size < 32 || d.size > 32768 || d.address % 4) return false;
            addr[i] = base + d.address;
            if (base && memcmp(code, reinterpret_cast<void*>(addr[i]), 32)) return false;
        }
    }
    auto contains = [&](int index, uint32_t value, uint32_t mask = ~0u, size_t begin = 0) {
        const auto& d = defs.at(signatures[index]);
        auto code = elf.code(d.address, d.size);
        for (size_t i = begin; i + 4 <= std::min<size_t>(d.size, 2048); i += 4) {
            uint32_t w;
            memcpy(&w, code + i, 4);
            if ((w & mask) == value) return true;
        }
        return false;
    };
    // Only relocate a stack push. Verify Paint/Filter argument ownership, Canvas
    // deque (blocks, start, size and stride), and shader holder/uniform layout.
    reason = "SaveLayer arguments";
    uint32_t first;
    memcpy(&first, elf.code(defs.at(signatures[0]).address, 4), 4);
    if ((first & 0xffc003e0) != 0x6d8003e0 ||
        !contains(0, 0xaa0303f7) || !contains(0, 0xaa0103f5)) return false;
    reason = "Canvas matrix stack";
    if (!contains(10, 0xa9538000, 0xffff83e0) || !contains(10, 0xf9409000, 0xffffffe0) ||
        !contains(10, 0x52804c00, 0xffffffe0) || !contains(10, 0xd344fc00, 0xfffffc00)) return false;
    reason = "runtime shader uniform storage";
    if (!contains(2, 0xf9401828) || !contains(2, 0xf9401eb9) ||
        !contains(2, 0xa9446ab9) || !contains(2, 0x3c848002)) return false;
    result = {addr[0], addr[1], addr[2], addr[3], addr[4], addr[5], addr[6], addr[7], addr[8], addr[9]};
    resolveFrameScheduler(elf,base,defs,result);
    reason.clear();
    auto function = [&](const char* name) -> uintptr_t {
        auto it = defs.find(name);
        if (it == defs.end()) return 0;
        const auto& d = it->second;
        const auto* code = elf.code(d.address,d.size);
        if (d.kind != 2 || !code || d.size < 8 || d.size > 32768 || d.address % 4) return 0;
        if (base && memcmp(code,reinterpret_cast<void*>(base+d.address),8)) return 0;
        return base + d.address;
    };
    const auto* clipName = function(clip_geometry_with_aa) ? clip_geometry_with_aa : clip_geometry;
    auto clip = function(clipName);
    if (!clip) return true;
    const auto path = resolve_native_contour(elf,defs,&defs.at(clipName));
    if (!path.table) return true;
    result.pathTable = base + path.table;
    result.polygon = base + path.polygon.address;
    result.release = base + path.release_path.address;
    result.init = base + path.init_path.address;
    result.destroy = base + path.destroy_geometry.address;
    auto table = [&](const char* name) -> uintptr_t {
        auto it = defs.find(name);
        if (it == defs.end()) return 0;
        const auto& d = it->second;
        return d.kind == 1 && d.size == 192 && elf.data(d.address,d.size) ? base+d.address+16 : 0;
    };
    result.round = table(roundTable);
    result.superellipse = table(superellipseTable);
    result.ellipse = table(ellipseTable);
    result.clip = clip;
    result.save = function(canvasSave);
    result.restore = function(canvasRestore);
    resolveViewer(elf,base,defs,result);
    resolveVideo(elf,base,defs,result);
    result.dispatcherSave = function(dispatcherSave);
    const auto* text = elf.named(".text");
    if (!text || !result.save || !result.restore || !result.dispatcherSave) return true;
    result.beginCode = base + text->address;
    result.endCode = result.beginCode + text->size;
    auto d = defs.at(dispatcherSave);
    const auto* code = elf.code(d.address,d.size);
    bool linked = false;
    for (unsigned i = 0; i+4 <= d.size; i += 4) {
        uint32_t op;
        memcpy(&op,code+i,4);
        if ((op>>26)==0x25 && base+destination(op,d.address+i)==result.saveLayer) linked = true;
    }
    if (linked && contains(10,0xf941d108) && contains(10,0xf9400288) &&
        contains(10,0xaa0103f4) && contains(10,0x3cc5c000,0xfffffc00)) result.drawList = addr[10];
    return true;
}
}
