package dev.kizuna.meridian.vanilla.test;

import com.mojang.authlib.GameProfile;
import dev.kizuna.meridian.technique.fabric.testing.RecordingConnection;
import dev.kizuna.meridian.technique.fabric.testing.TestPlayers;
import dev.kizuna.meridian.vanilla.fabric.IncomingDamage;
import dev.kizuna.meridian.vanilla.fabric.VanillaAfflictions;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameType;

import static dev.kizuna.meridian.vanilla.test.DamageGameTestTicks.DEFAULT_TIMEOUT;

/** 身外一层的吸收口：普通受击、直接伤害、附伤各走一遍；整个吸收时身子不掉血、不红闪、不叫痛、不挂附带。 */
public final class DamageAbsorberGameTest {
    /** 每个目标身外那层还剩多少（原版血量单位）；没登记的目标原样放过。 */
    private static final Map<UUID, Double> LAYERS = new ConcurrentHashMap<>();
    private static final String SHELL = "shell";
    private static final String STILL_STRIKE = "still_strike";
    private static final String HURT_SOUND = "minecraft:entity.cow.hurt";
    private static final List<String> LISTENER_CHANNELS = List.of("meridian:body_view",
            "meridian:gathering_response", "meridian:opening_response", "meridian_human:control",
            "meridian_progression:event", "kizuna_players_animation:play", "kizuna_players_animation:stop");
    private static final long PLATEAU_CLOCK_MILLIS = 1_000;
    private static final double PART_HP = 100;
    private static final double INFUSION_RATIO = 0.25;
    private static final float STRIKE = 4;
    private static final double THICK = 50;
    private static final double THIN = 3;
    private static final double EPSILON = 1e-5;

    static {
        IncomingDamage.registerAbsorber((hit, hp) -> {
            Double left = LAYERS.get(hit.target().getUUID());
            if (left == null) {
                return hp;
            }
            double taken = Math.min(left, hp);
            LAYERS.put(hit.target().getUUID(), left - taken);
            return hp - taken;
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void normalHitWearsTheLayerFirst(GameTestHelper context) {
        // 厚的整个挡下；薄的只挡得住自己那么多，剩下的照常落到身上。
        LivingEntity thick = layered(context, 0, THICK);
        LivingEntity thin = layered(context, 2, THIN);
        LivingEntity bare = DamageInfusionGameTest.bodiedTarget(context, 4, PART_HP);
        for (LivingEntity target : List.of(thick, thin, bare)) {
            target.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), STRIKE);
        }
        assertClose(context, hp(thick), PART_HP, "整个吸收了身子还掉血");
        assertClose(context, layer(thick), THICK - STRIKE, "身外那层没按剂量磨掉");
        assertClose(context, hp(thin), PART_HP - (STRIKE - THIN), "没吸完的部分没有落到身上");
        assertClose(context, layer(thin), 0, "薄的那层没有磨光");
        assertClose(context, hp(bare), PART_HP - STRIKE, "没有身外那层的目标结算变了");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void directHitWearsTheLayerFirst(GameTestHelper context) {
        // 指定部位的直接伤害同一个口；整个吸收时照样算提交过，但问得出没碰到身子。
        LivingEntity target = layered(context, 0, STRIKE);
        DamageSource source = context.getLevel().damageSources().generic();
        double bodyHp = VanillaDamageFabric.bodyHp(STRIKE);
        var damage = new VanillaDamageFabric.DirectDamage(target, source, SHELL, bodyHp);
        VanillaDamageFabric.damageDirect(damage).orElseThrow();
        assertClose(context, hp(target), PART_HP, "直接伤害绕过了身外那层");
        assertClose(context, layer(target), 0, "直接伤害没有磨掉身外那层");
        context.assertTrue(IncomingDamage.absorbed(target, source), "整个吸收的一下问不出来");
        VanillaDamageFabric.damageDirect(damage).orElseThrow();
        assertClose(context, hp(target), PART_HP - bodyHp, "那层磨光以后直接伤害没有落到身上");
        context.assertTrue(!IncomingDamage.absorbed(target, source), "落到身上的一下还算作吸收");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void infusionWearsTheLayerAndLeavesNoBurn(GameTestHelper context) {
        // 主击和附伤各磨一次；附伤没碰到身子，灼伤不跟。
        var owner = DamageInfusionGameTest.infusedOwner(context, DamageInfusionGameTest.burning().build(),
                PLATEAU_CLOCK_MILLIS);
        LivingEntity target = layered(context, 0, THICK);
        DamageSource strike = DamageInfusionGameTest.source(context, owner, STILL_STRIKE);
        target.hurtServer(context.getLevel(), strike, STRIKE);
        assertClose(context, hp(target), PART_HP, "附伤绕过了身外那层");
        assertClose(context, layer(target), THICK - STRIKE - STRIKE * INFUSION_RATIO, "附伤没有另磨一次");
        context.assertTrue(target.getEffect(VanillaAfflictions.burnEffect()) == null, "没碰到身子也挂上了灼伤");
        context.assertTrue(IncomingDamage.absorbed(target, strike), "附伤落过以后问不出主击被吸收了");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void attackEffectStatusStopsAtTheLayer(GameTestHelper context) {
        // 附效的状态（毒这类）只在打到身上时才挂；同一套出手打没有那层的目标作对照。
        LivingEntity attacker = DamageInfusionGameTest.bodiedTarget(context, 6, PART_HP);
        LivingEntity covered = layered(context, 0, THICK);
        LivingEntity bare = DamageInfusionGameTest.bodiedTarget(context, 3, PART_HP);
        for (LivingEntity target : List.of(covered, bare)) {
            DamageGameTest.attackEffectTarget = target.getStringUUID();
            try {
                target.hurtServer(context.getLevel(), attacker.damageSources().mobAttack(attacker), STRIKE);
            } finally {
                DamageGameTest.attackEffectTarget = null;
            }
        }
        context.assertTrue(!covered.hasEffect(MobEffects.STRENGTH), "没碰到身子也挂上了附效状态");
        context.assertTrue(bare.hasEffect(MobEffects.STRENGTH), "对照的目标没有挂上附效状态");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void absorbedHitShowsNoHurtOnTheBody(GameTestHelper context) {
        // 旁边的客户端：整个吸收的一下收不到红闪和受伤声，那层磨光后再挨一下两样都有。
        LivingEntity target = layered(context, 0, STRIKE);
        var connection = new RecordingConnection(LISTENER_CHANNELS.stream().map(Identifier::parse).toList());
        var watcher = new ServerPlayer(context.getLevel().getServer(), context.getLevel(),
                new GameProfile(UUID.randomUUID(), "layer_eye"), ClientInformation.createDefault());
        TestPlayers.logIn(watcher, connection);
        watcher.setGameMode(GameType.SPECTATOR);
        watcher.setPos(target.position());
        context.getLevel().getChunkSource().move(watcher);
        context.startSequence()
                .thenWaitUntil(() -> context.assertTrue(connection.packets().stream().anyMatch(packet -> shows(packet, target)),
                        "旁观的客户端一直没看到目标"))
                .thenExecute(() -> {
                    try {
                        DamageSource source = context.getLevel().damageSources().generic();
                        watcher.setPos(target.position());
                        connection.packets().clear();
                        target.hurtServer(context.getLevel(), source, STRIKE);
                        VanillaDamageFabric.presentHurt(target, source);
                        context.assertTrue(flashes(connection, target) == 0, "没碰到身子却红闪了");
                        context.assertTrue(cries(connection) == 0, "没碰到身子却叫痛了");
                        target.invulnerableTime = 0;
                        target.hurtServer(context.getLevel(), source, STRIKE);
                        context.assertTrue(flashes(connection, target) == 1, "落到身上的一下没有红闪");
                        context.assertTrue(cries(connection) == 1, "落到身上的一下没有受伤声");
                    } finally {
                        connection.disconnectFromClient();
                    }
                })
                .thenSucceed();
    }

    private static LivingEntity layered(GameTestHelper context, int z, double amount) {
        LivingEntity target = DamageInfusionGameTest.bodiedTarget(context, z, PART_HP);
        LAYERS.put(target.getUUID(), amount);
        return target;
    }

    private static double layer(LivingEntity target) {
        return LAYERS.get(target.getUUID());
    }

    private static double hp(LivingEntity target) {
        return DamageGameTest.body(target).partStates().get(0).hp();
    }

    private static boolean shows(Packet<?> packet, LivingEntity target) {
        // 原版把一只实体的生成和数据合成一个捆绑包发。
        if (packet instanceof ClientboundBundlePacket bundle) {
            for (var inner : bundle.subPackets()) {
                if (shows(inner, target)) {
                    return true;
                }
            }
        }
        return packet instanceof ClientboundAddEntityPacket added && added.getId() == target.getId();
    }

    private static long flashes(RecordingConnection connection, LivingEntity target) {
        return connection.packets().stream().filter(packet ->
                packet instanceof ClientboundDamageEventPacket event && event.entityId() == target.getId()).count();
    }

    private static long cries(RecordingConnection connection) {
        // 并排跑的别的用例也有牛在叫，隔着整个结构，超出受伤声传得到的 16 格。
        return connection.packets().stream().filter(packet -> packet instanceof ClientboundSoundPacket sound
                && sound.getSound().value().location().toString().equals(HURT_SOUND)).count();
    }

    private static void assertClose(GameTestHelper context, double actual, double expected, String message) {
        context.assertTrue(Math.abs(actual - expected) < EPSILON, message + "：" + actual + "，应为 " + expected);
    }
}
