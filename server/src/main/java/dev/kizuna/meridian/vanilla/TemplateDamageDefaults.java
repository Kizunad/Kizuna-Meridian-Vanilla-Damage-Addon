package dev.kizuna.meridian.vanilla;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.tomlj.Toml;
import org.tomlj.TomlTable;

/**
 * 附属登记的伤害默认值，服主配置里写了的整段优先。两类：
 * <ul>
 *   <li>模板的四段（护甲覆盖、解剖分组、守式、瞄准），外加可省的护甲回退段。可以照随包里某个模板整套借用（部位 ID 相同的派生模板），
 *       也可以由附属自带一份 TOML（部位是自己的，比如四足兽）；自带的哪段没写，这个模板就没有那段。</li>
 *   <li>攻击者的分组权重：附属新加的生物作为攻击者时打哪儿。</li>
 * </ul>
 */
public final class TemplateDamageDefaults {
    private static final List<String> SECTIONS = List.of("armor.coverage", "anatomies", "guard", "aims");
    private static final List<String> OPTIONAL_SECTIONS = List.of("armor.fallback");
    private static final List<String> OWN_SECTIONS = List.of(
            "armor.coverage", "armor.fallback", "anatomies", "guard", "aims", "muscle");
    private static final Set<String> OWN_ROOTS = Set.of("armor", "anatomies", "guard", "aims", "muscle");
    private static final double MAX_WEIGHT = 1000;
    private final Map<String, Map<String, TomlTable>> additions = new HashMap<>();
    private final Map<String, Map<String, Double>> attackers = new HashMap<>();

    /** 照随包模板 {@code source} 的四段整套借用；部位 ID 和来源相同的派生模板（傀儡、尸身）用这个。 */
    public void register(String template, String source) {
        if (template == null || template.isBlank() || source == null || source.isBlank()) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT);
        }
        var bundled = DamagePreferences.bundled();
        var sections = new HashMap<String, TomlTable>();
        for (String section : SECTIONS) {
            var table = bundled.getTable(section).getTable(List.of(source));
            if (table == null) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + source);
            }
            sections.put(section, table);
        }
        for (String section : OPTIONAL_SECTIONS) {
            var optional = bundled.getTable(section);
            var table = optional == null ? null : optional.getTable(List.of(source));
            if (table != null) {
                sections.put(section, table);
            }
        }
        add(template, sections);
    }

    /**
     * 附属自带一份默认表，部位是模板自己的。{@code toml} 的段名不带模板 ID，例如
     * <pre>
     * [anatomies]
     * head = ["head"]
     * legs = ["front_left_leg", "hind_left_leg"]
     * [aims]
     * head_neck = ["head", "neck"]
     * </pre>
     * 可写的段：{@code anatomies}（必写）、{@code aims}、{@code guard}、{@code armor.coverage}、{@code armor.fallback}（写了就得同时写 coverage），
     * 以及 {@code muscle}（本模板的出手肌肉：tissue_tag、left_parts、right_parts、leg_tissue_tag、left_leg、right_leg，
     * 同服主的 {@code [muscle.templates."模板"]}）；没写的段这个模板就没有，muscle 没写就用全局人体那份。
     * 内容和服主配置同一套校验，在伤害配置安装时进行。
     */
    public void registerTables(String template, String toml) {
        if (template == null || template.isBlank() || toml == null) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT);
        }
        var parsed = Toml.parse(toml);
        if (parsed.hasErrors()) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + template + ": "
                    + parsed.errors());
        }
        for (String key : parsed.keySet()) {
            if (!OWN_ROOTS.contains(key)) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + template
                        + ": " + key);
            }
        }
        var armor = parsed.getTable("armor");
        if (armor != null && !armor.keySet().equals(Set.of("coverage"))
                && !armor.keySet().equals(Set.of("coverage", "fallback"))) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + template + ": armor");
        }
        var sections = new HashMap<String, TomlTable>();
        for (String section : OWN_SECTIONS) {
            Object value = parsed.get(section);
            if (value == null) {
                continue;
            }
            if (!(value instanceof TomlTable table)) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + template
                        + ": " + section);
            }
            sections.put(section, table);
        }
        if (!sections.containsKey("anatomies")) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + template
                    + ": anatomies");
        }
        add(template, sections);
    }

    /** 附属的生物作为攻击者时各分组的权重（组名对上受击模板的 anatomies 组名，另有 other）。服主配置写了这个生物就整条用服主的。 */
    public void registerAttacker(String entityId, Map<String, Double> weights) {
        if (entityId == null || entityId.isBlank() || weights == null || weights.isEmpty()) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACKER_PROFILE + ": " + entityId);
        }
        var copy = new LinkedHashMap<String, Double>();
        weights.forEach((group, weight) -> {
            if (group == null || group.isBlank() || weight == null || !Double.isFinite(weight) || weight < 0
                    || weight > MAX_WEIGHT) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.WEIGHT + ": " + entityId + "/" + group);
            }
            copy.put(group, weight);
        });
        if (attackers.putIfAbsent(entityId, Map.copyOf(copy)) != null) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACKER_PROFILE + ": " + entityId);
        }
    }

    private void add(String template, Map<String, TomlTable> sections) {
        if (additions.putIfAbsent(template, Map.copyOf(sections)) != null) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.TEMPLATE_DEFAULT + ": " + template);
        }
    }

    Map<String, TomlTable> tables(TomlTable configured, String section, String error) {
        // 可省段的来源没写就不继承，配置文件没写（configured 为空）只剩继承；必备段在登记时已确认来源有。
        var tables = new HashMap<String, TomlTable>();
        additions.forEach((template, defaults) -> {
            var table = defaults.get(section);
            if (table != null) {
                tables.put(template, table);
            }
        });
        if (configured == null) {
            return tables;
        }
        for (String template : configured.keySet()) {
            if (!(configured.get(List.of(template)) instanceof TomlTable table)) {
                throw VanillaDamageErrors.invalidConfig(error + ": " + template);
            }
            tables.put(template, table);
        }
        return tables;
    }

    Map<String, Map<String, Double>> attackers() {
        return Map.copyOf(attackers);
    }
}
