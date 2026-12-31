package com.mcduel.client;

import java.util.List;
import java.util.function.IntFunction;
import static com.mcduel.client.BoosterCarousel.State.*;

public final class BoosterCarouselCheck {
    private static void expect(boolean ok,String label) { if (!ok) throw new AssertionError(label); }
    public static void verify() {
        var cycle=new BoosterCarousel();
        var ids=List.of(12,34,56);
        IntFunction<BoosterCarousel.State> ready=id->READY;
        expect(cycle.sample(List.of(),0,ready).card()==0,"空库未显示占位");
        expect(cycle.sample(List.of(8),0,ready).next()==0,"单卡不应渐变");
        expect(cycle.sample(ids,0,ready).card()==12,"首张卡号");
        float last=0;
        for (int time=2300;time<3000;time+=10) {
            var frame=cycle.sample(ids,time,ready);
            expect(frame.card()==12 && frame.next()==34 && frame.blend()>=last && frame.blend()<=1,"渐变不连续");
            if (time==2650) expect(frame.blend()==.5f,"渐变中点");
            last=frame.blend();
        }
        expect(cycle.sample(ids,3000,ready).card()==34 && cycle.sample(ids,6000,ready).card()==56 &&
                cycle.sample(ids,9000,ready).card()==12,"轮换未覆盖全库或没有循环");
        expect(cycle.sample(ids,12000,id->id==34?LOADING:READY).card()==12,"下一张尚未加载时应保持旧图");
        cycle.sample(ids,12001,id->id==34?MISSING:READY);
        expect(cycle.sample(ids,12060,ready).next()==56,"未跳过缺失图片");
        expect(cycle.sample(List.of(77),12100,ready).card()==77,"换库后展示了旧卡");
        System.out.println("通过：全卡池展示窗循环、渐变、缺图、空库和换库");
    }
}
