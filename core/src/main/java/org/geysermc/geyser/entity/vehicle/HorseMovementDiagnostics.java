/*
 * Copyright (c) 2025 GeyserMC. http://geysermc.org
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 *
 * @author GeyserMC
 * @link https://github.com/GeyserMC/Geyser
 */

package org.geysermc.geyser.entity.vehicle;

import org.checkerframework.checker.nullness.qual.Nullable;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3d;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket;
import org.geysermc.geyser.entity.type.Entity;
import org.geysermc.geyser.entity.type.living.animal.horse.AbstractHorseEntity;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.util.AttributeUtils;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.Attribute;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * MODN test-only horse movement observation. All samples belong to the existing
 * per-session entity/component and are collected on the Geyser session event loop.
 * Never modifies input, attributes, movement flags, positions or packets.
 *
 * Enable using -Dmodn.horseDiagnostics=true, optionally with
 * -Dmodn.horseDiagnostics.players=BedrockGamertag,JavaUsername
 */
public final class HorseMovementDiagnostics {
    private static final boolean ENABLED = Boolean.getBoolean("modn.horseDiagnostics");
    private static final Set<String> PLAYERS = Arrays.stream(
            System.getProperty("modn.horseDiagnostics.players", "").split(","))
            .map(String::trim)
            .filter(name -> !name.isEmpty())
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());
    private static final long REPORT_INTERVAL_NANOS = 1_000_000_000L;
    private static final AtomicLong NEXT_RIDE = new AtomicLong();
    private static final String PREFIX = "[MODN-HORSE-DIAG] ";

    private final AbstractHorseEntity horse;
    private final GeyserSession session;

    // Retained before mounting as Java can send the attributes before the rider arrives.
    private double javaBase = Double.NaN;
    private double javaEffective = Double.NaN;
    private float rawBedrockAttribute = Float.NaN;
    private float bedrockAttribute = Float.NaN;
    private boolean attributeSeen;

    private boolean active;
    private long ride;
    private long sequence;
    private long windowStart;
    private long firstClientTick;
    private long lastClientTick;
    private int sessionTicks;
    private int inputPackets;
    private int predictedFlags;
    private int clientEligible;
    private int fullForwardPackets;
    private int clientGroundedMoves;
    private long clientSegmentTicks;
    private int clientTickGaps;
    private int clientTickResets;
    private int simInputs;
    private int attributeUpdates;
    private int backendVehiclePackets;
    private double backendVehicleDistance;
    private String inputMode = "-";
    private @Nullable Vector2f packetInput;
    private @Nullable Vector2f simulationRaw;
    private @Nullable Vector3f simulationRidden;
    private float simulationTravelSpeed = Float.NaN;
    private final Distance client = new Distance();
    private final Distance simulated = new Distance();
    // Independent of horse.position(): ordinary backend entity updates can change that
    // cache between packets. Keep this anchor across report windows, not across rides.
    private @Nullable Vector3d previousForwarded;
    private @Nullable MovementPath previousPath;
    private long previousForwardedClientTick = -1;

    private enum MovementPath {
        CLIENT, SIMULATED
    }

    private HorseMovementDiagnostics(AbstractHorseEntity horse) {
        this.horse = horse;
        this.session = horse.getSession();
    }

    public static @Nullable HorseMovementDiagnostics create(AbstractHorseEntity horse) {
        if (!ENABLED || !HorseMovementSpeedCorrection.supportsHorse(horse)) {
            return null;
        }
        return new HorseMovementDiagnostics(horse);
    }

    public static @Nullable HorseMovementDiagnostics forVehicle(Entity entity) {
        if (ENABLED && entity instanceof AbstractHorseEntity horse
                && horse.getVehicleComponent() instanceof HorseVehicleComponent component) {
            return component.getMovementDiagnostics();
        }
        return null;
    }

    private boolean matchesPlayer() {
        if (PLAYERS.isEmpty()) {
            return true;
        }
        @Nullable String javaName = session.javaUsername();
        return PLAYERS.contains(session.bedrockUsername().toLowerCase(Locale.ROOT))
                || (javaName != null && PLAYERS.contains(javaName.toLowerCase(Locale.ROOT)));
    }

    public boolean isActive() {
        return active && session.getPlayerEntity().getVehicle() == horse;
    }

    public void begin() {
        if (active || session.getPlayerEntity().getVehicle() != horse || !matchesPlayer()) {
            return;
        }
        active = true;
        ride = NEXT_RIDE.incrementAndGet();
        sequence = 0;
        clearForwardedAnchor();
        resetWindow(System.nanoTime());
        log("START " + identity() + " version=" + session.version()
                + " protocol=" + session.protocolVersion() + " platform=" + session.platform()
                + String.format(Locale.ROOT, " speedFactor=%.6f", HorseMovementSpeedCorrection.factor()));
    }

    public void end() {
        if (!active) {
            return;
        }
        // The passenger translator may have cleared the mount pointer already.
        if (hasSamples()) {
            report(System.nanoTime(), "END_WINDOW");
        }
        log("END " + identity());
        active = false;
        clearForwardedAnchor();
    }

    public void tickStart() {
        if (!active) {
            begin(); // Also handles a ride that started without an observed mount hook.
        }
        if (isActive()) {
            sessionTicks++;
        }
    }

    public void tickEnd() {
        if (isActive()) {
            long now = System.nanoTime();
            if (now - windowStart >= REPORT_INTERVAL_NANOS) {
                report(now, "SAMPLE");
            }
        }
    }

    public void speedAttribute(Attribute javaAttribute, float rawValue, float translatedValue) {
        // Both samples come from the same translation; only the Bedrock value is scaled.
        javaBase = javaAttribute.getValue();
        javaEffective = AttributeUtils.calculateValue(javaAttribute);
        rawBedrockAttribute = rawValue;
        bedrockAttribute = translatedValue;
        attributeSeen = true;
        if (isActive()) {
            attributeUpdates++;
        }
    }

    public void clientInput(PlayerAuthInputPacket packet, boolean eligibleForClientForwarding) {
        if (!active) {
            begin();
        }
        if (!isActive()) {
            return;
        }
        if (inputPackets == 0) {
            firstClientTick = packet.getTick();
        }
        lastClientTick = packet.getTick();
        inputPackets++;
        if (packet.getInputData().contains(PlayerAuthInputData.IN_CLIENT_PREDICTED_IN_VEHICLE)) {
            predictedFlags++;
        }
        if (eligibleForClientForwarding) {
            clientEligible++;
        }
        Vector2f raw = packet.getMotion();
        packetInput = raw;
        if (Math.abs(raw.getX()) < 0.0001f && Math.abs(raw.getY() - 1.0f) < 0.0001f) {
            fullForwardPackets++;
        }
        if (!eligibleForClientForwarding && previousPath == MovementPath.CLIENT) {
            clearForwardedAnchor();
        }
        inputMode = String.valueOf(packet.getInputMode());
    }

    public void clientMove(long clientTick, Vector3d forwarded) {
        if (isActive()) {
            if (horse.isOnGround()) {
                clientGroundedMoves++;
            }
            recordForwarded(MovementPath.CLIENT, clientTick, forwarded);
        }
    }

    public void simulatedInput(Vector2f raw, Vector3f adjusted, float speed) {
        if (isActive()) {
            simInputs++;
            simulationRaw = raw;
            simulationRidden = adjusted;
            simulationTravelSpeed = speed;
        }
    }

    public void simulatedMove(Vector3d forwarded) {
        if (isActive()) {
            recordForwarded(MovementPath.SIMULATED, -1, forwarded);
        }
    }

    private void recordForwarded(MovementPath path, long clientTick, Vector3d forwarded) {
        Distance sample = path == MovementPath.CLIENT ? client : simulated;
        sample.moves++;
        @Nullable Vector3d last = previousForwarded;
        if (last != null && previousPath == path) {
            if (path == MovementPath.CLIENT) {
                long ticks = clientTick - previousForwardedClientTick;
                if (ticks > 0) {
                    clientSegmentTicks += ticks;
                    if (ticks > 1) {
                        clientTickGaps++;
                    }
                    sample.addSegment(last, forwarded);
                } else {
                    // Do not infer travel from duplicate or out-of-order input ticks.
                    clientTickResets++;
                    sample.anchors++;
                    clearForwardedAnchor();
                    return;
                }
            } else {
                sample.addSegment(last, forwarded);
            }
        } else {
            // First packet of a ride, a path transition, or an explicit backend correction.
            sample.anchors++;
        }
        previousForwarded = forwarded;
        previousPath = path;
        previousForwardedClientTick = clientTick;
    }

    private void clearForwardedAnchor() {
        previousForwarded = null;
        previousPath = null;
        previousForwardedClientTick = -1;
    }

    public void backendVehicleMove(Vector3d before, Vector3d target) {
        if (isActive()) {
            backendVehiclePackets++;
            backendVehicleDistance += Math.hypot(target.getX() - before.getX(), target.getZ() - before.getZ());
            // An explicit position correction may be a teleport; don't count that as a ridden segment.
            clearForwardedAnchor();
        }
    }

    private boolean hasSamples() {
        return sessionTicks > 0 || inputPackets > 0 || client.moves > 0 || simulated.moves > 0
                || backendVehiclePackets > 0 || attributeUpdates > 0 || simInputs > 0;
    }

    private void report(long now, String event) {
        double seconds = Math.max(1L, now - windowStart) / 1_000_000_000.0;
        String path = client.moves > 0
                ? (simulated.moves > 0 ? "MIXED" : "CLIENT_PREDICTED")
                : (simulated.moves > 0 ? "GEYSER_SIMULATED" : "NO_FORWARDED_MOVES");
        Vector3f position = horse.position();
        VehicleComponent<?> component = horse.getVehicleComponent();
        log(event + " " + identity() + String.format(Locale.ROOT,
                " seq=%d path=%s elapsedMs=%.3f sessionTicks=%d inputPackets=%d clientTickFirst=%d clientTickLast=%d"
                        + " predictedFlags=%d clientEligible=%d clientMoves=%d simInputs=%d simMoves=%d"
                        + " fullForwardPackets=%d clientGroundedMoves=%d"
                        + " backendVehiclePackets=%d backendVehicleDist=%.5f"
                        + " speedFactor=%.6f attrSeen=%s attrUpdates=%d javaBase=%.9f javaEffective=%.9f"
                        + " bedrockRaw=%.9f bedrockAttr=%.9f simMoveSpeed=%.9f"
                        + " inputMode=%s packetInput=%s simRaw=%s simRidden=%s simTravelSpeed=%.9f"
                        + " clientSegments=%d clientAnchors=%d clientSegmentTicks=%d clientTickGaps=%d clientTickResets=%d"
                        + " clientDist=%.5f clientNet=%.5f clientBps=%.5f clientTickBps=%.5f"
                        + " simSegments=%d simAnchors=%d simDist=%.5f simNet=%.5f simBps=%.5f"
                        + " forwardedPos=%s proxyPos=(%.5f,%.5f,%.5f) onGround=%s scale=%.5f",
                ++sequence, path, seconds * 1000, sessionTicks, inputPackets, firstClientTick, lastClientTick,
                predictedFlags, clientEligible, client.moves, simInputs, simulated.moves,
                fullForwardPackets, clientGroundedMoves,
                backendVehiclePackets, backendVehicleDistance,
                HorseMovementSpeedCorrection.factor(), attributeSeen, attributeUpdates, javaBase, javaEffective,
                rawBedrockAttribute, bedrockAttribute, component.getMoveSpeed(),
                inputMode, vector(packetInput), vector(simulationRaw), vector(simulationRidden), simulationTravelSpeed,
                client.segments, client.anchors, clientSegmentTicks, clientTickGaps, clientTickResets,
                client.distance, client.net(), client.distance / seconds,
                clientSegmentTicks > 0 ? client.distance * 20.0 / clientSegmentTicks : Double.NaN,
                simulated.segments, simulated.anchors, simulated.distance, simulated.net(), simulated.distance / seconds,
                vector(previousForwarded), position.getX(), position.getY(), position.getZ(),
                horse.isOnGround(), component.getScale()));
        resetWindow(now);
    }

    private void resetWindow(long now) {
        windowStart = now;
        firstClientTick = -1;
        lastClientTick = -1;
        sessionTicks = inputPackets = predictedFlags = clientEligible = simInputs = 0;
        fullForwardPackets = clientGroundedMoves = clientTickGaps = clientTickResets = 0;
        clientSegmentTicks = 0;
        attributeUpdates = backendVehiclePackets = 0;
        backendVehicleDistance = 0;
        inputMode = "-";
        packetInput = null;
        simulationRaw = null;
        simulationRidden = null;
        simulationTravelSpeed = Float.NaN;
        client.clear();
        simulated.clear();
    }

    private String identity() {
        return "traceVersion=2 ride=" + ride + " bedrock=\"" + safeName(session.bedrockUsername()) + "\" java=\""
                + safeName(session.javaUsername()) + "\" horse=" + horse.javaId() + " type=" + horse.getEntityType();
    }

    private void log(String message) {
        session.getGeyser().getLogger().info(PREFIX + message);
    }

    private static String safeName(@Nullable String name) {
        return name == null ? "-" : name.replace('"', '\'').replace('\r', ' ').replace('\n', ' ');
    }

    private static String vector(@Nullable Vector2f v) {
        return v == null ? "-" : String.format(Locale.ROOT, "(%.6f,%.6f)", v.getX(), v.getY());
    }

    private static String vector(@Nullable Vector3f v) {
        return v == null ? "-" : String.format(Locale.ROOT, "(%.6f,%.6f,%.6f)", v.getX(), v.getY(), v.getZ());
    }

    private static String vector(@Nullable Vector3d v) {
        return v == null ? "-" : String.format(Locale.ROOT, "(%.6f,%.6f,%.6f)", v.getX(), v.getY(), v.getZ());
    }

    private static final class Distance {
        private int moves;
        private int segments;
        private int anchors;
        private double distance;
        private double dx;
        private double dz;

        private void addSegment(Vector3d before, Vector3d after) {
            double x = after.getX() - before.getX();
            double z = after.getZ() - before.getZ();
            distance += Math.hypot(x, z);
            dx += x;
            dz += z;
            segments++;
        }

        private double net() {
            return Math.hypot(dx, dz);
        }

        private void clear() {
            moves = segments = anchors = 0;
            distance = dx = dz = 0;
        }
    }
}
