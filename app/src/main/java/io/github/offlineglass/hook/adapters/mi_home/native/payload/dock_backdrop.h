#pragma once
#include <cmath>

namespace home_dock {
// Both IDs come from verified allocation sites in this launcher image.
// Walking from the filter towards the root, a Dock glass producer must
// precede its hotseat owner. A pressed icon under that owner is insufficient.
struct BackdropOwners {
 unsigned hotseat=0,glass=0;
 bool ready() const {return hotseat&&glass&&hotseat!=glass;}
};
struct BackdropPath {
 bool producer=false,owned=false;
 void visit(const BackdropOwners& ids,unsigned widget,unsigned state){
  if(!ids.ready())return;
  if(state==ids.hotseat&&producer)owned=true;
  if(widget==ids.glass)producer=true;
 }
};
// All paint coordinates are physical, layout dimensions are logical. Check
// the owner and the actual slot before the first paint calibration exists.
template<class Geometry>
inline bool matches_backdrop(const Geometry& g,int owner,float vw,float vh,
                             float x,float y,float w,float h,float scale){
 const double s=g.scale;
 return owner==g.owner&&s>0&&g.width>0&&g.height>0&&g.margin>=0&&
        vw>0&&vh>0&&g.viewport_w==vw&&g.viewport_h==vh&&
        std::abs(s-scale)<.01*s&&std::abs(x-vw*.5)<s&&
        std::abs(w-g.width*s)<s&&std::abs(h-g.height*s)<s&&
        std::abs(vh-y-h*.5-g.margin*s)<h*.5;
}
// Exact conflicting ownership always wins over a geometric resemblance.
inline bool confirms_backdrop(unsigned exact,bool measured,bool capture=false){
 return exact==8u||(!exact&&!capture&&measured);
}
}
