#pragma once
#include <stdint.h>

// Relative to the current Dart image. The two widget kinds use different
// epilogues; the second has both a sized and a default-radius producer.
struct HomeWidgetAnimationRadius {
 uintptr_t producer[3]{};
 uintptr_t consumer[2]{};
 unsigned route(uintptr_t calleeReturn,uintptr_t helperReturn)const{
  if(!helperReturn||(helperReturn!=consumer[0]&&helperReturn!=consumer[1]))return 0;
  if(!calleeReturn)return 0;
  if(calleeReturn==producer[0])return 1;
  return calleeReturn==producer[1]||calleeReturn==producer[2]?2:0;
 }
 static double apply(double logical,unsigned percent,bool active){
  // The SF and local drivers apply their own device and animation scale.
  if(!active||!(logical>0&&logical<=2048)||percent>200||percent==100)return logical;
  return logical*percent/100.;
 }
};
