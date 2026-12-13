package speedrunner;

import net.minecraft.util.math.MathHelper;

public final class CameraTurn {
    private static final double DURATION = 0.250;
    private static final double ACCELERATION = 16000; // degrees per second squared

    private boolean active;
    private long startedAt;
    private float startYaw, startPitch, targetYaw, targetPitch;
    private float yawDelta, pitchDelta;
    private double distance, speed, rampTime;

    void aim(float fromYaw, float fromPitch, float yaw, float pitch, long now) {
        if (matches(fromYaw, fromPitch)) {
            if (matches(yaw, pitch)) return;
            double progress = progress(now);
            fromYaw = yaw(progress);
            fromPitch = pitch(progress);
        }

        startYaw = fromYaw;
        startPitch = fromPitch;
        targetYaw = yaw;
        targetPitch = pitch;
        yawDelta = MathHelper.wrapDegrees(yaw - fromYaw);
        pitchDelta = pitch - fromPitch;
        distance = Math.hypot(yawDelta, pitchDelta);
        active = distance > 0;
        startedAt = now;

        // The area under the speed trapezoid is speed * (DURATION - speed / ACCELERATION).
        speed = 2 * distance / (DURATION + Math.sqrt(DURATION * DURATION - 4 * distance / ACCELERATION));
        rampTime = speed / ACCELERATION;
    }

    boolean matches(float yaw, float pitch) {
        return active && yaw == targetYaw && pitch == targetPitch;
    }

    void reset() {
        active = false;
    }

    public double progress(long now) {
        double elapsed = (now - startedAt) * 1e-9;
        if (elapsed <= 0) return 0;
        if (elapsed >= DURATION) return 1;
        if (elapsed < rampTime) return 0.5 * ACCELERATION * elapsed * elapsed / distance;
        double remaining = DURATION - elapsed;
        if (remaining < rampTime) return 1 - 0.5 * ACCELERATION * remaining * remaining / distance;
        return speed * (elapsed - 0.5 * rampTime) / distance;
    }

    public float yaw(double progress) {
        return progress == 1 ? targetYaw : (float) (startYaw + yawDelta * progress);
    }

    public float pitch(double progress) {
        return progress == 1 ? targetPitch : (float) (startPitch + pitchDelta * progress);
    }
}
