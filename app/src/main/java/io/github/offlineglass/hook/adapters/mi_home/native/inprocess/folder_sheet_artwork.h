// Included inside Context. The asset branch has already chosen the native
// light/dark image. Only replace the name for the two virtual indices.
void sheetArtwork(){
 auto child=read(fp()-16);
 if(!object(child)||!f.x[26])return;
 auto row=read<uint32_t>(child+15);
 if(row!=2*denseRow&&row!=2*looseRow)return;
 auto outer=ref(child,11);
 if(!sevenChoices(outer))return;
 auto size=sheetSize(ref(outer,15));
 auto asset=f.x[0];
 if(!hasDensity(size)||!object(asset)||(read<uint32_t>(asset-1)>>12)!=(sites.artwork.asciiTag>>12))return;
 unsigned n=read<uint32_t>(asset+7);
 if((n&1)||n<8||n>1024)return;
 auto tail=reinterpret_cast<const char*>(asset+15+n/2);
 if(memcmp(tail-4,".svg",4))return;
 bool dark=n>=18&&!memcmp(tail-9,"_dark.svg",9);
 auto top=reinterpret_cast<uintptr_t*>(f.x[26]+96);
 auto start=*top,end=read(f.x[26]+104);
 if(!start||(start&7)||!object(start+1)||end<=start||end-start<256)return;
 auto capacity=std::min<size_t>(TileSvg::maxBytes,end-start-32);
 auto length=TileSvg::build(reinterpret_cast<char*>(start+16),capacity,tileAxes(size,row==2*denseRow),dark);
 if(!length)return;
 // Mirror allocateOneByteString: length is tagged, inline size is zero
 // above 240 bytes. Publish only the complete string, never a partial SVG.
 auto bytes=(length+31)&~size_t(15);
 put(start,uint64_t(sites.artwork.asciiTag|(bytes<=240?bytes<<4:0)));
 put(start+8,uint64_t(length*2));
 memset(reinterpret_cast<void*>(start+16+length),0,bytes-16-length);
 __atomic_store_n(top,start+bytes,__ATOMIC_RELEASE);
 f.x[0]=start+1;
}

// Native cache hits need no interception. On a miss use the launcher's
// inline SVG loader only for our own marker inside a verified SVG widget.
// Its allocator, GC path and return PC are the same as for an asset.
bool sheetLoader(){
 auto widget=ref(f.x[0],11);
 if(!widget||(read<uint32_t>(widget-1)>>12)!=sites.artwork.widgetCid)return false;
 auto svg=ref(widget,11);
 if(!svg||(read<uint32_t>(svg-1)>>12)!=(sites.artwork.asciiTag>>12))return false;
 unsigned n=read<uint32_t>(svg+7);
 if((n&1)||n<2*sizeof(TileSvg::prefix)||n>=2*TileSvg::maxBytes||
    memcmp(reinterpret_cast<const void*>(svg+15),TileSvg::prefix,sizeof(TileSvg::prefix)-1))return false;
 f.x[1]=read(f.x[27]+sites.artwork.stringArgs);
 f.x[30]=base+sites.pc[SheetLoader]+8;
 return true;
}
