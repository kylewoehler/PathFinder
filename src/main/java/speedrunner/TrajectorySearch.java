package speedrunner;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import speedrunner.Physics.Keys;
import speedrunner.Physics.State;
import speedrunner.RouteSearch.Route;

import java.util.PriorityQueue;

/** Bounded, weighted A* on simulated input sequences. Only the pruning key is quantized. */
final class TrajectorySearch {
    private static final int HORIZON = 56;
    private final PriorityQueue<Node> open = new PriorityQueue<>();
    private final Long2ObjectOpenHashMap<Node> seen = new Long2ObjectOpenHashMap<>();
    private final Physics physics;
    private final BlockPos goal;
    private final Route primary, alternate;
    private final State start;
    private final Keys initial;
    private Node finish, frontier, fallback;
    private final float[] headings = new float[16];
    private int headingCount;

    TrajectorySearch(Physics physics, State start, BlockPos goal, Route primary, Route alternate, Keys last) {
        this.physics = physics;
        this.start = start;
        this.goal = goal;
        this.primary = primary;
        this.alternate = alternate;
        initial = new Keys(start.yaw, start.pitch, last == null ? 0 : last.forward,
                last == null ? 0 : last.sideways, last != null && last.jump);
    }

    Plan search(long deadline) {
        Node root = new Node(null, start, null, initial, 0, 0, estimate(start));
        open.add(root);
        seen.put(root.key, root);
        int expanded = 0, firstFrontier = -1;
        while (!open.isEmpty() && expanded < 160) {
            if (expanded >= 6 && System.nanoTime() >= deadline) break;
            Node n = open.poll();
            if (seen.get(n.key) != n) continue;
            if (finish != null && n.cost >= finish.cost) continue;
            if (n != root && n.eta < root.eta && physics.canContinue(n.state)) {
                if (n.ticks >= HORIZON || distance(start, n.state) >= 17) {
                    if (frontier == null || n.cost + n.eta < frontier.cost + frontier.eta) frontier = n;
                    if (firstFrontier < 0) firstFrontier = expanded;
                    if (expanded - firstFrontier >= 8) break;
                    continue;
                }
                if (fallback == null || n.priority < fallback.priority) fallback = n;
            }
            if (n.ticks >= HORIZON + 18) continue;
            expand(n);
            expanded++;
            if (finish != null && (open.isEmpty() || open.peek().cost + open.peek().eta >= finish.cost)) break;
        }
        if (start.ground && !start.wet) trySteadyPaces(root);
        if (finish == null && frontier == null && fallback == null) {
            // A short budget can expire with only airborne states expanded.
            while (!open.isEmpty()) {
                Node n = open.poll();
                if (n.eta < root.eta && physics.canContinue(n.state)) {
                    fallback = n;
                    break;
                }
            }
        }
        Node end = finish != null ? finish : frontier != null ? frontier : fallback;
        if (end == null) return null;
        Keys[] inputs = new Keys[end.ticks];
        for (Node n = end; n.parent != null; n = n.parent) {
            for (int t = n.parent.ticks; t < n.ticks; t++) inputs[t] = n.action.at(t - n.parent.ticks);
        }
        return new Plan(inputs, end.state, end == finish);
    }

    // A small lead at the horizon can leave us airborne over the destination.
    // Compare full runs with different launch timings and up to one air strafe.
    // Only a stable finish competes with the search. Partial runs stay off the queue.
    private void trySteadyPaces(Node root) {
        double range = goal.getSquaredDistance(start.x, start.y + 0.5, start.z, true);
        if (range > 80 * 80) return;
        float yaw = heading(start, goal, 0);
        Action run = new Action(yaw, 1, 0, -1);
        Action jump = new Action(yaw, 1, 0, 0);
        if (range <= 25) simulate(root, run, 18, false);
        for (int strafe = 0; strafe <= 1; strafe++) {
            for (int delay = 0; delay <= 6; delay++) {
                Node n = simulate(root, new Action(yaw, 1, strafe, delay), delay + 17, false);
                double previous = range;
                while (n != null && n.ticks < 240 && n.state.ground && !n.state.wet && !n.state.blocked) {
                    State s = n.state;
                    double remaining = goal.getSquaredDistance(s.x, s.y + 0.5, s.z, true);
                    if (remaining >= previous) break;
                    previous = remaining;
                    if (remaining <= 25) simulate(n, run, 18, false);
                    n = simulate(n, jump, 17, false);
                }
            }
        }
    }

    boolean improves(Plan candidate, Plan previous) {
        if (candidate.complete != previous.complete) return candidate.complete;
        return remainingCost(candidate) + 1e-6 < remainingCost(previous);
    }

    private double remainingCost(Plan plan) {
        double cost = plan.complete ? 0 : estimate(plan.end);
        Keys last = initial;
        for (int i = plan.index; i < plan.inputs.length; i++) {
            cost += inputCost(last, plan.inputs[i]);
            last = plan.inputs[i];
        }
        return cost;
    }

    // Costs are in ticks. A 45-degree strafe and return over an 11-tick
    // flight costs 0.46 extra. Repeated transitions cost more than holding.
    private static double inputCost(Keys last, Keys next) {
        double turn = Math.abs(MathHelper.wrapDegrees(next.yaw - last.yaw));
        int changes = Math.abs(next.forward - last.forward) + Math.abs(next.sideways - last.sideways);
        if (!Float.isNaN(next.pitch)) {
            turn += Math.abs(next.pitch - (Float.isNaN(last.pitch) ? 0 : last.pitch));
            if (next.jump != last.jump) changes++;
        }
        return 1 + turn / 360 + 0.05 * changes + 0.01 * Math.abs(next.sideways);
    }

    private void expand(Node n) {
        State s = n.state;
        headingCount = 0;
        if (s.wet) {
            swim(n);
            return;
        }
        // Different branches can use either guide, or leave both entirely.
        addHeading(s, goal, s.ground ? 2.2 : 5);
        guide(n, primary);
        if (alternate != null) guide(n, alternate);
        addAngle(s.yaw);
        float direct = headings[0];
        addAngle(direct - 25);
        addAngle(direct + 25);
        boolean near = Math.abs(goal.getX() + 0.5 - s.x) + Math.abs(goal.getZ() + 0.5 - s.z) < 5;
        if (near && s.ground && goal.getY() < MathHelper.floor(s.y)) {
            // Move just far enough to clear the lip, then coast or countersteer.
            for (int run = 1; run <= 4; run++) {
                trial(n, new Action(direct, run, 0), 14);
                trial(n, new Action(direct, run, -1), 14);
            }
        }
        for (int i = 0; i < headingCount; i++) {
            float yaw = headings[i];
            if (s.ground) {
                trial(n, yaw, 1, 0, -1, 1);
                trial(n, yaw, 1, 0, -1, 4);
                if (s.cooldown <= 1) {
                    trial(n, yaw, 1, 0, 0, 17);
                    if (i < 2) trial(n, yaw, 1, 1, 0, 17);
                    if (i < 3 || near) trial(n, yaw, 1, 0, 0, 4);
                }
                // Expand several run-ups directly so an early, fast jump that hits
                // the next ledge cannot crowd all later launch ticks out of the queue.
                if (i < 2) {
                    for (int delay = 1; delay <= 4; delay++) trial(n, yaw, 1, 0, delay, delay + 17);
                }
            } else {
                trial(n, yaw, 1, 0, -1, 17);
                if (i < 3) trial(n, yaw, 1, 0, -1, 3);
            }
        }
        trial(n, s.yaw, 0, 0, -1, s.ground ? 1 : 17);
        trial(n, s.yaw, -1, 0, -1, s.ground ? 1 : 4);
        trial(n, s.yaw, 1, 1, -1, 3);
        trial(n, s.yaw, 1, -1, -1, 3);
    }

    private void swim(Node n) {
        State s = n.state;
        addHeading(s, goal, 5);
        int near = primary.nearest(s);
        addHeading(s, primary.points[Math.min(near + 4, primary.points.length - 1)], 6);
        addHeading(s, primary.points[Math.min(near + 1, primary.points.length - 1)], 2);
        if (alternate != null) {
            int i = Math.min(alternate.nearest(s) + 4, alternate.points.length - 1);
            addHeading(s, alternate.points[i], 6);
        }
        addAngle(s.yaw);
        int surface = physics.surface(s);
        int strokes = s.swim ? physics.riseTicks(s, surface) : 0;
        boolean exit = s.blocked || nearBank(s, primary, surface)
                || (alternate != null && nearBank(s, alternate, surface));
        for (int i = 0; i < headingCount; i++) {
            float yaw = headings[i];
            // Submerge to initiate a sprint, then hold a breathing height.
            // Breaching in open water loses the sprint on re-entry.
            Action cruise = new Action(yaw, strokes, 0f);
            trial(n, cruise, 10);
            trial(n, cruise, 3);
            if (exit || (!s.swim && s.ground)) {
                trial(n, cruise, 1);
                if (s.swim) {
                    trySwimExit(n, yaw, -15f);
                    trySwimExit(n, yaw, -30f);
                } else {
                    trial(n, new Action(yaw, 10, 0f), 10);
                }
            }
        }
    }

    private void trySwimExit(Node parent, float yaw, float pitch) {
        Node landing = simulate(parent, new Action(yaw, 10, pitch), 10, false);
        if (landing != null && landing.state.ground && !landing.state.wet) offer(landing);
    }

    private boolean nearBank(State s, Route route, int surface) {
        int near = route.nearest(s);
        for (int i = near; i < route.points.length && i <= near + 4; i++) {
            BlockPos p = route.points[i];
            if (p.getY() > surface && p.getSquaredDistance(s.x, surface + 1.5, s.z, true) <= 16) return true;
        }
        return false;
    }

    private void guide(Node n, Route route) {
        State s = n.state;
        int near = route.nearest(s);
        BlockPos[] points = route.points;
        // Aim at the first landing before looking farther along the route.
        for (int i = near + 1; i < points.length && i <= near + 4; i++) {
            BlockPos p = points[i], prev = points[i - 1];
            if (p.getY() == prev.getY() && Math.abs(p.getX() - prev.getX()) <= 1
                    && Math.abs(p.getZ() - prev.getZ()) <= 1) continue;
            double dx = p.getX() + 0.5 - s.x, dz = p.getZ() + 0.5 - s.z;
            boolean down = p.getY() < prev.getY();
            if (s.ground && prev.getY() - p.getY() == 3) approachDrop(n, prev, p, i > near + 1);
            if (dx * dx + dz * dz > 36) break;
            float yaw = heading(s, p, s.ground ? (down ? 2.2 : 4.5) : 5);
            addAngle(yaw);
            if (s.ground && down) {
                trial(n, yaw, 1, 0, -1, 15);
            } else if (s.ground && s.cooldown <= 1) {
                // Redirect in the air to catch short shelves and set up the next turn.
                float turn = heading(s, points[Math.min(i + 1, points.length - 1)], 4.5);
                trial(n, new Action(yaw, turn), 16);
                if (dx * dx + dz * dz < 10) trial(n, new Action(yaw, yaw + 180), 16);
            }
            break;
        }
        addHeading(s, points[Math.min(near + 4, points.length - 1)], 4.8);
        addHeading(s, points[Math.min(near + 1, points.length - 1)], 2.2);
        addHeading(s, points[Math.min(near + 8, points.length - 1)], 3.5);
    }

    // Jumping off a three-block drop falls too far. Land a jump on the lip
    // and carry its velocity over the edge toward the near face of the landing.
    private void approachDrop(Node n, BlockPos lip, BlockPos landing, boolean hasRunUp) {
        State s = n.state;
        float carry = (float) Math.toDegrees(Math.atan2(-s.vx, s.vz));
        trial(n, carry + 45, 1, 1, -1, 14);
        if (!hasRunUp || lip.getSquaredDistance(s.x, s.y, s.z, true) >= 25) return;
        double x = landing.getX() + 0.5 - s.x - 0.5 * Math.signum(landing.getX() - lip.getX());
        double z = landing.getZ() + 0.5 - s.z - 0.5 * Math.signum(landing.getZ() - lip.getZ());
        float yaw = (float) Math.toDegrees(Math.atan2(-x, z));
        for (int run = 0; run <= 4; run++) {
            trial(n, new Action(yaw, 1, 1, run), run + 21, true);
        }
    }

    private void addHeading(State s, BlockPos p, double carry) {
        addAngle(heading(s, p, carry));
    }

    private static float heading(State s, BlockPos p, double carry) {
        double x = p.getX() + 0.5 - s.x - carry * s.vx;
        double z = p.getZ() + 0.5 - s.z - carry * s.vz;
        return (float) Math.toDegrees(Math.atan2(-x, z));
    }

    private void addAngle(float yaw) {
        for (int i = 0; i < headingCount; i++) {
            if (Math.abs(MathHelper.wrapDegrees(yaw - headings[i])) < 2) return;
        }
        headings[headingCount++] = yaw;
    }

    private void trial(Node parent, float yaw, int forward, int sideways, int jumpTick, int duration) {
        trial(parent, new Action(yaw, forward, sideways, jumpTick), duration);
    }

    private void trial(Node parent, Action action, int duration) {
        trial(parent, action, duration, false);
    }

    private void trial(Node parent, Action action, int duration, boolean runOff) {
        Node child = simulate(parent, action, duration, runOff);
        if (child != null) offer(child);
    }

    private void offer(Node child) {
        Node prior = seen.get(child.key);
        if (prior != null && prior.cost <= child.cost) return;
        seen.put(child.key, child);
        open.add(child);
    }

    private Node simulate(Node parent, Action action, int duration, boolean runOff) {
        int jumpTick = action.jumpTick;
        State s = new State(parent.state);
        int ticks = parent.ticks;
        double cost = parent.cost;
        Keys last = parent.last;
        for (int i = 0; i < duration; i++) {
            if (i == jumpTick && !s.ground) return null;
            Keys keys = action.at(i);
            cost += inputCost(last, keys);
            if (finish != null && cost >= finish.cost) return null;
            last = keys;
            boolean airborne = !s.ground;
            if (!physics.step(s, keys)) return null;
            ticks++;
            if (s.at(goal) && physics.stable(s, goal)) {
                finish = new Node(parent, s, action, last, ticks, cost, 0);
                return null;
            }
            if (parent.state.swim && !s.wet && !s.ground) {
                // Commit to leaving the water only if this jump reaches the bank.
                Node breach = new Node(parent, s, action, last, ticks, cost, 0);
                Node landing = simulate(breach, new Action(s.yaw, 1, 0, -1), 12, false);
                return landing != null && landing.state.ground && !landing.state.wet ? landing : null;
            }
            if (s.wet != parent.state.wet || s.swim != parent.state.swim) break;
            if (!s.wet && s.ground && (airborne || s.blocked)) {
                if (!runOff || s.blocked || s.y < parent.state.y) break;
                runOff = false;
            }
        }
        if (!s.wet && s.ground && parent.state.ground && distance(parent.state, s) < 0.001 && jumpTick < 0
                && s.blocked == parent.state.blocked && s.cooldown == parent.state.cooldown) return null;
        return new Node(parent, s, action, last, ticks, cost, estimate(s));
    }

    private static double distance(State a, State b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    // Guidance ranks the queue, never rejects a path. Both estimates are in ticks.
    private double estimate(State s) {
        double eta = estimate(s, primary);
        if (alternate != null) eta = Math.min(eta, estimate(s, alternate));
        return eta;
    }

    private double estimate(State s, Route route) {
        int i = Math.min(route.nearest(s) + 2, route.points.length - 1);
        BlockPos target = route.points[i];
        double dx = target.getX() + 0.5 - s.x, dz = target.getZ() + 0.5 - s.z;
        double length = Math.sqrt(dx * dx + dz * dz);
        double approach = (dx * s.vx + dz * s.vz) / Math.max(length, 0.5);
        double dy = target.getY() - s.y;
        double vertical = dy > 0 ? dy * 8.5 : -dy * 3;
        double horizontal = length * (s.wet ? 5.1 : 2.85) - approach * 6;
        return route.remaining[i] + Math.max(horizontal, vertical);
    }

    private static long key(State s, Keys last) {
        // Eighth-block positions on the ground retain narrow takeoff windows.
        int precision = s.ground || s.wet ? 8 : 4;
        long h = Math.round(s.x * precision);
        h = h * 1009 + Math.round(s.y * precision);
        h = h * 1009 + Math.round(s.z * precision);
        h = h * 127 + Math.round(s.vx * 25);
        h = h * 127 + Math.round(s.vy * 25);
        h = h * 127 + Math.round(s.vz * 25);
        h = h * 24 + Math.floorMod(Math.round(s.yaw / 15), 24);
        h = h * 9 + (last.forward + 1) * 3 + last.sideways + 1;
        h = h * 16 + s.cooldown;
        h = h * 8 + Math.round(s.fall * 2);
        if (s.wet || s.low) {
            h = h * 32 + (s.wet ? 1 : 0) + (s.swim ? 2 : 0) + (s.low ? 4 : 0)
                    + (s.eyes ? 8 : 0) + (s.submerged ? 16 : 0);
            h = h * 16 + s.air / 20;
        }
        return h * 8 + (s.ground ? 1 : 0) + (s.sprint ? 2 : 0) + (s.blocked ? 4 : 0);
    }

    private static final class Action {
        final Keys jump, held, air;
        final int jumpTick, change;

        Action(float yaw, int strokes, float pitch) {
            jumpTick = -1;
            change = strokes - 1;
            jump = null;
            held = new Keys(yaw, pitch, 1, 0, true);
            air = new Keys(yaw, pitch, 1, 0, false);
        }

        Action(float yaw, float airYaw) {
            jumpTick = change = 0;
            held = jump = new Keys(yaw, 1, 0, true);
            air = new Keys(airYaw, 1, 0, false);
        }

        Action(float yaw, int run, int brake) {
            jumpTick = -1;
            jump = null;
            change = run - 1;
            held = new Keys(yaw, 1, 0, false);
            air = new Keys(yaw, brake, 0, false);
        }

        Action(float yaw, int forward, int sideways, int jumpTick) {
            this.jumpTick = change = jumpTick;
            held = new Keys(yaw, forward, jumpTick < 0 ? sideways : 0, false);
            jump = jumpTick >= 0 ? new Keys(yaw, forward, 0, true) : null;
            // Keep the launch boost aligned. In flight, normalized diagonal input
            // provides full acceleration when yaw compensates for the strafe.
            air = jumpTick >= 0 && sideways != 0 ? new Keys(yaw + 45 * sideways, forward, sideways, false) : held;
        }

        Keys at(int tick) {
            if (tick == jumpTick) return jump;
            return tick > change ? air : held;
        }
    }

    private static final class Node implements Comparable<Node> {
        final Node parent;
        final State state;
        final Action action;
        final Keys last;
        final long key;
        final int ticks;
        final double cost, eta, priority;

        Node(Node parent, State state, Action action, Keys last, int ticks, double cost, double eta) {
            this.parent = parent;
            this.state = state;
            this.action = action;
            this.last = last;
            this.ticks = ticks;
            this.cost = cost;
            this.eta = eta;
            this.priority = cost + 1.35 * eta;
            this.key = key(state, last);
        }

        @Override
        public int compareTo(Node other) {
            return Double.compare(priority, other.priority);
        }
    }

    static final class Plan {
        final Keys[] inputs;
        final State end;
        final boolean complete;
        int index;
        State expected;

        Plan(Keys[] inputs, State end, boolean complete) {
            this.inputs = inputs;
            this.end = end;
            this.complete = complete;
        }

        boolean valid(Physics physics, State current, BlockPos goal) {
            if (index == inputs.length || !current.matches(expected)) return false;
            State s = new State(current);
            for (int t = index; t < inputs.length; t++) {
                if (!physics.step(s, inputs[t])) return false;
            }
            return s.matches(end) && (complete ? physics.stable(s, goal) : physics.canContinue(s));
        }

        Keys next(Physics physics, State current) {
            Keys keys = inputs[index++];
            expected = new State(current);
            physics.step(expected, keys);
            return keys;
        }
    }
}
