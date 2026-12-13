package speedrunner;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import speedrunner.mixin.LivingEntityAccess;

import java.util.Arrays;

import static net.minecraft.util.math.MathHelper.floor;

/** Player movement between consecutive client input samples in 1.16.1. */
final class Physics {
    private static final double R = 0.6f / 2, HEIGHT = 1.8f, EPS = 1e-7;
    static final int AIR_RESERVE = 40;
    private final Terrain terrain;
    private final boolean canSprint, dolphinsGrace;
    private final int depthStrider;
    private final float speed;
    private Box[] obstacles = new Box[16];
    private int count;
    private boolean waterInSweep;

    Physics(Terrain terrain, ClientPlayerEntity player) {
        this.terrain = terrain;
        canSprint = player.getHungerManager().getFoodLevel() > 6 || player.abilities.allowFlying;
        speed = player.getMovementSpeed() / (player.isSprinting() ? 1.3f : 1);
        depthStrider = Math.min(3, EnchantmentHelper.getDepthStrider(player));
        dolphinsGrace = player.hasStatusEffect(StatusEffects.DOLPHINS_GRACE);
    }

    static final class State {
        double x, y, z, vx, vy, vz;
        float yaw, pitch, fall;
        boolean ground, sprint, blocked;
        boolean wet, eyes, submerged, swim, low;
        int cooldown, air;

        State(ClientPlayerEntity player) {
            x = player.getX();
            y = player.getY();
            z = player.getZ();
            vx = player.getVelocity().x;
            vy = player.getVelocity().y;
            vz = player.getVelocity().z;
            yaw = player.yaw;
            pitch = player.pitch;
            fall = player.fallDistance;
            ground = player.isOnGround();
            sprint = player.isSprinting();
            blocked = player.horizontalCollision;
            cooldown = ((LivingEntityAccess) player).speedrunner$getJumpCooldown();
            wet = player.isTouchingWater();
            eyes = player.isSubmergedIn(FluidTags.WATER);
            submerged = player.isSubmergedInWater();
            swim = player.isSwimming();
            low = player.getHeight() == 0.6f;
            air = player.getAir();
        }

        State(State from) {
            x = from.x;
            y = from.y;
            z = from.z;
            vx = from.vx;
            vy = from.vy;
            vz = from.vz;
            yaw = from.yaw;
            pitch = from.pitch;
            fall = from.fall;
            ground = from.ground;
            sprint = from.sprint;
            blocked = from.blocked;
            cooldown = from.cooldown;
            wet = from.wet;
            eyes = from.eyes;
            submerged = from.submerged;
            swim = from.swim;
            low = from.low;
            air = from.air;
        }

        double height() {
            return low ? 0.6f : HEIGHT;
        }

        boolean at(BlockPos goal) {
            return ground && !wet && floor(x) == goal.getX() && floor(y) == goal.getY() && floor(z) == goal.getZ();
        }

        boolean matches(State other) {
            return ground == other.ground && sprint == other.sprint && blocked == other.blocked
                    && wet == other.wet && eyes == other.eyes && submerged == other.submerged
                    && swim == other.swim && low == other.low
                    && cooldown == other.cooldown && Math.abs(fall - other.fall) < 0.02
                    && Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z) < 0.015
                    && Math.abs(vx - other.vx) + Math.abs(vy - other.vy) + Math.abs(vz - other.vz) < 0.005;
        }
    }

    static final class Keys {
        final float yaw, pitch;
        final int forward, sideways;
        final boolean jump;

        Keys(float yaw, int forward, int sideways, boolean jump) {
            this(yaw, Float.NaN, forward, sideways, jump);
        }

        Keys(float yaw, float pitch, int forward, int sideways, boolean jump) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.forward = forward;
            this.sideways = sideways;
            this.jump = jump;
        }

        boolean apply(ClientPlayerEntity player) {
            player.yaw += MathHelper.wrapDegrees(yaw - player.yaw);
            if (!Float.isNaN(pitch)) player.pitch = pitch;
            else if (player.getHeight() == 0.6f) player.pitch = 0;
            player.input.pressingForward = forward > 0;
            player.input.pressingBack = forward < 0;
            player.input.pressingLeft = sideways > 0;
            player.input.pressingRight = sideways < 0;
            // KeyboardInput scales both axes on the tick the player leaves swim pose.
            float scale = player.isHoldingSneakKey() ? 0.3f : 1;
            player.input.movementForward = forward * scale;
            player.input.movementSideways = sideways * scale;
            player.input.jumping = jump;
            return forward > 0;
        }
    }

    private static final Keys RELEASE = new Keys(0, 0, 0, false);

    // A partial plan can be extended in open water. Arrival still requires a dry stop.
    boolean canContinue(State s) {
        if (!s.wet) return stable(s, null);
        return (!s.eyes || s.air > AIR_RESERVE) && surface(s) >= 0;
    }

    int surface(State s) {
        return terrain.surfaceY(floor(s.x), floor(s.y), floor(s.z));
    }

    // Looking level, each tick moves 0.94 * vy and retains 80% of that.
    // Coast into the breathing band (feet 0.60 to 0.887 above the top cell's base).
    int riseTicks(State s, int surface) {
        double coast = 0.94 / (1 - 0.94 * 0.8);
        double rise = surface + 0.66 - (s.y + coast * s.vy);
        return Math.max(0, (int) Math.ceil(rise / (0.04 * coast)));
    }

    boolean stable(State from, BlockPos goal) {
        if (!from.ground || from.wet || (goal != null && !from.at(goal))) return false;
        State s = new State(from);
        for (int i = 0; i < 48; i++) {
            if (Math.abs(s.vx) < 0.003 && Math.abs(s.vz) < 0.003) {
                return terrain.stand(floor(s.x), floor(s.y), floor(s.z));
            }
            if (!step(s, RELEASE) || !s.ground || s.wet || (goal != null && !s.at(goal))) return false;
        }
        return false;
    }

    boolean step(State s, Keys keys) {
        float friction = s.ground ? terrain.cell(floor(s.x), floor(s.y - 0.5000001), floor(s.z)).friction : 1;
        // Air control is set at the end of the preceding player tick.
        float air = s.sprint ? 0.026f : 0.02f;
        if (s.swim) {
            s.sprint = s.wet && (s.ground || (canSprint && keys.forward > 0));
        } else {
            s.sprint = keys.forward > 0 && canSprint && !s.blocked && (!s.wet || s.submerged);
        }
        s.yaw = keys.yaw;
        if (!Float.isNaN(keys.pitch)) s.pitch = keys.pitch;
        else if (s.low) s.pitch = 0;
        float radians = s.yaw * 0.017453292f;
        float sin = MathHelper.sin(radians), cos = MathHelper.cos(radians);
        if (Math.abs(s.vx) < 0.003) s.vx = 0;
        if (Math.abs(s.vy) < 0.003) s.vy = 0;
        if (Math.abs(s.vz) < 0.003) s.vz = 0;
        s.cooldown = keys.jump ? Math.max(0, s.cooldown - 1) : 0;
        if (keys.jump && s.wet && (!s.ground || waterDepth(s) > 0.4)) {
            s.vy += 0.04f;
        } else if (keys.jump && s.ground && s.cooldown == 0) {
            s.vy = 0.42f;
            s.cooldown = 10;
            if (s.sprint) {
                s.vx -= sin * 0.2f;
                s.vz += cos * 0.2f;
            }
        }
        if (s.swim) {
            double look = -MathHelper.sin(s.pitch * 0.017453292f);
            if (look <= 0 || keys.jump || terrain.cell(floor(s.x), floor(s.y + 0.9), floor(s.z)) == Terrain.WATER) {
                s.vy += (look - s.vy) * (look < -0.2 ? 0.085 : 0.06);
            }
        }
        float movement = speed * (s.sprint ? 1.3f : 1);
        float acceleration = s.ground ? movement * (0.21600002f / (friction * friction * friction)) : air;
        float drag = friction * 0.91f;
        if (s.wet) {
            float strider = s.ground ? depthStrider : depthStrider * 0.5f;
            drag = s.sprint ? 0.9f : 0.8f;
            drag += (0.54600006f - drag) * strider / 3;
            acceleration = 0.02f + (movement - 0.02f) * strider / 3;
            if (dolphinsGrace) drag = 0.96f;
        }
        double scale = s.low && !s.wet ? 0.3f * 0.98f
                : keys.forward != 0 && keys.sideways != 0 ? Math.sqrt(0.5) : 0.98f;
        s.vx += (keys.sideways * (double) cos - keys.forward * sin) * acceleration * scale;
        s.vz += (keys.forward * (double) cos + keys.sideways * sin) * acceleration * scale;
        double oldY = s.y;
        waterInSweep = false;
        if (!move(s)) return false;
        s.vx *= drag;
        s.vz *= drag;
        if (s.wet) {
            s.vy = s.vy * 0.8f - (s.sprint ? 0 : 0.005);
            // Vanilla tests a translated, completely dry box before boosting over a lip.
            if (s.blocked && clearBox(s.x + s.vx, oldY + s.vy + 0.6f, s.z + s.vz, s.height(), true)) s.vy = 0.3f;
        } else {
            s.vy = (s.vy - 0.08) * 0.98f;
        }
        if ((waterInSweep || s.wet || s.low || s.swim || s.submerged || s.eyes) && !updateWater(s)) return false;
        s.air = s.eyes ? s.air - 1 : Math.min(300, s.air + 4);
        return !s.eyes || s.air > AIR_RESERVE;
    }

    private boolean updateWater(State s) {
        // updateSize runs after travel. At the next input sample, the client uses
        // the previous eye test for sprinting and the new one for breathing.
        if (s.low && !s.swim && !clearBox(s.x, s.y, s.z, HEIGHT, false)) return false;
        s.low = s.swim;
        s.submerged = s.eyes;
        double depth = waterDepth(s);
        if (depth < 0) return false;
        s.wet = depth > 0;
        if (s.wet) s.fall = 0;
        double eye = s.y + (s.low ? 0.4f : 1.62f) - 0.1111111119389534;
        s.eyes = s.wet && waterHeight(floor(s.x), floor(eye), floor(s.z)) > eye;
        s.swim = s.sprint && (s.swim ? s.wet : s.submerged);
        return true;
    }

    private double waterHeight(int x, int y, int z) {
        if (terrain.cell(x, y, z) != Terrain.WATER) return 0;
        return terrain.cell(x, y + 1, z) == Terrain.WATER ? y + 1 : y + 8f / 9;
    }

    private double waterDepth(State s) {
        double feet = s.y + 0.001;
        int y = floor(feet);
        double depth = 0;
        for (int x = floor(s.x - R + 0.001); x <= floor(s.x + R - 0.001); x++) {
            for (int z = floor(s.z - R + 0.001); z <= floor(s.z + R - 0.001); z++) {
                double top = waterHeight(x, y, z);
                if (top <= feet) continue;
                if (terrain.surfaceY(x, y, z) < 0) return -1;
                depth = Math.max(depth, top - feet);
            }
        }
        return depth;
    }

    private boolean clearBox(double x, double y, double z, double height, boolean dry) {
        for (int bx = floor(x - R + EPS); bx <= floor(x + R - EPS); bx++) {
            for (int bz = floor(z - R + EPS); bz <= floor(z + R - EPS); bz++) {
                for (int by = floor(y + EPS); by <= floor(y + height - EPS); by++) {
                    Terrain.Cell c = terrain.cell(bx, by, bz);
                    if (c == Terrain.AVOID || (dry && c == Terrain.WATER)) return false;
                    for (Box box : c.boxes) {
                        if (box.intersects(x - R, y, z - R, x + R, y + height, z + R)) return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean collect(State s, double rise) {
        count = 0;
        int x0 = floor(Math.min(s.x, s.x + s.vx) - R + EPS);
        int x1 = floor(Math.max(s.x, s.x + s.vx) + R - EPS);
        int y0 = floor(Math.min(s.y, s.y + s.vy) + EPS);
        int y1 = floor(s.y + s.height() + rise - EPS);
        int z0 = floor(Math.min(s.z, s.z + s.vz) - R + EPS);
        int z1 = floor(Math.max(s.z, s.z + s.vz) + R - EPS);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    Terrain.Cell cell = terrain.cell(x, y, z);
                    if (cell == Terrain.AVOID) return false;
                    if (cell == Terrain.WATER) waterInSweep = true;
                    for (Box box : cell.boxes) {
                        if (count == obstacles.length) obstacles = Arrays.copyOf(obstacles, count * 2);
                        obstacles[count++] = box;
                    }
                }
            }
        }
        return true;
    }

    private boolean move(State s) {
        if (!collect(s, Math.max(0, s.vy))) return false;
        double x = s.x, y = s.y, z = s.z;
        double dy = clip(s, 1, s.vy);
        s.y += dy;
        horizontal(s);
        boolean blocked = Math.abs(s.x - x - s.vx) > EPS || Math.abs(s.z - z - s.vz) > EPS;
        if ((s.ground || (s.vy < 0 && dy != s.vy)) && blocked) {
            double flatX = s.x, flatY = s.y, flatZ = s.z;
            s.x = x;
            s.y = y;
            s.z = z;
            if (!collect(s, 0.6f)) return false;
            s.y += clip(s, 1, 0.6f);
            horizontal(s);
            if (square(s.x - x) + square(s.z - z) > square(flatX - x) + square(flatZ - z)) {
                s.y += clip(s, 1, y + s.vy - s.y);
                dy = s.y - y;
            } else {
                s.x = flatX;
                s.y = flatY;
                s.z = flatZ;
            }
        }
        boolean hitX = Math.abs(s.x - x - s.vx) > EPS;
        boolean hitZ = Math.abs(s.z - z - s.vz) > EPS;
        s.blocked = !MathHelper.approximatelyEquals(s.x - x, s.vx)
                || !MathHelper.approximatelyEquals(s.z - z, s.vz);
        // 1.16.1 applies both collision responses from the original velocity.
        // Clipping Z (even a tiny nonzero component) restores X at a corner.
        if (hitZ || (s.vz != 0 && Math.abs(s.vz) < EPS)) s.vz = 0;
        else if (hitX) s.vx = 0;
        s.ground = dy != s.vy && s.vy < 0;
        if (dy != s.vy) s.vy = 0;
        if (s.ground) s.fall = 0;
        else if (dy < 0) s.fall -= dy;
        return s.fall <= 3;
    }

    private static double square(double v) {
        return v * v;
    }

    private void horizontal(State s) {
        boolean zFirst = Math.abs(s.vx) < Math.abs(s.vz);
        if (zFirst) s.z += clip(s, 2, s.vz);
        s.x += clip(s, 0, s.vx);
        if (!zFirst) s.z += clip(s, 2, s.vz);
    }

    // Clip one axis of the swept player box against cached block collision boxes.
    private double clip(State s, int axis, double delta) {
        if (Math.abs(delta) < EPS) return 0;
        for (int i = 0; i < count; i++) {
            Box b = obstacles[i];
            if (axis != 0 && (s.x + R <= b.minX + EPS || s.x - R >= b.maxX - EPS)) continue;
            if (axis != 1 && (s.y + s.height() <= b.minY + EPS || s.y >= b.maxY - EPS)) continue;
            if (axis != 2 && (s.z + R <= b.minZ + EPS || s.z - R >= b.maxZ - EPS)) continue;
            if (delta > 0) {
                double gap = axis == 0 ? b.minX - s.x - R : axis == 1 ? b.minY - s.y - s.height() : b.minZ - s.z - R;
                if (gap >= -EPS) delta = Math.min(delta, gap);
            } else {
                double gap = axis == 0 ? b.maxX - s.x + R : axis == 1 ? b.maxY - s.y : b.maxZ - s.z + R;
                if (gap <= EPS) delta = Math.max(delta, gap);
            }
        }
        return delta;
    }
}
