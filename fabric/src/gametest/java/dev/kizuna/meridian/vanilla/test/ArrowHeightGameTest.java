package dev.kizuna.meridian.vanilla.test;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.AnatomyState;
import dev.kizuna.meridian.core.BodyId;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.BodyStructure;
import dev.kizuna.meridian.core.BodyTemplate;
import dev.kizuna.meridian.core.DefinitionId;
import dev.kizuna.meridian.core.Realm;
import dev.kizuna.meridian.core.TimeCursor;
import dev.kizuna.meridian.core.VitalityState;
import dev.kizuna.meridian.server.BodyDamageIntegration;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.vanilla.DamagePreferences;
import dev.kizuna.meridian.vanilla.VanillaDamageBridge;
import dev.kizuna.meridian.vanilla.fabric.ArrowImpacts;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric.DamageEvent;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.phys.Vec3;

import static dev.kizuna.meridian.vanilla.test.DamageGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 箭和三叉戟扎在哪儿就伤在哪儿，远程怪改瞄躯干中心。
 * 靶子是人体假人（一米八，和玩家一样高），悬在用例上空；箭在同一刻里逐刻推到扎中为止，别的用例插不进来。
 */
public final class ArrowHeightGameTest {
    private static final double PART_HP = 100_000;
    private static final Map<String, List<String>> GROUPS = Map.of(
            "head", List.of("head", "neck"), "torso", List.of("chest", "abdomen", "pelvis"),
            "arms", List.of("left_upper_arm", "left_forearm", "left_hand",
                    "right_upper_arm", "right_forearm", "right_hand"),
            "legs", List.of("left_thigh", "left_lower_leg", "left_foot",
                    "right_thigh", "right_lower_leg", "right_foot"));
    private static final int SKY = 24;
    private static final double START = 2;
    private static final double SHIN = 0.4;
    private static final double CHEST = 1.1;
    private static final double BROW = 1.65;
    /** 蹲下只有一米五高，离地一米三已经过了肩线；站着还在胸口。 */
    private static final double CROUCH_AIM = 1.3;
    private static final double ARM_SIDE = 0.27;
    private static final double STRAIGHT_SPEED = 1.5;
    private static final int FLIGHT_LIMIT = 40;
    private static final int SIDE_SHOTS = 12;
    /** 四十五度往下扎：从前胸外半格起飞，进放大圈时高出落点三十厘米。 */
    private static final double STEEP_START = 0.9;
    private static final double STEEP_AIM = 1.3;
    private static final double STEEP_SPEED = 1;
    /** 飞过八刻，原版的命中边距放到最宽的三十厘米。 */
    private static final int WIDE_MARGIN_TICKS = 8;
    private static final double VANILLA_CLIMB = -123;
    private static final double POINT_ERROR = 0.01;
    private static final double SPEED_ERROR = 0.05;
    private static final double LEG_TOP = 0.45;
    private static final float VANILLA_SPREAD = 6;
    private static final int[] DISTANCES = {5, 8, 11, 14};
    private static final int SHOTS_EACH = 100;
    /** 比命中率时每个距离射一千箭：散布还是原版随机的，两遍之差的标准差约一个百分点，不看手气。 */
    private static final int COMPARED_SHOTS_EACH = 1000;
    /** 改前改后命中率最多差多少；真值约差两个点，不加散布时会差十个点。 */
    private static final double SAME_ACCURACY = 0.06;
    private static final double LEG_SIDE = 0.15;
    private static final double SOUTH = 0;
    private static final double NORTH = 180;
    /** 普通难度下躯干最少约四成，头最多约两成五。 */
    private static final double MOSTLY = 0.3;
    private static final double SOMETIMES = 0.35;
    private static final double EPSILON = 1e-3;
    private static final double SECOND_BEHIND = 1.5;
    private static final byte PIERCE_ONE = 1;
    private static final int HELMET_SHOTS = 3;
    private static final List<DamageEvent> EVENTS = new CopyOnWriteArrayList<>();

    static {
        // 只读提交后的事实，按目标筛出本用例的记录。
        VanillaDamageFabric.registerDamageObserver(EVENTS::add);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowsHurtTheBandTheyStickIn(GameTestHelper context) {
        // 射手偏头、躯干的权重不再作数：扎腿伤腿、扎胸伤躯干、扎眉心伤头、扎身侧伤手臂。
        var target = dummy(context, 0);
        var shooter = shooter(context, EntityTypes.SKELETON, target, START);
        expect(context, "legs", straight(context, target, shooter, SHIN, 0), "小腿");
        expect(context, "torso", straight(context, target, shooter, CHEST, 0), "胸口");
        expect(context, "head", straight(context, target, shooter, BROW, 0), "眉心");
        expect(context, "arms", straight(context, target, shooter, CHEST, ARM_SIDE), "身侧");
        target.setPose(Pose.CROUCHING);
        target.refreshDimensions();
        expect(context, "head", straight(context, target, shooter, CROUCH_AIM, 0), "蹲下后离地一米三");
        target.setPose(Pose.STANDING);
        target.refreshDimensions();
        expect(context, "torso", straight(context, target, shooter, CROUCH_AIM, 0), "站着离地一米三");
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowsHurtTheSideTheyStickIn(GameTestHelper context) {
        // 左右照目标自己的左右手：脸朝南时东边是左，转过身来东边就是右。
        var target = dummy(context, 0);
        for (double yaw : List.of(SOUTH, NORTH)) {
            target.snapTo(target.getX(), target.getY(), target.getZ(), (float) yaw, 0);
            target.setYBodyRot((float) yaw);
            for (int east : List.of(1, -1)) {
                String side = (yaw == SOUTH) == (east > 0) ? "left_" : "right_";
                for (int shot = 0; shot < SIDE_SHOTS; shot++) {
                    expectSide(context, side, straight(context, target, null, SHIN, east * LEG_SIDE), "腿");
                    expectSide(context, side, straight(context, target, null, CHEST, east * ARM_SIDE), "臂");
                }
            }
        }
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void observersSeeWhereTheArrowWentIn(GameTestHelper context) {
        // 观察方拿到的是身上那一点，不是箭实体的位置；拳脚打的没有这一项。
        var target = dummy(context, 0);
        target.setYBodyRot((float) NORTH);
        var event = straight(context, target, null, SHIN, LEG_SIDE).getFirst();
        var impact = event.impact().orElseThrow();
        var expected = new Vec3(target.getX() + LEG_SIDE, target.getY() + SHIN,
                target.getZ() - target.getBbWidth() / 2);
        context.assertTrue(impact.position().distanceTo(expected) < POINT_ERROR, "扎中点不对：" + impact.position());
        context.assertTrue(impact.flight().distanceTo(new Vec3(0, 0, STRAIGHT_SPEED)) < SPEED_ERROR,
                "扎中前的速度不对：" + impact.flight());
        context.assertTrue(impact.bodyYaw() == (float) NORTH, "身体朝向不对：" + impact.bodyYaw());
        double kneeDown = 1 - SHIN / (target.getBbHeight() * LEG_TOP);
        context.assertTrue(Math.abs(impact.down() - kneeDown) < POINT_ERROR, "腿上的高低不对：" + impact.down());
        int before = EVENTS.size();
        target.invulnerableTime = 0;
        target.hurtServer(context.getLevel(), context.getLevel().damageSources().generic(), 1);
        var plain = hits(target, before);
        context.assertTrue(plain.size() == 1 && plain.getFirst().impact().isEmpty(), "不是箭的伤害也带了扎中点");
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aTridentIsMeasuredWhereItsPathMeetsTheBody(GameTestHelper context) {
        // 原版给三叉戟的扎中点在放大一圈的箱子上；斜着往下扎进胸口的，进圈的那一点已经高过肩线。
        var target = dummy(context, 0);
        var trident = EntityTypes.TRIDENT.create(context.getLevel(), EntitySpawnReason.COMMAND);
        trident.setNoGravity(true);
        double front = target.getZ() - target.getBbWidth() / 2;
        trident.snapTo(target.getX(), target.getY() + STEEP_AIM + STEEP_START, front - STEEP_START, 0, 0);
        trident.setDeltaMovement(0, -STEEP_SPEED, STEEP_SPEED);
        trident.tickCount = WIDE_MARGIN_TICKS;
        expect(context, "torso", fly(context, target, trident), "斜着扎进胸口的三叉戟");
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void targetsWithoutAHumanBodyAreShotTheOldWay(GameTestHelper context) {
        // 没绑身体的原版生物：瞄准和散布都照原版；绑了人形身体的才改。
        var human = dummy(context, 0);
        var cow = context.spawn(EntityTypes.COW, 2, SKY, 6);
        cow.setNoGravity(true);
        var arrow = EntityTypes.ARROW.create(context.getLevel(), EntitySpawnReason.COMMAND);
        arrow.snapTo(human.getX(), human.getEyeY(), human.getZ() - DISTANCES[1], 0, 0);
        context.assertTrue(aim(arrow, cow) == VANILLA_CLIMB, "对着牛改了瞄准：" + aim(arrow, cow));
        context.assertTrue(ArrowImpacts.spread(arrow, cow, VANILLA_SPREAD) == VANILLA_SPREAD, "对着牛改了散布");
        context.assertTrue(aim(arrow, human) != VANILLA_CLIMB, "对着人没改瞄准");
        context.assertTrue(ArrowImpacts.spread(arrow, human, VANILLA_SPREAD) > VANILLA_SPREAD, "对着人没放宽散布");
        cow.discard();
        finish(context, human);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void arrowsWithoutAShooterFollowTheSameRule(GameTestHelper context) {
        // 发射器射出的箭没有射手，原先不落头颈；现在扎中头就伤头。
        var target = dummy(context, 0);
        expect(context, "head", straight(context, target, null, BROW, 0), "发射器扎眉心");
        expect(context, "legs", straight(context, target, null, SHIN, 0), "发射器扎小腿");
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void tridentsFollowTheSameRule(GameTestHelper context) {
        // 三叉戟有自己的命中代码，单独核一遍。
        var target = dummy(context, 0);
        var shooter = shooter(context, EntityTypes.DROWNED, target, START);
        for (var spot : Map.of("legs", SHIN, "torso", CHEST, "head", BROW).entrySet()) {
            var trident = EntityTypes.TRIDENT.create(context.getLevel(), EntitySpawnReason.COMMAND);
            trident.setOwner(shooter);
            var events = fly(context, target, launch(trident, target, spot.getValue(), 0));
            expect(context, spot.getKey(), events, "三叉戟离地 " + spot.getValue());
        }
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aPiercingArrowIsMeasuredOnEachTarget(GameTestHelper context) {
        // 一支穿透箭穿过两个人：前一个站着扎在胸口，后一个低半个身子，同一支箭扎在头上。
        var front = dummy(context, 0);
        var back = dummy(context, 0);
        back.snapTo(front.getX(), front.getY() + CHEST - BROW, front.getZ() + SECOND_BEHIND, 0, 0);
        var arrow = EntityTypes.ARROW.create(context.getLevel(), EntitySpawnReason.COMMAND);
        setPiercing(arrow);
        int before = EVENTS.size();
        launch(arrow, front, CHEST, 0);
        push(arrow, () -> hits(back, before).isEmpty());
        expect(context, "torso", hits(front, before), "穿透箭的前一个");
        expect(context, "head", hits(back, before), "穿透箭的后一个");
        back.discard();
        finish(context, front);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void theSwitchRestoresTheOldPick(GameTestHelper context) {
        // 关掉开关：扎在小腿上的箭照射手权重挑，骷髅几乎不挑腿，几十箭里总有落在别处的。
        var target = dummy(context, 0);
        var shooter = shooter(context, EntityTypes.SKELETON, target, START);
        withImpactHeight(false, () -> {
            var tally = new TreeMap<String, Integer>();
            for (int shot = 0; shot < SHOTS_EACH; shot++) {
                straight(context, target, shooter, SHIN, 0)
                        .forEach(event -> tally.merge(group(event), 1, Integer::sum));
            }
            context.assertTrue(tally.getOrDefault("legs", 0) < SHOTS_EACH / 2, "开关没关掉：" + tally);
        });
        finish(context, target);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void headShotsAreFullStrengthAndAHelmetHelps(GameTestHelper context) {
        // 射中头不限伤：和射中胸口同样的剂量；戴铁头盔的挨同一箭要轻。
        var bare = dummy(context, 0);
        var helmed = dummy(context, 2);
        helmed.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        double chest = average(context, bare, CHEST);
        double head = average(context, bare, BROW);
        double protectedHead = average(context, helmed, BROW);
        System.out.println(String.format(Locale.ROOT,
                "[arrow-height] 直射一箭（初速 %.1f）：胸口 %.2f，不戴头盔射头 %.2f，戴铁头盔射头 %.2f",
                STRAIGHT_SPEED, chest, head, protectedHead));
        context.assertTrue(Math.abs(chest - head) < EPSILON, "射中头的剂量和胸口不一样：" + head + " / " + chest);
        context.assertTrue(protectedHead < head, "戴了铁头盔没有减伤：" + protectedHead + " / " + head);
        helmed.discard();
        finish(context, bare);
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void skeletonsMostlyHitTheTorso(GameTestHelper context) {
        compare(context, EntityTypes.SKELETON, "骷髅", Items.BOW.getDefaultInstance());
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void straysMostlyHitTheTorso(GameTestHelper context) {
        compare(context, EntityTypes.STRAY, "流浪者", Items.BOW.getDefaultInstance());
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pillagersMostlyHitTheTorso(GameTestHelper context) {
        compare(context, EntityTypes.PILLAGER, "掠夺者", Items.CROSSBOW.getDefaultInstance());
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void drownedMostlyHitTheTorso(GameTestHelper context) {
        compare(context, EntityTypes.DROWNED, "溺尸", Items.TRIDENT.getDefaultInstance());
    }

    private static double aim(AbstractArrow arrow, LivingEntity target) {
        // 传一个不可能算出来的原版值，原样回来就是没改。
        return ArrowImpacts.climb(arrow, target, 0, DISTANCES[1], STRAIGHT_SPEED, VANILLA_CLIMB);
    }

    /** 同一种怪在四个距离连射，开关关掉（改前）和开着（改后）各一遍：命中率差不多，部位以躯干为主。 */
    private static <T extends Mob> void compare(GameTestHelper context, EntityType<T> type, String name,
                                                ItemStack weapon) {
        // 两遍各用一个靶子，免得几千箭把一个部位射光。
        var target = dummy(context, 0);
        var untouched = dummy(context, 2);
        var server = context.getLevel().getServer();
        Difficulty difficulty = context.getLevel().getDifficulty();
        // 散布随难度变，两遍都按普通难度射；同一刻里改回来，别的用例看不到。
        server.setDifficulty(Difficulty.NORMAL, true /* ignoreLock */);
        try {
            var before = new TreeMap<String, Integer>();
            withImpactHeight(false, () -> before.putAll(volley(context, type, untouched, weapon)));
            report(name + " 改前", before);
            withImpactHeight(true, () -> {
                var after = volley(context, type, target, weapon);
                report(name + " 改后", after);
                double change = (before.getOrDefault("miss", 0) - after.getOrDefault("miss", 0))
                        / (double) (COMPARED_SHOTS_EACH * DISTANCES.length);
                context.assertTrue(Math.abs(change) < SAME_ACCURACY,
                        name + " 的命中率变了：" + before + " → " + after);
                double hits = after.values().stream().mapToInt(Integer::intValue).sum() - after.getOrDefault("miss", 0);
                double torso = after.getOrDefault("torso", 0) / hits;
                double head = after.getOrDefault("head", 0) / hits;
                context.assertTrue(torso > MOSTLY && after.get("torso") > after.getOrDefault("legs", 0)
                        && after.get("torso") > after.getOrDefault("arms", 0), name + " 不是以躯干为主：" + after);
                context.assertTrue(head > 0 && head < SOMETIMES, name + " 射中头的份额不对：" + after);
            });
        } finally {
            server.setDifficulty(difficulty, true /* ignoreLock */);
        }
        untouched.discard();
        finish(context, target);
    }

    private static <T extends Mob> Map<String, Integer> volley(GameTestHelper context, EntityType<T> type,
                                                               LivingEntity target, ItemStack weapon) {
        // 走原版自己的出手方法，散布和初速都是真的；没扎中的记成 miss。
        var tally = new TreeMap<String, Integer>();
        for (int distance : DISTANCES) {
            var shooter = shooter(context, type, target, distance);
            for (int shot = 0; shot < COMPARED_SHOTS_EACH; shot++) {
                var held = weapon.copy();
                if (held.is(Items.CROSSBOW)) {
                    held.set(DataComponents.CHARGED_PROJECTILES,
                            ChargedProjectiles.ofNonEmpty(List.of(new ItemStack(Items.ARROW))));
                }
                shooter.setItemInHand(InteractionHand.MAIN_HAND, held);
                ((RangedAttackMob) shooter).performRangedAttack(target, 1 /* power */);
                var arrows = context.getLevel().getEntitiesOfClass(AbstractArrow.class,
                        shooter.getBoundingBox().inflate(START), arrow -> arrow.getOwner() == shooter);
                context.assertTrue(arrows.size() == 1, "没有射出唯一一支箭：" + arrows.size());
                var events = fly(context, target, arrows.getFirst());
                context.assertTrue(events.size() <= 1, "一支箭结算了几次：" + events.size());
                tally.merge(events.isEmpty() ? "miss" : group(events.getFirst()), 1, Integer::sum);
            }
        }
        return tally;
    }

    private static void report(String name, Map<String, Integer> tally) {
        // 供交付里的对照表用；份额只算扎中的。
        int hits = tally.values().stream().mapToInt(Integer::intValue).sum() - tally.getOrDefault("miss", 0);
        var line = new StringBuilder("[arrow-height] ").append(name).append("：扎中 ").append(hits);
        for (String group : List.of("head", "torso", "arms", "legs")) {
            line.append(String.format(Locale.ROOT, "，%s %.0f%%", group,
                    100.0 * tally.getOrDefault(group, 0) / Math.max(1, hits)));
        }
        System.out.println(line.append("，射空 ").append(tally.getOrDefault("miss", 0)));
    }

    private static double average(GameTestHelper context, LivingEntity target, double height) {
        // 直射的箭没有散布，剂量每次相同；多射几箭防偶发的满蓄加伤混进来。
        double total = 0;
        for (int shot = 0; shot < HELMET_SHOTS; shot++) {
            var events = straight(context, target, null, height, 0);
            context.assertTrue(events.size() == 1, "没扎中：" + height);
            total += events.getFirst().input().damageAfterEffects();
        }
        return total / HELMET_SHOTS;
    }

    private static List<DamageEvent> straight(GameTestHelper context, LivingEntity target, LivingEntity owner,
                                              double height, double side) {
        // 不受重力的箭平着飞，离地 height、离身体中线 side 的那一点就是扎中点。
        var arrow = EntityTypes.ARROW.create(context.getLevel(), EntitySpawnReason.COMMAND);
        arrow.setOwner(owner);
        return fly(context, target, launch(arrow, target, height, side));
    }

    private static AbstractArrow launch(AbstractArrow arrow, LivingEntity target, double height, double side) {
        // 从目标北边两格外往南射。
        arrow.setNoGravity(true);
        arrow.snapTo(target.getX() + side, target.getY() + height, target.getZ() - START, 0, 0);
        arrow.setDeltaMovement(0, 0, STRAIGHT_SPEED);
        return arrow;
    }

    private static List<DamageEvent> fly(GameTestHelper context, LivingEntity target, AbstractArrow arrow) {
        // 一箭一次结算；靶子的无敌帧每箭清掉，连射才箭箭作数。
        target.invulnerableTime = 0;
        int before = EVENTS.size();
        push(arrow, () -> hits(target, before).isEmpty() && arrow.getY() > target.getY() - START
                && arrow.getZ() < target.getZ() + START);
        return hits(target, before);
    }

    private static void push(AbstractArrow arrow, BooleanSupplier flying) {
        // 手动推进时补上存在刻数，原版的命中边距随它放宽。
        for (int tick = 0; tick < FLIGHT_LIMIT && !arrow.isRemoved() && flying.getAsBoolean(); tick++) {
            arrow.tickCount++;
            arrow.tick();
        }
        arrow.discard();
    }

    private static List<DamageEvent> hits(LivingEntity target, int from) {
        // 从第 from 条起、打在这个靶子上的结算。
        return EVENTS.subList(from, EVENTS.size()).stream().filter(event -> event.target() == target).toList();
    }

    private static void expect(GameTestHelper context, String group, List<DamageEvent> events, String what) {
        // 恰好一次结算，落在该落的组里。
        context.assertTrue(events.size() == 1, what + "：结算了 " + events.size() + " 次");
        context.assertTrue(group.equals(group(events.getFirst())),
                what + "：该伤「" + group + "」，实际「" + group(events.getFirst()) + "」");
    }

    private static void expectSide(GameTestHelper context, String side, List<DamageEvent> events, String what) {
        // 恰好一次结算，部位在这一侧。
        context.assertTrue(events.size() == 1, what + "：结算了 " + events.size() + " 次");
        context.assertTrue(part(events.getFirst()).startsWith(side),
                what + "：该伤 " + side + " 那一侧，实际 " + part(events.getFirst()));
    }

    private static String part(DamageEvent event) {
        // 每次结算恰好一个部位。
        return event.input().hit().orElseThrow().getPartId();
    }

    private static String group(DamageEvent event) {
        // 部位归到四组里。
        String part = part(event);
        return GROUPS.entrySet().stream().filter(entry -> entry.getValue().contains(part))
                .map(Map.Entry::getKey).findFirst().orElseThrow();
    }

    private static LivingEntity dummy(GameTestHelper context, int offsetX) {
        // 悬空、不动、部位血量足够厚，扛得住几百箭。
        var dummy = context.spawn(EntityTypes.MANNEQUIN, 2 + offsetX, SKY, 2);
        dummy.setNoGravity(true);
        dummy.snapTo(dummy.getX(), dummy.getY(), dummy.getZ(), 0, 0);
        dummy.setYBodyRot(0);
        bindHuman(dummy);
        return dummy;
    }

    private static <T extends Mob> T shooter(GameTestHelper context, EntityType<T> type, LivingEntity target,
                                             double distance) {
        // 射手不进世界，免得别的附属给它绑身体、上脑子；箭照样进世界。
        T shooter = type.create(context.getLevel(), EntitySpawnReason.COMMAND);
        shooter.snapTo(target.getX(), target.getY(), target.getZ() - distance, 0, 0);
        // 掠夺者的弩朝 getTarget() 射，没设目标就顺着脸的方向平射；原版新生物的头还带几度随机偏角，一并对正。
        shooter.setYHeadRot(0);
        shooter.setTarget(target);
        context.assertTrue(shooter.getTarget() == target, "射手没认下靶子");
        return shooter;
    }

    private static void finish(GameTestHelper context, LivingEntity target) {
        // 靶子撤掉再收尾，不留在半空。
        target.discard();
        context.succeed();
    }

    private static void setPiercing(AbstractArrow arrow) {
        // 原版只在造箭时设穿透，测试直接写。
        try {
            var method = AbstractArrow.class.getDeclaredMethod("setPierceLevel", byte.class);
            method.setAccessible(true);
            method.invoke(arrow, PIERCE_ONE);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 在服务器线程上临时换一份配置，跑完换回来；中途不让出线程，别的用例看不到。 */
    private static void withImpactHeight(boolean enabled, Runnable check) {
        var loader = FabricLoader.getInstance();
        String text;
        try (var input = DamagePreferences.class.getResourceAsStream("/meridian-vanilla-damage.toml")) {
            text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        var preferences = DamagePreferences.parse(
                text.replace("impact_height = true", "impact_height = " + enabled));
        if (preferences.arrowsByImpact() != enabled) {
            throw new IllegalStateException("随包配置里没有 impact_height = true");
        }
        var bridge = new VanillaDamageBridge(
                loader.getEntrypoints("meridian_health_host", BodyHealthHost.class), preferences,
                loader.getEntrypoints("meridian_damage_integration", BodyDamageIntegration.class));
        swap("preferences", preferences, () -> swap("bridge", bridge, check));
    }

    private static void swap(String name, Object value, Runnable check) {
        // 换一个静态字段，出错也换回来。
        try {
            Field field = VanillaDamageFabric.class.getDeclaredField(name);
            field.setAccessible(true);
            Object installed = field.get(null);
            field.set(null, value);
            try {
                check.run();
            } finally {
                field.set(null, installed);
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void bindHuman(LivingEntity entity) {
        // 人体十七个部位。
        var ids = new ArrayList<String>();
        List.of("head", "torso", "arms", "legs").forEach(group -> ids.addAll(GROUPS.get(group)));
        var parts = ids.stream()
                .map(id -> new Anatomy.PartDefinition(new Anatomy.PartId(id), id, PART_HP)).toList();
        var states = parts.stream().map(part -> new AnatomyState.Part(part.id(), PART_HP)).toList();
        DamageGameTest.register(new BodySnapshot(BodySnapshot.CURRENT_SCHEMA_VERSION,
                new BodyId(entity.getStringUUID()), new BodyTemplate.Reference(new DefinitionId("human:adult"), 1),
                new BodyStructure(parts, List.of(), List.of(), List.of(), List.of()), Realm.WANDERING_QI,
                states, List.of(), List.of(), List.of(), List.of(), new VitalityState(0, 1000, 0, false),
                new TimeCursor(new DefinitionId("test:world"), "epoch", 0), 0));
    }
}
