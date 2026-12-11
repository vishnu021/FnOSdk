package com.vish.fno.strategy.orderflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LotSplitTest {

    @ParameterizedTest(name = "{0} lots -> sell {1}")
    @CsvSource({"1,1", "2,2", "3,2", "4,3", "5,3", "6,4", "7,4", "8,5", "9,6", "12,8"})
    void lotsToSell(int total, int sell) {
        assertEquals(sell, LotSplit.lotsToSell(total));
    }

    @Test
    void totalLots() {
        assertEquals(3, LotSplit.totalLots(195, 65));
        assertEquals(1, LotSplit.totalLots(195, 0));
    }
}
