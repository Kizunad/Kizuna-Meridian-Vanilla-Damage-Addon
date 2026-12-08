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
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 摔落、饥饿、溺水这类没有攻击者的伤，不落到头和颈上（走查 K4：13 格摔下有 1/17 落到颈上，满心直接死）。 */
public final class NoAttackerAimGameTest {
    private static final int SAMPLES = 96;
    private static final double PART_HP = 100;
    private static final List<String> PARTS = List.of("head", "neck", "chest", "abdomen", "pelvis",
            "left_upper_arm", "left_forearm", "left_hand", "right_upper_arm", "right_forearm", "right_hand",
            "left_thigh", "left_lower_leg", "left_foot", "right_thigh", "right_lower_leg", "right_foot");
    private static final Set<String> VITAL = Set.of("head", "neck");
    private static final Set<String> LEGS = Set.of("left_thigh", "left_lower_leg", "left_foot",
            "right_thigh", "right_lower_leg", "right_foot");
    private static final Set<String> TRUNK = Set.of("chest", "abdomen", "pelvis");

    @GameTest
    public void unattributedDamageNeverLandsOnHeadOrNeck(GameTestHelper context) {
        var target = context.spawn(EntityTypes.COW, 2, 2, 2);
        bindHuman(target);
        var sources = context.getLevel().damageSources();
        Map<String, DamageSource> cases = Map.of(
                "fall", sources.fall(), "hot_floor", sources.hotFloor(), "starve", sources.starve(),
                "drown", sources.drown(), "magic", sources.magic(), "in_fire", sources.inFire(),
                "cactus", sources.cactus());
        for (var entry : cases.entrySet()) {
            var hits = sample(target, entry.getValue());
            context.assertTrue(hits.size() == SAMPLES, entry.getKey() + " 选不出部位：" + hits);
            context.assertTrue(hits.stream().noneMatch(VITAL::contains),
                    entry.getKey() + " 落到了头颈：" + hits);
        }
        context.assertTrue(LEGS.containsAll(sample(target, sources.fall())), "摔落没有落在腿脚上");
        context.assertTrue(LEGS.containsAll(sample(target, sources.hotFloor())), "烫脚的地面没有落在腿脚上");
        context.assertTrue(TRUNK.containsAll(sample(target, sources.starve())), "饥饿没有落在胸腹盆上");
        context.assertTrue(TRUNK.containsAll(sample(target, sources.drown())), "溺水没有落在胸腹盆上");
        context.succeed();
    }

    private static List<String> sample(LivingEntity target, DamageSource source) {
        var hits = new ArrayList<String>();
        for (int i = 0; i < SAMPLES; i++) {
            VanillaDamageFabric.aimedPart(target, source).ifPresent(hits::add);
        }
        return hits;
    }

    private static void bindHuman(LivingEntity entity) {
        // 人体十七个部位，各部位满血；只验证选点，不真扣血。
        var parts = PARTS.stream()
                .map(id -> new Anatomy.PartDefinition(new Anatomy.PartId(id), id, PART_HP)).toList();
        var states = parts.stream().map(part -> new AnatomyState.Part(part.id(), PART_HP)).toList();
        DamageGameTest.register(new BodySnapshot(BodySnapshot.CURRENT_SCHEMA_VERSION,
                new BodyId(entity.getStringUUID()), new BodyTemplate.Reference(new DefinitionId("human:adult"), 1),
                new BodyStructure(parts, List.of(), List.of(), List.of(), List.of()), Realm.WANDERING_QI,
                states, List.of(), List.of(), List.of(), List.of(), new VitalityState(0, 1000, 0, false),
                new TimeCursor(new DefinitionId("test:world"), "epoch", 0), 0));
    }
}
