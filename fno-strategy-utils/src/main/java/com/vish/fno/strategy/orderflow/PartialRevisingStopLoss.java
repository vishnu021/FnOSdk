package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.Candle;
import com.vish.fno.model.order.OrderSellDetailModel;
import com.vish.fno.model.order.OrderSellReason;
import com.vish.fno.model.order.activeorder.ActiveOrder;
import com.vish.fno.util.candle.HeikinAshi;
import com.vish.fno.util.candle.store.CandleStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@RequiredArgsConstructor
public class PartialRevisingStopLoss extends AbstractTargetAndStopLossStrategy {
    private static final int TIMEFRAME = 1;
    private final CandleStore candleStore;

    /**
     * Tracks last HA candle count per order to prevent redundant per-tick SL revision. Released when
     * this policy closes the order and in {@link #onOrderClosed}, which the executor calls for every
     * close (the clock and max-hold exits never reach this policy).
     */
    private final Map<String, Integer> lastRevisionCandleCount = new ConcurrentHashMap<>();

    @Override
    public OrderSellDetailModel isTargetAchieved(ActiveOrder order, double ltp) {
        if(checkTargetAchieved(order, ltp)) {
            int totalLots = LotSplit.totalLots(order.getBuyQuantity(), order.getLotSize());

            // if low quantity was bought initially
            if(totalLots < 2) {
                log.info("Target achieved for order: {} ltp: {}", order, ltp);
                release(order);
                return new OrderSellDetailModel(true, order.getBuyQuantity(), OrderSellReason.TARGET_HIT, order);
            }

            // if high quantity was bought, check if some quantity was not sold
            if(totalLots > 2 && order.getSoldQuantity() == 0) {
                // selling some lots
                int lotsToSell = LotSplit.lotsToSell(totalLots);
                log.info("Target achieved for order : {} ltp: {}, selling : {} out of total : {}",
                        order, ltp, (lotsToSell * order.getLotSize()), order.getBuyQuantity());
                reviseStopLoss(order, ltp);
                return new OrderSellDetailModel(true, lotsToSell * order.getLotSize(), OrderSellReason.TARGET_HIT, order);
            }

            if(order.getSoldQuantity() > 0) {
                // some orders were already sold, now stopLoss will be revised till its hit
                reviseStopLoss(order, ltp);
                return new OrderSellDetailModel(false);
            }
            log.info("Call target achieved for order : {} ltp: {}",  order, ltp);
            release(order);
            return new OrderSellDetailModel(true, order.getBuyQuantity(), OrderSellReason.TARGET_HIT, order);
        }
        return new OrderSellDetailModel(false);
    }

    /**
     * Once the partial target sell has banked lots, the remaining runner's stop exit is labelled
     * TARGET_HIT: SellOrderExecutor feeds the literal STOP_LOSS_HIT to the ADR-0054 sameStrikeCooldown /
     * lossStreakBreaker rails, and a trade that already banked its target is not a loss event.
     * Quantity and price are unchanged; a stop hit before any sell stays STOP_LOSS_HIT.
     */
    @Override
    public OrderSellDetailModel isStopLossHit(ActiveOrder order, double ltp) {
        if (order.getSoldQuantity() > 0 && checkStopLossHit(order, ltp)) {
            int remaining = order.getBuyQuantity() - order.getSoldQuantity();
            log.info("Runner stop hit after partial target sell, ltp: {}, selling remaining {} as TARGET_HIT, order: {}",
                    ltp, remaining, order);
            release(order);
            return new OrderSellDetailModel(true, remaining, OrderSellReason.TARGET_HIT, order);
        }
        OrderSellDetailModel result = super.isStopLossHit(order, ltp);
        if (result.sellOrder()) {
            release(order);
        }
        return result;
    }

    /** Releases this order's revision state; safe to call more than once or for an unknown order. */
    @Override
    public void onOrderClosed(ActiveOrder order) {
        release(order);
    }

    /**
     * Revises the stop-loss based on the latest Heikin-Ashi candle.
     * Only revises when a new HA candle has formed (candle count changed),
     * preventing redundant revision on every tick within the same candle.
     *
     * <p>Units: the candles are those of {@code order.getOrderRequest().getIndex()}, which is the index
     * for index and tick orders (stop in index points) and the option's own trading symbol for
     * option-based orders ({@code OptionStrategyHandlerImpl.setSymbol}; stop in premium). Both pairs
     * are like for like, pinned by {@code optionBasedOrder_revisesStopInPremiumUnits}.
     */
    private void reviseStopLoss(ActiveOrder order, double ltp) {
        boolean isCallOrder = order.isCallOrder();
        String index = order.getOrderRequest().getIndex();
        List<Candle> candles = candleStore.updateAndGetMinuteData(index);
        if (candles == null || candles.isEmpty()) {
            return;
        }

        List<Candle> heikinAshiCandles = HeikinAshi.getIntradayCompleteCandle(candles, TIMEFRAME);
        if (heikinAshiCandles.isEmpty()) {
            return;
        }

        // Only revise when a new HA candle has formed (skip redundant per-tick checks)
        int currentCandleCount = heikinAshiCandles.size();
        String orderKey = orderKey(order);
        Integer lastCount = lastRevisionCandleCount.get(orderKey);
        if (lastCount != null && lastCount == currentCandleCount) {
            return; // same candle as last revision — no change possible
        }
        lastRevisionCandleCount.put(orderKey, currentCandleCount);

        Candle lastCandle = heikinAshiCandles.get(currentCandleCount - 1);
        double newStopLoss = isCallOrder ? lastCandle.low() : lastCandle.high();
        boolean shouldUpdate = isCallOrder
                ? newStopLoss > order.getStopLoss()
                : newStopLoss < order.getStopLoss();

        if (shouldUpdate) {
            log.info("Revising stopLoss to: {}, ltp: {} for order: {}", newStopLoss, ltp, order);
            order.setStopLoss(newStopLoss);
        }
    }

    /**
     * Symbol + signal date + entry minute. The entry minute alone is a per-day ordinal (0..375), so
     * without the date the same contract entered at the same minute on another day of its week
     * collided with a stale entry and skipped its revision (TRADE-134).
     */
    private static String orderKey(ActiveOrder order) {
        Date date = order.getOrderRequest().getDate();
        return order.getTradingSymbol() + "-" + (date == null ? 0L : date.getTime()) + "-" + order.getEntryTimeStamp();
    }

    private void release(ActiveOrder order) {
        lastRevisionCandleCount.remove(orderKey(order));
    }

    /** Number of orders whose revision state is held; for tests. */
    int trackedOrderCount() {
        return lastRevisionCandleCount.size();
    }
}
