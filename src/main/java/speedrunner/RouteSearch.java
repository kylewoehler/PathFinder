package speedrunner;

import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import static speedrunner.Terrain.CLEAR;

/** Time-sliced coarse search. Edge times are estimates, never charged to the input search. */
final class RouteSearch {
    private static final int MAX_NODES = 4096;
    private final PriorityQueue<Node> open = new PriorityQueue<>();
    private final Map<BlockPos, Node> best = new HashMap<>();
    private final Set<BlockPos> shared = new HashSet<>();
    private final BlockPos start, goal;
    private Node closest;
    private int expanded;

    RouteSearch(BlockPos start, BlockPos goal, Route primary) {
        this.start = start;
        this.goal = goal;
        // Diversify the second guide without inflating its predicted travel time.
        if (primary != null) {
            for (int i = 1; i < Math.min(primary.points.length - 1, 20); i++) shared.add(primary.points[i]);
        }
        offer(null, start, 0);
        closest = open.peek();
    }

    Route advance(Terrain terrain, long deadline) {
        while (!open.isEmpty() && expanded < MAX_NODES) {
            Node n = open.poll();
            if (best.get(n.pos) != n) continue;
            expanded++;
            if (n.pos.equals(goal)) return new Route(n, goal);
            if (n.remaining < closest.remaining) closest = n;
            if (n.pos.getSquaredDistance(start.getX(), start.getY(), start.getZ(), false) >= 48 * 48
                    && closest.parent != null) break;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx != 0 || dz != 0) explore(terrain, n, dx, dz);
                }
            }
            if ((expanded & 3) == 0 && System.nanoTime() >= deadline) return null;
        }
        return new Route(closest, goal);
    }

    private void explore(Terrain map, Node from, int dx, int dz) {
        int x = from.pos.getX() + dx, y = from.pos.getY(), z = from.pos.getZ() + dz;
        boolean diagonal = dx != 0 && dz != 0;
        double length = diagonal ? Math.sqrt(2) : 1;
        if (map.surface(x - dx, y, z - dz)) {
            if (diagonal && (!map.surface(x - dx, y, z) || !map.surface(x, y, z - dz))) return;
            if (map.surface(x, y, z)) {
                // A standing player cannot initiate sprint swimming in a single layer.
                double pace = map.cell(x, y - 1, z) == Terrain.WATER ? 5.1 : 10.2;
                offer(from, new BlockPos(x, y, z), length * pace);
            } else if (map.stand(x, y + 1, z) && map.cell(x, y + 1, z).height <= 0.5) {
                offer(from, new BlockPos(x, y + 1, z), 7);
            }
            return;
        }
        boolean clearSides = !diagonal || (map.body(x - dx, y, z) && map.body(x, y, z - dz));
        if (map.stand(x, y, z)) {
            if (!clearSides) return;
            // While crossing onto a slab the player's head still spans the previous cell.
            double height = Math.max(map.cell(x, y, z).height, map.cell(x - dx, y, z - dz).height);
            if (height > 0.2 && (map.cell(x - dx, y + 2, z - dz) != CLEAR
                    || map.cell(x, y + 2, z) != CLEAR)) return;
            // Repeated short jumps in a two-block tunnel are quicker than open-air jumps.
            double pace = map.cell(x, y + 2, z).height == 1 ? 2.1 : 2.8;
            offer(from, new BlockPos(x, y, z), length * pace);
            return;
        }
        if (map.stand(x, y + 1, z) && map.cell(x - dx, y + 2, z - dz) == CLEAR) {
            // A rising diagonal can turn around one solid corner after takeoff.
            if (diagonal && !map.body(x - dx, y + 1, z) && !map.body(x, y + 1, z - dz)) return;
            boolean step = map.cell(x - dx, y, z - dz).height >= 0.5;
            offer(from, new BlockPos(x, y + 1, z), step ? length * 3.5 : (clearSides ? 9 : 10));
            return;
        }
        if (!clearSides || !map.body(x, y, z)) return;
        for (int drop = 1; drop <= 3; drop++) {
            if (map.surface(x, y - drop, z)) {
                offer(from, new BlockPos(x, y - drop, z), 3 + 2 * drop);
                break;
            }
            if (map.stand(x, y - drop, z)) {
                offer(from, new BlockPos(x, y - drop, z), 3 + 2 * drop);
                break;
            }
            if (map.cell(x, y - drop, z) != CLEAR) break;
        }
        if (!diagonal) ledge(map, from, dx, dz);
    }

    // Only fan out at an edge. The input search checks the actual launch speed,
    // corner clearance and fall distance before committing to any crossing.
    private void ledge(Terrain map, Node from, int dx, int dz) {
        int x = from.pos.getX(), y = from.pos.getY(), z = from.pos.getZ();
        boolean canJump = map.body(x, y + 2, z);
        for (int forward = 2; forward <= 5; forward++) {
            for (int side = -forward; side <= forward; side++) {
                int dist2 = forward * forward + side * side;
                if (dist2 > 29) continue;
                int tx = x + dx * forward - dz * side, tz = z + dz * forward + dx * side;
                if (!map.body(tx, y + 1, tz)) continue;
                int dy = 1;
                while (dy >= -3 && map.cell(tx, y + dy - 1, tz) == CLEAR) dy--;
                if (dy < -3 || !map.stand(tx, y + dy, tz)) continue;
                // Allow a lateral offset of one block at the end of a running drop.
                int reach = 1 - dy;
                boolean runOff = dy < 0 && dist2 <= reach * reach + 1;
                if (!runOff && (!canJump || dy == -3 || (dy == 1 && dist2 > 17)
                        || (dy == 0 && dist2 > 25) || map.cell(tx, y + 3, tz) != CLEAR)) continue;
                if (!clearArc(map, from.pos, dx, dz, forward, side, runOff)) continue;
                int flight = runOff ? 3 - 2 * dy : jumpTicks(dy);
                offer(from, new BlockPos(tx, y + dy, tz), Math.max(flight, Math.sqrt(dist2) * 2.8));
            }
        }
    }

    private static boolean clearArc(Terrain map, BlockPos start, int dx, int dz,
                                    int forward, int side, boolean runOff) {
        int y = start.getY();
        for (int i = 1; i < forward; i++) {
            // At a corner the player can finish the lateral turn in flight.
            int offset = side * i / forward;
            int x = start.getX() + dx * i - dz * offset;
            int z = start.getZ() + dz * i + dx * offset;
            if (!map.body(x, y, z) || map.cell(x, y - 1, z).height == 1
                    || (!runOff && !map.body(x, y + 2, z))) return false;
        }
        return true;
    }

    // First descending contact in the simulator for full-block landings.
    private static int jumpTicks(int dy) {
        if (dy == 1) return 9;
        if (dy == 0) return 12;
        return 13 - dy;
    }

    private void offer(Node parent, BlockPos pos, double ticks) {
        double travel = parent == null ? 0 : parent.travel + ticks;
        double bias = (parent == null ? 0 : parent.bias) + (shared.contains(pos) ? 3 : 0);
        Node old = best.get(pos);
        if (old != null && old.travel + old.bias <= travel + bias + 1e-6) return;
        double dx = goal.getX() - pos.getX(), dz = goal.getZ() - pos.getZ();
        int dy = goal.getY() - pos.getY();
        double remaining = Math.max(Math.sqrt(dx * dx + dz * dz) * 2.8, dy > 0 ? dy * 8.5 : -dy * 3);
        Node node = new Node(parent, pos, travel, bias, remaining);
        best.put(pos, node);
        open.add(node);
    }

    private static final class Node implements Comparable<Node> {
        final Node parent;
        final BlockPos pos;
        final double travel, bias, remaining;

        Node(Node parent, BlockPos pos, double travel, double bias, double remaining) {
            this.parent = parent;
            this.pos = pos;
            this.travel = travel;
            this.bias = bias;
            this.remaining = remaining;
        }

        @Override
        public int compareTo(Node other) {
            return Double.compare(travel + bias + 1.08 * remaining, other.travel + other.bias + 1.08 * other.remaining);
        }
    }

    static final class Route {
        final BlockPos[] points;
        final double[] remaining;
        final boolean complete;
        int index;

        Route(Node end, BlockPos goal) {
            int size = 0;
            for (Node n = end; n != null; n = n.parent) size++;
            points = new BlockPos[size];
            remaining = new double[size];
            complete = end.pos.equals(goal);
            for (Node n = end; n != null; n = n.parent) {
                points[--size] = n.pos;
                remaining[size] = end.travel - n.travel + end.remaining;
            }
        }

        int nearest(Physics.State s) {
            double best = Double.POSITIVE_INFINITY;
            int near = index;
            for (int i = Math.max(0, index - 2); i < points.length && i <= index + 26; i++) {
                BlockPos p = points[i];
                double dx = s.x - p.getX() - 0.5, dz = s.z - p.getZ() - 0.5;
                double dy = s.y - p.getY();
                double dist = dx * dx + dz * dz + dy * dy * (s.ground ? 1 : 0.2);
                if (dist < best) {
                    near = i;
                    best = dist;
                }
            }
            return near;
        }

        boolean valid(Terrain map, Physics.State s) {
            index = nearest(s);
            if (!complete && index + 10 >= points.length) return false;
            if (points[index].getSquaredDistance(s.x, s.y, s.z, false) > 36) return false;
            for (int i = index + 1; i < points.length && i <= index + 12; i++) {
                if (!map.waypoint(points[i])) return false;
            }
            return true;
        }
    }
}
