package dev.kizuna.meridian.vanilla;

import dev.kizuna.meridian.core.BodyId;
import dev.kizuna.meridian.protocol.DamageIntegrationProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationCommit;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationContext;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.DamageIntegrationPlan;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DeathProtection;
import dev.kizuna.meridian.protocol.pb.HealthMessages.Healing;
import dev.kizuna.meridian.server.BodyDamageIntegration;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.server.InMemoryBodyStore;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 伤害集成改走对象入口：同一组伤害和字节入口逐字段相同，省掉身体重校以后该拦的照样拦。 */
public class DamageIntegrationEntryTest {
    private static final double SHIELD = 0.5;
    private static final double SMALL = 0.3;
    private static final double DOSE = 3;
    private static final double LETHAL = 25;

    private record Hit(String source, DamageKind kind, double hp, boolean bypassesDeathProtection) { }

    /** 钝、锐、穿、摔、火、窒息，加上被黄心全吸收、致死被保住、绕过保命三种结局。 */
    private static final List<Hit> HITS = List.of(
            new Hit("minecraft:mob_attack", DamageKind.BLUNT, DOSE, false),
            new Hit("minecraft:player_attack", DamageKind.CUTTING, DOSE, false),
            new Hit("minecraft:arrow", DamageKind.PIERCING, DOSE, false),
            new Hit("minecraft:fall", DamageKind.BLUNT, DOSE, false),
            new Hit("minecraft:on_fire", DamageKind.HEAT, DOSE, false),
            new Hit("minecraft:in_wall", DamageKind.CUSTOM, DOSE, false),
            new Hit("minecraft:cactus", DamageKind.PIERCING, SMALL, false),
            new Hit("minecraft:explosion", DamageKind.BLUNT, LETHAL, false),
            new Hit("minecraft:out_of_world", DamageKind.CUSTOM, LETHAL, true));

    @Test
    public void objectAndByteEntriesSettleEveryHitTheSame() throws IOException {
        for (Hit hit : HITS) {
            var byBytes = new Effects();
            var byObject = new Effects();
            var bytes = strike(hit, byBytes.bytesOnly());
            var object = strike(hit, byObject);
            String name = hit.source();
            assertEquals(name, bytes.before(), object.before());
            assertEquals(name, bytes.body(), object.body());
            assertEquals(name, bytes.health(), object.health());
            assertEquals(name, byBytes.contexts, byObject.contexts);
            assertEquals(name, byBytes.commits, byObject.commits);
            assertEquals(name, 1, byObject.commits.size());
            assertEquals(name, 0, byObject.byteCalls);
            assertEquals(name, 2, byBytes.byteCalls);
            // 通知带的是同一份身体的引用，没有复制。
            assertSame(name, object.before(), byObject.commits.get(0).getContext().getBody());
            assertSame(name, object.body(), byObject.commits.get(0).getBody());
        }
    }

    @Test
    public void hitsCoverAbsorptionAndDeathProtection() throws IOException {
        // 上面那组里确实有全吸收和保命两种结局，不是全走同一条路。
        var absorbed = strike(HITS.get(6), new Effects());
        assertEquals(absorbed.before().getRevision(), absorbed.body().getRevision());
        assertTrue(strike(HITS.get(7), new Effects()).deathPrevented());
        assertTrue(strike(HITS.get(8), new Effects()).body().getVitality().getDead());
    }

    @Test
    public void raisedDoseIsRejectedBeforeAnythingIsCommitted() throws IOException {
        refusedWithoutCommit(false, context -> DamageIntegrationPlan.newBuilder().setHandled(true)
                .setRemainingDamageHp(context.getDamage().getDamageHp() + 1).build());
    }

    @Test
    public void forbiddenDeathProtectionIsRejectedBeforeAnythingIsCommitted() throws IOException {
        refusedWithoutCommit(true, context -> DamageIntegrationPlan.newBuilder().setHandled(true)
                .setRemainingDamageHp(context.getDamage().getDamageHp()).setDeathProtection(protection()).build());
    }

    @Test
    public void anotherBodyIsNeverReported() throws IOException {
        // 宿主回了另一具身体：这一下算失败，集成方收不到提交通知。
        var store = store();
        BodyHealthHost inner = DirectDamageExtrasTest.host(store, new AtomicReference<>());
        BodyHealthHost swapped = new BodyHealthHost() {
            public byte[] exchange(byte[] payload) {
                return inner.exchange(payload);
            }

            public HealthHostResponse handle(HealthHostRequest request) {
                var response = inner.handle(request);
                return response.toBuilder().setBody(response.getBody().toBuilder().setId("someone_else")).build();
            }
        };
        var effects = new Effects();
        var hit = bridge(swapped, effects).prepareDirect("subject", "minecraft:fall", DamageKind.BLUNT, "chest")
                .orElseThrow();
        assertThrows(RuntimeException.class, () -> hit.commitIntegrated(DOSE, false /* bypassesDeathProtection */));
        assertTrue(effects.commits.isEmpty());
    }

    private static void refusedWithoutCommit(boolean bypassesDeathProtection,
            java.util.function.Function<DamageIntegrationContext, DamageIntegrationPlan> rule) throws IOException {
        var store = store();
        var commits = new ArrayList<DamageIntegrationCommit>();
        var integration = new Effects() {
            @Override
            public DamageIntegrationPlan prepare(DamageIntegrationContext context) {
                return rule.apply(context);
            }

            @Override
            public void committed(DamageIntegrationCommit commit) {
                commits.add(commit);
            }
        };
        long revision = store.find(new BodyId("body")).orElseThrow().revision();
        var hit = bridge(DirectDamageExtrasTest.host(store, new AtomicReference<>()), integration)
                .prepareDirect("subject", "minecraft:fall", DamageKind.BLUNT, "chest").orElseThrow();
        assertThrows(RuntimeException.class, () -> hit.commitIntegrated(DOSE, bypassesDeathProtection));
        assertTrue(commits.isEmpty());
        assertEquals(revision, store.find(new BodyId("body")).orElseThrow().revision());
    }

    private static VanillaDamageBridge.CommitResult strike(Hit hit, BodyDamageIntegration integration)
            throws IOException {
        // 每下都从同一份身体开始，两条路的账本各自独立。
        return bridge(DirectDamageExtrasTest.host(store(), new AtomicReference<>()), integration)
                .prepareDirect("subject", hit.source(), hit.kind(), "chest").orElseThrow()
                .commitIntegrated(hit.hp(), hit.bypassesDeathProtection());
    }

    private static InMemoryBodyStore store() {
        return new InMemoryBodyStore(List.of(DirectDamageExtrasTest.body(List.of())), List.of());
    }

    private static VanillaDamageBridge bridge(BodyHealthHost host, BodyDamageIntegration integration)
            throws IOException {
        return new VanillaDamageBridge(List.of(host), DirectDamageExtrasTest.preferences(), List.of(integration));
    }

    private static DeathProtection protection() {
        return DeathProtection.newBuilder().setSourceId("test:totem").addMinimumHp(Healing.newBuilder()
                .setTarget(HealthTarget.newBuilder().setPartId("chest")).setHp(1)).build();
    }

    /** 有一点黄心、手里有图腾的效果端点；两个入口同一套规则，记下收到的上下文和通知。 */
    private static class Effects implements BodyDamageIntegration {
        final List<DamageIntegrationContext> contexts = new ArrayList<>();
        final List<DamageIntegrationCommit> commits = new ArrayList<>();
        int byteCalls;

        public byte[] prepare(byte[] payload) {
            byteCalls++;
            return DamageIntegrationProtobuf.encodePlan(prepare(DamageIntegrationProtobuf.decodeContext(payload)));
        }

        public void committed(byte[] payload) {
            byteCalls++;
            committed(DamageIntegrationProtobuf.decodeCommit(payload));
        }

        @Override
        public DamageIntegrationPlan prepare(DamageIntegrationContext context) {
            contexts.add(context);
            var plan = DamageIntegrationPlan.newBuilder().setHandled(true)
                    .setRemainingDamageHp(Math.max(0, context.getDamage().getDamageHp() - SHIELD));
            if (!context.getBypassesDeathProtection() && plan.getRemainingDamageHp() > 0) {
                plan.setDeathProtection(protection());
            }
            return plan.build();
        }

        @Override
        public void committed(DamageIntegrationCommit commit) {
            commits.add(commit);
        }

        /** 只露出字节方法，等于没改过的旧实现。 */
        BodyDamageIntegration bytesOnly() {
            var self = this;
            return new BodyDamageIntegration() {
                public byte[] prepare(byte[] payload) {
                    return self.prepare(payload);
                }

                public void committed(byte[] payload) {
                    self.committed(payload);
                }
            };
        }
    }
}
