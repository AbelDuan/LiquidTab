// Shared by both new tiles. Reuse the desktop fit on a copy, never changing
// its cached drag target. A template that hasn't been laid out yet can use
// its sibling's measured frame with the requested native row/column count.
static Span tileAxes(Span size,bool dense){
 if(!hasDensity(size))return {};
 const auto family=size.style();
 const auto preset=size.preset();
 const Span native{family==4?(dense?6:5):(dense?3:2),dense?3:2};
 if(!size.custom())return native;
 auto m=measurements[family][dense];
 if(!(m.native==native)||m.side<=1){
  m=measurements[family][!dense];
  if(m.cw>1&&m.ch>1&&m.side>1){
   const double ratio=std::clamp(m.ratio,.14,.25);
   auto pitch=[&](Span n){
    return std::min((preset.x*m.cw-m.insetX)/(n.x+.48+(n.x-1)*ratio),
                    (preset.y*m.ch-m.insetY)/(n.y+.48+(n.y-1)*ratio));
   };
   const auto prev=pitch(m.native);
   if(prev>1)m.side*=pitch(native)/prev;
   m.native=native;m.last={};
  }
 }
 if(m.side>1){
  auto axes=m.get(size).axes;
  if(axes.valid())return axes;
 }
 // No measurement yet, e.g. a sheet mounted before the first workspace layout.
 // Keep the native proportions as a bounded fallback for the pictogram only.
 Span n{(size.x*native.x+preset.x/2)/preset.x,(size.y*native.y+preset.y/2)/preset.y};
 const int limit=dense?128:84;
 if(n.x*n.y>limit){
  const double scale=std::sqrt(double(limit)/(n.x*n.y));
  n={std::max<int64_t>(2,n.x*scale),std::max<int64_t>(2,n.y*scale)};
  if(n.x*n.y>limit)(n.x>n.y?n.x:n.y)=limit/std::min(n.x,n.y);
 }
 return n;
}

// The picker rasterizes PictureInfo into a fixed tile. Match the launcher's
// assets with a 1:1 viewBox. Hundredths are for layout math only; a large
// intermediate picture can be clipped before the widget scales it down.
struct TileSvg {
 static constexpr char prefix[]="<svg id=\"lt-folder-tile\" ";
 static constexpr size_t maxBytes=10240;
 static size_t build(char* dst,size_t capacity,Span axes,bool dark){
  if(!hasDensity(axes)||axes.x*axes.y>128||!dst)return 0;
  // Do not write into an undersized allocation buffer, even transiently.
  // Five decimal attributes of at most five bytes (67 bytes per rect).
  if(capacity<256+68*size_t(axes.x*axes.y))return 0;
  size_t length=0;
  auto append=[&](const char* fmt,auto... args){
   int used=std::snprintf(dst+length,capacity-length,fmt,args...);
   if(used<0||size_t(used)>=capacity-length)return false;
   length+=size_t(used);return true;
  };
  if(!append("%sxmlns=\"http://www.w3.org/2000/svg\" width=\"96\" height=\"96\" viewBox=\"0 0 96 96\">"
             "<rect width=\"96\" height=\"96\" rx=\"10\" fill=\"white\"%s/><g fill=\"%s\"%s>",
             prefix,dark?" fill-opacity=\"0.14\"":"",dark?"white":"#CED2E0",
             dark?" fill-opacity=\"0.8\"":""))return 0;
  int cols=int(axes.x),rows=int(axes.y),longest=std::max(cols,rows);
  // Match the 56/96 square and 84/96 wide native drawings. The pitch
  // and corner radius are shared on both axes, including tall folders.
  int extent=std::min(8400,5600+1400*(std::max(3,longest)-3));
  int side=extent*6/(7*longest-1),step=side+(side+3)/6;
  int left=(9600-(cols-1)*step-side)/2,top=(9600-(rows-1)*step-side)/2;
  int radius=(2*side+3)/7;
  for(int y=0;y<rows;y++)for(int x=0;x<cols;x++){
   int px=left+x*step,py=top+y*step;
   // An explicit dot keeps coordinates and the image cache key independent
   // of the device's numeric locale.
   if(!append("<rect x=\"%d.%02d\" y=\"%d.%02d\" width=\"%d.%02d\" height=\"%d.%02d\" rx=\"%d.%02d\"/>",
              px/100,px%100,py/100,py%100,side/100,side%100,side/100,side%100,
              radius/100,radius%100))return 0;
  }
  return append("%s","</g></svg>")?length:0;
 }
};
