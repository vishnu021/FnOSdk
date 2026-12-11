package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.Task;
import com.vish.fno.model.order.OrderSellDetailModel;
import com.vish.fno.model.order.OrderSellReason;
import com.vish.fno.model.Candle;
import com.vish.fno.model.order.activeorder.ActiveIndexOrder;
import com.vish.fno.model.order.activeorder.OptionBasedActiveOrder;
import com.vish.fno.model.order.orderrequest.IndexOrderRequest;
import com.vish.fno.model.order.orderrequest.OptionBasedOrderRequest;
import com.vish.fno.util.candle.store.CandleStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Exit labelling of {@link PartialRevisingStopLoss}. The runner left after the partial target sell
 * must not exit as STOP_LOSS_HIT: SellOrderExecutor feeds that literal to the ADR-0054
 * sameStrikeCooldown / lossStreakBreaker rails, and the trade already banked its target lots.
 */
class PartialRevisingStopLossTest {

    private static final int LOT = 25;
    private PartialRevisingStopLoss strategy;

    @BeforeEach
    void setUp() {
        CandleStore candleStore = mock(CandleStore.class);
        when(candleStore.updateAndGetMinuteData(anyString())).thenReturn(List.of());
        strategy = new PartialRevisingStopLoss(candleStore);
    }

    private ActiveIndexOrder order(boolean call, double entry, double target, double stopLoss, int lots) {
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
    void runnerStopAfterPartialTargetSell_isLabelledTargetHit() {
        ActiveIndexOrder order = order(true, 22500, 22560, 22470, 3);

        OrderSellDetailModel partial = strategy.isTargetAchieved(order, 22561);
        assertTrue(partial.sellOrder());
        assertEquals(2 * LOT, partial.quantity());
        assertEquals(OrderSellReason.TARGET_HIT, partial.reason());
        order.incrementSoldQuantity(partial.quantity(), 140.0);

        OrderSellDetailModel runner = strategy.isStopLossHit(order, 22469);
        assertTrue(runner.sellOrder());
        assertEquals(LOT, runner.quantity());
        assertEquals(OrderSellReason.TARGET_HIT, runner.reason());
    }

    @Test
    void putRunnerStopAfterPartialTargetSell_isLabelledTargetHit() {
        ActiveIndexOrder order = order(false, 22500, 22440, 22530, 3);

        OrderSellDetailModel partial = strategy.isTargetAchieved(order, 22439);
        order.incrementSoldQuantity(partial.quantity(), 140.0);

        OrderSellDetailModel runner = strategy.isStopLossHit(order, 22531);
        assertTrue(runner.sellOrder());
        assertEquals(LOT, runner.quantity());
        assertEquals(OrderSellReason.TARGET_HIT, runner.reason());
    }

    @Test
    void stopHitBeforeAnyTargetSell_staysStopLossHit() {
        ActiveIndexOrder order = order(true, 22500, 22560, 22470, 3);

        OrderSellDetailModel result = strategy.isStopLossHit(order, 22469);
        assertTrue(result.sellOrder());
        assertEquals(3 * LOT, result.quantity());
        assertEquals(OrderSellReason.STOP_LOSS_HIT, result.reason());
    }
    // ── Heikin-Ashi units and per-order state (TRADE-134) ──────────────────────────────────

    private static List<Candle> candles(double base, int count) {
        List<Candle> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double open = base + i;
            out.add(new Candle("2026-10-30T09:" + (15 + i) + ":00+0530", open, open + 2, open - 1, open + 1, 0L, 0L));
        }
        return out;
    }

    private static Date day(int dayOfMonth) {
        return Date.from(LocalDate.of(2026, 10, dayOfMonth).atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant());
    }

    private static ActiveIndexOrder datedOrder(Date date) {
        IndexOrderRequest request = IndexOrderRequest.builder("TestStrategy", "NIFTY 50", mock(Task.class))
                .optionSymbol("NIFTY26N0322500CE")
                .date(date)
                .buyThreshold(22500)
                .target(22560)
                .stopLoss(22470)
                .callOrder(true)
                .expirationTimestamp(375)
                .build();
        return new ActiveIndexOrder(request, 22500, 100, "2026-10-30 10:00:00", 3 * LOT, LOT);
    }

    /**
     * An option-based order ({@code NIFTY 50|ITM} legs) carries the OPTION symbol as its request index
     * ({@code OptionStrategyHandlerImpl.setSymbol}) and its stop in premium. The Heikin-Ashi candles
     * must therefore be the option's, so the revised stop is a premium level, not an index level.
     */
    @Test
    void optionBasedOrder_revisesStopInPremiumUnits() {
        String optionSymbol = "NIFTY26N0322500CE";
        CandleStore store = mock(CandleStore.class);
        when(store.updateAndGetMinuteData(anyString())).thenReturn(candles(22500, 5));
        when(store.updateAndGetMinuteData(optionSymbol)).thenReturn(candles(170, 5));
        PartialRevisingStopLoss pr = new PartialRevisingStopLoss(store);

        OptionBasedOrderRequest request = OptionBasedOrderRequest.builder("BHWT", optionSymbol, mock(Task.class))
                .buyThreshold(150).target(180).stopLoss(138).build();
        OptionBasedActiveOrder order = new OptionBasedActiveOrder(request, 150, 100, "2026-10-30 10:00:00", 3 * LOT, LOT);

        OrderSellDetailModel partial = pr.isTargetAchieved(order, 181);
        assertTrue(partial.sellOrder());
        assertEquals(2 * LOT, partial.quantity());
        assertTrue(order.getStopLoss() > 138 && order.getStopLoss() < 181,
                "stop must be a premium level between the original stop and LTP, was " + order.getStopLoss());
    }

    /**
     * The revision key used to be symbol + per-day minute ordinal, so the same contract entered at
     * the same minute on another day of its week collided with a stale entry and skipped revision.
     */
    @Test
    void sameContractSameMinuteOnAnotherDay_doesNotCollide() {
        CandleStore store = mock(CandleStore.class);
        when(store.updateAndGetMinuteData(anyString())).thenReturn(candles(22540, 5));
        PartialRevisingStopLoss pr = new PartialRevisingStopLoss(store);

        ActiveIndexOrder monday = datedOrder(day(26));
        pr.isTargetAchieved(monday, 22561);   // revises at candle count 5; the order then leaves by the clock
        ActiveIndexOrder wednesday = datedOrder(day(28));
        pr.isTargetAchieved(wednesday, 22561);

        assertEquals(monday.getStopLoss(), wednesday.getStopLoss(), 1e-9);
        assertTrue(wednesday.getStopLoss() > 22470);
    }

    @Test
    void revisionStateIsReleasedWhenTheOrderCloses() {
        CandleStore store = mock(CandleStore.class);
        when(store.updateAndGetMinuteData(anyString())).thenReturn(candles(22540, 5));
        PartialRevisingStopLoss pr = new PartialRevisingStopLoss(store);

        ActiveIndexOrder viaStop = datedOrder(day(26));
        OrderSellDetailModel partial = pr.isTargetAchieved(viaStop, 22561);
        viaStop.incrementSoldQuantity(partial.quantity(), 140.0);
        assertEquals(1, pr.trackedOrderCount());
        assertTrue(pr.isStopLossHit(viaStop, 22400).sellOrder());
        assertEquals(0, pr.trackedOrderCount());

        ActiveIndexOrder viaClock = datedOrder(day(27));
        pr.isTargetAchieved(viaClock, 22561);
        assertEquals(1, pr.trackedOrderCount());
        pr.onOrderClosed(viaClock);                 // time exits bypass the strategy; the executor calls this
        assertEquals(0, pr.trackedOrderCount());
        assertFalse(pr.isStopLossHit(datedOrder(day(29)), 22480).sellOrder());
    }
}
