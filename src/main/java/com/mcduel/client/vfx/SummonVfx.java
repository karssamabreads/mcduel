package com.mcduel.client.vfx;

import com.mcduel.world.Board;

/** The table and both seats share one timeline and one list of public cards. */
public interface SummonVfx {
    double DURATION=3, CENTER_Y=3.6;
    Board.Event event();
    long start();
    double yaw();
    String title();
    String key();
    int tint();
    double backgroundDepth();
    default double duration() { return DURATION; }
    default double time() { return (System.nanoTime()-start())*1e-9; }
    default double screenY(double y,double depth) { return y; }
    default double zoom(double t) { return 1; }
    default double cameraY(double t) { return 0; }
    default boolean showingResult(double t) { return t>=2.06; }
    interface CardSink {
        void draw(int code,double x,double y,double depth,double height,double roll,double landing);
    }
    interface SparkSink {
        void draw(double x,double y,double size,int color);
    }
    void cards(double t,CardSink sink);
    default void screenCards(double t,CardSink sink) { cards(t,sink); }
    void sparks(double t,SparkSink sink);
    static double ease(double a,double b,double t) {
        double f=Math.clamp((t-a)/(b-a),0,1);
        return f*f*(3-2*f);
    }
}
