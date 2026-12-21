/*
 * Copyright (c) 2019-2022 GeyserMC. http://geysermc.org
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

package org.geysermc.geyser.entity.type.living.animal.horse;

import net.kyori.adventure.key.Key;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.cloudburstmc.math.vector.Vector2f;
import org.cloudburstmc.math.vector.Vector3f;
import org.cloudburstmc.protocol.bedrock.data.AttributeData;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType;
import org.cloudburstmc.protocol.bedrock.data.entity.EntityFlag;
import org.cloudburstmc.protocol.bedrock.data.inventory.ContainerType;
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket;
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket;
import org.geysermc.geyser.entity.attribute.GeyserAttributeType;
import org.geysermc.geyser.entity.spawn.EntitySpawnContext;
import org.geysermc.geyser.entity.type.living.animal.AnimalEntity;
import org.geysermc.geyser.entity.vehicle.ClientVehicle;
import org.geysermc.geyser.entity.vehicle.HorseMovementDiagnostics;
import org.geysermc.geyser.entity.vehicle.HorseVehicleComponent;
import org.geysermc.geyser.entity.vehicle.VehicleComponent;
import org.geysermc.geyser.input.InputLocksFlag;
import org.geysermc.geyser.inventory.GeyserItemStack;
import org.geysermc.geyser.item.Items;
import org.geysermc.geyser.item.type.Item;
import org.geysermc.geyser.session.cache.tags.ItemTag;
import org.geysermc.geyser.session.cache.tags.Tag;
import org.geysermc.geyser.util.InteractionResult;
import org.geysermc.geyser.util.InteractiveTag;
import org.geysermc.mcprotocollib.protocol.data.game.entity.EquipmentSlot;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.Attribute;
import org.geysermc.mcprotocollib.protocol.data.game.entity.attribute.AttributeType;
import org.geysermc.mcprotocollib.protocol.data.game.entity.metadata.type.ByteEntityMetadata;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.Hand;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.CustomModelData;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.DataComponentTypes;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.Equippable;

public class AbstractHorseEntity extends AnimalEntity implements ClientVehicle {

    private static final String[] MODN_BLANKET_PATTERNS = {
        "solid", "quilted", "zebra", "bandedzebra", "fullbandedzebra"
    };

    private static final String[] MODN_BLANKET_COLORS = {
        "black", "darkgrey", "lightgrey", "white",
        "brown", "red", "orange", "yellow",
        "lime", "green", "cyan", "lightblue",
        "blue", "purple", "magenta", "pink"
    };

    private final HorseVehicleComponent vehicleComponent = new HorseVehicleComponent(this);

    public AbstractHorseEntity(EntitySpawnContext context) {
        super(context);

        // Specifies the size of the entity's inventory. Required to place slots in the entity.
        metadata.put(EntityDataTypes.CONTAINER_SIZE, getContainerBaseSize());

        setFlag(EntityFlag.WASD_CONTROLLED, true);
    }

    protected int getContainerBaseSize() {
        return 2;
    }

    @Override
    public void spawnEntity() {
        super.spawnEntity();

        // Add horse jump strength attribute to allow donkeys and mules to jump, if they don't send the attribute themselves.
        // Confirmed broken without this code by making a new donkey in vanilla 1.17.1
        // The spawn packet does have an attributes section, but adding the jump strength property there causes the
        // donkey to jump very high.
        UpdateAttributesPacket attributesPacket = new UpdateAttributesPacket();
        attributesPacket.setRuntimeEntityId(geyserId);
        attributesPacket.getAttributes().add(GeyserAttributeType.HORSE_JUMP_STRENGTH.getAttribute(0.5f, 2));
        session.sendUpstreamPacket(attributesPacket);
    }

    /**
     * Exposes ModN saddle-slot blankets to Bedrock for all horse-family entity
     * implementations, including zombie and skeleton horses.
     *
     * Normal horses already override setSaddle in HorseEntity so that their
     * genuine Java marking is preserved in the low 0-4 part of MARK_VARIANT.
     * For the other AbstractHorseEntity implementations the marking remainder is
     * zero, leaving:
     *
     * blanket id = floor(mark_variant / 5)
     */
    @Override
    public void setSaddle(GeyserItemStack stack) {
        super.setSaddle(stack);

        if (!(this instanceof HorseEntity)) {
            int modnBlanketVariant = getModnBlanketVariant(stack);
            metadata.put(EntityDataTypes.MARK_VARIANT, modnBlanketVariant * 5);
            updateBedrockMetadata();
        }
    }

    @Override
    public void updateSaddled(boolean saddled) {
        // Shows the jump meter
        setFlag(EntityFlag.CAN_POWER_JUMP, saddled);
        super.updateSaddled(saddled);

        if (this.passengers.contains(session.getPlayerEntity())) {
            // We want to allow player to press jump again if pressing jump doesn't dismount the entity.
            this.session.setLockInput(InputLocksFlag.JUMP, this.doesJumpDismount());
            this.session.updateInputLocks();
        }
    }

    @Override
    protected AttributeData calculateAttribute(Attribute javaAttribute, GeyserAttributeType type) {
        AttributeData attributeData = super.calculateAttribute(javaAttribute, type);
        if (javaAttribute.getType() == AttributeType.Builtin.JUMP_STRENGTH) {
            vehicleComponent.setHorseJumpStrength(attributeData.getValue());
        } else if (javaAttribute.getType() == AttributeType.Builtin.MOVEMENT_SPEED) {
            // MODN: record the received Java attribute and the unchanged Bedrock value.
            HorseMovementDiagnostics diagnostics = vehicleComponent.getMovementDiagnostics();
            if (diagnostics != null) {
                diagnostics.speedAttribute(javaAttribute, attributeData.getValue());
            }
        }
        return attributeData;
    }

    @Override
    public boolean doesJumpDismount() {
        return !this.getFlag(EntityFlag.SADDLED);
    }

    public void setHorseFlags(ByteEntityMetadata entityMetadata) {
        byte xd = entityMetadata.getPrimitiveValue();
        boolean tamed = (xd & 0x02) == 0x02;
        setFlag(EntityFlag.TAMED, tamed);
        setFlag(EntityFlag.EATING, (xd & 0x10) == 0x10);
        setFlag(EntityFlag.STANDING, (xd & 0x20) == 0x20);

        // HorseFlags
        // Bred 0x10
        // Eating 0x20
        // Open mouth 0x80
        int horseFlags = 0x0;
        horseFlags = (xd & 0x40) == 0x40 ? horseFlags | 0x80 : horseFlags;

        // Only set eating when we don't have mouth open so a player interaction doesn't trigger the eating animation
        horseFlags = (xd & 0x10) == 0x10 && (xd & 0x40) != 0x40 ? horseFlags | 0x20 : horseFlags;

        // Set the flags into the horse flags
        metadata.put(EntityDataTypes.HORSE_FLAGS, horseFlags);

        // Send the eating particles
        // We use the wheat metadata as static particles since Java
        // doesn't send over what item was used to feed the horse
        if ((xd & 0x40) == 0x40) {
            EntityEventPacket entityEventPacket = new EntityEventPacket();
            entityEventPacket.setRuntimeEntityId(geyserId);
            entityEventPacket.setType(EntityEventType.EATING_ITEM);
            entityEventPacket.setData(session.getItemMappings().getStoredItems().wheat().getBedrockDefinition().getRuntimeId() << 16);
            session.sendUpstreamPacket(entityEventPacket);
        }

        // Set container type if tamed
        metadata.put(EntityDataTypes.CONTAINER_TYPE, tamed ? (byte) ContainerType.HORSE.getId() : (byte) 0);
    }

    @Override
    @Nullable
    protected Tag<Item> getFoodTag() {
        return ItemTag.HORSE_FOOD;
    }

    @NonNull
    @Override
    protected InteractiveTag testMobInteraction(@NonNull Hand hand, @NonNull GeyserItemStack itemInHand) {
        return testHorseInteraction(hand, itemInHand);
    }

    @NonNull
    protected final InteractiveTag testHorseInteraction(@NonNull Hand hand, @NonNull GeyserItemStack itemInHand) {
        boolean isBaby = isBaby();
        if (!isBaby) {
            if (getFlag(EntityFlag.TAMED) && session.isSneaking()) {
                return InteractiveTag.OPENCONTAINER;
            }

            if (!passengers.isEmpty()) {
                return super.testMobInteraction(hand, itemInHand);
            }
        }

        if (!itemInHand.isEmpty()) {
            if (canEat(itemInHand)) {
                return InteractiveTag.FEED;
            }

            if (testSaddle(itemInHand)) {
                return InteractiveTag.SADDLE;
            }

            if (!getFlag(EntityFlag.TAMED)) {
                // Horse will become mad
                return InteractiveTag.NONE;
            }

            if (testForChest(itemInHand)) {
                return InteractiveTag.ATTACHCHEST;
            }

            if (additionalTestForInventoryOpen(itemInHand) || !isBaby && !getFlag(EntityFlag.SADDLED) && itemInHand.is(Items.SADDLE)) {
                // Will open the inventory to be saddled
                return InteractiveTag.OPENCONTAINER;
            }
        }

        if (isBaby) {
            return super.testMobInteraction(hand, itemInHand);
        } else {
            return InteractiveTag.MOUNT;
        }
    }

    @NonNull
    @Override
    protected InteractionResult mobInteract(@NonNull Hand hand, @NonNull GeyserItemStack itemInHand) {
        return mobHorseInteract(hand, itemInHand);
    }

    @NonNull
    protected final InteractionResult mobHorseInteract(@NonNull Hand hand, @NonNull GeyserItemStack itemInHand) {
        boolean isBaby = isBaby();
        if (!isBaby) {
            if (getFlag(EntityFlag.TAMED) && session.isSneaking()) {
                // Will open the inventory
                return InteractionResult.SUCCESS;
            }

            if (!passengers.isEmpty()) {
                return super.mobInteract(hand, itemInHand);
            }
        }

        if (!itemInHand.isEmpty()) {
            if (canEat(itemInHand)) {
                if (isBaby) {
                    playEntityEvent(EntityEventType.BABY_ANIMAL_FEED);
                }
                return InteractionResult.CONSUME;
            }

            if (testSaddle(itemInHand)) {
                return InteractionResult.SUCCESS;
            }

            if (!getFlag(EntityFlag.TAMED)) {
                // Horse will become mad
                return InteractionResult.SUCCESS;
            }

            if (testForChest(itemInHand)) {
                // TODO looks like chest is also handled client side
                return InteractionResult.SUCCESS;
            }

            // Note: yes, this code triggers for llamas too. lol (as of Java Edition 1.18.1)
            if (additionalTestForInventoryOpen(itemInHand) || (!isBaby && !getFlag(EntityFlag.SADDLED) && itemInHand.is(Items.SADDLE))) {
                // Will open the inventory to be saddled
                return InteractionResult.SUCCESS;
            }
        }

        if (isBaby) {
            return super.mobInteract(hand, itemInHand);
        } else {
            // Attempt to mount
            // TODO client-set flags sitting standing?
            return InteractionResult.SUCCESS;
        }
    }

    protected boolean testSaddle(@NonNull GeyserItemStack itemInHand) {
        return isAlive() && !getFlag(EntityFlag.BABY) && getFlag(EntityFlag.TAMED);
    }

    protected boolean testForChest(@NonNull GeyserItemStack itemInHand) {
        return false;
    }

    protected boolean additionalTestForInventoryOpen(@NonNull GeyserItemStack itemInHand) {
        // TODO this doesn't seem right anymore... (as of Java 1.21.9)
        return itemInHand.asItem().javaKey().value().endsWith("_horse_armor");
    }

    /* Just a place to stuff common code for the undead variants without having duplicate code */

    protected final InteractiveTag testUndeadHorseInteraction(@NonNull Hand hand, @NonNull GeyserItemStack itemInHand) {
        if (!getFlag(EntityFlag.TAMED)) {
            return InteractiveTag.NONE;
        } else if (isBaby()) {
            return testHorseInteraction(hand, itemInHand);
        } else if (session.isSneaking()) {
            return InteractiveTag.OPENCONTAINER;
        } else if (!passengers.isEmpty()) {
            return testHorseInteraction(hand, itemInHand);
        } else {
            /*
             * Do not expose custom saddle-slot equipment as a direct Bedrock
             * SADDLE interaction. On skeleton horses in particular the Bedrock
             * client can optimistically set its local saddled state even when the
             * translated Java slot does not contain a vanilla saddle, producing
             * the "ghost saddle / empty but blocked slot" state.
             *
             * Opening the translated mount container lets Java remain authoritative
             * for the actual SADDLE equipment slot and works for both vanilla
             * saddles and ModN blanket items.
             */
            if (itemInHand.is(Items.SADDLE) || isSaddleSlotItem(itemInHand)) {
                return InteractiveTag.OPENCONTAINER;
            }

            if (testSaddle(itemInHand)) {
                return InteractiveTag.SADDLE;
            }

            return InteractiveTag.RIDE_HORSE;
        }
    }

    protected final InteractionResult undeadHorseInteract(@NonNull Hand hand, @NonNull GeyserItemStack itemInHand) {
        if (!getFlag(EntityFlag.TAMED)) {
            return InteractionResult.PASS;
        } else if (isBaby()) {
            return mobHorseInteract(hand, itemInHand);
        } else if (session.isSneaking()) {
            // Opens inventory
            return InteractionResult.SUCCESS;
        } else if (!passengers.isEmpty()) {
            return mobHorseInteract(hand, itemInHand);
        } else {
            // The client tests for saddle but it doesn't matter for us at this point.
            return InteractionResult.SUCCESS;
        }
    }

    private static boolean isSaddleSlotItem(GeyserItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }

        Equippable equippable = stack.getComponent(DataComponentTypes.EQUIPPABLE);
        return equippable != null && equippable.slot() == EquipmentSlot.SADDLE;
    }

    /**
     * Returns the Bedrock blanket render ID for a Java saddle-slot blanket.
     *
     * New blanket items are data-driven: the first float in
     * minecraft:custom_model_data is the Bedrock blanket render ID. This means
     * future blanket drops do not require another Geyser source-code change.
     *
     * Older issued blankets did not carry that component, so their original
     * name-based mapping remains below as a backwards-compatible fallback.
     */
    protected static int getModnBlanketVariant(GeyserItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }

        Key model = stack.getComponent(DataComponentTypes.ITEM_MODEL);
        if (model == null || !"blankets".equals(model.namespace())) {
            return 0;
        }

        String value = model.value();
        if (!value.startsWith("item_")) {
            return 0;
        }

        CustomModelData customModelData = stack.getComponent(DataComponentTypes.CUSTOM_MODEL_DATA);
        if (customModelData != null && !customModelData.floats().isEmpty()) {
            float rawVariant = customModelData.floats().getFirst();
            int variant = Math.round(rawVariant);
            if (variant > 0 && Math.abs(rawVariant - variant) < 0.0001f) {
                return variant;
            }
        }

        String blanketKey = value.substring("item_".length());

        // September 2026 webstore blankets were issued before the generic
        // custom-model-data pipeline, so preserve their established IDs.
        return switch (blanketKey) {
            case "september_goldenhour" -> 81;
            case "september_bramblebear" -> 82;
            case "september_countryplaid" -> 83;
            default -> getLegacyModnBlanketVariant(blanketKey);
        };
    }

    private static int getLegacyModnBlanketVariant(String blanketKey) {
        for (int patternIndex = 0; patternIndex < MODN_BLANKET_PATTERNS.length; patternIndex++) {
            String prefix = MODN_BLANKET_PATTERNS[patternIndex] + "_";
            if (!blanketKey.startsWith(prefix)) {
                continue;
            }

            String color = blanketKey.substring(prefix.length());
            for (int colorIndex = 0; colorIndex < MODN_BLANKET_COLORS.length; colorIndex++) {
                if (MODN_BLANKET_COLORS[colorIndex].equals(color)) {
                    return (patternIndex * MODN_BLANKET_COLORS.length) + colorIndex + 1;
                }
            }
        }

        return 0;
    }

    @Override
    protected boolean canUseSlot(EquipmentSlot slot) {
        if (slot != EquipmentSlot.SADDLE) {
            return super.canUseSlot(slot);
        } else {
            return isAlive() && !isBaby() && getFlag(EntityFlag.TAMED);
        }
    }

    @Override
    public VehicleComponent<?> getVehicleComponent() {
        return this.vehicleComponent;
    }

    @Override
    public Vector3f getRiddenInput(Vector2f input) {
        input = input.mul(0.5f, input.getY() < 0 ? 0.25f : 1.0f);
        return Vector3f.from(input.getX(), 0.0, input.getY());
    }

    @Override
    public float getVehicleSpeed() {
        return vehicleComponent.getMoveSpeed();
    }

    @Override
    public boolean canSimulateMovement() {
        return getFlag(EntityFlag.SADDLED) && !passengers.isEmpty() && passengers.getFirst() == session.getPlayerEntity() && !session.isInClientPredictedVehicle();
    }
}
