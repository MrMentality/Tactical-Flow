package com.mentality.tacticalflow.diagnostics;

import java.io.StringWriter;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class CaptureTest {
    private static String[] csv(Capture c) throws Exception {
        var out = new StringWriter();
        c.writeCsv(out);
        return out.toString().split("\n");
    }
    @Test void firstTickIsZeroBasedInTimeButOneBasedInSequence() throws Exception {
        var c = new Capture(20); var mob = new Object();
        c.goalTick(); c.beginRequest(Capture.Kind.START, mob, 50); // calls before first complete tick ignored
        c.beginTick(100); c.goalTick();
        c.beginRequest(Capture.Kind.START, mob, 110); c.beginSearch(mob, 115); c.finishSearch(mob, 124);
        c.finishRequest(Capture.Kind.START, mob, 130); c.finishTick(140);
        c.beginTick(200); c.goalTick(); c.beginRequest(Capture.Kind.REPATH, mob, 205);
        c.finishRequest(Capture.Kind.REPATH, mob, 215); // cached path: request, but no actual graph search
        c.stop(); assertFalse(c.done()); c.finishTick(230);
        assertArrayEquals(new String[]{Capture.HEADER,"1,40,1,20,0,0,1,9,1,0","2,30,0,0,1,10,0,0,1,100"},csv(c));
    }
    @Test void filteringAndPartialTicks() throws Exception {
        var c = new Capture(20); var mob = new Object(); var other = new Object();
        c.beginTick(100); c.beginRequest(Capture.Kind.REPATH,mob,110);
        c.beginSearch(other,115); c.finishSearch(other,120);
        c.finishRequest(Capture.Kind.START,mob,123); c.finishRequest(Capture.Kind.REPATH,other,125);
        c.finishRequest(Capture.Kind.REPATH,mob,130); c.finishTick(140);
        c.beginTick(180); c.goalTick(); c.shutdown();
        assertArrayEquals(new String[]{Capture.HEADER,"1,40,0,0,1,20,0,0,0,0"},csv(c));
    }
    @Test void boundedDurationAndNoOverrun() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new Capture(19));
        assertThrows(IllegalArgumentException.class, () -> new Capture(12001));
        var c = new Capture(20);
        for(int i=0;i<100;i++){ c.beginTick(50L*i); c.finishTick(50L*i+4); }
        assertTrue(c.done()); assertEquals(20,c.size()); assertEquals(21,csv(c).length);
    }
    @Test void phase2CountersAndModeArePerTick() throws Exception {
        var c = new Capture(20,1);
        c.flowRoute(true,99); c.flowBuildStarted(); // ignored before tick
        c.beginTick(100);
        c.flowBuildStarted(); c.flowBuildWork(16, 5);
        c.flowRoute(false,7); c.flowRoute(true,10); c.finishTick(140);
        c.beginTick(150); c.flowBuildWork(21,8); c.flowBuildCompleted();
        c.stop(); c.finishTick(170);
        assertArrayEquals(new String[]{Capture.PHASE2_HEADER,
            "1,40,0,0,0,0,0,0,0,0,1,1,1,1,0,16,5,17",
            "2,20,0,0,0,0,0,0,0,50,1,0,0,0,1,21,8,0"},csv(c));
    }
    @Test void offCaptureKeepsAllFlowCountersZero() throws Exception {
        var c = new Capture(20,0);
        c.beginTick(100); c.flowRoute(true,7); c.flowRoute(false,8);
        c.flowBuildStarted(); c.flowBuildCompleted(); c.flowBuildWork(1,9);
        c.stop(); c.finishTick(140);
        assertArrayEquals(new String[]{Capture.PHASE2_HEADER,
            "1,40,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0"},csv(c));
        assertThrows(IllegalArgumentException.class, () -> new Capture(20,2));
    }
    @Test void phase21TracksGeometryAndPartitionsFallbackReasons() throws Exception {
        var c = new Capture(20,1,true);
        c.flowGeometryStarted(); // not recording yet
        c.beginTick(100);
        c.flowGeometryStarted(); c.flowGeometryCompleted();
        c.flowGeometryReused(); c.flowGeometryReused(); c.flowGoalObsolete();
        for (var reason : Capture.FallbackReason.values()) c.flowRoute(false,1,reason);
        c.flowRoute(true,3,Capture.FallbackReason.ERROR); // hits never increment a reason
        c.flowRoute(false,2); // legacy fallback contributes UNSUPPORTED
        c.flowBuildStarted(); c.flowBuildCompleted(); c.flowBuildWork(5,6);
        c.stop(); c.finishTick(140);
        assertArrayEquals(new String[]{Capture.PHASE21_HEADER,
            "1,40,0,0,0,0,0,0,0,0,1,1,8,1,1,5,6,12,1,1,2,1,2,1,1,1,1,1,1"},csv(c));
    }
    @Test void phase21OffAndPartialTickDoNotLeakCounters() throws Exception {
        var c = new Capture(20,0,true);
        c.beginTick(100); c.flowGeometryStarted(); c.flowGeometryCompleted(); c.flowGeometryReused();
        c.flowGoalObsolete(); c.flowRoute(false,9,Capture.FallbackReason.WAITING);
        c.finishTick(140);
        c.beginTick(160); c.goalTick(); c.shutdown();
        var rows=csv(c); assertEquals(2,rows.length);
        assertEquals(Capture.PHASE21_HEADER,rows[0]);
        var cols=rows[1].split(",");
        assertEquals(29,cols.length);
        for (int i=2;i<cols.length;i++) assertEquals("0",cols[i]);
        assertThrows(IllegalArgumentException.class, ()->new Capture(20,-1,true));
    }
    @Test void stopWhileArmedProducesOnlyHeader() throws Exception {
        var c = new Capture(20);
        assertThrows(IllegalStateException.class, ()->c.writeCsv(new StringWriter()));
        c.stop(); c.beginTick(100); c.finishTick(110);
        assertArrayEquals(new String[]{Capture.HEADER},csv(c));
    }
    private static long col(String[] rows, int row, String name) {
        String[] header=rows[0].split(","), values=rows[row].split(",");
        for(int i=0;i<header.length;i++) if (header[i].equals(name)) return Long.parseLong(values[i]);
        throw new AssertionError("Missing column "+name);
    }
    @Test void actualBearingUsesMinecraftYawAndKnownQuadrants() {
        assertEquals(Capture.Sector.FRONT,Capture.sector(0,5,0));
        assertEquals(Capture.Sector.REAR,Capture.sector(0,-5,0));
        assertEquals(Capture.Sector.LEFT,Capture.sector(5,0,0));
        assertEquals(Capture.Sector.RIGHT,Capture.sector(-5,0,0));
        assertEquals(Capture.Sector.FRONT,Capture.sector(-5,0,90));
        assertEquals(Capture.Sector.FRONT,Capture.sector(0,-5,180));
        assertEquals(Capture.Sector.UNKNOWN,Capture.sector(0,0,180));
        assertEquals(Capture.Sector.UNKNOWN,Capture.sector(Double.NaN,1,0));
    }
    @Test void phase3KeepsModesDistinctAndRecordsActualBehaviorInAllModes() throws Exception {
        for(int mode=0;mode<3;mode++) {
            var c=new Capture(20,mode,4);
            c.beginTick(0);
            c.tacticalAccepted(Capture.Sector.REAR,11);
            c.tacticalFallback(Capture.TacticalFallback.NO_ROUTE,13);
            c.flowRoute(false,7,Capture.FallbackReason.WAITING);
            c.flowGeometryCompleted();
            c.goalTick(); c.approachSample(1,2,Capture.Sector.FRONT,true);
            c.attackResult(1,2,Capture.Sector.FRONT,false);
            c.stop(); c.finishTick(100);
            String[] rows=csv(c);
            assertEquals(Capture.PHASE3_HEADER,rows[0]);
            assertEquals(87,rows[1].split(",").length);
            assertEquals(mode,col(rows,1,"mode"));
            assertEquals(mode==2?2:0,col(rows,1,"tactical_attempts"));
            assertEquals(mode==2?1:0,col(rows,1,"tactical_choice_rear"));
            assertEquals(mode==2?1:0,col(rows,1,"tactical_fallback_no_route"));
            assertEquals(mode==1?1:0,col(rows,1,"flow_fallback_waiting"));
            assertEquals(mode==1?1:0,col(rows,1,"flow_geometry_completed"));
            assertEquals(1,col(rows,1,"approach_front"));
            assertEquals(1,col(rows,1,"pre_attack_near_front"));
            assertEquals(1,col(rows,1,"pre_attack_close_front"));
            assertEquals(1,col(rows,1,"first_attack_front"));
            assertEquals(0,col(rows,1,"attack_success_front"));
        }
        assertThrows(IllegalArgumentException.class,()->new Capture(20,2,true));
        assertThrows(IllegalArgumentException.class,()->new Capture(20,3,4));
    }
    @Test void occupancyPerTargetAndFirstAttackAcrossTicks() throws Exception {
        var c=new Capture(20,2,4);
        c.beginTick(0);
        for(var sector:Capture.Sector.values()) {
            c.goalTick(); c.approachSample(sector.ordinal(),7,sector,true);
        }
        c.goalTick(); c.approachSample(9,8,Capture.Sector.FRONT,false);
        c.goalTick(); c.approachSample(0,7,Capture.Sector.FRONT,true); // repeated sector
        c.attackResult(0,7,Capture.Sector.FRONT,false);
        c.attackResult(0,7,Capture.Sector.REAR,true); // repeated pair, different sector
        c.finishTick(100);
        c.beginTick(200);
        c.goalTick(); c.approachSample(0,7,Capture.Sector.REAR,true); // post-first-attack
        c.goalTick(); c.approachSample(0,8,Capture.Sector.LEFT,true); // different pair, pre-attack
        c.attackResult(0,8,Capture.Sector.LEFT,true);
        c.stop(); c.finishTick(300);
        String[] rows=csv(c);
        assertEquals(2,col(rows,1,"approach_targets_sampled"));
        for(String suffix:new String[]{"two_plus","three_plus","four"})
            assertEquals(1,col(rows,1,"approach_targets_"+suffix));
        assertEquals(1,col(rows,1,"first_attack_front"));
        assertEquals(0,col(rows,1,"first_attack_rear"));
        assertEquals(1,col(rows,1,"attack_success_rear"));
        assertEquals(2,col(rows,2,"approach_targets_sampled"));
        assertEquals(0,col(rows,2,"approach_targets_two_plus"));
        assertEquals(0,col(rows,2,"pre_attack_near_rear"));
        assertEquals(1,col(rows,2,"pre_attack_near_left"));
        assertEquals(1,col(rows,2,"first_attack_left"));
    }
    @Test void captureLocalDedupAndOccupancyOverflowAreBoundedAndReported() throws Exception {
        var c=new Capture(20,0,4);
        c.beginTick(0);
        for(int i=0;i<40;i++){c.goalTick(); c.approachSample(i,i,Capture.Sector.LEFT,false);}
        for(int i=0;i<4096;i++) c.attackResult(i,1,Capture.Sector.FRONT,true);
        c.stop(); c.finishTick(100);
        String[] rows=csv(c);
        assertEquals(32,col(rows,1,"approach_targets_sampled"));
        assertEquals(8,col(rows,1,"approach_occupancy_dropped_samples"));
        assertEquals(4096,col(rows,1,"attack_attempt_front"));
        assertTrue(col(rows,1,"first_attack_front")<=Capture.FIRST_ATTACK_TABLE_CAP);
        assertTrue(col(rows,1,"first_attack_dropped_samples")>0);
        assertEquals(4096,col(rows,1,"first_attack_front")+col(rows,1,"first_attack_dropped_samples"));
    }
    @Test void phase31StageDetailsMechanismsAndInstallAreIndependent() throws Exception {
        var c=new Capture(20,2,5);
        c.beginTick(0);
        c.tacticalAccepted(Capture.Kind.START,Capture.Sector.REAR,11);
        c.tacticalSpliceReturned();
        c.tacticalFallback(Capture.Kind.START,Capture.TacticalFallback.BUDGET,null,7);
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.UNSUPPORTED,Capture.TacticalUnsupported.MOB_STATE,5);
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.UNSUPPORTED,null,9);
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.CLOSE_OR_DIRECT,null,1);
        c.tacticalPressureDirect();
        c.tacticalFallback(Capture.Kind.REPATH,Capture.TacticalFallback.NO_ROUTE,Capture.TacticalUnsupported.ORIGINAL_PATH,3);
        c.finishTick(100);
        c.beginTick(200);
        c.tacticalInstalled(Capture.Kind.START,Capture.Sector.REAR);
        c.tacticalHeld(Capture.Sector.REAR,false);
        c.tacticalHeld(Capture.Sector.LEFT,true);
        c.tacticalWaypointPassed(Capture.Sector.LEFT);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.LEFT,17);
        c.tacticalSpeculativeReturned();
        c.stop(); c.finishTick(300);
        String[] rows=csv(c);
        assertEquals(Capture.PHASE31_HEADER,rows[0]);
        assertEquals(rows[0].split(",").length,rows[1].split(",").length);
        assertEquals(2,col(rows,1,"tactical_start_attempts"));
        assertEquals(1,col(rows,1,"tactical_start_returned"));
        assertEquals(1,col(rows,1,"tactical_start_budget"));
        assertEquals(2,col(rows,1,"tactical_repath_unsupported"));
        assertEquals(1,col(rows,1,"tactical_unsupported_mob_state"));
        assertEquals(1,col(rows,1,"tactical_unsupported_other"));
        assertEquals(1,col(rows,1,"tactical_no_route_original"));
        assertEquals(1,col(rows,1,"tactical_pressure_direct"));
        assertEquals(1,col(rows,1,"tactical_splice_returned"));
        assertEquals(0,col(rows,1,"tactical_installed_start"));
        assertEquals(1,col(rows,2,"tactical_installed_start"));
        assertEquals(1,col(rows,2,"tactical_installed_rear"));
        assertEquals(1,col(rows,2,"tactical_speculative_returned"));
        assertEquals(1,col(rows,2,"tactical_held_rear"));
        assertEquals(0,col(rows,2,"tactical_progress_rear"));
        assertEquals(1,col(rows,2,"tactical_progress_left"));
        assertEquals(1,col(rows,2,"tactical_waypoint_passed_left"));
    }
    @Test void phase31OtherModesCannotLeakDecisionLifecycleCounters() throws Exception {
        for(int mode=0;mode<2;mode++) {
            var c=new Capture(20,mode,5);
            c.beginTick(0);
            c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.REAR,1);
            c.tacticalFallback(Capture.Kind.START,Capture.TacticalFallback.BUDGET,null,1);
            c.tacticalInstalled(Capture.Kind.REPATH,Capture.Sector.REAR);
            c.tacticalHeld(Capture.Sector.REAR,true);
            c.tacticalWaypointPassed(Capture.Sector.REAR);
            c.tacticalPressureDirect();c.tacticalSpliceReturned();c.tacticalSpeculativeReturned();
            c.goalTick(); c.approachSample(1,2,Capture.Sector.FRONT,true);
            c.stop();c.finishTick(100);
            String[] rows=csv(c);
            assertEquals(1,col(rows,1,"approach_front"));
            assertEquals(0,col(rows,1,"tactical_attempts"));
            String[] names=rows[0].split(",");
            for(int i=0;i<names.length;i++) if(names[i].startsWith("tactical_")) assertEquals(0,col(rows,1,names[i]));
        }
    }
    @Test void phase32CrowdObservationsAndCloseLifecycleAreSeparateFromKeptIdentity() throws Exception {
        var c=new Capture(20,2,6);
        c.beginTick(0);
        c.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,1,1,false,true,5);
        c.tacticalCrowdObserved(Capture.CrowdSource.NATURAL_REQUEST,7,3,true,false,11);
        c.tacticalCloseRerouteRequired(Capture.Kind.REPATH);
        c.tacticalCloseRerouteCost(Capture.Kind.REPATH,500);
        c.tacticalPressureOverride(Capture.Kind.REPATH);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.RIGHT,600);
        c.tacticalSpliceReturned();
        c.tacticalCloseBypassReturned(Capture.Kind.REPATH);
        c.finishTick(1000);
        c.beginTick(2000);
        c.tacticalInstalled(Capture.Kind.REPATH,Capture.Sector.RIGHT);
        c.tacticalCloseBypassInstalled();
        c.tacticalHeld(Capture.Sector.RIGHT,true);
        c.tacticalCloseBypassHeld(true);
        c.tacticalRouteKept(Capture.Kind.REPATH,true);
        c.tacticalRouteRetired(Capture.RouteRetireReason.TARGET_CHANGED,true);
        c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.LEFT,13);
        c.tacticalSpliceReturned();
        c.tacticalRouteRetargeted(Capture.Kind.REPATH);
        c.tacticalCloseBypassReturned(Capture.Kind.REPATH);
        c.tacticalFallback(Capture.Kind.START,Capture.TacticalFallback.CLOSE_OR_DIRECT,null,7);
        c.tacticalCloseSkip(Capture.Kind.START,Capture.CloseSkip.NO_BLOCKER);
        c.stop(); c.finishTick(3000);
        String[] rows=csv(c);
        assertEquals(Capture.PHASE32_HEADER,rows[0]);
        assertEquals(194,rows[1].split(",").length);
        assertEquals(1,col(rows,1,"crowd_goal_observations"));
        assertEquals(1,col(rows,1,"crowd_goal_truncated"));
        assertEquals(1,col(rows,1,"crowd_request_blocked"));
        assertEquals(7,col(rows,1,"crowd_request_inspected"));
        assertEquals(3,col(rows,1,"crowd_request_nearby"));
        assertEquals(500,col(rows,1,"tactical_close_repath_ns"));
        assertEquals(1,col(rows,1,"tactical_close_bypass_returned_repath"));
        assertEquals(0,col(rows,1,"tactical_close_bypass_installed"));
        assertEquals(1,col(rows,2,"tactical_close_bypass_installed"));
        assertEquals(1,col(rows,2,"tactical_close_bypass_progress"));
        assertEquals(1,col(rows,2,"tactical_kept_close_repath"));
        assertEquals(2,col(rows,2,"tactical_attempts")); // kept is not an extra attempt
        assertEquals(1,col(rows,2,"tactical_retargeted_repath"));
        assertEquals(0,col(rows,2,"tactical_close_repath_required"));
        assertEquals(1,col(rows,2,"tactical_close_bypass_returned_repath"));
        assertEquals(1,col(rows,2,"tactical_retired_close_target_changed"));
        assertEquals(1,col(rows,2,"tactical_close_skip_start_no_blocker"));
    }
    @Test void phase32InvalidCrowdObservationIsNotAnActualSampleAndOtherModesAreSilent() throws Exception {
        for(int mode=0;mode<3;mode++) {
            var c=new Capture(20,mode,6);
            c.beginTick(0);
            c.tacticalCrowdObserved(Capture.CrowdSource.NATURAL_REQUEST,1,2,true,false,100);
            c.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,1,1,true,false,100);
            c.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,1,1,false,false,5);
            c.tacticalRouteKept(Capture.Kind.REPATH,false);
            c.tacticalRouteRetired(Capture.RouteRetireReason.PATH_FINISHED,false);
            c.goalTick(); c.approachSample(1,2,Capture.Sector.FRONT,true);
            c.stop(); c.finishTick(1000);
            String[] rows=csv(c);
            long expected=mode==2?1:0;
            assertEquals(expected,col(rows,1,"crowd_goal_invalid"));
            assertEquals(expected,col(rows,1,"crowd_request_invalid"));
            assertEquals(0,col(rows,1,"crowd_request_observations"));
            assertEquals(0,col(rows,1,"crowd_request_blocked"));
            assertEquals(0,col(rows,1,"crowd_request_observe_ns"));
            assertEquals(expected,col(rows,1,"crowd_goal_observations"));
            assertEquals(expected,col(rows,1,"tactical_kept_repath"));
            assertEquals(expected,col(rows,1,"tactical_retired_path_finished"));
            assertEquals(1,col(rows,1,"approach_front"));
        }
    }
    @Test void phase33TargetAssessmentAndNearGroundSamplesAreIndependentOfRouteSuccess() throws Exception {
        for(int mode=0;mode<3;mode++) {
            var c=new Capture(20,mode,7);
            c.beginTick(0);
            for(var assessment:Capture.TargetAssessment.values()) c.tacticalTargetAssessment(assessment);
            c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.LEFT,15);
            c.tacticalLowAirborneReturned(); c.tacticalMeasuredOccupancyUsed();
            c.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,1,1,false,false,5);
            c.goalTick(); c.approachSample(1,2,Capture.Sector.FRONT,true); c.approachTargetGround(false);
            c.goalTick(); c.approachSample(3,2,Capture.Sector.LEFT,false); c.approachTargetGround(true);
            c.stop();c.finishTick(1000);
            String[] rows=csv(c);
            assertEquals(Capture.PHASE33_HEADER,rows[0]);
            assertEquals(206,rows[1].split(",").length);
            for(String name:rows[0].split(",")) if(name.startsWith("tactical_target_"))
                assertEquals(mode==2?1:0,col(rows,1,name),name);
            assertEquals(mode==2?1:0,col(rows,1,"crowd_goal_observations"));
            assertEquals(mode==2?1:0,col(rows,1,"tactical_accepted"));
            assertEquals(mode==2?1:0,col(rows,1,"tactical_low_airborne_returned"));
            assertEquals(mode==2?1:0,col(rows,1,"tactical_measured_occupancy_used"));
            assertEquals(1,col(rows,1,"approach_target_airborne"));
            assertEquals(1,col(rows,1,"approach_target_grounded"));
        }
    }
    @Test void phase33NewCountersDoNotChangeLegacyCsvLayout() throws Exception {
        var c=new Capture(20,2,6);
        c.beginTick(0);c.tacticalTargetAssessment(Capture.TargetAssessment.GROUNDED);
        c.approachTargetGround(true);c.stop();c.finishTick(1000);
        String[] rows=csv(c);
        assertEquals(Capture.PHASE32_HEADER,rows[0]);
        assertEquals(194,rows[1].split(",").length);
    }
    @Test void phase4CombinedSchemaModeGateAndIndependentNestedSearch() throws Exception {
        for(int schema:new int[]{1,2,3,4,5,6,7,23}){
            int mode=schema==1?-1:schema<4?0:schema==23?3:2;
            var c=new Capture(20,mode,schema);var control=new Capture(20,mode,schema);
            assertNotSame(c.combinedEpoch(),control.combinedEpoch());
            c.combined(Capture.CombinedEvent.SHARED_SUPPLIED); // closed capture ignored
            c.beginTick(10);control.beginTick(10);assertEquals(schema==23,c.combinedOpen());
            c.combined(Capture.CombinedEvent.SHARED_SUPPLIED);c.flowRoute(true,5);control.flowRoute(true,5);
            Object mob=new Object();c.beginRequest(Capture.Kind.REPATH,mob,12);control.beginRequest(Capture.Kind.REPATH,mob,12);
            c.beginSearch(mob,20,true);control.beginSearch(mob,20,false);c.finishSearch(mob,30);control.finishSearch(mob,30);
            c.finishRequest(Capture.Kind.REPATH,mob,40);control.finishRequest(Capture.Kind.REPATH,mob,40);
            c.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.RIGHT,5);control.tacticalAccepted(Capture.Kind.REPATH,Capture.Sector.RIGHT,5);
            for(var recorder:new Capture[]{c,control}){recorder.stop();recorder.finishTick(50);}
            if(schema!=23)assertArrayEquals(csv(control),csv(c),"schema="+schema);
            else {
                var rows=csv(c);assertEquals(217,rows[1].split(",").length);assertTrue(rows[0].startsWith(Capture.PHASE33_HEADER+","));
                assertEquals(1,col(rows,1,"flow_hits"));assertEquals(1,col(rows,1,"tactical_accepted"));
                assertEquals(1,col(rows,1,"searches"));assertEquals(1,col(rows,1,"combined_nested_native_search_completed"));
            }
        }
        for(int schema=1;schema<=7;schema++){int k=schema;assertThrows(IllegalArgumentException.class,()->new Capture(20,3,k));}
        for(int schema=8;schema<23;schema++){int k=schema;assertThrows(IllegalArgumentException.class,()->new Capture(20,2,k));}
        for(int mode=0;mode<3;mode++){
            var c=new Capture(20,mode,23);c.beginTick(0);c.combined(Capture.CombinedEvent.SHARED_SUPPLIED);
            c.flowRoute(true,5);c.tacticalAccepted(Capture.Kind.START,Capture.Sector.LEFT,5);Object mob=new Object();
            c.beginRequest(Capture.Kind.REPATH,mob,1);c.beginSearch(mob,2,true);c.finishSearch(mob,3);c.finishRequest(Capture.Kind.REPATH,mob,4);
            c.stop();c.finishTick(50);var rows=csv(c);
            assertEquals(0,col(rows,1,"combined_shared_supplied"));assertEquals(0,col(rows,1,"combined_nested_native_search_completed"));
            assertEquals(mode==1?1:0,col(rows,1,"flow_hits"));assertEquals(mode==2?1:0,col(rows,1,"tactical_accepted"));
        }
    }

}
