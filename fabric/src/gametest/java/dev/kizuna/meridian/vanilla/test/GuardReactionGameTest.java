package dev.kizuna.meridian.vanilla.test;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueGuardReactions;
import dev.kizuna.meridian.technique.fabric.world.TechniqueSettleFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static dev.kizuna.meridian.vanilla.test.DamageGameTest.UNBOUND_MOB;
import static dev.kizuna.meridian.vanilla.test.DamageGameTestTicks.DEFAULT_TIMEOUT;
import static dev.kizuna.meridian.vanilla.test.GuardTestHost.ARM_HP;
import static dev.kizuna.meridian.vanilla.test.GuardTestHost.advance;
import static dev.kizuna.meridian.vanilla.test.GuardTestHost.bind;

/**
 * 守式还手走真实伤害路：写了还手的守式真挡住一下，来人被推开；成架后窗口以内挡住的再僵住来人、响瞬格声，
 * 窗口外挡住的只推不僵。没写还手的守式挡住以后什么也不做，和以前一样。
 */
public final class GuardReactionGameTest {
    private static final String REACTING_GUARD_ID = "meridian_damage_test:reacting_guard";
    private static final String PLAIN_GUARD_ID = "meridian_damage_test:guard";
    private static final long WARMUP = 200;
    /** 成架后再过这么久才挡住，超出 250 毫秒的瞬格窗口。 */
    private static final long LATE = 400;
    private static final float DOSE = 10;
    private static final double DISTANCE = 2;
    private static final double SPACING = 4;
    private static final int ORIGIN = 2;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void reactingGuardPushesAndParriesOnlyInsideTheWindow(GameTestHelper context) {
        // 一个成架就挡（窗口内）、一个成架 400 毫秒后才挡（窗口外）：两边来人都被推开，只有窗口内那边僵住、响瞬格。
        Scene quick = guarding(context, REACTING_GUARD_ID, 0);
        Scene late = guarding(context, REACTING_GUARD_ID, LATE);
        List<String> heard = heard(() -> {
            quick.hit();
            late.hit();
            TechniqueGuardReactions.flush();
        });
        var service = TechniqueFabric.service();
        context.assertTrue(service.staggerRemainingMillis(quick.attacker().getUUID()) > 0, "窗口内挡住，来人没僵住");
        context.assertTrue(service.staggerRemainingMillis(late.attacker().getUUID()) == 0, "窗口外挡住也僵住了来人");
        context.assertTrue(quick.attacker().getDeltaMovement().z > 0 && late.attacker().getDeltaMovement().z > 0,
                "挡住以后来人没被往外推");
        context.assertTrue(heard.stream().filter("parry"::equals).count() == 1, "瞬格该只响一声：" + heard);
        context.assertTrue(heard.stream().filter("push"::equals).count() == 2, "两边该各响一声逼退：" + heard);
        quick.close();
        late.close();
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void guardWithoutReactionOnlyBlocksAsBefore(GameTestHelper context) {
        // 没写还手的守式：挡住一下以后来人不动、不僵、没有结算声。
        Scene plain = guarding(context, PLAIN_GUARD_ID, 0);
        List<TechniqueGuardReactions.Settled> settled = new CopyOnWriteArrayList<>();
        List<String> heard;
        try (var listening = TechniqueGuardReactions.listen(settled::add)) {
            heard = heard(() -> {
                plain.hit();
                TechniqueGuardReactions.flush();
            });
        }
        context.assertTrue(settled.isEmpty() && heard.isEmpty(), "没写还手的守式还手了：" + settled + heard);
        context.assertTrue(TechniqueFabric.service().staggerRemainingMillis(plain.attacker().getUUID()) == 0,
                "没写还手的守式僵住了来人");
        context.assertTrue(plain.attacker().getDeltaMovement().horizontalDistanceSqr() == 0, "没写还手的守式推了来人");
        plain.close();
        context.succeed();
    }

    private static List<String> heard(Runnable settle) {
        // 只在这一段里听结算音。
        List<String> heard = new CopyOnWriteArrayList<>();
        try (TechniqueSettleFeel.Listening listening = TechniqueSettleFeel.listen((name, at) -> heard.add(name))) {
            settle.run();
        }
        return heard;
    }

    private static Scene guarding(GameTestHelper context, String technique, long heldMillis) {
        // 守的人是朝南的模拟玩家，来人在它正前方两格；两边都绑测试身体，来人才挨得上硬直。
        var target = context.makeMockPlayer(GameType.SURVIVAL);
        Vec3 position = context.absoluteVec(new Vec3(ORIGIN, ORIGIN, ORIGIN));
        target.setPos(position.add(target.getId() * SPACING, 0, 0));
        target.setYRot(0);
        bind(target, ARM_HP, ARM_HP);
        var attacker = context.spawn(UNBOUND_MOB, ORIGIN, ORIGIN, ORIGIN);
        // 不让它自己走动；推开看结算给的速度，当刻就看，不等它真滑出去。
        attacker.setNoAi(true /* noAi */);
        attacker.setPos(target.position().add(0, 0, DISTANCE));
        attacker.setDeltaMovement(Vec3.ZERO);
        bind(attacker, ARM_HP, ARM_HP);
        var outcome = TechniqueFabric.service().cast(target.getUUID(), request(target, technique));
        context.assertTrue(outcome.getFailure() == TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED,
                "守式应成功起手：" + outcome);
        advance(target, WARMUP + heldMillis);
        TechniqueFabric.service().tick();
        context.assertTrue(TechniqueFabric.service().activeGuard(target.getUUID()).isPresent(), "已进入守段");
        return new Scene(target, attacker);
    }

    private static CastRequest request(LivingEntity entity, String technique) {
        // 一次新的施放请求：施放号每次都不同。
        TechniqueReference reference = TechniqueReference.newBuilder().setId(technique).setVersion(1).build();
        return CastRequest.newBuilder().setBodyId(entity.getStringUUID()).setCastId(UUID.randomUUID().toString())
                .setTechnique(reference).build();
    }

    private record Scene(LivingEntity target, LivingEntity attacker) {
        void hit() {
            // 来人正面一记近身的头颈伤害，落在守的扇面里。
            var key = ResourceKey.create(Registries.DAMAGE_TYPE,
                    Identifier.parse("meridian_damage_test:guard_head"));
            var type = target.level().registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(key);
            target.hurtServer((ServerLevel) target.level(), new DamageSource(type, attacker), DOSE);
        }

        void close() {
            // 收掉守式活动再清场，别把守留到下一条用例。
            TechniqueFabric.service().cancelOnUnload(target.getUUID());
            target.discard();
            attacker.discard();
        }
    }
}
