package dev.kizuna.meridian.vanilla;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** 反算出来的方向照原版逐刻飞一遍，正好落在要的高度；飞不到的不给数。 */
public final class ArrowFlightTest {
    private static final double SPEED = 1.6;
    private static final double GRAVITY = 0.05;
    private static final double DRAG = 0.99;
    /** 射手眼下一点到躯干中心：平地上比出手点低半米。 */
    private static final double LEVEL_RISE = -0.5;
    private static final double MILLIMETRE = 1e-3;

    @Test
    public void theArrowPassesThroughTheWantedHeight() {
        // 平地、射手在高处、射手在低处，近到远都落在同一点。
        for (double distance : new double[] {2, 5, 8, 11, 15}) {
            for (double rise : new double[] {LEVEL_RISE, LEVEL_RISE - 3, LEVEL_RISE + 3}) {
                double climb = ArrowFlight.climb(distance, rise, SPEED, GRAVITY).orElseThrow();
                assertEquals(distance + " 格、高差 " + rise, rise, height(distance, climb), MILLIMETRE);
            }
        }
    }

    @Test
    public void withoutGravityItFliesStraight() {
        // 无重力的箭直着飞，不用抬高。
        assertEquals(LEVEL_RISE, ArrowFlight.climb(8, LEVEL_RISE, SPEED, 0).orElseThrow(), MILLIMETRE);
    }

    @Test
    public void unreachableOrDegenerateShotsGiveNothing() {
        // 太远、贴在正上正下、没有初速，都交回原版的算法。
        assertFalse(ArrowFlight.climb(500, 0, SPEED, GRAVITY).isPresent());
        assertFalse(ArrowFlight.climb(0, 1, SPEED, GRAVITY).isPresent());
        assertFalse(ArrowFlight.climb(8, 0, 0, GRAVITY).isPresent());
        assertTrue(ArrowFlight.climb(8, 0, SPEED, GRAVITY).isPresent());
    }

    private static double height(double distance, double climb) {
        // 原版的走法：先位移，再乘阻力、扣重力。
        double length = Math.hypot(distance, climb);
        double x = 0;
        double y = 0;
        double vx = SPEED * distance / length;
        double vy = SPEED * climb / length;
        while (x + vx < distance) {
            x += vx;
            y += vy;
            vx *= DRAG;
            vy = vy * DRAG - GRAVITY;
        }
        return y + vy * (distance - x) / vx;
    }
}
