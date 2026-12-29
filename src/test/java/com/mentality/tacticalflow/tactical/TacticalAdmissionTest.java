package com.mentality.tacticalflow.tactical;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TacticalAdmissionTest {
    @Test void debtReceivesReservedNaturalOpportunityAndExpires() {
        var a=new TacticalAdmission<String>(2,8);
        a.beginTick(1);
        assertTrue(a.allow("early"));
        a.finish("late",true);
        a.beginTick(4);
        assertFalse(a.allow("early")); // Every fourth tick reserves first returning debt.
        assertTrue(a.allow("late"));
        a.finish("late",false);
        assertTrue(a.allow("early"));
        a.finish("one",true);a.finish("two",true);a.finish("overflow",true);
        assertEquals(2,a.size());
        a.beginTick(12);
        assertEquals(0,a.size());
        assertTrue(a.allow("ordinary"));
    }
}
