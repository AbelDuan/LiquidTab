// Included in bindSheet. A missing optional heading must never disable the
// editor, the original seven controls or the two custom density previews.
s.headingIssue=[&]()->const char*{
 using H=Sites::Heading;
 auto& h=s.heading.data;
 for(int k=BottomPreference;k<=ParentDataCreate;k++)if(!d[k].address)return names[k];
 if(!h[H::Horizontal]||!h[H::VerticalType]||h[H::Horizontal]==h[H::VerticalType])
  return "heading-spans";
 auto outer=unique(Selector,{0xd28000a1,0,0xaa0003e2,0xf85f03a0,0xf81e83a2,0xb800f040});
 uintptr_t padding=0;
 if(!outer||outer>=style||style>=length||
    !match(style+32,{0,0xaa0003e1})||!call(style+32)||!poolAt(style+40,0,&padding)||
    !match(padding,{0xf81f03a1,0xb800f020,0xf85c83a0,0xb800b020}))return "heading-padding";

 // The original title uses a constant EdgeInsetsGeometry. Resolve the
 // four unboxed coordinates and the concrete EdgeInsets allocator from
 // the framework's own directional-to-physical conversion. The optional
 // directional input class is the same-type test in its add operation.
 // Missing geometry contracts leave the heading's native padding intact.
 auto geom=unique(InsetResolve,{0xfc407020,0xfc1e03a0,0xfc40f021,0xfc1e83a1,
           0xfc417022,0xfc1f03a2,0xfc41f023,0xfc1f83a3,0,0xfc5e03a0,0xfc007000,
           0xfc5e83a0,0xfc00f000,0xfc5f03a0,0xfc017000,0xfc5f83a0,0xfc01f000});
 auto addInsets=unique(DirectionalAdd,{0xf85ff040,0xd34c7c00,0,0xeb11001f,0x540000a1,0,
           0xaa1d03ef,0xa8c179fd,0xd65f03c0});
 if(geom){
  const auto paddingTag=allocationTag(call(style+32)),insetTag=allocationTag(call(geom+32));
  if((paddingTag&4095)==0x21c&&(insetTag&4095)==0x31c&&
     (paddingTag>>12)&&(insetTag>>12)&&(paddingTag>>12)!=(insetTag>>12)){
   h[H::PaddingTag]=paddingTag;h[H::InsetTag]=insetTag;h[H::InsetPool]=poolAt(style+40,0);
   if(addInsets&&call(addInsets+20)&&(w(addInsets+8)&0xffe0001f)==0xd2800011)
    h[H::DirectionalClass]=(w(addInsets+8)>>5)&65535u;
  }
 }

 // The selector's itemBuilder creates an Obx. Its closure obtains the
 // selected index from the parent context before comparing it to the tile.
 auto obx=findUnique(closures,{0xb8013041,0,0xf85f03a2,0,0,0xf81f83a0,0,0xaa0003e1,
          0xf85f83a0,0xb800b001,0xaa1d03ef,0xa8c179fd,0xd65f03c0});
 auto entry=findUnique(closures,{0xa9bf79fd,0xaa0f03fd,0,0xf9400ba0,0xb8417002,0x8b1c8042,
          0xf81f03a2,0xb840b040,0x8b1c8000,0xf81f83a0,0xb840f001,0x8b1c8021,
          0xb842b023,0x8b1c8063,0xaa0303e1,0,0xaa0003e1,0xf85f03a0,0xb840f002});
 auto done=findUnique(closures,{0xf85f83a0,0xaa1d03ef,0xa8c179fd,0xd65f03c0});
 if(!obx||!entry||!done||!(asset<obx&&obx<entry&&entry<id&&child<done)||
    call(entry+60)!=d[ReadValue].address||
    !match(asset-20,{0xd2800041,0,0xaa0003e2,0xf85f83a0,0xf81f03a2})||
    call(asset-16)!=call(outer+4))return "heading-rx";
 h[H::Function]=poolAt(obx+12,1);

 // Borrow the sheet's existing layout, Row[Expanded(Text), Obx]. The
 // recommendation builder supplies the actual type arguments, alignment
 // constants and constructor shapes, never a version-specific object pool.
 auto first=d[BottomPreference].address+d[BottomPreference].size;
 auto last=d[RecommendVisible].address;
 if(last<=first||last-first>4096||!elf.code(first,last-first))return "heading-range";
 Definition pref{first,last-first,2};
 auto visible=findUnique(pref,{0xf81f83a2,0xb8413041,0x8b1c8021,0});
 auto row=findUnique(pref,{0xaa0003e2,0xf85e83a0,0xf81e03a2,0xb800b040,0xf85f03a0,0xb8013040});
 if(!visible||!row||visible>=row||call(visible+12)!=last||
    call(row-4)!=text||!verify(elf,row-4,4)||
    !unique(ParentDataCreate,{0xaa0103e0,0xf81f83a1,0xb840f001,0x8b1c8021}))
  return "heading-row";
 // Walk fields in construction order. Each pool operand takes one or two
 // instructions, so no later field should depend on an earlier load's size.
 uintptr_t cursor=row+24,expanded=0,array=0,list=0,rowCtor=0;
 auto consume=[&](std::initializer_list<uint32_t> ops){
  if(cursor+4*ops.size()>last||!match(cursor,ops))return false;
  cursor+=4*ops.size();
  return true;
 };
 auto invoke=[&](uintptr_t& target){
  target=call(cursor);
  return target&&consume({w(cursor)});
 };
 auto readPool=[&](int slot,unsigned reg){
  h[slot]=poolAt(cursor,reg,&cursor);
  return h[slot]&&cursor<=last;
 };
 const auto closure=call(obx+24),ctx=call(outer+4);
 if(!readPool(H::ExpandedTypes,1)||!invoke(expanded)||
    !consume({0xaa0003e1,0xd2800020,0xf81f03a1,0xf8013020})||!readPool(H::FlexFit,0)||
    !consume({0xb801b020,0xf85e03a0,0xb800b020})||
    call(cursor)!=call(obx+4)||!consume({0,0xf85f83a2})||!poolAt(cursor,1,&cursor)||
    !consume({0xf81f83a0})||call(cursor)!=closure||
    !consume({0,0xaa0003e1,0xf85f83a0,0xb800b001,0xaa1603e1,0xd2800082})||
    !invoke(array)||!consume({0xaa0003e2,0xf85f03a0,0xf81e83a2,0xb800f040,0xf85f83a0,0xb8013040})||
    !readPool(H::WidgetTypes,1)||!invoke(list)||
    !consume({0xaa0003e1,0xf85e83a0,0xf81f83a1,0xb800f020,0xd2800080,0xb800b020})||
    !invoke(rowCtor)||!consume({0xaa0003e1})||!readPool(H::Direction,0)||
    !consume({0xf81f03a1,0xb800f020}))return "heading-children";
 constexpr uint32_t stores[]={0xb8013020,0xb8017020,0xb801b020,0xb8023020,0xb802b020};
 for(int k=0;k<=H::Clip-H::MainAlign;k++)
  if(!readPool(H::MainAlign+k,0)||!consume({stores[k]}))return "heading-alignment";
 if(!consume({0xf802f03f,0xf85f83a0,0xb800b020}))return "heading-child-list";
 if(!closure||
    !expanded||!verify(elf,expanded,12)||w(expanded+8)>>26!=5||
    !match(home_engine::destination(w(expanded+8),expanded+8)+60,
       {0xd34c7c44,0xf9433b45,0xf9400ca5,0xf86478a5,0xb884f0a5,0x8b050805,0xb81ff0a1,0xd65f03c0}))
  return "heading-expanded";
 for(int k=H::Function;k<=H::Clip;k++)if(!h[k])return "heading-pool";

 // Check the VM's non-generic and variable-size records, including the
 // unboxed closure entry and both argument/context slots. No borrowed raw
 // function pointer is cached: mountHeading validates it against entry.
 if(!ctx||!match(ctx,{0xd28003e2,0x8b010842,0x927cec42,0xf9403340,0x8b000043,0xf9403750,
     0xeb10007f,0,0xf9003343,0x91000400,0xf103c05f,0xd37cec50,0x9a829202,0x9a8283e2,
     0,0,0xaa100042,0xf81ff002,0xb8007001,0xb800b016})||
    !match(closure,{0xa9461340,0x9100c000,0xeb00009f,0,0xf9003340,0xd100bc00,0,0,
     0xf81ff004,0xaa1603e4,0xb8007004,0xb800b004,0xb800f004,0xb8013001,0xb8017002,
     0xb801b004,0xf8407024,0xf801f004,0xd65f03c0})||
    !array||!match(array+16,{0xf9403340,0xd28003e3,0x0b020463,0x927cec63,0xab000067,0,
     0xf9403750,0xeb1000ff,0,0xf9003347,0x91000400,0xf103c07f,0xd37cec70,0x9a839203,
     0x9a8383e3,0,0,0xaa100063,0xf81ff003,0xb8007001,0xb800b002})||
    !match(list,{0xa9460b40,0x91008000,0xeb00005f,0,0xf9003340,0xd1007c00,0,0,
     0xf81ff002,0xf8007001,0xd65f03c0}))return "heading-vm";
 h[H::ExpandedTag]=tagAt(expanded,2);h[H::ObxTag]=allocationTag(call(obx+4));
 h[H::RowTag]=allocationTag(rowCtor);h[H::ClosureTag]=tagAt(closure+24,4);
 h[H::ContextTag]=tagAt(ctx+56,16);h[H::ArrayTag]=tagAt(array+76,16);h[H::ListTag]=tagAt(list+24,2);
 constexpr unsigned shapes[]={0x21c,0x11c,0x01c,0x21c,0x41c,0x35c,0x01c};
 for(int k=H::ExpandedTag;k<=H::ContextTag;k++){
  if((h[k]&4095)!=shapes[k]||!(h[k]>>12))return "heading-tags";
  for(int j=0;j<k;j++)if((h[k]>>12)==(h[j]>>12))return "heading-class";
 }
 s.heading.entry=entry;s.heading.exit=done+4;
 s.pc[SheetHeading]=padding+12;s.pc[SheetValue]=entry+64;
 return nullptr;
}();
