// Included by bindSheet. Reuse the launcher's own SVG widget, picture cache
// and decoders. A different cache, loader or string layout only loses the
// custom drawing. The seven original assets remain usable in that case.
s.artworkIssue=[&]()->const char*{
 for(int k=SvgLoad;k<=Ascii;++k)if(!d[k].address)return names[k];
 auto join=findUnique(closures,{0x8b1c8021,0xaa0103e0,0xf81f83a0,0,0xaa0003e1,0xf85f83a0,
     0xb800b020,0,0,0xb8017020,0,0,0xb801b020,0x9100c2c0,0xb801f020,0xf85f03a2,0xb8013041});
 auto update=unique(SvgUpdate,{0xd34c7c84,0,0xeb11009f,0x540000c0});
 uintptr_t cache=0,picture=0,inlinePicture=0;
 if(!join||join<=asset||join>=id||!update||!calls(SvgLoad,SvgCache,&cache,1)||
    !unique(SvgCache,{0xb840b041,0x8b1c8021,0xb8013001})||
    !calls(SvgLoad,SvgPicture,&picture,1)||!calls(SvgString,SvgPicture,&inlinePicture,1))
  return "picker-svg-owner";
 auto cidAt=[&](uintptr_t p)->unsigned{
  auto op=w(p);
  return (op&0xffe0001fu)==0xd2800011u?(op>>5)&65535u:0;
 };
 auto widget=allocationTag(call(join+12));
 if((widget&4095)!=0x31c||!(widget>>12)||cidAt(update+4)!=(widget>>12))return "picker-svg-widget";
 // A cache miss loads state.widget.assetName into the loader passed to
 // loadPicture. The inline loader must consume the same field and receiver.
 auto a=unique(SvgLoad,{0x928024f1,0xf8716ba0,0,0,0xaa0003e4,0x928024f1,0xf8716ba0,
     0x928029f1,0xf8316ba4,0xb840b001,0x8b1c8021,0x6b16003f,0,0xb840b022,0x8b1c8042,
     0xb8013082,0xaa0403e2,0,0,0xaa1603e3,0xf940a364,0});
 auto b=unique(SvgString,{0xf81f03a0,0,0xaa0003e1,0xf85f03a0,0xb8013020,0x9100c2d0,
     0xf90001f0,0xaa0103e2,0,0,0xaa1603e3,0,0,0});
 if(!a||!b||a<=cache||picture!=a+88||inlinePicture!=b+56||
    !poolAt(a+68,1)||poolAt(a+68,1)!=poolAt(b+32,1)||
    (w(a+8)&0xffc003ff)!=0xf9400361||!poolAt(a+8,1)||!poolAt(b-4,1))
  return "picker-svg-decode";
 auto loader=[&](uintptr_t p,int eq)->uintptr_t{
  auto stub=call(p);
  auto compare=unique(eq,{0xd34c7c21,0,0xeb11003f,0,0xf9400fa1,0xb8413002,0x8b1c8042,0xb8413020});
  if(!stub||!compare||!verify(elf,stub,12)||(w(stub+8)>>26)!=5)return 0;
  auto tag=tagAt(stub,2);
  return (tag&4095)==0x21c&&(tag>>12)&&cidAt(compare+4)==(tag>>12)?stub:0;
 };
 auto from=loader(a+12,AssetEqual),to=loader(b+4,StringEqual);
 if(!from||!to||from==to||
    home_engine::destination(w(from+8),from+8)!=home_engine::destination(w(to+8),to+8))
  return "picker-svg-loader";
 auto ascii=unique(Ascii,{0x93417c42,0x91007c42,0x927cec42,0xf9403340,0xab020001,0,
     0xf9403747,0xeb07003f,0,0xf9003341,0x91000400,0xa93f7c3f,0xf103c05f,0xd37cec42,
     0x9a9f9042,0,0,0xaa100042,0xf81ff002,0xf800701f,0xb8007006});
 auto stringTag=ascii?tagAt(ascii+60,16):0;
 if((stringTag&4095)!=0x05c||!(stringTag>>12)||stringTag==s.labelTag)return "picker-svg-string";
 s.artwork={to,poolAt(b-4,1),stringTag,widget>>12};
 s.pc[SheetArtwork]=join+8;
 s.pc[SheetLoader]=a+8;
 return nullptr;
}();
