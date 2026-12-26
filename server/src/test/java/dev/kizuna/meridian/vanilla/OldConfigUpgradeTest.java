package dev.kizuna.meridian.vanilla;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** 0.1.0 导出的 meridian-vanilla-damage.toml 没有 trunk、unattributed、arms、armor.fallback，缺的组按随包默认，文件不动。 */
public class OldConfigUpgradeTest {
    private static final String HUMAN = "human:adult";
    private static final String NO_ATTACKER = "minecraft:unknown";
    private static final String ZOMBIE = "minecraft:zombie";
    private static final String OLD_HEAD_NECK = "head_neck = [\"head\", \"neck\"]";

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void theOldExportGetsTheLaterGroupsAndStaysUntouched() throws IOException {
        String old = oldExport();
        DamagePreferences preferences = load(old);

        assertEquals(List.of("anatomies.\"human:adult\".head", "anatomies.\"human:adult\".torso",
                "aims.\"human:adult\".head", "aims.\"human:adult\".trunk", "aims.\"human:adult\".unattributed",
                "armor.coverage.\"human:adult\".arms", "guard.\"human:adult\".covers"), preferences.bundledGroups());
        var body = human("head", "neck", "chest", "abdomen", "pelvis", "left_hand", "right_foot");
        assertEquals(Set.of("chest", "abdomen", "pelvis", "left_hand", "right_foot"),
                preferences.weights(body, NO_ATTACKER, "unattributed").keySet());
        assertEquals(Set.of("chest", "abdomen", "pelvis"), preferences.weights(body, NO_ATTACKER, "trunk").keySet());

        // 颈从躯干组挪到头组，选点和新装的服一致；瞄头的照旧只打头。
        DamagePreferences current = DamagePreferences.parse(bundled());
        for (String aim : List.of("torso", "head", "head_neck", "arms", "legs")) {
            assertEquals(aim, current.weights(body, ZOMBIE, aim), preferences.weights(body, ZOMBIE, aim));
        }
        assertEquals(Set.of("chest", "abdomen", "pelvis"), preferences.weights(body, ZOMBIE, "torso").keySet());
        assertEquals(Set.of("head"), preferences.weights(body, ZOMBIE, "head").keySet());
        assertEquals(current.weights(body, ZOMBIE), preferences.weights(body, ZOMBIE));

        // 旧文件没有 [arrows]，箭照新装的服按扎中的高度定部位；写了 false 就关掉，写错了不开服。
        assertTrue(preferences.arrowsByImpact());
        assertFalse(DamagePreferences.parse(old + "\n[arrows]\nimpact_height = false\nextra_spread = 0\n")
                .arrowsByImpact());
        assertEquals(current.extraArrowSpread(), preferences.extraArrowSpread(), 0);
        assertTrue(current.extraArrowSpread() > 0);
        for (String broken : List.of("arrows = 1\n" + old, old + "\n[arrows]\nimpact_height = 1\n",
                old + "\n[arrows]\nimpact_height = true\nextra_spread = -1\n",
                old + "\n[arrows]\n")) {
            assertThrows(IllegalArgumentException.class, () -> DamagePreferences.parse(broken));
        }

        // 归属和新装的服一致：上臂问臂甲，没有才轮到胸甲；前臂和手只认臂甲。
        ArmorRules fresh = DamagePreferences.parse(bundled()).armor();
        for (String part : List.of("head", "neck", "chest", "abdomen", "pelvis", "left_upper_arm", "right_upper_arm",
                "left_forearm", "right_hand", "left_thigh", "right_foot")) {
            assertEquals(part, fresh.coveredSlot(HUMAN, part), preferences.armor().coveredSlot(HUMAN, part));
            assertEquals(part, fresh.fallbackSlot(HUMAN, part), preferences.armor().fallbackSlot(HUMAN, part));
        }

        // 格挡覆盖也和新装的服一致：护头、躯干和手臂，腿不护。
        var guardBody = human("neck", "pelvis", "left_upper_arm", "right_forearm", "left_hand", "right_thigh");
        for (String part : List.of("neck", "pelvis", "left_upper_arm", "right_forearm", "left_hand", "right_thigh")) {
            DamagePreferences currentGuard = DamagePreferences.parse(bundled());
            assertEquals(part, currentGuard.guard().covers(HUMAN, currentGuard.anatomyGroup(guardBody, part)),
                    preferences.guard().covers(HUMAN, preferences.anatomyGroup(guardBody, part)));
        }
        assertTrue(preferences.guard().covers(HUMAN, preferences.anatomyGroup(guardBody, "left_upper_arm")));
    }

    @Test
    public void theCurrentExportNeedsNothing() throws IOException {
        assertEquals(List.of(), load(bundled()).bundledGroups());
    }

    @Test
    public void whatTheServerWroteWins() throws IOException {
        // 空数组是「不要这组」；anatomies 里自己定义的同名组照用；自己挪过的护甲归属变成回退槽，保护范围不变。
        String edited = oldExport()
                .replace(OLD_HEAD_NECK, OLD_HEAD_NECK + "\nunattributed = []")
                .replace("torso = [\"neck\", \"chest\", \"abdomen\", \"pelvis\"]",
                        "torso = [\"neck\", \"chest\", \"abdomen\"]\ntrunk = [\"pelvis\"]")
                .replace("head = [\"head\", \"neck\"]\nchest", "head = [\"head\", \"neck\", \"left_hand\"]\nchest");
        DamagePreferences preferences = load(edited);

        assertEquals(List.of("armor.coverage.\"human:adult\".arms", "guard.\"human:adult\".covers"),
                preferences.bundledGroups());
        var body = human("head", "neck", "chest", "pelvis");
        assertEquals(Set.of("head", "neck", "chest", "pelvis"),
                preferences.weights(body, NO_ATTACKER, "unattributed").keySet());
        assertEquals(Map.of("pelvis", 1.0), preferences.weights(body, NO_ATTACKER, "trunk"));
        // 躯干组服主改过，颈就留在他写的那一组。
        assertEquals(Set.of("neck", "chest"), preferences.weights(body, NO_ATTACKER, "torso").keySet());
        assertEquals(Set.of("head"), preferences.weights(body, NO_ATTACKER, "head").keySet());
        assertEquals(Optional.of(ArmorRules.Slot.HEAD), preferences.armor().fallbackSlot(HUMAN, "left_hand"));

        // 臂写成空数组：上臂照旧直接归胸甲。整张人体覆盖表删掉：仍旧什么都不保护。
        String noArms = oldExport().replace("[armor.coverage.\"human:adult\"]",
                "[armor.coverage.\"human:adult\"]\narms = []");
        assertEquals(Optional.of(ArmorRules.Slot.CHEST), load(noArms).armor().coveredSlot(HUMAN, "left_upper_arm"));
        String otherTemplate = oldExport().replace("[armor.coverage.\"human:adult\"]", "[armor.coverage.\"test:other\"]");
        assertTrue(load(otherTemplate).armor().coveredSlot(HUMAN, "left_forearm").isEmpty());
    }

    private DamagePreferences load(String text) throws IOException {
        // 走真正的读文件入口，并核对读完一个字节都没改。
        Path file = temporary.newFile().toPath();
        Files.writeString(file, text);
        DamagePreferences preferences = DamagePreferences.load(file);
        assertEquals(text, Files.readString(file));
        return preferences;
    }

    private static BodySnapshot human(String... parts) {
        // 选点只看模板和部位，其余身体数据用不到。
        var body = BodySnapshot.newBuilder();
        body.getTemplateBuilder().setId(HUMAN);
        for (String part : parts) {
            body.addPartStatesBuilder().setId(part);
        }
        return body.build();
    }

    private static String oldExport() throws IOException {
        return resource("/config-0.1.0/meridian-vanilla-damage.toml");
    }

    private static String bundled() throws IOException {
        return resource("/meridian-vanilla-damage.toml");
    }

    private static String resource(String name) throws IOException {
        try (var input = OldConfigUpgradeTest.class.getResourceAsStream(name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
