#version 150
// Prism field library. Original analytic emission functions, linear local unit coordinates.
// Shared verbatim by WebGL2 and Fabric. No world texture, depth readback or screen copy.
const float TAU4=6.28318530718;
float sat4(float a){return clamp(a,0.,1.);}
float sq4(float x){return x*x;}
float band4(float d,float width){return exp(-abs(d)*width);}
float ring4(float r,float base,float width){return band4(r-base,width);}
vec2 spin4(vec2 p,float a){return mat2(cos(a),sin(a),-sin(a),cos(a))*p;}
float hash4(vec2 p){
 vec3 s=fract(vec3(p.xyx)*vec3(.1031,.1030,.0973));
 s+=dot(s,s.yzx+33.33);return fract((s.x+s.y)*s.z);
}
float noise4(vec2 p){
 vec2 cell=floor(p),f=fract(p);f=f*f*(3.-2.*f);
 return mix(mix(hash4(cell),hash4(cell+vec2(1,0)),f.x),mix(hash4(cell+vec2(0,1)),hash4(cell+1.),f.x),f.y);
}
float clouds4(vec2 p){
 float f=.52*noise4(p);p=spin4(p*2.07,.72);f+=.28*noise4(p+15.);
 p=spin4(p*2.18,1.38);f+=.14*noise4(p+64.);return f+.06*noise4(p*2.43);
}
float dot4(vec2 p,float sharpness){return exp(-dot(p,p)*sharpness);}
float sparkle4(vec2 p,float t){
 vec2 b=floor(p);float h=hash4(b);
 vec2 off=fract(p)-.16-.68*vec2(hash4(b+12.3),hash4(b-1.74));
 return step(.79,h)*dot4(off,210.)*(.56+.44*sin(t*3.7+h*52.));
}
vec4 energy4(vec3 color,float opacity){
 float a=max(sat4(opacity),sat4(max(max(color.r,color.g),color.b)*.93));
 return vec4(clamp(color/max(.0001,a),0.,1.),a);
}
float ripple4(vec2 p,float k){
 float d=length(p),m=fract(k*.415);
 return sin(77.*d-44.*m)*exp(-abs(d-m*1.35)*9.6)*smoothstep(.0,.09,m)*(1.-smoothstep(.49,.99,m));
}

// A bounded family of surface patterns. No framebuffer, texture or model input.
vec4 material4(vec2 p,int mode,float t,vec4 tint){
 vec3 rgb=tint.rgb;float a=0.;
 float savedTime=t;
 t*=TAU4/(mode<12?6.:8.);
 if(mode==10){
   vec2 uv=p*.5+.5;float x=uv.x,y=uv.y;
   float cx=TAU4*x;
   float h=y*3.-t*5./TAU4+.088*sin(cx*2.+y*3.-t*2.)+.061*sin(cx*3.-y*5.+t);
   float water=sin(h*TAU4);
   float edge=band4(water-.65,6.);
   float crest=band4(fract(h)-.27,54.);
   float drift=clouds4(vec2(x*5.+.37*cos(t),y*4.-.44*sin(t))+.22*sin(cx*2.+y*5.-t));
   float strands=band4(sin(9.*cx+1.5*water+drift*4.+y),9.)*smoothstep(.37,.75,drift);
   float shine=band4(y-.985,38.)+.45*band4(abs(p.x)-.975,34.);
   float bubbles=0.;
   for(int i=0;i<8;i++){
    float f=float(i);
    vec2 d=uv-vec2(fract(.15+f*.618+.02*sin(t*2.+f*3.)),fract(f*.46+t*(2.+mod(f,3.))/TAU4));
    bubbles+=band4(length(d)-(.012+.006*sin(f*3.1)),205.);
   }
   float caustic=edge*.60+crest*.80+strands*.53+bubbles*.60+shine*.62;
   a=sat4(.26+.27*drift+caustic)*smoothstep(0.,.12,y);
   rgb=mix(tint.rgb*.43,tint.rgb*1.26,.22+.58*drift+water*.19)+vec3(.72,.89,1.)*caustic;
 }else if(mode==11){
   float r=length(p);
   float angle=atan(p.y,p.x+.00001)+t*2.;
   float twist=angle-4.8*sqrt(max(.0,r))+.09*sin(r*16.-2.*t);
   float arms=pow(.5+.5*cos(twist*3.),8.)*.86;
   float lace=pow(.5+.5*cos(twist*6.+r*12.+.38*sin(angle*3.)),17.);
   float foam=pow(.5+.5*sin(twist*10.-r*8.+t*2.),8.)*ring4(r,.61,4.);
   float rim=band4(max(abs(p.x),abs(p.y))-.982,40.);
   float inlet=1.-smoothstep(.63,1.07,r);
   float eye=ring4(r,.102,65.)+ring4(r,.19+.015*sin(t*5.),54.)*.7;
   float shine=inlet*(arms+lace*.64+foam*.36)+eye*.74+rim*.51;
   a=sat4(.37+.19*inlet+shine);
   rgb=tint.rgb*(.54+.28*sin(r*30.-3.*t))+vec3(.74,.87,.97)*shine;
   rgb*=.25+.75*smoothstep(.035,.16,r);
 }else if(mode==12){
   float d=abs(p.x),base=p.y*.5+.5;
   float core=exp(-d*17.),softer=exp(-d*5.4);
   float filament=band4(d-.18-.045*sin(p.y*13.-t*3.),77.)*(.45+.37*sin(17.*p.y-t*3.));
   float rays=pow(.5+.5*cos(p.x*39.+1.9*sin(p.y*9.-t*2.)),4.)*exp(-d*4.7);
   float fade=(1.-smoothstep(.88,1.,base))*smoothstep(.0,.003,base);
   float intensity=core*1.30+softer*.43+filament*.70+.29*rays;
   a=sat4(intensity)*fade;
   rgb=mix(tint.rgb,vec3(1.,1.,.94),core*.92)+vec3(.16,.11,.04)*rays;
 }else if(mode==13){
   float r=length(p);float theta=atan(p.y,p.x+.00001);
   float lines=ring4(r,.84,100.)+.6*ring4(r,.70,99.);
   float dots=ring4(r,.76,48.)*pow(.5+.5*cos(theta*16.+t),5.);
   a=sat4(lines+dots+exp(-r*3.8));rgb+=vec3(.29)*lines;
 }else if(mode==14){
   float id=floor(savedTime/20.);
   float t0=mod(savedTime,20.),nearMix=1.-sat4(id*.25);
   float size=mix(13.,7.5,nearMix);
   vec2 loc=vec2((p.x+.18*sin(.31415927*t0+id)) *size, p.y*size*.78+(.35+.05*id)*20.*t0/4.);
   loc.x+=.23*sin(loc.y*.65-t0*.62831853+id);
   vec2 tile=floor(loc);vec2 u=fract(loc);
   vec2 perm=vec2(tile.x,mod(tile.y,35.+5.*id))+id*57.;
   float n=hash4(perm);
   if(n<.49)return vec4(0.);
   vec2 q=(u-vec2(.2+.6*hash4(perm+80.),.2+.6*hash4(perm+91.)));
   float rad=(.043+.068*hash4(perm+15.))*(.75+.35*nearMix);
   float r=length(q)/rad;
   float angle=atan(q.y,q.x+.00001)+n*31.+t0*.942477796;
   float crystal=.55+.45*pow(.5+.5*cos(angle*6.),3.);
   float edge=(1.-smoothstep(.78,1.,abs(p.x)))*(1.-smoothstep(.91,1.,abs(p.y)));
   a=edge*((1.-smoothstep(crystal,crystal+.18,r))*.94+.14*exp(-r*r*.37));
   rgb=mix(rgb,vec3(1.),.68*nearMix);
 }else if(mode==16){
   // An open 1x1 terrain cell carries a bounded sheet, rejected entirely under cover.
   // 28 separate clocks share one shader. The time wrap is a whole lattice period.
   float cell=floor(savedTime/4.);
   float t0=mod(savedTime,4.)*5.;
   float tier=floor(cell/7.),n0=hash4(vec2(cell,5.));
   float v=22.-tier*2.;
   vec2 st=vec2(p.x*1.62+.32*sin(0.62831853*t0+n0*41.), p.y*10.+t0*v*.05);
   st.x+=.30*sin(st.y*TAU4*2./v+t0*.31415927+n0*17.);
   vec2 a0=floor(st),f=fract(st);
   float seed=cell*73.;
   vec2 key=vec2(a0.x,mod(a0.y,v))+seed;
   float n=hash4(key);
   if(n<.71)return vec4(0.);
   vec2 q=f-vec2(.21+.58*hash4(key+1.7),.21+.58*hash4(key+51.));
   float size=(.039+.069*hash4(key+15.))*(1.08-.115*tier);
   float r=length(q)/size;
   float angle=atan(q.y,q.x+.00001)+n*31.+t0*.942477796;
   float flake=.52+.46*pow(.5+.5*cos(angle*6.),3.);
   float edge=(1.-smoothstep(.55,.99,abs(p.x)))*(1.-smoothstep(.88,1.,abs(p.y)));
   a=edge*((1.-smoothstep(flake,flake+.23,r))*.94+.18*exp(-r*r*.37));
   rgb=mix(rgb,vec3(1.),.61-.13*tier);
 }else if(mode==15){
   float age=mod(savedTime,12.),cell=floor(savedTime/12.);
   vec2 q=p+.12*cell;
   float flakes=.68*noise4(q*9.)+.19*noise4(q*32.)+.13*noise4(q*75.);
   float coverage=smoothstep(.12,.9,smoothstep(.2,8.25,age)*1.26+flakes-.48);
   float glints=pow(hash4(floor(q*72.)),21.);
   rgb*=.74+.19*flakes+.37*glints;
   a=coverage;
 }
 return vec4(clamp(rgb,0.,1.),sat4(a*tint.a));
}
in vec2 vUV;
flat in vec2 vStyle;
in vec4 vColor;
out vec4 fragColor;
void main(){
 vec4 color=material4(vUV,int(vStyle.x+.5),vStyle.y,vColor);
 if(color.a<.00391)discard;
 fragColor=color;
}
