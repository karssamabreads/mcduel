"""Run server disk logic with two lightweight fake players and a deterministic tick clock."""
from pathlib import Path
import subprocess

root = Path('src/main/java/com/mcduel')
world = (root/'world/WorldDuels.java').read_text()

def logic(name):
    return '\n'.join(line for line in (root/name).read_text().splitlines()
                     if not line.startswith(('package ', 'import ')))

def section(a,b):
    i = world.index(a)
    return world[i:world.index(b,i)]

script = logic('item/DiskMotion.java') + '''
class Component { static String literal(String s) { return s; } }
class TestWorld {
    static long tick = 100;
    static class ItemStack {
        static final ItemStack EMPTY=new ItemStack();
        boolean isEmpty() {return this==EMPTY;}
        boolean rigid;
        DiskMotion data = DiskMotion.FOLDED;
        Object getItem() { return new DuelDiskItem(); }
    }
    static class ServerPlayer {
        ItemStack off,curio;
        boolean busy, spectator;
        ServerPlayer level() {return this;}
        long getGameTime() {return tick;}
        boolean hasLineOfSight(ServerPlayer p) {return true;}
        boolean isAlive() {return true;}
        boolean isSpectator() {return spectator;}
        void displayClientMessage(String s, boolean bar) {}
        ItemStack getOffhandItem() {return off;}
    }
    static class DuelDiskItem {
        static ItemStack equipped(ServerPlayer p) {return p.off!=null?p.off:p.curio!=null?p.curio:ItemStack.EMPTY;}
        static boolean worn(ServerPlayer p) {return !equipped(p).isEmpty();}
        static boolean liftOnly(ItemStack s) {return s.rigid;}
        static DiskMotion visual(ItemStack s) {return s.data;}
        static void show(ItemStack s, DiskMotion d) {s.data=d;}
    }
    static boolean busy(ServerPlayer p) {return p.busy;}
    static int tell(ServerPlayer p,String s) {return 0;}
    static boolean eligible(ServerPlayer a,ServerPlayer b) {return a!=b;}
''' + logic('world/WornDisks.java').replace('final class WornDisks', 'static final class WornDisks') + '\n' + section('    private static int toggleDisk(', '        if (CardStore.poolSize()') + '''
        return 1;
    }
    static int acceptDisk(ServerPlayer a, ServerPlayer p) {
''' + section('        if (!DuelDiskItem.worn(p)) return tell(p,"请先佩戴决斗盘，接受后', '        if (a.position()') + section('        if (!WornDisks.motion(p).opening())', '        matches.add(new Match') + '''
        return 1;
    }
    static void check(boolean flag) {if (!flag) throw new AssertionError("tick="+tick);}
    static void run() {
        check(DiskMotion.DURATION==30);
        DiskMotion deploy=DiskMotion.FOLDED.aim(true,100), fold=deploy.aim(false,130);
        check(!deploy.ready(129) && deploy.ready(130) && fold.end()==160);
        for(int i=0;i<=30;i++) {
            float phase=Math.clamp((i-5)/25f,0f,1f);
            check(deploy.deployment(100+i,0)==phase && fold.deployment(160-i,0)==phase);
            check(deploy.lift(100+i,0)==fold.lift(160-i,0));
        }
        check(deploy.deployment(129,.5f)>.97f && deploy.deployment(129,.5f)<1);
        check(fold.deployment(130,.5f)==deploy.deployment(129,.5f));
        ServerPlayer a=new ServerPlayer(), b=new ServerPlayer();
        check(toggleDisk(a)==0 && invite(a,b)==0);
        a.off=new ItemStack(); b.off=new ItemStack();
        check(invite(a,b)==0 && toggleDisk(a)==1);
        for(int i=0;i<DiskMotion.DURATION;i++,tick++) {
            WornDisks.tick(a);
            check(invite(a,b)==0 && toggleDisk(a)==0 && a.off.data.frame(tick)==i);
        }
        check(invite(a,b)==1 && b.off.data==DiskMotion.FOLDED);
        b.off=null; check(invite(a,b)==0 && acceptDisk(a,b)==0);
        b.off=new ItemStack(); check(acceptDisk(a,b)==1 && b.off.data.opening());
        for(int i=0;i<DiskMotion.DURATION;i++,tick++) check(!WornDisks.ready(b) && b.off.data.frame(tick)==i);
        check(WornDisks.ready(a) && WornDisks.ready(b));
        check(acceptDisk(a,b)==1 && WornDisks.ready(b));
        b.busy=true; check(toggleDisk(b)==0); b.busy=false;
        check(toggleDisk(b)==1 && !WornDisks.ready(b));
        tick+=9; check(b.off.data.frame(tick)==DiskMotion.DURATION-9 && acceptDisk(a,b)==1 && b.off.data.frame(tick)==DiskMotion.DURATION-9);
        tick+=9; check(WornDisks.ready(b));
        check(toggleDisk(a)==1 && invite(a,b)==0 && acceptDisk(a,b)==0);
        for(int i=0;i<=DiskMotion.DURATION;i++,tick++) {WornDisks.tick(a); check(!WornDisks.ready(a) && a.off.data.frame(tick)==DiskMotion.DURATION-i);}
        ItemStack original=b.off;
        b.off=new ItemStack(); b.off.data=original.data;
        check(!WornDisks.ready(b)); WornDisks.tick(b);
        check(original.data==DiskMotion.FOLDED && b.off.data==DiskMotion.FOLDED);
        WornDisks.reset();
        a.off=b.off=null; a.curio=new ItemStack(); b.curio=new ItemStack();
        check(toggleDisk(a)==1 && a.curio.data.lift(tick,0)==0);
        tick+=DiskMotion.LIFT; check(a.curio.data.lift(tick,0)==1 && !WornDisks.ready(a));
        tick+=DiskMotion.CLIP; check(invite(a,b)==1 && acceptDisk(a,b)==1);
        tick+=DiskMotion.DURATION; check(WornDisks.ready(b));
        a.off=new ItemStack(); WornDisks.tick(a);
        check(a.curio.data==DiskMotion.FOLDED && !WornDisks.ready(a));
        b.curio=null; check(!WornDisks.ready(b)); WornDisks.reset();
        // Fixed blade: the server and both views stop at the end of the lift.
        a.off=new ItemStack(); a.off.rigid=true; b.curio=new ItemStack(); b.curio.rigid=true;
        check(toggleDisk(a)==1 && a.off.data.end()==tick+5);
        for(int i=0;i<5;i++,tick++) {
            check(!WornDisks.ready(a) && a.off.data.frame(tick)==i);
            check(a.off.data.deployment(tick,.5f)==0 && a.off.data.lift(tick,.5f)>0);
        }
        check(a.off.data.lift(tick,0)==1 && invite(a,b)==1 && acceptDisk(a,b)==1);
        check(b.curio.data.end()==tick+5 && b.curio.data.liftOnly());
        tick+=5; check(WornDisks.ready(b) && toggleDisk(a)==1 && toggleDisk(b)==1);
        for(int i=0;i<5;i++,tick++) {
            check(a.off.data.frame(tick)==5-i && !WornDisks.ready(a));
            check(b.curio.data.deployment(tick,0)==0 && b.curio.data.lift(tick,.5f)<1);
        }
        WornDisks.tick(a); WornDisks.tick(b);
        check(a.off.data==DiskMotion.FOLDED && b.curio.data==DiskMotion.FOLDED);
        a.off=new ItemStack(); check(toggleDisk(a)==1 && a.off.data.end()==tick+30);
        WornDisks.reset();
    }
}
boolean ok=false;
try { TestWorld.run(); ok=true; } catch (Throwable t) {t.printStackTrace();}
/exit ok?0:1
'''
subprocess.run(['jshell','--execution','local','-s','-'],input=script,text=True,check=True)
print('通过：副手和饰品栏、邀战拦截、接受后自动举起、反向收起、换盘重置、固定盘面只抬手和放手各 5 刻、其他款各 30 刻。')
