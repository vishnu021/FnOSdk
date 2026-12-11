package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.order.OrderSellDetailModel;
import com.vish.fno.model.order.OrderSellReason;
import com.vish.fno.model.order.activeorder.ActiveIndexOrder;
import com.vish.fno.model.order.activeorder.ActiveOrder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static com.vish.fno.strategy.orderflow.TargetRunnerStopLossTest.order;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PartialTargetRunnerStopLoss}. Geometry: CE entry 22,500, stop 22,460 (R = 40), target 22,600;
 * PE entry 22,500, stop 22,540, target 22,400. Floor 0.5R = 20 pts inside the target.
 */
class PartialTargetRunnerStopLossTest {

    private static final int LOT = 65;
    private static final double DELTA = 1e-9;

    private final PartialTargetRunnerStopLoss ptr = new PartialTargetRunnerStopLoss(0.5, 0.75);

    private static ActiveIndexOrder ce(int lots) {
        return order(true, 22500, 22600, 22460, lots);
    }

    private static ActiveIndexOrder pe(int lots) {
        return order(false, 22500, 22400, 22540, lots);
    }

    /** Applies a decision the way SellOrderExecutor does: sells reduce the open quantity. */
    private static OrderSellDetailModel step(TargetAndStopLossStrategy s, ActiveOrder o, double ltp) {
        OrderSellDetailModel sl = s.isStopLossHit(o, ltp);
        OrderSellDetailModel result = sl.sellOrder() ? sl : s.isTargetAchieved(o, ltp);
        if (result.sellOrder()) {
            o.incrementSoldQuantity(result.quantity(), 100.0);
        }
        return result;
    }

    @ParameterizedTest(name = "{0} lots CE -> sell {1}")
    @CsvSource({"1,1", "2,2", "3,2", "5,3", "8,5"})
    void callLotSplitAtTarget(int lots, int sold) {
        assertSplit(ce(lots), 22601, lots, sold);
    }

    @ParameterizedTest(name = "{0} lots PE -> sell {1}")
    @CsvSource({"1,1", "2,2", "3,2", "5,3", "8,5"})
    void putLotSplitAtTarget(int lots, int sold) {
        assertSplit(pe(lots), 22399, lots, sold);
    }

    private void assertSplit(ActiveIndexOrder order, double ltp, int lots, int sold) {
        double before = order.getStopLoss();
        OrderSellDetailModel result = ptr.isTargetAchieved(order, ltp);
        assertTrue(result.sellOrder());
        assertEquals(OrderSellReason.TARGET_HIT, result.reason());
        assertEquals(sold * LOT, result.quantity());
        if (sold == lots) {
            assertEquals(before, order.getStopLoss(), DELTA, "full exit must not touch the stop");
        } else {
            double floor = order.isCallOrder() ? 22580 : 22420;
            assertEquals(floor, order.getStopLoss(), DELTA, "runner stop starts at the floor");
        }
    }

    @Test
    void gapThroughTarget_stopJumpsStraightToTheTrail() {
        ActiveIndexOrder order = ce(3);
        step(ptr, order, 22550);
        OrderSellDetailModel partial = step(ptr, order, 22680);   // gap: 80 pts past target
        assertEquals(2 * LOT, partial.quantity());
        assertEquals(22650, order.getStopLoss(), DELTA);           // 22680 - 0.75 * 40
    }

    @Test
    void putGapThroughTarget_mirrored() {
        ActiveIndexOrder order = pe(3);
        step(ptr, order, 22320);
        assertEquals(22350, order.getStopLoss(), DELTA);           // 22320 + 30
    }

    @Test
    void reversalRightAfterTarget_runnerExitsAtFloorAsTargetHit() {
        ActiveIndexOrder order = ce(3);
        step(ptr, order, 22601);
        assertEquals(22580, order.getStopLoss(), DELTA);
        assertFalse(step(ptr, order, 22585).sellOrder());
        OrderSellDetailModel runner = step(ptr, order, 22579);
        assertTrue(runner.sellOrder());
        assertEquals(LOT, runner.quantity());
        assertEquals(OrderSellReason.TARGET_HIT, runner.reason());
        assertEquals(order.getBuyQuantity(), order.getSoldQuantity());
    }

    @Test
    void putReversalRightAfterTarget_runnerExitsAtFloorAsTargetHit() {
        ActiveIndexOrder order = pe(5);
        step(ptr, order, 22399);
        OrderSellDetailModel runner = step(ptr, order, 22421);
        assertEquals(2 * LOT, runner.quantity());
        assertEquals(OrderSellReason.TARGET_HIT, runner.reason());
    }

    @Test
    void longRun_trailStepsUpMonotonicallyBehindTheHighWaterMark() {
        ActiveIndexOrder order = ce(8);
        double[] path = {22601, 22620, 22650, 22640, 22700, 22690, 22760, 22745};
        double previous = Double.NEGATIVE_INFINITY;
        double hwm = 0;
        for (int i = 0; i < path.length; i++) {
            double ltp = path[i];
            assertEquals(i == 0, step(ptr, order, ltp).sellOrder(), "only the first crossing sells");
            hwm = Math.max(hwm, ltp);
            assertEquals(Math.max(22580, hwm - 30), order.getStopLoss(), DELTA);
            assertTrue(order.getStopLoss() >= previous);
            previous = order.getStopLoss();
        }
        OrderSellDetailModel runner = step(ptr, order, 22729);
        assertEquals(3 * LOT, runner.quantity());
        assertEquals(OrderSellReason.TARGET_HIT, runner.reason());
    }

    @Test
    void floorHoldsUntilPriceClearsTargetPlusTrailMinusFloor() {
        // trail 0.75R passes a 0.5R floor only above target + 0.25R = 22610
        ActiveIndexOrder order = ce(3);
        step(ptr, order, 22601);
        step(ptr, order, 22610);
        assertEquals(22580, order.getStopLoss(), DELTA);
        step(ptr, order, 22611);
        assertEquals(22581, order.getStopLoss(), DELTA);
    }

    @Test
    void stopBeforeTarget_isStopLossHitForEverything() {
        ActiveIndexOrder order = ce(5);
        OrderSellDetailModel result = step(ptr, order, 22459);
        assertEquals(5 * LOT, result.quantity());
        assertEquals(OrderSellReason.STOP_LOSS_HIT, result.reason());
    }

    @Test
    void requestStopIsNeverMutated() {
        ActiveIndexOrder order = ce(3);
        step(ptr, order, 22700);
        step(ptr, order, 22800);
        assertEquals(22460, order.getOrderRequest().getStopLoss(), DELTA);
    }

    @Test
    void defaultsAreHalfRFloorAndThreeQuarterRTrail() {
        ActiveIndexOrder order = ce(3);
        new PartialTargetRunnerStopLoss().isTargetAchieved(order, 22680);
        assertEquals(22650, order.getStopLoss(), DELTA);
        assertEquals(0.50, PartialTargetRunnerStopLoss.DEFAULT_FLOOR_GAP_R, DELTA);
        assertEquals(0.75, PartialTargetRunnerStopLoss.DEFAULT_TRAIL_GAP_R, DELTA);
    }

    @Test
    void degenerateGeometry_isFixedFullExit() {
        ActiveIndexOrder order = order(true, 22500, 22600, 22500, 3);
        OrderSellDetailModel result = ptr.isTargetAchieved(order, 22601);
        assertEquals(3 * LOT, result.quantity());
        assertEquals(22500, order.getStopLoss(), DELTA);
    }

    /**
     * Below the target every decision must equal FIXED's, tick for tick: random walks that are cut the
     * moment they would touch the target.
     */
    @Test
    void preTargetDecisionsMatchFixedOnRandomPaths() {
        Random random = new Random(134);
        FixedTargetAndStopLossStrategy fixed = new FixedTargetAndStopLossStrategy();
        for (int path = 0; path < 500; path++) {
            boolean call = random.nextBoolean();
            ActiveIndexOrder a = call ? ce(1 + random.nextInt(8)) : pe(1 + random.nextInt(8));
            ActiveIndexOrder b = call ? ce(a.getBuyQuantity() / LOT) : pe(a.getBuyQuantity() / LOT);
            double ltp = 22500;
            for (int tick = 0; tick < 400; tick++) {
                ltp += random.nextGaussian() * 4;
                if (call ? ltp >= 22600 : ltp <= 22400) {
                    break;
                }
                OrderSellDetailModel f = step(fixed, a, ltp);
                OrderSellDetailModel p = step(ptr, b, ltp);
                assertEquals(f.sellOrder(), p.sellOrder());
                assertEquals(f.quantity(), p.quantity());
                assertEquals(f.reason(), p.reason());
                assertEquals(a.getStopLoss(), b.getStopLoss(), DELTA);
                if (f.sellOrder()) {
                    break;
                }
            }
        }
    }
}
