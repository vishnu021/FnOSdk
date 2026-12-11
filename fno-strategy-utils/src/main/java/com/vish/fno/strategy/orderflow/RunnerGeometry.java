package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.order.activeorder.ActiveOrder;

/**
 * The fixed geometry of one order's post-target runner, shared by {@link TargetRunnerStopLoss} and
 * {@link PartialTargetRunnerStopLoss}. Every field is derived from values that never change during the
 * order's life — the fill, the request's own stop (the request is never mutated; only the order's copy
 * of the stop ratchets) and the request's first target — so it can be recomputed on every tick and
 * the policies need no per-order state.
 *
 * <p>Units follow {@code getBuyPrice()}: index points for index and tick orders, premium for
 * option-based orders. {@code sign} is +1 for a call, −1 for a put.
 *
 * @param entry  the fill, {@code order.getBuyPrice()}
 * @param origSl the request's stop, {@code order.getOrderRequest().getStopLoss()}
 * @param riskR  {@code |entry − origSl|}
 * @param target {@code order.getOrderRequest().getTarget().first()}
 * @param sign   +1 call, −1 put
 * @param floor  {@code target − sign · floorGapR · riskR}, the stop planted when the target is crossed
 */
record RunnerGeometry(double entry, double origSl, double riskR, double target, double sign, double floor) {

    /**
     * Comparison tolerance for "the stop has reached the floor": the floor is recomputed from the same
     * immutable inputs each tick, so this only guards against reassociated arithmetic. Far below the
     * ₹0.05 tick.
     */
    private static final double ARMED_TOLERANCE = 1e-9;

    static RunnerGeometry of(ActiveOrder order, double floorGapR) {
        final double entry = order.getBuyPrice();
        final double origSl = order.getOrderRequest().getStopLoss();
        final double riskR = Math.abs(entry - origSl);
        final double target = order.getOrderRequest().getTarget().first();
        final double sign = order.isCallOrder() ? 1.0 : -1.0;
        return new RunnerGeometry(entry, origSl, riskR, target, sign, target - sign * floorGapR * riskR);
    }

    /**
     * True when the request cannot support a runner: no risk to scale by, a target on the wrong side of
     * the fill, or a floor that would not improve on the original stop (the ratchet would then reject
     * the arming write and the position could never take profit). Callers degrade to FIXED.
     */
    boolean degenerate() {
        return riskR <= 0.0
                || sign * (target - entry) <= 0.0
                || sign * (floor - origSl) <= 0.0;
    }

    /** The stop has been moved to the floor or beyond it. */
    boolean armed(double stop) {
        return sign * (stop - floor) >= -ARMED_TOLERANCE;
    }

    /** A stop at this level exits in profit relative to the fill. */
    boolean inProfit(double stop) {
        return sign * (stop - entry) > 0.0;
    }

    /**
     * The trailing stop for this tick: {@code max(floor, ltp − trailGapR·R)} for a call, mirrored for a
     * put. Derived from {@code ltp} only, never from the current stop, so it cannot converge
     * geometrically; the order's ratchet-only setter turns successive values into a high-water-mark trail.
     */
    double trailedStop(double ltp, double trailGapR) {
        final double candidate = ltp - sign * trailGapR * riskR;
        return sign > 0 ? Math.max(floor, candidate) : Math.min(floor, candidate);
    }
}
