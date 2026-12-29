package com.mentality.tacticalflow.tactical;

/** The direct input actually supplied to one natural Tactical attempt. FIELD
 * is fresh but already avoided the native solver; never spend an extra A* on
 * a successful shared hit. CACHED is Vanilla's exact existing Path reuse. */
enum DirectOrigin {
    NATIVE, FIELD, CACHED;
    boolean cached(){return this==CACHED;}
    boolean allowsSpeculation(){return this==NATIVE;}
}
