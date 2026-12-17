package dev.kizuna.meridian.vanilla;

import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.server.BodyDamageIntegration;
import dev.kizuna.meridian.server.BodyHealthHost;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 宿主认领了身份但身体暂停时，桥这一下不碰身体、退回原版；真正的拒绝照抛。 */
public class PausedBodyBridgeTest {
    private static final String SUBJECT = "paused";

    @Test
    public void pausedBodyFallsBackToVanillaAndWarnsOncePerReason() throws IOException {
        var bridge = new VanillaDamageBridge(List.of(rejecting(FailureCode.BODY_PAUSED)), preferences(),
                List.of(neverCalled()));
        var warnings = new ArrayList<FailureCode>();
        bridge.onUnavailableBody(warnings::add);
        assertTrue(bridge.prepare(SUBJECT, "test:punch", "attacker", DamageKind.BLUNT, 0.5).isEmpty());
        assertTrue(bridge.prepareDirect(SUBJECT, "test:punch", DamageKind.BLUNT, "chest").isEmpty());
        assertTrue(bridge.inspectBody(SUBJECT).isEmpty());
        assertTrue(bridge.committedBody(SUBJECT).isEmpty());
        assertTrue(bridge.died(SUBJECT).isEmpty());
        assertEquals(1, bridge.exertStrike(SUBJECT, MuscleRules.Arm.RIGHT, MuscleRules.Grip.MAIN_HAND, 4), 0);
        assertEquals(1, bridge.strikeCoefficient(SUBJECT, MuscleRules.Arm.RIGHT, MuscleRules.Grip.MAIN_HAND), 0);
        assertEquals(List.of(FailureCode.BODY_PAUSED), warnings);
    }

    @Test
    public void otherRejectionsStillThrow() throws IOException {
        var bridge = new VanillaDamageBridge(List.of(rejecting(FailureCode.INTERNAL_ERROR)), preferences(),
                List.of(neverCalled()));
        assertThrows(IllegalStateException.class,
                () -> bridge.prepare(SUBJECT, "test:punch", "attacker", DamageKind.BLUNT, 0.5));
        assertThrows(IllegalStateException.class, () -> bridge.committedBody(SUBJECT));
    }

    @Test
    public void pausedPlusAnotherClaimIsStillADuplicate() throws IOException {
        // 暂停不等于没认领：另一个宿主也认领同一身份时，照旧按重复认领拒绝，不悄悄换账本。
        BodyHealthHost claims = new BodyHealthHost() {
            public byte[] exchange(byte[] request) {
                throw new AssertionError("不该走字节接口");
            }

            public Optional<BodySnapshot> inspect(String subjectId) {
                return Optional.of(BodySnapshot.getDefaultInstance());
            }
        };
        for (var hosts : List.of(List.of(rejecting(FailureCode.BODY_PAUSED), claims),
                List.of(claims, rejecting(FailureCode.BODY_PAUSED)))) {
            var bridge = new VanillaDamageBridge(hosts, preferences(), List.of(neverCalled()));
            assertThrows(VanillaDamageErrors.DuplicateHost.class, () -> bridge.inspectBody(SUBJECT));
        }
    }

    private static BodyHealthHost rejecting(FailureCode code) {
        return new BodyHealthHost() {
            public byte[] exchange(byte[] request) {
                throw new AssertionError("暂停的身体不该再走到提交");
            }

            public Optional<BodySnapshot> inspect(String subjectId) {
                throw new BodyHealthHost.Rejected(code);
            }

            public Optional<BodySnapshot> committed(String subjectId) {
                throw new BodyHealthHost.Rejected(code);
            }
        };
    }

    private static BodyDamageIntegration neverCalled() {
        return new BodyDamageIntegration() {
            public byte[] prepare(byte[] payload) {
                throw new AssertionError("暂停的身体不该走到效果集成");
            }

            public void committed(byte[] payload) {
                throw new AssertionError("暂停的身体不该走到效果集成");
            }
        };
    }

    private static DamagePreferences preferences() throws IOException {
        try (var input = DamagePreferences.class.getResourceAsStream("/meridian-vanilla-damage.toml")) {
            return DamagePreferences.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
