package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import com.mentality.tacticalflow.performance.TerrainSnapshot;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.util.math.BlockPos;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * An old installed tactical waypoint may survive a small target-block move. Rebuild a new
 * private exact-target path, preserve actual current index; require every remaining old
 * transition cardinal and live-revalidate it together with the short new tail. No stale goals.
 */
final class TacticalRetention {
    static final int MAX_TARGET_DRIFT=2,MAX_TAIL_STEPS=6;
    record Plan(Path path,List<Cell> liveRemaining,int waypointIndex) {}
    private TacticalRetention() {}
    static boolean targetMovedSlightly(Path old,BlockPos target) {
        BlockPos previous=old.getTarget();
        return previous!=null&&!previous.equals(target)&&previous.getY()==target.getY()&&
            Math.abs((long)previous.getX()-target.getX())+Math.abs((long)previous.getZ()-target.getZ())<=MAX_TARGET_DRIFT;
    }
    static List<Plan> plans(Path direct,Path old,int waypointIndex,BlockPos actorStart,BlockPos target,
                            double mobX,double mobZ,double playerX,double playerZ,float range,int tolerance,
                            boolean xFirst) {
        if(!TacticalPath.directSupported(direct,target,tolerance)||old==null||old.isFinished()||
            !old.reachesTarget()||!targetMovedSlightly(old,target)||!Float.isFinite(range)||range<=0)
            return List.of();
        int start=old.getCurrentNodeIndex();
        if(start<0||start>waypointIndex||waypointIndex>=old.getLength()||old.getLength()>TacticalPath.MAX_NODES)
            return List.of();
        PathNode waypoint=old.getNode(waypointIndex);
        Cell goal=TerrainSnapshot.cell(target),wp=new Cell(waypoint.x,waypoint.y,waypoint.z);
        int tailSteps=manhattan(wp,goal);
        if(wp.y()!=target.getY()||tailSteps<1||tailSteps>MAX_TAIL_STEPS)return List.of();
        List<Cell> first=tail(wp,goal,xFirst),second=tail(wp,goal,!xFirst);
        var results=new ArrayList<Plan>(2);
        for(List<Cell> tail:List.of(first,second)) {
            if(tail==second&&second.equals(first))continue;
            Plan plan=assemble(direct,old,start,waypointIndex,actorStart,target,tail,
                mobX,mobZ,playerX,playerZ,range,tolerance);
            if(plan!=null)results.add(plan);
        }
        return results;
    }
    private static Plan assemble(Path direct,Path old,int start,int wp,BlockPos actorStart,BlockPos target,List<Cell> tail,
                                 double mobX,double mobZ,double playerX,double playerZ,float range,int tolerance) {
        if(wp+tail.size()>TacticalPath.MAX_NODES)return null;
        Cell actor=TerrainSnapshot.cell(actorStart);
        if(actor.y()!=target.getY())return null;
        var live=new ArrayList<Cell>();
        live.add(actor);
        var seen=new HashSet<Cell>();seen.add(actor);
        var nodes=new ArrayList<PathNode>();
        double x=mobX,z=mobZ,prefixLength=0;
        Cell previous=actor;
        for(int i=0;i<=wp;i++) {
            PathNode oldNode=old.getNode(i);
            if(oldNode.y!=target.getY()||oldNode.type!=PathNodeType.WALKABLE||oldNode.penalty!=0F)return null;
            Cell cell=new Cell(oldNode.x,oldNode.y,oldNode.z);
            if(i>=start) {
                if(!TacticalPath.avoidsPlayer(x,z,cell.x()+0.5,cell.z()+0.5,playerX,playerZ))return null;
                if(!cell.equals(previous)) {
                    if(manhattan(previous,cell)!=1||!seen.add(cell))return null;
                    live.add(cell);previous=cell;
                }else if(i!=start)return null;
                prefixLength+=Math.hypot(cell.x()+0.5-x,cell.z()+0.5-z);
                x=cell.x()+0.5;z=cell.z()+0.5;
            }
            PathNode node=new PathNode(cell.x(),cell.y(),cell.z());
            node.type=oldNode.type;node.penalty=oldNode.penalty;nodes.add(node);
        }
        for(int i=1;i<tail.size();i++) {
            Cell cell=tail.get(i);
            if(manhattan(previous,cell)!=1||!seen.add(cell))return null;
            live.add(cell);previous=cell;
            PathNode node=new PathNode(cell.x(),cell.y(),cell.z());
            node.type=PathNodeType.WALKABLE;node.penalty=PathNodeType.WALKABLE.getDefaultPenalty();nodes.add(node);
        }
        double directLength=distance(direct,mobX,mobZ)+Math.hypot(direct.getEnd().x-target.getX(),direct.getEnd().z-target.getZ());
        double remaining=tail.size()-1;
        if(prefixLength+remaining>range||!TacticalDecision.acceptableDetour(directLength,prefixLength,remaining)||
            !TacticalDecision.acceptableDetour(Math.hypot(playerX-mobX,playerZ-mobZ),prefixLength,remaining))return null;
        if(tolerance==1)nodes.remove(nodes.size()-1);
        if(start>=nodes.size())return null;
        Path rebuilt=new Path(nodes,target.toImmutable(),true);rebuilt.setCurrentNodeIndex(start);
        // Vanilla startMovingAlong compares only coordinates, not target metadata.
        if(rebuilt.equalsPath(old)||TacticalPath.sameRemaining(direct,rebuilt))return null;
        return new Plan(rebuilt,List.copyOf(live),wp);
    }
    private static int manhattan(Cell a,Cell b) {
        if(a.y()!=b.y())return Integer.MAX_VALUE;
        long d=Math.abs((long)a.x()-b.x())+Math.abs((long)a.z()-b.z());return d>Integer.MAX_VALUE?Integer.MAX_VALUE:(int)d;
    }
    private static List<Cell> tail(Cell start,Cell end,boolean xFirst) {
        int x=start.x(),z=start.z();var cells=new ArrayList<Cell>(MAX_TAIL_STEPS+1);cells.add(start);
        while(x!=end.x()||z!=end.z()) {
            if(x!=end.x()&&(xFirst||z==end.z()))x+=Integer.signum(end.x()-x);
            else z+=Integer.signum(end.z()-z);
            cells.add(new Cell(x,start.y(),z));
        }
        return cells;
    }
    private static double distance(Path path,double x,double z) {
        double d=0;
        for(int i=path.getCurrentNodeIndex();i<path.getLength();i++){
            var n=path.getNode(i);d+=Math.hypot(n.x+0.5-x,n.z+0.5-z);x=n.x+0.5;z=n.z+0.5;
        }
        return d;
    }
}
