package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import com.mentality.tacticalflow.performance.TerrainSnapshot;
import net.minecraft.util.math.BlockPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Geometry-only gate for the actual Vanilla target cell; never synthesizes/project a target. */
final class TacticalTarget {
    static final double MAX_LOW_AIRBORNE=0.75, MAX_VERTICAL_SPEED=0.5, MAX_FALL_DISTANCE=1.0;
    private static final double GROUND_EPS=0.0001, WORLD_LIMIT=30_000_128.0;
    private TacticalTarget() {}
    enum State { GROUNDED, LOW_AIRBORNE, PARTIAL_Y, AIRBORNE, MEDIUM_OR_POSE, ENDPOINT }
    record Assessment(State state, BlockPos endpoint, List<Cell> footprint) {
        boolean supported(){return state==State.GROUNDED||state==State.LOW_AIRBORNE;}
        boolean airborne(){return state==State.LOW_AIRBORNE;}
    }
    private static Assessment reject(State state){return new Assessment(state,null,List.of());}

    /**
     * `ordinaryDry` includes entity mode/medium safety. `normalAirShape` additionally
     * requires ordinary standing player shape, no external flight/levitation. Every
     * touched footprint column must subsequently pass the runtime floor/air check.
     * The resolved endpoint must be the singleton actually selected by Vanilla, on
     * the grounded actor's stance plane and at the current player's exact X/Z tile.
     */
    static Assessment assess(BlockPos actor,BlockPos player,Set<BlockPos> targets,BlockPos nativeTarget,
                             double x,double y,double z,boolean onGround,boolean ordinaryDry,
                             boolean normalAirShape,double vy,double fallDistance) {
        if(!ordinaryDry)return reject(State.MEDIUM_OR_POSE);
        if(actor==null||player==null||!coordinate(x)||!coordinate(z)||!Double.isFinite(y)||
            !player.equals(BlockPos.ofFloored(x,y,z)))return reject(State.ENDPOINT);
        if(onGround&&Math.abs(y-player.getY())>=GROUND_EPS)return reject(State.PARTIAL_Y);
        if(!onGround&&!normalAirShape)return reject(State.MEDIUM_OR_POSE);
        if(!onGround&&(!Double.isFinite(vy)||!Double.isFinite(fallDistance)||
            Math.abs(vy)>MAX_VERTICAL_SPEED||fallDistance<0||fallDistance>MAX_FALL_DISTANCE||!lowAirborneY(y,actor.getY())))
            return reject(State.AIRBORNE);
        // Require the actual requested native endpoint; do not normalize it ourselves.
        if(targets==null||targets.size()!=1)return reject(State.ENDPOINT);
        BlockPos endpoint=targets.iterator().next();
        if(endpoint==null||(!onGround&&nativeTarget==null)||(nativeTarget!=null&&!endpoint.equals(nativeTarget))||
            endpoint.getX()!=player.getX()||endpoint.getZ()!=player.getZ()||endpoint.getY()!=actor.getY())
            return reject(State.ENDPOINT);
        if(onGround)return endpoint.equals(player)?new Assessment(State.GROUNDED,endpoint.toImmutable(),List.of()):reject(State.ENDPOINT);
        if(!lowAirborneY(y,endpoint.getY()))return reject(State.AIRBORNE);
        return new Assessment(State.LOW_AIRBORNE,endpoint.toImmutable(),footprint(x,z,endpoint.getY()));
    }
    static boolean lowAirborneY(double y,int stanceY){
        return Double.isFinite(y)&&y>=stanceY&&y-stanceY<=MAX_LOW_AIRBORNE;
    }
    static boolean sameGroundY(double y,int stanceY){return Double.isFinite(y)&&Math.abs(y-stanceY)<GROUND_EPS;}
    // Normal 0.6F player occupies at most four columns. Treat boundary touch conservatively.
    // The tiny outward rounding covers the binary representation of vanilla's float width.
    static List<Cell> footprint(double x,double z,int y){
        if(!coordinate(x)||!coordinate(z))return List.of();
        double half=(double)0.6F/2;
        int minX=(int)Math.floor(x-half),maxX=(int)Math.floor(x+half);
        int minZ=(int)Math.floor(z-half),maxZ=(int)Math.floor(z+half);
        var cells=new ArrayList<Cell>(4);
        for(int a=minX;a<=maxX;a++)for(int b=minZ;b<=maxZ;b++)cells.add(TerrainSnapshot.cell(new BlockPos(a,y,b)));
        return List.copyOf(cells);
    }
    static int proofReadBudget(Assessment assessment){return assessment.airborne()?37*assessment.footprint().size():0;}
    static boolean prove(Assessment assessment,Predicate<Cell> stance,Predicate<Cell> upperAir){
        if(!assessment.supported())return false;
        if(!assessment.airborne())return true;
        if(assessment.footprint().isEmpty()||assessment.footprint().size()>4)return false;
        for(Cell cell:assessment.footprint())if(!stance.test(cell)||!upperAir.test(cell))return false;
        return true;
    }
    private static boolean coordinate(double v){return Double.isFinite(v)&&Math.abs(v)<WORLD_LIMIT;}
}
