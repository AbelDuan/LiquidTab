#pragma once
#include "launcher_semantics_sites.h"
#include <algorithm>
#include <string_view>

namespace home_folder_resize {
using home_engine::Definition;
using home_engine::Elf;
enum Role { Snap, Threshold, Template, Width, Height, Rebuild, Birth, Padding,
            Follow, Finish, RestX, RestY, Anchor, BodyAnchor, BodyWidth, HandleTop,
            OffsetX, OffsetY, EventTarget, AnimTarget, Scale, DragScale, SettleScale,
            PreviewLimit, InitLimit, OldLimit, NewLimit, EndLimit, CreateLimit, RemoveLimit,
            RefreshLimit, ImmediateLimit, CaptureLimit,
            LargeCount, HitFull, HitLarge, RefreshFull, RefreshLarge, CaptureFull, CaptureLarge,
            RecountOld, RecountNew, RecountOldFull, RecountNewFull, ThresholdCount, ScaleCount,
            ColumnCount, PreviewLarge, PreviewExact, MiniIndex, MiniLeft, MiniTop,
            PreviewColumns, PreviewRows, MiniColumns, MiniRows, FullA, FullB, FullC, FullD, FullE, DragThreshold, DragType,
            EditSpan, BodyInset, PointInset, GridMetrics,
            SheetRestore, SheetCount, SheetAsset, SheetIdentifier, SheetLabel, SheetSemantics,
            SheetPrevious, SheetSelected, SheetConfirm, SheetArtwork, SheetLoader,
            SheetHeading, SheetValue, DesktopTitle, Count };
static bool getter(unsigned k){return k>=PreviewLimit&&k<=MiniRows;}
struct Sites {
 uintptr_t pc[Count]{};
 uint64_t tag=0;
 unsigned pool[2][5]{};
 uintptr_t reset=0, update=0, baseCtor=0, bigCtor=0, factory[12]{}, init=0,
           change=0, end=0, resize[2]{}, padding=0;
 uintptr_t noLabel=0,reflow=0,thresholdAnim=0,typeAnim=0,animUpdate=0;
 uintptr_t items=0,birth=0,recount=0,load=0,drop=0,scaleDrag=0,scaleDown=0;
 uintptr_t changeDuringDrag=0,changeLoad=0,loadItems=0;
 uintptr_t currentPoint=0,eventPoint=0;
 unsigned colSpill=0,rowSpill=0;
 unsigned factories=0,eventSpan=0,eventWidth=0,strategyOffset=0;
 unsigned length=PreviewLimit, cid[12]{},nativeSlots[5]{};
 uintptr_t animations[3]{};
 uintptr_t editCaller=0,workspaceChange=0,previewChange=0;
 uint32_t textTag=0,labelTag=0;
 struct Heading {
  enum {ExpandedTag,ObxTag,ArrayTag,ListTag,RowTag,ClosureTag,ContextTag,Function,
        ExpandedTypes,FlexFit,WidgetTypes,Direction,MainAlign,MainSize,CrossAlign,Vertical,Clip,
        Horizontal,VerticalType,PaddingTag,InsetPool,InsetTag,DirectionalClass};
  uintptr_t exit=0,entry=0;
  unsigned data[32]{};
 } heading{};
 struct Artwork {
  uintptr_t loader=0;
  unsigned stringArgs=0,asciiTag=0,widgetCid=0;
 } artwork{};
 const char* headingIssue=nullptr;
 const char* artworkIssue=nullptr;
 // Two pairs returned by the current desktop's size conversion functions.
 unsigned square[2]{},wide[2]{};
 const char* editIssue=nullptr;
 const char* sheetIssue=nullptr;
 const char* gridIssue=nullptr;
 const char* fullIssue=nullptr;
 const char* dragIssue=nullptr;
 const char* insetIssue=nullptr;
 const char* boundsIssue=nullptr;
 const char* desktopTitleIssue=nullptr;
 unsigned titleDoubleCid=0;
 bool active(unsigned k)const{
  if(k>=length)return false;
  if(k==DesktopTitle)return !desktopTitleIssue&&pc[k];
  if(k>=SheetHeading&&headingIssue)return false;
  if((k==SheetArtwork||k==SheetLoader)&&artworkIssue)return false;
  if(k>=SheetRestore)return !editIssue&&!sheetIssue;
  if(k==GridMetrics)return !insetIssue&&!boundsIssue;
  if(k>=BodyInset)return !insetIssue;
  if(k==EditSpan)return !editIssue;
  if(k>=DragThreshold)return !dragIssue;
  return k<FullA||!fullIssue;
 }
};
// Anonymous constructors are reached from the public factory's call graph.
// All values are image-relative. No launcher object or code buffer is retained.
template<class Compare>
static const char* resolve(const Elf& elf,const Elf& meta,Compare verify,Sites& s){
 s={};
 enum { Drag, Pick, Within, Types, Defaults, Sync, Refresh, Cell, Event, End, Change,
        Big, Base, Reset, Factory, Init, Update, FinishDrag, Rest, Helper, Clamp, Save,
        Top, Start, Offset, Icon, Of, Anim, Down, ScaleOffset, Preview, Origin,
        NoLabel, Recount, Load, Drop, Reflow, ThresholdAnim, TypeAnim, AnimUpdate,
        Create,Remove,RefreshIcons,Immediate,Capture,Hit,Entries,LoadItems,
        Full,OpenGrid,CloseGrid,OpenPreview,IconW,IconH,
        Confirm,Convert,SpanX,SpanY,Workspace,ResizeModel,DragVariant,
        SheetInit,Selector,Select,ScrollTo,ReadValue,Style,Utf16,
        SelectionAnim,EditText,BottomPreference,RecommendVisible,ParentDataCreate,
        SvgLoad,SvgCache,SvgUpdate,SvgString,SvgPicture,AssetEqual,StringEqual,Ascii,
        InsetResolve,DirectionalAdd,CurrentPoint,GridCurrent,Rtl,IconLayout,IconTitle,IconOwner,N };
 const char* names[N]={
  "_CornerDraggableWrapperState._handleFollowing","_CornerDraggableWrapperState._getFolderTypeBySize",
  "_CornerDraggableWrapperState._isSpanWithinGrid","CornerThresholdType.fromSpanSize",
  "_CornerDraggableWrapperState._spanToDefaultItemType","_CornerDraggableWrapperState._syncSpanFromInfo",
  "_CornerDraggableWrapperState._refreshCachedLayout","_currentCellSize",
  "_CornerDraggableWrapperState._dispatchEvent","FolderIconGetxController.doCornerDragEnd",
  "FolderIconGetxController.changeFolderType","BigFolderCommonStrategy.calItemSize",
  "FolderLayoutStrategy.calItemSize",
  "FolderLayoutStrategy.resetPositions","FolderLayoutStrategy.getFolderLayoutStrategy",
  "FolderIconGetxController.onInit","FolderIconGetxController.updateFolderSize",
  "_CornerDraggableWrapperState._finishDrag","_CornerDraggableWrapperState._snapBgSpringToCurrentStd",
  "FolderHelper.getLayoutStrategy","FolderIconGetxController._clampFolderSpanWithinGrid",
  "FolderInfoModel.updateFolderInDatabase",
  "_CornerDraggableWrapperState._cornerTopLocal","_CornerDraggableWrapperState._cornerStartFromBody",
  "_CornerDraggableWrapperState._cornerOffset","_CornerDraggableWrapperState._getIconAnchor",
  "CornerAnchorOffset.of","_CornerDraggableWrapperState._dispatchAnimProgressOnly",
  "_CornerDraggableWrapperState._onDragDown","_CornerDraggableWrapperState._calcScaleOffset",
  "BigFolderCommonStrategy.setPreviewItemInfos","BigFolderCommonStrategy._calculateBirthPoint",
  "FolderIconGetxController.onNoWordModelChanged","FolderLayoutStrategy.updateFolderItemsCount",
  "FolderIconGetxController.runLoadAction","FolderIconGetxController.dropIconIntoFolderIcon",
  "FolderIconGetxController.checkOrUpdateStrategy","FolderIconGetxController._startLayoutThresholdAnim",
  "FolderIconGetxController._startTypeTransitionAnimation","FolderIconGetxController.onCornerDragAnimUpdate",
  "FolderIconGetxController._initPreviewIconAnimControllers","FolderIconGetxController._checkOrRemovePreviewIconAnimControllers",
  "FolderPreviewIconAnimController.refreshIconProperties","FolderPreviewIconAnimController.setIconPropertiesImmediate",
  "FolderIconGetxController._captureOldVisualStates","FolderIconGetxController.isForItemInBigPreview",
  "FolderIconGetxController._ensureLayoutThresholdScaleEntries","FolderIconGetxController.loadItemIcons",
  "FolderAnimController.isBigFolderExactlyFull",
  "FolderAnimController._addOpenGridItemAnim","FolderAnimController._setCloseGridItemAnim",
  "FolderAnimController._addOpenFolderPreViewAnim",
  "FolderClingGetxController.folderIconWidth","FolderClingGetxController.folderIconHeight",
  "FolderSheetGetXController._updateFolderItemType","FolderIconConvertSizeUtil.convertFolderSize",
  "FolderIconConvertSizeUtil.getFolderSpanXFromType","FolderIconConvertSizeUtil.getFolderSpanYFromType",
  "FolderIconConvertSizeUtil.refreshFolderInWorkSpace","FolderIconConvertSizeUtil._resizeFolder",
  "FolderIconGetxController._updateFolderTypeByDrag",
  "FolderSheetGetXController.onInit","_FolderSheetState._buildPreviewAndSelector",
  "FolderSheetGetXController.select","FolderSheetGetXController._scrollToSelectedFolderType",
  "RxObjectMixin.value","TextStyle.copyWith","allocateTwoByteString",
  "FolderSheetGetXController.isFolderTypeChangeWithAnim","_FolderSheetState._buildEditText",
  "_FolderSheetState._bottomPreference","FolderSheetGetXController.recommendAppsVisibility",
  "ParentDataWidget.createElement","_SvgToImageWidgetState._loadSvgAsImage",
  "_SvgToImageWidgetState._buildCacheKey","_SvgToImageWidgetState.didUpdateWidget",
  "Svg._loadAsync","VectorGraphicUtilities.loadPicture","SvgAssetLoader.==",
  "SvgStringLoader.==","allocateOneByteString","EdgeInsetsDirectional.resolve",
  "EdgeInsetsDirectional.add","_CornerDraggableWrapperState._getCurrentCornerAnchor",
  "GridController.currentConfig","AppServiceImpl.isRtl","FolderIconWidget._buildLayout",
  "FolderIconWidget._buildTitle","FolderIconGetxController.putIfAbsent"};
 Definition d[N]{};
 std::unordered_map<std::string,Definition> defs;
 // _onDragDown also has a callback thunk. Select the implementation by
 // its unique verified scale call, never by symbol order or method length.
 std::unordered_set<std::string_view> wanted(names,names+N),duplicates;
 std::vector<Definition> downs,accessors;
 meta.visit_definitions([&](const char* name,Definition def){
  if(def.kind!=2)return;
  constexpr std::string_view controller="FolderIconGetxController.";
  if(def.size>=76&&def.size<=160&&def.size%4==0&&accessors.size()<=256&&
     !strncmp(name,controller.data(),controller.size()))accessors.push_back(def);
  if(!strcmp(name,names[Down])){if(downs.size()<9)downs.push_back(def);return;}
  if(wanted.count(name)&&!defs.emplace(name,def).second)duplicates.insert(name);
 });
 for(int k=0;k<N;k++){
  if(k==Down)continue;
  if(duplicates.count(names[k])){if(k>=NoLabel)continue;return names[k];}
  auto a=defs.find(names[k]);if(a==defs.end()){if(k>=NoLabel)continue;return names[k];}
  d[k]=a->second;
  if(d[k].kind!=2||!d[k].address||!d[k].size||d[k].size>32768||d[k].size%4||
     !elf.code(d[k].address,d[k].size)){
   if(k<Create)return names[k];
   d[k]={};
  }
 }
 auto w=[&](uintptr_t p){uint32_t x=0;if(auto b=elf.code(p,4))memcpy(&x,b,4);return x;};
 auto call=[&](uintptr_t p)->uintptr_t{
  auto op=w(p);return op>>26==0x25?home_engine::destination(op,p):0;
 };
 auto match=[&](uintptr_t p,std::initializer_list<uint32_t> ops){
  if(!p||!verify(elf,p,ops.size()*4))return false;
  for(auto op:ops){if(op&&w(p)!=op)return false;p+=4;}return true;
 };
 auto findUnique=[&](Definition method,std::initializer_list<uint32_t> ops){
  uintptr_t r=0;
  for(auto p=method.address;p+4*ops.size()<=method.address+method.size;p+=4){
   if(w(p)!=*ops.begin()||!match(p,ops))continue;
   if(r)return uintptr_t(0);
   r=p;
  }
  return r;
 };
 auto unique=[&](int k,std::initializer_list<uint32_t> ops){return findUnique(d[k],ops);};
 auto calls=[&](int k,int target,uintptr_t* out,unsigned count){
  unsigned found=0;
  for(auto p=d[k].address;p<d[k].address+d[k].size;p+=4){
   if(call(p)!=d[target].address)continue;
   if(found>=count||!verify(elf,p,4))return false;
   out[found++]=p+4;
  }
  return found==count;
 };
 uintptr_t check=0;
 if(!calls(Drag,Pick,&s.pc[Snap],1)||!calls(Drag,Within,&check,1)||check<=s.pc[Snap]||
    !match(s.pc[Snap]-12,{0xfc5c03a0,0xfc5d03a1,0,0xaa0003e3,0xf85f83a0,0xf81f03a3,0xb841b001})||
    !calls(Refresh,Cell,&check,1)||!match(check,{0xf85f83a1,0xb8093020})||
    !unique(Cell,{0xfc5f83a0,0xfc007000,0xfc5f03a0,0xfc00f000}))return "grid";
 if(!unique(Within,{0xb8417020,0x8b1c8000,0xf9402370,0x6b10001f})||
    !unique(Within,{0xb8407001,0x8b1c8021,0xf8437020,0xf81e03a0,0xf843f022})||
    !unique(Clamp,{0xb8483020,0x8b1c8000,0xf9402370,0x6b10001f,0,0xf8447002,0xb101905f})||
    !match(d[Drag].address,{0xa9bf79fd,0xaa0f03fd}))return "model";
 // Use the VM's own concrete span class, not an inferred class ID.
 auto allocation=unique(Sync,{0xaa0003e2,0xf85a83a0,0xf81903a2,0xf841f003,0xf81983a3,
                              0xf8427004,0xf81a03a4,0xf8007043,0xf800f044});
 if(!allocation||!verify(elf,allocation-4,4))return "span";
 auto stub=call(allocation-4);
 if(!stub||!verify(elf,stub,12)||(w(stub)&0xffe0001f)!=0xd2800002||
    (w(stub+4)&0xffe0001f)!=0xf2a00002||w(stub+8)>>26!=5)return "allocator";
 s.tag=((w(stub)>>5)&65535)|uint64_t((w(stub+4)>>5)&65535)<<16;
 if((s.tag&0xfff)!=0x21c||!(s.tag>>12))return "tag";
 // Validate the actual allocator reached by this specific record, including
 // its thread slots, size encoding, header and tagged return convention.
 auto alloc=home_engine::destination(w(stub+8),stub+8);
 if(!match(alloc,{0xd3482c44,0xd37cec84,0xa9461740,0x8b040003,0xeb0300bf,
                  0x54000169,0xf9003343,0xf9000002,0x91002004,0x92407ed0,
                  0xaa108210,0xa8814090,0xeb03009f,0x54ffffc3,0x91000400,0xd65f03c0}))return "allocation-buffer";
 for(int j=0;j<2;j++){
  auto owner=d[j?Defaults:Types];auto p=owner.address;
  if(owner.size<176||!verify(elf,p,176)||w(p)!=0xf8407022)return "mapping";
  const int x[]={1,2,1,2,4},y[]={1,1,2,2,2};
  for(int k=0;k<=5;k++){
   auto q=p+(k==5?164:24+32*k);
   if(k<5){
    unsigned r=k==4?2:3;
    if(!match(q-20,{0xf100005fu+(x[k]<<10),0x540000e1,0xf840f020u+r,
               0xf100001fu+(r<<5)+(y[k]<<10),0x54000081}))return "mapping-shape";
   }
   if((w(q)&0xffc003ff)!=0x91400360||(w(q+4)&0xffc003ff)!=0xf9400000||w(q+8)!=0xd65f03c0)return "pool";
   if(k<5)s.pool[j][k]=(((w(q)>>10)&4095)<<12)+(((w(q+4)>>10)&4095)*8);
   else s.pc[j?Template:Threshold]=q+4;
  }
 }
 // Follow the span and threshold across spills, whose order varies by compiler.
 uintptr_t event=0;
 if(!calls(Event,Types,&event,1)||!verify(elf,event-8,56)||
    (w(event-8)&0xffe00fff)!=0xf84003a1||(w(event)&0xffe00fff)!=0xf80003a0||
    !unique(End,{0xf85e83a0,0xb8413001,0x8b1c8021,0,0x8b1c8042,0xf85f83a1})||
    !unique(End,{0xf85f83a0,0xf81e83a3,0xb800f060,0xf85f03a2,0xb8013062,0xaa0003e1})||
    !unique(End,{0xf85e83a3,0xb8483044,0x8b1c8084,0xf9402370,0x6b10009f}))return "event";
 auto consume=unique(End,{0xf85e83a0,0xb8413001,0x8b1c8021,0,0x8b1c8042,0xf85f83a1});
 for(unsigned off=32;off<=56;off+=8){
  if(w(event+off)!=w(event-8)-1||w(event+off+8)!=(w(event)|0x00400000))continue;
  unsigned field=(w(event+off+4)>>12)&511;
  if(s.eventSpan||field<15||field>27||field%4!=3||
     w(event+off+4)!=(0xb8000020|(field<<12))||
     w(event+off+12)!=(0xb8000020|((field+4)<<12))||
     w(consume+12)!=(0xb8400022|((field+4)<<12))||!verify(elf,event+off,16))return "event-fields";
  s.eventSpan=field;
 }
 if(!s.eventSpan)return "event-span";
 auto x=unique(End,{0xd63f03c0,0xaa0003e1,0xf85e03a0,0xf801f001});
 auto y=unique(End,{0xd63f03c0,0xaa0003e1,0xf85e03a0,0xf8027001});
 auto eq=unique(Change,{0xb8483060,0x8b1c8000,0xf9402370,0x6b10001f,0,0xf840f001,0xeb01005f});
 if(!x||y!=x+60||!eq||(w(eq+28)&0xff00001f)!=0x54000000||!calls(End,Change,s.resize,2))return "commit";
 uintptr_t clamp=0,save=0;
 if(!calls(End,Clamp,&clamp,1)||!calls(End,Save,&save,1)||clamp<y+16||save<=clamp)return "persist";
 s.pc[Width]=x+4;s.pc[Height]=y+4;s.pc[Rebuild]=eq+24;
 if(!calls(Big,Base,&s.padding,1))return "base-size";
 auto pad=unique(Base,{0xaa0003e1,0xf85e83a0,0xf85f83a2,0xfc5e03a1,0xfc5d83a0,0xd37ff823,0x93417c70});
 auto reset=unique(Reset,{0x8b11001e,0xf87e7abe,0xd63f03c0,0xf85f83a1,0xf85ff020});
 if(!pad||!reset||!calls(Update,Reset,&s.update,1)||!calls(Init,Factory,&s.init,1)||
    !calls(Change,Factory,&s.change,1)||!calls(End,Factory,&s.end,1)||
    w(s.init)!=0xf85f03a2||w(s.change)!=0xf85d03a2||w(s.update)!=0xf85f83a0)return "preview";
 if(!match(d[Init].address,{0xa9bf79fd,0xaa0f03fd,0,0xf81f83b6,0xf81f03a1})||
    !match(d[Change].address,{0xa9bf79fd,0xaa0f03fd,0,0xf81d03a1})||
    !match(d[Update].address,{0xa9bf79fd,0xaa0f03fd,0,0xaa0103e0,0xf81f83a1})||
    !match(d[FinishDrag].address,{0xa9bf79fd,0xaa0f03fd,0,0xf81903a1}))return "frames";
 // Secondary layout passes are optional. Never guess a caller from its address range.
 auto optional=[&](unsigned k,unsigned callee,std::initializer_list<uint32_t> entry){
  uintptr_t addr=0;
  return d[k].address&&match(d[k].address,entry)&&calls(k,callee,&addr,1)?addr:uintptr_t(0);
 };
 s.noLabel=optional(NoLabel,Reset,{0xa9bf79fd,0xaa0f03fd,0,0xaa0103e0,0xf81f83a1});
 s.reflow=optional(Reflow,Reset,{0xa9bf79fd,0xaa0f03fd,0,0xaa0103e0,0xf81f03a1});
 // AOT may schedule scratch copies before saving the controller and
 // the target. Only accept moves that cannot overwrite either input.
 auto animationCaller=[&](int k)->uintptr_t{
  auto pc=d[k].address,limit=pc+d[k].size;
  if(!pc||d[k].size<24||!match(pc,{0xa9bf79fd,0xaa0f03fd,0})||
     (w(pc+8)&0xffc003ff)!=0xd10001ef||((w(pc+8)>>10)&4095)<16)return 0;
  pc+=12;
  for(int n=0;n<3;++n){
   auto op=w(pc),reg=op&31,source=(op>>16)&31;
   if((op&0xffe0ffe0)!=0xaa0003e0||reg<3||reg>14||source<1||source>2)break;
   pc+=4;
  }
  uintptr_t ret=0;
  return pc+8<=limit&&match(pc,{0xf81f83a1,0xf81f03a2})&&
         verify(elf,d[k].address,pc+8-d[k].address)&&
         calls(k,Factory,&ret,1)&&ret>pc+8?ret:0;
 };
 s.thresholdAnim=animationCaller(ThresholdAnim);
 s.typeAnim=animationCaller(TypeAnim);
 if(s.typeAnim&&unique(AnimUpdate,{0xf81f03a1,0xf81e83a2,0xb843b004,0x8b1c8084,0xaa0303e1,0xaa0403e2,0xf81f83a4})&&
    unique(AnimUpdate,{0xf85f83a0,0xb8400001u+((s.eventSpan+4)<<12),0x8b1c8021}))
   s.animUpdate=optional(AnimUpdate,TypeAnim,{0xa9bf79fd,0xaa0f03fd});
 s.pc[Padding]=pad+12;s.reset=reset+12;
 s.recount=optional(Recount,Reset,{0xa9bf79fd,0xaa0f03fd,0,0xaa0103e3,0xf81f03a1});
 if(s.recount){
  s.load=optional(Load,Recount,{0xa9bf79fd,0xaa0f03fd,0,0xf81f83a1,0xf81f03a2});
  s.drop=optional(Drop,Recount,{0xa9bf79fd,0xaa0f03fd,0,0xf81f03a1,0xf81e83a2});
 }
 // Verify the redundant body dimensions, slot metrics, item record and the
 // two calls from resetPositions before changing any managed geometry.
 if(!match(d[Base].address,{0xa9bf79fd,0xaa0f03fd,0,0xf81f83a1})||
    !match(d[Origin].address,{0xa9bf79fd,0xaa0f03fd,0xd100e1ef,0xaa0103e2,0xf81f83a1,
                              0xfc46f040,0xfc1e03a0,0xfc47f041,0xfc44f042})||
    !unique(Origin,{0xfc477040,0xfc1e03a0,0xfc487042,0xfc457043,0x1e632844,0xfc1e83a4})||
    !unique(Origin,{0xf85f83a0,0xfc45f000,0xfc1c83a0,0x1e601002,0x1e620803,0xfc48f004,0x1e642865,0xfc467003})||
    !unique(Preview,{0xf85f83a2,0xf85f03a3,0xf85e83a0,0xfc437040,0xfc46f041,0x1e612802,0xfc1c03a2})||
    !unique(Big,{0xfc00f041,0xfc017040,0xfc027041,0xfc01f040})||
    !unique(Big,{0xfc08f022,0xfc44f020,0x1e623801,0x1e601000,0x1e601822,0xfc05f022,0xfc067022})||
    !unique(Base,{0xfc42b000,0xfc1e03a0})||!unique(Base,{0xfc433000,0xfc1d83a0})||
    !unique(Base,{0xfc02f021,0xf85e83a2,0xd37ff843,0x93417c70,0x1e620201,0xfc5e03a2,
                  0x1e610843,0xfc40f021,0x1e613862,0x1e601841,0xfc037021}))return "body";
 auto items=unique(Reset,{0xf85f83a1,0xf85ff020,0xd34c7c00,0,0x8b11001e,0xf87e7abe,0xd63f03c0,0xaa1603e0});
 auto birth=unique(Origin,{0xfc437004,0x1e6428c5,0xfc1e03a5,0x1e6218e4,0x1e642822,0xfc42f001,0x1e612844,0xfc1e83a4});
 if(!items||items!=s.reset||!birth||!calls(Preview,Origin,&s.birth,1)||
    !match(s.birth-12,{0xaa0103e0,0xf81f83a1,0,0xd2800003})||
    !unique(Preview,{0xf85f03a2,0xcb000043,0xf85f83a4,0xf81e03a3})||
    !unique(Origin,{0xd63f03c0,0xaa0003e3,0xf85f83a2,0xf81f03a3,0xf85ff040,0xd34c7c00,0xaa0203e1,
                    0,0xf87e7abe,0xd63f03c0,0xaa0003e1,0xf85f03a0,0,0x9ac10c02}))return "preview-record";
 s.items=items+28;s.pc[Birth]=birth+28;
 for(auto p=d[Factory].address;p<d[Factory].address+d[Factory].size;p+=4){
  auto ctor=call(p);
  if(!ctor||!match(ctor,{0xa9bf79fd,0xaa0f03fd,0xf806f03f,0xf807703f,0xf807f03f,0xf808703f,0xf808f03f}))continue;
  auto base=call(ctor+28);
  if(!base||!match(p-4,{0xf81e03a0,0,0xf85e03a0,0xaa1d03ef,0xa8c179fd,0xd65f03c0})||
     !verify(elf,ctor+28,4)||!match(base,{0xa9bf79fd,0xaa0f03fd})||call(base+156)!=d[Reset].address||
     !match(base+152,{0xb8043020,0,0xaa1603e0,0xaa1d03ef,0xa8c179fd,0xd65f03c0})||
     (s.bigCtor&&s.bigCtor!=ctor+32)||s.factories>=12)return "constructor";
  s.baseCtor=base+160;s.bigCtor=ctor+32;s.factory[s.factories++]=p+4;
 }
 if(!s.factories)return "factory";
 uintptr_t a,b,c;
 if(!calls(Drag,Helper,&a,1)||!calls(FinishDrag,Helper,&b,1)||!calls(Rest,Helper,&c,1)||
    !match(a,{0xfc40f002,0xfc417003,0xf85f83a1,0xfc5c03a0,0xfc5d03a1})||
    !match(b,{0xfc40f002,0xfc1603a2,0xfc417003,0xfc1683a3,0xaa1603e1})||
    !match(c,{0xfc40f000,0xf85f83a1,0xfc077020,0xfc417001,0xfc07f021}))return "spring";
 // Only the inset lookup takes a preset. The caller retains the real grid
 // dimensions to compute the trailing edge (including RTL).
 uintptr_t icon=0,start=0;
 if(!calls(Icon,Of,&icon,1)||!calls(Start,Of,&start,1)||
    !match(icon-24,{0xf840f045,0xaa0003e1,0xaa0403e2,0xaa0503e3,0xf81f83a5,0,0xf81e83a0})||
    !match(start-16,{0xf8407002,0xf840f003,0xf85f83a1,0,0xfc407000,0xf85f03a0}))return "handle-inset";
 s.pc[Anchor]=icon-8;s.pc[BodyAnchor]=start-8;
 auto top=unique(Top,{0xfc47f000,0xfc417021,0x1e613802,0x4ea21c40,0xaa0003e1});
 auto left=unique(Start,{0xfc40f000,0x4ea01c01,0xf85f03a0,0x14000003,0xfc477000});
 auto ox=unique(Offset,{0xfc477020,0xfc40f001,0x1e613802,0xfc1e03a2});
 auto oy=unique(Offset,{0xfc47f021,0xfc417002,0x1e623823,0x4ea31c61,0xfc1e03a1});
 if(!top||!left||!ox||!oy||!calls(Top,Helper,&check,1)||check>=top||
    !calls(Start,Helper,&check,1)||check!=left||!calls(Offset,Helper,&check,1)||check>=ox)return "handle";
 s.pc[BodyWidth]=left+4;s.pc[HandleTop]=top+8;s.pc[OffsetX]=ox+8;s.pc[OffsetY]=oy+8;
 if(downs.size()>8)return "drag-owners";
 Definition down{};
 for(auto candidate:downs){
  if(!candidate.size||candidate.size%4||candidate.size>32768||!elf.code(candidate.address,candidate.size))continue;
  d[Down]=candidate;
  if(!calls(Down,ScaleOffset,&check,1))continue;
  if(down.address)return "drag-ambiguous";
  down=candidate;
 }
 d[Down]=down;
 auto eventTarget=unique(Event,{0xf85e03a0,0xfc40f001,0,0xfc417000,0,0,0xf85f83a2,0xfc477040});
 auto anim=unique(Anim,{0xfc40f001,0xfc1c03a1,0xfc417000,0xf85f83a2,0xfc1c83a0,0xfc477042});
 auto scale=unique(ScaleOffset,{0x1e623864,0x1e640822,0xfc1e83a2,0xfc417001,0x1e601823,0x1e640860,0xfc1f03a0});
 if(!eventTarget||!anim||!scale||!calls(Drag,ScaleOffset,&s.scaleDrag,1)||!calls(Down,ScaleOffset,&s.scaleDown,1)||
    !match(s.scaleDrag-20,{0xf85f83a0,0xfc48b000,0xaa0003e1,0xf85f03a2,0,0xf85f83a1})||
    !match(s.scaleDown-20,{0xf85703a0,0xfc48b000,0xaa0103e2,0xaa0003e1,0,0xf85703a1}))return "progress";
 auto spill=w(eventTarget+8);
 if((spill&0xffe00fff)!=0xfc0003a1||w(eventTarget+16)!=spill+0x7fff)return "progress-spill";
 s.eventWidth=512-((spill>>12)&511);
 if(s.eventWidth<16||s.eventWidth>128||s.eventWidth%8)return "progress-frame";
 s.pc[EventTarget]=eventTarget+16;s.pc[AnimTarget]=anim+16;s.pc[Scale]=scale+24;
 // A resize may stay in the very same folder type. The controller's
 // *installed* strategy is then still the old size for part of the drag.
 // Derive its field from both stores and the resetPositions receiver.
 auto field=w(s.update-28);
 if(!s.animUpdate||!calls(TypeAnim,Change,&s.changeDuringDrag,1)||
    !match(s.update-28,{field,0xb8716801,0x8b1c8021,0xf9402370,0x6b10003f})||
    (field&0xffe0001f)!=0xd2800011||
    !match(s.init,{0xf85f03a2,field,0xb8316840})||
    !match(s.change,{0xf85d03a2,field,0xb8316840}))return "strategy-owner";
 s.strategyOffset=(field>>5)&65535;
 if((s.strategyOffset&3)!=3||s.strategyOffset>2047)return "strategy-field";
 auto dragScale=unique(AnimUpdate,{0xf85e83a2,0xfc407040,0xfc427042,0xfc1d83a2,0x1e621801,
       0xfc40f040,0xfc42f043,0xfc1e03a3,0x1e631804,0xaa0003e1,0x4ea11c20,0x4ea41c81});
 auto settle=unique(AnimUpdate,{0xfc407060,0xfc427061,0x1e611802,0xfc40f060,0xfc42f061,0x1e611803,0xf85f03a1});
 if(!dragScale||!settle)return "drag-scale";
 s.pc[DragScale]=dragScale+28;s.pc[SettleScale]=settle+20;
 s.pc[Follow]=a+8;s.pc[Finish]=b+12;s.pc[RestX]=c+8;s.pc[RestY]=c+16;
 // Keep free resizing on older builds if the separate preview contract changes.
 // Capacity and input must agree. Full-slot animation and drag refresh can
 // independently retain their native behavior if their call sites change.
 auto bindGrid=[&]()->const char*{
  for(int k=Create;k<Full;++k)if(!d[k].address)return names[k];
  if(!s.recount)return "count-reset";
  if(!s.load)return "count-load";
  if(!s.drop)return "count-drop";
  if(!s.thresholdAnim)return "count-transition";
  // changeFolderType can reload its icons synchronously, before the grid
  // is committed to the model. Resolve both calls so recount uses the target.
  if(!calls(Change,LoadItems,&s.changeLoad,1)||!calls(LoadItems,Load,&s.loadItems,1)||
     !match(s.changeLoad,{0xf85d03a0})||!match(s.loadItems,{0xaa1603e0,0xaa1d03ef}))
    return "preview-reload";
  // Native sizing computes columns - 1 and rows - 1 for both layout axes.
  // Derive their frame slots, checking both the store and both consumers.
  auto cols=unique(Big,{0xd63f03c0,0xd1000405,0xf85f83a2,0,0xf85ff040,0xd34c7c00,0xaa0203e1});
  auto rows=unique(Big,{0xd63f03c0,0xd1000406,0xf85f83a2,0,0xf85ff040,0xd34c7c00,0xaa0203e1});
  if(!cols||!rows||cols>=rows||rows>=s.padding||
     !match(d[Big].address,{0xa9bf79fd,0xaa0f03fd,0,0xaa0103e2,0xf81f83a1}))return "template-order";
  auto xs=w(cols+12),ys=w(rows+12);
  if((xs&0xffe00fff)!=0xf80003a5||(ys&0xffe00fff)!=0xf80003a6)return "template-stores";
  s.colSpill=512-((xs>>12)&511);s.rowSpill=512-((ys>>12)&511);
  auto frame=w(d[Big].address+8);
  if((frame&0xffc003ff)!=0xd10001ef||s.colSpill==s.rowSpill)return "template-frame";
  for(auto off:{s.colSpill,s.rowSpill})if(off<16||off%8||off>((frame>>10)&4095))return "template-offset";
  unsigned consumers=0;
  for(auto p=rows+16;p+12<s.padding;p+=4){
   if(w(p)==(xs|0x400000)&&w(p+4)==(ys|0x400000)&&call(p+8)&&verify(elf,p,12))++consumers;
  }
  if(consumers!=2)return "template-inputs";
  // Extract the owning strategy classes from the factory's allocation stubs.
  // Never hook the shared constant getters themselves (the VM folds them).
  // Dart may reverse the two optional bool slots during named-argument
  // lowering. Require a bijection to the two constructor inputs, consistent
  // across every allocation. Only the initialized fields are consumed.
  if(!match(s.baseCtor-20,{0xf85e83a0,0xb803f020,0xf85e03a0,0xb8043020}))return "strategy-flags";
  uint32_t flagOrder=0;
  for(unsigned j=0;j<s.factories;j++){
   auto p=s.factory[j]-28;
   if(!match(p,{w(p),0xaa0003e1,0xf85e83a2,0,0,0xf81e03a0}))return "strategy-factory";
   auto first=w(p+12),second=w(p+16);
   auto flagSlot=[](uint32_t op,unsigned reg){
    return (op&0xffe00fffu)==(0xf84003a0u|reg)&&
           ((op>>12&511)==504||(op>>12&511)==496);
   };
   if(!flagSlot(first,3)||!flagSlot(second,5)||((first^second)&0x1ff000u)==0||
      (flagOrder&&flagOrder!=first))return "strategy-arguments";
   flagOrder=first;
   auto q=call(p);
   if(!q||!verify(elf,q,12)||(w(q)&0xffe0001f)!=0xd2800002||
      (w(q+4)&0xffe0001f)!=0xf2a00002||w(q+8)>>26!=5||
      home_engine::destination(w(q+8),q+8)!=int64_t(alloc))return "strategy-allocator";
   unsigned header=((w(q)>>5)&65535)|(((w(q+4)>>5)&65535)<<16);
   if((header&0xfff)!=0xa1c||!(header>>12))return "strategy-class";
   s.cid[j]=header>>12;
  }
  // Derive all dispatch selectors from the preview producer. They are not
  // stable across launcher builds, even when the Dart code is unchanged.
  auto loop=unique(Preview,{0xf81f03a3,0xf85ff040,0xd34c7c00,0xaa0203e1,0,0xf87e7abe,
                            0xd63f03c0,0xf85f03a2,0xeb00005f});
  auto first=unique(Preview,{0xf85f83a3,0xf85ff060,0xd34c7c00,0xaa0303e1,0,0xf87e7abe,
                             0xd63f03c0,0xaa0003e1,0xf85f03a0,0xeb01001f});
  auto col=unique(Preview,{0xf85ff040,0xd34c7c00,0xaa0203e1,0,0xf87e7abe,0xd63f03c0,
                           0xf85f03a2,0,0x9ac00c43,0x9b008861});
  if(!loop||!first||!col||loop>=first||first>=col)return "preview-selector";
  unsigned maxOp=w(loop+16),bigOp=w(first+16),colOp=w(col+12);
  for(auto op:{maxOp,bigOp,colOp})if((op&0xff8003ff)!=0xd100001e)return "dispatch";
  if(maxOp==bigOp||maxOp==colOp||bigOp==colOp)return "selector-alias";
  // At each validated call, x1 is the receiver and x0 its class id.
  // The inline path skips only the table load and the following blr.
  auto bind=[&](Definition fn,unsigned op,Role role,unsigned count){
   unsigned found=0;
   for(auto p=fn.address+8;p+12<=fn.address+fn.size;p+=4){
    if(w(p)!=op||w(p+4)!=0xf87e7abe||w(p+8)!=0xd63f03c0)continue;
    bool direct=w(p-8)==0xf85ff020&&w(p-4)==0xd34c7c00;
    unsigned reg=(w(p-4)>>16)&31;
    bool moved=reg>=2&&reg<=5&&w(p-4)==(0xaa0003e1|(reg<<16))&&
               w(p-8)==0xd34c7c00&&w(p-12)==(0xf85ff000|(reg<<5));
    bool swapped=w(p-4)==0xaa1003e1&&w(p-8)==0xaa0103e0&&w(p-12)==0xaa0003f0&&
                 w(p-16)==0xd34c7c21&&w(p-20)==0xf85ff001;
    if(!(direct||moved||swapped)||found>=count||!verify(elf,p-20,32))return false;
    s.pc[role+found++]=p+4;
   }
   return found==count;
  };
  if(!bind(d[Preview],maxOp,PreviewLimit,1)||!bind(d[Init],maxOp,InitLimit,1)||
     !bind(d[Change],maxOp,OldLimit,2)||!bind(d[End],maxOp,EndLimit,1)||
     !bind(d[Create],maxOp,CreateLimit,1)||!bind(d[Remove],maxOp,RemoveLimit,1)||
     !bind(d[RefreshIcons],maxOp,RefreshLimit,1)||!bind(d[Immediate],maxOp,ImmediateLimit,1)||
     !(s.pc[OldLimit]<s.change&&s.change<s.pc[NewLimit]))return "preview-limits";
  // The native builder independently selects full icons, the exactly-full
  // last slot, and the four miniatures. Keep its arithmetic and list writes.
  if(!bind(d[Preview],bigOp,PreviewLarge,5)||!bind(d[Preview],colOp,PreviewColumns,4)||
     s.pc[PreviewLarge]!=first+20||s.pc[PreviewColumns]!=col+16||
     !(s.pc[PreviewExact]<s.pc[PreviewColumns]&&s.pc[PreviewRows]<s.pc[MiniIndex]&&
       s.pc[MiniLeft]<s.pc[MiniColumns]&&s.pc[MiniColumns]<s.pc[MiniTop]&&
       s.pc[MiniTop]<s.pc[MiniRows]))return "preview-axes";
  // Identify the two wrappers by their controller field and the selector
  // learned above. Both the method names and dispatch slots can change.
  auto accessor=[&](unsigned op,Role role){
   if(accessors.size()>256)return false;
   Definition owner{};
   for(auto fn:accessors){
    if(!fn.address||w(fn.address+8)!=field||w(fn.address+52)!=op||
       !match(fn.address,{0xa9bf79fd,0xaa0f03fd,field,0xb8716820,0x8b1c8000,0xf9402370,
          0x6b10001f,0,0xf85ff001,0xd34c7c21,0xaa0003f0,0xaa0103e0,0xaa1003e1,
          op,0xf87e7abe,0xd63f03c0,0xaa1d03ef,0xa8c179fd,0xd65f03c0}))continue;
    if(owner.address&&owner.address!=fn.address)return false;
    owner=fn;
   }
   return owner.address&&bind(owner,op,role,1);
  };
  if(!accessor(bigOp,LargeCount)||!bind(d[Hit],bigOp,HitFull,2)||
     !bind(d[RefreshIcons],bigOp,RefreshFull,2)||!accessor(colOp,ColumnCount))return "preview-input";
  if(!bind(d[Recount],bigOp,RecountOld,4)||!bind(d[ThresholdAnim],bigOp,ThresholdCount,1)||
     !bind(d[Entries],bigOp,ScaleCount,1))return "preview-threshold";
  // The forEach callback has no symbol. Verify its captured strategy,
  // index guard and the exact same preview list as the record producer.
  if(!calls(TypeAnim,Capture,&check,1))return "preview-owner";
  const auto startAt=d[Capture].address+d[Capture].size;
  uintptr_t cb=0;
  for(auto p=startAt;p<startAt+4096;p+=4){
   if(w(p)!=0xa9bf79fd||!match(p,{0xa9bf79fd,0xaa0f03fd,0,0xf94013a0,0xb8417001,0x8b1c8021})||
     !match(p+60,{0xb8413041,0x8b1c8021,0xf85ff020,0xd34c7c00,maxOp,0xf87e7abe,0xd63f03c0,
       0xaa0003e1,0xf9400fa0,0x93417c02,0x36000040,0xf8407002,0xeb01005f,0,0xf85f83a2,
       0xf85f03a3,0xb8413040,0x8b1c8000,0xb844b004,0x8b1c8084}))continue;
   if(cb)return "capture-ambiguous";
   cb=p;
  }
  if(!cb)return "preview-capture";
  auto jump=4*((w(cb+112)>>5)&0x7ffff);
  if((w(cb+112)&0xff00001f)!=0x5400000a||jump<=28||jump>3984)return "capture-limit";
  Definition capture{cb,112+jump,2};
  if(!bind(capture,maxOp,CaptureLimit,1)||!bind(capture,bigOp,CaptureFull,2))return "capture-entries";
  s.length=Count;
  return nullptr;
 };
 s.gridIssue=bindGrid();
 if(s.gridIssue)return nullptr;
 // The desktop layout captures the title in its builder context. Its anonymous
 // builder makes the title the first Stack child, then positions the body
 // from the live strategy. Validate both producers, including the private
 // width box. Never intercept a shared span getter or the text painter.
 // A type can cross the LDR range when the shared Dart object pool grows.
 // Decode one complete reference and advance to its actual consumer.
 auto poolAt=[&](uintptr_t p,unsigned reg,uintptr_t* next=nullptr)->unsigned{
  auto a=w(p);
  if((a&0xffc003ff)==(0xf9400360u|reg)&&verify(elf,p,4)){
   if(next)*next=p+4;
   return ((a>>10)&4095)*8;
  }
  if((a&0xffc003ff)!=(0x91400360u|reg)||!verify(elf,p,8))return 0;
  auto b=w(p+4);
  if((b&0xffc003ff)!=(0xf9400000u|(reg<<5)|reg))return 0;
  if(next)*next=p+8;
  return (((a>>10)&4095)<<12)+(((b>>10)&4095)*8);
 };
 auto bindDesktopTitle=[&]()->const char*{
  uintptr_t capture=0;
  if(!d[IconLayout].address||!d[IconTitle].address||!d[IconOwner].address||
     !calls(IconLayout,IconTitle,&capture,1)||!match(capture,{0xf85d83a3,0xb8017060}))
   return "title-owner";
  Definition builders{d[IconLayout].address+d[IconLayout].size,0x6000,2};
  auto width=findUnique(builders,{0x1e620803,0xfc1a03a3,0xb8417040,0x8b1c8000,0xf81e03a0,
     0,0xaa0003e3,0,0xf81d83a3,0xb800b060,0xfc5a83a0,0xfc00f060,0xfc5a03a0,
     0xa9460740,0x91004000,0xeb00003f,0,0xf9003340,0xd1003c00,0,0,0xf81ff001,
     0xfc007000,0xb801f060,0xf85e03a0,0xb8027060});
  if(!width||!match(width-28,{0xd63f03c0,0xf85f83a2,0xfc5a83a1,0xfc5b03a0,
     0xd37ff801,0x93417c30,0x1e620202})||!call(width+20)||
     (w(width+76)&0xffe0001f)!=0xd2800001||(w(width+80)&0xffe0001f)!=0xf2a00001)
   return "title-width";
  unsigned tag=((w(width+76)>>5)&65535)|(((w(width+80)>>5)&65535)<<16);
  uintptr_t list=0;
  if((tag&4095)!=0x15c||!(tag>>12)||!match(width+104,{0xaa1603e1,0xd2800042,0,
      0xaa0003e2,0xf85d83a0,0xf81e03a2,0xb800f040})||!call(width+112)||
      !poolAt(width+132,1,&list)||!call(list)||!match(list,{w(list),0xaa0003e1,0xf85e03a0,
      0xf81d83a1,0xb800f020,0xd2800040,0xb800b020}))return "title-list";
  Definition body{list+28,2048,2};
  auto y=findUnique(body,{0xfc42f020,0xf85e83a0,0xfc407001,0x1e612802,0xf85f83a0,0xfc1b03a2});
  auto x=findUnique(body,{0xfc437020,0xf85f03a0,0xfc407001,0x1e612802,0xf85f83a0,0xb8413001});
  auto owner=[&](uintptr_t p){
   return p&&call(p-28)==d[IconOwner].address&&match(p-28,{w(p-28),field,0xb8716801,
           0x8b1c8021,0xf9402370,0x6b10003f})&&(w(p-4)&0xff00001f)==0x54000000;
  };
  if(!owner(y)||!owner(x)||x<=y||x-y>160||call(x+76)!=call(width+20)||
     !match(x+80,{0xaa0003e2,0xf85f83a0,0xf81e83a2,0xb800b040,0xfc5b03a0,
                  0xfc00f040,0xf85f03a0,0xb8027040,0xf85d83a0}))return "title-body";
  s.titleDoubleCid=tag>>12;
  s.pc[DesktopTitle]=x+4;
  return nullptr;
 };
 s.desktopTitleIssue=bindDesktopTitle();
 auto bindInsets=[&]()->const char*{
  auto point=unique(Icon,{0xf85f83a1,0xfc5e03a0,0xfc1d83a1,0x9e620022,0x1e600843,
                         0xfc40f000,0x1e603862,0xfc1e03a2,0,0xfc5d83a0,0xfc007000,0xfc5e03a0,0xfc00f000});
  if(!point||!match(left,{0xfc40f000,0x4ea01c01,0xf85f03a0,0x14000003,0xfc477000,
                          0x4ea01c01,0xfc5e83a0,0x1e612802,0xfc1e03a2,0xb8487001})||
     !d[CurrentPoint].address||!calls(CurrentPoint,Icon,&s.currentPoint,1)||
     !calls(Event,Icon,&s.eventPoint,1)||!calls(Top,CurrentPoint,&check,1)||
     !match(s.currentPoint-12,{0xf85f83a1,0xaa0003e2,0,0xaa1d03ef})||
     !match(s.eventPoint-24,{0xf85f83a0,0xf85e83a3,0xaa0003e1,0xaa0403e2,0xf81f03a4,0,0xaa0003e1,0xf85f83a0}))
   return "corner-origin";
  s.pc[BodyInset]=left+28;s.pc[PointInset]=point+28;
  return nullptr;
 };
 s.insetIssue=bindInsets();
 // Both grid counts must originate from the same configuration getter
 // as the cell dimensions. Keep the centered layout on an unknown ABI.
 auto bindBounds=[&]()->const char*{
  uintptr_t cell[2]{},count[2]{};
  if(!d[GridCurrent].address||!calls(Base,GridCurrent,cell,2)||!calls(Within,GridCurrent,count,2)||
     !match(d[End].address,{0xa9bf79fd,0xaa0f03fd,0,0xf81f83a1,0xf81f03a2})||
     (s.animUpdate&&!match(d[AnimUpdate].address,{0xa9bf79fd,0xaa0f03fd,0,0xaa0103e3,0xaa0203e0,0xf81f03a1}))||
     !match(cell[0],{0xfc42b000,0xfc1e03a0})||!match(cell[1],{0xfc433000,0xfc1d83a0})||
     !match(count[0],{0xf841b001,0xf81d83a1})||!match(count[1],{0xf8423001,0xf81d03a1})||
     cell[1]>=pad||!match(pad+12,{0xfc5e03a1,0xfc5d83a0,0xd37ff823,0x93417c70,0x1e620202,
                               0x1e620803,0xfc417040,0x1e603862}))return "grid-config";
  if(!d[Rtl].address||call(left+52)!=d[Rtl].address||
     !match(left+48,{0xfc1e83a0,0,0xf27c001f,0x9a9f07e1})||
     !match(left+92,{0xfc5e03a1,0x1e632820}))return "corner-direction";
  s.pc[GridMetrics]=cell[1];
  s.pc[BodyInset]=left+56;
  return nullptr;
 };
 if(!s.insetIssue)s.boundsIssue=bindBounds();
 auto bindFull=[&]()->const char*{
  for(int k=Full;k<Confirm;++k)if(!d[k].address)return names[k];
  // Follow both of the animation's icon-size readers to the very same
  // controller and strategy used for painting, including after a rebind.
  for(int k=IconW;k<=IconH;k++){
   if(!calls(OpenGrid,k,&check,1)||!match(d[k].address,{0xa9bf79fd,0xaa0f03fd,0xb842f020,0x8b1c8000,
       0xf9402370,0x6b10001f,0,field,0xb8716801,0x8b1c8021,0xf9402370,0x6b10003f,0,
       k==IconW?0xfc40f020u:0xfc417020u,0xaa1d03ef}))return "full-strategy";
  }
  // Exactly-full is a distinct branch in the launcher's entry/exit animation.
  auto full=d[Full].address;
  if(!match(full,{0xa9bf79fd,0xaa0f03fd,0xd10021ef,0xb846f020,0x8b1c8000,0xf9402370,0x6b10001f,
      0,0xb8433001,0x8b1c8021,0xf9402370,0x6b10003f,0,0xf840f020}))return "full-owner";
  unsigned found=0;
  for(auto p=full+12;p+32<=full+d[Full].size;p+=4){
   if((w(p)&0xffc003ff)!=0x7100001f||w(p-4)!=0xd63f03c0)continue;
   if(found>=5||!match(p-12,{0x8b11001e,0xf87e7abe,0xd63f03c0,0,0x910082d0,
      0x9100c2d1,0x9a910201,0xaa0103e0,0xaa1d03ef,0xa8c179fd,0xd65f03c0}))return "full-check";
   auto n=(w(p)>>10)&4095;
   if(n<4||n>128||n%2)return "full-length";
   s.pc[FullA+found]=p;s.nativeSlots[found++]=n/2;
  }
  if(found!=5)return "full-variants";
  for(int k=OpenGrid;k<=OpenPreview;++k){
   uintptr_t ret=0;
   if(!calls(k,Full,&ret,1)||!match(d[k].address,{0xa9bf79fd,0xaa0f03fd})||
      !match(ret,{w(ret),k==OpenPreview?0xf85f83a0u:0xf85f03a0u})||(w(ret)&0xfff8001f)!=0x37200000)
    return "full-caller";
   s.animations[k-OpenGrid]=ret;
  }
  return nullptr;
 };
 s.fullIssue=bindFull();
 auto bindDrag=[&]()->const char*{
  auto th=unique(AnimUpdate,{0xf85f03a4,0xf85f83a0,0xb8400001u+((s.eventSpan+4)<<12),
       0x8b1c8021,0,0xb8716880,0x8b1c8000,0x6b01001f,0,0xaa0103e0,0,0xb8316880});
  if(!th||w(th+16)!=w(th+40)||(w(th+32)&0xff00001f)!=0x54000000||
     !match(s.animUpdate-24,{0xf840f043,0xeb03003f,0,0xaa0103e2,0xaa0003e1})||
     (w(s.animUpdate-16)&0xff00001f)!=0x54000000)return "drag-threshold";
  s.pc[DragThreshold]=th+28;s.pc[DragType]=s.animUpdate-20;
  return nullptr;
 };
 s.dragIssue=bindDrag();
 // Density selection is optional. A changed editor must not prevent the
 // desktop grid, or the original preset-size picker, from working.
 auto bindEditor=[&]()->const char*{
  for(int k=Confirm;k<=DragVariant;++k)if(!d[k].address)return names[k];
  uintptr_t x=0,y=0,workspace=0,write[2]{},fromDrag=0;
  if(!calls(Confirm,Convert,&s.editCaller,1)||!calls(Convert,SpanX,&x,1)||
     !calls(Convert,SpanY,&y,1)||x+16!=y||!calls(Convert,Workspace,&workspace,1)||
     workspace<=y||!calls(Workspace,ResizeModel,write,2)||!calls(Workspace,Change,&s.workspaceChange,1)||
     s.workspaceChange<=write[1]||!calls(End,DragVariant,&fromDrag,1)||!calls(AnimUpdate,DragVariant,&check,1))
   return "edit-owner";
  if(!match(s.editCaller-12,{0,0xf840f045,0,0xaa1603e0})||
     !unique(Convert,{0xaa0003e1,0xf85f03a0,0xf81d83a1,0xb800f020,0xf85e83a2,0xb8013022})||
     !match(y-32,{0xf85e03a3,0xf85f83a1,0xaa0303e2,0,0xf85f83a1,0xf85e03a2,0xf81d03a0,0,
                  0xaa0003e1,0xf85d83a0,0xf81b03a1,0xb840f002,0x8b1c8042})||
     !unique(Convert,{0xf85d03a5,0xf8017025,0xf85b03a6,0xf801f026})||
     !unique(ResizeModel,{0xf8417061,0xf801f041,0xf841f061,0xf8027041})||
     !unique(Big,{0xf81f83a1,0xb8443040,0x8b1c8000,0,0xf85ff040,0xd34c7c00,0xaa0203e1,0,0xf87e7abe,0xd63f03c0}))
   return "edit-model";
  // Learn the two adjacent type pairs from the comparisons on both
  // axes. Confirm them independently in the drag density-selection path.
  auto sx=unique(SpanX,{0xf85f83a1,0,0x540000a0,0,0x54000060,0,0x540000a1,
                       0xd2800040,0xaa1d03ef,0xa8c179fd,0xd65f03c0,0,0x54000060,0,
                       0x540000a1,0xd2800080,0xaa1d03ef,0xa8c179fd,0xd65f03c0});
  auto sy=unique(SpanY,{0xf85f83a1,0,0x54000120,0,0x540000e0,0,0x540000a0,0,0x54000060,0,
                       0x540000a1,0xd2800040,0xaa1d03ef,0xa8c179fd,0xd65f03c0});
  if(!sx||!sy)return "edit-shapes";
  if((w(sx+20)&0xffc003ff)==0xf100003f&&(w(sy+20)&0xffc003ff)==0xf100003f){
   s.heading.data[Sites::Heading::Horizontal]=(w(sx+20)>>10)&4095;
   s.heading.data[Sites::Heading::VerticalType]=(w(sy+20)>>10)&4095;
  }
  for(unsigned k=0;k<4;k++){
   auto op=w(sx+4+8*k+(k>=2?24:0));
   if((op&0xffc003ff)!=0xf100003f||w(sy+4+8*k+(k>=2?8:0))!=op)return "edit-pair";
   auto type=(op>>10)&4095;
   if(!type)return "edit-type";
   (k<2?s.square:s.wide)[k%2]=type;
  }
  auto cmp=[](unsigned id){return 0xf10000bfu|(id<<10);};
  if(s.square[0]==s.wide[0]||s.square[1]!=s.square[0]+1||s.wide[1]!=s.wide[0]+1||
     !unique(DragVariant,{cmp(s.square[0]),0x540000e0,cmp(s.square[1]),0x540000a0,
                          cmp(s.wide[0]),0x54000060,cmp(s.wide[1]),0x54000061}))
   return "edit-drag";
  s.pc[EditSpan]=y;
  return nullptr;
 };
 s.editIssue=bindEditor();
 if(s.editIssue)return nullptr;
 // Seven physical entries + two virtual indices. Bind every consumer
 // before publishing the longer list. Other picker layouts are untouched.
 auto bindSheet=[&]()->const char*{
  for(int k=SheetInit;k<=EditText;k++)if(!d[k].address)return names[k];
  uintptr_t scroll=0,style=0;
  if(!calls(SheetInit,ScrollTo,&scroll,1)||!calls(Select,Change,&s.previewChange,1)||
     !calls(Select,SelectionAnim,&check,1)||!calls(Selector,Style,&style,1)||
     !unique(ReadValue,{0xb8413020,0x8b1c8000,0xf9402370,0x6b10001f})||
     !unique(SheetInit,{0xb8483001,0x8b1c8021,0xf9402370,0x6b10003f,0,0xaa0103e0,0xf85f03a2,0xb803b040})||
     !unique(SheetInit,{0xb800f060,0xd28001c4,0xb800b064,0xaa0303e0,0xf85f03a5,0xb801f0a0})||
     !unique(SheetInit,{0xd28001c3,0xb800b023,0xaa0103e0,0xf85f03a4,0xb8023080})||
     !unique(SheetInit,{0xd28001c0,0xb800b020,0xaa0103e0,0xf85f03a2,0xb8027040})||
     !match(scroll-24,{0xf85f03a0,0xd37ff822,0xf85d83a1,0,0xf85f03a1,0})||
     !unique(Selector,{0xb800f020,0xd28001c0,0xb800b020,0xaa0103e0,0xf85e83a3,0xb801b060}))
   return "sheet-lists";
  auto length=unique(Selector,{0xf81d83a4,0xb8417040,0x8b1c8000,0xb840b005,0xf81f83a5});
  auto old=unique(Select,{0xf85e03a2,0xb840b041,0x93417c03,0x36000040,0xf8407003,0x93417c20,
                           0xaa0303e1,0xeb00003f,0,0xb840f040,0x8b1c8000,0x8b030810,0xb840f202});
  auto next=unique(Select,{0xf85f03a2,0x93417c43,0x36000042,0xf8407043,0xf81c83a3,
                            0x93417c01,0x36000040,0xf8407001,0xeb03003f,0,0xf85f83a0,0xf85e83a1});
  auto confirm=unique(Confirm,{0xf8413001,0xf85f83a0,0xb8437002,0x8b1c8042,0xf9402370,
                              0x6b10005f,0,0xf840f043,0xeb03003f});
  if(!length||!old||!next||!confirm||old>=next||next>=s.previewChange||
     call(old-4)!=d[ReadValue].address||call(next-4)!=d[ReadValue].address||
     (w(confirm+36)&0xff00001f)!=0x54000000||!verify(elf,confirm+36,4)||
     !unique(Select,{0xb841f062,0x8b1c8042,0xb840b040,0x93417c01,0xaa0103e0,0xf85c83a1,
                       0xeb00003f,0,0xb840f040,0x8b1c8000,0xf85c83a1,0x8b010810,0xb840f202,0x8b1c8042})||
     !match(s.previewChange-24,{0xf90001e0,0xf85e83a1,0xf85c83a2,0,0,0,0xf85f03a1}))
   return "sheet-selection";
  // The two anonymous builders capture the original index separately
  // from the lookup of the light/dark asset and both semantics strings.
  auto begin=d[SelectionAnim].address+d[SelectionAnim].size,end=d[EditText].address;
  if(end<=begin||end-begin>8192||!elf.code(begin,end-begin))return "sheet-closures";
  Definition closures{begin,end-begin,2};
  auto asset=findUnique(closures,{0xb800b040,0xf9400ba1,0xb800f041,0xb841f003,0x8b1c8063});
  auto id=findUnique(closures,{0x93417c44,0x36000042,0xf8407044,0xf81e03a4,0xeb04007f,
                              0x910082d0,0x9100c2d1,0x9a910205});
  auto label=findUnique(closures,{0xf85f03a5,0xb840f0a0,0x8b1c8000,0xb840b081,0x93417c06,
                                  0x36000040,0xf8407006,0x93417c20,0xaa0603e1,0xeb00003f});
  auto child=findUnique(closures,{0xf85f03a2,0xf81c83a0,0xb8413041,0x8b1c8021,0xf81f83a1});
  if(!(asset&&asset<id&&id<label&&label<child)||
     !findUnique(closures,{0xb8427064,0x8b1c8084,0xf9402370,0x6b10009f,0,0xb840b080})||
     !findUnique(closures,{0xb8423064,0x8b1c8084,0xf9402370,0x6b10009f,0,0xb840b080})||
     !findUnique(closures,{0xf85f83a3,0xb841b064,0x8b1c8084,0xb840b080,0x93417c01,0xaa0103e0,0xf85e03a1,0xeb00003f})||
     !findUnique(closures,{0xf85d03b0,0x910082de,0xa90241fe,0xf85d83b0,0xf85e83be,0xa90141fe}))
   return "sheet-assets";
  // Derive the concrete Text and string headers from this VM. The exact
  // Text layout is the one the sheet uses for its section heading.
  auto str=unique(Utf16,{0xf9403340,0xab020001,0,0xf9403747,0xeb07003f,0,0xf9003341,
    0x91000400,0xa93f7c3f,0xf103c05f,0xd37cec42,0x9a9f9042,0,0,0xaa100042,0xf81ff002,0xf800701f,0xb8007006});
  auto text=call(style+4);
  if(!str||!text||!match(style,{0xf81f83a0,0,0xaa0003e1,0xf85f03a0,0xf81c83a1,0xb800b020,0xf85f83a0,0xb8013020})||
     !verify(elf,text,12)||(w(text+8)>>26)!=5||home_engine::destination(w(text+8),text+8)!=int64_t(alloc))
   return "sheet-text";
  auto tagAt=[&](uintptr_t p,unsigned reg)->uint32_t{
   if((w(p)&0xffe0001f)!=(0xd2800000u|reg)||(w(p+4)&0xffe0001f)!=(0xf2a00000u|reg))return 0;
   return ((w(p)>>5)&65535u)|(((w(p+4)>>5)&65535u)<<16);
  };
  s.textTag=tagAt(text,2);s.labelTag=tagAt(str+48,16);
  if((s.textTag&4095)!=0x51c||!(s.textTag>>12)||(s.labelTag&4095)!=0x05c||!(s.labelTag>>12))
   return "sheet-headers";
  s.pc[SheetRestore]=scroll-20;s.pc[SheetCount]=length+16;
  s.pc[SheetAsset]=asset+12;s.pc[SheetIdentifier]=id+12;s.pc[SheetLabel]=label+28;
  s.pc[SheetSemantics]=child+16;s.pc[SheetPrevious]=old+20;s.pc[SheetSelected]=next+16;
  s.pc[SheetConfirm]=confirm+32;
  auto allocationTag=[&](uintptr_t p)->uint32_t{
   return p&&verify(elf,p,12)&&w(p+8)>>26==5&&
          home_engine::destination(w(p+8),p+8)==int64_t(alloc)?tagAt(p,2):0;
  };
  #include "folder_sheet_artwork_resolve.h"
  #include "folder_sheet_heading_resolve.h"
  return nullptr;
 };
 s.sheetIssue=bindSheet();
 return nullptr;
}
}
