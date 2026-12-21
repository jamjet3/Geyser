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

import org.cloudburstmc.protocol.bedrock.data.AttributeData;
import org.geysermc.geyser.entity.attribute.GeyserAttributeType;
import org.geysermc.geyser.entity.type.living.animal.horse.AbstractHorseEntity;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * MODN experimental parity adjustment. Only changes the translated Bedrock
 * movement attribute, not the Java attribute or the Geyser movement cache.
 * The JVM property modn.horseSpeedFactor defaults to 1.0 (no correction).
 */
public final class HorseMovementSpeedCorrection {
    private static final String PROPERTY = "modn.horseSpeedFactor";
    private static final Settings SETTINGS = readSettings();
    private static final AtomicBoolean REPORTED = new AtomicBoolean();

    private HorseMovementSpeedCorrection() {
    }

    static boolean supportsHorse(AbstractHorseEntity horse) {
        return switch (horse.getEntityType()) {
            case HORSE, SKELETON_HORSE, ZOMBIE_HORSE -> true;
            default -> false;
        };
    }

    public static double factor() {
        return SETTINGS.factor();
    }

    static AttributeData translate(AbstractHorseEntity horse, AttributeData raw) {
        if (!supportsHorse(horse)) {
            return raw;
        }
        if (REPORTED.compareAndSet(false, true)) {
            if (SETTINGS.invalid()) {
                horse.getSession().getGeyser().getLogger().warning(
                        "[MODN-HORSE-SPEED] Invalid " + PROPERTY
                                + " (expected finite 0.90 to 1.00); using 1.0, no correction.");
            } else if (SETTINGS.factor() != 1.0) {
                horse.getSession().getGeyser().getLogger().info(String.format(Locale.ROOT,
                        "[MODN-HORSE-SPEED] Experimental Bedrock horse attribute factor=%.6f (simulation cache unchanged)",
                        SETTINGS.factor()));
            }
        }
        // Never feed the corrected value back into the canonical simulation cache.
        // The input is freshly calculated from the Java attribute on every update.
        float value = raw.getValue();
        if (SETTINGS.factor() == 1.0 || !Float.isFinite(value) || value <= 0.0f) {
            return raw;
        }
        return GeyserAttributeType.MOVEMENT_SPEED.getAttribute((float) (value * SETTINGS.factor()));
    }

    private static Settings readSettings() {
        String configured = System.getProperty(PROPERTY);
        if (configured == null) {
            return new Settings(1.0, false);
        }
        try {
            double value = Double.parseDouble(configured.trim());
            if (Double.isFinite(value) && value >= 0.90 && value <= 1.0) {
                return new Settings(value, false);
            }
        } catch (NumberFormatException ignored) {
            // Fail neutral, and warn once upon the first supported attribute update.
        }
        return new Settings(1.0, true);
    }

    private record Settings(double factor, boolean invalid) {
    }
}
