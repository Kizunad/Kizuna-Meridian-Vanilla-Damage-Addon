package dev.kizuna.meridian.vanilla.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kizuna.meridian.vanilla.fabric.ArrowImpacts;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 箭扎中实体时带上扎中点；三叉戟自己重写了这个方法、不走箭的那份，所以两处都包。 */
@Mixin({AbstractArrow.class, ThrownTrident.class})
public abstract class ArrowImpactMixin {
    @WrapOperation(method = "onHitEntity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;hurtOrSimulate("
                    + "Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean meridian$landWhereItSticks(Entity target, DamageSource source, float damage,
                                               Operation<Boolean> original,
                                               @Local(argsOnly = true) EntityHitResult result) {
        // 只加作用域，剂量、盾挡和击退照原版。
        Vec3 flight = ((Entity) (Object) this).getDeltaMovement();
        return ArrowImpacts.land(target, source, result.getLocation(), flight,
                () -> original.call(target, source, damage));
    }
}
