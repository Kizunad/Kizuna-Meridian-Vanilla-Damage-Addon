package dev.kizuna.meridian.vanilla.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kizuna.meridian.vanilla.fabric.ArrowImpacts;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 掠夺者、猪灵用弩时瞄躯干中心，散布按配置放宽一点。原版只有生物用弩才带目标，玩家的弩不走这里。 */
@Mixin(CrossbowItem.class)
public abstract class CrossbowShotAimMixin {
    @WrapOperation(method = "shootProjectile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/CrossbowItem;getProjectileShotVector("
                    + "Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/phys/Vec3;F)"
                    + "Lorg/joml/Vector3f;"))
    private Vector3f meridian$aimAtTorso(LivingEntity shooter, Vec3 direction, float angle,
                                         Operation<Vector3f> original,
                                         @Local(argsOnly = true) Projectile projectile,
                                         @Local(argsOnly = true, ordinal = 0) float speed,
                                         @Local(argsOnly = true, ordinal = 1) LivingEntity target) {
        // 烟花不算箭，照原版；多重射击的左右偏角由原版接着加。
        double climb = ArrowImpacts.climb(projectile, target, direction.x, direction.z, speed, direction.y);
        return original.call(shooter, new Vec3(direction.x, climb, direction.z), angle);
    }

    @WrapOperation(method = "shootProjectile", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/Projectile;shoot(DDDFF)V"))
    private void meridian$widenSpread(Projectile projectile, double x, double y, double z, float speed, float spread,
                                      Operation<Void> original,
                                      @Local(argsOnly = true, ordinal = 1) LivingEntity target) {
        // 没有目标的是玩家在射，不放宽。
        float wider = target == null ? spread : ArrowImpacts.spread(projectile, target, spread);
        original.call(projectile, x, y, z, speed, wider);
    }
}
