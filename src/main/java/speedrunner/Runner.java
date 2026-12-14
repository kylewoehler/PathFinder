package speedrunner;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.util.math.BlockPos;

import speedrunner.Physics.State;
import speedrunner.RouteSearch.Route;
import speedrunner.TrajectorySearch.Plan;

import static speedrunner.SpeedrunCommand.reply;

/** Owned by a single client player, so respawn and disconnect discard the run. */
public final class Runner {
    private final CameraTurn camera = new CameraTurn();
    private BlockPos goal;
    private ClientWorld world;
    private RouteSearch search, secondSearch;
    private Route route, alternate;
    private Plan plan;
    private int ticks, lastProgress, retries;
    private double bestDistance;

    int start(BlockPos target) {
        ClientWorld current = MinecraftClient.getInstance().world;
        if (target.getY() < 1 || target.getY() > 256 || !current.getWorldBorder().contains(target)) {
            return reply("Destination is outside the world.");
        }
        Terrain terrain = new Terrain(current);
        if (terrain.loaded(target.getX(), target.getZ()) && !terrain.stand(target)) {
            return reply("Choose a clear feet position on a supported surface.");
        }
        world = current;
        goal = target;
        camera.reset();
        resetRoute();
        ticks = lastProgress = retries = 0;
        bestDistance = Double.POSITIVE_INFINITY;
        return reply("Running to " + goal.toShortString() + ". Move manually or use /speedrun stop to cancel.");
    }

    String status() {
        if (goal == null) return "Idle.";
        return (route == null ? "Planning to " : "Running to ") + goal.toShortString() + " (" + ticks + " ticks).";
    }

    int stop(String reason) {
        goal = null;
        world = null;
        camera.reset();
        resetRoute();
        return reply(reason);
    }

    private void resetRoute() {
        search = secondSearch = null;
        route = alternate = null;
        plan = null;
    }

    public boolean controlsJump() {
        return plan != null;
    }

    public CameraTurn cameraTurn(ClientPlayerEntity player) {
        MinecraftClient client = MinecraftClient.getInstance();
        return client.world == world && client.currentScreen == null && player.isAlive()
                && camera.matches(player.yaw, player.pitch) ? camera : null;
    }

    public boolean tick(ClientPlayerEntity player) {
        if (goal == null) return false;
        MinecraftClient client = MinecraftClient.getInstance();
        Input input = player.input;
        if (client.world != world || !player.isAlive() || player.hasVehicle() || player.abilities.flying
                || player.isFallFlying() || player.isSleeping() || player.isUsingItem()
                || player.isInLava() || player.isClimbing()
                || player.hasStatusEffect(StatusEffects.LEVITATION) || player.hasStatusEffect(StatusEffects.JUMP_BOOST)
                || player.hasStatusEffect(StatusEffects.SLOW_FALLING) || player.hasStatusEffect(StatusEffects.SPEED)
                || player.hasStatusEffect(StatusEffects.SLOWNESS) || player.hasStatusEffect(StatusEffects.BLINDNESS)) {
            stop("Stopped because movement conditions changed.");
            return false;
        }
        if (input.pressingForward || input.pressingBack || input.pressingLeft || input.pressingRight
                || input.jumping || input.sneaking) {
            stop("Manual control.");
            return false;
        }
        if (client.currentScreen != null) {
            plan = null;
            camera.reset();
            return false;
        }
        ticks++;
        Terrain terrain = new Terrain(world);
        Physics physics = new Physics(terrain, player);
        State live = new State(player);
        if (physics.stable(live, goal)) {
            stop("Arrived at " + goal.toShortString() + " in " + ticks + " ticks.");
            return false;
        }
        BlockPos feet = new BlockPos(player.getPos());
        int surface = -1;
        if (live.wet) {
            surface = physics.surface(live);
            if (surface < 0) {
                stop("Swimming requires open, still water.");
                return false;
            }
            feet = new BlockPos(feet.getX(), surface, feet.getZ());
            if (needsAir(live)) {
                plan = null;
                return swimWhilePlanning(player, physics, live, surface);
            }
        }
        double distance = goal.getSquaredDistance(live.x, live.y + 0.5, live.z, true);
        if (distance < bestDistance) {
            bestDistance = distance;
            lastProgress = ticks;
        }
        if (ticks - lastProgress > 160) {
            stop("No progress toward the destination.");
            return false;
        }
        Physics.Keys last = plan == null || plan.index == 0 ? null : plan.inputs[plan.index - 1];
        if (plan != null && !plan.valid(physics, live, goal)) plan = null;
        if (route != null && (live.ground || live.wet) && (!route.valid(terrain, live)
                || (ticks > lastProgress && (ticks - lastProgress) % 24 == 0))) {
            resetRoute();
        }
        if (route == null) {
            if (!live.ground && !live.wet) return false;
            if (search == null) search = new RouteSearch(feet, goal, null);
            route = search.advance(terrain, System.nanoTime() + 2_000_000L);
            if (route == null) return swimWhilePlanning(player, physics, live, surface);
            search = null;
            if (route.points.length < 2 && !route.complete) {
                stop("No supported route to " + goal.toShortString() + " in loaded terrain.");
                return false;
            }
            if (route.points.length > 4) secondSearch = new RouteSearch(feet, goal, route);
        }
        if (secondSearch != null) {
            alternate = secondSearch.advance(terrain, System.nanoTime() + 650_000L);
            if (alternate != null) secondSearch = null;
        }
        if (alternate != null && !alternate.valid(terrain, live)) alternate = null;

        // Keep a validated input suffix while the next horizon is being optimized.
        if (plan == null || plan.index % 6 == 0) {
            TrajectorySearch local = new TrajectorySearch(physics, live, goal, route, alternate, last);
            Plan candidate = local.search(System.nanoTime() + (plan == null ? 4_000_000L : 2_000_000L));
            if (candidate != null && (plan == null || local.improves(candidate, plan))) plan = candidate;
        }
        if (plan == null) {
            if (live.ground || live.wet) {
                resetRoute();
                if (++retries > 10) {
                    stop("No safe input sequence found. Stopped.");
                    return false;
                }
            }
            return swimWhilePlanning(player, physics, live, surface);
        }
        retries = 0;
        return apply(player, live, plan.next(physics, live));
    }

    private boolean swimWhilePlanning(ClientPlayerEntity player, Physics physics, State live, int surface) {
        if (surface < 0) return false;
        boolean needsAir = needsAir(live);
        boolean jump = live.swim ? physics.riseTicks(live, surface) > 0 : needsAir;
        Physics.Keys cruise = new Physics.Keys(live.yaw, 0f, 1, 0, jump);
        if (!needsAir) {
            State next = new State(live);
            if (!physics.step(next, cruise) || !next.wet) return false;
        }
        return apply(player, live, cruise);
    }

    private static boolean needsAir(State live) {
        return live.eyes && live.air <= Physics.AIR_RESERVE + 20;
    }

    private boolean apply(ClientPlayerEntity player, State live, Physics.Keys keys) {
        boolean sprint = keys.apply(player);
        camera.aim(live.yaw, live.pitch, player.yaw, player.pitch, System.nanoTime());
        return sprint;
    }
}
