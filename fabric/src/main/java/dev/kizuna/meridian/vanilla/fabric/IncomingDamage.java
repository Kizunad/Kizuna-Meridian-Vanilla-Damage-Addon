package dev.kizuna.meridian.vanilla.fabric;

import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.vanilla.VanillaDamageErrors;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.Holder;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** 护甲结算后的本次命中，可按目标状态缩放承伤。 */
public record IncomingDamage(LivingEntity target, VanillaDamageFabric.DamageProvider provider, DamageKind kind,
                             Optional<String> part) {
    private static final List<ToDoubleFunction<IncomingDamage>> RULES = new CopyOnWriteArrayList<>();
    private static final List<Absorber> ABSORBERS = new CopyOnWriteArrayList<>();
    /** 最近一下被整个吸收的目标和来源；同一目标再挨一下就改写。 */
    private static final Map<LivingEntity, DamageSource> ABSORBED = new WeakHashMap<>();

    /** 身外的一层（凝甲这类）：拿到倍率算完后的剂量，自己记磨损，返回还剩多少落到身上。 */
    @FunctionalInterface
    public interface Absorber {
        /** {@code vanillaHp} 是原版血量单位，恒为正；返回值须在 0 到它之间。换成身体 HP 用 {@link VanillaDamageFabric#bodyHp}。 */
        double remaining(IncomingDamage hit, double vanillaHp);
    }

    public static void register(ToDoubleFunction<IncomingDamage> rule) {
        RULES.add(Objects.requireNonNull(rule));
    }

    /** 每一下真要落到身上的伤害恰好问一次，按登记顺序；前一个吸完了，后面的不再问。 */
    public static void registerAbsorber(Absorber absorber) {
        ABSORBERS.add(Objects.requireNonNull(absorber));
    }

    /**
     * 这个来源刚才那一下是不是被身外的一层整个吸收了。
     * 吸收了就没碰到身子：不红闪、不出受伤声，要在命中后另挂伤口或状态的调用方也应当停手。
     */
    public static boolean absorbed(LivingEntity target, DamageSource source) {
        return ABSORBED.get(target) == source;
    }

    /** 主击返回前又落的追加剂量会改写这笔记录；做完放回原样，调用方问到的仍是主击。 */
    static void keepingAbsorbed(LivingEntity target, Runnable extra) {
        DamageSource before = ABSORBED.get(target);
        try {
            extra.run();
        } finally {
            if (before == null) {
                ABSORBED.remove(target);
            } else {
                ABSORBED.put(target, before);
            }
        }
    }

    static void clear() {
        // 世界停止后不保留实体引用。
        ABSORBED.clear();
    }

    public static final class QiSource extends DamageSource {
        public QiSource(Holder<DamageType> type, Entity direct, Entity caster) {
            super(type, direct, caster);
        }
    }

    static double apply(LivingEntity target, DamageSource source, DamageKind kind, Optional<String> part, double hp) {
        // 附加剂量和主击各用各自的来源、部位与护甲后剂量。
        ABSORBED.remove(target);
        if (RULES.isEmpty() && ABSORBERS.isEmpty() || hp == 0) {
            return hp;
        }
        var hit = new IncomingDamage(target, VanillaDamageFabric.damageProvider(source), kind, part);
        double amount = hp;
        for (var rule : RULES) {
            double multiplier = rule.applyAsDouble(hit);
            amount *= multiplier;
            if (multiplier < 0 || !Double.isFinite(amount) || amount > Float.MAX_VALUE) {
                throw new IllegalArgumentException(VanillaDamageErrors.DAMAGE);
            }
        }
        return absorb(hit, source, amount);
    }

    private static double absorb(IncomingDamage hit, DamageSource source, double hp) {
        // 倍率已经清零的一下没有剂量可吸，不算打在甲上。
        double amount = hp;
        for (var absorber : ABSORBERS) {
            if (amount == 0) {
                break;
            }
            double remaining = absorber.remaining(hit, amount);
            if (!(remaining >= 0 && remaining <= amount)) {
                throw new IllegalArgumentException(VanillaDamageErrors.DAMAGE);
            }
            amount = remaining;
        }
        if (hp > 0 && amount == 0) {
            ABSORBED.put(hit.target(), source);
        }
        return amount;
    }
}
