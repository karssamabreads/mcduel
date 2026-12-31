package com.mcduel.client;

import com.google.gson.*;
import com.mcduel.item.DiskMotion;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.io.Reader;
import java.util.*;

/** Reader for the supplied Blockbench 5 free model. Geometry and tracks are baked once per reload. */
final class GxDiskModel {
    private static final float DEG = (float)Math.PI / 180;
    private static final Vector3f ZERO = new Vector3f(), ONE = new Vector3f(1);
    private static final int FOLDED=0, DEPLOY=1, DEPLOYED=2, RETRACT=3, IDLE=4;
    private final Bone root;
    private final boolean dm, hasRetract;
    private final float[] lengths;

    private static Vector3f xyz(JsonArray a) {
        return a == null ? new Vector3f() : new Vector3f(a.get(0).getAsFloat(),a.get(1).getAsFloat(),a.get(2).getAsFloat());
    }
    private static Quaternionf rotation(Vector3f r) {
        return new Quaternionf().rotationZYX(r.z*DEG,r.y*DEG,r.x*DEG);
    }
    private static Map<String,JsonObject> index(JsonArray list, String field) {
        Map<String,JsonObject> map = new HashMap<>();
        for (var value:list) {
            var obj=value.getAsJsonObject();
            map.put(obj.get(field).getAsString(),obj);
        }
        return map;
    }
    GxDiskModel(Reader reader) {
        var doc=JsonParser.parseReader(reader).getAsJsonObject();
        var groups=index(doc.getAsJsonArray("groups"),"uuid");
        var elements=index(doc.getAsJsonArray("elements"),"uuid");
        var clips=index(doc.has("animations")?doc.getAsJsonArray("animations"):new JsonArray(),"name");
        dm=clips.containsKey("展开") && clips.containsKey("收起");
        boolean v6=clips.containsKey("02 展开 · 投影建构");
        hasRetract=v6 || clips.containsKey("retract");
        // Jack Atlas has a rigid shell and no animation array. Red retraces its deploy clip.
        List<String> names=clips.isEmpty()?List.of():dm?List.of("展开","收起"):
                v6?List.of("01 收起状态","02 展开 · 投影建构","03 展开状态","04 收起 · 投影消散"):
                List.of("folded","deploy","deployed",hasRetract?"retract":"deploy","idle");
        lengths=new float[names.size()];
        for (int i=0;i<lengths.length;i++) lengths[i]=clips.get(names.get(i)).get("length").getAsFloat();
        var layers=names.stream().map(name->clips.get(name).getAsJsonObject("animators")).toList();
        var tex=doc.getAsJsonArray("textures").get(0).getAsJsonObject();
        root=new Bone(doc.getAsJsonArray("outliner").get(0).getAsJsonObject(), groups, elements, layers,
                tex.get("uv_width").getAsFloat(),tex.get("uv_height").getAsFloat());
    }

    private record Key(float time,Vector3f value,boolean smooth) {}
    private record Track(Key[] keys) {
        Vector3f sample(float t,Vector3f fallback) {
            if (keys.length==0) return fallback;
            if (t<=keys[0].time) return keys[0].value;
            for (int i=1;i<keys.length;i++) {
                Key a=keys[i-1], b=keys[i];
                if (t>b.time) continue;
                float u=(t-a.time)/(b.time-a.time);
                if (!a.smooth && !b.smooth) return a.value.lerp(b.value,u,new Vector3f());
                var p=keys[Math.max(0,i-2)].value;
                var q=keys[Math.min(keys.length-1,i+1)].value;
                float u2=u*u,u3=u2*u;
                return new Vector3f(a.value).mul(1-2.5f*u2+1.5f*u3).fma(.5f*u+2*u2-1.5f*u3,b.value)
                        .fma(u2-.5f*(u+u3),p).fma(.5f*(u3-u2),q);
            }
            return keys[keys.length-1].value;
        }
    }
    private record Tracks(Track pos,Track rot,Track scale) {
        static Tracks read(JsonObject animator) {
            var channels=new HashMap<String,List<Key>>();
            if (animator!=null && animator.has("keyframes")) for (var item:animator.getAsJsonArray("keyframes")) {
                var key=item.getAsJsonObject();
                var pt=key.getAsJsonArray("data_points").get(0).getAsJsonObject();
                var value=new Vector3f(pt.get("x").getAsFloat(),pt.get("y").getAsFloat(),pt.get("z").getAsFloat());
                channels.computeIfAbsent(key.get("channel").getAsString(),k->new ArrayList<>()).add(
                        new Key(key.get("time").getAsFloat(),value,"catmullrom".equals(key.get("interpolation").getAsString())));
            }
            return new Tracks(track(channels,"position"),track(channels,"rotation"),track(channels,"scale"));
        }
        static Track track(Map<String,List<Key>> channels,String name) {
            return new Track(channels.getOrDefault(name,List.of()).stream().sorted(Comparator.comparingDouble(Key::time)).toArray(Key[]::new));
        }
    }

    // BB mesh points are local, cube corners are absolute. Static items can use other UV sizes.
    private record Vertex(Vector3f point,float u,float v) {}
    private record Face(Vertex[] corners, Vector3f normal) {}
    private static final Map<String,int[]> CUBE=Map.of("north",new int[]{3,2,0,1},"south",new int[]{6,7,5,4},
            "west",new int[]{2,6,4,0},"east",new int[]{7,3,1,5},"up",new int[]{2,3,7,6},"down",new int[]{4,5,1,0});
    static final class StaticLayer {
        private final List<Face> faces=new ArrayList<>();
        StaticLayer(JsonObject doc,int texture) {
            var tex=doc.getAsJsonArray("textures").get(texture).getAsJsonObject();
            float w=tex.get("uv_width").getAsFloat(),h=tex.get("uv_height").getAsFloat();
            // The supplied terminal has eight unrotated top-level groups, with no animation tracks.
            for (var element:doc.getAsJsonArray("elements")) bake(element.getAsJsonObject(),faces,texture,w,h);
        }
        void draw(PoseStack pose,VertexConsumer out,int light,int overlay) {
            drawFaces(faces,pose,out,light,overlay);
        }
        void drawFaded(PoseStack pose,VertexConsumer out,int light,int overlay,float opacity) {
            drawFaces(faces,pose,out,light,overlay,(Math.round(255*opacity)<<24)|0xffffff);
        }
    }
    private static void bake(JsonObject e,List<Face> faces,int texture,float w,float h) {
        var origin=xyz(e.getAsJsonArray("origin"));
        var rot=rotation(xyz(e.getAsJsonArray("rotation")));
        var vertices=e.getAsJsonObject("vertices");
        var points=new HashMap<String,Vector3f>();
        var box=new Vector3f[8];
        if (vertices!=null) {
            for (var entry:vertices.entrySet()) points.put(entry.getKey(),xyz(entry.getValue().getAsJsonArray()).rotate(rot).add(origin));
        } else {
            var lo=xyz(e.getAsJsonArray("from")); var hi=xyz(e.getAsJsonArray("to"));
            for (int i=0;i<8;i++) box[i]=new Vector3f((i&1)==0?lo.x:hi.x,(i&2)==0?lo.y:hi.y,(i&4)==0?lo.z:hi.z)
                    .sub(origin).rotate(rot).add(origin);
        }
        for (var entry:e.getAsJsonObject("faces").entrySet()) {
            var f=entry.getValue().getAsJsonObject();
            if (texture>=0 && f.get("texture").getAsInt()!=texture) continue;
            var corners=new Vertex[4];
            if (vertices!=null) {
                var ids=f.getAsJsonArray("vertices");
                for (int i=0;i<4;i++) {
                    String id=ids.get(Math.min(i,ids.size()-1)).getAsString();
                    var uv=f.getAsJsonObject("uv").getAsJsonArray(id);
                    corners[i]=new Vertex(points.get(id),uv.get(0).getAsFloat()/w,uv.get(1).getAsFloat()/h);
                }
            } else {
                var uv=f.getAsJsonArray("uv");
                var idx=CUBE.get(entry.getKey());
                for (int i=0;i<4;i++) corners[i]=new Vertex(box[idx[i]],uv.get(i==1||i==2?2:0).getAsFloat()/w,
                        uv.get(i<2?1:3).getAsFloat()/h);
            }
            var a=corners[0].point;
            var n=new Vector3f(corners[1].point).sub(a).cross(new Vector3f(corners[2].point).sub(a));
            if (vertices==null) n.negate();
            if (n.lengthSquared()>1e-18f) faces.add(new Face(corners,n.normalize()));
        }
    }
    private static void drawFaces(List<Face> faces,PoseStack stack,VertexConsumer out,int light,int overlay) {
        drawFaces(faces,stack,out,light,overlay,0xffffffff);
    }
    private static void drawFaces(List<Face> faces,PoseStack stack,VertexConsumer out,int light,int overlay,int color) {
        var pose=stack.last();
        var pt=new Vector3f(); var n=new Vector3f();
        for (Face f:faces) {
            pose.normal().transform(f.normal,n).normalize();
            for (Vertex v:f.corners) {
                pose.pose().transformPosition(v.point,pt);
                out.addVertex(pt.x,pt.y,pt.z,color,v.u,v.v,overlay,light,n.x,n.y,n.z);
            }
        }
    }
    private record Frame(int clip,float seconds,float idle) {}
    private static final class Bone {
        final Vector3f pivot,base;
        final Tracks[] tracks;
        final List<Bone> children=new ArrayList<>();
        final List<Face> faces=new ArrayList<>();
        Bone(JsonObject node,Map<String,JsonObject> groups,Map<String,JsonObject> elements,List<JsonObject> layers,float w,float h) {
            String id=node.get("uuid").getAsString();
            var group=groups.get(id);
            pivot=xyz(group.getAsJsonArray("origin")); base=xyz(group.getAsJsonArray("rotation"));
            tracks=layers.stream().map(layer->Tracks.read(layer.getAsJsonObject(id))).toArray(Tracks[]::new);
            for (var child:node.getAsJsonArray("children")) {
                if (child.isJsonObject()) children.add(new Bone(child.getAsJsonObject(),groups,elements,layers,w,h));
                else bake(elements.get(child.getAsString()),faces,-1,w,h);
            }
        }
        void draw(Frame frame,PoseStack stack,VertexConsumer out,int light,int overlay) {
            // Only the source animation may change the proportions of a part.
            var tr=tracks.length==0?null:tracks[frame.clip];
            var p=tr==null?ZERO:tr.pos.sample(frame.seconds,ZERO);
            var r=tr==null?base:new Vector3f(base).add(tr.rot.sample(frame.seconds,ZERO));
            var s=tr==null?ONE:new Vector3f(tr.scale.sample(frame.seconds,ONE));
            // A zero scale hides the V6 projector, scan lines or individual strips.
            // Skip the entire subtree instead of producing a singular normal matrix.
            if (s.x==0 || s.y==0 || s.z==0) return;
            if (frame.clip==DEPLOYED && tracks.length>IDLE) {
                r.add(tracks[IDLE].rot.sample(frame.idle,ZERO));
                s.mul(tracks[IDLE].scale.sample(frame.idle,ONE));
            }
            stack.pushPose();
            stack.translate(pivot.x+p.x,pivot.y+p.y,pivot.z+p.z);
            stack.mulPose(rotation(r));
            stack.scale(s.x,s.y,s.z);
            stack.translate(-pivot.x,-pivot.y,-pivot.z);
            drawFaces(faces,stack,out,light,overlay);
            for (Bone child:children) child.draw(frame,stack,out,light,overlay);
            stack.popPose();
        }
    }
    void render(DiskMotion motion,long now,float partial,PoseStack pose,VertexConsumer out,int light,int overlay) {
        if (lengths.length==0) {
            root.draw(new Frame(0,0,0),pose,out,light,overlay);
            return;
        }
        float progress=motion.deployment(now,partial);
        if (dm) {
            int track=motion.opening()?0:1;
            float t=lengths[track]*(motion.opening()?progress:1-progress);
            root.draw(new Frame(track,t,0),pose,out,light,overlay);
            return;
        }
        // Play each model's whole clip in the same time window. Red has no separate retract.
        boolean retract=!motion.opening() && hasRetract;
        int clip=progress<=0?FOLDED:progress>=1?DEPLOYED:retract?RETRACT:DEPLOY;
        float seconds=switch (clip) {
            case DEPLOY -> lengths[DEPLOY]*progress;
            case RETRACT -> lengths[RETRACT]*(1-progress);
            default -> 0;
        };
        float idle=((now-motion.end())%60+partial)/20f;
        root.draw(new Frame(clip,seconds,idle),pose,out,light,overlay);
    }
}
