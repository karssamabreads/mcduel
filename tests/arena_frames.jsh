// After world_bridge_test.py, run with the built mod and Minecraft 1.21.1 client dependencies.
import java.nio.file.*;
import java.io.*;
import java.util.*;
import com.mcduel.world.Board;
import com.mcduel.world.ArenaFit;
import com.mcduel.client.FrameClient;
import com.mojang.blaze3d.platform.NativeImage;

void check(boolean ok) { if (!ok) throw new AssertionError(); }
void testFrame() throws Exception {
    var path=Path.of("build/review");
    var compose=FrameClient.class.getDeclaredMethod("compose",byte[].class,byte[].class);
    compose.setAccessible(true);
    var client=new FrameClient();
    try {
        for(String name:List.of("open-0.png","open-1.png","seat0-C1.png","seat1-C2.png")) {
            byte[] data=Files.readAllBytes(path.resolve(name));
            check(data.length>65536);
            try(var image=(NativeImage)compose.invoke(client,data,data)) {
                check(image.getWidth()==1280 && image.getHeight()==720);
                System.out.println(name+" decoded: "+data.length+" bytes");
            }
        }
        byte[] base=Files.readAllBytes(path.resolve("seat0-C1.png"));
        byte[] delta=Files.readAllBytes(path.resolve("hover.mcd"));
        try(var actual=(NativeImage)compose.invoke(client,base,delta);var expected=NativeImage.read(Files.newInputStream(path.resolve("hover.png")))) {
            check(Arrays.equals(actual.getPixelsRGBA(),expected.getPixelsRGBA()));
        }
        System.out.println("PASS: hover patch generated pixel-identical image");
    } finally { client.reset(null); }
}
void testFit() throws Exception {
    var ctor=ArenaFit.class.getDeclaredConstructor(double.class,double.class,double.class);
    var contact=ArenaFit.class.getDeclaredMethod("contact",double.class,double.class);
    var obstacle=ArenaFit.class.getDeclaredMethod("obstacle",double.class,double.class);
    var scale=ArenaFit.class.getDeclaredMethod("scale");
    for(var method:List.<java.lang.reflect.AccessibleObject>of(ctor,contact,obstacle,scale)) method.setAccessible(true);
    double prev=0;
    for(int distance:new int[]{6,8,12,16,24}) {
        var fit=ctor.newInstance((double)distance,0.,1.);
        double size=(double)scale.invoke(fit);
        check(size>prev && size*ArenaFit.HALF_LENGTH<=distance/2.-.679);
        prev=size;
        System.out.println(distance+" blocks: "+size+"x");
    }
    var wall=ctor.newInstance(16.,0.,1.);
    obstacle.invoke(wall,contact.invoke(wall,4.5,0.),0.);
    check((double)scale.invoke(wall)*ArenaFit.HALF_WIDTH<4 && (double)scale.invoke(wall)>1);
    var diagonal=ctor.newInstance(16.,Math.sqrt(.5),Math.sqrt(.5));
    obstacle.invoke(diagonal,contact.invoke(diagonal,5.5,5.5),0.);
    check((double)scale.invoke(diagonal)*ArenaFit.HALF_LENGTH<Math.sqrt(50));
    obstacle.invoke(diagonal,contact.invoke(diagonal,.5,.5),2.);
    check((double)scale.invoke(diagonal)<1.2);
    var state=Board.JSON.fromJson("{\"piles\":[{\"deck\":30,\"extra\":12,\"grave\":7,\"graveTop\":38120068},{\"deck\":35,\"extra\":15,\"grave\":2,\"graveTop\":6853254}]}",Board.State.class);
    var board=new Board("world",0,0,0,0,1,1.8,"A","B",state.resting());
    var copy=Board.JSON.fromJson(new String(board.bytes()),Board.class);
    check(copy.scale()==1.8 && copy.state().piles()[1].deck()==35 && copy.state().piles()[0].grave()==7 && copy.state().piles()[0].extra()==12);
    check(copy.state().piles()[0].graveTop()==38120068 && copy.state().piles()[1].graveTop()==6853254);
    check(new Board.Piles(30,12,0,38120068).graveTop()==0);
    check(Board.JSON.fromJson("{\"grave\":1}",Board.Piles.class).graveTop()==0);
    System.out.println("PASS: spacing, wall, diagonal, ceiling, grave tops and spectator snapshot");
}
boolean passed=false;
try { testFit(); testFrame(); passed=true; } catch(Throwable t) { t.printStackTrace(); }
/exit passed?0:1
