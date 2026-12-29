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

/** A private vanilla path prefix followed by a short, separately live-validated cardinal leg. */
final class TacticalPath {
    static final int MAX_NODES=96;
    private static final double AVOID_MELEE_RADIUS_SQ=4.0;
    private TacticalPath() {}

    static List<Cell> leg(BlockPos waypoint,BlockPos target,boolean xFirst) {
        if (waypoint.getY()!=target.getY() ||
            Math.abs((long)waypoint.getX()-target.getX())+Math.abs((long)waypoint.getZ()-target.getZ())>4) return List.of();
        var route=new ArrayList<Cell>(5);
        int x=waypoint.getX(), y=waypoint.getY(), z=waypoint.getZ();
        route.add(new Cell(x,y,z));
        while(x!=target.getX() || z!=target.getZ()) {
            boolean changeX = x!=target.getX() && (xFirst || z==target.getZ());
            if(changeX) x+=Integer.signum(target.getX()-x);
            else z+=Integer.signum(target.getZ()-z);
            route.add(new Cell(x,y,z));
        }
        return route.size()>=2 ? route : List.of();
    }

    /** Original A* must have really reached the exact Vanilla target within its requested tolerance. */
    static boolean directSupported(Path path,BlockPos target,int tolerance) {
        if(path==null || !path.reachesTarget() || !target.equals(path.getTarget()) ||
            path.getLength()<2 || path.getLength()>MAX_NODES || tolerance<0 || tolerance>1) return false;
        PathNode end=path.getEnd();
        if(end==null || Math.abs((long)end.x-target.getX())+Math.abs((long)end.y-target.getY())+
            Math.abs((long)end.z-target.getZ())>tolerance) return false;
        for(int i=0;i<path.getLength();i++) if(!ordinaryNode(path.getNode(i),target.getY())) return false;
        return true;
    }

    /** Near tolerance-one Vanilla search can legitimately return only one current node
     * while the fractional actor remains outside true attack range. Admit that precise
     * completed path only for the separately proved crowded-close case. Far unchanged. */
    static boolean closeDirectSupported(Path path,BlockPos target,int tolerance) {
        if(path==null||!path.reachesTarget()||!target.equals(path.getTarget())||
                path.getLength()<1||path.getLength()>MAX_NODES||tolerance<0||tolerance>1||
                (path.getLength()==1&&tolerance!=1)||
                path.getCurrentNodeIndex()<0||path.getCurrentNodeIndex()>=path.getLength())return false;
        PathNode end=path.getEnd();
        if(end==null||Math.abs((long)end.x-target.getX())+Math.abs((long)end.y-target.getY())+
                Math.abs((long)end.z-target.getZ())>tolerance)return false;
        for(int i=0;i<path.getLength();i++)if(!ordinaryNode(path.getNode(i),target.getY()))return false;
        return true;
    }

    private static boolean ordinaryNode(PathNode n,int y) {
        return n.y==y && n.type==PathNodeType.WALKABLE && Float.isFinite(n.penalty) && n.penalty==0F;
    }

    /** Test segments, not only endpoints: a diagonal prefix must not walk through the player. */
    static boolean avoidsPlayer(double ax,double az,double bx,double bz,double px,double pz) {
        double dx=bx-ax,dz=bz-az;
        double len=dx*dx+dz*dz;
        double t=len==0 ? 0 : Math.max(0,Math.min(1,((px-ax)*dx+(pz-az)*dz)/len));
        double x=ax+t*dx-px,z=az+t*dz-pz;
        return x*x+z*z>=AVOID_MELEE_RADIUS_SQ;
    }

    private static double length(Path path,double mx,double mz,int begin) {
        double x=mx,z=mz,total=0;
        for(int i=begin;i<path.getLength();i++) {
            PathNode n=path.getNode(i);
            total+=Math.hypot(n.x+0.5-x,n.z+0.5-z);
            x=n.x+0.5; z=n.z+0.5;
        }
        return total;
    }

    /**
     * The speculative prefix is the actual Vanilla A* path including valid diagonals. Only new
     * tail edges are cardinal, and the caller must live-validate the entire tail immediately
     * before this method. No original/private candidate node is reused or modified.
     */
    static Path assemble(Path direct,Path prefix,BlockPos waypoint,BlockPos target,List<Cell> tail,
                         double mobX,double mobZ,double playerX,double playerZ,float followRange,int tolerance) {
        if(!directSupported(direct,target,tolerance) || !directSupported(prefix,waypoint,0) ||
            tail.size()<2 || tail.size()>5 || !tail.get(0).equals(TerrainSnapshot.cell(waypoint)) ||
            !tail.get(tail.size()-1).equals(TerrainSnapshot.cell(target)) ||
            !Float.isFinite(followRange) || followRange<=0 ||
            !Double.isFinite(mobX) || !Double.isFinite(mobZ) || !Double.isFinite(playerX) || !Double.isFinite(playerZ))
            return null;
        int fullNodes=prefix.getLength()+tail.size()-1;
        if(fullNodes>MAX_NODES) return null;
        var seen=new HashSet<Cell>(fullNodes * 2);
        var nodes=new ArrayList<PathNode>(fullNodes);
        double x=mobX,z=mobZ,prefixLength=0;
        PathNode prior=null;
        for(int i=0;i<prefix.getLength();i++) {
            PathNode old=prefix.getNode(i);
            if(!ordinaryNode(old,target.getY()) ||
                (prior!=null && (Math.abs((long)old.x-prior.x)>1 || Math.abs((long)old.z-prior.z)>1)) ||
                !seen.add(new Cell(old.x,old.y,old.z)) ||
                !avoidsPlayer(x,z,old.x+0.5,old.z+0.5,playerX,playerZ)) return null;
            prefixLength+=Math.hypot(old.x+0.5-x,old.z+0.5-z);
            x=old.x+0.5; z=old.z+0.5; prior=old;
            var fresh=new PathNode(old.x,old.y,old.z);
            fresh.type=old.type; fresh.penalty=old.penalty;
            nodes.add(fresh);
        }
        Cell previous=tail.get(0);
        for(int i=1;i<tail.size();i++) {
            Cell c=tail.get(i);
            if(c.y()!=target.getY() || Math.abs((long)c.x()-previous.x())+Math.abs((long)c.z()-previous.z())!=1 ||
                !seen.add(c)) return null;
            PathNode fresh=new PathNode(c.x(),c.y(),c.z());
            fresh.type=PathNodeType.WALKABLE; fresh.penalty=PathNodeType.WALKABLE.getDefaultPenalty();
            nodes.add(fresh);
            previous=c;
        }
        // Compare both to direct geometric distance and to the actual original vanilla path.
        double remainder=tail.size()-1;
        double directLength=length(direct,mobX,mobZ,direct.getCurrentNodeIndex())+Math.hypot(direct.getEnd().x-target.getX(),direct.getEnd().z-target.getZ());
        double euclidean=Math.hypot(playerX-mobX,playerZ-mobZ);
        if(prefixLength+remainder>followRange ||
            !TacticalDecision.acceptableDetour(directLength,prefixLength,remainder) ||
            !TacticalDecision.acceptableDetour(euclidean,prefixLength,remainder)) return null;
        // Exact target always retained. For natural repath distance=1, ending one Manhattan
        // block before actual target is the same success tolerance used by vanilla A*.
        if(tolerance==1) nodes.remove(nodes.size()-1);
        Path result=new Path(nodes,target.toImmutable(),true);
        return sameRemaining(direct,result) ? null : result;
    }

    /** All positions in customLeg require one immediate full live validation before use. */
    record Splice(Path path,List<Cell> customLeg,int retainedThrough,int waypointIndex) {}
    static final int MAX_SPLICE_STEPS=11, MAX_SPLICE_PLANS=2, MAX_DIVERSION_NODES=3;
    private static final double DIVERSION_MIN=4.0,DIVERSION_MAX=7.0;

    static boolean sameRemaining(Path a,Path b) {
        int ai=a.getCurrentNodeIndex(),bi=b.getCurrentNodeIndex();
        if(a.getLength()-ai!=b.getLength()-bi) return false;
        while(ai<a.getLength()) {
            var x=a.getNode(ai++); var y=b.getNode(bi++);
            if(x.x!=y.x || x.y!=y.y || x.z!=y.z) return false;
        }
        return true;
    }

    private static List<Cell> branch(Cell from,Cell to,boolean xFirst) {
        if(from.y()!=to.y() ||
            Math.abs((long)from.x()-to.x())+Math.abs((long)from.z()-to.z())>MAX_SPLICE_STEPS) return List.of();
        var result=new ArrayList<Cell>(MAX_SPLICE_STEPS+1);
        int x=from.x(),z=from.z(),y=from.y();
        result.add(from);
        while(x!=to.x() || z!=to.z()) {
            boolean changeX=x!=to.x()&&(xFirst||z==to.z());
            if(changeX) x+=Integer.signum(to.x()-x);
            else z+=Integer.signum(to.z()-z);
            result.add(new Cell(x,y,z));
        }
        return result.size()>=2 ? result : List.of();
    }

    /**
     * Candidate plans from an actual complete Vanilla direct path, including a cached path's
     * exact current index. Keep the existing prefix through a diversion node 4..7 blocks from
     * the player; never re-run A* for these plans. At most three diversion nodes and two plans.
     * The caller must live-validate the entire customLeg (branch through waypoint and true
     * endpoint) and confirm retained prefix chunks are still loaded.
     */
    static List<Splice> splicePlans(Path direct,BlockPos waypoint,BlockPos target,List<Cell> tail,
                                    double mobX,double mobZ,double playerX,double playerZ,float range,int tolerance) {
        if(!directSupported(direct,target,tolerance) || tail.size()<2 || tail.size()>5 ||
            !tail.get(0).equals(TerrainSnapshot.cell(waypoint)) ||
            !tail.get(tail.size()-1).equals(TerrainSnapshot.cell(target)) ||
            !Float.isFinite(range) || range<=0 || !Double.isFinite(mobX) || !Double.isFinite(mobZ) ||
            !Double.isFinite(playerX) || !Double.isFinite(playerZ)) return List.of();
        int start=direct.getCurrentNodeIndex();
        if(start<0 || start>=direct.getLength()-1) return List.of();
        PathNode current=direct.getNode(start);
        if(Math.hypot(current.x+0.5-mobX,current.z+0.5-mobZ)>2.0) return List.of();
        var result=new ArrayList<Splice>(MAX_SPLICE_PLANS);
        int diversions=0;
        for(int keep=start;keep<direct.getLength() && diversions<MAX_DIVERSION_NODES;keep++) {
            PathNode node=direct.getNode(keep);
            double distance=Math.hypot(node.x+0.5-playerX,node.z+0.5-playerZ);
            if(distance<DIVERSION_MIN || distance>DIVERSION_MAX) continue;
            diversions++;
            var from=new Cell(node.x,node.y,node.z);
            List<Cell> first=branch(from,TerrainSnapshot.cell(waypoint),true);
            List<Cell> second=branch(from,TerrainSnapshot.cell(waypoint),false);
            for(List<Cell> local:List.of(first,second)) {
                if(local.isEmpty() || (local==second && second.equals(first))) continue;
                Splice plan=assembleSplice(direct,keep,local,tail,waypoint,target,mobX,mobZ,playerX,playerZ,range,tolerance);
                if(plan!=null) {
                    result.add(plan);
                    if(result.size()==MAX_SPLICE_PLANS) return result;
                }
            }
        }
        return result;
    }

    private static Splice assembleSplice(Path direct,int keep,List<Cell> branch,List<Cell> tail,
                                         BlockPos waypoint,BlockPos target,double mobX,double mobZ,
                                         double playerX,double playerZ,float range,int tolerance) {
        int start=direct.getCurrentNodeIndex(),full=keep+branch.size()+tail.size()-1;
        if(full>MAX_NODES || branch.size()<2 || !branch.get(branch.size()-1).equals(TerrainSnapshot.cell(waypoint))) return null;
        var seen=new HashSet<Cell>(full*2);
        var nodes=new ArrayList<PathNode>(full);
        double x=mobX,z=mobZ,preLength=0;
        PathNode prior=null;
        for(int i=0;i<=keep;i++) {
            PathNode old=direct.getNode(i);
            if(!ordinaryNode(old,target.getY())) return null;
            if(i>=start) {
                if((prior!=null && (Math.abs((long)old.x-prior.x)>1 || Math.abs((long)old.z-prior.z)>1)) ||
                    !seen.add(new Cell(old.x,old.y,old.z)) ||
                    !avoidsPlayer(x,z,old.x+0.5,old.z+0.5,playerX,playerZ)) return null;
                preLength+=Math.hypot(old.x+0.5-x,old.z+0.5-z);
                x=old.x+0.5;z=old.z+0.5;prior=old;
            }
            nodes.add(copyNode(old));
        }
        Cell previous=branch.get(0);
        if(previous.x()!=direct.getNode(keep).x || previous.z()!=direct.getNode(keep).z) return null;
        for(int i=1;i<branch.size();i++) {
            Cell c=branch.get(i);
            if(!cardinal(previous,c,target.getY()) || !seen.add(c) ||
                !avoidsPlayer(previous.x()+0.5,previous.z()+0.5,c.x()+0.5,c.z()+0.5,playerX,playerZ)) return null;
            nodes.add(walkable(c)); previous=c;
        }
        int waypointIndex=nodes.size()-1;
        for(int i=1;i<tail.size();i++) {
            Cell c=tail.get(i);
            if(!cardinal(previous,c,target.getY()) || !seen.add(c)) return null;
            nodes.add(walkable(c)); previous=c;
        }
        double prefixLength=preLength+branch.size()-1;
        double remainder=tail.size()-1;
        double directLength=length(direct,mobX,mobZ,start)+Math.hypot(direct.getEnd().x-target.getX(),direct.getEnd().z-target.getZ());
        double euclidean=Math.hypot(playerX-mobX,playerZ-mobZ);
        if(prefixLength+remainder>range ||
            !TacticalDecision.acceptableDetour(directLength,prefixLength,remainder) ||
            !TacticalDecision.acceptableDetour(euclidean,prefixLength,remainder)) return null;
        if(tolerance==1) nodes.remove(nodes.size()-1);
        Path path=new Path(nodes,target.toImmutable(),true);
        path.setCurrentNodeIndex(start); // preserve already-traversed nodes and actual cursor
        if(sameRemaining(direct,path)) return null;
        var custom=new ArrayList<Cell>(branch.size()+tail.size()-1);
        custom.addAll(branch); custom.addAll(tail.subList(1,tail.size()));
        return new Splice(path,List.copyOf(custom),keep,waypointIndex);
    }
    /**
     * Close blocked followers whose actual Vanilla attack-distance observation proved
     * they cannot currently attack. Start from the actor's current cell (skip any
     * stale forward prefix), take a bounded cardinal side/arrival branch and finish
     * with the exact current target's melee tail. The caller must validate the entire
     * customLeg, including the actor cell, immediately before installing this path.
     * retainedThrough=-1 explicitly means there is no native prefix to retain/inspect.
     */
    static List<Splice> crowdedPlans(Path direct,BlockPos actorStart,BlockPos waypoint,BlockPos target,List<Cell> tail,
                                     double mobX,double mobZ,double playerX,double playerZ,float range,int tolerance,
                                     CrowdPolicy.Assessment crowd) {
        if(crowd==null||!crowd.samePositions(mobX,mobZ,playerX,playerZ)||
                !closeDirectSupported(direct,target,tolerance)||actorStart.getY()!=target.getY()||
                actorStart.getX()!=(int)Math.floor(mobX)||actorStart.getZ()!=(int)Math.floor(mobZ)||
                waypoint.equals(actorStart)||waypoint.getY()!=target.getY()||
                target.getX()!=(int)Math.floor(playerX)||target.getZ()!=(int)Math.floor(playerZ)||
                tail.size()<2||tail.size()>5||!tail.get(0).equals(TerrainSnapshot.cell(waypoint))||
                !tail.get(tail.size()-1).equals(TerrainSnapshot.cell(target))||
                !Float.isFinite(range)||range<=0)return List.of();
        int selected=-1;
        for(int i=0;i<TacticalDecision.SECTORS;i++)if(
                (long)waypoint.getX()-target.getX()==CrowdPolicy.offsetX(i)&&
                (long)waypoint.getZ()-target.getZ()==CrowdPolicy.offsetZ(i)){selected=i;break;}
        if(selected<0||crowd.arrivalLoad(selected)>0)return List.of();
        var result=new ArrayList<Splice>(MAX_SPLICE_PLANS);
        Cell from=TerrainSnapshot.cell(actorStart),to=TerrainSnapshot.cell(waypoint);
        List<Cell> first=branch(from,to,true),second=branch(from,to,false);
        Cell away=crowd.awayStep(from);
        List<Cell> outwardX=outwardBranch(from,away,to,true),outwardZ=outwardBranch(from,away,to,false);
        var considered=new HashSet<List<Cell>>(4);
        for(List<Cell> leg:List.of(first,second,outwardX,outwardZ)) {
            if(leg.isEmpty()||!considered.add(leg))continue;
            Splice plan=assembleCrowded(direct,leg,tail,target,mobX,mobZ,playerX,playerZ,range,tolerance,crowd);
            if(plan!=null){
                result.add(plan);
                if(result.size()==MAX_SPLICE_PLANS)break;
            }
        }
        return result;
    }

    private static List<Cell> outwardBranch(Cell from,Cell away,Cell to,boolean xFirst) {
        if(away.equals(to))return List.of(from,away);
        List<Cell> remainder=branch(away,to,xFirst);
        if(remainder.isEmpty())return List.of();
        var result=new ArrayList<Cell>(remainder.size()+1);
        result.add(from);result.addAll(remainder);
        return result;
    }

    private static Splice assembleCrowded(Path direct,List<Cell> branch,List<Cell> tail,BlockPos target,
                                           double mobX,double mobZ,double playerX,double playerZ,float range,int tolerance,
                                           CrowdPolicy.Assessment crowd) {
        int full=branch.size()+tail.size()-1;
        if(full<3||full>12||branch.size()<2)return null;
        int waypointIndex=branch.size()-1;
        var route=new ArrayList<Cell>(full);
        route.addAll(branch);
        route.addAll(tail.subList(1,tail.size()));
        var seen=new HashSet<Cell>(full*2);
        var nodes=new ArrayList<PathNode>(full);
        double x=mobX,z=mobZ,tripLength=0;
        Cell prior=null;
        for(Cell cell:route) {
            if(cell.y()!=target.getY()||!seen.add(cell)||(prior!=null&&!cardinal(prior,cell,target.getY())))return null;
            if(prior!=null) {
                tripLength+=Math.hypot(cell.x()+0.5-x,cell.z()+0.5-z);
                x=cell.x()+0.5;z=cell.z()+0.5;
            }
            prior=cell;
            nodes.add(walkable(cell));
        }
        double directLength=length(direct,mobX,mobZ,direct.getCurrentNodeIndex())+
                Math.hypot(direct.getEnd().x-target.getX(),direct.getEnd().z-target.getZ());
        double euclidean=Math.hypot(playerX-mobX,playerZ-mobZ);
        if(tripLength>range||!CrowdPolicy.acceptableDetour(directLength,tripLength)||
                !CrowdPolicy.acceptableDetour(euclidean,tripLength)||
                !CrowdPolicy.clearRoute(crowd,route,waypointIndex))return null;
        if(tolerance==1)nodes.remove(nodes.size()-1);
        if(nodes.size()<=waypointIndex)return null;
        Path path=new Path(nodes,target.toImmutable(),true);
        // Current actor can be anywhere within the first cell. Actual geometry above
        // proved its fractional-position to first lateral/adjacent step is safe.
        // Include that first cell for terrain validation but do not deliberately walk
        // back towards its center, which might move an outside-melee follower inward.
        path.setCurrentNodeIndex(1);
        if(sameRemaining(direct,path)||direct.equalsPath(path))return null;
        return new Splice(path,List.copyOf(route),-1,waypointIndex);
    }

    private static boolean cardinal(Cell a,Cell b,int y) {
        return a.y()==y && b.y()==y && Math.abs((long)a.x()-b.x())+Math.abs((long)a.z()-b.z())==1;
    }
    private static PathNode copyNode(PathNode old) {
        var node=new PathNode(old.x,old.y,old.z); node.type=old.type; node.penalty=old.penalty;
        return node;
    }
    private static PathNode walkable(Cell c) {
        var node=new PathNode(c.x(),c.y(),c.z()); node.type=PathNodeType.WALKABLE;
        node.penalty=PathNodeType.WALKABLE.getDefaultPenalty(); return node;
    }
}
