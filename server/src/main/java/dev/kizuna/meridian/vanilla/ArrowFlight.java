package dev.kizuna.meridian.vanilla;

import java.util.OptionalDouble;

/** 原版箭和三叉戟在空中的离散弹道：每刻先走完位移，再乘阻力、扣重力。单位是格和刻。 */
public final class ArrowFlight {
    private static final double AIR_DRAG = 0.99;
    /** 原版远程怪十五格内开弓，箭两秒内到；飞不到的不反算。 */
    private static final int MAX_TICKS = 60;
    /** 抬高一点、飞得久一点、再抬高一点，几轮就收敛到毫米以内。 */
    private static final int ROUNDS = 8;

    private ArrowFlight() {
        // 只做计算，不存状态。
    }

    /**
     * 出手方向的竖直分量：水平走 horizontal 格时正好升到比出手点高 rise 格的地方。
     * 返回值和水平位移 horizontal 配成一个方向，归一后乘 speed 就是初速；飞不到时返回空。
     */
    public static OptionalDouble climb(double horizontal, double rise, double speed, double gravity) {
        // 竖直位移是「抬高量减下坠」，下坠只看飞了多久，飞多久又看抬高量，来回代几轮。
        if (!(horizontal > 0) || !(speed > 0)) {
            return OptionalDouble.empty();
        }
        double climb = rise;
        for (int round = 0; round < ROUNDS; round++) {
            double flatSpeed = speed * horizontal / Math.hypot(horizontal, climb);
            double drop = drop(horizontal, flatSpeed, gravity);
            if (Double.isNaN(drop)) {
                return OptionalDouble.empty();
            }
            climb = rise + drop;
        }
        return OptionalDouble.of(climb);
    }

    private static double drop(double horizontal, double flatSpeed, double gravity) {
        // 逐刻走到水平距离为止，末一刻按走过的比例插值；走不到返回 NaN。
        double travelled = 0;
        double fallen = 0;
        double fallSpeed = 0;
        double step = flatSpeed;
        for (int tick = 0; tick < MAX_TICKS; tick++) {
            if (travelled + step >= horizontal) {
                return fallen + fallSpeed * (horizontal - travelled) / step;
            }
            travelled += step;
            fallen += fallSpeed;
            step *= AIR_DRAG;
            fallSpeed = fallSpeed * AIR_DRAG + gravity;
        }
        return Double.NaN;
    }
}
