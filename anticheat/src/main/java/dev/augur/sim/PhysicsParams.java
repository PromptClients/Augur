package dev.augur.sim;

import java.util.Arrays;

/**
 * Movement-relevant state the server controls (attributes, effects, abilities), as one immutable
 * version. A new version is created for every server change and becomes the client's state once
 * the client has processed the packet (see {@code ClientState}).
 */
public final class PhysicsParams {
    public static final PhysicsParams DEFAULT = new PhysicsParams();

    // movement_speed attribute without the sprint modifier
    double speedBase = 0.1;
    double[] speedAdd = new double[0];
    double[] speedMulBase = new double[0];
    double[] speedMulTotal = new double[0];
    /** The server's last attribute packet carried the sprint modifier. */
    boolean serverSprintModifier;

    double jumpStrength = 0.42;
    double gravity = 0.08;
    double stepHeight = 0.6;
    double scale = 1.0;
    double sneakingSpeed = 0.3;
    double movementEfficiency;
    /** water_movement_efficiency (Depth Strider), clamped to [0, 1] like the attribute. */
    double waterEfficiency;

    /** amplifier + 1, or 0 when the effect is absent. */
    int jumpBoost;
    int levitation;
    boolean slowFalling;
    boolean dolphinsGrace;
    boolean blindness;
    /** Weaving: cobwebs slow by 0.5/0.25/0.5 instead of 0.25/0.05/0.25. */
    boolean weaving;

    boolean mayFly;
    boolean flying;
    int gameMode;

    private PhysicsParams() {
    }

    public PhysicsParams copy() {
        PhysicsParams p = new PhysicsParams();
        p.speedBase = speedBase;
        p.speedAdd = speedAdd;
        p.speedMulBase = speedMulBase;
        p.speedMulTotal = speedMulTotal;
        p.serverSprintModifier = serverSprintModifier;
        p.jumpStrength = jumpStrength;
        p.gravity = gravity;
        p.stepHeight = stepHeight;
        p.scale = scale;
        p.sneakingSpeed = sneakingSpeed;
        p.movementEfficiency = movementEfficiency;
        p.waterEfficiency = waterEfficiency;
        p.jumpBoost = jumpBoost;
        p.levitation = levitation;
        p.slowFalling = slowFalling;
        p.dolphinsGrace = dolphinsGrace;
        p.blindness = blindness;
        p.weaving = weaving;
        p.mayFly = mayFly;
        p.flying = flying;
        p.gameMode = gameMode;
        return p;
    }

    /** {@code (float) AttributeInstance.getValue()} for movement_speed, with or without the sprint modifier. */
    public float movementSpeed(boolean sprintModifier) {
        return movementSpeed(sprintModifier, 0.0);
    }

    /**
     * {@code (float) AttributeInstance.getValue()} for movement_speed with the powder-snow freezing
     * modifier {@code frostAdd} (an ADD_VALUE amount; the packets' own one is never stored).
     */
    public float movementSpeed(boolean sprintModifier, double frostAdd) {
        double d = speedBase;
        for (double a : speedAdd) {
            d += a;
        }
        d += frostAdd;
        double e = d;
        for (double a : speedMulBase) {
            e += d * a;
        }
        for (double a : speedMulTotal) {
            e *= 1.0 + a;
        }
        if (sprintModifier) {
            e *= 1.0 + 0.3;
        }
        return (float) Mth2.clamp(e, 0.0, 1024.0);
    }

    /** Jump boost contribution to jump power, in float like {@code getJumpBoostPower}. */
    public float jumpBoostPower() {
        return jumpBoost > 0 ? 0.1F * ((float) (jumpBoost - 1) + 1.0F) : 0.0F;
    }

    // ---- setters (used on copies only) ----

    public PhysicsParams withSpeed(double base, double[] add, double[] mulBase, double[] mulTotal, boolean sprintMod) {
        PhysicsParams p = copy();
        p.speedBase = base;
        p.speedAdd = add;
        p.speedMulBase = mulBase;
        p.speedMulTotal = mulTotal;
        p.serverSprintModifier = sprintMod;
        return p;
    }

    public PhysicsParams withAttribute(String key, double value) {
        PhysicsParams p = copy();
        switch (key) {
            case "jump_strength" -> p.jumpStrength = value;
            case "gravity" -> p.gravity = value;
            case "step_height" -> p.stepHeight = value;
            case "scale" -> p.scale = value;
            case "sneaking_speed" -> p.sneakingSpeed = value;
            case "movement_efficiency" -> p.movementEfficiency = value;
            case "water_movement_efficiency" -> p.waterEfficiency = Math.max(0.0, Math.min(1.0, value));
            default -> {
                return this;
            }
        }
        return p;
    }

    public PhysicsParams withEffect(String effect, int amplifierPlusOne) {
        PhysicsParams p = copy();
        switch (effect) {
            case "jump_boost" -> p.jumpBoost = amplifierPlusOne;
            case "levitation" -> p.levitation = amplifierPlusOne;
            case "slow_falling" -> p.slowFalling = amplifierPlusOne > 0;
            case "dolphins_grace" -> p.dolphinsGrace = amplifierPlusOne > 0;
            case "blindness" -> p.blindness = amplifierPlusOne > 0;
            case "weaving" -> p.weaving = amplifierPlusOne > 0;
            default -> {
                return this;
            }
        }
        return p;
    }

    public PhysicsParams withAbilities(boolean mayFly, boolean flying) {
        PhysicsParams p = copy();
        p.mayFly = mayFly;
        p.flying = flying;
        return p;
    }

    public PhysicsParams withGameMode(int mode) {
        PhysicsParams p = copy();
        p.gameMode = mode;
        return p;
    }

    public PhysicsParams clearEffects() {
        PhysicsParams p = copy();
        p.jumpBoost = 0;
        p.levitation = 0;
        p.slowFalling = false;
        p.dolphinsGrace = false;
        p.blindness = false;
        p.weaving = false;
        return p;
    }

    // ---- read access for checks ----

    public double jumpStrength() {
        return jumpStrength;
    }

    public double gravity() {
        return gravity;
    }

    public double stepHeight() {
        return stepHeight;
    }

    public double scale() {
        return scale;
    }

    public int jumpBoost() {
        return jumpBoost;
    }

    public int levitation() {
        return levitation;
    }

    public boolean slowFalling() {
        return slowFalling;
    }

    public double waterEfficiency() {
        return waterEfficiency;
    }

    public boolean dolphinsGrace() {
        return dolphinsGrace;
    }

    public boolean blindness() {
        return blindness;
    }

    public boolean weaving() {
        return weaving;
    }

    public boolean mayFly() {
        return mayFly;
    }

    public boolean flying() {
        return flying;
    }

    public int gameMode() {
        return gameMode;
    }

    public boolean serverSprintModifier() {
        return serverSprintModifier;
    }

    /** Same physics for the movement engine (ignores abilities/game mode). */
    public boolean samePhysics(PhysicsParams o) {
        return speedBase == o.speedBase && Arrays.equals(speedAdd, o.speedAdd)
                && Arrays.equals(speedMulBase, o.speedMulBase) && Arrays.equals(speedMulTotal, o.speedMulTotal)
                && jumpStrength == o.jumpStrength && gravity == o.gravity && stepHeight == o.stepHeight
                && scale == o.scale && sneakingSpeed == o.sneakingSpeed && jumpBoost == o.jumpBoost
                && levitation == o.levitation && slowFalling == o.slowFalling && weaving == o.weaving
                && dolphinsGrace == o.dolphinsGrace && waterEfficiency == o.waterEfficiency;
    }

    /** Small local clamp to avoid a dependency cycle with util. */
    private static final class Mth2 {
        static double clamp(double v, double min, double max) {
            return v < min ? min : Math.min(v, max);
        }
    }
}
