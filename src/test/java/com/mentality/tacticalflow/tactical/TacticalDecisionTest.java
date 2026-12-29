package com.mentality.tacticalflow.tactical;

import org.junit.jupiter.api.Test;

import static com.mentality.tacticalflow.tactical.TacticalDecision.*;
import static org.junit.jupiter.api.Assertions.*;

class TacticalDecisionTest {
    private static int choose(int mobId, double mobX, double mobZ,
                              double facingX, double facingZ, boolean facingKnown,
                              int[] occupancy, int mask, int previous,
                              long deadline, long tick) {
        return TacticalDecision.choose(mobId, mobX, mobZ, 0, 0, facingX, facingZ,
                facingKnown, occupancy, mask, previous, deadline, tick);
    }

    private static int bit(int sector) { return 1 << sector; }

    @Test void worldAlignedSectorsHaveDistinctActualOffsets() {
        var unique = new java.util.HashSet<String>();
        for (int sector = 0; sector < SECTORS; sector++) {
            assertTrue(unique.add(offsetX(sector) + "," + offsetZ(sector)));
            assertTrue(Math.hypot(offsetX(sector), offsetZ(sector)) <= 3.0);
            assertEquals(-offsetX((sector + 4) % SECTORS), offsetX(sector));
            assertEquals(-offsetZ((sector + 4) % SECTORS), offsetZ(sector));
        }
        assertThrows(IllegalArgumentException.class, () -> offsetX(DIRECT));
        assertThrows(IllegalArgumentException.class, () -> offsetZ(SECTORS));
    }

    @Test void observedFacingFavorsSideOrRearButDoesNotBanAFrontOnlyPassage() {
        var occupants = new int[SECTORS];
        int exposed = choose(3, 10, 0, 1, 0, true, occupants, ALL_SECTORS, DIRECT, 0, 0);
        assertNotEquals(DIRECT, exposed);
        assertTrue(offsetX(exposed) <= 0, "with player facing mob, choose side/rear");
        int concealed = choose(3, 10, 0, -1, 0, true, occupants, ALL_SECTORS, DIRECT, 0, 0);
        assertEquals(0, concealed, "nearest sector behind player should be allowed");
        assertEquals(0, choose(3, 10, 0, 1, 0, true, occupants, bit(0), DIRECT, 0, 0));
        assertEquals(DIRECT, choose(3, 10, 0, 1, 0, true, occupants, 0, DIRECT, 0, 0));
    }

    @Test void noLineOfSightOrVerticalViewHasNoHiddenFacingBias() {
        var occupancy = new int[SECTORS];
        int noObservationEast = choose(9, 10, 0, 1, 0, false, occupancy, ALL_SECTORS, DIRECT, 0, 8);
        int noObservationWest = choose(9, 10, 0, -1, 0, false, occupancy, ALL_SECTORS, DIRECT, 0, 8);
        assertNotEquals(DIRECT, noObservationEast);
        assertEquals(noObservationEast, noObservationWest);
        assertEquals(noObservationEast, choose(9, 10, 0, 0, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 8));
        assertEquals(noObservationEast, choose(9, 10, 0, Double.NaN, Double.NaN, false,
                occupancy, ALL_SECTORS, DIRECT, 0, 8));
    }

    @Test void crowdingRedistributesAcrossFeasibleSectorsWithoutChangingPositionsOrDistanceLimit() {
        var occupancy = new int[SECTORS];
        // Decision model only; actual reservations must be made and released by the router.
        int direct = 0;
        for (int id = 0; id < 64; id++) {
            int sector = choose(id, 10, 0, 1, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 0);
            if (sector == DIRECT) {
                assertTrue(keepsDirectPressure(id)); // deliberate pressure, not failed geometry
                direct++;
                continue;
            }
            assertTrue(sector >= 0 && sector < SECTORS);
            assertTrue(acceptableDetour(10, Math.hypot(10-offsetX(sector), -offsetZ(sector)),
                    Math.hypot(offsetX(sector), offsetZ(sector))));
            occupancy[sector]++;
        }
        int occupiedSectors = 0, maximum = 0;
        for (int count : occupancy) {
            if (count > 0) occupiedSectors++;
            maximum = Math.max(maximum, count);
        }
        // Straight approaches to the three opposite/rear sectors pass too close
        // to the player. All five remaining sectors can still share this front horde.
        assertEquals(5, occupiedSectors);
        assertTrue(maximum < 20, "all mobs must not converge on one preferred flank");
        assertTrue(direct >= 8 && direct <= 32, "direct pressure cohort persists");
        assertTrue(Math.abs(occupancy[1]+occupancy[2]-occupancy[6]-occupancy[7]) <= 4,
                "same-side aggregate congestion must not stack the whole frontal horde");
        var blocked = new int[SECTORS];
        blocked[2] = Integer.MAX_VALUE;
        assertEquals(6, choose(3, 10, 0, 0, 0, false, blocked, bit(2) | bit(6), DIRECT, 0, 0));
    }

    @Test void stableIdentityTieBreakAndHysteresisAvoidOscillationOnTurns() {
        var occupancy = new int[SECTORS];
        int symmetric = bit(2) | bit(6);
        for (int tick = 0; tick < 40; tick++) {
            assertEquals(2, choose(3, 10, 0, 0, 0, false, occupancy, symmetric, DIRECT, 0, tick));
            assertEquals(6, choose(7, 10, 0, 0, 0, false, occupancy, symmetric, DIRECT, 0, tick));
        }
        int initial = choose(3, 10, 0, 1, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 0);
        assertTrue(offsetX(initial) <= 0);
        // Keep a still-legal world sector through a sharp heading change.
        for (int tick = 1; tick < COMMIT_TICKS; tick++)
            assertEquals(initial, choose(3, 10, 0, -1, 0, true, occupancy,
                    ALL_SECTORS, initial, COMMIT_TICKS, tick));
        assertEquals(0, choose(3, 10, 0, -1, 0, true, occupancy,
                ALL_SECTORS, initial, COMMIT_TICKS, COMMIT_TICKS));
        // Blocked or no-longer-feasible sector never waits for the commitment.
        assertEquals(0, choose(3, 10, 0, 1, 0, true, occupancy, bit(0), initial, COMMIT_TICKS, 1));
        assertEquals(0, choose(3, 10, 0, -1, 0, true, occupancy,
                ALL_SECTORS, initial, Long.MAX_VALUE, 1)); // no accidental indefinite lock
        // Small score difference after expiry doesn't make a mob bounce between equal sides.
        var nearTie = new int[SECTORS];
        nearTie[6] = 1;
        assertEquals(6, choose(7, 10, 0, 1, 0, true, nearTie, symmetric, DIRECT, 0, 21));
        assertEquals(2, choose(7, 10, 0, 1, 0, true, nearTie,
                symmetric, 2, COMMIT_TICKS, 21));
    }

    @Test void nearPlayerInvalidDataAndExcessiveDetourFallBackDirectly() {
        var occupancy = new int[SECTORS];
        for (double d : new double[]{0, 1, 2, DIRECT_RADIUS})
            assertEquals(DIRECT, choose(3, d, 0, 1, 0, true, occupancy, ALL_SECTORS, 4, COMMIT_TICKS, 1));

        // A far-side-only waypoint would force a vulnerable nearby mob into a long detour.
        assertEquals(DIRECT, choose(3, 4, 0, 1, 0, true, occupancy, bit(4), 4, COMMIT_TICKS, 1));

        assertTrue(acceptableDetour(10, 13, 3));
        assertFalse(acceptableDetour(10, 13.01, 3));
        assertFalse(acceptableDetour(10, 100, 3));
        assertFalse(acceptableDetour(0, 1, 1));
        assertFalse(acceptableDetour(10, Double.NaN, 1));
        assertFalse(acceptableDetour(10, -1, 1));
        assertFalse(acceptableDetour(Double.POSITIVE_INFINITY, 1, 1));

        assertEquals(DIRECT, choose(3, Double.NaN, 0, 1, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 1));
        assertEquals(DIRECT, choose(3, 10, 0, 1, Double.NaN, true, occupancy, ALL_SECTORS, DIRECT, 0, 1));
        assertEquals(DIRECT, choose(3, 10, 0, 1, 0, true, new int[7], ALL_SECTORS, DIRECT, 0, 1));
        occupancy[0] = -1;
        assertEquals(DIRECT, choose(3, 10, 0, 1, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 1));
        occupancy[0] = 0;
        assertEquals(DIRECT, choose(3, 10, 0, 1, 0, true, occupancy, 512, DIRECT, 0, 1));
    }

    @Test void positionsRemainStableRelativeToMovingTargetAndPreviousCostIsRechecked() {
        var occupants = new int[SECTORS];
        int previous = choose(3, 10, 0, 1, 0, true, occupants, ALL_SECTORS, DIRECT, 0, 0);
        assertEquals(previous, TacticalDecision.choose(3, 10, 0, 1, 1, 0, 1, true,
                occupants, ALL_SECTORS, previous, COMMIT_TICKS, 1));
        // Same relative positions translated across world coordinates, including negative values.
        int translated = TacticalDecision.choose(3, -12310, 701, -12320, 701, 1, 0, true,
                occupants, ALL_SECTORS, DIRECT, 0, 0);
        assertEquals(previous, translated);
        // Large target movement leaves mob already close; commitment cannot delay direct chase.
        assertEquals(DIRECT, TacticalDecision.choose(3, 10, 0, 8, 0, -1, 0, true,
                occupants, ALL_SECTORS, previous, COMMIT_TICKS, 2));
    }
    @Test void rearWaypointAcrossFrontIsRejectedBeforePathSearchEvenIfCommitted() {
        var occupancy = new int[SECTORS];
        for (int sector : new int[]{3, 4, 5}) {
            assertFalse(approachClearsPlayer(10, 0, sector));
            assertEquals(DIRECT, choose(3, 10, 0, 1, 0, true, occupancy,
                    bit(sector), sector, COMMIT_TICKS, 1));
        }
        for (int sector : new int[]{0, 1, 2, 6, 7})
            assertTrue(approachClearsPlayer(10, 0, sector));
        int side = choose(3, 10, 0, 1, 0, true, occupancy, ALL_SECTORS, 4, COMMIT_TICKS, 1);
        assertTrue(side == 2 || side == 6, "a real side approach is preferable to crossing the player");
        assertTrue(approachClearsPlayer(-10, 0, 4));
        assertEquals(4, choose(3, -10, 0, 1, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 1));
        // Rotational symmetry: front-to-opposite north/south is rejected too.
        assertFalse(approachClearsPlayer(0, 10, 6));
        assertTrue(approachClearsPlayer(0, 10, 0));
        assertTrue(approachClearsPlayer(0, 10, 4));
    }

    @Test void distributedStartsCanOccupyAllEightSectorsWithoutCrossingPlayer() {
        var occupancy = new int[SECTORS];
        for (int id = 0; id < 64; id++) {
            int origin = id % SECTORS;
            double x = 4 * offsetX(origin), z = 4 * offsetZ(origin);
            int sector = choose(id, x, z, 1, 0, true, occupancy, ALL_SECTORS, DIRECT, 0, 0);
            if (sector == DIRECT) {
                assertTrue(keepsDirectPressure(id));
                continue;
            }
            assertTrue(sector >= 0);
            assertTrue(approachClearsPlayer(x, z, sector));
            occupancy[sector]++;
        }
        for (int count : occupancy) {
            assertTrue(count > 0, "ring sector available from distributed starts");
            assertTrue(count < 16, "bounded spread rather than all mobs on one side");
        }
    }

    @Test void pressureRoleAndSidePreferenceAreStableAcrossCallsAndDirections() {
        int direct = 0, left = 0, right = 0;
        for (int id = 0; id < 1024; id++) {
            if (keepsDirectPressure(id)) {
                direct++;
                for (int yaw : new int[]{0, 90, 180, 270}) {
                    double radians=Math.toRadians(yaw);
                    assertEquals(DIRECT, choose(id, 14, 0, Math.cos(radians), Math.sin(radians),
                            true, new int[SECTORS], ALL_SECTORS, DIRECT, 0, yaw));
                }
            } else if (preferredSide(id)<0) left++;
            else right++;
        }
        assertTrue(direct>200 && direct<320);
        assertTrue(Math.abs(left-right)<80);
        // No RNG or request counter is used: mirrored sides remain choices for separate
        // cohorts even if a prior caller never completed a path/reservation.
        assertEquals(2, choose(3,10,0,1,0,true,new int[SECTORS],bit(2)|bit(6),DIRECT,0,0));
        assertEquals(6, choose(7,10,0,1,0,true,new int[SECTORS],bit(2)|bit(6),DIRECT,0,0));
    }

    @Test void aggregateFlankLoadCanOverrideIndividualSoftSidePreference() {
        var occupancy = new int[SECTORS];
        int mask=bit(2)|bit(6);
        assertEquals(2, choose(3,10,0,1,0,true,occupancy,mask,DIRECT,0,0));
        // Slot 2 itself is empty. Its neighboring same-side sector is already crowded,
        // which used to be invisible to per-sector-only scoring.
        occupancy[1]=12;
        assertEquals(6, choose(3,10,0,1,0,true,occupancy,mask,DIRECT,0,0));
        // Mirrored case for the other cohort; neutral and opposite counts do not fake a side load.
        occupancy[1]=0;
        occupancy[7]=12;
        assertEquals(2, choose(7,10,0,1,0,true,occupancy,mask,DIRECT,0,0));
        // No hard side quota: if only the loaded/other side is possible, still choose it.
        assertEquals(6, choose(3,10,0,1,0,true,occupancy,bit(6),DIRECT,0,0));
    }

    @Test void asymmetricFrontalStartsStillUseBothFlanksWithoutArtificialRearClaims() {
        for (int direction : new int[]{-1,1}) {
            var occupancy = new int[SECTORS];
            int actualLeft=0, actualRight=0, pressure=0;
            // Unequally offset frontal band; no dependency on a specific fixture seed,
            // spawn ID ordering, exact center alignment or one chosen player heading.
            for (int i=0;i<96;i++) {
                int id=direction>0?i:95-i;
                double x=12+(id%7), z=direction*((id%13)-4);
                int sector=choose(id,x,z,1,0,true,occupancy,ALL_SECTORS,DIRECT,0,0);
                if (sector==DIRECT) { pressure++; continue; }
                assertTrue(approachClearsPlayer(x,z,sector));
                assertTrue(acceptableDetour(Math.hypot(x,z),
                        Math.hypot(x-offsetX(sector),z-offsetZ(sector)),
                        Math.hypot(offsetX(sector),offsetZ(sector))));
                occupancy[sector]++;
                int side=sideRelativeTo(1,0,sector);
                if(side<0) actualLeft++;
                else if(side>0) actualRight++;
            }
            assertTrue(pressure>12 && actualLeft>12 && actualRight>12);
            assertTrue(Math.abs(actualLeft-actualRight)<=8);
        }
    }

    @Test void roleSideIsBalancedWithinDirectAndFlankCohortsNotFiveToThreeAcrossAll() {
        int directNegative=0,directPositive=0,flankNegative=0,flankPositive=0;
        for(int id=0;id<4096;id++){
            boolean pressure=keepsDirectPressure(id),negative=preferredSide(id)<0;
            if(pressure){if(negative)directNegative++;else directPositive++;}
            else if(negative)flankNegative++;else flankPositive++;
        }
        // Stable mixed-hash sample; each cohort's independent side bit is balanced
        // without assigning all direct actors to one default side on close bypass.
        assertTrue(Math.abs(directNegative-directPositive)<100);
        assertTrue(Math.abs(flankNegative-flankPositive)<100);
        assertTrue(directNegative>420&&directPositive>420);
    }

    @Test void heavySameSideLoadStillMattersWhenBothFlanksExceedTheOldAbsoluteCap() {
        int[] occupancy=new int[SECTORS];
        occupancy[1]=120;occupancy[7]=80;
        // Both actual candidate slots are empty, aggregate flank imbalance controls them.
        assertEquals(6,choose(3,10,0,1,0,true,occupancy,bit(2)|bit(6),DIRECT,0,0));
        occupancy[1]=80;occupancy[7]=120;
        assertEquals(2,choose(7,10,0,1,0,true,occupancy,bit(2)|bit(6),DIRECT,0,0));
        occupancy[1]=120;occupancy[7]=120;
        assertEquals(2,choose(3,10,0,1,0,true,occupancy,bit(2)|bit(6),DIRECT,0,0));
    }

}
