package dev.kizuna.meridian.vanilla;

import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 怪物偏好只决定选点，内部连带伤与死亡阈值交给生物内容包。 */
public final class DamagePreferences {
    private static final double MAX_CONFIG_VALUE = 1000;
    private static final double MAX_EXTRA_SPREAD = 100;
    private static final Set<String> HUMANOID_GROUPS = Set.of("head", "torso", "arms", "legs");
    private final double hpPerVanillaHp;
    private final Map<String, Map<String, List<String>>> anatomies;
    private final Map<String, Map<String, List<String>>> aims;
    private final Map<String, Map<String, Double>> attackers;
    private final ArmorRules armor;
    private final boolean attackEffectsEnabled;
    private final double maxExtraRatio;
    private final MuscleRules muscle;
    private final StaggerRules stagger;
    private final GuardRules guard;
    private final ArrowRules arrows;
    private final List<String> bundledGroups;

    private DamagePreferences(double hpPerVanillaHp, TargetGroups groups,
                              Map<String, Map<String, Double>> attackers, ArmorRules armor,
                              CombatSettings combat, List<String> bundledGroups) {
        // 配置在启动时固定，实际选点仍按每次伤害时的身体模块与 HP 计算。
        this.hpPerVanillaHp = hpPerVanillaHp;
        this.anatomies = groups.anatomies();
        this.aims = groups.aims();
        this.attackers = Map.copyOf(attackers);
        this.armor = armor;
        AttackSettings attack = combat.attack();
        this.attackEffectsEnabled = attack.enabled();
        this.maxExtraRatio = attack.maxExtraRatio();
        this.muscle = combat.muscle();
        this.stagger = combat.stagger();
        this.guard = combat.guard();
        this.arrows = combat.arrows();
        this.bundledGroups = bundledGroups;
    }

    public static DamagePreferences load(Path path) {
        return load(path, new TemplateDamageDefaults());
    }

    public static DamagePreferences load(Path path, TemplateDamageDefaults defaults) {
        // 首次启动导出可编辑默认值；以后读取已有配置，不在世界加载时重写玩家调整。
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.toAbsolutePath().getParent());
                try (InputStream input = DamagePreferences.class.getResourceAsStream("/meridian-vanilla-damage.toml")) {
                    if (input == null) {
                        throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.DEFAULT_RESOURCE);
                    }
                    Files.copy(input, path);
                }
            }
            return parse(Files.readString(path), defaults);
        } catch (IOException failure) {
            throw VanillaDamageErrors.configReadFailed(failure);
        }
    }

    public static DamagePreferences parse(String text) {
        return parse(text, new TemplateDamageDefaults());
    }

    private static DamagePreferences parse(String text, TemplateDamageDefaults defaults) {
        // TOML 仅作本地配置；跨附属交换仍使用框架的 protoc 消息。
        var config = Toml.parse(text);
        if (config.hasErrors()) {
            throw VanillaDamageErrors.invalidConfig(config.errors().toString());
        }
        Object configuredScale = config.get("hp_per_vanilla_hp");
        if (!(configuredScale instanceof Number scaleNumber)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.SCALE);
        }
        double scale = scaleNumber.doubleValue();
        if (!Double.isFinite(scale) || scale <= 0 || scale > MAX_CONFIG_VALUE) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.SCALE);
        }
        var bundledGroups = new BundledGroups();
        var anatomies = bundledGroups.anatomies(parseAnatomies(config, defaults));
        TomlTable aimTable = configTable(config, "aims", VanillaDamageErrors.AIMS);
        var aims = bundledGroups.aims(parsePartTables(defaults.tables(aimTable, "aims", VanillaDamageErrors.AIMS),
                PartGrouping.OVERLAPPING), anatomies);
        var groups = new TargetGroups(anatomies, aims);
        var attackers = parseAttackers(config, defaults);
        var armorTable = configTable(config, "armor", VanillaDamageErrors.ARMOR_COVERAGE);
        ArmorRules armor = ArmorRules.parse(armorTable, defaults, bundledGroups);
        CombatSettings combat = parseCombatSettings(config, anatomies, defaults, bundledGroups);
        return new DamagePreferences(scale, groups, attackers, armor, combat, bundledGroups.used());
    }

    private static CombatSettings parseCombatSettings(TomlTable config,
                                                       Map<String, Map<String, List<String>>> anatomies,
                                                       TemplateDamageDefaults defaults, BundledGroups bundledGroups) {
        AttackSettings attack = parseAttackSettings(config);
        TomlTable muscleTable = configTable(config, "muscle", VanillaDamageErrors.MUSCLE);
        Object templateValue = muscleTable.get("templates");
        if (templateValue != null && !(templateValue instanceof TomlTable)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.MUSCLE + ": templates");
        }
        TomlTable configuredTemplates = templateValue == null ? Toml.parse("") : (TomlTable) templateValue;
        MuscleRules muscle = MuscleRules.parse(muscleTable,
                defaults.tables(configuredTemplates, "muscle", VanillaDamageErrors.MUSCLE));
        StaggerRules stagger = StaggerRules.parse(configTable(config, "stagger", VanillaDamageErrors.STAGGER));
        GuardRules guard = parseGuard(config, anatomies, defaults, bundledGroups);
        return new CombatSettings(attack, muscle, stagger, guard, parseArrows(config));
    }

    private static ArrowRules parseArrows(TomlTable config) {
        // 旧配置文件没有这一节，按随包默认（开）读，不改写文件。
        TomlTable arrows = configTable(config, "arrows", VanillaDamageErrors.ARROWS);
        if (!(arrows.get("impact_height") instanceof Boolean enabled)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ARROWS);
        }
        if (!(arrows.get("extra_spread") instanceof Number number)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ARROWS);
        }
        double spread = number.doubleValue();
        if (!Double.isFinite(spread) || spread < 0 || spread > MAX_EXTRA_SPREAD) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ARROWS);
        }
        return new ArrowRules(enabled, spread);
    }

    private static Map<String, Map<String, List<String>>> parseAnatomies(TomlTable config,
                                                                            TemplateDamageDefaults defaults) {
        // 身体模板声明分组；同一部位只能属于一个组，改造新增的部位归 other。
        Object anatomyValue = config.get("anatomies");
        if (anatomyValue == null) {
            return parsePartTables(defaults.tables(Toml.parse(""), "anatomies", VanillaDamageErrors.ANATOMIES),
                    PartGrouping.DISJOINT);
        }
        if (!(anatomyValue instanceof TomlTable anatomyTable)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ANATOMIES);
        }
        return parsePartTables(defaults.tables(anatomyTable, "anatomies", VanillaDamageErrors.ANATOMIES),
                PartGrouping.DISJOINT);
    }

    private static Map<String, Map<String, List<String>>> parsePartTables(Map<String, TomlTable> templates,
                                                                         PartGrouping grouping) {
        // 偏好分组互斥，瞄准分组可以重叠；两者共用部位数组的结构校验。
        var tables = new HashMap<String, Map<String, List<String>>>();
        templates.forEach((id, groups) -> tables.put(id, parsePartGroups(groups, grouping)));
        return Map.copyOf(tables);
    }

    private static Map<String, List<String>> parsePartGroups(TomlTable groups, PartGrouping grouping) {
        // 偏好跨组核对唯一性，瞄准只在组内核对；保存组内部位顺序以保持随机选点行为。
        var partGroups = new LinkedHashMap<String, List<String>>();
        var disjointParts = new HashSet<String>();
        for (String group : groups.keySet()) {
            HashSet<String> usedParts;
            if (grouping == PartGrouping.DISJOINT) {
                usedParts = disjointParts;
            } else {
                usedParts = new HashSet<>();
            }
            if (!(groups.get(List.of(group)) instanceof TomlArray entries)) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.PART_ARRAY + ": " + group);
            }
            var partIds = new ArrayList<String>();
            for (int index = 0; index < entries.size(); index++) {
                if (!(entries.get(index) instanceof String partId)) {
                    throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.PART_ARRAY + ": " + group);
                }
                if (partId.isBlank() || !usedParts.add(partId)) {
                    throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.DUPLICATE_PART + ": " + partId);
                }
                partIds.add(partId);
            }
            partGroups.put(group, List.copyOf(partIds));
        }
        return Map.copyOf(partGroups);
    }

    private static Map<String, Map<String, Double>> parseAttackers(TomlTable config,
                                                                    TemplateDamageDefaults defaults) {
        // 攻击者权重与身体构型分开校验，未知类型仍由选点规则处理。附属登记的先放，服主写了同一生物的整条覆盖。
        var attackers = new HashMap<String, Map<String, Double>>(defaults.attackers());
        Object attackerValue = config.get("attackers");
        if (attackerValue != null) {
            if (!(attackerValue instanceof TomlTable attackerTable)) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACKERS);
            }
            for (String entityId : attackerTable.keySet()) {
                if (!(attackerTable.get(List.of(entityId)) instanceof TomlTable profile)) {
                    throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACKER_PROFILE + ": " + entityId);
                }
                var weights = new LinkedHashMap<String, Double>();
                for (String group : profile.keySet()) {
                    Object number = profile.get(List.of(group));
                    if (!(number instanceof Number)) {
                        throw VanillaDamageErrors.invalidConfig(
                                VanillaDamageErrors.WEIGHT + ": " + entityId + "/" + group);
                    }
                    double weight = ((Number) number).doubleValue();
                    if (!Double.isFinite(weight) || weight < 0 || weight > MAX_CONFIG_VALUE) {
                        throw VanillaDamageErrors.invalidConfig(
                                VanillaDamageErrors.WEIGHT + ": " + entityId + "/" + group);
                    }
                    weights.put(group, weight);
                }
                attackers.put(entityId, Map.copyOf(weights));
            }
        }
        return Map.copyOf(attackers);
    }

    private static AttackSettings parseAttackSettings(TomlTable config) {
        // 显式配置必须完整合法，缺节时使用内置规则。
        TomlTable attackEffects = configTable(config, "attack_effects", VanillaDamageErrors.ATTACK_EFFECTS);
        Object enabledValue = attackEffects.get("enabled");
        if (!(enabledValue instanceof Boolean enabled)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACK_EFFECTS_ENABLED);
        }
        Object ratioValue = attackEffects.get("max_extra_ratio");
        if (!(ratioValue instanceof Number ratioNumber)) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACK_EFFECTS_RATIO);
        }
        double maxExtraRatio = ratioNumber.doubleValue();
        if (!Double.isFinite(maxExtraRatio) || maxExtraRatio < 0 || maxExtraRatio > MAX_CONFIG_VALUE) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ATTACK_EFFECTS_RATIO);
        }
        return new AttackSettings(enabled, maxExtraRatio);
    }

    private record AttackSettings(boolean enabled, double maxExtraRatio) { }
    private record CombatSettings(AttackSettings attack, MuscleRules muscle, StaggerRules stagger, GuardRules guard,
                                  ArrowRules arrows) { }
    private record ArrowRules(boolean byImpact, double extraSpread) { }
    private record TargetGroups(Map<String, Map<String, List<String>>> anatomies,
                                Map<String, Map<String, List<String>>> aims) { }
    private enum PartGrouping { DISJOINT, OVERLAPPING }

    static TomlTable bundled() {
        try (InputStream input = DamagePreferences.class.getResourceAsStream("/meridian-vanilla-damage.toml")) {
            if (input == null) {
                throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.DEFAULT_RESOURCE);
            }
            return Toml.parse(input);
        } catch (IOException failure) {
            throw VanillaDamageErrors.configReadFailed(failure);
        }
    }

    private static TomlTable configTable(TomlTable config, String key, String error) {
        // 旧配置缺少新增节时只读取默认值，不重写服主已有文件。
        Object value = config.get(key);
        if (value == null) {
            return bundled().getTable(key);
        }
        if (!(value instanceof TomlTable table)) {
            throw VanillaDamageErrors.invalidConfig(error);
        }
        return table;
    }

    public MuscleRules muscle() {
        // 肌肉规则保持与 Minecraft 无关，供宿主和整体回归共用。
        return muscle;
    }

    public StaggerRules stagger() {
        // 僵直换算与 Minecraft 无关，伤害提交与 AI 预估共用同一规则。
        return stagger;
    }

    /** 箭和三叉戟按扎中的高度定部位，远程怪同时改瞄躯干中心；关掉就按攻击者权重挑、瞄准照原版。 */
    public boolean arrowsByImpact() {
        return arrows.byImpact();
    }

    /** 远程怪改瞄躯干中心以后散布加多少，单位和原版的散布值相同（普通难度原本是 6）。 */
    public double extraArrowSpread() {
        return arrows.extraSpread();
    }

    private static GuardRules parseGuard(TomlTable config, Map<String, Map<String, List<String>>> anatomies,
                                         TemplateDamageDefaults defaults, BundledGroups bundledGroups) {
        TomlTable guardTable = configTable(config, "guard", VanillaDamageErrors.GUARD);
        var weapon = GuardRules.Weapon.parse(configTable(config, "guard_weapon", VanillaDamageErrors.GUARD_WEAPON));
        var profiles = defaults.tables(guardTable, "guard", VanillaDamageErrors.GUARD);
        if (config.get("guard") != null) {
            return GuardRules.parse(profiles, anatomies, weapon, bundledGroups);
        }
        // 旧文件缺 guard 时，随包守式仍在随包解剖表中校验；新增模板按实际生效的解剖表校验。
        var validation = new HashMap<>(anatomies);
        var packaged = parseAnatomies(bundled(), new TemplateDamageDefaults());
        guardTable.keySet().forEach(id -> validation.put(id, packaged.get(id)));
        return GuardRules.parse(profiles, validation, weapon, bundledGroups);
    }

    public GuardRules guard() {
        return guard;
    }

    public Optional<String> anatomyGroup(BodySnapshot body, String partId) {
        Map<String, List<String>> anatomy = anatomies.getOrDefault(body.getTemplate().getId(), Map.of());
        return anatomy.entrySet().stream()
                .filter(entry -> entry.getValue().contains(partId))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    public ArmorRules armor() {
        // 纯规则与宿主装备读取分离，整体回归可直接验证配置后的公式。
        return armor;
    }

    /** 配置文件是旧版导出的、没写（或头、躯干还是颈算躯干时的原样），这次用了随包默认的分组；空表示都照文件。宿主启动时记一行日志。 */
    public List<String> bundledGroups() {
        return bundledGroups;
    }

    public boolean attackEffectsEnabled() {
        // 附效是可选增益；关闭时不查询攻击者身体，也不调用任何提供方。
        return attackEffectsEnabled;
    }

    public double maxExtraRatio() {
        // 上限以原版护甲前剂量为基准，避免提供方通过大数放大一次命中。
        return maxExtraRatio;
    }

    public double damageHp(double vanillaHp) {
        // 护甲前先换算为身体 HP，局部减伤与原版扣血使用相同的单位比例。
        double damage = vanillaHp * hpPerVanillaHp;
        if (!Double.isFinite(damage) || damage <= 0) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.DAMAGE);
        }
        return damage;
    }

    public double vanillaHp(double bodyHp) {
        // 原版后续抗性、附魔和吸收仍以原版 HP 为单位，局部护甲后需换回该单位。
        double vanillaHp = bodyHp / hpPerVanillaHp;
        if (!Double.isFinite(vanillaHp) || vanillaHp < 0) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.DAMAGE);
        }
        return vanillaHp;
    }

    public Map<String, Double> weights(BodySnapshot body, String attackerId) {
        return weights(body, attackerId, Optional.empty());
    }

    public Map<String, Double> weights(BodySnapshot body, String attackerId, String aimGroup) {
        return weights(body, attackerId, Optional.ofNullable(aimGroup));
    }

    public Map<String, Double> weights(BodySnapshot body, String attackerId, Optional<String> aimGroup) {
        // 不知道左右时两侧都参选。
        return weights(body, attackerId, aimGroup, Optional.empty());
    }

    /** 知道打在哪一侧时，瞄准组里另一侧的部位不参选；躯干、头颈和不分左右的模板不受影响。 */
    public Map<String, Double> weights(BodySnapshot body, String attackerId, Optional<String> aimGroup,
                                       Optional<BodySide> side) {
        // 已毁部位仍可被命中；带 aim 时在实际存在的声明部位中均匀选择。
        List<String> candidates = candidates(body, aimGroup);
        if (aimGroup.isPresent() && side.isPresent()) {
            String otherSide = side.get().opposite().prefix;
            candidates = candidates.stream().filter(part -> !part.startsWith(otherSide)).toList();
        }
        if (aimGroup.isPresent()) {
            if (candidates.isEmpty()) {
                // 目标没有该组或该组已不存在时，回到普通攻击者偏好路径。
                return weights(body, attackerId, Optional.empty());
            }
            var aimedWeights = new LinkedHashMap<String, Double>();
            candidates.forEach(part -> aimedWeights.put(part, 1.0));
            return aimedWeights;
        }
        Map<String, List<String>> anatomy = anatomies.get(body.getTemplate().getId());
        Map<String, Double> profile = attackers.get(attackerId);
        var weights = new LinkedHashMap<String, Double>();
        if (anatomy != null && profile != null) {
            // 权重表示一类部位的总份额；左右各增一条腿不会把整个腿组概率翻倍。
            var groupByPart = new HashMap<String, String>();
            anatomy.forEach((group, parts) -> parts.forEach(part -> groupByPart.put(part, group)));
            var groupCounts = new HashMap<String, Integer>();
            for (String part : candidates) {
                groupCounts.merge(groupByPart.getOrDefault(part, "other"), 1, Integer::sum);
            }
            for (String part : candidates) {
                String group = groupByPart.getOrDefault(part, "other");
                double groupWeight = profile.getOrDefault(group, 0.0);
                weights.put(part, groupWeight / groupCounts.get(group));
            }
        }

        // 未配置生物、未配置攻击者或偏好组全部缺失时，实际存在的部位等概率。
        double totalWeight = weights.values().stream().mapToDouble(Double::doubleValue).sum();
        if (totalWeight == 0) {
            candidates.forEach(part -> weights.put(part, 1.0));
        }
        return weights;
    }

    /** 身体的左右，按目标自己的左右手算。部位 ID 以 left_、right_ 开头的分侧。 */
    public enum BodySide {
        LEFT("left_"), RIGHT("right_");

        private final String prefix;

        BodySide(String prefix) {
            this.prefix = prefix;
        }

        private BodySide opposite() {
            // 只有两侧。
            return this == LEFT ? RIGHT : LEFT;
        }
    }

    /** 这具身体的模板是不是人形：分组里头、躯干、手臂、腿都有。按身高分部位只对人形说得通。 */
    public boolean humanoid(BodySnapshot body) {
        // 四足兽没有手臂组，不认识的模板没有分组。
        return anatomies.getOrDefault(body.getTemplate().getId(), Map.of()).keySet().containsAll(HUMANOID_GROUPS);
    }

    private List<String> candidates(BodySnapshot body, Optional<String> aimGroup) {
        List<String> actualParts = body.getPartStatesList().stream()
                .map(part -> part.getId()).toList();
        if (aimGroup.isEmpty()) {
            return actualParts;
        }
        List<String> aimedParts = aimedParts(body.getTemplate().getId(), aimGroup.get());
        return aimedParts.stream().filter(actualParts::contains).toList();
    }

    private List<String> aimedParts(String templateId, String aimGroup) {
        // 独立瞄准表优先；未声明的组仍沿用原有偏好分组。
        List<String> explicitParts = aims.getOrDefault(templateId, Map.of()).get(aimGroup);
        if (explicitParts != null) {
            return explicitParts;
        }
        return anatomies.getOrDefault(templateId, Map.of()).getOrDefault(aimGroup, List.of());
    }

    public Optional<HealthTarget> select(BodySnapshot body, String attackerId, double roll) {
        return select(body, attackerId, roll, Optional.empty());
    }

    public Optional<HealthTarget> select(BodySnapshot body, String attackerId, double roll, String aimGroup) {
        return select(body, attackerId, roll, Optional.ofNullable(aimGroup));
    }

    public Optional<HealthTarget> select(BodySnapshot body, String attackerId, double roll,
                                         Optional<String> aimGroup) {
        // 不知道左右时两侧都参选。
        return select(body, attackerId, roll, aimGroup, Optional.empty());
    }

    public Optional<HealthTarget> select(BodySnapshot body, String attackerId, double roll,
                                         Optional<String> aimGroup, Optional<BodySide> side) {
        // 随机数由服务端生成并注入，允许整体回归验证区间而不依赖统计碰运气。
        if (!Double.isFinite(roll) || roll < 0 || roll >= 1) {
            throw VanillaDamageErrors.invalidConfig(VanillaDamageErrors.ROLL);
        }
        Map<String, Double> weights = weights(body, attackerId, aimGroup, side);
        double totalWeight = weights.values().stream().mapToDouble(Double::doubleValue).sum();
        double remaining = roll * totalWeight;
        String lastCandidate = null;
        for (var entry : weights.entrySet()) {
            if (entry.getValue() <= 0) {
                continue;
            }
            lastCandidate = entry.getKey();
            remaining -= entry.getValue();
            if (remaining < 0) {
                return Optional.of(HealthTarget.newBuilder().setPartId(entry.getKey()).build());
            }
        }
        // 最后一个正权重候选吸收浮点求和尾差，空身体仍保留无候选语义。
        if (lastCandidate == null) {
            return Optional.empty();
        }
        return Optional.of(HealthTarget.newBuilder().setPartId(lastCandidate).build());
    }
}
