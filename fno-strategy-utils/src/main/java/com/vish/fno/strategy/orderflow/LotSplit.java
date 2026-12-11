package com.vish.fno.strategy.orderflow;

/**
 * How many lots a partial-target exit sells at the target, shared by {@link PartialRevisingStopLoss}
 * and {@link PartialTargetRunnerStopLoss} so the two policies can never disagree on the split.
 *
 * <p>Moved unchanged out of {@code PartialRevisingStopLoss} (TRADE-134): 1 → 1, 2–3 → 2, 4–5 → 3,
 * 6–7 → 4, otherwise two thirds rounded down. At 1 and 2 lots the whole position is sold, so both
 * policies are FIXED there.
 */
final class LotSplit {

    private LotSplit() {
    }

    static int lotsToSell(int totalLots) {
        return switch (totalLots) {
            case 1 -> 1;
            case 2, 3 -> 2;
            case 4, 5 -> 3;
            case 6, 7 -> 4;
            default -> (totalLots * 2) / 3;
        };
    }

    /** Whole lots in a quantity; a zero lot size counts as one lot, as before. */
    static int totalLots(int quantity, int lotSize) {
        if (lotSize == 0) {
            return 1;
        }
        return quantity / lotSize;
    }
}
