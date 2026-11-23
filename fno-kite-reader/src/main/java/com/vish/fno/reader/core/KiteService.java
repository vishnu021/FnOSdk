package com.vish.fno.reader.core;

import com.vish.fno.model.order.StrikePolicy;
import com.vish.fno.reader.model.InstrumentSummary;
import com.vish.fno.reader.model.KiteOpenOrder;
import com.vish.fno.reader.util.OptionPriceUtils;
import com.zerodhatech.models.CombinedMarginData;
import com.zerodhatech.models.HistoricalData;
import com.zerodhatech.models.Instrument;
import com.zerodhatech.models.MarginCalculationParams;
import com.zerodhatech.models.Order;
import com.zerodhatech.models.OrderParams;
import com.zerodhatech.models.OrderResponse;
import com.zerodhatech.models.Position;
import com.zerodhatech.ticker.OnOrderUpdate;
import com.zerodhatech.ticker.OnTicks;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import static com.vish.fno.util.FnoConstants.BANKEX;
import static com.vish.fno.util.FnoConstants.MINUTE;
import static com.vish.fno.util.FnoConstants.NIFTY_50;
import static com.vish.fno.util.FnoConstants.NIFTY_BANK;
import static com.vish.fno.util.FnoConstants.SENSEX;
import static com.vish.fno.util.time.TimeUtils.getClosingTime;
import static com.vish.fno.util.time.TimeUtils.getOpeningTime;

@Slf4j
@SuppressWarnings("PMD.TooManyStaticImports")
public class KiteService {

    /** Shared PMD suppression key — the literal appears on several deliberately-broad catches. */
    private static final String SUPPRESS_GENERIC_CATCH = "PMD.AvoidCatchingGenericException";
    private static final long QUICK_REST_LOCK_TIMEOUT_MS = 2000;
    private static final List<String> defaultIndices = List.of(NIFTY_50, NIFTY_BANK, BANKEX, SENSEX);

    private final KiteSession session;
    private final KiteOrderExecutor orderExecutor;
    private final HistoricalDataProvider dataProvider;
    private final InstrumentCache instrumentCache;
    private final KiteWebSocket kiteWebSocket;
    private final QuickQuoteClient quickQuoteClient;
    /** ADR 0062 — when false, keep the legacy strike collapse. See {@link #getOptionStock}. */
    private final boolean strikePolicyCorrectionEnabled;
    private boolean itmOptionsAppended;

    public KiteService(String apiSecret,
                       String apiKey,
                       String userId,
                       List<String> nifty100Symbols,
                       boolean placeOrders,
                       boolean connectToWebSocket,
                       boolean strikePolicyCorrectionEnabled) {
        this.strikePolicyCorrectionEnabled = strikePolicyCorrectionEnabled;
        this.session = new KiteSession(apiKey, userId, apiSecret, placeOrders);
        this.instrumentCache = new InstrumentCache(nifty100Symbols, session);
        this.dataProvider = new HistoricalDataProvider(session, instrumentCache);
        this.orderExecutor = new KiteOrderExecutor(session, instrumentCache);
        this.kiteWebSocket = new KiteWebSocket(connectToWebSocket, instrumentCache);
        this.quickQuoteClient = new QuickQuoteClient(session, instrumentCache, QUICK_REST_LOCK_TIMEOUT_MS);
    }

    public void authenticate(String requestToken) {
        session.authenticate(requestToken, () -> {
            for (String index : defaultIndices) {
                appendAllOptionsForIndex(index);
            }
            kiteWebSocket.initialize(session.getKiteSdk());
        });
    }

    /**
     * Batched last-traded prices on a dedicated 2 s lock (never the shared API lock).
     * Symbols the broker did not return are absent from the map; total failure yields an empty map.
     */
    public Map<String, Double> getLtpQuick(List<String> symbols) {
        return quickQuoteClient.getLtp(symbols);
    }

    /**
     * Broker net positions (trading symbol to net quantity) on the dedicated 2 s lock.
     * Empty Optional means the call failed, as distinct from an empty map (no positions).
     */
    public Optional<Map<String, Integer>> getNetPositionQuantitiesQuick() {
        return quickQuoteClient.getNetPositionQuantities();
    }

    /**
     * Per-order filled quantities (Kite order id to filled quantity) from the broker order book on the
     * dedicated 2 s lock. Empty Optional means the call failed, as distinct from an empty map (no orders);
     * an order id absent from the map must be treated as unknown, never as 0.
     */
    public Optional<Map<String, Integer>> getOrderFilledQuantitiesQuick() {
        return quickQuoteClient.getOrderFilledQuantities();
    }

    public boolean isInitialised() {
        return session.isInitialised();
    }

    public Optional<HistoricalData> getEntireDayHistoricalData(Date fromDate, Date toDate, String symbol, String interval) {
        return dataProvider.getHistoricalData(fromDate, toDate, symbol, interval);
    }

    /**
     * Retrieves historical market data with optional continuous contract support.
     *
     * <p>This method calls the Kite Connect API to fetch historical candlestick data.
     * The continuous parameter enables access to expired futures/options contracts data
     * by stitching together data from multiple contract expiries.
     *
     * @param from Start date for historical data
     * @param to End date for historical data
     * @param symbol Trading symbol (instrument token will be resolved internally)
     * @param interval Data interval (minute, day, etc.)
     * @param continuous Enable continuous contract mode for futures/options
     * @return HistoricalData object containing candlestick data, empty if unavailable
     */
    public Optional<HistoricalData> getHistoricalData(Date from, Date to, String symbol, String interval, boolean continuous) {
        return dataProvider.getHistoricalData(from, to, symbol, interval, continuous);
    }

    public String getITMStock(String indexSymbol, double price, boolean isCall) {
        return OptionPriceUtils.getITMStock(indexSymbol, price, isCall, instrumentCache.getInstruments());
    }

    public String getOTMStock(String indexSymbol, double price, boolean isCall) {
        return OptionPriceUtils.getOTMStock(indexSymbol, price, isCall, instrumentCache.getInstruments());
    }

    /**
     * Resolve the option symbol for an entry.
     *
     * <p><b>ADR 0062.</b> {@link StrikePolicy} documents
     * {@code targetStrike = ATM + (isCall ? -1 : +1) * offset * strikeInterval}. Production never
     * implemented it: all five values collapsed onto {@link #getITMStock} / {@link #getOTMStock},
     * floor/ceiling helpers that take no offset — so {@code ATM} resolved one strike
     * in-the-money and {@code ITM_2} / {@code OTM_2} were unreachable, silently.
     *
     * <p>Correcting this changes the strike of <b>every production option order</b>, so it is
     * gated on {@code order.strikePolicyCorrectionEnabled}, default {@code false}. Both candidates
     * are computed on every call and the shadow line is logged whenever they differ, in <b>either</b>
     * flag state — with the flag off it measures what the fix would change; with it on it should
     * fall silent, which is the go-live check.
     *
     * <p>Evidence (2026-09-05, 78 matched prod/backtest pairs): the rules disagree on 49% of orders
     * even when both see an identical spot to the paisa, and each reproduces its own side 78/78.
     * Strike moneyness is separately P&amp;L-neutral (r = -0.009 over 1,693 orders), so this is a
     * correctness change, not a performance one.
     */
    public String getOptionStock(String indexSymbol, double price, boolean isCall, StrikePolicy policy) {
        String selected = OptionPriceUtils.getStrikeForEntry(
                indexSymbol, price, isCall, policy, instrumentCache.getInstruments(),
                strikePolicyCorrectionEnabled);
        logStrikePolicyShadow(indexSymbol, price, isCall, policy, selected);
        return selected;
    }

    /**
     * Never allowed to affect the returned symbol — a fault in the shadow path must not disturb
     * order placement, so the whole computation is guarded.
     */
    @SuppressWarnings(SUPPRESS_GENERIC_CATCH) // deliberate: see the javadoc above —
    // this is a diagnostics-only shadow path and ANY fault in it, including an unchecked one from
    // the instrument cache, must be swallowed rather than propagate into order placement.
    private void logStrikePolicyShadow(String indexSymbol, double price, boolean isCall,
                                       StrikePolicy policy, String selected) {
        try {
            String other = OptionPriceUtils.getStrikeForEntry(
                    indexSymbol, price, isCall, policy, instrumentCache.getInstruments(),
                    !strikePolicyCorrectionEnabled);
            if (other != null && !other.isBlank() && !other.equals(selected)) {
                String legacy = strikePolicyCorrectionEnabled ? other : selected;
                String corrected = strikePolicyCorrectionEnabled ? selected : other;
                log.info("STRIKE_POLICY_SHADOW: index={} price={} leg={} policy={} legacy={} corrected={} (ADR 0062 — live={})",
                        indexSymbol, price, isCall ? "CE" : "PE", policy, legacy, corrected,
                        strikePolicyCorrectionEnabled ? "corrected" : "legacy");
            }
        } catch (RuntimeException e) {
            log.warn("STRIKE_POLICY_SHADOW failed for index={} policy={}: {}", indexSymbol, policy, e.getMessage());
        }
    }

    public void setOnTickerArrivalListener(OnTicks onTickerArrivalListener) {
        if (onTickerArrivalListener == null) {
            return;
        }
        this.kiteWebSocket.setOnTickerArrivalListener(onTickerArrivalListener);
    }

    public void setOnOrderUpdateListener(OnOrderUpdate onOrderUpdateListener) {
        if (onOrderUpdateListener == null) {
            return;
        }
        this.kiteWebSocket.setOnOrderUpdateListener(onOrderUpdateListener);
    }

    public Optional<Long> getInstrument(String symbol) {
        return instrumentCache.getInstrument(symbol);
    }

    public String getSymbol(long token) {
        return instrumentCache.getSymbol(token);
    }

    public void appendWebSocketSymbolsList(List<String> symbols, boolean addFutures) {
        kiteWebSocket.appendWebSocketSymbolsList(symbols, addFutures);
    }

    public List<InstrumentSummary> getFilteredInstruments() {
        return instrumentCache.getAllInstruments();
    }

    public boolean isExpiryDayForOption(String optionSymbol, Date date) {
        return instrumentCache.isExpiryDayForOption(optionSymbol, date);
    }

    public boolean isExpiryDayForIndex(String indexName, Date date) {
        return instrumentCache.isExpiryDayForIndex(indexName, date);
    }

    /**
     * Calendar days from {@code date} to the nearest option expiry for the index (0 == expiry
     * day), derived from the broker's real instrument expiry dates (holiday-proof). Empty when
     * no option instrument for the index expires on or after the date. Supports the ADR-0068
     * {@code maxDaysToExpiry} entry gate; backtest overrides this with a schedule-derived value.
     */
    public OptionalInt daysToExpiryForIndex(String indexName, Date date) {
        return instrumentCache.daysToExpiryForIndex(indexName, date);
    }

    public OrderResponse placeOptionOrder(OrderParams orderParams) {
        return orderExecutor.placeOptionOrder(orderParams);
    }

    public Optional<KiteOpenOrder> buyOrder(String symbol, int orderSize, String tag, boolean isPlaceOrder) {
        return orderExecutor.buyOrder(symbol, orderSize, tag, isPlaceOrder);
    }

    public Optional<KiteOpenOrder> sellOrder(String symbol, int orderSize, String tag, boolean isPlaceOrder) {
//        TODO: log at end of session
//        if (log.isDebugEnabled()) {
//            orderExecutor.logExistingOrdersAndPositions(symbol, tag);
//        }
        return orderExecutor.sellOrder(symbol, orderSize, tag, isPlaceOrder);
    }

    public Order cancelOrder(String orderId, String variety) {
        return orderExecutor.cancelOrder(orderId, variety);
    }

    public List<Order> getOrders() {
        return orderExecutor.getOrders();
    }

    public Map<String, List<Position>> getPositions() {
        return orderExecutor.getPositions();
    }

    /**
     * Broker-computed margin and charges for a multi-leg basket, without placing anything.
     *
     * <p>This is the only way to learn what a hedged option structure actually costs to hold:
     * {@code initialMargin} is the requirement before the basket, {@code finalMargin} the
     * requirement with it, and each entry in {@code orders} carries that leg's SPAN
     * ({@code span}), extreme-loss margin ({@code exposure}) and {@code charges} breakdown.
     * For a defined-risk spread the netted {@code finalMargin.total} is the number that
     * decides whether the structure is fundable — assuming ELM nets across the legs, which
     * is exactly what this call exists to verify rather than assume.
     *
     * <p>Rate-limited and fail-safe like every other broker call: any Kite/IO/JSON fault is
     * logged and returns {@link Optional#empty()} rather than propagating.
     *
     * @param legs              one entry per leg; quantity is in units, not lots
     * @param considerPositions whether to net against currently open positions
     * @param compact           request the compact response (per-leg charges omitted by the broker)
     * @return the combined margin data, or empty if not initialised or the call failed
     */
    public Optional<CombinedMarginData> getBasketMargin(List<MarginCalculationParams> legs,
                                                        boolean considerPositions,
                                                        boolean compact) {
        if (legs == null || legs.isEmpty()) {
            log.warn("BASKET_MARGIN: no legs supplied, skipping call");
            return Optional.empty();
        }
        if (!session.isInitialised()) {
            log.warn("BASKET_MARGIN: kite session not initialised, cannot price {} leg(s)", legs.size());
            return Optional.empty();
        }
        return session.executeWithLockSafe(
                () -> Optional.ofNullable(
                        session.getKiteSdk().getCombinedMarginCalculation(legs, considerPositions, compact)),
                "getBasketMargin",
                Optional.empty());
    }

    @SuppressWarnings(SUPPRESS_GENERIC_CATCH)
    public void appendIndexITMOptions() {
        if (kiteWebSocket.isConnectToWebSocket() && !itmOptionsAppended) {
            try {
                List<String> indicesITMOptionSymbols = getDefaultOptionSymbols();
                appendWebSocketSymbolsList(indicesITMOptionSymbols, false);
            } catch (Exception e) {
                log.error("Failed to get the ITM option symbols, appending : {}", itmOptionsAppended, e);
                return;
            }
        }
        itmOptionsAppended = true;
    }

    @SuppressWarnings(SUPPRESS_GENERIC_CATCH)
    public void appendAllOptionsForIndex(String indexSymbol) {
        if (kiteWebSocket.isConnectToWebSocket()) {
            try {
                List<String> optionSymbols = OptionPriceUtils.getAllOptionSymbols(
                    indexSymbol,
                    instrumentCache.getInstruments()
                );
                log.info("Adding {} {} option symbols to WebSocket subscription list", optionSymbols.size(), indexSymbol);
                kiteWebSocket.appendWebSocketSymbolsList(optionSymbols, false);
            } catch (Exception e) {
                log.error("Failed to get {} option symbols", indexSymbol, e);
            }
        }
    }

    public void forceWebSocketResubscribe() {
        kiteWebSocket.forceResubscribe();
    }

    public void rebuildWebSocket() {
        kiteWebSocket.rebuild(session.getKiteSdk());
    }

    /**
     * Stops the live tick feed for good (auto-reconnect off, then disconnect). For application shutdown:
     * call it before any tick consumer is torn down, so the reader thread delivers no tick to a closed writer.
     */
    public void disconnectWebSocket() {
        kiteWebSocket.disconnect();
    }

    public List<Long> getSubscribedWebSocketTokens() {
        return kiteWebSocket.getSubscribedTokens();
    }

    public int getSubscribedWebSocketTokensCount() {
        return kiteWebSocket.getSubscribedTokensCount();
    }

    public boolean isSymbolSubscribed(String symbol) {
        return kiteWebSocket.isSymbolSubscribed(symbol);
    }

    @SuppressWarnings(SUPPRESS_GENERIC_CATCH)
    public List<String> getAllOptionSymbols(String indexSymbol) {
        try {
            return OptionPriceUtils.getAllOptionSymbols(indexSymbol, instrumentCache.getInstruments());
        } catch (Exception e) {
            log.error("Failed to get option symbols for {}: {}", indexSymbol, e.getMessage());
            return List.of();
        }
    }

    public List<Instrument> getInstruments() {
        return instrumentCache.getInstruments();
    }

    public int getInstrumentCacheSize() {
        return instrumentCache.getInstrumentMapSize();
    }

    public Optional<Integer> getLotSizeFromFuture(String indexName) {
        return instrumentCache.getLotSizeFromFuture(indexName);
    }

    public Map<String, Integer> getAllFutureLotSizeInfo() {
        return instrumentCache.getAllFutureLotSizeInfo();
    }

    private List<String> getDefaultOptionSymbols() {
        List<String> indexOptionSymbols = new ArrayList<>();
        for (String index : defaultIndices) {
            identifyStrikePriceAndAppend(indexOptionSymbols, index);
        }
        return indexOptionSymbols;
    }

    private void identifyStrikePriceAndAppend(List<String> indexOptionSymbols, String index) {
        getEntireDayHistoricalData(getOpeningTime(), getClosingTime(), index, MINUTE)
                .ifPresent(niftyData -> appendOptionSymbols(niftyData, indexOptionSymbols, index));
    }

    private void appendOptionSymbols(HistoricalData data, List<String> indicesOptionSymbols, String index) {
        if (data.dataArrayList.isEmpty()) {
            log.warn("no data received, is the market open ?");
            return;
        }
        double openPrice = data.dataArrayList.get(0).open;
        indicesOptionSymbols.add(getITMStock(index, openPrice, true));
        indicesOptionSymbols.add(getITMStock(index, openPrice, false));
        indicesOptionSymbols.add(getOTMStock(index, openPrice, true));
        indicesOptionSymbols.add(getOTMStock(index, openPrice, false));
    }
}
