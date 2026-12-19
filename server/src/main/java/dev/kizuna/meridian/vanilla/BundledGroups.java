package dev.kizuna.meridian.vanilla;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.tomlj.TomlTable;

/**
 * 0.1.0 以后新加的分组，旧配置文件里没有：读取时用随包默认的那一组，只在内存里补，不写回文件。
 * 写了就以文件为准，写成空数组就是不要这一组。
 * 颈原先随包算在躯干组，后来归了头组：文件里头、躯干两组还是当时导出的原样，就按现在的随包默认读。
 * 格挡原先只护头和躯干，后来加了手臂：文件里覆盖组还是当时导出的原样，也按现在的随包默认读。
 */
final class BundledGroups {
    /** 0.1.0 之后加进 aims 的组；更早就有的组（head_neck）缺了是服主删的，不补。 */
    private static final List<String> LATER_AIMS = List.of("head", "trunk", "unattributed");
    /** 颈还算躯干时随包导出的头、躯干两组。 */
    private static final Map<String, List<String>> NECK_IN_TORSO = Map.of(
            "head", List.of("head"), "torso", List.of("neck", "chest", "abdomen", "pelvis"));
    private static final String ARMS = "arms";
    /** 格挡还只护头和躯干时随包导出的覆盖组。 */
    private static final List<String> HEAD_AND_TORSO = List.of("head", "torso");

    private final TomlTable bundled = DamagePreferences.bundled();
    private final List<String> used = new ArrayList<>();

    /** 用了随包默认的组，按配置里的写法列出，供宿主记日志。 */
    List<String> used() {
        return List.copyOf(used);
    }

    Map<String, Map<String, List<String>>> anatomies(Map<String, Map<String, List<String>>> configured) {
        // 两组都和当时导出的一字不差才换；服主改过其中一组，就整张照文件。
        var completed = new HashMap<>(configured);
        for (String template : bundled.getTable("anatomies").keySet()) {
            var groups = new HashMap<>(configured.getOrDefault(template, Map.of()));
            if (!groups.entrySet().containsAll(NECK_IN_TORSO.entrySet())) {
                continue;
            }
            for (String group : NECK_IN_TORSO.keySet().stream().sorted().toList()) {
                groups.put(group, bundledParts("anatomies", template, group).orElseThrow());
                used.add("anatomies.\"" + template + "\"." + group);
            }
            completed.put(template, Map.copyOf(groups));
        }
        return Map.copyOf(completed);
    }

    private Optional<List<String>> bundledParts(String section, String template, String group) {
        // 随包文件里这一组的部位；没有这一组返回空。
        return Optional.ofNullable(bundled.getTable(section).getTable(List.of(template)))
                .map(groups -> groups.getArray(group))
                .map(parts -> parts.toList().stream().map(String.class::cast).toList());
    }

    Map<String, Map<String, List<String>>> aims(Map<String, Map<String, List<String>>> configured,
                                                Map<String, Map<String, List<String>>> anatomies) {
        // 缺了 trunk、unattributed，没有攻击者的伤（烧、饿、淹、仙人掌、魔法）会退回全身等概率，头颈也会中；
        // 缺了 head，瞄头的招式会用含颈的头组，落到颈上。
        var completed = new HashMap<>(configured);
        TomlTable templates = bundled.getTable("aims");
        for (String template : templates.keySet()) {
            var groups = new HashMap<>(configured.getOrDefault(template, Map.of()));
            for (String group : LATER_AIMS) {
                // 瞄准组缺了会去 anatomies 找同名组，服主在那边定义过（和随包的不同）就照服主的。
                var anatomy = Optional.ofNullable(anatomies.getOrDefault(template, Map.of()).get(group));
                boolean definedByServer = groups.containsKey(group)
                        || anatomy.isPresent() && !anatomy.equals(bundledParts("anatomies", template, group));
                var parts = bundledParts("aims", template, group);
                if (definedByServer || parts.isEmpty()) {
                    continue;
                }
                groups.put(group, parts.get());
                used.add("aims.\"" + template + "\"." + group);
            }
            completed.put(template, Map.copyOf(groups));
        }
        return Map.copyOf(completed);
    }

    List<String> guardCovers(String template, List<String> configured, Map<String, List<String>> anatomy) {
        // 只换随包里有守式的模板，且文件里写的和旧版导出一字不差；附属自带的模板、服主改过的都照写的。
        // 服主在解剖表里删了或清空了新加的组，补进去会过不了校验，也照写的。
        Optional<List<String>> bundledCovers = Optional.ofNullable(bundled.getTable("guard"))
                .map(guards -> guards.getTable(List.of(template)))
                .map(guard -> guard.getArray("covers"))
                .map(parts -> parts.toList().stream().map(String.class::cast).toList());
        if (bundledCovers.isEmpty() || !configured.equals(HEAD_AND_TORSO) || bundledCovers.get().equals(configured)
                || bundledCovers.get().stream().anyMatch(group -> anatomy.getOrDefault(group, List.of()).isEmpty())) {
            return configured;
        }
        used.add("guard.\"" + template + "\".covers");
        return bundledCovers.get();
    }

    void arms(Map<String, TomlTable> tables, Map<String, Map<String, ArmorRules.Slot>> coverage,
              Map<String, Map<String, ArmorRules.Slot>> fallback) {
        // 旧配置把上臂写在 chest 里，臂甲和护肩永远问不到上臂。改归「臂」，原来写的槽留作没穿臂甲时的回退，
        // 原版护甲的保护范围因此和文件里写的完全一样。整张覆盖表都没有的模板是服主删的，不补。
        TomlTable templates = bundled.getTable("armor.coverage");
        for (String template : templates.keySet()) {
            TomlTable table = tables.get(template);
            var arms = templates.getTable(List.of(template)).getArray(ARMS);
            if (table == null || arms == null || table.contains(List.of(ARMS))) {
                continue;
            }
            var slots = new HashMap<>(coverage.get(template));
            var replacements = new HashMap<>(fallback.getOrDefault(template, Map.of()));
            for (Object part : arms.toList()) {
                ArmorRules.Slot previous = slots.put((String) part, ArmorRules.Slot.ARMS);
                if (previous != null) {
                    replacements.putIfAbsent((String) part, previous);
                }
            }
            coverage.put(template, Map.copyOf(slots));
            fallback.put(template, Map.copyOf(replacements));
            used.add("armor.coverage.\"" + template + "\"." + ARMS);
        }
    }
}
