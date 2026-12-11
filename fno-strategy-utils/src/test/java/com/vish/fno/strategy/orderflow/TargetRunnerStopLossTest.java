package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.Task;
import com.vish.fno.model.order.OrderSellDetailModel;
import com.vish.fno.model.order.OrderSellReason;
import com.vish.fno.model.order.activeorder.ActiveIndexOrder;
import com.vish.fno.model.order.orderrequest.IndexOrderRequest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Characterisation of {@link TargetRunnerStopLoss}: written against the class as shipped in
 * {@code 0a44bb5} (no tests existed) and kept green across the move onto {@link RunnerGeometry}.
 * Geometry used throughout: CE entry 22,500, stop 22,460 (R = 40), target 22,600.
 */
class TargetRunnerStopLossTest {

    private static final int LOT = 65;
    private static final double DELTA = 1e-9;

    private final TargetRunnerStopLoss runner = new TargetRunnerStopLoss(0.5, 0.5);
    private final FixedTargetAndStopLossStrategy fixed = new FixedTargetAndStopLossStrategy();

    static ActiveIndexOrder order(boolean call, double entry, double target, double stopLoss, int lots) {
        IndexOrderRequest request = IndexOrderRequest.builder("TestStrategy", "NIFTY 50", mock(Task.class))
                .buyThreshold(entry)
                .target(target)
                .stopLoss(stopLoss)
                .callOrder(call)
                .expirationTimestamp(375)
                .build();
        return new ActiveIndexOrder(request, entry, 100, "2026-10-30 10:00:00", lots * LOT, LOT);
    }

    @Test
    void belowTarget_matchesFixedAndNeverMovesTheStop() {
        ActiveIndexOrder a = order(true, 22500, 22600, 22460, 1);
        ActiveIndexOrder b = order(true, 22500, 22600, 22460, 1);
        for (double ltp : new double[]{22510, 22590, 22599.95, 22470, 22600}) {
            assertEquals(fixed.isStopLossHit(a, ltp).sellOrder(), runner.isStopLossHit(b, ltp).sellOrder());
            assertEquals(fixed.isTargetAchieved(a, ltp).sellOrder(), runner.isTargetAchieved(b, ltp).sellOrder());
        }
        assertEquals(22460, b.getStopLoss(), DELTA);
        assertEquals(0, b.getStopLossRevisionCount());

        OrderSellDetailModel sl = runner.isStopLossHit(b, 22459);
        assertTrue(sl.sellOrder());
        assertEquals(OrderSellReason.STOP_LOSS_HIT, sl.reason());
        assertEquals(LOT, sl.quantity());
    }

    @Test
    void callTargetCross_plantsFloorAndDoesNotSell() {
        ActiveIndexOrder order = order(true, 22500, 22600, 22460, 1);
        OrderSellDetailModel result = runner.isTargetAchieved(order, 22601);
        assertFalse(result.sellOrder());
        // floor = 22600 - 0.5 * 40 = 22580; trail candidate = 22601 - 20 = 22581 > floor
        assertEquals(22581, order.getStopLoss(), DELTA);
    }

    @Test
    void putTargetCross_plantsFloorMirrored() {
        ActiveIndexOrder order = order(false, 22500, 22400, 22540, 1);
        runner.isTargetAchieved(order, 22399);
        // floor = 22400 + 20 = 22420; candidate = 22399 + 20 = 22419 < floor
        assertEquals(22419, order.getStopLoss(), DELTA);
    }

    @Test
    void trailFollowsHighWaterMarkAndNeverLoosens() {
        ActiveIndexOrder order = order(true, 22500, 22600, 22460, 1);
        runner.isTargetAchieved(order, 22601);
        runner.isTargetAchieved(order, 22650);
        runner.isTargetAchieved(order, 22630);
        assertEquals(22630, order.getStopLoss(), DELTA);
        assertFalse(runner.isStopLossHit(order, 22631).sellOrder());

        OrderSellDetailModel exit = runner.isStopLossHit(order, 22629);
        assertTrue(exit.sellOrder());
        assertEquals(OrderSellReason.TARGET_HIT, exit.reason());
    }

    @Test
    void requestStopIsNeverMutated() {
        ActiveIndexOrder order = order(true, 22500, 22600, 22460, 1);
        runner.isTargetAchieved(order, 22700);
        assertEquals(22460, order.getOrderRequest().getStopLoss(), DELTA);
    }

    @Test
    void degenerateGeometry_fallsBackToFixedFullExit() {
        // zero risk: stop at entry
        ActiveIndexOrder order = order(true, 22500, 22600, 22500, 1);
        OrderSellDetailModel result = runner.isTargetAchieved(order, 22601);
        assertTrue(result.sellOrder());
        assertEquals(OrderSellReason.TARGET_HIT, result.reason());
        assertEquals(LOT, result.quantity());
    }
}
