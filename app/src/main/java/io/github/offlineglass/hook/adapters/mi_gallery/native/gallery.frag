#version 460 core
#include <flutter/runtime_effect.glsl>
uniform vec2 inputSize;
uniform vec4 region;
uniform float viewerSurface;
uniform vec4 videoMap; // expanded window pixels to the live clip, scale then translation
// A blur child supplies a local texture. A direct backdrop (including the
// slider) can instead expose the parent render target. Sample in texture
// coordinates, but always solve distances in the local physical rectangle.
bool parentTexture() {
    // The five-action toolbar spans almost the whole display. A zero-blur
    // full photo texture can never be 1.5 times this wide.
    // During a horizontal page swipe the right cap can extend beyond
    // the texture. For a verified packed video the vertical extent alone
    // distinguishes the window target from the plate-sized blur child.
    if (videoMap.x>0.0) return inputSize.y>region.w*1.5 && inputSize.y+1.0>=region.y+region.w;
    if (viewerSurface>0.5) return inputSize.y>region.w*1.5 &&
        all(greaterThanEqual(inputSize+vec2(1.0),region.xy+region.zw));
    return inputSize.x > region.z * 1.5 && inputSize.y > region.w * 1.5;
}
vec2 toTexture(vec2 p) {
    if (videoMap.x > 0.0) {
        // A packed frame is still clipped by Gallery's curved path. Do
        // not let a wide fill tap read a caption or the transparent corner.
        p = p * videoMap.xy + videoMap.zw;
        float h = region.w, r = .5*h;
        float x = min(p.x,region.z-p.x);
        float cut = 1.5;
        if (x < .7*h) {
            // Conservative inner arc up to the tangent of the G2 shoulder.
            float dx = max(r-x,0.0);
            cut += r-sqrt(max(r*r-dx*dx,0.0));
            cut += .018*h*smoothstep(.12,.30,x/h)*(1.0-smoothstep(.48,.70,x/h));
        }
        cut = min(cut,r);
        p = clamp(p, vec2(1.5,cut), region.zw-vec2(1.5,cut));
    }
    return parentTexture() ? p + region.xy : p * inputSize / region.zw;
}
vec3 viewerField(vec2 p);
// SHARED_LENS
uniform vec4 navigationLens;
uniform float navigationScale;
uniform vec4 navigationFace;
uniform vec4 navigationFill;
uniform vec4 materialTint;
uniform vec4 edge; // px per dp, emitted intensity, opacity, light theme
uniform vec4 indicator; // selection, optical press, returning finish, density
uniform vec4 tabLens; // panel-relative center and half extents in pixels
uniform float tabLift;
uniform vec2 tabOptics; // actual spring progress and measured layer scale
uniform vec4 platter;
uniform vec4 neighbor;
uniform float contactRadius;
uniform vec2 menuRadii; // Glasmio menu corner axes in the live frame
uniform vec4 menuSource; // opacity, signed zoom (negative for More alone), softness, optical blur
uniform vec4 actionGlow; // local centre, falloff radius, momentary intensity
uniform vec4 homeGlyph; // selected tab (1/2), search (3), or off (0); scale, inset, light
uniform vec4 homeAccent;
out vec4 fragColor;

// GLASMIO_EDGE

// GlasmioHairlineFactory insets the CASDF mask inside a .30 dp ink band.
// Divide away the outer coverage here. The physical clip is applied once
// after SrcOver, including on the video scrubber's continuous shoulders.
vec4 glassRim(vec4 base, vec3 field, float dp, float gain, float white) {
    vec3 inner = vec3(field.x + .30 * dp, field.yz);
    float outerAlpha = nativeGlassShapeCoverage(field, 1.0);
    float innerAlpha = nativeGlassShapeCoverage(inner, 1.0);
    float band = clamp((outerAlpha - innerAlpha) / max(outerAlpha, .000001), 0.0, 1.0);
    float ink = band * mix(78.0, 70.0, white) / 255.0;
    float mask = nativeCasdfHighlightCoverage(inner.x, inner.yz, dp, 0.0, .75);
    // The actual reconstructed backdrop is available here, unlike the
    // transparent foreground over the home row. Use RegularHighlight.
    vec4 stroked = vec4(base.rgb*(1.0-ink),base.a+ink*(1.0-base.a));
    float spec = clamp(mask * gain, 0.0, 1.0) * (1.0 - band);
    return spec > 0.0 ? galleryVibrant(stroked, spec) : stroked;
}

// Same signed two-ray transfer as Glasmio's navigation surface. Keep the
// main ray analytic on the capsule and on the circular action. The clip
// polygon's straight edges are not optical normals.
float displacement(float sd, float height, float amount) {
    return nativeGlassDisplacement(sd, 1.0 / max(height, 0.001), amount);
}
// Impeller supplies one live texture, not Glasmio's prefiltered pyramid.
// Spacing 13 point taps over that texture repeats sharp text and straight
// edges. Use equal-mass Gaussian rings with the same per-axis second moment
// as Compute13Tap. Mirrored pairs preserve linear ramps. Phase is fixed in
// panel pixels (not time or scroll position) to avoid temporal shimmer.
vec4 diffusionAt(vec2 p, float r) {
    const float radius[16] = float[16](
        .246908,.434768,.571172,.688489,.796320,.899338,1.000494,1.102071,
        1.206192,1.315172,1.431940,1.560698,1.708318,1.887972,2.131975,2.579702);
    float phase = 3.14159265 * fract(52.9829189 * fract(dot(floor(FlutterFragCoord().xy),
        vec2(.06711056,.00583715))));
    vec2 axis = r * vec2(cos(phase), sin(phase));
    vec4 sum = vec4(0.0);
    for (int i=0; i<16; ++i) {
        vec2 d = axis * radius[i];
        sum += sampleScene(p+d) + sampleScene(p-d);
        axis = mat2(-.36237489,.93203242,-.93203242,-.36237489) * axis;
    }
    return sum * .03125;
}
vec3 glassResponse(vec3 color) {
    const vec3 luma = vec3(.2126,.7152,.0722);
    float y = dot(color,luma);
    if (navigationFace.w > 0.0) {
        float gain = clamp(1.0-y*navigationFace.w,0.0,1.0);
        color = mix(vec3(y*gain),color*gain,1.0+.3*(1.0-gain));
        y = dot(color,luma);
    }
    return vec3(y*(navigationFace.z-navigationFace.y)+navigationFace.y)+(color-y)*navigationFace.x;
}
vec3 roundField(vec2 p, vec4 bounds) {
    vec2 v = p - bounds.xy;
    float rail = max(0.0, bounds.z - bounds.w);
    v.x -= clamp(v.x, -rail, rail);
    float d = length(v);
    return vec3(d-bounds.w, v/max(d,.001));
}
// Use the very same arc and cubic as the native clip. Solve the closest
// point on the short shoulder only. The straight run and arc are exact.
vec3 capsuleField(vec2 p,vec4 bounds) {
    if (bounds.z<=bounds.w*1.00001) return roundField(p,bounds);
    float h=2.0*bounds.w;
    vec2 q=(bounds.zw-abs(p-bounds.xy))/h;
    vec2 flip=vec2(1.0)-2.0*step(bounds.xy,p);
    vec2 a=shapePoints[0], b=shapePoints[1], c=shapePoints[2], d=shapePoints[3];
    float end=min(d.x,bounds.z/h);
    c.x+=(end-d.x)*shapePoints[4].x;
    d.x=end;
    if (q.x>=d.x) return vec3(-q.y*h,0.0,-flip.y);
    if (q.y>=q.x) {
        vec2 v=q-.5;
        float r=length(v);
        return vec3((r-.5)*h,flip*v/max(r,.00001));
    }
    vec2 v=3.0*(b-a), w=3.0*(a-2.0*b+c), z=d-a+3.0*(b-c);
    float t=clamp((q.x-a.x)/(d.x-a.x),0.0,1.0);
    for (int i=0;i<4;i++) {
        vec2 e=a-q+t*(v+t*(w+t*z));
        vec2 g=v+t*(2.0*w+3.0*t*z);
        t=clamp(t-dot(e,g)/max(.0001,dot(g,g)+dot(e,2.0*w+6.0*t*z)),0.0,1.0);
    }
    vec2 tangent=v+t*(2.0*w+3.0*t*z);
    vec2 n=normalize(vec2(tangent.y,-tangent.x));
    return vec3(dot(q-a-t*(v+t*(w+t*z)),n)*h,n*flip);
}
vec3 panelField(vec2 p) {
    bool menu=menuRadii.x>0.0;
    vec3 surface = menu ? nativeGlassRoundedField(p-platter.xy,platter.zw,menuRadii,.5)
                        : capsuleField(p,platter);
    if (contactRadius > 0.0) {
        vec3 other = menu ? nativeGlassRoundedField(p-neighbor.xy,neighbor.zw,vec2(min(neighbor.z,neighbor.w)),.5)
                          : capsuleField(p,neighbor);
        float k = contactRadius * clamp(.5-.5*dot(surface.yz,other.yz),0.0,1.0);
        float h = k <= .000001 ? (surface.x < other.x ? 1.0 : 0.0) :
            clamp(.5+.5*(other.x-surface.x)/k,0.0,1.0);
        surface = mix(other,surface,h);
        surface.x -= k*h*(1.0-h);
    }
    return surface;
}
vec3 viewerField(vec2 p) {
    if (menuRadii.x>0.0) return panelField(p);
    return capsuleField(p,vec4(region.zw*.5,region.zw*.5));
}
// Resolve the lifted tab as an optical layer over the platter. Glasmio's
// inner displacement chooses a NEW point on the below plane, whose field
// and normal in turn determine the 36 dp / 9 dp displacement. The platter
// rays must then see the moved coordinate. Do not union the indicator into
// the platter distance field: that erases its entire internal boundary.
vec2 tabSource(vec2 p,out vec3 lens) {
    lens = capsuleField(p,tabLens);
    float aa = max(abs(lens.y)+abs(lens.z),.001);
    float coverage = clamp(.5-lens.x/aa,0.0,1.0);
    if (coverage == 0.0) return p;
    float progress = tabOptics.x;
    float scaledHeight = 2.0*tabLens.w*progress;
    vec2 q = p+lens.yz*displacement(lens.x,.1*scaledHeight,-.15*scaledHeight);
    vec3 below = capsuleField(q,tabLens);
    float px = navigationScale*tabOptics.y;
    float amount = displacement(below.x,36.0*px,9.0*px*progress);
    q += below.yz*amount*min(1.0,progress);
    return mix(p,q,coverage*tabLift);
}
vec4 navigationScene(vec2 p,out vec3 boundary) {
    vec2 center = platter.zw;
    vec3 lifted=vec3(0.0);
    vec2 source = tabLift>0.0 ? tabSource(p,lifted) : p;
    vec3 surface = panelField(source);
    boundary=surface;
    if (tabLift>0.0 && lifted.x<.75) {
        // Coverage is evaluated at the output pixel, before refraction.
        boundary=panelField(p);
        if (lifted.x<boundary.x) boundary=lifted;
    }
    float sd = surface.x;
    vec2 n = surface.yz;
    // Where the lifted tab reaches beyond the platter, it sees the exposed
    // photograph. Do not repeat the panel's last pixel or its rim there.
    if (tabLift>0.0 && sd>.5) return sampleScene(source);
    float gain = 1.0;
    if (fullSurfaceWeight > 0.0) {
        vec2 uv = (source-platter.xy)/max(center,vec2(.001));
        gain = flowingRippleGain(flowingRimGain(uv,tiltBias,center),uv);
        source += flowingLiquidOffset(uv,tiltBias,center)+flowingReboundOffset(uv,center)
            + flowingInteriorRefraction(uv,refractionAmount,gain);
    }
    vec4 inner = sampleScene(source + n * displacement(sd, navigationLens.x, -navigationLens.y*gain));
    vec3 color = inner.rgb / max(inner.a,.000001);
    if (navigationFill.w > 0.0) {
        vec4 blurred = diffusionAt(source, navigationFill.w);
        vec3 fill = blurred.rgb / max(blurred.a,.000001);
        color = navigationFill.x*min(color,fill)+navigationFill.y*max(color,fill)
            +(1.0-navigationFill.x-navigationFill.y)*color;
        color = mix(color,fill,navigationFill.z);
    }
    float weight = nativeGlassRefractionWeight(sd, -navigationScale, 0.0, 0.6);
    if (weight > 0.0) {
        vec4 outer = sampleScene(source + n * displacement(sd, navigationLens.z, navigationLens.w*gain));
        color = mix(color, outer.rgb / max(outer.a,.000001), weight*outer.a);
    }
    vec4 result = vec4(glassResponse(color)*inner.a,inner.a);
    if (tabLift>0.0 && sd>-.5) result=mix(result,sampleScene(source),sd+.5);
    return result;
}

// Match GalleryNavigation.drawGlyph in its 24-unit coordinate system.
// This pass lives in the home backdrop, so the viewer's own opacity,
// clipping and route ordering apply even before its semantics go away.
float segmentDistance(vec2 q,vec2 a,vec2 b) {
    vec2 d=b-a;
    return length(q-a-d*clamp(dot(q-a,d)/dot(d,d),0.0,1.0));
}
// Flutter removes one of the two native lists during a reveal. Reconstruct
// only the moving group's ink in the original 96 x 44 local coordinates.
// At rest both actions use the original Flutter pictures and hit targets.
float menuSourceInk(vec2 p) {
    bool singleMenu=menuSource.y<0.;
    vec2 extent=vec2(singleMenu?22.:48.,22.);
    vec2 scale=max(neighbor.zw*abs(menuSource.y)/extent,vec2(.001));
    vec2 q=(p-neighbor.xy)/scale;
    if (any(greaterThan(abs(q),extent))) return 0.;
    float d;
    if (singleMenu||q.x>0.) {
        if (!singleMenu) q.x-=26.;
        q.y=abs(q.y);
        q.y=min(q.y,abs(q.y-7.75));
        d=length(q)-1.7;
    } else {
        q.x+=26.;
        if (q.y>0.) q=-q;
        q.y+=6.;
        float ring=length(q-vec2(3.6,0.));
        float line=segmentDistance(q,vec2(-9.5,0.),vec2(9.5,0.));
        d=min(max(line-1.,3.-ring),abs(ring-3.)-.96);
    }
    float sigma=length(vec2(menuSource.z,menuSource.w/max(min(scale.x,scale.y),.1)));
    float soft=max(.65/min(scale.x,scale.y),sigma*1.5);
    return (1.-smoothstep(-soft,soft,d))*menuSource.x/(1.+.18*sigma*sigma);
}
vec4 homeArtwork(vec4 base,vec2 p) {
    bool search=homeGlyph.x>2.5;
    bool album=!search && p.x>platter.x;
    bool chosen=!search && (album==(homeGlyph.x>1.5));
    float inset=homeGlyph.z;
    float halfSlot=.5*(platter.z-inset);
    vec2 center=platter.xy;
    if (!search) center.x+=album?halfSlot:-halfSlot;
    if (chosen) {
        vec4 thumb=vec4(center,halfSlot,platter.w-inset);
        float d=navigationLens.x>0.0?capsuleField(p,thumb).x:roundField(p,thumb).x;
        float amount=clamp(.5-d,0.0,1.0)*mix(.10,.065,homeGlyph.w);
        base=mix(base,vec4(vec3(1.0-homeGlyph.w),1.0),amount);
    }
    vec2 q=(p-center)/homeGlyph.y;
    if (max(abs(q.x),abs(q.y))>12.5) return base;
    float d;
    if (search) {
        d=min(abs(length(q+vec2(2.0))-7.8),segmentDistance(q,vec2(3.6),vec2(10.0)))-1.25;
    } else {
        float box=sdRoundedRect(q,vec2(10.0),3.5);
        d=abs(box)-(chosen?1.25:1.0);
        if (album) {
            vec2 v=abs(q);
            // Fold the four symmetric quadratic curves into one quadrant.
            float t=clamp(.5+(v.x-v.y)/15.0,0.0,1.0);
            float star=(v.x+v.y-7.5+11.0*t*(1.0-t))*.707107;
            d=min(d,min(star,length(q-vec2(5.4,-5.4))-1.5));
        } else {
            d=min(d,length(q+vec2(4.6,4.8))-1.8);
            vec2 a=vec2(-9.6,5.0),b=vec2(-3.0,-1.0),c=vec2(1.0,3.0);
            vec2 e=vec2(5.0,-1.0),f=vec2(9.6,4.0);
            float hills=min(min(segmentDistance(q,a,b),segmentDistance(q,b,c)),
                            min(segmentDistance(q,c,e),segmentDistance(q,e,f)));
            float y=q.x<b.x?mix(a.y,b.y,(q.x-a.x)/(b.x-a.x)):
                (q.x<e.x?3.0-abs(q.x-1.0):mix(e.y,f.y,(q.x-e.x)/(f.x-e.x)));
            d=min(d,max(box,chosen?(q.y>y?-hills:hills):hills-1.0));
        }
    }
    vec3 ink=chosen?homeAccent.rgb:mix(vec3(1.0),vec3(31.0,31.0,33.0)/255.0,homeGlyph.w);
    return mix(base,vec4(ink,1.0),clamp(.5-d*homeGlyph.y,0.0,1.0));
}

void main() {
    vec2 texel = FlutterFragCoord().xy;
    vec2 p = parentTexture() ? texel - region.xy : texel * region.zw / inputSize;
    vec2 ray = p;
    float glow = 0.0;
    if (actionGlow.w > 0.0) {
        vec2 delta = p-actionGlow.xy;
        float r = length(delta)/max(actionGlow.z,1.0);
        glow = actionGlow.w*(1.0-smoothstep(.18,1.0,r));
        ray -= .16*glow*delta;
    }
    vec3 boundary=vec3(0.0);
    if (materialTint.a >= 1.0) {
        fragColor = materialTint;
        if (navigationLens.x>0.0) boundary=panelField(p);
    } else {
        vec4 scene = navigationLens.x > 0.0 ? navigationScene(ray,boundary) :
            (refractionHeight > 0.0 ? liquidMaterial(ray) : sampleScene(ray));
        fragColor = vec4(materialTint.rgb * materialTint.a, materialTint.a)
            + scene * (1.0 - materialTint.a);
    }
    if (glow > 0.0) {
        // A white-only flash vanishes over a bright photograph. Keep a
        // soft penumbra around the light, clipped to this one control.
        float bright=smoothstep(.5,.95,dot(fragColor.rgb,vec3(.2126,.7152,.0722)));
        float falloff=glow/actionGlow.w;
        fragColor.rgb*=1.0-.64*bright*glow*(1.0-falloff);
        fragColor.rgb=mix(fragColor.rgb,vec3(fragColor.a),.44*glow);
    }
    if (homeGlyph.x>0.0 && homeAccent.a>0.0)
        fragColor=mix(fragColor,homeArtwork(fragColor,p),homeAccent.a);
    if (menuSource.x>.001) {
        vec3 ink=vec3(1.-edge.w);
        fragColor=mix(fragColor,vec4(ink,1.),menuSourceInk(p));
    }
    // The clip is tessellated. Fade the last physical pixel into the
    // undistorted scene instead of exposing a stair step or a black fringe.
    // Use the union field at contact, never a line at the filter split.
    bool analytic=navigationLens.x>0.0 || viewerSurface>.5;
    if (analytic) {
        if (glow>0.0 || navigationLens.x<=0.0) boundary=panelField(p);
        // CASDF diffuse coverage extends eight times the highlight height.
        if (boundary.x < -(edge.y < 0.0 ? 1.5 : max(1.5,edge.x*8.30))) return;
    } else if (edge.y < 0.0 && indicator.x == 0.0) return;
    else boundary = continuousShape > 0.5 ? continuousContour(p) :
        roundField(p,vec4(region.zw*.5,region.zw*.5));
    // Glasmio's settled menu uses the geometric normal for the hairline.
    // During morphs the two surfaces use the same united field for both rays.
    if (menuRadii.x>0.0 && contactRadius<=0.0)
        boundary=nativeGlassRoundedField(p-platter.xy,platter.zw,menuRadii,0.0);
    float inset = -boundary.x;
    float pixel=clamp(abs(boundary.y)+abs(boundary.z),1.0,1.415);
    float coverageAA=analytic?smoothstep(-.15*pixel,.95*pixel,inset):1.0;
    if (edge.y < 0.0 && indicator.x == 0.0) {
        if (coverageAA<1.0) fragColor=mix(sampleScene(p),fragColor,coverageAA);
        return;
    }
    if (indicator.x > 0.5) {
        // Impeller replaces backdrop texels here; transparent black would
        // punch through the existing panel during overshoot and release.
        if (inset < -0.5) { fragColor = sampleScene(p); return; }
        float t = clamp(inset / max(indicator.w, 0.01), 0.0, 10.0);
        float rim = exp(-t * 0.6);
        float lift = mix(0.012, 0.008, edge.w) * indicator.z;
        float shade = mix(0.13, 0.04, edge.w) * rim * indicator.z;
        fragColor.rgb = mix(fragColor.rgb * (1.0 - shade), vec3(1.0), lift);
        if (edge.y < 0.0) {
            if (inset < 0.5) fragColor = mix(sampleScene(p), fragColor, inset + 0.5);
            return;
        }
    }
    if (inset < edge.x * 8.30 && dot(boundary.yz,boundary.yz) > .000001) {
        fragColor = glassRim(fragColor, boundary, edge.x, edge.y * edge.z, edge.w);
    }
    if (indicator.x > 0.5 && inset < 0.5) fragColor = mix(sampleScene(p),fragColor,inset+0.5);
    if (coverageAA<1.0) fragColor=mix(sampleScene(p),fragColor,coverageAA);
}
