// Included inside Context. Keep the original Padding and localized Text.
// The right-hand Obx observes the very same selected-index Rx as a tile.
// All children live in the GC-traced context; no handles survive in C++.
void mountHeading(){
 using H=Sites::Heading;
 const auto& d=sites.heading.data;
 auto title=f.x[0],outer=read(fp()-24);
 if(!f.x[26]||!f.x[27]||!object(title)||!object(outer)||
    (read<uint32_t>(title-1)>>12)!=(sites.textTag>>12)||
    (read<uint32_t>(outer-1)>>12)!=(d[H::ContextTag]>>12)||
    read<uint32_t>(outer+7)!=5||!sevenChoices(outer))return;
 const auto sheet=ref(outer,15);
 const auto size=sheetSize(sheet);
 if(!hasDensity(size)||!seven(ref(sheet,0x23))||!seven(ref(sheet,0x27)))return;
 const auto items=ref(ref(sheet,0x1f),15),style=ref(title,19);
 if(!style||!items||read<uint32_t>(items+11)<14)return;

 // Resolve the seven physical indices by type, including reordered lists.
 // Only the two virtual choices display the current span and its density.
 const unsigned types[]={d[H::Horizontal],d[H::VerticalType],sites.square[0],
                         sites.square[1],sites.wide[0],sites.wide[1]};
 constexpr unsigned groups[]={0,1,2,3,3,4,4};
 unsigned slots[9]{},seen=0;
 for(unsigned j=0;j<7;j++){
  auto entry=ref(items,15+4*j);
  if(!entry)return;
  auto type=read(entry+19);
  unsigned code=0;
  for(unsigned k=0;k<6;k++)if(type==types[k])code=k+1;
  if(seen&(1u<<code))return;
  seen|=1u<<code;
  slots[j]=groups[code];
 }
 slots[denseRow]=5;slots[looseRow]=6;

 // Resolve all pool objects on the mutator thread. In particular, never
 // install a function from a different closure or an unchecked entry point.
 uintptr_t pool[H::Clip+1]{};
 for(int k=H::Function;k<=H::Clip;k++){
  if(!d[k])return;
  pool[k]=read(f.x[27]+d[k]);
  if(!object(pool[k]))return;
 }
 auto entry=read(pool[H::Function]+7);
 if(!sites.heading.entry||entry!=base+sites.heading.entry)return;

 // At this store x1 is the freshly allocated Padding. Mirror its larger
 // horizontal inset for either writing direction, preserving both vertical
 // values. Only accept the exact immutable constant just loaded by the
 // selector. Never edit the shared pool object or another widget's padding.
 const auto padding=f.x[1];
 double edge=0,above=0,below=0;
 if(d[H::InsetPool]&&padding==read(fp()-16)&&object(padding)&&
    (read<uint32_t>(padding-1)>>12)==(d[H::PaddingTag]>>12)){
  const auto geometry=ref(padding,15);
  if(geometry&&geometry==read(f.x[27]+d[H::InsetPool])){
   const auto tag=read<uint32_t>(geometry-1),cid=tag>>12;
   if((tag&0xf00)==0x300&&cid&&(cid==(d[H::InsetTag]>>12)||cid==d[H::DirectionalClass])){
    const auto left=read<double>(geometry+7),right=read<double>(geometry+23);
    above=read<double>(geometry+15);below=read<double>(geometry+31);
    if(left>=0&&left<256&&right>=0&&right<256&&left!=right&&
       above>=0&&above<256&&below>=0&&below<256)edge=std::max(left,right);
   }
  }
 }

 // One allocation, with no Dart calls or safepoints. Every reference field
 // is initialized to the compressed null object before its constructor stores.
 const size_t bytes=32+16+48+64+32+32+64+5*(32+80)+2*(48+80)+(edge>0?48:0);
 auto top=reinterpret_cast<uintptr_t*>(f.x[26]+96);
 auto start=*top,end=read(f.x[26]+104);
 if(!start||(start&7)||end<=start||end-start<=bytes||
    !object(start+1)||((start+bytes-1)>>32)!=(start>>32))return;
 auto addr=start;
 auto fresh=[&](uint32_t tag,size_t n){
  auto p=addr;
  addr+=n;
  put(p,uint64_t(tag));
  for(size_t k=8;k<n;k+=8)put(p+k,uint64_t(uint32_t(f.x[22]))*0x100000001ull);
  return p+1;
 };
 auto expanded=fresh(d[H::ExpandedTag],32);
 put(expanded+11,uint32_t(title));put(expanded+15,uint32_t(pool[H::ExpandedTypes]));
 put(expanded+19,uint64_t(1));put(expanded+27,uint32_t(pool[H::FlexFit]));
 auto obx=fresh(d[H::ObxTag],16);
 auto closure=fresh(d[H::ClosureTag],48);
 auto ctx=fresh(d[H::ContextTag]|0x400,64);
 put(obx+11,uint32_t(closure));
 put(closure+19,uint32_t(pool[H::Function]));put(closure+23,uint32_t(ctx));
 put(closure+31,entry); // unboxed, copied from the verified function
 put(ctx+7,uint32_t(10));put(ctx+11,uint32_t(outer));put(ctx+15,uint32_t(0));
 const Span spans[]={{1,1},{2,1},{1,2},{2,2},{4,2},size,size};
 uint32_t captions[7]{};
 for(unsigned k=0;k<7;k++){
  char16_t label[16]{};
  unsigned len=0;
  auto digits=[&](int64_t x){
   if(x>=10)label[len++]=char16_t(u'0'+x/10);
   label[len++]=char16_t(u'0'+x%10);
  };
  digits(spans[k].x);
  label[len++]=u' ';label[len++]=u'×';label[len++]=u' ';
  digits(spans[k].y);
  if(k>=5){
   label[len++]=u' ';label[len++]=u'·';label[len++]=u' ';
   auto word=k==5?u"密集":u"宽松";
   label[len++]=word[0];label[len++]=word[1];
  }
  const unsigned n=k>=5?48:32;
  auto str=fresh(sites.labelTag|(n<<4),n);
  put(str+7,uint64_t(len*2));
  memcpy(reinterpret_cast<void*>(str+15),label,n-16);
  auto text=fresh(sites.textTag,80);
  put(text+11,uint32_t(str));put(text+19,uint32_t(style));
  captions[k]=uint32_t(text);
 }
 for(unsigned j=0;j<9;j++)put(ctx+19+4*j,captions[slots[j]]);
 auto array=fresh(d[H::ArrayTag]|0x200,32);
 put(array+11,uint32_t(4));put(array+15,uint32_t(expanded));put(array+19,uint32_t(obx));
 auto list=fresh(d[H::ListTag],32);
 put(list+7,uint32_t(pool[H::WidgetTypes]));put(list+11,uint32_t(4));put(list+15,uint32_t(array));
 auto row=fresh(d[H::RowTag],64);
 put(row+11,uint32_t(list));
 constexpr unsigned fields[]={15,19,23,27,35,43};
 for(unsigned k=0;k<6;k++)put(row+fields[k],uint32_t(pool[H::Direction+k]));
 put(row+47,uint64_t(0));
 uintptr_t mirrored=0;
 if(edge>0){
  mirrored=fresh(d[H::InsetTag],48);
  put(mirrored+7,edge);put(mirrored+15,above);
  put(mirrored+23,edge);put(mirrored+31,below);
 }
 __atomic_store_n(top,addr,__ATOMIC_RELEASE);
 if(mirrored)put(padding+15,uint32_t(mirrored));
 f.x[0]=row;
}

// The original tile closure always has two captured variables. Only a
// heading context can take this fast path, after Rx.value registered the
// dependency and before any access to the physical tile or its tap action.
bool selectHeading(){
 auto ctx=read(fp()-16);
 if(!object(ctx)||read<uint32_t>(ctx+7)!=10||
    (read<uint32_t>(ctx-1)>>12)!=(sites.heading.data[Sites::Heading::ContextTag]>>12)||
    read<uint32_t>(ctx+15)!=0||ref(ctx,11)!=read(fp()-8))return false;
 auto value=uint32_t(f.x[0]);
 auto caption=ref(ctx,19+((value<=2*looseRow&&!(value&1))?value*2:0));
 if(!caption||(read<uint32_t>(caption-1)>>12)!=(sites.textTag>>12))return false;
 f.x[0]=caption;
 return true;
}
