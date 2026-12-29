package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure policy for a nearby follower whose ordinary pursuit is obstructed by other
 * observed pursuers. Snapshot positions are evidence, not a claim of collision-free
 * movement. The caller collects only bounded, fresh, same-target ordinary zombies,
 * excludes the querying actor, and still validates loaded terrain, identity and the
 * actual path at the natural Vanilla navigation request.
 */
public final class CrowdPolicy {
    private CrowdPolicy() {}
    public static final int MAX_OBSERVATIONS=64;
    public static final double MAX_CLOSE_DISTANCE=4.5, MAX_VERTICAL_DELTA=0.75;
    public static final double MAX_ROUTE_LENGTH=10.0, MAX_EXTRA_LENGTH=5.0;
    private static final double FORWARD_WINDOW=1.6, CORRIDOR_HALF_WIDTH=0.75;
    private static final double ALLY_CLEARANCE=0.80, ARRIVAL_RADIUS=1.0;
    public static final double OCCUPANCY_RADIUS=5.0;
    private static final double EPS=1e-9, WORLD_LIMIT=30_000_128.0;
    // Keep an attainable short arrival ring for a blocked nearby follower instead of
    // sending it back around the larger far-pursuit ring. Diagonal positions stay 2+2.
    private static final int[] DX={2,2,0,-2,-2,-2,0,2};
    private static final int[] DZ={0,2,2,2,0,-2,-2,-2};

    public record Point(double x,double z) {}

    public static int offsetX(int sector) {
        checkSector(sector);
        return DX[sector];
    }
    public static int offsetZ(int sector) {
        checkSector(sector);
        return DZ[sector];
    }
    private static void checkSector(int sector) {
        if(sector<0||sector>=TacticalDecision.SECTORS)throw new IllegalArgumentException("Invalid close sector");
    }

    public static final class Assessment {
        private final boolean eligible;
        private final double actorX,actorZ,playerX,playerZ,attackReach,clearance;
        private final int blockers;
        private final int[] sectorLoads,arrivalLoads;
        private final List<Point> others;

        private Assessment(boolean eligible,double actorX,double actorZ,double playerX,double playerZ,
                           double attackReach,int blockers,int[] sectorLoads,int[] arrivalLoads,List<Point> others) {
            this.eligible=eligible;
            this.actorX=actorX;this.actorZ=actorZ;this.playerX=playerX;this.playerZ=playerZ;
            this.attackReach=attackReach;
            this.clearance=Math.max(1.50,attackReach+0.10);
            this.blockers=blockers;
            this.sectorLoads=sectorLoads;this.arrivalLoads=arrivalLoads;
            this.others=others;
        }

        public boolean eligible(){return eligible;}
        public int forwardBlockers(){return blockers;}
        public int observations(){return others.size();}
        public int[] sectorLoads(){return sectorLoads.clone();}
        public int[] arrivalLoads(){return arrivalLoads.clone();}
        public double clearance(){return clearance;}
        int sectorLoad(int sector){return sectorLoads[sector];}
        int arrivalLoad(int sector){return arrivalLoads[sector];}
        boolean samePositions(double ax,double az,double px,double pz) {
            return eligible && coordinate(ax)&&coordinate(az)&&coordinate(px)&&coordinate(pz) &&
                    Math.abs(ax-actorX)<1e-6 && Math.abs(az-actorZ)<1e-6 &&
                    Math.abs(px-playerX)<1e-6 && Math.abs(pz-playerZ)<1e-6;
        }
        boolean sameActorAndCenter(double ax,double az,double cx,double cz) {
            return eligible && coordinate(ax)&&coordinate(az)&&coordinate(cx)&&coordinate(cz) &&
                    Math.abs(ax-actorX)<1e-6 && Math.abs(az-actorZ)<1e-6 &&
                    cx==Math.floor(playerX)+0.5 && cz==Math.floor(playerZ)+0.5;
        }
        boolean approachClearsPlayer(int sector) {
            // A nearby walker may need a curved L route to a legal side even when
            // the straight chord would cut across the player's keep-out circle.
            // Test the same two local cardinal branch shapes the path assembler
            // considers, starting at the fractional actual position and the first
            // adjacent cell, not a possibly inward move to the actor cell center.
            return possibleBranch(sector,true,false)||possibleBranch(sector,false,false)||
                    possibleBranch(sector,true,true)||possibleBranch(sector,false,true);
        }

        Cell awayStep(Cell start) {
            double dx=actorX-playerX,dz=actorZ-playerZ;
            if(Math.abs(dx)>=Math.abs(dz))return new Cell(start.x()+(dx>=0?1:-1),start.y(),start.z());
            return new Cell(start.x(),start.y(),start.z()+(dz>=0?1:-1));
        }

        private boolean possibleBranch(int sector,boolean xFirst,boolean outwardStep) {
            int x=(int)Math.floor(actorX),z=(int)Math.floor(actorZ);
            int wx=(int)Math.floor(playerX)+offsetX(sector),wz=(int)Math.floor(playerZ)+offsetZ(sector);
            if(x==wx&&z==wz)return false;
            double px=actorX,pz=actorZ;
            if(outwardStep){
                Cell away=awayStep(new Cell(x,0,z));
                x=away.x();z=away.z();
                double nx=x+0.5,nz=z+0.5;
                if(!clearBeforeArrival(this,px,pz,nx,nz))return false;
                px=nx;pz=nz;
            }
            while(x!=wx||z!=wz) {
                if(x!=wx&&(xFirst||z==wz))x+=Integer.signum(wx-x);
                else z+=Integer.signum(wz-z);
                double nx=x+0.5,nz=z+0.5;
                if(!clearBeforeArrival(this,px,pz,nx,nz))return false;
                px=nx;pz=nz;
            }
            return true;
        }
    }

    private static boolean coordinate(double v){return Double.isFinite(v)&&Math.abs(v)<=WORLD_LIMIT;}

    /**
     * Actual measured presence near the player. This classification deliberately
     * has no querying-actor distance/attack gate and can guide an approaching far
     * horde. -1 means no directional occupancy (outside the bounded ring or center
     * too close for a meaningful bearing). It does not claim an available path.
     */
    public static int occupiedSector(Point point,double playerX,double playerZ) {
        if(point==null||!coordinate(point.x)||!coordinate(point.z)||
                !coordinate(playerX)||!coordinate(playerZ))return TacticalDecision.DIRECT;
        double x=point.x-playerX,z=point.z-playerZ;
        double distance=Math.hypot(x,z);
        if(distance<=0.15||distance>OCCUPANCY_RADIUS)return TacticalDecision.DIRECT;
        double bearing=Math.atan2(z,x)/(Math.PI/4);
        int rounded=(int)Math.copySign(Math.floor(Math.abs(bearing)+0.5),bearing);
        return Math.floorMod(rounded,TacticalDecision.SECTORS);
    }

    /**
     * Actual attack distance/range squared are provided by the Vanilla goal. Do not
     * equate a 2–3 block pursuit radius with melee capability. One nearby ally must be
     * genuinely ahead along the target corridor, closer to the target, and positioned
     * to impede forward progress. Neighbors beside or behind alone never trigger it.
     */
    public static Assessment assess(double actorX,double actorZ,double playerX,double playerZ,
                                    double attackDistanceSq,double attackReachSq,List<Point> positions) {
        return assess(actorX,actorZ,playerX,playerZ,attackDistanceSq,attackReachSq,0,positions);
    }

    /** Resolved same-plane actor, optionally a safely supported low-airborne target.
     * Actual Vanilla squared attack distance remains authoritative. Using the reduced
     * horizontal contact radius only makes the predicted ally-check tail longer. */
    public static Assessment assess(double actorX,double actorZ,double playerX,double playerZ,
                                    double attackDistanceSq,double attackReachSq,double verticalDelta,List<Point> positions) {
        int[] directional=new int[TacticalDecision.SECTORS], arrival=new int[TacticalDecision.SECTORS];
        if(!coordinate(actorX)||!coordinate(actorZ)||!coordinate(playerX)||!coordinate(playerZ)||
                !Double.isFinite(attackDistanceSq)||attackDistanceSq<0||
                !Double.isFinite(attackReachSq)||attackReachSq<=0||attackReachSq>9||
                !Double.isFinite(verticalDelta)||Math.abs(verticalDelta)>MAX_VERTICAL_DELTA||
                positions==null||positions.size()>MAX_OBSERVATIONS)
            return new Assessment(false,0,0,0,0,0,0,directional,arrival,List.of());

        double dx=playerX-actorX,dz=playerZ-actorZ,distance=Math.hypot(dx,dz);
        double reach=Math.sqrt(Math.max(0,attackReachSq-verticalDelta*verticalDelta));
        if(attackDistanceSq<=attackReachSq+EPS||distance<=0.25||distance>MAX_CLOSE_DISTANCE)
            return new Assessment(false,actorX,actorZ,playerX,playerZ,reach,0,directional,arrival,List.of());

        double fx=dx/distance,fz=dz/distance;
        double cx=Math.floor(playerX)+0.5,cz=Math.floor(playerZ)+0.5;
        int blockers=0;
        var valid=new ArrayList<Point>(positions.size());
        for(Point p:positions) {
            if(p==null||!coordinate(p.x)||!coordinate(p.z))
                return new Assessment(false,0,0,0,0,0,0,new int[TacticalDecision.SECTORS],
                        new int[TacticalDecision.SECTORS],List.of());
            valid.add(p);
            double ax=p.x-actorX,az=p.z-actorZ,rx=p.x-playerX,rz=p.z-playerZ;
            double forward=ax*fx+az*fz,lateral=Math.abs(ax*fz-az*fx);
            double targetDistance=Math.hypot(rx,rz);
            if(forward>0.10 && forward<=Math.min(FORWARD_WINDOW,distance-0.10) &&
                    lateral<=CORRIDOR_HALF_WIDTH && targetDistance<distance-0.10) blockers++;
            int actual=occupiedSector(p,playerX,playerZ);
            if(actual>=0)directional[actual]++;
            for(int i=0;i<TacticalDecision.SECTORS;i++) {
                double wx=p.x-cx-DX[i],wz=p.z-cz-DZ[i];
                if(wx*wx+wz*wz<=ARRIVAL_RADIUS*ARRIVAL_RADIUS)arrival[i]++;
            }
        }
        return new Assessment(blockers>0,actorX,actorZ,playerX,playerZ,reach,blockers,directional,arrival,List.copyOf(valid));
    }

    /** Additional distance is bounded, but a demonstrably obstructed direct route may need
     * more of its short path length devoted to getting to a free flank. Still compare
     * against both Vanilla's actual path and direct geometry at the assembly boundary. */
    public static boolean acceptableDetour(double directDistance,double tripDistance) {
        return Double.isFinite(directDistance)&&directDistance>0&&Double.isFinite(tripDistance)&&tripDistance>=0&&
                tripDistance<=MAX_ROUTE_LENGTH+EPS&&tripDistance<=directDistance+MAX_EXTRA_LENGTH+EPS;
    }

    /**
     * Outside the keep-out circle a segment may not enter it. If the actor is already
     * slightly inside (but tested outside true actual attack range), permit only a
     * monotonically outward escape. Same rule allows exiting a physically crowded
     * overlapping start without allowing a path to move deeper through another ally.
     */
    static boolean avoidsOrEscapes(double ax,double az,double bx,double bz,double px,double pz,double radius) {
        if(!coordinate(ax)||!coordinate(az)||!coordinate(bx)||!coordinate(bz)||
                !coordinate(px)||!coordinate(pz)||!Double.isFinite(radius)||radius<=0)return false;
        double dx=bx-ax,dz=bz-az,x=ax-px,z=az-pz;
        double len=dx*dx+dz*dz,start=x*x+z*z,r2=radius*radius;
        if(start<r2-EPS)return x*dx+z*dz>=-EPS;
        double t=len==0?0:Math.max(0,Math.min(1,-(x*dx+z*dz)/len));
        x+=t*dx;z+=t*dz;
        return x*x+z*z>=r2-EPS;
    }

    /**
     * Crowd evidence guard over a proposed exact actor-cell → arrival → melee tail.
     * Check every segment before arrival against the player's keep-out radius and
     * other recent observed allies; do not walk through a sampled obstruction.
     * After arrival, only a deliberate melee tail may approach the player's circle.
     * On that tail stop ally checks at the first melee-radius contact: Vanilla
     * remains responsible for actual collision, movement and attack from there.
     */
    static boolean clearRoute(Assessment crowd,List<Cell> route,int waypointIndex) {
        if(crowd==null||!crowd.eligible||route==null||route.size()<3||route.size()>12||
                waypointIndex<1||waypointIndex>=route.size()-1)return false;
        Cell start=route.get(0);
        if(start==null||start.x()!=(int)Math.floor(crowd.actorX)||start.z()!=(int)Math.floor(crowd.actorZ))return false;
        for(int i=1;i<route.size();i++){
            Cell a=route.get(i-1),b=route.get(i);
            if(a==null||b==null||a.y()!=b.y()||
                    Math.abs((long)a.x()-b.x())+Math.abs((long)a.z()-b.z())!=1)return false;
            for(int j=0;j<i;j++)if(b.equals(route.get(j)))return false;
        }
        // The returned Path starts at index 1. Check actual fractional pose directly
        // to the first adjacent cell center, while the complete terrain route still
        // includes the actor start cell. Do not silently force an inward first step.
        double x=crowd.actorX,z=crowd.actorZ;
        for(int i=1;i<route.size();i++) {
            Cell c=route.get(i);
            if(c==null)return false;
            double nextX=c.x()+0.5,nextZ=c.z()+0.5;
            if(i<=waypointIndex) {
                if(!clearBeforeArrival(crowd,x,z,nextX,nextZ))return false;
            } else {
                double t=firstContact(x,z,nextX,nextZ,crowd.playerX,crowd.playerZ,crowd.attackReach);
                double untilX=x+(nextX-x)*t,untilZ=z+(nextZ-z)*t;
                for(Point other:crowd.others)
                    if(!avoidsOrEscapes(x,z,untilX,untilZ,other.x,other.z,ALLY_CLEARANCE))return false;
                if(t<1.0-EPS)return true; // path already enters true melee envelope
            }
            x=nextX;z=nextZ;
        }
        return true;
    }

    private static boolean clearBeforeArrival(Assessment crowd,double x,double z,double nextX,double nextZ) {
        if(!avoidsOrEscapes(x,z,nextX,nextZ,crowd.playerX,crowd.playerZ,crowd.clearance))return false;
        for(Point other:crowd.others)
            if(!avoidsOrEscapes(x,z,nextX,nextZ,other.x,other.z,ALLY_CLEARANCE))return false;
        return true;
    }

    /** First entry time into the circle, or 1 if there is no entry in this segment. */
    private static double firstContact(double ax,double az,double bx,double bz,double px,double pz,double radius) {
        double sx=ax-px,sz=az-pz,dx=bx-ax,dz=bz-az;
        double c=sx*sx+sz*sz-radius*radius;
        if(c<=0)return 0;
        double a=dx*dx+dz*dz,b=2*(sx*dx+sz*dz),disc=b*b-4*a*c;
        if(a<=EPS||disc<0)return 1;
        double t=(-b-Math.sqrt(disc))/(2*a);
        return t>=0&&t<1?t:1;
    }
}
