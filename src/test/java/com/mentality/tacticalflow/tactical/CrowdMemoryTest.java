package com.mentality.tacticalflow.tactical;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class CrowdMemoryTest {
    private static void observe(CrowdMemory<String,Integer> memory,int actor,double z){memory.observe("p",actor,0.5,64,z,0.5,64,0.5);}
    @Test void previousFrameAndGenuineStallWithObservedFrontBlocker(){
        var memory=new CrowdMemory<String,Integer>(2,8);
        for(int tick=1;tick<=4;tick++){
            memory.beginTick(tick,k->true);
            observe(memory,1,-2.5);
            observe(memory,2,-1.2);
        }
        memory.beginTick(5,k->true);
        var view=memory.view("p",1,0.5,64,-2.5,0.5,64,0.5);
        assertEquals(2,view.inspected());
        assertEquals(1,view.points().size());
        assertFalse(view.truncated());assertTrue(view.stalled());
        float width=0.6F;
        double reach=(width*2F)*(width*2F)+width;
        var blocked=CrowdPolicy.assess(0.5,-2.5,0.5,0.5,9,reach,view.points());
        assertTrue(blocked.eligible());
        assertFalse(CrowdPolicy.assess(0.5,-2.5,0.5,0.5,reach,reach,view.points()).eligible());
        // Later actor in this tick cannot alter the frozen previous frame.
        observe(memory,3,-2);
        assertEquals(1,memory.view("p",1,0.5,64,-2.5,0.5,64,0.5).points().size());
        assertFalse(memory.view("p",1,0.5,64,-2.5,0.5,64,1.5).stalled());
    }
    @Test void movementAndTooFewHistorySamplesNeverQualifyAsStall(){
        var memory=new CrowdMemory<String,Integer>(2,8);
        for(int tick=1;tick<=4;tick++){
            memory.beginTick(tick,k->true);observe(memory,1,tick==3?-1.5:-2.5);observe(memory,2,-1.2);
        }
        memory.beginTick(5,k->true);
        assertFalse(memory.view("p",1,0.5,64,-2.5,0.5,64,0.5).stalled()); // moved away and back
        observe(memory,4,-2.5);
        assertFalse(memory.view("p",4,0.5,64,-2.5,0.5,64,0.5).stalled());
        memory.beginTick(8,k->true);
        assertTrue(memory.view("p",1,0.5,64,-2.5,0.5,64,0.5).points().isEmpty()); // no fresh frame
    }
    @Test void capExpiryTargetIsolationAndTruncation(){
        var memory=new CrowdMemory<String,Integer>(1,2);
        memory.beginTick(1,k->true);
        assertTrue(memory.observe("p",1,.5,64,-2,.5,64,.5).recorded());
        assertTrue(memory.observe("p",2,.5,64,-1,.5,64,.5).recorded());
        assertTrue(memory.observe("q",3,.5,64,-2,.5,64,.5).truncated());
        memory.beginTick(2,k->true);
        assertTrue(memory.view("p",1,.5,64,-2,.5,64,.5).truncated());
        assertFalse(memory.view("p",1,.5,64,-2,.5,64,.5).occupancyComplete());
        assertTrue(memory.view("q",3,.5,64,-2,.5,64,.5).points().isEmpty());
        memory.beginTick(10,k->true);
        assertEquals(0,memory.size());assertEquals(0,memory.targets());
        assertTrue(memory.observe("q",3,.5,64,-2,.5,64,.5).recorded());
        memory.beginTick(11,k->false);assertEquals(0,memory.size());
    }
    @Test void manyDistantTracksDoNotHideACompleteLocalCrowdFrame() {
        var memory=new CrowdMemory<String,Integer>(1,160);
        for(int tick=1;tick<=4;tick++){
            memory.beginTick(tick,k->true);
            observe(memory,1,-2.5); observe(memory,2,-1.2);
            // Samples inside the bounded collection radius but outside all relevant
            // close paths. Earlier arbitrary per-target truncation omitted local bodies.
            for(int id=3;id<=130;id++)observe(memory,id,8.5);
        }
        memory.beginTick(5,k->true);
        var view=memory.view("p",1,.5,64,-2.5,.5,64,.5);
        assertEquals(130,view.inspected());
        assertFalse(view.truncated());assertTrue(view.occupancyComplete());
        assertTrue(view.stalled());assertEquals(1,view.points().size());
        assertEquals(1,view.occupancyPoints().size());
        assertEquals(2,view.occupancyPoints().get(0).actor());
        // A far observer can use the same local occupancy without collecting again.
        var far=memory.view("p",130,.5,64,15,.5,64,.5);
        assertTrue(far.occupancyComplete());assertEquals(2,far.occupancyPoints().size());
    }

    @Test void denseLocalOverflowDisablesBypassButStillProvidesCompleteObservedLoads() {
        var memory=new CrowdMemory<String,Integer>(1,100);
        memory.beginTick(1,k->true);
        for(int i=1;i<=80;i++)observe(memory,i,-1.5);
        memory.beginTick(2,k->true);
        var view=memory.view("p",1,.5,64,-2.0,.5,64,.5);
        assertTrue(view.truncated());
        assertEquals(CrowdMemory.MAX_PER_TARGET,view.points().size());
        assertTrue(view.occupancyComplete());
        assertEquals(79,view.occupancyPoints().size());
        // No stale target movement can masquerade as an empty available sector set.
        var shifted=memory.view("p",1,.5,64,-2.0,.5,64,1.5);
        assertTrue(shifted.truncated());assertFalse(shifted.occupancyComplete());
        assertTrue(shifted.occupancyPoints().isEmpty());
    }

}
