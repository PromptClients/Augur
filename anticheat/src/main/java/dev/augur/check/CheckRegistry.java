package dev.augur.check;

import dev.augur.check.impl.aim.AimLinear;
import dev.augur.check.impl.aim.AimSensitivity;
import dev.augur.check.impl.aim.AimSmooth;
import dev.augur.check.impl.aim.AimSnap;
import dev.augur.check.impl.combat.AttackGeometry;
import dev.augur.check.impl.combat.AttributeSwap;
import dev.augur.check.impl.combat.AutoBlock;
import dev.augur.check.impl.combat.AutoClicker;
import dev.augur.check.impl.combat.Reach;
import dev.augur.check.impl.combat.TriggerBot;
import dev.augur.check.impl.combat.UseRotation;
import dev.augur.check.impl.inventory.AutoFish;
import dev.augur.check.impl.inventory.Inventory;
import dev.augur.check.impl.movement.BoatFly;
import dev.augur.check.impl.movement.GroundSpoof;
import dev.augur.check.impl.movement.JumpReset;
import dev.augur.check.impl.movement.RelaxedMovement;
import dev.augur.check.impl.movement.Simulation;
import dev.augur.check.impl.movement.Timer;
import dev.augur.check.impl.movement.TimerBalance;
import dev.augur.check.impl.movement.Velocity;
import dev.augur.check.impl.packet.BadPackets;
import dev.augur.check.impl.packet.EntityVisibility;
import dev.augur.check.impl.packet.PacketOrder;
import dev.augur.check.impl.packet.SprintOrder;
import dev.augur.check.impl.packet.WithheldTransactions;
import dev.augur.check.impl.world.BlockInteract;
import dev.augur.check.impl.world.DigSequence;
import dev.augur.check.impl.world.FastBreak;
import dev.augur.check.impl.world.FastInteract;
import dev.augur.check.impl.world.PlaceMulti;
import dev.augur.config.AugurConfig;
import dev.augur.data.PlayerData;

/** Builds the per-player check set. Order matters only where checks share state (sensitivity first). */
public final class CheckRegistry {
    private CheckRegistry() {
    }

    public static Check[] create(PlayerData data, AugurConfig config) {
        return new Check[] {
            // aim & combat statistics
            new AimSensitivity(data, config.check("aim-sensitivity")),
            new AimSnap(data, config.check("aim-snap")),
            new AimSmooth(data, config.check("aim-smooth")),
            new dev.augur.check.impl.aim.AimReaction(data, config.check("aim-reaction")),
            new AimLinear(data, config.check("aim-linear")),
            new Reach(data, config.check("reach")),
            new AutoClicker(data, config.check("autoclicker")),
            new AttackGeometry.Hitbox(data, config.check("hitbox")),
            new AttackGeometry.WallHit(data, config.check("wallhit")),
            new AttackGeometry.Backtrack(data, config.check("backtrack")),
            new TriggerBot(data, config.check("triggerbot")),
            new AttackGeometry.AutoCrystal(data, config.check("autocrystal")),
            new AttackGeometry.AutoCrystalExact(data, config.check("autocrystal-exact")),
            new AttributeSwap(data, config.check("attribute-swap")),
            AttributeSwap.macro(data, config.check("hotbar-macro")),
            UseRotation.mismatch(data, config.check("use-rotation")),
            UseRotation.snap(data, config.check("use-rotation")),
            new AutoBlock.Release(data, config.check("autoblock")),
            new AutoBlock.Shield(data, config.check("autoblock")),
            // movement (prediction engine)
            new Simulation(data, config.check("simulation")),
            new dev.augur.check.impl.movement.Drift(data, config.check("drift")),
            new dev.augur.check.impl.movement.MoveFix(data, config.check("movefix")),
            GroundSpoof.noFall(data, config.check("groundspoof")),
            GroundSpoof.noGround(data, config.check("groundspoof")),
            RelaxedMovement.keepSprint(data, config.check("keepsprint")),
            RelaxedMovement.noSlow(data, config.check("noslow")),
            RelaxedMovement.omniSprint(data, config.check("omnisprint")),
            RelaxedMovement.airJump(data, config.check("airjump")),
            RelaxedMovement.noWeb(data, config.check("noweb")),
            new Velocity(data, config.check("velocity")),
            new JumpReset(data, config.check("jump-reset")),
            new Timer(data, config.check("timer")),
            new TimerBalance(data, config.check("timer-balance")),
            new dev.augur.check.impl.movement.TimerDrift(data, config.check("timer-drift")),
            new BoatFly(data, config.check("boatfly")),
            new dev.augur.check.impl.movement.RiddenMob.Speed(data, config.check("vehicle-speed")),
            new dev.augur.check.impl.movement.RiddenMob.Fly(data, config.check("vehicle-fly")),
            // packet integrity
            new BadPackets.Pitch(data, config.check("badpackets")),
            new BadPackets.Position(data, config.check("badpackets")),
            new BadPackets.DuplicateRotation(data, config.check("badpackets")),
            new BadPackets.Slot(data, config.check("badpackets")),
            new BadPackets.DuplicateAction(data, config.check("badpackets")),
            new BadPackets.Abilities(data, config.check("badpackets")),
            new BadPackets.Transaction(data, config.check("badpackets")),
            new BadPackets.Teleport(data, config.check("badpackets")),
            new BadPackets.SelfHit(data, config.check("badpackets")),
            new BadPackets.Flood(data, config.check("badpackets")),
            new BadPackets.UseWhileUsing(data, config.check("badpackets")),
            new BadPackets.SlotBurst(data, config.check("badpackets")),
            new BadPackets.FallFlying(data, config.check("badpackets")),
            new BadPackets.Action(data, config.check("badpackets")),
            new BadPackets.Steer(data, config.check("badpackets")),
            new EntityVisibility(data, config.check("badpackets")),
            new WithheldTransactions(data, config.check("disabler")),
            new SprintOrder(data, config.check("sprint-reset")),
            new dev.augur.check.impl.packet.ActionOrder(data, config.check("action-order")),
            new PacketOrder.Post(data, config.check("packet-order")),
            new PacketOrder.MultiAura(data, config.check("multiaura")),
            new PacketOrder.NoSwing(data, config.check("noswing")),
            // world interaction
            new BlockInteract.PlaceFace(data, config.check("place")),
            new BlockInteract.PlaceReach(data, config.check("place")),
            new BlockInteract.PlaceRay(data, config.check("place")),
            new BlockInteract.PlaceAir(data, config.check("place")),
            new BlockInteract.PlaceExact(data, config.check("place-exact")),
            new BlockInteract.DigGeometry(data, config.check("dig")),
            new PlaceMulti(data, config.check("place-multi")),
            FastInteract.place(data, config.check("fastplace")),
            FastInteract.use(data, config.check("fastuse")),
            new FastBreak(data, config.check("fastbreak")),
            new DigSequence(data, config.check("dig-sequence")),
            // inventory automation
            new Inventory.Rotate(data, config.check("inventory")),
            new Inventory.Move(data, config.check("inventory")),
            new Inventory.Action(data, config.check("inventory")),
            new Inventory.Instant(data, config.check("inventory")),
            new Inventory.ClickSpeed(data, config.check("inventory")),
            new Inventory.AutoTotem(data, config.check("autototem")),
            new Inventory.Unseen(data, config.check("inventory")),
            new Inventory.StealReaction(data, config.check("cheststealer")),
            new Inventory.StealBurst(data, config.check("cheststealer")),
            new Inventory.Fitts(data, config.check("inventory-fitts")),
            new AutoFish(data, config.check("autofish")),
            // randomized probes (dev.augur.probe)
            new dev.augur.check.impl.probe.ProbeAim(data, config.check("probe-aim")),
            new dev.augur.check.impl.probe.ProbeOre(data, config.check("probe-ore")),
            new dev.augur.check.impl.probe.ProbeTotem(data, config.check("probe-totem")),
            new dev.augur.check.impl.probe.ProbeDecoy(data, config.check("probe-decoy")),
            new dev.augur.check.impl.probe.ProbeLag(data, config.check("probe-lag")),
            new dev.augur.check.impl.probe.ProbeGhost(data, config.check("probe-ghost")),
        };
    }
}
