package dev.augur.check.impl.movement;

/**
 * Explains one tick of client movement as {@code mult * k * V + a}, where {@code V} is the
 * velocity the server sent, {@code a} is one of the accelerations vanilla's
 * {@code moveRelative} can add for some keyboard input, and {@code mult} covers the 0.6
 * sprint-attack slowdown. Vanilla applies the velocity by <em>replacing</em> deltaMovement, so on
 * the tick it is applied there is no carried momentum to model.
 *
 * <p>Two questions are answered without allocating:</p>
 * <ol>
 *   <li>{@link #fullResidual}: how close the movement comes to taking 100% of the velocity
 *       under the best input;</li>
 *   <li>{@link #bestScale}: the largest scale {@code k} that explains the movement within a
 *       residual tolerance. Taking the <em>largest</em> plausible k keeps the check
 *       conservative when several inputs explain the movement equally well.</li>
 * </ol>
 */
public final class KnockbackFit {
    /** Vanilla negligible-velocity cut-off (LivingEntity.aiStep). */
    public static final double NEGLIGIBLE = 0.003;
    /** Vanilla horizontal input scale (xxa/zza *= 0.98). */
    private static final double INPUT_SCALE = 0.98;
    private static final double SPRINT_JUMP_BOOST = 0.2;

    private static final double[] MULTIPLIERS_NO_ATTACK = {1.0};
    private static final double[] MULTIPLIERS_ATTACK = {1.0, 0.6, 0.36};

    /** Results of the last {@link #fit} call. */
    public double fullResidual;
    public double bestScale;
    public double bestScaleResidual;

    private final double[] speeds = new double[8];

    /**
     * @param moveX       observed horizontal movement this tick
     * @param velX        velocity sent by the server
     * @param yawA        candidate yaw (degrees) used for input; vanilla uses this tick's yaw
     * @param yawB        second candidate yaw (previous tick)
     * @param onGround    ground state at the start of the tick (previous packet's flag)
     * @param baseSpeed   movement-speed attribute without the sprint modifier
     * @param friction    friction of the block under the player (0.6 for most blocks)
     * @param attacked    the player attacked during this tick (sprint-hit slowdown possible)
     * @param fitTolerance max residual for a scaled fit to count
     */
    public void fit(double moveX, double moveZ, double velX, double velZ,
                    double yawA, double yawB, boolean onGround,
                    double baseSpeed, double friction, boolean attacked, double fitTolerance) {
        double vx = Math.abs(velX) < NEGLIGIBLE ? 0.0 : velX;
        double vz = Math.abs(velZ) < NEGLIGIBLE ? 0.0 : velZ;

        int speedCount = 0;
        if (onGround) {
            // Vanilla getFrictionInfluencedSpeed computes this in float arithmetic.
            float f = (float) friction;
            double frictionFactor = 0.21600002F / (f * f * f);
            double walk = baseSpeed * frictionFactor;
            double sprint = baseSpeed * 1.3 * frictionFactor;
            speeds[speedCount++] = walk;
            speeds[speedCount++] = sprint;
            speeds[speedCount++] = walk * 0.3;   // sneaking
            speeds[speedCount++] = walk * 0.2;   // using an item
            speeds[speedCount++] = sprint * 0.2;
        } else {
            speeds[speedCount++] = 0.02;
            speeds[speedCount++] = 0.025999999;
            speeds[speedCount++] = 0.02 * 0.3;
            speeds[speedCount++] = 0.02 * 0.2;
        }

        double[] multipliers = attacked ? MULTIPLIERS_ATTACK : MULTIPLIERS_NO_ATTACK;
        double bestFull = Double.MAX_VALUE;
        double bestK = Double.NaN;
        double bestKRes = Double.NaN;

        for (int yi = 0; yi < 2; yi++) {
            double yaw = Math.toRadians(yi == 0 ? yawA : yawB);
            double sin = Math.sin(yaw);
            double cos = Math.cos(yaw);
            for (int si = 0; si < speedCount; si++) {
                double speed = speeds[si];
                for (int forward = -1; forward <= 1; forward++) {
                    for (int strafe = -1; strafe <= 1; strafe++) {
                        double ix = strafe * INPUT_SCALE;
                        double iz = forward * INPUT_SCALE;
                        double lenSq = ix * ix + iz * iz;
                        double ax = 0.0;
                        double az = 0.0;
                        if (lenSq >= 1.0E-7) {
                            double scale = speed / (lenSq > 1.0 ? Math.sqrt(lenSq) : 1.0);
                            ix *= scale;
                            iz *= scale;
                            ax = ix * cos - iz * sin;
                            az = iz * cos + ix * sin;
                        }
                        int jumpVariants = onGround && forward == 1 ? 2 : 1;
                        for (int jump = 0; jump < jumpVariants; jump++) {
                            double jx = ax;
                            double jz = az;
                            if (jump == 1) {
                                jx += -sin * SPRINT_JUMP_BOOST;
                                jz += cos * SPRINT_JUMP_BOOST;
                            }
                            for (double mult : multipliers) {
                                double mvx = vx * mult;
                                double mvz = vz * mult;
                                double rx = moveX - jx;
                                double rz = moveZ - jz;
                                double full = Math.hypot(rx - mvx, rz - mvz);
                                if (full < bestFull) {
                                    bestFull = full;
                                }
                                double denom = mvx * mvx + mvz * mvz;
                                if (denom < 1.0E-9) {
                                    continue;
                                }
                                double k = (rx * mvx + rz * mvz) / denom;
                                if (k < 0.0 || k > 1.2) {
                                    continue;
                                }
                                double res = Math.hypot(rx - k * mvx, rz - k * mvz);
                                if (res <= fitTolerance && (Double.isNaN(bestK) || k > bestK)) {
                                    bestK = k;
                                    bestKRes = res;
                                }
                            }
                        }
                    }
                }
            }
        }
        this.fullResidual = bestFull;
        this.bestScale = bestK;
        this.bestScaleResidual = bestKRes;
    }
}
