package dev.kizuna.meridian.vanilla.test;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestFailure;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.server.BodyHealthHost;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static dev.kizuna.meridian.vanilla.test.DamageGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 身体被宿主暂停的玩家（Human 在握手前、body_view 通道迟到时就是这样）出手或挨打：这一下按原版结算，不能从伤害事件里抛错。
 * 本类同时是一个只会说「这个身份认领了、但暂停中」的宿主，别的实体一律不认领。
 */
public final class PausedBodyGameTest implements BodyHealthHost {
    private static final Set<String> PAUSED = ConcurrentHashMap.newKeySet();
    private static final int COOLDOWN_TICKS = 20;
    private static final int TARGET_OFFSET = 2;
    private static final int ZOMBIE_OFFSET = 4;
    private static final int SPAWN_Y = 2;
    private static final float ZOMBIE_HIT = 3;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pausedPlayerPunchesVillagerWithVanillaDamage(GameTestHelper context) {
        Player attacker = pausedPlayer(context);
        var villager = context.spawn(EntityTypes.VILLAGER, TARGET_OFFSET, SPAWN_Y, TARGET_OFFSET);
        float before = villager.getHealth();
        attacker.attack(villager);
        context.assertTrue(villager.getHealth() < before, "暂停身体的玩家出手应按原版打中村民");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pausedPlayerPunchesAnotherPlayerWithVanillaDamage(GameTestHelper context) {
        Player attacker = pausedPlayer(context);
        Player target = context.makeMockPlayer(GameType.SURVIVAL);
        target.setPos(attacker.position().add(0, 0, 1.5));
        float before = target.getHealth();
        attacker.attack(target);
        context.assertTrue(target.getHealth() < before, "暂停身体的玩家出手应按原版打中另一名玩家");
        // 两边都暂停时同样只走原版。
        Player pausedTarget = pausedPlayer(context);
        pausedTarget.setPos(attacker.position().add(0, 0, -1.5));
        float pausedBefore = pausedTarget.getHealth();
        attacker.resetAttackStrengthTicker();
        for (int tick = 0; tick < COOLDOWN_TICKS; tick++) {
            attacker.tick();
        }
        attacker.attack(pausedTarget);
        context.assertTrue(pausedTarget.getHealth() < pausedBefore, "两边身体都暂停时仍应按原版结算");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void zombieHitsPausedPlayerWithVanillaDamage(GameTestHelper context) {
        Player target = pausedPlayer(context);
        var zombie = context.spawn(EntityTypes.ZOMBIE, ZOMBIE_OFFSET, SPAWN_Y, ZOMBIE_OFFSET);
        float before = target.getHealth();
        target.hurtServer(context.getLevel(), target.damageSources().mobAttack(zombie), ZOMBIE_HIT);
        context.assertTrue(target.getHealth() < before, "僵尸打暂停身体的玩家应按原版扣血");
        context.succeed();
    }

    private static Player pausedPlayer(GameTestHelper context) {
        // 拿剑、等满冷却、站地上不疾跑，出手走完整近战路径。
        Player player = context.makeMockPlayer(GameType.SURVIVAL);
        PAUSED.add(player.getStringUUID());
        player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        for (int tick = 0; tick < COOLDOWN_TICKS; tick++) {
            player.tick();
        }
        player.setOnGround(true /* onGround */);
        player.setSprinting(false /* sprinting */);
        return player;
    }

    @Override
    public Optional<BodySnapshot> inspect(String subjectId) {
        if (PAUSED.contains(subjectId)) {
            throw new BodyHealthHost.Rejected(FailureCode.BODY_PAUSED);
        }
        return Optional.empty();
    }

    @Override
    public Optional<BodySnapshot> committed(String subjectId) {
        return inspect(subjectId);
    }

    @Override
    public byte[] exchange(byte[] payload) {
        var request = HealthHostProtobuf.decodeRequest(payload);
        var response = HealthHostResponse.newBuilder().setProtocolVersion(1).setRequestId(request.getRequestId());
        if (PAUSED.contains(request.getSubjectId())) {
            response.setFailure(RequestFailure.newBuilder().setCode(FailureCode.BODY_PAUSED));
        } else {
            response.setUnbound(true /* unbound */);
        }
        return HealthHostProtobuf.encodeResponse(response.build());
    }
}
