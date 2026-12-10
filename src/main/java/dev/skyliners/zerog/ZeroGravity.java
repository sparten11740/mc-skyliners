package dev.skyliners.zerog;

import dev.skyliners.Skyliners;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

public final class ZeroGravity {
    public static final ResourceLocation WEIGHTLESS = id("zero_gravity");
    private static final ResourceLocation SOFT_JUMP = id("zero_gravity_jump");
    private static final double JUMP_KEPT = 0.3;
    private static final ResourceLocation SOFT_LANDING = id("zero_gravity_landing");
    private static final double SOFTER_LANDING = 16;
    private static final int LEASE = 10;
    private static final int SLOW_FALL = 6 * 20;
    private static final double LIFT = 0.06;
    private static final double DRIFT_MOST = 0.12;
    private static final int NUDGE_EVERY = 30;
    private static final double NUDGE = 0.02;
    private static final double BOUNCE = 0.6;
    private static final double BOUNCE_FROM = 0.02;
    private static final double STOPPED = 1.0E-3;
    private static final int SPARKLES = 16;
    private static final String FLOATING_MARK = Skyliners.MOD_ID + ":weightless";
    private static final Map<UUID, Long> LEASES = new HashMap<>();

    private ZeroGravity() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Skyliners.MOD_ID, path);
    }

    static boolean floats(Entity entity) {
        boolean free = entity.isAlive() && !entity.isSpectator() && !entity.isPassenger() && !entity.isVehicle();
        if (!free) {
            return false;
        }
        if (entity instanceof Player player) {
            return !player.getAbilities().flying && !player.isFallFlying();
        }
        if (entity instanceof Mob mob) {
            boolean ours = EntityType.getKey(mob.getType()).getNamespace().equals(Skyliners.MOD_ID);
            return !ours && !mob.getType().is(Tags.EntityTypes.BOSSES) && !mob.getType().is(EntityTypeTags.AQUATIC);
        }
        return entity instanceof ItemEntity;
    }

    public static boolean weightless(Player player) {
        AttributeInstance gravity = player.getAttribute(Attributes.GRAVITY);
        return gravity != null && gravity.hasModifier(WEIGHTLESS);
    }

    static Vec3 keepFloating(ServerLevel level, Entity entity, @Nullable Vec3 left, long now) {
        entity.resetFallDistance();
        if (entity instanceof ServerPlayer player) {
            LEASES.put(player.getUUID(), now + LEASE);
            if (lighten(player) && left == null) {
                level.sendParticles(ParticleTypes.END_ROD, player.getX(), player.getY() + 0.2, player.getZ(), SPARKLES, 0.3, 0.1, 0.3, 0.02);
            }
            return Vec3.ZERO;
        }
        if (entity instanceof LivingEntity living) {
            lighten(living);
        } else if (!entity.isNoGravity()) {
            entity.setNoGravity(true);
            entity.getPersistentData().putBoolean(FLOATING_MARK, true);
        }
        return drift(level.getRandom(), entity, left, now);
    }

    private static Vec3 drift(RandomSource random, Entity entity, @Nullable Vec3 left, long now) {
        Vec3 was = entity.getDeltaMovement();
        Vec3 moving = left == null ? was.add(0, LIFT, 0) : bounced(entity, left, was);
        if ((now + entity.getId()) % NUDGE_EVERY == 0) {
            moving = moving.add(nudge(random), nudge(random), nudge(random));
        }
        if (moving.length() > DRIFT_MOST) {
            moving = moving.normalize().scale(DRIFT_MOST);
        }
        if (!moving.equals(was)) {
            entity.setDeltaMovement(moving);
            entity.hurtMarked = true;
        }
        return moving;
    }

    private static double nudge(RandomSource random) {
        return (random.nextDouble() * 2 - 1) * NUDGE;
    }

    private static Vec3 bounced(Entity entity, Vec3 left, Vec3 now) {
        double x = entity.horizontalCollision ? bounce(left.x, now.x) : now.x;
        double y = entity.verticalCollision ? bounce(left.y, now.y) : now.y;
        double z = entity.horizontalCollision ? bounce(left.z, now.z) : now.z;
        return new Vec3(x, y, z);
    }

    private static double bounce(double before, double after) {
        return Math.abs(before) > BOUNCE_FROM && Math.abs(after) < STOPPED ? -before * BOUNCE : after;
    }

    private static boolean lighten(LivingEntity living) {
        boolean came = modify(living, Attributes.GRAVITY, WEIGHTLESS, -1);
        modify(living, Attributes.JUMP_STRENGTH, SOFT_JUMP, JUMP_KEPT - 1);
        AttributeInstance landing = living.getAttribute(Attributes.SAFE_FALL_DISTANCE);
        if (landing != null && !landing.hasModifier(SOFT_LANDING)) {
            landing.addTransientModifier(new AttributeModifier(SOFT_LANDING, SOFTER_LANDING, AttributeModifier.Operation.ADD_VALUE));
        }
        return came;
    }

    private static boolean modify(LivingEntity living, Holder<Attribute> attribute, ResourceLocation modifier, double share) {
        AttributeInstance instance = living.getAttribute(attribute);
        if (instance == null || instance.hasModifier(modifier)) {
            return false;
        }
        instance.addTransientModifier(new AttributeModifier(modifier, share, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        return true;
    }

    static void letGo(@Nullable Entity entity) {
        if (entity == null) {
            return;
        }
        entity.resetFallDistance();
        if (entity instanceof LivingEntity living) {
            LEASES.remove(living.getUUID());
            restore(living);
        } else if (entity.getPersistentData().getBoolean(FLOATING_MARK)) {
            entity.getPersistentData().remove(FLOATING_MARK);
            entity.setNoGravity(false);
        }
    }

    private static void restore(LivingEntity living) {
        boolean was = unmodify(living, Attributes.GRAVITY, WEIGHTLESS);
        unmodify(living, Attributes.JUMP_STRENGTH, SOFT_JUMP);
        unmodify(living, Attributes.SAFE_FALL_DISTANCE, SOFT_LANDING);
        if (was) {
            living.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, SLOW_FALL, 0, true, false, true));
        }
    }

    private static boolean unmodify(LivingEntity living, Holder<Attribute> attribute, ResourceLocation modifier) {
        AttributeInstance instance = living.getAttribute(attribute);
        return instance != null && instance.removeModifier(modifier);
    }

    public static void onTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        Long until = LEASES.get(player.getUUID());
        if (until != null && player.level().getGameTime() > until) {
            letGo(player);
        }
    }

    public static void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (LEASES.remove(event.getEntity().getUUID()) != null || weightless(event.getEntity())) {
            letGo(event.getEntity());
        }
    }

    public static void forget(ServerStoppedEvent event) {
        LEASES.clear();
    }

    public static void onJoinLevel(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof ItemEntity item && item.getPersistentData().getBoolean(FLOATING_MARK)) {
            letGo(item);
        }
    }
}
