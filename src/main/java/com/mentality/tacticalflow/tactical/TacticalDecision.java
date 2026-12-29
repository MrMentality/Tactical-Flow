package com.mentality.tacticalflow.tactical;

/**
 * Bounded, stateless sector scoring for an ordinary pursuer. It chooses one proposed
 * approach waypoint, never a game target, movement command, attack or a proven path.
 * The caller must pass live feasible candidates, respect vanilla's path result, and
 * retain direct pursuit if validation fails. Occupancy counts are for the same player,
 * excluding this mob's own current reservation. All offsets are world-aligned:
 * changing player yaw changes only costs, not the physical arrangement of the sectors.
 */
public final class TacticalDecision {
    private TacticalDecision() {}

    public static final int DIRECT = -1;
    public static final int SECTORS = 8;
    public static final int ALL_SECTORS = (1 << SECTORS) - 1;
    public static final int COMMIT_TICKS = 20;
    public static final double DIRECT_RADIUS = 3.25;
    public static final double APPROACH_CLEARANCE = 2.0;
    public static final double MAX_EXTRA_DISTANCE = 6.0;
    public static final double SWITCH_MARGIN = 1.5;
    // Distinguish exact-slot congestion from congestion across a whole flank.
    // The latter discourages shifting all reservations into two adjacent sectors on one side.
    private static final double OCCUPANCY_WEIGHT = 1.0;
    private static final double SIDE_OCCUPANCY_WEIGHT = 0.8;
    private static final double OTHER_SIDE_COST = 3.0;
    private static final double NEUTRAL_SIDE_COST = 1.25;
    private static final double SIDE_THRESHOLD = 0.25;
    private static final int OCCUPANCY_CAP = 64;
    private static final double WORLD_LIMIT = 30_000_128.0;
    private static final double EPSILON = 1e-9;

    // E, SE, S, SW, W, NW, N, NE in Minecraft's horizontal x/z coordinates.
    // These are actual integer cell offsets, not angles that can rotate under the mob.
    private static final int[] DX = {3, 2, 0, -2, -3, -2, 0, 2};
    private static final int[] DZ = {0, 2, 3, 2, 0, -2, -3, -2};

    public static int offsetX(int sector) {
        checkSector(sector);
        return DX[sector];
    }

    public static int offsetZ(int sector) {
        checkSector(sector);
        return DZ[sector];
    }

    private static void checkSector(int sector) {
        if (sector < 0 || sector >= SECTORS) throw new IllegalArgumentException("Invalid sector");
    }

    /**
     * True only when the proposed trip via the waypoint remains reasonably close to
     * the straight approach distance. Route distance here is the original game's
     * actual path length when such a path was available, not an extra search.
     * The estimate is used in scoring, but is not a substitute for this runtime check.
     * Nonfinite, negative and unbounded values fail closed.
     */
    public static boolean acceptableDetour(double directDistance, double routeDistance,
                                            double remainingDistanceToTarget) {
        if (!finiteDistance(directDistance) || !finiteDistance(routeDistance) ||
                !finiteDistance(remainingDistanceToTarget) || directDistance <= 0) return false;
        double maxExtra = Math.min(MAX_EXTRA_DISTANCE, directDistance * 0.65 + 1.0);
        return routeDistance + remainingDistanceToTarget <= directDistance + maxExtra + EPSILON;
    }

    private static boolean finiteDistance(double amount) {
        return Double.isFinite(amount) && amount >= 0 && amount <= WORLD_LIMIT * 3.0;
    }

    private static boolean coordinate(double v) {
        return Double.isFinite(v) && Math.abs(v) <= WORLD_LIMIT;
    }

    /**
     * Stable pressure cohort: roughly a quarter of actor hashes retain vanilla pursuit
     * instead of every actor attempting a speculative detour. The decision never depends
     * on request count, target yaw, current occupancy or a random per-tick roll. Callers
     * may check it before doing any tactical geometry/path search or reserving slots.
     */
    public static boolean keepsDirectPressure(int actorHash) {
        return (mixed(actorHash) & 7) < 2;
    }

    /** -1/+1 denote the two geometric sides of the current legitimate reference vector. */
    static int preferredSide(int actorHash) {
        // Independent bit: exactly balanced side roles even when the direct-pressure
        // cohort temporarily enters a proven close bypass. No 5:3 default side.
        return (mixed(actorHash) & 8) == 0 ? -1 : 1;
    }

    private static int mixed(int actor) {
        int h = actor;
        h ^= h >>> 16;
        h *= 0x7feb352d;
        h ^= h >>> 15;
        h *= 0x846ca68b;
        return h ^ (h >>> 16);
    }

    private static int sideOf(double refX, double refZ, int sector) {
        double cross = (refX * DZ[sector] - refZ * DX[sector]) /
                Math.hypot(DX[sector], DZ[sector]);
        return cross > SIDE_THRESHOLD ? 1 : cross < -SIDE_THRESHOLD ? -1 : 0;
    }

    public static int sideRelativeTo(double referenceX, double referenceZ, int sector) {
        checkSector(sector);
        double length = Math.hypot(referenceX, referenceZ);
        return length > 0 && Double.isFinite(length)
                ? sideOf(referenceX / length, referenceZ / length, sector) : 0;
    }

    /**
     * Chooses from the eight actual candidate cells relative to the target cell's
     * horizontal center. Candidate reachability is checked by the caller; this
     * function uses a cheap geometric estimate only, not eight pathfinder calls.
     *
     * @param mobId stable per-mob hash used for role, side preference and ties
     * @param mobX mob position (horizontal)
     * @param mobZ mob position (horizontal)
     * @param targetCenterX center of the target block in the same dimension
     * @param targetCenterZ center of the target block in the same dimension
     * @param facingX horizontal component of observed player-facing direction
     * @param facingZ horizontal component of observed player-facing direction
     * @param facingKnown true only if the caller has a legitimate current observation
     * @param occupancy eight counts of other pursuers with that target's reserved sectors
     * @param allowedMask bitmask of feasible sectors; an unsafe/unreachable candidate is absent
     * @param previousSector last committed sector, or DIRECT if no sector is reserved
     * @param commitUntil caller's commitment expiry tick, not to be extended on each call
     * @param nowTick current monotonically increasing server tick
     */
    public static int choose(int mobId, double mobX, double mobZ, double targetCenterX,
                             double targetCenterZ, double facingX, double facingZ,
                             boolean facingKnown, int[] occupancy, int allowedMask,
                             int previousSector, long commitUntil, long nowTick) {
        if (!coordinate(mobX) || !coordinate(mobZ) || !coordinate(targetCenterX) ||
                !coordinate(targetCenterZ) || occupancy == null || occupancy.length != SECTORS ||
                (allowedMask & ~ALL_SECTORS) != 0 || allowedMask == 0 || nowTick < 0 ||
                previousSector < DIRECT || previousSector >= SECTORS) return DIRECT;
        for (int count : occupancy) if (count < 0) return DIRECT;
        if (keepsDirectPressure(mobId)) return DIRECT;

        // Work in relative offsets so arithmetic is bounded even at the world border.
        double mx = mobX - targetCenterX, mz = mobZ - targetCenterZ;
        double directDistance = Math.hypot(mx, mz);
        if (!Double.isFinite(directDistance) || directDistance <= DIRECT_RADIUS) return DIRECT;

        if (facingKnown) {
            double length = Math.hypot(facingX, facingZ);
            if (!Double.isFinite(length)) return DIRECT;
            // Purely vertical or unspecified planar facing yields no directional preference.
            if (length < 1e-6) facingKnown = false;
            else {
                facingX /= length;
                facingZ /= length;
            }
        }

        // Stable ties differ by pursuer, not call order or an RNG. Eligibility and detour
        // are recomputed even under commitment, so blocked sectors never persist.
        // In the absence of observed planar gaze, the incoming geometric line gives
        // a left/right reference without reading the player's hidden facing.
        double refX = facingKnown ? facingX : mx / directDistance;
        double refZ = facingKnown ? facingZ : mz / directDistance;
        int roleSide = preferredSide(mobId);
        long negativeLoad = 0, positiveLoad = 0;
        for (int sector = 0; sector < SECTORS; sector++) {
            int side = sideOf(refX, refZ, sector);
            if (side < 0) negativeLoad += occupancy[sector];
            else if (side > 0) positiveLoad += occupancy[sector];
        }
        int tieStart = (mixed(mobId) >>> 8) & (SECTORS - 1);
        int best = DIRECT;
        double bestScore = Double.POSITIVE_INFINITY;
        double previousScore = Double.POSITIVE_INFINITY;
        for (int n = 0; n < SECTORS; n++) {
            int sector = (tieStart + n) % SECTORS;
            if ((allowedMask & (1 << sector)) == 0) continue;
            double radius = Math.hypot(DX[sector], DZ[sector]);
            double toWaypoint = Math.hypot(mx - DX[sector], mz - DZ[sector]);
            // Avoid asking Vanilla for a doomed rear waypoint when the geometric approach
            // would simply walk through the player. The real path still needs its own live
            // melee-envelope check based on the actual entity position.
            if (!approachClearsPlayer(mx, mz, sector)) continue;
            if (!acceptableDetour(directDistance, toWaypoint, radius)) continue;

            double facingCost = 0;
            if (facingKnown) {
                double dot = Math.max(-1.0, Math.min(1.0,
                        (facingX * DX[sector] + facingZ * DZ[sector]) / radius));
                // Rear 0, side 1.5, front 5.5: softer than the previous preference,
                // to retain pressure instead of rewarding expensive avoidance.
                facingCost = 1.5 * (1.0 + dot) + 2.5 * Math.max(0.0, dot);
            }
            int side = sideOf(refX, refZ, sector);
            // Charge directional *imbalance*, not the common load of a large horde.
            // Equal heavy flanks still compete normally; a 120 vs 80 imbalance does
            // not disappear simply because both raw counts exceed the old cap.
            long sideLoad = side < 0 ? Math.max(0,negativeLoad-positiveLoad)
                    : side > 0 ? Math.max(0,positiveLoad-negativeLoad) : 0;
            double preference = side == 0 ? NEUTRAL_SIDE_COST : side != roleSide ? OTHER_SIDE_COST : 0;
            double score = toWaypoint + radius + facingCost + preference +
                    OCCUPANCY_WEIGHT * Math.min(occupancy[sector], OCCUPANCY_CAP) +
                    SIDE_OCCUPANCY_WEIGHT * Math.min(sideLoad, OCCUPANCY_CAP);
            if (sector == previousSector) previousScore = score;
            if (score < bestScore - EPSILON) {
                best = sector;
                bestScore = score;
            }
        }

        if (best == DIRECT) return DIRECT;
        if (Double.isFinite(previousScore)) {
            boolean committed = commitUntil > nowTick && commitUntil - nowTick <= COMMIT_TICKS;
            if (committed || previousScore <= bestScore + SWITCH_MARGIN) return previousSector;
        }
        return best;
    }
    /**
     * Conservative pre-filter on the straight segment to the sector. It does not assert
     * the actual vanilla path is safe or deny that an obstacle detour could otherwise exist.
     * This avoids repeated inherently frontal-to-opposite attempts in an open arena.
     */
    static boolean approachClearsPlayer(double mobRelativeX, double mobRelativeZ, int sector) {
        double sx = DX[sector] - mobRelativeX, sz = DZ[sector] - mobRelativeZ;
        double lengthSquared = sx * sx + sz * sz;
        double t = lengthSquared == 0 ? 0
                : Math.max(0, Math.min(1, -(mobRelativeX * sx + mobRelativeZ * sz) / lengthSquared));
        double x = mobRelativeX + t * sx, z = mobRelativeZ + t * sz;
        return x * x + z * z >= APPROACH_CLEARANCE * APPROACH_CLEARANCE - EPSILON;
    }

    /**
     * Only for a proven blocked, nearby follower outside Vanilla's actual attack reach.
     * Measured arrival occupancy is a hard exclusion; measured whole-sector congestion
     * outweighs speculative reservation costs. Geometry/identity/live route validation
     * still belongs to the caller. No hidden player facing is inferred.
     */
    public static int chooseCrowded(int actorHash,double mobX,double mobZ,double targetCenterX,
                                     double targetCenterZ,double facingX,double facingZ,boolean facingKnown,
                                     int[] reservations,int allowedMask,int previousSector,long commitUntil,long nowTick,
                                     CrowdPolicy.Assessment crowd) {
        if(crowd==null||!crowd.sameActorAndCenter(mobX,mobZ,targetCenterX,targetCenterZ)||
                reservations==null||reservations.length!=SECTORS||(allowedMask&~ALL_SECTORS)!=0||
                allowedMask==0||previousSector<DIRECT||previousSector>=SECTORS||nowTick<0)return DIRECT;
        for(int count:reservations)if(count<0)return DIRECT;

        double mx=mobX-targetCenterX,mz=mobZ-targetCenterZ,distance=Math.hypot(mx,mz);
        if(distance<0.1||!Double.isFinite(distance))return DIRECT;
        double actorX=mx/distance,actorZ=mz/distance;

        if(facingKnown){
            double length=Math.hypot(facingX,facingZ);
            if(!Double.isFinite(length))return DIRECT;
            if(length<1e-6)facingKnown=false;
            else{facingX/=length;facingZ/=length;}
        }
        double refX=facingKnown?facingX:actorX,refZ=facingKnown?facingZ:actorZ;
        int roleSide=preferredSide(actorHash);
        long actualNegative=0,actualPositive=0,predictedNegative=0,predictedPositive=0;
        for(int sector=0;sector<SECTORS;sector++){
            int side=sideRelativeTo(refX,refZ,sector);
            if(side<0){actualNegative+=crowd.sectorLoad(sector);predictedNegative+=reservations[sector];}
            else if(side>0){actualPositive+=crowd.sectorLoad(sector);predictedPositive+=reservations[sector];}
        }
        int tieStart=(mixed(actorHash)>>>8)&(SECTORS-1),best=DIRECT;
        double bestScore=Double.POSITIVE_INFINITY,previousScore=Double.POSITIVE_INFINITY;
        for(int i=0;i<SECTORS;i++){
            int sector=(tieStart+i)%SECTORS;
            if((allowedMask&(1<<sector))==0||crowd.arrivalLoad(sector)>0||!crowd.approachClearsPlayer(sector))continue;
            double x=CrowdPolicy.offsetX(sector),z=CrowdPolicy.offsetZ(sector),radius=Math.hypot(x,z);
            double estimate=Math.hypot(mx-x,mz-z)+radius;
            if(!CrowdPolicy.acceptableDetour(distance,estimate))continue;
            double frontActor=Math.max(0,(actorX*x+actorZ*z)/radius);
            double gaze=0;
            if(facingKnown){
                double dot=Math.max(-1,Math.min(1,(facingX*x+facingZ*z)/radius));
                gaze=0.75*(1+dot)+1.25*Math.max(0,dot);
            }
            int side=sideRelativeTo(refX,refZ,sector);
            double preference=side==0?1:side!=roleSide?1.5:0;
            long actualImbalance=side<0?Math.max(0,actualNegative-actualPositive):
                    side>0?Math.max(0,actualPositive-actualNegative):0;
            long predictedImbalance=side<0?Math.max(0,predictedNegative-predictedPositive):
                    side>0?Math.max(0,predictedPositive-predictedNegative):0;
            double score=estimate+2.0*frontActor+gaze+preference+
                    3.0*crowd.sectorLoad(sector)+0.75*Math.min(reservations[sector],OCCUPANCY_CAP)+
                    Math.min(actualImbalance,OCCUPANCY_CAP)+0.5*Math.min(predictedImbalance,OCCUPANCY_CAP);
            if(sector==previousSector)previousScore=score;
            if(score<bestScore-EPSILON){bestScore=score;best=sector;}
        }
        if(best==DIRECT)return DIRECT;
        if(Double.isFinite(previousScore)){
            boolean committed=commitUntil>nowTick&&commitUntil-nowTick<=COMMIT_TICKS;
            // Do not preserve an increasingly crowded flank merely because its old
            // commitment is still active; actual free space decides over stale intent.
            int loadDifference=crowd.sectorLoad(previousSector)-crowd.sectorLoad(best);
            int previousSide=sideRelativeTo(refX,refZ,previousSector),bestSide=sideRelativeTo(refX,refZ,best);
            long previousFlank=previousSide<0?actualNegative:previousSide>0?actualPositive:0;
            long bestFlank=bestSide<0?actualNegative:bestSide>0?actualPositive:0;
            // Do not repeatedly move a stuck follower toward a measurably more
            // congested side simply because its exact destination is unoccupied.
            if((committed&&loadDifference<=1&&previousFlank-bestFlank<=2)||
                    previousScore<=bestScore+SWITCH_MARGIN)return previousSector;
        }
        return best;
    }

}
