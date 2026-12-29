package com.mentality.tacticalflow.performance;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TargetCacheTest {
    private static TargetCache<String,String,String> small() {
        return new TargetCache<>(2, 1, 10, 20, 12, 4);
    }

    @Test void distinctActorsAndBoundedAdmission() {
        var cache = small();
        var a = cache.observe("a","p",1,1);
        assertSame(a, cache.observe("a","p",1,2));
        assertFalse(cache.start(a,"building",2));
        assertSame(a, cache.observe("a","p",2,3));
        assertTrue(cache.start(a,"building",3));
        var b = cache.observe("b","p",1,3);
        cache.observe("b","p",2,3);
        assertFalse(cache.start(b,"other",3));
        assertNull(cache.observe("c","p",1,3));
        cache.complete(a,4);
        assertEquals(1,cache.ready());
        assertTrue(cache.start(b,"other",4));
        assertEquals(1,cache.building());
    }
    @Test void movementAndConnectionLossRemoveAllPriorWork() {
        var cache = small();
        var old = cache.observe("a","p",1,1);
        cache.observe("a","p",2,1);
        assertTrue(cache.start(old,"building",1));
        var shifted = cache.observe("a","q",1,2);
        assertNotSame(old,shifted);
        assertFalse(shifted.demand);
        assertNull(shifted.value);
        assertEquals(0,cache.building());
        cache.prune(3,key->false);
        assertEquals(0,cache.size());
    }
    @Test void failedAndReadyHaveHardTtlEvenUnderContinuousDemand() {
        var cache = small();
        var a = cache.observe("a","p",1,1);
        cache.fail(a,1);
        assertSame(a,cache.observe("a","p",2,4));
        assertNotSame(a,cache.observe("a","p",2,5));
        var b = cache.observe("b","p",1,5);
        cache.observe("b","p",2,5);
        assertTrue(cache.start(b,"done",5));
        cache.complete(b,5);
        for (int tick=6;tick<17;tick++) assertSame(b,cache.observe("b","p",2,tick));
        assertNotSame(b,cache.observe("b","p",2,17));
    }
    @Test void idleAndBuildExpiryAreBounded() {
        var cache = small();
        cache.observe("a","p",1,1);
        cache.prune(11,key->true);
        assertEquals(0,cache.size());
        var b = cache.observe("b","p",1,11);
        cache.observe("b","p",2,11);
        assertTrue(cache.start(b,"building",11));
        for (int tick=12;tick<31;tick++) assertSame(b,cache.observe("b","p",2,tick));
        assertNotSame(b,cache.observe("b","p",2,31));
        assertEquals(0,cache.building());
    }
}
