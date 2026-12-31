#version 150
// AutoMods effect player: field layers (same pattern functions as the web preview and the Fabric 26.4 runtime)
in vec3 Position;
in vec2 UV0;
in vec4 Color;
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
out vec2 vUV;
flat out vec2 vStyle;
out vec4 vColor;
void main(){
 gl_Position=ProjMat*ModelViewMat*vec4(Position,1.);
 int index=int(UV0.x+.5);
 int face=index%4;
 vUV=vec2(face==1||face==2?1.:-1.,face>=2?1.:-1.);
 vStyle=vec2(float(index/4),UV0.y);
 vColor=Color;
}
