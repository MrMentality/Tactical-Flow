package com.mentality.tacticalflow;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class ModeSwitchTest {
    private static final class Controls implements ModeSwitch.Controls {
        boolean p,t,valid=true,failEnableT,failEnableP,throwEnableT;
        int preflights;
        final List<String> operations=new ArrayList<>();
        public boolean canChange(){preflights++;return valid;}
        public boolean performance(boolean enabled){
            operations.add("P="+enabled);
            if(enabled&&(failEnableP||t))return false;
            p=enabled;return true;
        }
        public boolean tactical(boolean enabled,boolean combined){
            operations.add("T="+enabled+":"+combined);
            if(enabled&&throwEnableT)throw new IllegalStateException("test");
            if(enabled&&(failEnableT||p!=combined))return false;
            t=enabled;return true;
        }
        int mode(){return ModeSwitch.mode(p,t);}
    }
    @Test void fourDistinctModesAndAllTransitionsResetBothRouterStates(){
        for(int from=0;from<=3;from++)for(int to=0;to<=3;to++){
            var c=new Controls();c.p=ModeSwitch.performance(from);c.t=ModeSwitch.tactical(from);assertEquals(from,c.mode());
            assertTrue(ModeSwitch.transition(to,c));assertEquals(to,c.mode());assertEquals(1,c.preflights);
            var order=new ArrayList<>(List.of("T=false:false","P=false"));
            if(ModeSwitch.performance(to))order.add("P=true");if(ModeSwitch.tactical(to))order.add("T=true:"+(to==3));
            assertEquals(order,c.operations);
        }
    }
    @Test void failedOwnerOrCapturePreflightAndInvalidRequestDoNotMutateEitherState(){
        var c=new Controls();c.p=true;c.t=true;c.valid=false;
        assertFalse(ModeSwitch.transition(ModeSwitch.OFF,c));assertEquals(3,c.mode());assertTrue(c.operations.isEmpty());
        c.valid=true;assertFalse(ModeSwitch.transition(4,c));assertFalse(ModeSwitch.transition(-1,c));
        assertEquals(3,c.mode());assertTrue(c.operations.isEmpty());
    }
    @Test void secondEnableFailureCannotLeaveHalfActivatedCombined(){
        var c=new Controls();c.t=true;c.failEnableT=true;
        assertFalse(ModeSwitch.transition(ModeSwitch.COMBINED,c));assertEquals(ModeSwitch.OFF,c.mode());
        assertEquals(List.of("T=false:false","P=false","P=true","T=true:true","T=false:false","P=false"),c.operations);
        c.failEnableT=false;c.failEnableP=true;c.operations.clear();
        assertFalse(ModeSwitch.transition(ModeSwitch.COMBINED,c));assertEquals(ModeSwitch.OFF,c.mode());
        assertEquals(List.of("T=false:false","P=false","P=true","T=false:false","P=false"),c.operations);
    }
    @Test void exceptionalSecondEnableAlsoClearsBothOwnedStates(){
        var c=new Controls();c.throwEnableT=true;
        assertThrows(IllegalStateException.class,()->ModeSwitch.transition(ModeSwitch.COMBINED,c));
        assertEquals(ModeSwitch.OFF,c.mode());
    }
}
