package dev.kizuna.meridian.vanilla;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.tomlj.TomlTable;

/**
 * 0.1.0 以后新加的分组，旧配置文件里没有：读取时用随包默认的那一组，只在内存里补，不写回文件。
 * 写了就以文件为准，写成空数组就是不要这一组。
 */
final class BundledGroups {
    /** 0.1.0 之后加进 aims 的组；更早就有的组（head_neck）缺了是服主删的，不补。 */
    private static final List<String> LATER_AIMS = List.of("trunk", "unattributed");
    private static final String ARMS = "arms";

    private final TomlTable bundled = DamagePreferences.bundled();
    private final List<String> used = new ArrayList<>();

    /** 用了随包默认的组，按配置里的写法列出，供宿主记日志。 */
    List<String> used() {
        return List.copyOf(used);
    }

    Map<String, Map<String, List<String>>> aims(Map<String, Map<String, List<String>>> configured,
                                                Map<String, Map<String, List<String>>> anatomies) {
        // 缺了这两组，没有攻击者的伤（烧、饿、淹、仙人掌、魔法）会退回全身等概率，头颈也会中。
        var completed = new HashMap<>(configured);
        TomlTable templates = bundled.getTable("aims");
        for (String template : templates.keySet()) {
            var groups = new HashMap<>(configured.getOrDefault(template, Map.of()));
            TomlTable defaults = templates.getTable(List.of(template));
            for (String group : LATER_AIMS) {
                // 瞄准组缺了会去 anatomies 找同名组，服主在那边定义过就照服主的。
                boolean definedByServer = groups.containsKey(group)
                        || anatomies.getOrDefault(template, Map.of()).containsKey(group);
                var parts = defaults.getArray(group);
                if (definedByServer || parts == null) {
                    continue;
                }
                groups.put(group, parts.toList().stream().map(String.class::cast).toList());
                used.add("aims.\"" + template + "\"." + group);
            }
            completed.put(template, Map.copyOf(groups));
        }
        return Map.copyOf(completed);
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
