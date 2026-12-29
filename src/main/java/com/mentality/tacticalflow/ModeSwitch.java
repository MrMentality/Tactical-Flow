package com.mentality.tacticalflow;

/** Runtime mode bits and a same-owner, preflighted transition. No navigation
 * state is forcibly reset: the controls own only their bounded router caches. */
final class ModeSwitch {
    static final int OFF=0, PERFORMANCE=1, TACTICAL=2, COMBINED=3;
    private ModeSwitch() {}
    static int mode(boolean performance,boolean tactical){return (performance?PERFORMANCE:0)|(tactical?TACTICAL:0);}
    static boolean performance(int mode){return (mode&PERFORMANCE)!=0;}
    static boolean tactical(int mode){return (mode&TACTICAL)!=0;}
    interface Controls {
        boolean canChange();
        boolean performance(boolean enabled);
        boolean tactical(boolean enabled,boolean combined);
    }
    /** Both owner/capture preflights before any mutation. The actual controls
     * run synchronously on the server thread. If a later enable nevertheless
     * fails, clear both local states rather than reporting a partial Combined. */
    static boolean transition(int requested,Controls controls){
        if(requested<OFF||requested>COMBINED||!controls.canChange())return false;
        boolean success=false;
        try{
            success=controls.tactical(false,false)&&controls.performance(false)&&
                (!performance(requested)||controls.performance(true))&&
                (!tactical(requested)||controls.tactical(true,requested==COMBINED));
            return success;
        }finally{
            if(!success){
                try{controls.tactical(false,false);}finally{controls.performance(false);}
            }
        }
    }
}
