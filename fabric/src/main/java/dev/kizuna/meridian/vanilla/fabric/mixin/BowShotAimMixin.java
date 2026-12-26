package dev.kizuna.meridian.vanilla.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.kizuna.meridian.vanilla.fabric.ArrowImpacts;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.illager.Illusioner;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import net.minecraft.world.entity.monster.zombie.Drowned;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 骷髅一家、幻术师放箭和溺尸掷三叉戟时瞄躯干中心，改抬高量，散布按配置放宽一点，射速照原版。 */
@Mixin({AbstractSkeleton.class, Drowned.class, Illusioner.class})
public abstract class BowShotAimMixin {
    @WrapOperation(method = "performRangedAttack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/Projectile;spawnProjectileUsingShoot("
                    + "Lnet/minecraft/world/entity/projectile/Projectile;"
                    + "Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;DDDFF)"
                    + "Lnet/minecraft/world/entity/projectile/Projectile;"))
    private Projectile meridian$aimAtTorso(Projectile projectile, ServerLevel level, ItemStack ammunition,
                                           double x, double y, double z, float speed, float spread,
                                           Operation<Projectile> original,
                                           @Local(argsOnly = true) LivingEntity target) {
        // 箭已经造好、停在射手眼下，按它自己的位置反算。
        double climb = ArrowImpacts.climb(projectile, target, x, z, speed, y);
        float wider = ArrowImpacts.spread(projectile, target, spread);
        return original.call(projectile, level, ammunition, x, climb, z, speed, wider);
    }
}
