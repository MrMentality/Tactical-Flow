package com.mentality.tacticalflow;

import com.mentality.tacticalflow.diagnostics.Capture;
import com.mentality.tacticalflow.diagnostics.Diagnostics;
import com.mentality.tacticalflow.performance.PerformanceRouter;
import com.mentality.tacticalflow.tactical.TacticalRouter;
import net.minecraft.server.MinecraftServer;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class TacticalFlow implements ModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("tacticalflow");
    @Override public void onInitialize() {
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Diagnostics.onShutdown(server);
            PerformanceRouter.onShutdown(server);
            TacticalRouter.onShutdown(server);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
            dispatcher.register(CommandManager.literal("tacticalflow")
                .requires(source -> source.hasPermissionLevel(2))
                .then(CommandManager.literal("capture")
                    .then(CommandManager.argument("ticks", IntegerArgumentType.integer(Capture.MIN_TICKS, Capture.MAX_TICKS))
                        .executes(ctx -> {
                            var s = ctx.getSource();
                            String msg = Diagnostics.start(s.getServer(), IntegerArgumentType.getInteger(ctx, "ticks"), mode(s.getServer()));
                            if (msg == null) {
                                s.sendError(Text.literal("Capture or export already in progress."));
                                return 0;
                            }
                            s.sendFeedback(() -> Text.literal(msg), false);
                            return 1;
                        })))
                .then(CommandManager.literal("mode")
                    .then(CommandManager.literal("off").executes(ctx -> setMode(ctx.getSource(), 0)))
                    .then(CommandManager.literal("performance").executes(ctx -> setMode(ctx.getSource(), 1)))
                    .then(CommandManager.literal("tactical").executes(ctx -> setMode(ctx.getSource(), 2)))
                    .then(CommandManager.literal("combined").executes(ctx -> setMode(ctx.getSource(), 3))))
                .then(CommandManager.literal("status").executes(ctx -> {
                    var s = ctx.getSource();
                    s.sendFeedback(() -> Text.literal(modeStatus(s.getServer()) + " | " + Diagnostics.status()), false);
                    return 1;
                }))
                .then(CommandManager.literal("stop").executes(ctx -> {
                    var s = ctx.getSource();
                    String msg = Diagnostics.stop(s.getServer());
                    s.sendFeedback(() -> Text.literal(msg), false);
                    return 1;
                }))));
    }
    public static int mode(MinecraftServer server) {
        return ModeSwitch.mode(PerformanceRouter.isEnabled(server),TacticalRouter.isEnabled(server));
    }
    private static String modeStatus(MinecraftServer server) {
        return switch(mode(server)){
            case ModeSwitch.COMBINED -> "Combined ON | "+PerformanceRouter.status(server)+" | "+TacticalRouter.status(server);
            case ModeSwitch.TACTICAL -> TacticalRouter.status(server);
            default -> PerformanceRouter.status(server);
        };
    }
    private static int setMode(ServerCommandSource s,int requested) {
        var server=s.getServer();
        if (Diagnostics.isCapturing(server)) {
            s.sendError(Text.literal("A capture is armed or running. Finish or stop it before changing mode."));
            return 0;
        }
        if(mode(server)!=requested) {
            // Each transition drops the bounded router states. Existing Vanilla
            // navigation is never forcibly reset and may naturally finish its path.
            if(!ModeSwitch.transition(requested,new ModeSwitch.Controls(){
                public boolean canChange(){return PerformanceRouter.canChangeMode(server)&&TacticalRouter.canChangeMode(server);}
                public boolean performance(boolean enabled){return PerformanceRouter.setEnabled(server,enabled);}
                public boolean tactical(boolean enabled,boolean combined){return TacticalRouter.setEnabled(server,enabled,combined);}
            })) {
                s.sendError(Text.literal("Mode could not change on this server."));
                return 0;
            }
        }
        s.sendFeedback(() -> Text.literal(modeStatus(server)),false);
        return 1;
    }
}
