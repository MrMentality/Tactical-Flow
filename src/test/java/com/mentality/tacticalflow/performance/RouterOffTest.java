package com.mentality.tacticalflow.performance;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class RouterOffTest {
    @Test void disabledHooksDoNotDereferenceMinecraftState() {
        assertFalse(PerformanceRouter.isEnabled(null));
        assertNull(PerformanceRouter.enter(null,null,null));
        assertNull(PerformanceRouter.tryPath(null,null,35,0,1));
        assertDoesNotThrow(()->PerformanceRouter.exit(null));
        assertDoesNotThrow(()->PerformanceRouter.tick(null));
        assertDoesNotThrow(()->PerformanceRouter.onShutdown(null));
    }
}
