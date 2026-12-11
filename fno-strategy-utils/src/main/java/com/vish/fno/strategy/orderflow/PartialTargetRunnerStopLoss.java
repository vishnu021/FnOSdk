package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.order.OrderSellDetailModel;
import com.vish.fno.model.order.OrderSellReason;
import com.vish.fno.model.order.activeorder.ActiveOrder;
import lombok.extern.slf4j.Slf4j;

/**
 * Partial target runner ({@code StopLossType.PARTIAL_TARGET_RUNNER}, ADR 0100): at the target, sell the
 * lots {@link LotSplit#lotsToSell} gives (the same split as {@link PartialRevisingStopLoss}); trail the
 * rest the way {@link TargetRunnerStopLoss} does — a floor at {@code target − floorGapR·R}, then
 * {@code trailGapR·R} behind the high-water mark.
 *
 * <h2>Why</h2>
 * The 07-23 ThreeSoldiers A/B ({@code 2026-07-23-3sold-sl-ab}) showed that arming a stop or booking
 * profit before the target hurts, and that PARTIAL_REVISING's Heikin-Ashi runner gives money back:
 * 36 of its 66 runners exited below the target level (−₹18,512 against +₹21,958 for the 30 that held).
 * This policy keeps PARTIAL_REVISING's bank-at-target and replaces only the runner's stop.
 *
 * <h2>Exact rule</h2>
 * {@code R = |fill − requestStop|}; the request is never mutated, only the order's own stop moves.
 * <ol>
 *   <li><b>Below the target</b> — no {@code setStopLoss}, no state; a stop hit sells everything as
 *       STOP_LOSS_HIT. Identical to FIXED and PARTIAL_REVISING, so the win rate cannot move.</li>
 *   <li><b>1–2 lots, or a degenerate geometry</b> ({@link RunnerGeometry#degenerate()}) — full exit at the
 *       target, as FIXED. {@code LotSplit} sells everything at 1 and 2 lots, so there is no runner;
 *       a 1-lot leg that wants a runner should use TARGET_RUNNER.</li>
 *   <li><b>First crossing</b> — plant the floor, trail on the same tick, sell {@code lotsToSell} lots as
 *       TARGET_HIT.</li>
 *   <li><b>After the partial sell</b> — every tick, {@code setStopLoss(max(floor, ltp − trailGapR·R))}
 *       for a call (mirrored for a put); never sells on the target path again. The trail passes the
 *       floor once LTP is beyond {@code target + (trailGapR − floorGapR)·R}.</li>
 *   <li><b>Runner exit</b> — on the ratcheted stop: TARGET_HIT when the stop is beyond the fill,
 *       otherwise STOP_LOSS_HIT (the literal feeds the ADR-0054 cooldown / loss-streak rails).</li>
 * </ol>
 * If the partial sell is refused by the broker the stop is already at the floor and nothing has been
 * sold; the next ticks keep trailing, and the whole position leaves on the stop in profit. It is not
 * retried as a partial.
 *
 * <h2>State</h2>
 * None per order: "armed" is derived from the order's own stop against the floor (they sit ~3R apart),
 * and the high-water mark lives in the order's ratchet-only stop. One instance serves every order.
 */
@Slf4j
public class PartialTargetRunnerStopLoss extends AbstractTargetAndStopLossStrategy {

    /** Default floor gap below (CE) / above (PE) the target, in R; same as TARGET_RUNNER's. */
    public static final double DEFAULT_FLOOR_GAP_R = 0.50;

    /**
     * Default trail gap behind the high-water mark, in R. Wider than TARGET_RUNNER's 0.50 because the
     * banked lots already carry the target; the runner is there to keep a run, not to protect it.
     */
    public static final double DEFAULT_TRAIL_GAP_R = 0.75;

    private final double floorGapR;
    private final double trailGapR;

    /** 0.50R floor, 0.75R trail. */
    public PartialTargetRunnerStopLoss() {
        this(DEFAULT_FLOOR_GAP_R, DEFAULT_TRAIL_GAP_R);
    }

    /**
     * @param floorGapR gap below (CE) / above (PE) the target at which the floor is planted, in R
     * @param trailGapR gap behind the high-water mark at which the trail follows, in R
     */
    public PartialTargetRunnerStopLoss(double floorGapR, double trailGapR) {
        this.floorGapR = floorGapR;
        this.trailGapR = trailGapR;
    }

    @Override
    public OrderSellDetailModel isTargetAchieved(ActiveOrder order, double ltp) {
        final RunnerGeometry g = RunnerGeometry.of(order, floorGapR);
        final int totalLots = LotSplit.totalLots(order.getBuyQuantity(), order.getLotSize());
        final int lotsToSell = LotSplit.lotsToSell(totalLots);

        if (g.degenerate() || lotsToSell >= totalLots) {
            return fullExitAtTarget(order, ltp);
        }

        final boolean armed = g.armed(order.getStopLoss());
        if (order.getSoldQuantity() == 0 && !armed) {
            if (!checkTargetAchieved(order, ltp)) {
                return new OrderSellDetailModel(false);   // pre-target: FIXED-identical
            }
            order.setStopLoss(g.floor());
            order.setStopLoss(g.trailedStop(ltp, trailGapR));
            final int quantity = lotsToSell * order.getLotSize();
            log.info("PARTIAL_TARGET_RUNNER: target {} crossed at ltp {}, selling {} of {}, runner stop {} (floor={}, entry={}, R={}), order: {}",
                    g.target(), ltp, quantity, order.getBuyQuantity(), order.getStopLoss(), g.floor(), g.entry(), g.riskR(), order);
            return new OrderSellDetailModel(true, quantity, OrderSellReason.TARGET_HIT, order);
        }

        order.setStopLoss(g.trailedStop(ltp, trailGapR));
        return new OrderSellDetailModel(false);
    }

    @Override
    public OrderSellDetailModel isStopLossHit(ActiveOrder order, double ltp) {
        if (!checkStopLossHit(order, ltp)) {
            return new OrderSellDetailModel(false);
        }
        final RunnerGeometry g = RunnerGeometry.of(order, floorGapR);
        if (g.degenerate() || (order.getSoldQuantity() == 0 && !g.armed(order.getStopLoss()))) {
            return super.isStopLossHit(order, ltp);   // pre-target: FIXED-identical
        }

        final int remaining = order.getBuyQuantity() - order.getSoldQuantity();
        final OrderSellReason reason = g.inProfit(order.getStopLoss())
                ? OrderSellReason.TARGET_HIT
                : OrderSellReason.STOP_LOSS_HIT;
        log.info("PARTIAL_TARGET_RUNNER: runner stop {} hit at ltp {} (entry={}, floor={}), selling {} as {}, order: {}",
                order.getStopLoss(), ltp, g.entry(), g.floor(), remaining, reason, order);
        return new OrderSellDetailModel(true, remaining, reason, order);
    }

    private OrderSellDetailModel fullExitAtTarget(ActiveOrder order, double ltp) {
        if (!checkTargetAchieved(order, ltp)) {
            return new OrderSellDetailModel(false);
        }
        log.info("PARTIAL_TARGET_RUNNER: no runner (lots or geometry), full exit at target, ltp {}, order: {}", ltp, order);
        return new OrderSellDetailModel(true, order.getBuyQuantity() - order.getSoldQuantity(),
                OrderSellReason.TARGET_HIT, order);
    }
}
