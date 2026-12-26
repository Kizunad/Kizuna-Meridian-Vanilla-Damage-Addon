package dev.kizuna.meridian.vanilla.fabric;

import dev.kizuna.meridian.technique.fabric.world.TechniquePartBands;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.vanilla.ArrowFlight;
import dev.kizuna.meridian.vanilla.DamagePreferences.BodySide;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric.ArrowImpact;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.Vec3;

/**
 * 箭和三叉戟扎在哪儿就伤在哪儿：扎中那一刻量出部位组和左右，挑部位时只在这一组的这一侧里挑。
 * 原版远程怪出手也跟着改瞄躯干中心、散布放宽一点，命中率和原来差不多。
 * 只管绑了人形身体的目标（玩家、类人 NPC），别的目标和配置 {@code [arrows] impact_height} 关掉时都照原版。
 */
public final class ArrowImpacts {
    /** 这一下扎在哪一组、身体的哪一侧、身上哪一点；正中线上没有侧。 */
    record Spot(String group, Optional<BodySide> side, ArrowImpact impact) { }
    private record Impact(LivingEntity target, DamageSource source, Spot spot) { }
    /** 躯干那一段的中点，和分组用同一张表。 */
    private static final double TORSO_CENTRE = TechniquePartBands.band("torso").orElseThrow().middle();
    /** 离身体中线不到一毫米算正中，左右都可能。 */
    private static final double CENTRE_LINE = 1e-3;
    private static final double HALF = 0.5;
    private static final ScopedValue<Impact> IMPACT = ScopedValue.newInstance();

    private ArrowImpacts() {
        // 扎中点只随当前调用栈传递，不保存。
    }

    /** 扣这一箭的血：把扎中点落在哪儿套在外面，flight 是箭此刻的速度。穿透箭每穿一个目标各量各的。 */
    public static boolean land(Entity target, DamageSource source, Vec3 impact, Vec3 flight, BooleanSupplier hit) {
        // 客户端、打在船和画上、目标不是人形、开关关着时照原样打。
        if (target.level().isClientSide() || !(target instanceof LivingEntity living) || !applies(living)) {
            return hit.getAsBoolean();
        }
        Vec3 point = onBody(living, impact, flight);
        var landed = new Impact(living, source, spot(living, point, flight));
        return ScopedValue.where(IMPACT, landed).call(hit::getAsBoolean);
    }

    /**
     * 原版判中时把目标放大一圈，三叉戟交来的是大一圈那只箱子上的点，擦着头顶、身侧飞过的也算头和手臂。
     * 改成顺着飞行方向落到身上的那一点；本来就擦边的，照原版箭的办法往身体中心收。
     */
    private static Vec3 onBody(LivingEntity target, Vec3 impact, Vec3 flight) {
        // 箭交来的点已经在身上，两种收法都还是那一点。
        var box = target.getBoundingBox();
        return box.clip(impact, impact.add(flight)).or(() -> box.clip(impact, box.getCenter())).orElse(impact);
    }

    private static Spot spot(LivingEntity target, Vec3 point, Vec3 flight) {
        // 站、蹲、趴着游都按身体朝向分左右；睡着的人仰面躺，左右和脸朝床尾站着的人一样。
        var bed = target.getPose() == Pose.SLEEPING ? target.getBedOrientation() : null;
        float yaw = bed == null ? target.yBodyRot : bed.getOpposite().toYRot();
        double radians = Math.toRadians(yaw);
        Vec3 offset = point.subtract(target.position());
        double lateral = offset.dot(new Vec3(-Math.cos(radians), 0, -Math.sin(radians)));
        Optional<BodySide> side = Math.abs(lateral) < CENTRE_LINE ? Optional.empty()
                : Optional.of(lateral > 0 ? BodySide.RIGHT : BodySide.LEFT);

        // 从脚底算起占身长的几成，量法和 impactBand 相同；再换成在那一组的一段里从上往下走了几成。
        double length = target.getDimensions(Pose.STANDING).height();
        double along = offset.dot(new Vec3(-Math.sin(radians), 0, Math.cos(radians)));
        double height = switch (target.getPose()) {
            case SLEEPING -> bed == null ? offset.y / target.getBbHeight() : 1 - along / length;
            case SWIMMING, FALL_FLYING -> along / length + HALF;
            default -> offset.y / target.getBbHeight();
        };
        String group = TechniquePlacementScope.impactBand(target, point);
        var band = TechniquePartBands.band(group).orElseThrow();
        double down = Math.clamp((band.high() - height) / (band.high() - band.low()), 0, 1);
        return new Spot(group, side, new ArrowImpact(point, flight, yaw, down));
    }

    /** 这一下是不是箭扎出来的、扎在哪儿。只认同一个目标、同一个来源对象，附伤和反伤不继承。 */
    static Optional<Spot> spot(LivingEntity target, DamageSource source) {
        // 嵌套的伤害用别的来源对象，会读不到。
        if (IMPACT.isBound()) {
            Impact impact = IMPACT.get();
            if (impact.target() == target && impact.source() == source) {
                return Optional.of(impact.spot());
            }
        }
        return Optional.empty();
    }

    /**
     * 远程怪出手方向的竖直分量：照弹道反算，不算散布时正好落在目标躯干中心。
     * 原版按水平距离的两成抬高，八到十二格落在头顶附近；飞不到、不是箭、目标不是人形或开关关着时用原版的 vanilla。
     */
    public static double climb(Projectile projectile, LivingEntity target, double x, double z, double speed,
                               double vanilla) {
        // x、z 是射手到目标的水平位移，初速照原版。
        if (!(projectile instanceof AbstractArrow) || !applies(target)) {
            return vanilla;
        }
        double rise = target.getY(TORSO_CENTRE) - projectile.getY();
        return ArrowFlight.climb(Math.hypot(x, z), rise, speed, projectile.getGravity()).orElse(vanilla);
    }

    /** 远程怪这一箭的散布：瞄准了躯干中心就比原来准，按配置放宽一点，命中率拉回原来的水平。 */
    public static float spread(Projectile projectile, LivingEntity target, float vanilla) {
        // 条件和 climb 相同，没改瞄准的就不改散布。
        if (!(projectile instanceof AbstractArrow) || !applies(target)) {
            return vanilla;
        }
        return (float) (vanilla + VanillaDamageFabric.preferences().extraArrowSpread());
    }

    private static boolean applies(LivingEntity target) {
        // 配置开服时读定；四足兽和没绑身体的原版生物不按这张人形的高度表分。
        return VanillaDamageFabric.preferences().arrowsByImpact() && VanillaDamageFabric.humanoidBody(target);
    }
}
