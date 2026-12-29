package com.mentality.tacticalflow.diagnostics;

import java.io.IOException;
import java.io.Writer;

/** Server-thread bounded recorder. Clock values supplied by the caller so the lifecycle is testable. */
public final class Capture {
    public static final int MIN_TICKS = 20, MAX_TICKS = 12_000;
    public static final String HEADER =
        "tick,work_ns,start_requests,start_request_ns,repath_requests,repath_request_ns,searches,search_ns,eligible_goal_ticks,start_offset_ns";
    public static final String PHASE2_HEADER = HEADER
        + ",mode,flow_hits,flow_fallbacks,flow_builds_started,flow_builds_completed,flow_build_work,flow_build_ns,flow_route_ns";
    public static final String PHASE21_HEADER = PHASE2_HEADER
        + ",flow_geometry_started,flow_geometry_completed,flow_geometry_reused,flow_goal_obsolete"
        + ",flow_fallback_unsupported,flow_fallback_target_or_range,flow_fallback_waiting,flow_fallback_budget"
        + ",flow_fallback_no_route,flow_fallback_validation,flow_fallback_error";
    public static final String PHASE3_HEADER = PHASE21_HEADER
        + ",tactical_attempts,tactical_accepted,tactical_fallbacks,tactical_route_ns"
        + ",tactical_choice_front,tactical_choice_left,tactical_choice_right,tactical_choice_rear,tactical_choice_unknown"
        + ",tactical_fallback_unsupported,tactical_fallback_close_or_direct,tactical_fallback_cooldown_or_stable"
        + ",tactical_fallback_budget,tactical_fallback_no_route,tactical_fallback_validation,tactical_fallback_error"
        + ",approach_front,approach_left,approach_right,approach_rear,approach_unknown"
        + ",close_front,close_left,close_right,close_rear,close_unknown"
        + ",approach_targets_sampled,approach_targets_two_plus,approach_targets_three_plus,approach_targets_four,approach_occupancy_dropped_samples"
        + ",attack_attempt_front,attack_attempt_left,attack_attempt_right,attack_attempt_rear,attack_attempt_unknown"
        + ",attack_success_front,attack_success_left,attack_success_right,attack_success_rear,attack_success_unknown"
        + ",first_attack_front,first_attack_left,first_attack_right,first_attack_rear,first_attack_unknown,first_attack_dropped_samples"
        + ",pre_attack_near_front,pre_attack_near_left,pre_attack_near_right,pre_attack_near_rear,pre_attack_near_unknown"
        + ",pre_attack_close_front,pre_attack_close_left,pre_attack_close_right,pre_attack_close_rear,pre_attack_close_unknown"
        + ",pre_attack_position_dropped_samples";
    public static final String PHASE31_HEADER = PHASE3_HEADER
        + ",tactical_start_attempts,tactical_start_returned,tactical_start_fallbacks,tactical_start_budget,tactical_start_unsupported"
        + ",tactical_repath_attempts,tactical_repath_returned,tactical_repath_fallbacks,tactical_repath_budget,tactical_repath_unsupported"
        + ",tactical_unsupported_identity,tactical_unsupported_target_state,tactical_unsupported_mob_state,tactical_unsupported_mob_shape"
        + ",tactical_unsupported_height,tactical_unsupported_range_or_tolerance,tactical_unsupported_navigation_flags"
        + ",tactical_unsupported_visibility_unknown,tactical_unsupported_visibility_negative,tactical_unsupported_endpoint"
        + ",tactical_unsupported_original_path,tactical_unsupported_other,tactical_no_route_original"
        + ",tactical_installed_start,tactical_installed_repath"
        + ",tactical_installed_front,tactical_installed_left,tactical_installed_right,tactical_installed_rear,tactical_installed_unknown"
        + ",tactical_held_front,tactical_held_left,tactical_held_right,tactical_held_rear,tactical_held_unknown"
        + ",tactical_progress_front,tactical_progress_left,tactical_progress_right,tactical_progress_rear,tactical_progress_unknown"
        + ",tactical_waypoint_passed_front,tactical_waypoint_passed_left,tactical_waypoint_passed_right,tactical_waypoint_passed_rear,tactical_waypoint_passed_unknown"
        + ",tactical_pressure_direct,tactical_splice_returned,tactical_speculative_returned"
        + ",tactical_cached_start_requests,tactical_cached_repath_requests";
    public static final String PHASE32_HEADER = PHASE31_HEADER
        + ",crowd_goal_observations,crowd_goal_inspected,crowd_goal_nearby,crowd_goal_blocked,crowd_goal_truncated,crowd_goal_observe_ns,crowd_goal_invalid"
        + ",crowd_request_observations,crowd_request_inspected,crowd_request_nearby,crowd_request_blocked,crowd_request_truncated,crowd_request_observe_ns,crowd_request_invalid"
        + ",tactical_close_start_required,tactical_close_repath_required,tactical_close_start_ns,tactical_close_repath_ns"
        + ",tactical_pressure_override_start,tactical_pressure_override_repath"
        + ",tactical_close_bypass_returned_start,tactical_close_bypass_returned_repath"
        + ",tactical_close_bypass_installed,tactical_close_bypass_held,tactical_close_bypass_progress"
        + ",tactical_kept_start,tactical_kept_repath,tactical_kept_close_start,tactical_kept_close_repath"
        + ",tactical_retargeted_start,tactical_retargeted_repath"
        + ",tactical_retired_target_invalid,tactical_retired_target_changed,tactical_retired_path_replaced,tactical_retired_path_finished"
        + ",tactical_retired_close_direct,tactical_retired_geometry_invalid,tactical_retired_expired,tactical_retired_blocked,tactical_retired_other"
        + ",tactical_retired_close_target_invalid,tactical_retired_close_target_changed,tactical_retired_close_path_replaced,tactical_retired_close_path_finished"
        + ",tactical_retired_close_close_direct,tactical_retired_close_geometry_invalid,tactical_retired_close_expired,tactical_retired_close_blocked,tactical_retired_close_other"
        + ",tactical_close_skip_start_in_melee,tactical_close_skip_start_no_blocker,tactical_close_skip_start_motion_unproven,tactical_close_skip_start_no_snapshot"
        + ",tactical_close_skip_repath_in_melee,tactical_close_skip_repath_no_blocker,tactical_close_skip_repath_motion_unproven,tactical_close_skip_repath_no_snapshot";
    public static final String PHASE33_HEADER = PHASE32_HEADER
        + ",tactical_target_grounded,tactical_target_low_airborne,tactical_target_reject_airborne"
        + ",tactical_target_reject_partial_y,tactical_target_reject_medium_or_pose,tactical_target_reject_endpoint"
        + ",tactical_target_reject_floor,tactical_target_reject_other,approach_target_airborne,approach_target_grounded,tactical_low_airborne_returned,tactical_measured_occupancy_used";
    /** Independent Phase4 schema23 extends exact Phase33 schema7 only. */
    public enum CombinedEvent { SHARED_SUPPLIED,SHARED_HANDOFF,SHARED_NOT_HANDED,SHARED_ORIGINAL_RETURNED,SHARED_LOCAL_RETURNED,SHARED_RETARGET_RETURNED,SHARED_OVERRIDE_INSTALLED,SHARED_OVERRIDE_HELD,SHARED_OVERRIDE_PROGRESS,NESTED_FLOW_BYPASSED,NESTED_NATIVE_SEARCH_COMPLETED }
    public static final String PHASE4_HEADER=PHASE33_HEADER+","+
        java.util.Arrays.stream(CombinedEvent.values()).map(event->"combined_"+event.name().toLowerCase(java.util.Locale.ROOT))
            .collect(java.util.stream.Collectors.joining(","));
    /** One classified observation when the runtime examines the target state. A supported
     * target is not a successful alternative route, and a rejected target is not an attack. */
    public enum TargetAssessment { GROUNDED, LOW_AIRBORNE, REJECT_AIRBORNE, REJECT_PARTIAL_Y,
        REJECT_MEDIUM_OR_POSE, REJECT_ENDPOINT, REJECT_FLOOR, REJECT_OTHER }
    public enum CrowdSource { GOAL_TICK, NATURAL_REQUEST }
    public enum CloseSkip { IN_MELEE, NO_BLOCKER, MOTION_UNPROVEN, NO_SNAPSHOT }
    public enum RouteRetireReason { TARGET_INVALID, TARGET_CHANGED, PATH_REPLACED, PATH_FINISHED,
        CLOSE_DIRECT, GEOMETRY_INVALID, EXPIRED, BLOCKED, OTHER }
    public enum Sector { FRONT, LEFT, RIGHT, REAR, UNKNOWN }
    public enum TacticalFallback { UNSUPPORTED, CLOSE_OR_DIRECT, COOLDOWN_OR_STABLE, BUDGET, NO_ROUTE, VALIDATION, ERROR }
    // Order is the CSV partition for the first observed rejection; no speculative visibility probe.
    public enum TacticalUnsupported { IDENTITY, TARGET_STATE, MOB_STATE, MOB_SHAPE, HEIGHT, RANGE_OR_TOLERANCE,
        NAVIGATION_FLAGS, VISIBILITY_UNKNOWN, VISIBILITY_NEGATIVE, ENDPOINT, ORIGINAL_PATH, OTHER }

    /** Relative horizontal position, using Minecraft yaw (0 looks south/+Z). No world access. */
    public static Sector sector(double dx, double dz, double yaw) {
        if (!Double.isFinite(dx) || !Double.isFinite(dz) || !Double.isFinite(yaw)
                || (dx == 0 && dz == 0)) return Sector.UNKNOWN;
        double angle = Math.toRadians(yaw);
        double forwardX = -Math.sin(angle), forwardZ = Math.cos(angle);
        double dot = dx*forwardX + dz*forwardZ, left = dx*forwardZ - dz*forwardX;
        if (!Double.isFinite(dot) || !Double.isFinite(left)) return Sector.UNKNOWN;
        if (dot >= Math.abs(left)) return Sector.FRONT;
        if (dot <= -Math.abs(left)) return Sector.REAR;
        return left > 0 ? Sector.LEFT : Sector.RIGHT;
    }
    // The reason order defines the stable Phase 2.1 CSV column order.
    public enum FallbackReason { UNSUPPORTED, TARGET_OR_RANGE, WAITING, BUDGET, NO_ROUTE, VALIDATION, ERROR }
    public enum Kind { START, REPATH }
    private static final int PHASE21_STRIDE = 27, PHASE3_STRIDE = 85, PHASE31_STRIDE = 135, PHASE32_STRIDE = 192, PHASE33_STRIDE = 204, PHASE4_STRIDE=PHASE33_STRIDE+CombinedEvent.values().length;
    public static final int OCCUPANCY_TARGET_CAP = 32, FIRST_ATTACK_TABLE_CAP = 2048;
    private static final int ATTACK_PROBE_CAP = 16;
    private static final int TACTICAL_ATTEMPTS = 27, TACTICAL_ACCEPTED = 28, TACTICAL_FALLBACKS = 29,
        TACTICAL_ROUTE_NS = 30, TACTICAL_CHOICE = 31, TACTICAL_REASON = 36,
        APPROACH = 43, CLOSE = 48, OCCUPANCY_TARGETS = 53, OCCUPANCY_DROPPED = 57,
        ATTACK_ATTEMPT = 58, ATTACK_SUCCESS = 63, FIRST_ATTACK = 68, FIRST_ATTACK_DROPPED = 73, PRE_ATTACK_NEAR = 74, PRE_ATTACK_CLOSE = 79,
        PRE_ATTACK_DROPPED = 84;
    private static final int TACTICAL_START = 85, TACTICAL_REPATH = 90, TACTICAL_UNSUPPORTED_DETAIL = 95,
        TACTICAL_NO_ROUTE_ORIGINAL = 107, TACTICAL_INSTALL_KIND = 108, TACTICAL_INSTALLED_SECTOR = 110,
        TACTICAL_HELD = 115, TACTICAL_PROGRESS = 120, TACTICAL_WAYPOINT_PASSED = 125, TACTICAL_PRESSURE_DIRECT = 130,
        TACTICAL_SPLICE_RETURNED = 131, TACTICAL_SPECULATIVE_RETURNED = 132, TACTICAL_CACHED_KIND = 133;
    private static final int CROWD_GOAL = 135, CROWD_REQUEST = 142, CLOSE_REQUIRED_KIND = 149, CLOSE_COST_KIND = 151,
        PRESSURE_OVERRIDE_KIND = 153, CLOSE_RETURN_KIND = 155, CLOSE_INSTALLED = 157, CLOSE_HELD = 158, CLOSE_PROGRESS = 159,
        KEPT_KIND = 160, KEPT_CLOSE_KIND = 162, RETARGETED_KIND = 164, RETIRED_REASON = 166, RETIRED_CLOSE_REASON = 175, CLOSE_SKIP_START = 184, CLOSE_SKIP_REPATH = 188;

    private final long[] cells; // bounded per-tick measurements, allocated once
    private final int mode, stride;
    private final int limit;
    private int size;
    private boolean open, stopping;
    private long firstStart, tickStart, requestStart, searchStart;
    private Kind kind;
    private Object actor;
    private boolean searching;
    // At most 32 target identities for this tick only. No raw target IDs are written.
    private final int[] occupancyIds, occupancyMasks;
    private int occupancySize;
    // Capture-local first-observed attacker/target pairs. Bounded probing; no persistent identities.
    private final long[] firstAttackKeys;
    private final boolean[] firstAttackUsed;

    public Capture(int ticks) { this(ticks, -1, 1); } // legacy Phase 1 fixture
    public Capture(int ticks, int mode) { this(ticks, mode, mode < 0 ? 1 : 2); } // Phase 2 fixture
    public Capture(int ticks, int mode, boolean phase21) {
        this(ticks, mode, phase21 ? 3 : (mode < 0 ? 1 : 2));
    }
    public Capture(int ticks, int mode, int schema) {
        if (schema < 1 || (schema > 7 && schema != 23) || (schema == 1 ? mode != -1 : mode < 0 || mode > (schema==23?3:schema>=4?2:1)))
            throw new IllegalArgumentException("Invalid capture mode/schema");
        this.mode = mode;
        stride = switch (schema) { case 1 -> 9; case 2 -> 16; case 3 -> PHASE21_STRIDE; case 4 -> PHASE3_STRIDE; case 5 -> PHASE31_STRIDE; case 6 -> PHASE32_STRIDE; case 7 -> PHASE33_STRIDE; default -> PHASE4_STRIDE; };
        if (ticks < MIN_TICKS || ticks > MAX_TICKS) throw new IllegalArgumentException("ticks out of range");
        limit = ticks;
        cells = new long[ticks * stride];
        occupancyIds = new int[stride >= PHASE3_STRIDE ? OCCUPANCY_TARGET_CAP : 0];
        occupancyMasks = new int[occupancyIds.length];
        firstAttackKeys = new long[stride >= PHASE3_STRIDE ? FIRST_ATTACK_TABLE_CAP : 0];
        firstAttackUsed = new boolean[firstAttackKeys.length];
    }
    public int size() { return size; }
    public int limit() { return limit; }
    public boolean isOpen() { return open; }
    public boolean done() { return !open && (size == limit || stopping); }

    public void beginTick(long now) {
        if (open || done()) return;
        open = true;
        if (size == 0) firstStart = now;
        tickStart = now;
        occupancySize = 0;
        cells[size * stride + 8] = now - firstStart;
    }
    public void finishTick(long now) {
        if (!open) return;
        cells[size * stride] = now - tickStart;
        size++;
        open = false;
        clearRequest();
    }
    public void stop() { stopping = true; }
    /** Drop an interrupted tick, never count a partial tick as a full one. */
    public void shutdown() {
        stopping = true;
        open = false;
        clearRequest();
    }
    public void goalTick() { if (open) cells[size * stride + 7]++; }
    public void beginRequest(Kind k, Object mob, long now) {
        if (!open || actor != null || mob == null) return;
        kind = k;
        actor = mob;
        requestStart = now;
    }
    public boolean tracking(Kind k, Object mob) { return actor != null && actor == mob && kind == k; }
    public void finishRequest(Kind k, Object mob, long now) {
        if (!tracking(k, mob)) return;
        int offset = size * stride + (k == Kind.START ? 1 : 3);
        cells[offset]++;
        cells[offset + 1] += now - requestStart;
        clearRequest();
    }
    public boolean matchesActor(Object mob) { return open && actor != null && actor == mob; }
    private boolean nestedCombinedSearch;
    public void beginSearch(Object mob, long now) {beginSearch(mob,now,false);}
    public void beginSearch(Object mob,long now,boolean speculative){
        if (!matchesActor(mob) || searching) return;
        searching = true;
        nestedCombinedSearch=combinedOpen()&&speculative;
        searchStart = now;
    }
    public void finishSearch(Object mob, long now) {
        if (!matchesActor(mob) || !searching) return;
        cells[size * stride + 5]++;
        cells[size * stride + 6] += now - searchStart;
        if(nestedCombinedSearch)combined(CombinedEvent.NESTED_NATIVE_SEARCH_COMPLETED);
        nestedCombinedSearch=false;
        searching = false;
    }
    private void clearRequest() {
        actor = null;
        kind = null;
        searching = false;nestedCombinedSearch=false;
    }
    public int mode() { return mode; }
    public void flowRoute(boolean hit, long elapsedNs) {
        flowRoute(hit, elapsedNs, FallbackReason.UNSUPPORTED);
    }
    public void flowRoute(boolean hit, long elapsedNs, FallbackReason reason) {
        if (!open || !performanceMode()) return;
        cells[size * stride + (hit ? 9 : 10)]++;
        cells[size * stride + 15] += Math.max(0, elapsedNs);
        if (!hit && stride >= PHASE21_STRIDE)
            cells[size * stride + 20 + (reason == null ? FallbackReason.ERROR : reason).ordinal()]++;
    }
    private void phase21Counter(int column) {
        if (open && performanceMode() && stride >= PHASE21_STRIDE) cells[size * stride + column]++;
    }
    public void flowGeometryStarted() { phase21Counter(16); }
    public void flowGeometryCompleted() { phase21Counter(17); }
    public void flowGeometryReused() { phase21Counter(18); }
    public void flowGoalObsolete() { phase21Counter(19); }
    public void flowBuildStarted() {
        if (open && performanceMode()) cells[size * stride + 11]++;
    }
    public void flowBuildCompleted() {
        if (open && performanceMode()) cells[size * stride + 12]++;
    }
    public void flowBuildWork(int units, long elapsedNs) {
        if (!open || !performanceMode()) return;
        cells[size * stride + 13] += Math.max(0, units);
        cells[size * stride + 14] += Math.max(0, elapsedNs);
    }
    private boolean performanceMode(){return mode==1||mode==3;}
    private boolean tacticalMode(){return mode==2||mode==3;}
    public boolean combinedOpen(){return open&&mode==3&&stride==PHASE4_STRIDE;}
    // Opaque token marker has no back-reference to the capture, entity or Path.
    private final Object combinedEpoch=new Object();
    public Object combinedEpoch(){return combinedEpoch;}
    public void combined(CombinedEvent event){
        if(combinedOpen()&&event!=null)cells[size*stride+PHASE33_STRIDE+event.ordinal()]++;
    }
    private boolean phase3Open() { return open && stride >= PHASE3_STRIDE; }
    private boolean phase31Tactical() { return open && tacticalMode() && stride >= PHASE31_STRIDE; }
    private static int tacticalStage(Kind kind) {
        if (kind == null) throw new IllegalArgumentException("Tactical request kind is required");
        return kind == Kind.START ? TACTICAL_START : TACTICAL_REPATH;
    }
    /** Legacy schema4 fixture API; schema5 always requires an explicit request kind. */
    public void tacticalAccepted(Sector sector, long elapsedNs) {
        if (stride == PHASE3_STRIDE) tacticalAccepted(Kind.REPATH, sector, elapsedNs);
    }
    public void tacticalAccepted(Kind kind, Sector sector, long elapsedNs) {
        if (!phase3Open() || !tacticalMode()) return;
        int offset = size * stride, stage = tacticalStage(kind);
        cells[offset + TACTICAL_ATTEMPTS]++;
        cells[offset + TACTICAL_ACCEPTED]++;
        cells[offset + TACTICAL_ROUTE_NS] += Math.max(0, elapsedNs);
        cells[offset + TACTICAL_CHOICE + sectorIndex(sector)]++;
        if (phase31Tactical()) {
            cells[offset + stage]++;
            cells[offset + stage + 1]++;
        }
    }
    /** Legacy schema4 fixture API; schema5 always requires an explicit request kind. */
    public void tacticalFallback(TacticalFallback reason, long elapsedNs) {
        if (stride == PHASE3_STRIDE) tacticalFallback(Kind.REPATH, reason, null, elapsedNs);
    }
    public void tacticalFallback(Kind kind, TacticalFallback reason, TacticalUnsupported detail, long elapsedNs) {
        if (!phase3Open() || !tacticalMode()) return;
        int offset = size * stride, stage = tacticalStage(kind);
        TacticalFallback outcome = reason == null ? TacticalFallback.ERROR : reason;
        cells[offset + TACTICAL_ATTEMPTS]++;
        cells[offset + TACTICAL_FALLBACKS]++;
        cells[offset + TACTICAL_ROUTE_NS] += Math.max(0, elapsedNs);
        cells[offset + TACTICAL_REASON + outcome.ordinal()]++;
        if (phase31Tactical()) {
            cells[offset + stage]++;
            cells[offset + stage + 2]++;
            if (outcome == TacticalFallback.BUDGET) cells[offset + stage + 3]++;
            if (outcome == TacticalFallback.UNSUPPORTED) {
                cells[offset + stage + 4]++;
                TacticalUnsupported rejection = detail == null ? TacticalUnsupported.OTHER : detail;
                cells[offset + TACTICAL_UNSUPPORTED_DETAIL + rejection.ordinal()]++;
            }
            if (outcome == TacticalFallback.NO_ROUTE && detail == TacticalUnsupported.ORIGINAL_PATH)
                cells[offset + TACTICAL_NO_ROUTE_ORIGINAL]++;
        }
    }
    /** Only confirmed currentPath identity; canStart pending alone is not installation. */
    public void tacticalInstalled(Kind kind, Sector selectedSector) {
        if (!phase31Tactical()) return;
        int offset = size * stride;
        tacticalStage(kind); // enforce explicit START/REPATH
        cells[offset + TACTICAL_INSTALL_KIND + kind.ordinal()]++;
        cells[offset + TACTICAL_INSTALLED_SECTOR + sectorIndex(selectedSector)]++;
    }
    /** One observed held, unfinished tactical Path per eligible actor callback. */
    public void tacticalHeld(Sector selectedSector, boolean advanced) {
        if (!phase31Tactical()) return;
        int offset = size * stride, sector = sectorIndex(selectedSector);
        cells[offset + TACTICAL_HELD + sector]++;
        if (advanced) cells[offset + TACTICAL_PROGRESS + sector]++;
    }
    /** The path index passed its designated waypoint; not a physical contact or arrival. */
    public void tacticalWaypointPassed(Sector selectedSector) {
        if (!phase31Tactical()) return;
        cells[size * stride + TACTICAL_WAYPOINT_PASSED + sectorIndex(selectedSector)]++;
    }
    public void tacticalPressureDirect() {
        if (phase31Tactical()) cells[size * stride + TACTICAL_PRESSURE_DIRECT]++;
    }
    public void tacticalSpliceReturned() {
        if (phase31Tactical()) cells[size * stride + TACTICAL_SPLICE_RETURNED]++;
    }
    public void tacticalSpeculativeReturned() {
        if (phase31Tactical()) cells[size * stride + TACTICAL_SPECULATIVE_RETURNED]++;
    }
    /** Natural cached-currentPath return; no new native search is implied. */
    public void tacticalCachedRequest(Kind kind) {
        if (!phase31Tactical()) return;
        tacticalStage(kind);
        cells[size * stride + TACTICAL_CACHED_KIND + kind.ordinal()]++;
    }
    private boolean phase32Tactical() { return open && tacticalMode() && stride >= PHASE32_STRIDE; }
    private void phase32Counter(int column) {
        if (phase32Tactical()) cells[size * stride + column]++;
    }
    private void phase32Kind(int column,Kind kind) {
        if (!phase32Tactical()) return;
        tacticalStage(kind);
        cells[size * stride + column + kind.ordinal()]++;
    }

    /**
     * Actual bounded snapshot observation, not a reservation count. GOAL_TICK collects
     * actor positions; NATURAL_REQUEST applies the blocked-follower classifier.
     * Invalid instrumentation is separately visible rather than converted into a sample.
     */
    public void tacticalCrowdObserved(CrowdSource source,int inspected,int nearby,boolean blocked,boolean truncated,long elapsedNs) {
        if (!phase32Tactical() || source == null) return;
        int offset = size * stride + (source == CrowdSource.GOAL_TICK ? CROWD_GOAL : CROWD_REQUEST);
        if (inspected < 0 || nearby < 0 || nearby > inspected || (source == CrowdSource.GOAL_TICK && blocked)) {
            cells[offset + 6]++;
            return;
        }
        cells[offset]++;
        cells[offset + 1] += inspected;
        cells[offset + 2] += nearby;
        if (blocked) cells[offset + 3]++;
        if (truncated) cells[offset + 4]++;
        cells[offset + 5] += Math.max(0,elapsedNs);
    }
    public void tacticalCloseRerouteRequired(Kind kind) { phase32Kind(CLOSE_REQUIRED_KIND,kind); }
    public void tacticalCloseRerouteCost(Kind kind,long elapsedNs) {
        if (!phase32Tactical()) return;
        tacticalStage(kind);
        cells[size * stride + CLOSE_COST_KIND + kind.ordinal()] += Math.max(0,elapsedNs);
    }
    public void tacticalPressureOverride(Kind kind) { phase32Kind(PRESSURE_OVERRIDE_KIND,kind); }
    public void tacticalCloseBypassReturned(Kind kind) { phase32Kind(CLOSE_RETURN_KIND,kind); }
    public void tacticalCloseBypassInstalled() { phase32Counter(CLOSE_INSTALLED); }
    public void tacticalCloseBypassHeld(boolean advanced) {
        if (!phase32Tactical()) return;
        cells[size * stride + CLOSE_HELD]++;
        if (advanced) cells[size * stride + CLOSE_PROGRESS]++;
    }
    /** Exact pre-existing currentPath retained. Not a new alternative/installation event. */
    public void tacticalRouteKept(Kind kind,boolean closeBypass) {
        phase32Kind(KEPT_KIND,kind);
        if (closeBypass) phase32Kind(KEPT_CLOSE_KIND,kind);
    }
    /** A rebuilt private prefix path returned to a fresh target; subset of returned alternatives. */
    public void tacticalRouteRetargeted(Kind kind) { phase32Kind(RETARGETED_KIND,kind); }
    /** One actual tracked token retirement; PATH_FINISHED is not necessarily a failure. */
    public void tacticalRouteRetired(RouteRetireReason reason,boolean closeBypass) {
        if (!phase32Tactical()) return;
        int n=(reason==null ? RouteRetireReason.OTHER : reason).ordinal();
        cells[size * stride + RETIRED_REASON + n]++;
        if (closeBypass) cells[size * stride + RETIRED_CLOSE_REASON + n]++;
    }

    /** Only an observed close-gate direct result; not a partition of every direct fallback. */
    public void tacticalCloseSkip(Kind kind,CloseSkip reason) {
        if (!phase32Tactical() || reason == null) return;
        tacticalStage(kind);
        int start=kind==Kind.START ? CLOSE_SKIP_START : CLOSE_SKIP_REPATH;
        cells[size*stride+start+reason.ordinal()]++;
    }

    public void tacticalTargetAssessment(TargetAssessment assessment) {
        if (open && tacticalMode() && stride >= PHASE33_STRIDE && assessment != null)
            cells[size * stride + PHASE32_STRIDE + assessment.ordinal()]++;
    }

    /** Partition the actual near-position callbacks by the server's target onGround flag.
     * Counts samples, not distinct players or elapsed air time. No world scan. */
    public void approachTargetGround(boolean grounded) {
        if (open && stride >= PHASE33_STRIDE)
            cells[size * stride + PHASE32_STRIDE + (grounded ? 9 : 8)]++;
    }

    public void tacticalLowAirborneReturned() {
        if (open && tacticalMode() && stride >= PHASE33_STRIDE)
            cells[size * stride + PHASE32_STRIDE + 10]++;
    }
    public void tacticalMeasuredOccupancyUsed() {
        if (open && tacticalMode() && stride >= PHASE33_STRIDE)
            cells[size * stride + PHASE32_STRIDE + 11]++;
    }

    private static int sectorIndex(Sector sector) { return (sector == null ? Sector.UNKNOWN : sector).ordinal(); }

    /** Each sample is one eligible goal callback's measured near-player position, not an attack. */
    public void approachSample(int mobId, int targetId, Sector sector, boolean close) {
        if (!phase3Open()) return;
        int offset = size * stride, index = sectorIndex(sector);
        cells[offset + APPROACH + index]++;
        if (close) cells[offset + CLOSE + index]++;
        int pairSlot = attackPairSlot(attackKey(mobId,targetId));
        if (pairSlot < 0) cells[offset + PRE_ATTACK_DROPPED]++;
        else if (!firstAttackUsed[pairSlot]) {
            cells[offset + PRE_ATTACK_NEAR + index]++;
            if (close) cells[offset + PRE_ATTACK_CLOSE + index]++;
        }
        if (index >= Sector.UNKNOWN.ordinal()) return;
        for (int i = 0; i < occupancySize; i++) {
            if (occupancyIds[i] == targetId) {
                int oldMask = occupancyMasks[i], nextMask = oldMask | (1 << index);
                if (oldMask != nextMask) {
                    occupancyMasks[i] = nextMask;
                    cells[offset + OCCUPANCY_TARGETS + Integer.bitCount(nextMask) - 1]++;
                }
                return;
            }
        }
        if (occupancySize == occupancyIds.length) {
            cells[offset + OCCUPANCY_DROPPED]++;
            return;
        }
        occupancyIds[occupancySize] = targetId;
        occupancyMasks[occupancySize++] = 1 << index;
        cells[offset + OCCUPANCY_TARGETS]++;
    }


    /**
     * Actual vanilla tryAttack invocation and return value; success != measured damage.
     * First attack is the first observed pair in this capture, not first-ever attack.
     */
    public void attackResult(int mobId, int targetId, Sector sector, boolean success) {
        if (!phase3Open()) return;
        int offset = size * stride, index = sectorIndex(sector);
        cells[offset + ATTACK_ATTEMPT + index]++;
        if (success) cells[offset + ATTACK_SUCCESS + index]++;
        long key = attackKey(mobId,targetId);
        int slot = attackPairSlot(key);
        if (slot < 0) {
            cells[offset + FIRST_ATTACK_DROPPED]++;
            return;
        }
        if (!firstAttackUsed[slot]) {
            firstAttackUsed[slot] = true;
            firstAttackKeys[slot] = key;
            cells[offset + FIRST_ATTACK + index]++;
        }
    }

    private static long attackKey(int mobId,int targetId) {
        return ((long)mobId << 32) | (targetId & 0xffffffffL);
    }
    /** Find a matching or empty slot, or -1 on bounded-probe overflow. Never mutate on a sample. */
    private int attackPairSlot(long key) {
        long mix = key ^ (key >>> 33);
        mix *= 0xff51afd7ed558ccdL;
        mix ^= mix >>> 33;
        mix *= 0xc4ceb9fe1a85ec53L;
        mix ^= mix >>> 33;
        int slot = (int)mix & (FIRST_ATTACK_TABLE_CAP - 1);
        for (int probe = 0; probe < ATTACK_PROBE_CAP; probe++) {
            if (!firstAttackUsed[slot] || firstAttackKeys[slot] == key) return slot;
            slot = (slot + 1) & (FIRST_ATTACK_TABLE_CAP - 1);
        }
        return -1;
    }
    public void writeCsv(Writer out) throws IOException {
        if (!done()) throw new IllegalStateException("capture still active");
        out.write(mode < 0 ? HEADER : stride == PHASE4_STRIDE ? PHASE4_HEADER : stride == PHASE33_STRIDE ? PHASE33_HEADER : stride == PHASE32_STRIDE ? PHASE32_HEADER : stride == PHASE31_STRIDE ? PHASE31_HEADER : stride == PHASE3_STRIDE ? PHASE3_HEADER
            : stride == PHASE21_STRIDE ? PHASE21_HEADER : PHASE2_HEADER);
        out.write('\n');
        for (int tick = 0; tick < size; tick++) {
            out.write(Integer.toString(tick + 1));
            for (int col = 0; col < stride; col++) {
                if (col == 9) { out.write(','); out.write(Integer.toString(mode)); }
                out.write(',');
                out.write(Long.toString(cells[tick * stride + col]));
            }
            out.write('\n');
        }
    }
}
