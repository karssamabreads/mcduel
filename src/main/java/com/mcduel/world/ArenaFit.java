package com.mcduel.world;

/** Dimensions in local table units. One upright slot is one unit long. */
public final class ArenaFit {
    public static final double HALF_WIDTH=3.72, HALF_LENGTH=2.90;
    public static final double RADIUS=Math.hypot(HALF_WIDTH,HALF_LENGTH);
    public static final double COLUMN=1.06, ROW=1.12;
    static final double MIN_SCALE=.70;
    private static final double CLEARANCE=1.68;
    private final double dx,dz,extentX,extentZ,projection;
    private double limit;

    ArenaFit(double distance,double dx,double dz) {
        this.dx=dx; this.dz=dz;
        // Leave space for the feet of both participants, even at minimum distance.
        limit=Math.min(3.8,(distance*.5-.68)/HALF_LENGTH);
        extentX=HALF_WIDTH*Math.abs(dz)+HALF_LENGTH*Math.abs(dx);
        extentZ=HALF_WIDTH*Math.abs(dx)+HALF_LENGTH*Math.abs(dz);
        projection=.5*(Math.abs(dx)+Math.abs(dz));
    }
    void neighbour(double distance,double otherScale) {
        limit=Math.min(limit,(distance-.3)/RADIUS-otherScale);
    }
    double scale() { return Math.floor(limit*100)/100; }
    int radius() { return (int)Math.ceil(limit*RADIUS+1); }
    double height() { return limit*CLEARANCE; }

    // Smallest scale intersecting this unit block column. Test both table axes
    // and both world axes so diagonal tables don't clip walls at their corners.
    double contact(double x,double z) {
        return Math.max(Math.max((Math.abs(x)-.5)/extentX,(Math.abs(z)-.5)/extentZ),
                Math.max((Math.abs(x*dz-z*dx)-projection)/HALF_WIDTH,
                         (Math.abs(x*dx+z*dz)-projection)/HALF_LENGTH));
    }
    void obstacle(double contact,double bottom) {
        // Fit either beside this obstruction or underneath it.
        limit=Math.min(limit,Math.max(contact-.018,(bottom-.03)/CLEARANCE));
    }
}
