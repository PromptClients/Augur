package dev.augur.driver;

import dev.augur.driver.mixin.KeyBindingAccessor;
import dev.augur.driver.mixin.MouseAccessor;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.DeathScreen;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.GameOptions;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.common.CommonPongC2SPacket;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.TeleportConfirmC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.network.packet.s2c.common.CommonPingS2CPacket;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerActionResponseS2CPacket;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
import net.minecraft.text.Text;

/**
 * Drives a vanilla client the way a person at a keyboard and mouse would: key states before the
 * tick reads them, clicks as {@code timesPressed} increments, mouse movement as whole sensor counts
 * scaled by the real sensitivity option. It sends no packets itself (chat commands excepted, which
 * go through the normal chat path), so everything the server sees is vanilla client behaviour.
 *
 * <p>Modes ({@code -Daugur.driver.mode}):</p>
 * <ul>
 *   <li>{@code replay}: recorded human input (VPT per-tick CSV from extract_vpt.py, property
 *       {@code augur.driver.replay}): keys, raw mouse counts, clicks and hotbar of a real player.</li>
 *   <li>{@code fight}: a human-like duel against the nearest player (delayed visual feedback aim,
 *       recorded-player click timing).</li>
 *   <li>{@code approach}: only walks to the nearest player and keeps distance; aim and clicks are
 *       left to whatever else runs in the client (used when testing third-party clients).</li>
 *   <li>{@code wander}: random walking, sprinting, jumping, strafing and turning.</li>
 *   <li>{@code ride}: the same keys while riding a mount (no sneaking, which dismounts): jumps held
 *       for 2-14 ticks charge a horse's jump bar, right clicks boost a pig or strider on a stick.</li>
 *   <li>{@code crystal}: end crystal PvP on an obsidian floor the way a person plays it: aim the
 *       mouse at a spot on an obsidian block next to the opponent, right click (vanilla places the
 *       crystal with the real cursor), wait for the crystal, react, aim at it and left click; spare
 *       left clicks at air in between. After a totem pop it opens the inventory screen, waits for the
 *       cursor to travel and swaps a totem into the offhand (F on the hovered slot), then closes.</li>
 *   <li>{@code mace}: a mace duel (0.9.0). Hotbar 1 sword, 2 axe, 3 mace, 4 wind charges. It
 *       fights like {@code fight}; while falling (the runner drops it above the opponent) it presses
 *       the mace key a few ticks after the fall starts and smashes, and goes back to the sword a few
 *       ticks after landing; on the ground it sometimes presses the mace key in the tick of a click
 *       (a manual attribute swap) and goes back 1 tick later 13% of the time, else 2-6 ticks later
 *       (recorded players' timing). Every 8-15 s it does a wind-charge jump: turns the mouse down
 *       over several ticks, presses 4, jumps and right-clicks, turns back up.</li>
 *   <li>{@code idle}: nothing.</li>
 * </ul>
 *
 * <p>Refuses to drive anything unless the connection is to a loopback address.</p>
 */
public final class Driver {
    private static final Driver INSTANCE = new Driver();

    public static Driver get() {
        return INSTANCE;
    }

    private final String mode = System.getProperty("augur.driver.mode", "idle");
    private final Random rng = new Random(Long.getLong("augur.driver.seed", 1L));
    private final List<String> chat = new ArrayList<>();
    private final int chatDelay = Integer.getInteger("augur.driver.chatDelayTicks", 60);
    private final String targetName = System.getProperty("augur.driver.target", "");
    private final int replayStart = Integer.getInteger("augur.driver.replayStart", 0);
    /** Distance the fight/approach modes hold to the target (blocks, centre to centre). */
    private final double spacing = Double.parseDouble(System.getProperty("augur.driver.spacing", "2.4"));

    private final BufferedWriter trace = openTrace(System.getProperty("augur.driver.trace", ""));
    private boolean checkedAddress;
    private boolean disabled;
    private long ticksInWorld;
    private int chatSent;
    private double pendingDx;
    private double pendingDy;

    // replay
    private List<String[]> replay;
    private int replayRow;

    // fight / approach / wander
    private final ArrayDeque<double[]> targetHistory = new ArrayDeque<>();
    private final int reactionTicks;
    private final double aimGain;
    private final double aimOffsetY;
    private int strafe;
    private int strafeTicks;
    private final HumanClicks clicks;
    private double residualX;
    private double residualY;
    private int wanderTicks;
    private boolean[] wanderKeys = new boolean[7];
    private double wanderTurn;

    /**
     * JVM arguments pass through the Windows code page, so the runner sends non-ASCII text (module
     * names in Chinese, 0.15.0) as %uXXXX escapes.
     */
    static String decodeUnicode(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '%' && i + 5 < s.length() && s.charAt(i + 1) == 'u') {
                try {
                    b.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                    i += 5;
                    continue;
                } catch (NumberFormatException | IndexOutOfBoundsException e) {
                    // not an escape
                }
            }
            b.append(ch);
        }
        return b.toString();
    }

    private Driver() {
        // The launcher splits JVM arguments on spaces, so the runner encodes them as '~'.
        String c = decodeUnicode(System.getProperty("augur.driver.chat", "").replace('~', ' ').replace("%27", "'")
                .replace("%22", "\""));
        for (String s : c.split(";")) {
            if (!s.isBlank()) {
                chat.add(s.trim());
            }
        }
        reactionTicks = 3 + rng.nextInt(3);            // 150-250 ms visuomotor delay
        aimGain = 0.28 + rng.nextDouble() * 0.17;       // fraction of the error corrected per tick
        aimOffsetY = 0.7 + rng.nextDouble() * 0.6;      // where on the body this player aims
        clicks = new HumanClicks(rng);
        if (mode.equals("replay")) {
            replay = readReplay(System.getProperty("augur.driver.replay", ""));
            replayRow = replayStart;
        }
    }

    public String mode() {
        return mode;
    }

    private static BufferedWriter openTrace(String path) {
        if (path.isEmpty()) {
            return null;
        }
        try {
            return Files.newBufferedWriter(Path.of(path), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.out.println("[augur-driver] cannot open trace " + path + ": " + e);
            return null;
        }
    }

    private final long traceStart = System.nanoTime();

    private synchronized void trace(String line) {
        if (trace == null) {
            return;
        }
        try {
            trace.write(String.format(Locale.ROOT, "%.1f ", (System.nanoTime() - traceStart) / 1.0E6));
            trace.write(line);
            trace.newLine();
            if (ticksInWorld % 20 == 0) {
                trace.flush();
            }
        } catch (IOException ignored) {
            // tracing is best effort
        }
    }

    public void traceOutgoing(Packet<?> packet) {
        if (trace == null) {
            return;
        }
        if (packet instanceof PlayerMoveC2SPacket m) {
            trace(String.format(Locale.ROOT, "OUT Move pos=%b look=%b %.6f %.6f %.6f yaw=%s pitch=%s ground=%b",
                    m.changesPosition(), m.changesLook(), m.getX(0), m.getY(0), m.getZ(0),
                    Float.toString(m.getYaw(0f)), Float.toString(m.getPitch(0f)), m.isOnGround()));
        } else if (packet instanceof PlayerActionC2SPacket a) {
            trace("OUT Action " + a.getAction() + " " + a.getPos().toShortString() + " " + a.getDirection()
                    + " seq=" + a.getSequence());
        } else if (packet instanceof PlayerInteractBlockC2SPacket b) {
            BlockHitResult h = b.getBlockHitResult();
            trace(String.format(Locale.ROOT, "OUT UseOn %s %s %s hit=%.5f,%.5f,%.5f inside=%b seq=%d", b.getHand(),
                    h.getBlockPos().toShortString(), h.getSide(), h.getPos().x, h.getPos().y, h.getPos().z,
                    h.isInsideBlock(), b.getSequence()));
        } else if (packet instanceof PlayerInteractItemC2SPacket u) {
            trace("OUT Use " + u.getHand() + " seq=" + u.getSequence() + " yaw=" + u.getYaw() + " pitch=" + u.getPitch());
        } else if (packet instanceof PlayerInteractEntityC2SPacket) {
            trace("OUT InteractEntity");
        } else if (packet instanceof ClientCommandC2SPacket cc) {
            trace("OUT Command " + cc.getMode());
        } else if (packet instanceof HandSwingC2SPacket sw) {
            trace("OUT Swing " + sw.getHand());
        } else if (packet instanceof UpdateSelectedSlotC2SPacket sl) {
            trace("OUT Slot " + sl.getSelectedSlot());
        } else if (packet instanceof CommonPongC2SPacket pong) {
            trace("OUT Pong " + pong.getParameter());
        } else if (packet instanceof TeleportConfirmC2SPacket tc) {
            trace("OUT TeleportConfirm " + tc.getTeleportId());
        } else {
            trace("OUT " + Compat.packetName(packet));
        }
    }

    public void traceIncoming(String kind, Object packet) {
        // Handlers run once on the network thread (which hands them over) and again on the main
        // thread; only the main-thread call is when the client actually applies the packet.
        if (trace == null || !MinecraftClient.getInstance().isOnThread()) {
            return;
        }
        if (packet instanceof PlayerPositionLookS2CPacket p) {
            trace("IN " + kind + " " + Compat.describeTeleport(p));
        } else if (packet instanceof CommonPingS2CPacket ping) {
            trace("IN Ping " + ping.getParameter());
        } else if (packet instanceof BlockUpdateS2CPacket bu) {
            trace("IN Block " + bu.getPos().toShortString() + " " + bu.getState());
        } else if (packet instanceof PlayerActionResponseS2CPacket ack) {
            trace("IN Ack seq=" + ack.sequence());
        } else if (packet instanceof EntityVelocityUpdateS2CPacket v) {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.player != null && v.getEntityId() == mc.player.getId()) {
                trace(String.format(Locale.ROOT, "IN %s %.4f %.4f %.4f", kind, v.getVelocityX(), v.getVelocityY(),
                        v.getVelocityZ()));
            }
        }
    }

    public void log(String msg) {
        System.out.println("[augur-driver] " + msg);
        System.out.flush();
    }

    private static List<String[]> readReplay(String path) {
        List<String[]> rows = new ArrayList<>();
        if (path.isEmpty()) {
            return rows;
        }
        try (BufferedReader r = Files.newBufferedReader(Path.of(path), StandardCharsets.UTF_8)) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] c = line.split(",", -1);
                if (c.length >= 21) {
                    rows.add(c);
                }
            }
        } catch (IOException e) {
            System.out.println("[augur-driver] cannot read replay " + path + ": " + e);
        }
        return rows;
    }

    // ------------------------------------------------------------------------------------------

    public void tickStart(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        if (disabled || player == null || mc.world == null || mc.getNetworkHandler() == null) {
            ticksInWorld = 0;
            return;
        }
        if (!checkedAddress) {
            checkedAddress = true;
            SocketAddress a = mc.getNetworkHandler().getConnection().getAddress();
            boolean loopback = a instanceof InetSocketAddress isa && isa.getAddress() != null
                    && isa.getAddress().isLoopbackAddress();
            if (!loopback) {
                disabled = true;
                log("refusing to drive: server " + a + " is not a loopback address");
                mc.getNetworkHandler().getConnection().disconnect(Text.literal("Augur driver: localhost only"));
                return;
            }
            log("joined " + a + " as " + player.getName().getString());
        }
        ticksInWorld++;
        if (mc.currentScreen instanceof DeathScreen) {
            player.requestRespawn();
            mc.setScreen(null);
            return;
        }
        if (refillTick(mc, player)) {
            return;
        }
        if (mc.currentScreen != null) {
            releaseAll(mc.options);
            if ("loot".equals(mode) && ticksInWorld >= 40) {
                lootScreenTick(mc, player);
            }
            return;
        }
        if (chatSent < chat.size() && ticksInWorld >= chatDelay + 10L * chatSent) {
            String msg = chat.get(chatSent++);
            // Through a real chat screen, as typing would: client mods read commands there. Enter in a
            // chat screen sends with addToHistory=true, and some mods (Aoba) hook just after the
            // history call, so the driver does the same.
            ChatScreen screen = new ChatScreen("");
            mc.setScreen(screen);
            screen.sendMessage(msg, true);
            if (mc.currentScreen == screen) {
                mc.setScreen(null);
            }
            log("chat " + msg);
        }
        if (trace != null) {
            var v = player.getVelocity();
            trace(String.format(Locale.ROOT, "TICK %d %.6f %.6f %.6f v=%.6f %.6f %.6f yaw=%s pitch=%s ground=%b "
                    + "sprint=%b sneak=%b pose=%s keys=%s", ticksInWorld, player.getX(), player.getY(), player.getZ(),
                    v.x, v.y, v.z, Float.toString(player.getYaw()), Float.toString(player.getPitch()),
                    player.isOnGround(), player.isSprinting(), player.isSneaking(), player.getPose(),
                    keyString(mc.options)));
        }
        if (ticksInWorld % 100 == 0) {
            log(String.format(Locale.ROOT, "t=%d pos=%.2f,%.2f,%.2f rot=%.1f,%.1f", ticksInWorld, player.getX(),
                    player.getY(), player.getZ(), player.getYaw(), player.getPitch()));
        }
        if (ticksInWorld < 40) {
            return; // let the world settle after joining
        }
        switch (mode) {
            case "replay" -> replayTick(mc, player);
            case "fight" -> fightTick(mc, player, true, true);
            case "approach" -> fightTick(mc, player, false, false);
            case "clickonly" -> fightTick(mc, player, false, true);
            case "aimonly" -> fightTick(mc, player, true, false);
            case "wander" -> wanderTick(mc, player);
            case "eatwalk" -> eatWalkTick(mc, player);
            case "elybounce" -> elyBounceTick(mc, player);
            case "stopgo" -> stopGoTick(mc, player);
            case "swim" -> swimTick(mc, player);
            case "ride" -> rideTick(mc, player);
            case "crystal" -> crystalTick(mc, player);
            case "mace" -> maceTick(mc, player);
            case "riptide" -> riptideTick(mc, player);
            case "loot" -> lootTick(mc, player);
            default -> { }
        }
    }

    // ---- loot mode (0.13.0) ----------------------------------------------------------------------

    /**
     * Real players' inventory moves (human-data/fitts_vpt.py: GUI pixels travelled and milliseconds
     * taken), sorted by distance; each of the driver's moves between slots takes the time of a real
     * move of about the same length. Empty: a Fitts model with the same data's fit.
     */
    private final double[][] fittsMoves = readFitts(System.getProperty("augur.driver.fitts", ""));
    /** With a stealer mod loaded the driver opens chests and leaves the clicking to the mod. */
    private final boolean lootHands = Boolean.parseBoolean(System.getProperty("augur.driver.lootHands", "true"));
    private net.minecraft.util.math.BlockPos lootChest;
    private int lootCooldown = 20;
    private int lootAimTicks;
    private long lootOpenedAt;
    private long lootNextAt;
    private long lootCloseAt;
    private int lootClicks;
    private final List<Integer> lootPlan = new ArrayList<>();

    private static double[][] readFitts(String path) {
        if (path.isEmpty()) {
            return new double[0][];
        }
        List<double[]> out = new ArrayList<>();
        try {
            String text = Files.readString(Path.of(path), StandardCharsets.UTF_8);
            var m = java.util.regex.Pattern.compile("\\[([0-9.]+),\\s*([0-9.]+),\\s*[0-9]+\\]").matcher(text);
            while (m.find()) {
                double ms = Double.parseDouble(m.group(2));
                if (ms <= 1500) {
                    out.add(new double[] {Double.parseDouble(m.group(1)), ms});
                }
            }
        } catch (IOException | RuntimeException e) {
            System.out.println("[augur-driver] cannot read Fitts moves " + path + ": " + e);
        }
        out.sort((a, b) -> Double.compare(a[0], b[0]));
        return out.toArray(new double[0][]);
    }

    private static double[] chestSlotCentre(int slot) {
        return new double[] {8 + slot % 9 * 18 + 8, 18 + slot / 9 * 18 + 8};
    }

    private static double dist(double[] a, double[] b) {
        return Math.hypot(a[0] - b[0], a[1] - b[1]);
    }

    private long moveMillis(double d) {
        if (fittsMoves.length > 0) {
            int lo = 0;
            int hi = fittsMoves.length;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (fittsMoves[mid][0] < d) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            double tol = Math.max(6.0, d * 0.15);
            int a = lo;
            int b = lo;
            while (a > 0 && d - fittsMoves[a - 1][0] <= tol) {
                a--;
            }
            while (b < fittsMoves.length && fittsMoves[b][0] - d <= tol) {
                b++;
            }
            int i = b > a ? a + rng.nextInt(b - a) : Math.min(fittsMoves.length - 1, lo);
            return (long) fittsMoves[i][1];
        }
        return (long) ((300 + 168 * Math.log(d / 16.0 + 1) / Math.log(2)) * Math.exp(0.4 * rng.nextGaussian()));
    }

    /** Walk to the nearest chest, look at its lid and open it; wait a little between visits. */
    private void lootTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        if (lootCooldown > 0) {
            lootCooldown--;
            releaseAll(o);
            moveMouse(rng.nextGaussian() * 0.5, rng.nextGaussian() * 0.4, 0.2);
            return;
        }
        if (lootChest == null || !mc.world.getBlockState(lootChest).isOf(net.minecraft.block.Blocks.CHEST)) {
            lootChest = null;
            var base = self.getBlockPos();
            double best = Double.MAX_VALUE;
            for (var p : net.minecraft.util.math.BlockPos.iterate(base.add(-8, -2, -8), base.add(8, 2, 8))) {
                if (mc.world.getBlockState(p).isOf(net.minecraft.block.Blocks.CHEST)) {
                    double d = p.getSquaredDistance(self.getPos());
                    if (d < best) {
                        best = d;
                        lootChest = p.toImmutable();
                    }
                }
            }
            if (lootChest == null) {
                wanderTick(mc, self);
                return;
            }
        }
        double cx = lootChest.getX() + 0.5;
        double cz = lootChest.getZ() + 0.5;
        double d = Math.hypot(cx - self.getX(), cz - self.getZ());
        aimAt(self, cx, lootChest.getY() + 0.85, cz, 0.3);
        o.forwardKey.setPressed(d > 2.2);
        o.sprintKey.setPressed(false);
        o.jumpKey.setPressed(false);
        if (d > 3.5) {
            return;
        }
        lootAimTicks++;
        if (mc.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(lootChest) && lootAimTicks > 3) {
            click(o.useKey, 1);
            lootAimTicks = 0;
            lootCooldown = 10; // waiting for the screen
        } else if (lootAimTicks > 60) {
            lootAimTicks = 0;
            lootChest = null;
        }
    }

    /** In the chest screen: take every item at a real hand's pace (or let a stealer mod do it), then close. */
    private void lootScreenTick(MinecraftClient mc, ClientPlayerEntity self) {
        if (!(mc.currentScreen instanceof net.minecraft.client.gui.screen.ingame.GenericContainerScreen screen)) {
            return;
        }
        var handler = screen.getScreenHandler();
        long now = System.currentTimeMillis();
        int rows = handler.getRows();
        if (lootOpenedAt == 0L) {
            lootOpenedAt = now;
            lootPlan.clear();
            List<Integer> filled = new ArrayList<>();
            for (int i = 0; i < rows * 9; i++) {
                if (!handler.getSlot(i).getStack().isEmpty()) {
                    filled.add(i);
                }
            }
            // A hand sweeps the chest: the nearest remaining item next, sometimes the second nearest.
            if (!filled.isEmpty()) {
                int cur = filled.remove(rng.nextInt(filled.size()));
                lootPlan.add(cur);
                while (!filled.isEmpty()) {
                    final int from = cur;
                    filled.sort((a, b) -> Double.compare(dist(chestSlotCentre(from), chestSlotCentre(a)),
                            dist(chestSlotCentre(from), chestSlotCentre(b))));
                    cur = filled.remove(filled.size() > 1 && rng.nextDouble() < 0.3 ? 1 : 0);
                    lootPlan.add(cur);
                }
            }
            lootNextAt = now + 250 + rng.nextInt(300);
            lootCloseAt = 0L;
        }
        boolean emptyNow = true;
        for (int i = 0; i < rows * 9; i++) {
            if (!handler.getSlot(i).getStack().isEmpty()) {
                emptyNow = false;
                break;
            }
        }
        if (lootHands && !lootPlan.isEmpty() && now >= lootNextAt) {
            int slot = lootPlan.remove(0);
            mc.interactionManager.clickSlot(handler.syncId, slot, 0, net.minecraft.screen.slot.SlotActionType.QUICK_MOVE, self);
            lootClicks++;
            if (!lootPlan.isEmpty()) {
                lootNextAt = now + moveMillis(dist(chestSlotCentre(slot), chestSlotCentre(lootPlan.get(0))));
            }
        }
        boolean done = lootHands ? lootPlan.isEmpty() : emptyNow;
        if (done && lootCloseAt == 0L) {
            lootCloseAt = now + 200 + rng.nextInt(400);
        }
        if ((lootCloseAt != 0L && now >= lootCloseAt) || now - lootOpenedAt > 15_000L) {
            self.closeHandledScreen();
            lootOpenedAt = 0L;
            lootCooldown = 15 + rng.nextInt(25);
            log("loot closed, clicks so far " + lootClicks);
        }
    }

    // ---- mace mode ----------------------------------------------------------------------------

    private int maceGroundTicks;
    private long maceWantAt = -1;
    private long maceBackAt = -1;
    private int windPhase;
    private int windT;
    private long nextWindAt = 200;
    private double windPitch;
    private double windBackPitch;
    private int windKeyAt;
    private int windThrowAt;
    private int windWeaponAt;

    private void maceTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        var inv = self.getInventory();
        boolean onGround = self.isOnGround();
        maceGroundTicks = onGround ? maceGroundTicks + 1 : 0;
        if (windPhase != 0) {
            windTick(mc, self);
            return;
        }
        AbstractClientPlayerEntity t = target(mc, self);
        double dist = t == null ? 99.0 : Math.hypot(t.getX() - self.getX(), t.getZ() - self.getZ());
        if (ticksInWorld >= nextWindAt && onGround && dist > 4.0) {
            windPhase = 1;
            windT = 0;
            windPitch = 78.0 + rng.nextDouble() * 11.0;
            windBackPitch = self.getPitch();
            nextWindAt = ticksInWorld + 160 + rng.nextInt(140);
            releaseAll(o);
            return;
        }
        boolean falling = !onGround && self.getVelocity().y < -0.2;
        if (falling && inv.selectedSlot != 2 && maceWantAt < 0) {
            maceWantAt = ticksInWorld + 2 + rng.nextInt(5);
        }
        if (maceWantAt >= 0 && ticksInWorld >= maceWantAt) {
            maceWantAt = -1;
            if (!onGround) {
                inv.selectedSlot = 2;       // hotbar key 3: the mace
                maceBackAt = -1;
            }
        }
        if (onGround && inv.selectedSlot == 2 && maceBackAt < 0 && maceGroundTicks >= 2) {
            maceBackAt = ticksInWorld + 3 + rng.nextInt(8);
        }
        KeyBindingAccessor attack = (KeyBindingAccessor) o.attackKey;
        int before = attack.augur$getTimesPressed();
        fightTick(mc, self, true, true);
        boolean clicked = attack.augur$getTimesPressed() > before;
        if (clicked && onGround && inv.selectedSlot == 0 && rng.nextDouble() < 0.2) {
            // Manual attribute swap: the mace key in the click's tick (hotbar keys apply first).
            inv.selectedSlot = 2;
            maceBackAt = ticksInWorld + (rng.nextDouble() < 0.13 ? 1 : 2 + rng.nextInt(5));
        } else if (maceBackAt >= 0 && ticksInWorld >= maceBackAt && inv.selectedSlot != 0) {
            inv.selectedSlot = 0;
            maceBackAt = -1;
        }
    }

    private void windTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        var inv = self.getInventory();
        releaseAll(o);
        windT++;
        switch (windPhase) {
            case 1 -> {
                double err = windPitch - self.getPitch();
                moveMouse(rng.nextGaussian() * 0.3, Math.signum(err) * Math.min(Math.abs(err), 12.0 + rng.nextDouble() * 10.0), 0.2);
                if (Math.abs(err) < 2.0) {
                    windPhase = 2;
                    windKeyAt = windT + 1 + rng.nextInt(3);
                }
            }
            case 2 -> {
                if (windT >= windKeyAt) {
                    inv.selectedSlot = 3;   // hotbar key 4: wind charges
                    windPhase = 3;
                    windThrowAt = windT + 2 + rng.nextInt(3);
                }
            }
            case 3 -> {
                if (windT >= windThrowAt) {
                    o.jumpKey.setPressed(true);
                    click(o.useKey, 1);
                    log("wind charge jump");
                    windPhase = 4;
                    windWeaponAt = windT + 3 + rng.nextInt(5);
                }
            }
            default -> {
                double err = windBackPitch - self.getPitch();
                moveMouse(rng.nextGaussian() * 0.4, Math.signum(err) * Math.min(Math.abs(err), 8.0 + rng.nextDouble() * 8.0), 0.2);
                if (windT >= windWeaponAt && inv.selectedSlot == 3) {
                    inv.selectedSlot = 0;
                }
                if (Math.abs(err) < 3.0 || windT > 60) {
                    if (inv.selectedSlot == 3) {
                        inv.selectedSlot = 0;
                    }
                    windPhase = 0;
                }
            }
        }
        if (windT > 120) {
            windPhase = 0;
        }
    }

    // ---- crystal mode -------------------------------------------------------------------------

    /** Hotbar slot held while playing crystals (0 = crystals; 2 = sword, for punch-to-place macros). */
    private final int crystalHoldSlot = Integer.getInteger("augur.driver.crystalHoldSlot", 0);
    /** Left-click the obsidian instead of right-clicking it (macros that turn a punch into a placement). */
    private final boolean crystalPlaceWithAttack = Boolean.getBoolean("augur.driver.crystalPlaceWithAttack");
    private static final int C_PLACE = 0;
    private static final int C_WAIT = 1;
    private static final int C_BREAK = 2;
    private int crystalPhase = C_PLACE;
    private int crystalTicks;
    private int crystalCooldown;
    private net.minecraft.util.math.BlockPos crystalBlock;
    private double[] crystalAim;
    private int crystalReact;
    private net.minecraft.entity.decoration.EndCrystalEntity crystalEntity;
    /** Ticks in world at which the totem refill starts (after a pop), or -1. */
    private long refillAt = -1;
    private int refillTicks;
    private int refillClickAt;
    private int refillCloseAt;
    private boolean refilling;
    private boolean refillAgain;

    /** Main thread: a person notices their own totem pop and refills a few hundred ms later. */
    public void onEntityStatus(net.minecraft.network.packet.s2c.play.EntityStatusS2CPacket packet) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!mc.isOnThread() || mc.player == null || mc.world == null || !mode.equals("crystal")) {
            return;
        }
        if (packet.getStatus() == 35 && packet.getEntity(mc.world) == mc.player) {
            if (refilling) {
                refillAgain = true;                          // popped again while refilling
            } else if (refillAt < 0) {
                refillAt = ticksInWorld + 8 + rng.nextInt(9);   // 400-800 ms to start
                log("totem pop; refill at t=" + refillAt);
            }
        }
    }

    /** The inventory session of a refill; true while it owns this tick. */
    private boolean refillTick(MinecraftClient mc, ClientPlayerEntity player) {
        if (!refilling && (refillAt < 0 || ticksInWorld < refillAt)) {
            return false;
        }
        if (!refilling) {
            refilling = true;
            refillAt = -1;
            refillTicks = 0;
            refillClickAt = 3 + rng.nextInt(4);              // cursor travel to the totem
            refillCloseAt = refillClickAt + 2 + rng.nextInt(4);
            releaseAll(mc.options);
            mc.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(player));
            return true;
        }
        refillTicks++;
        releaseAll(mc.options);
        if (refillTicks == refillClickAt) {
            var handler = player.playerScreenHandler;
            for (int s = 9; s <= 44; s++) {
                if (handler.getSlot(s).getStack().isOf(net.minecraft.item.Items.TOTEM_OF_UNDYING)) {
                    mc.interactionManager.clickSlot(handler.syncId, s, 40,
                            net.minecraft.screen.slot.SlotActionType.SWAP, player);
                    log("refill swap slot " + s);
                    break;
                }
            }
        }
        if (refillTicks >= refillCloseAt) {
            player.closeHandledScreen();
            refilling = false;
            if (refillAgain) {
                refillAgain = false;
                refillAt = ticksInWorld + 4 + rng.nextInt(6);
            }
        }
        return true;
    }

    private void crystalTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        AbstractClientPlayerEntity t = target(mc, self);
        releaseAll(o);
        if (t == null) {
            return;
        }
        if (self.getInventory().selectedSlot != crystalHoldSlot) {
            self.getInventory().selectedSlot = crystalHoldSlot;   // the crystals (hotbar key 1), or a sword
        }
        // A little footwork: short strafes now and then, otherwise hold the spot.
        if (--strafeTicks <= 0) {
            strafe = rng.nextDouble() < 0.5 ? 0 : rng.nextInt(3) - 1;
            strafeTicks = 8 + rng.nextInt(25);
        }
        o.leftKey.setPressed(strafe < 0);
        o.rightKey.setPressed(strafe > 0);
        // Explosions knock players about: walk back toward the arena centre (x = n*200, z = 0) when
        // more than 9 blocks out, so both stay on the obsidian floor.
        double cx = Math.floor(self.getX() / 200.0 + 0.5) * 200.0 + 0.5 - self.getX();
        double cz = 0.5 - self.getZ();
        if (cx * cx + cz * cz > 81.0) {
            double wantYaw = Math.toDegrees(Math.atan2(-cx, cz));
            moveMouse(wrap(wantYaw - self.getYaw()) * 0.3, -self.getPitch() * 0.2, 0.2);
            o.forwardKey.setPressed(Math.abs(wrap(wantYaw - self.getYaw())) < 45.0);
            return;
        }
        crystalTicks++;
        net.minecraft.util.hit.HitResult hit = mc.crosshairTarget;
        switch (crystalPhase) {
            case C_PLACE -> {
                if (crystalCooldown > 0) {
                    crystalCooldown--;
                    aimAt(self, t.getX(), t.getY() + 1.0, t.getZ(), 0.25);
                    if (rng.nextDouble() < 0.06) {
                        click(o.attackKey, 1);              // a spare click at air
                    }
                    return;
                }
                if (crystalBlock == null || crystalTicks > 40) {
                    crystalBlock = crystalSpot(mc, self, t);
                    crystalTicks = 0;
                    if (crystalBlock == null) {
                        crystalCooldown = 10;
                        return;
                    }
                    crystalAim = new double[] {crystalBlock.getX() + 0.15 + rng.nextDouble() * 0.7, crystalBlock.getY() + 1.0,
                            crystalBlock.getZ() + 0.15 + rng.nextDouble() * 0.7};
                }
                aimAt(self, crystalAim[0], crystalAim[1], crystalAim[2], aimGain);
                if (crystalTicks >= 3 && hit instanceof BlockHitResult b && b.getBlockPos().equals(crystalBlock)
                        && b.getSide() == net.minecraft.util.math.Direction.UP) {
                    click(crystalPlaceWithAttack ? o.attackKey : o.useKey, 1);
                    crystalPhase = C_WAIT;
                    crystalTicks = 0;
                }
            }
            case C_WAIT -> {
                aimAt(self, crystalAim[0], crystalAim[1], crystalAim[2], aimGain * 0.5);
                if (rng.nextDouble() < 0.12) {
                    click(o.attackKey, 1);                  // spam-clicking while it appears
                }
                var box = new net.minecraft.util.math.Box(crystalBlock.up()).expand(0.2);
                var found = mc.world.getEntitiesByClass(net.minecraft.entity.decoration.EndCrystalEntity.class, box, e -> true);
                if (!found.isEmpty()) {
                    crystalEntity = found.get(0);
                    crystalPhase = C_BREAK;
                    crystalTicks = 0;
                    crystalReact = 3 + rng.nextInt(6);
                    crystalAim = new double[] {crystalEntity.getX() + rng.nextGaussian() * 0.3,
                            crystalEntity.getY() + 0.6 + rng.nextDouble() * 0.8, crystalEntity.getZ() + rng.nextGaussian() * 0.3};
                } else if (crystalTicks > 30) {
                    crystalPhase = C_PLACE;
                    crystalBlock = null;
                }
            }
            default -> {
                if (crystalEntity == null || crystalEntity.isRemoved() || crystalTicks > 40) {
                    crystalPhase = C_PLACE;
                    crystalBlock = null;
                    crystalCooldown = 4 + rng.nextInt(9);
                    return;
                }
                if (crystalTicks >= crystalReact) {
                    aimAt(self, crystalAim[0], crystalAim[1], crystalAim[2], aimGain);
                }
                if (crystalTicks >= crystalReact && hit instanceof net.minecraft.util.hit.EntityHitResult eh
                        && eh.getEntity() == crystalEntity) {
                    click(o.attackKey, 1);
                    crystalPhase = C_PLACE;
                    crystalBlock = null;
                    crystalCooldown = 4 + rng.nextInt(9);
                }
            }
        }
    }

    private void aimAt(ClientPlayerEntity self, double x, double y, double z, double gain) {
        double dx = x - self.getX();
        double dy = y - self.getEyeY();
        double dz = z - self.getZ();
        double wantYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double wantPitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        moveMouse(wrap(wantYaw - self.getYaw()) * gain, (wantPitch - self.getPitch()) * gain, 0.2);
    }

    /** An obsidian block beside the opponent with room for a crystal, 1.5-3.6 blocks from the eye. */
    private net.minecraft.util.math.BlockPos crystalSpot(MinecraftClient mc, ClientPlayerEntity self, AbstractClientPlayerEntity t) {
        for (int i = 0; i < 16; i++) {
            int x = (int) Math.floor(t.getX() + (rng.nextDouble() * 3.6 - 1.8));
            int z = (int) Math.floor(t.getZ() + (rng.nextDouble() * 3.6 - 1.8));
            int y = (int) Math.floor(self.getY()) - 1;
            var pos = new net.minecraft.util.math.BlockPos(x, y, z);
            if (!mc.world.getBlockState(pos).isOf(net.minecraft.block.Blocks.OBSIDIAN)
                    || !mc.world.getBlockState(pos.up()).isAir() || !mc.world.getBlockState(pos.up(2)).isAir()) {
                continue;
            }
            var space = new net.minecraft.util.math.Box(pos.up()).stretch(0, 1, 0);
            if (!mc.world.getOtherEntities(null, space).isEmpty()) {
                continue;
            }
            double ex = x + 0.5 - self.getX();
            double ey = y + 1.0 - self.getEyeY();
            double ez = z + 0.5 - self.getZ();
            double d = Math.sqrt(ex * ex + ey * ey + ez * ez);
            if (d >= 1.5 && d <= 3.6) {
                return pos;
            }
        }
        return null;
    }

    /**
     * Mouse counts enter through the real mouse pipeline (Mouse.cursorDeltaX/Y, applied by
     * Mouse.tick after this frame's ticks, as the GLFW callback's counts are), so mods hooking the
     * mouse (aim assists) see a hand. A headless window is never focused nor grabs the cursor, and
     * Mouse.tick drops input then, so the driver marks it focused and grabbed. If the pipeline still
     * drops the counts, the driver falls back to Entity.changeLookDirection (the same result).
     */
    private final boolean mousePipeline = Boolean.parseBoolean(System.getProperty("augur.driver.mousePipeline", "true"));
    private boolean pipelineChecked;
    private boolean pipelineWorks;
    private float expectYaw = Float.NaN;

    /** Water cells of the player box (contracted 0.001) with height and vanilla flow: x,y,z:h:fx,fy,fz; */
    private static String waterCells(ClientPlayerEntity player) {
        net.minecraft.util.math.Box b = player.getBoundingBox().contract(0.001);
        StringBuilder out = new StringBuilder();
        net.minecraft.world.World w = player.getWorld();
        for (int x = net.minecraft.util.math.MathHelper.floor(b.minX); x < net.minecraft.util.math.MathHelper.ceil(b.maxX); x++) {
            for (int y = net.minecraft.util.math.MathHelper.floor(b.minY); y < net.minecraft.util.math.MathHelper.ceil(b.maxY); y++) {
                for (int z = net.minecraft.util.math.MathHelper.floor(b.minZ); z < net.minecraft.util.math.MathHelper.ceil(b.maxZ); z++) {
                    net.minecraft.util.math.BlockPos pos = new net.minecraft.util.math.BlockPos(x, y, z);
                    net.minecraft.fluid.FluidState fs = w.getFluidState(pos);
                    if (!fs.isIn(net.minecraft.registry.tag.FluidTags.WATER)) {
                        continue;
                    }
                    net.minecraft.util.math.Vec3d f = fs.getVelocity(w, pos);
                    out.append(String.format(Locale.ROOT, "%d,%d,%d:%.4f:%.4f,%.4f,%.4f;", x, y, z, fs.getHeight(w, pos), f.x, f.y, f.z));
                }
            }
        }
        return out.toString();
    }

    public void tickEnd(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        if (trace != null && player != null && !disabled
                && (player.isTouchingWater() || player.isInLava() || player.isSwimming())) {
            // Vanilla's own fluid state after this tick's baseTick, to check the engine against.
            trace(String.format(Locale.ROOT, "FLUID touch=%b w=%.6f lava=%b l=%.6f sub=%b swim=%b pose=%s",
                    player.isTouchingWater(), player.getFluidHeight(net.minecraft.registry.tag.FluidTags.WATER),
                    player.isInLava(), player.getFluidHeight(net.minecraft.registry.tag.FluidTags.LAVA),
                    player.isSubmergedInWater(), player.isSwimming(), player.getPose()) + " cells=" + waterCells(player));
        }
        if (disabled || player == null || mc.currentScreen != null) {
            pendingDx = pendingDy = 0;
            return;
        }
        if (mousePipeline && !pipelineChecked && !Float.isNaN(expectYaw)) {
            // Did last tick's counts arrive through Mouse.tick?
            pipelineChecked = true;
            pipelineWorks = Math.abs(player.getYaw() - expectYaw) < 1.0E-3;
            log(pipelineWorks ? "mouse pipeline active" : "mouse pipeline drops input; turning the player directly");
        }
        if (pendingDx != 0.0 || pendingDy != 0.0) {
            double s = mc.options.getMouseSensitivity().getValue() * 0.6 + 0.2;
            double f = s * s * s * 8.0;
            if (mousePipeline && (pipelineWorks || !pipelineChecked)) {
                if (!mc.isWindowFocused()) {
                    mc.onWindowFocusChanged(true);
                }
                if (!mc.mouse.isCursorLocked()) {
                    mc.mouse.lockCursor();
                }
                MouseAccessor m = (MouseAccessor) mc.mouse;
                m.augur$setCursorDeltaX(m.augur$getCursorDeltaX() + pendingDx);
                m.augur$setCursorDeltaY(m.augur$getCursorDeltaY() + pendingDy);
                if (!pipelineChecked && Float.isNaN(expectYaw) && pendingDx != 0.0) {
                    expectYaw = player.getYaw() + (float) (pendingDx * f * 0.15);
                }
            } else {
                // Mouse.updateMouse: counts * (s * 0.6 + 0.2)^3 * 8, then Entity.changeLookDirection.
                player.changeLookDirection(pendingDx * f, pendingDy * f);
            }
        }
        pendingDx = pendingDy = 0;
    }

    // ------------------------------------------------------------------------------------------

    private static String keyString(GameOptions o) {
        StringBuilder b = new StringBuilder();
        if (o.forwardKey.isPressed()) b.append('W');
        if (o.backKey.isPressed()) b.append('S');
        if (o.leftKey.isPressed()) b.append('A');
        if (o.rightKey.isPressed()) b.append('D');
        if (o.jumpKey.isPressed()) b.append('J');
        if (o.sneakKey.isPressed()) b.append('N');
        if (o.sprintKey.isPressed()) b.append('R');
        if (o.attackKey.isPressed()) b.append('L');
        if (o.useKey.isPressed()) b.append('U');
        return b.length() == 0 ? "-" : b.toString();
    }

    private static void releaseAll(GameOptions o) {
        for (KeyBinding k : new KeyBinding[] {o.forwardKey, o.backKey, o.leftKey, o.rightKey, o.jumpKey,
                o.sneakKey, o.sprintKey, o.attackKey, o.useKey}) {
            k.setPressed(false);
        }
    }

    private static void click(KeyBinding k, int n) {
        if (n > 0) {
            KeyBindingAccessor a = (KeyBindingAccessor) k;
            a.augur$setTimesPressed(a.augur$getTimesPressed() + n);
        }
    }

    private void replayTick(MinecraftClient mc, ClientPlayerEntity player) {
        if (replay == null || replay.isEmpty()) {
            return;
        }
        if (replayRow >= replay.size()) {
            replayRow = 0; // loop
            log("replay loops");
        }
        String[] c = replay.get(replayRow++);
        GameOptions o = mc.options;
        boolean gui = "1".equals(c[9]);
        if (gui) {
            releaseAll(o);
            return;
        }
        o.forwardKey.setPressed("1".equals(c[10]));
        o.backKey.setPressed("1".equals(c[11]));
        o.leftKey.setPressed("1".equals(c[12]));
        o.rightKey.setPressed("1".equals(c[13]));
        o.jumpKey.setPressed("1".equals(c[14]));
        o.sneakKey.setPressed("1".equals(c[15]));
        o.sprintKey.setPressed("1".equals(c[16]));
        o.attackKey.setPressed("1".equals(c[5]));
        o.useKey.setPressed("1".equals(c[6]));
        click(o.attackKey, "1".equals(c[7]) ? 1 : 0);
        click(o.useKey, "1".equals(c[8]) ? 1 : 0);
        try {
            int slot = (int) Double.parseDouble(c[20]);
            if (slot >= 0 && slot < 9) {
                player.getInventory().selectedSlot = slot;
            }
        } catch (NumberFormatException ignored) {
            // no hotbar column in this row
        }
        pendingDx += parse(c[3]);
        pendingDy += parse(c[4]);
    }

    private static double parse(String s) {
        try {
            return s.isEmpty() ? 0.0 : Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    /** Tick each player was first seen in view (people notice someone only after seeing them). */
    private final java.util.Map<java.util.UUID, Long> seenSince = new java.util.HashMap<>();
    private java.util.UUID lastTarget;

    private AbstractClientPlayerEntity target(MinecraftClient mc, ClientPlayerEntity self) {
        AbstractClientPlayerEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (AbstractClientPlayerEntity p : mc.world.getPlayers()) {
            if (p == self || p.isSpectator() || p.isDead()) {
                continue;
            }
            // A person cannot notice a player the game does not draw (0.14.0: Probe/Ghost shows
            // invisible players; vanilla renders nothing of one without equipment).
            if (p.isInvisibleTo(self)) {
                seenSince.remove(p.getUuid());
                continue;
            }
            if (!targetName.isEmpty() && !p.getName().getString().equals(targetName)) {
                continue;
            }
            // Perception: a player becomes a target after ~300 ms inside a 70-degree cone of the
            // camera (unless it already is the target); one appearing behind us is not noticed.
            double bearing = Math.toDegrees(Math.atan2(-(p.getX() - self.getX()), p.getZ() - self.getZ()));
            boolean inView = Math.abs(wrap(bearing - self.getYaw())) < 70.0;
            if (inView) {
                seenSince.putIfAbsent(p.getUuid(), ticksInWorld);
            } else if (!p.getUuid().equals(lastTarget)) {
                seenSince.remove(p.getUuid());
            }
            Long since = seenSince.get(p.getUuid());
            if (!p.getUuid().equals(lastTarget) && (since == null || ticksInWorld - since < 6)) {
                continue;
            }
            double d = p.squaredDistanceTo(self);
            if (d < bestD) {
                bestD = d;
                best = p;
            }
        }
        if (best != null) {
            lastTarget = best.getUuid();
        }
        return best;
    }

    private void fightTick(MinecraftClient mc, ClientPlayerEntity self, boolean aim, boolean clicking) {
        GameOptions o = mc.options;
        AbstractClientPlayerEntity t = target(mc, self);
        if (t == null) {
            // Nobody noticed yet: look around for the opponent.
            releaseAll(o);
            targetHistory.clear();
            moveMouse(8.0 + rng.nextGaussian() * 1.5, -self.getPitch() * 0.1 + rng.nextGaussian() * 0.4, 0.3);
            return;
        }
        double tx = t.getX();
        double ty = t.getY() + aimOffsetY;
        double tz = t.getZ();
        targetHistory.addLast(new double[] {tx, ty, tz});
        while (targetHistory.size() > reactionTicks + 1) {
            targetHistory.removeFirst();
        }
        double[] seen = targetHistory.peekFirst(); // what the hand is reacting to
        double dx = tx - self.getX();
        double dz = tz - self.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        // Movement: close in sprinting, hold 2-3 blocks, strafe.
        boolean forward = dist > spacing + 0.3;
        boolean back = dist < spacing - 0.6;
        if (--strafeTicks <= 0) {
            strafe = rng.nextInt(3) - 1;
            strafeTicks = 10 + rng.nextInt(30);
        }
        o.forwardKey.setPressed(forward);
        o.backKey.setPressed(back && !forward);
        o.leftKey.setPressed(strafe < 0);
        o.rightKey.setPressed(strafe > 0);
        o.sprintKey.setPressed(forward && dist > spacing + 0.8);
        o.jumpKey.setPressed(dist < spacing + 1.1 && rng.nextDouble() < 0.03);
        o.sneakKey.setPressed(false);

        double eyeY = self.getEyeY();
        double sdx = seen[0] - self.getX();
        double sdy = seen[1] - eyeY;
        double sdz = seen[2] - self.getZ();
        double wantYaw = Math.toDegrees(Math.atan2(-sdx, sdz));
        double wantPitch = -Math.toDegrees(Math.atan2(sdy, Math.sqrt(sdx * sdx + sdz * sdz)));
        double errYaw = wrap(wantYaw - self.getYaw());
        double errPitch = wantPitch - self.getPitch();

        if (!aim && !clicking) {
            // Face roughly towards the target so movement keys head its way.
            moveMouse(errYaw * 0.3, errPitch * 0.3, 0.0);
            return;
        }
        if (aim) {
            double gain = Math.abs(errYaw) < 2.0 ? aimGain * 0.6 : aimGain;
            moveMouse(errYaw * gain, errPitch * gain * 0.8, 0.25);
        } else if (Math.abs(errYaw) > 60.0) {
            moveMouse(errYaw * 0.08, 0.0, 0.25); // roughly face the opponent; the fine aim is not ours
        } else {
            moveMouse(0.0, 0.0, 0.25); // hand on the mouse, but something else does the aiming
        }

        boolean engaged = dist < Math.max(3.6, spacing + 1.2) && Math.abs(errYaw) < (aim ? 30.0 : 60.0);
        long nowMs = ticksInWorld * 50L;
        if (clicking) {
            click(o.attackKey, clicks.tick(nowMs, engaged));
        }
    }

    /** Converts a wanted rotation into whole mouse counts, carrying the remainder like a sensor. */
    private void moveMouse(double yawDeg, double pitchDeg, double tremorDeg) {
        MinecraftClient mc = MinecraftClient.getInstance();
        double s = mc.options.getMouseSensitivity().getValue() * 0.6 + 0.2;
        double degPerCount = s * s * s * 8.0 * 0.15;
        residualX += (yawDeg + rng.nextGaussian() * tremorDeg) / degPerCount;
        residualY += (pitchDeg + rng.nextGaussian() * tremorDeg * 0.6) / degPerCount;
        double cx = Math.rint(residualX);
        double cy = Math.rint(residualY);
        residualX -= cx;
        residualY -= cy;
        pendingDx += cx;
        pendingDy += cy;
    }

    private void wanderTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        if (--wanderTicks <= 0) {
            wanderTicks = 15 + rng.nextInt(50);
            wanderKeys[0] = rng.nextDouble() < 0.75;                    // forward
            wanderKeys[1] = !wanderKeys[0] && rng.nextDouble() < 0.4;   // back
            wanderKeys[2] = rng.nextDouble() < 0.25;                    // left
            wanderKeys[3] = !wanderKeys[2] && rng.nextDouble() < 0.3;   // right
            wanderKeys[4] = rng.nextDouble() < 0.35;                    // hold jump
            wanderKeys[5] = rng.nextDouble() < 0.1;                     // sneak
            wanderKeys[6] = wanderKeys[0] && rng.nextDouble() < 0.6;    // sprint
            wanderTurn = rng.nextGaussian() * 4.0;
        }
        // Stay near the arena centre the client spawned at (turn back when far).
        double dx = self.getX() - Math.floor(self.getX() / 200.0 + 0.5) * 200.0;
        double dz = self.getZ();
        if (dx * dx + dz * dz > 14.0 * 14.0) {
            double home = Math.toDegrees(Math.atan2(dx, -dz));
            wanderTurn = wrap(home - self.getYaw()) * 0.2;
        }
        o.forwardKey.setPressed(wanderKeys[0]);
        o.backKey.setPressed(wanderKeys[1]);
        o.leftKey.setPressed(wanderKeys[2]);
        o.rightKey.setPressed(wanderKeys[3]);
        o.jumpKey.setPressed(wanderKeys[4] || rng.nextDouble() < 0.02);
        o.sneakKey.setPressed(wanderKeys[5]);
        o.sprintKey.setPressed(wanderKeys[6]);
        moveMouse(wanderTurn + rng.nextGaussian() * 0.4, rng.nextGaussian() * 0.5
                - (self.getPitch() - 10.0) * 0.05, 0.2);
    }

    private int eatTicks = 40;
    private boolean eating;

    /**
     * 0.12.0: walk around while eating (hotbar slot 0 holds food; the loadout gives golden apples):
     * the use key held for 35-45 ticks (a full eat is 32), then 10-40 ticks of wandering. A vanilla
     * client walks at the 0.2x item-use speed meanwhile; NoSlow modules do not.
     */
    private void eatWalkTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        self.getInventory().selectedSlot = 0;
        wanderTick(mc, self);
        if (--eatTicks <= 0) {
            eating = !eating;
            eatTicks = eating ? 35 + rng.nextInt(11) : 10 + rng.nextInt(31);
        }
        o.useKey.setPressed(eating);
        if (eating) {
            o.jumpKey.setPressed(rng.nextDouble() < 0.05);
        }
    }

    private int stopGoTicks = 60;
    private boolean stopGoMoving;

    /**
     * 0.12.0: stand completely still (no key, no mouse movement: the vanilla client sends no
     * movement packet at all) for 2-4 s, then sprint for 2-4 s with small turns. Tick-banking
     * modules (Tick Shift, TickBase) save the unsent ticks while still and spend them on moving.
     */
    private void stopGoTick(MinecraftClient mc, ClientPlayerEntity self) {
        if (--stopGoTicks <= 0) {
            stopGoMoving = !stopGoMoving;
            stopGoTicks = 40 + rng.nextInt(41);
            if (!stopGoMoving) {
                releaseAll(mc.options);
            }
        }
        if (stopGoMoving) {
            wanderTick(mc, self);
            mc.options.forwardKey.setPressed(true);
            mc.options.sprintKey.setPressed(true);
        }
    }

    private boolean elyJumpLast;
    private int elyTurnTicks;
    private double elyTurn;

    /**
     * 0.12.0, "Ely Bounce" (a public bypass report: legal vanilla inputs that chain sprint jumps and
     * elytra glides): forward and sprint held, jump on every landing, a fresh jump press in the air
     * to open the elytra, the camera pitched down while rising (lands sooner) and level just before
     * landing. Every input is a vanilla key press or mouse move, so the movement is legal: any
     * alert is a false positive.
     */
    private void elyBounceTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        o.forwardKey.setPressed(true);
        o.sprintKey.setPressed(true);
        o.backKey.setPressed(false);
        o.leftKey.setPressed(false);
        o.rightKey.setPressed(false);
        o.sneakKey.setPressed(false);
        boolean jump;
        if (self.isOnGround()) {
            jump = true;
        } else if (!Compat.isGliding(self)) {
            // A new press (released last tick) opens the elytra in the air.
            jump = !elyJumpLast;
        } else {
            jump = false;
        }
        o.jumpKey.setPressed(jump);
        elyJumpLast = jump;
        // Pitch: down while rising or high, level when about to land; turn back toward the arena centre.
        double vy = self.getVelocity().y;
        double targetPitch = Compat.isGliding(self) && vy > -0.1 ? 60.0 : 5.0;
        if (--elyTurnTicks <= 0) {
            elyTurnTicks = 20 + rng.nextInt(40);
            double dx = self.getX() - Math.floor(self.getX() / 200.0 + 0.5) * 200.0;
            double dz = self.getZ();
            double home = Math.toDegrees(Math.atan2(dx, -dz));
            elyTurn = dx * dx + dz * dz > 10.0 * 10.0 ? wrap(home - self.getYaw()) * 0.15 : rng.nextGaussian() * 3.0;
        }
        moveMouse(elyTurn, (targetPitch - self.getPitch()) * 0.35, 0.2);
    }

    private int ripPhase;
    private int ripTicks = 30;
    private double ripPitch;
    private double ripTurn;

    /**
     * Riptide in rain and water (0.10.0): wander, then turn toward a random look (mostly back toward
     * the arena centre), hold use with the trident for 11-20 ticks and let go; sometimes walk or jump
     * while charging, sometimes chain a second boost in the air.
     */
    private void riptideTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        self.getInventory().selectedSlot = 0;
        double dx = self.getX() - Math.floor(self.getX() / 200.0 + 0.5) * 200.0;
        double dz = self.getZ();
        if (ripPhase == 0) {
            wanderTick(mc, self);
            if (--ripTicks <= 0) {
                ripPhase = 1;
                ripTicks = 11 + rng.nextInt(10);
                double home = Math.toDegrees(Math.atan2(dx, -dz));
                boolean far = dx * dx + dz * dz > 8.0 * 8.0;
                ripTurn = far ? wrap(home - self.getYaw()) : rng.nextGaussian() * 60.0;
                ripPitch = rng.nextDouble() < 0.3 ? -80.0 + rng.nextDouble() * 30.0 : -45.0 + rng.nextDouble() * 75.0;
                if (rng.nextDouble() < 0.5) {
                    releaseAll(o);
                }
            }
            return;
        }
        // Charging: the use key is held; keys stay as they were (walking slowed by the item use).
        o.useKey.setPressed(true);
        o.sprintKey.setPressed(false);
        moveMouse(ripTurn * 0.2 + rng.nextGaussian() * 0.4, (ripPitch - self.getPitch()) * 0.25
                + rng.nextGaussian() * 0.4, 0.2);
        ripTurn *= 0.8;
        if (--ripTicks <= 0) {
            o.useKey.setPressed(false);
            ripPhase = 0;
            ripTicks = rng.nextDouble() < 0.25 ? 12 + rng.nextInt(6) : 25 + rng.nextInt(50);
            log("riptide release pitch=" + Math.round(self.getPitch()) + " ground=" + self.isOnGround()
                    + " wet=" + self.isTouchingWaterOrRain());
        }
    }

    private int rideJumpHold;

    /** Riding a mount the way a player does: keys, turns, charged jumps, stick boosts. */
    private void rideTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        if (--wanderTicks <= 0) {
            wanderTicks = 15 + rng.nextInt(60);
            wanderKeys[0] = rng.nextDouble() < 0.8;                     // forward
            wanderKeys[1] = !wanderKeys[0] && rng.nextDouble() < 0.5;   // back
            wanderKeys[2] = rng.nextDouble() < 0.25;                    // left
            wanderKeys[3] = !wanderKeys[2] && rng.nextDouble() < 0.25;  // right
            wanderKeys[6] = wanderKeys[0] && rng.nextDouble() < 0.5;    // sprint
            wanderTurn = rng.nextGaussian() * 5.0;
        }
        double dx = self.getX() - Math.floor(self.getX() / 200.0 + 0.5) * 200.0;
        double dz = self.getZ();
        if (dx * dx + dz * dz > 15.0 * 15.0) {
            double home = Math.toDegrees(Math.atan2(dx, -dz));
            wanderTurn = wrap(home - self.getYaw()) * 0.25;
        }
        if (rideJumpHold > 0) {
            rideJumpHold--;
        } else if (rng.nextDouble() < 0.03) {
            rideJumpHold = 2 + rng.nextInt(13);
        }
        o.forwardKey.setPressed(wanderKeys[0]);
        o.backKey.setPressed(wanderKeys[1]);
        o.leftKey.setPressed(wanderKeys[2]);
        o.rightKey.setPressed(wanderKeys[3]);
        o.jumpKey.setPressed(rideJumpHold > 0);
        o.sneakKey.setPressed(false);
        o.sprintKey.setPressed(wanderKeys[6]);
        if (rng.nextDouble() < 0.01) {
            click(o.useKey, 1);
        }
        moveMouse(wanderTurn + rng.nextGaussian() * 0.4, rng.nextGaussian() * 0.5
                - (self.getPitch() - 10.0) * 0.05, 0.2);
    }

    private double swimPitch;

    /**
     * Swimming around a pool: forward and sprint (sprint-swimming once under water), jump to rise,
     * sneak to sink, strafes, and the look pitch wandering widely because swimmers steer with it.
     */
    private void swimTick(MinecraftClient mc, ClientPlayerEntity self) {
        GameOptions o = mc.options;
        if (--wanderTicks <= 0) {
            wanderTicks = 10 + rng.nextInt(40);
            wanderKeys[0] = rng.nextDouble() < 0.7;                     // forward
            wanderKeys[1] = !wanderKeys[0] && rng.nextDouble() < 0.4;   // back
            wanderKeys[2] = rng.nextDouble() < 0.25;                    // left
            wanderKeys[3] = !wanderKeys[2] && rng.nextDouble() < 0.3;   // right
            wanderKeys[4] = rng.nextDouble() < 0.4;                     // jump: swim up
            wanderKeys[5] = !wanderKeys[4] && rng.nextDouble() < 0.25;  // sneak: sink
            wanderKeys[6] = wanderKeys[0] && rng.nextDouble() < 0.65;   // sprint: swim
            wanderTurn = rng.nextGaussian() * 5.0;
            swimPitch = -60.0 + rng.nextDouble() * 120.0;
        }
        double dx = self.getX() - Math.floor(self.getX() / 200.0 + 0.5) * 200.0;
        double dz = self.getZ();
        if (dx * dx + dz * dz > 12.0 * 12.0) {
            double home = Math.toDegrees(Math.atan2(dx, -dz));
            wanderTurn = wrap(home - self.getYaw()) * 0.2;
        }
        o.forwardKey.setPressed(wanderKeys[0]);
        o.backKey.setPressed(wanderKeys[1]);
        o.leftKey.setPressed(wanderKeys[2]);
        o.rightKey.setPressed(wanderKeys[3]);
        o.jumpKey.setPressed(wanderKeys[4] || rng.nextDouble() < 0.03);
        o.sneakKey.setPressed(wanderKeys[5]);
        o.sprintKey.setPressed(wanderKeys[6]);
        moveMouse(wanderTurn + rng.nextGaussian() * 0.5, (swimPitch - self.getPitch()) * 0.12
                + rng.nextGaussian() * 0.6, 0.2);
    }

    private static double wrap(double deg) {
        deg %= 360.0;
        if (deg >= 180.0) {
            deg -= 360.0;
        }
        if (deg < -180.0) {
            deg += 360.0;
        }
        return deg;
    }

    /**
     * Human click timing as measured in recorded players (Minecraft Mouse Dynamics dataset):
     * 5-16% spread inside a burst, tempo shifting by a few percent between combos, occasional
     * hesitations and double clicks.
     */
    static final class HumanClicks {
        private final Random rng;
        private final double homeCps;
        private final double shift;
        private final double sigma;
        private double tempo;
        private double next = Double.NaN;
        private long lastEngaged = Long.MIN_VALUE / 2;

        HumanClicks(Random rng) {
            this.rng = rng;
            this.homeCps = 7.0 + rng.nextDouble() * 4.0;
            this.shift = 0.03 + rng.nextDouble() * 0.06;
            this.sigma = 0.06 + rng.nextDouble() * 0.10;
            this.tempo = 1000.0 / homeCps;
        }

        int tick(long now, boolean engaged) {
            if (!engaged) {
                if (now - lastEngaged > 400) {
                    next = Double.NaN;
                }
                return 0;
            }
            lastEngaged = now;
            if (Double.isNaN(next)) {
                tempo = 1000.0 / (homeCps * Math.max(0.7, 1.0 + rng.nextGaussian() * shift));
                next = now + 60 + rng.nextDouble() * 160;
            }
            int n = 0;
            while (next <= now) {
                n++;
                double interval = tempo * Math.exp(sigma * rng.nextGaussian());
                double r = rng.nextDouble();
                if (r < 0.04) {
                    interval += 120 + rng.nextDouble() * 230;
                } else if (r < 0.06) {
                    interval = 15 + rng.nextDouble() * 30;
                }
                tempo += rng.nextGaussian() * 1.0;
                next += Math.max(10.0, interval);
            }
            return n;
        }
    }
}
