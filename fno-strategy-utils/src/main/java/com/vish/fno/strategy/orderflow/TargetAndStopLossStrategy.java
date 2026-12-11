package com.vish.fno.strategy.orderflow;

import com.vish.fno.model.order.activeorder.ActiveOrder;
import com.vish.fno.model.order.OrderSellDetailModel;

public interface TargetAndStopLossStrategy {
    OrderSellDetailModel isTargetAchieved(ActiveOrder order, double ltp);
    OrderSellDetailModel isStopLossHit(ActiveOrder order, double ltp);

    /**
     * Called by the order executor once an order is fully sold, whatever the reason (target, stop,
     * clock, max-hold, forced exit), so a policy can release any per-order state it keeps. The clock
     * and max-hold exits in {@link OrderManagerUtils#isExitCondition} return before the policy is
     * consulted, so this is the only point at which every close is visible. Default: nothing to release.
     *
     * @param order the order that has just closed
     * @since 1.1
     */
    default void onOrderClosed(ActiveOrder order) {
        // stateless policies keep nothing per order
    }
}
