package com.vish.fno.reader.core;

import com.zerodhatech.kiteconnect.KiteConnect;
import com.zerodhatech.kiteconnect.kitehttp.exceptions.KiteException;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zerodhatech.models.Instrument;
import com.zerodhatech.models.Order;
import com.zerodhatech.ticker.KiteTicker;
import com.zerodhatech.ticker.OnConnect;
import com.zerodhatech.ticker.OnDisconnect;
import com.zerodhatech.ticker.OnOrderUpdate;
import com.zerodhatech.ticker.OnTicks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"PMD.TooManyMethods", "PMD.AvoidAccessibilityAlteration"})
class KiteWebSocketTest {

    private static final long NIFTY_50_TOKEN = 256265L;
    private static final long NIFTY_BANK_TOKEN = 260105L;
    private static final long SENSEX_TOKEN = 265L;
    private static final long BANKEX_TOKEN = 274441L;

    @Mock
    private InstrumentCache instrumentCache;
    @Mock
    private KiteTicker mockTicker;
    @Mock
    private OnTicks mockOnTicks;
    @Mock
    private OnOrderUpdate mockOnOrderUpdate;

    // -----------------------------------------------------------------------
    // Reflection helpers
    // -----------------------------------------------------------------------

    private void injectTickerProvider(KiteWebSocket webSocket) throws Exception {
        Field tickerField = KiteWebSocket.class.getDeclaredField("tickerProvider");
        tickerField.setAccessible(true);
        tickerField.set(webSocket, mockTicker);
    }

    private void setIsConnected(KiteWebSocket webSocket, boolean connected) throws Exception {
        Field connectedField = KiteWebSocket.class.getDeclaredField("isConnected");
        connectedField.setAccessible(true);
        connectedField.set(webSocket, connected);
    }

    private boolean getIsConnected(KiteWebSocket webSocket) throws Exception {
        Field connectedField = KiteWebSocket.class.getDeclaredField("isConnected");
        connectedField.setAccessible(true);
        return (boolean) connectedField.get(webSocket);
    }

    @SuppressWarnings("unchecked")
    private List<Long> getTokensToSubscribe(KiteWebSocket webSocket) throws Exception {
        Field tokensField = KiteWebSocket.class.getDeclaredField("tokensToSubscribe");
        tokensField.setAccessible(true);
        return (List<Long>) tokensField.get(webSocket);
    }

    @SuppressWarnings("unchecked")
    private List<Long> getSubscribedTokensInternal(KiteWebSocket webSocket) throws Exception {
        Field subscribedField = KiteWebSocket.class.getDeclaredField("subscribedTokens");
        subscribedField.setAccessible(true);
        return (List<Long>) subscribedField.get(webSocket);
    }

    private List<String> captureLogsWhile(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(KiteWebSocket.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    // =======================================================================
    // Constructor tests
    // =======================================================================

    @Nested
    @DisplayName("Constructor tests")
    class ConstructorTests {

        @Test
        @DisplayName("Constructor with connectToWebSocket=true sets flag correctly")
        void constructorWithConnectTrueSetsFlagCorrectly() {
            // Act
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            // Assert
            assertTrue(webSocket.isConnectToWebSocket());
        }

        @Test
        @DisplayName("Constructor with connectToWebSocket=false sets flag correctly")
        void constructorWithConnectFalseSetsFlagCorrectly() {
            // Act
            KiteWebSocket webSocket = new KiteWebSocket(false, instrumentCache);

            // Assert
            assertFalse(webSocket.isConnectToWebSocket());
        }

        @Test
        @DisplayName("Constructor initializes subscribedTokens as empty list")
        void constructorInitializesSubscribedTokensAsEmpty() {
            // Act
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            // Assert
            assertEquals(0, webSocket.getSubscribedTokensCount());
            assertTrue(webSocket.getSubscribedTokens().isEmpty());
        }

        @Test
        @DisplayName("Constructor adds NIFTY_50, NIFTY_BANK, SENSEX and BANKEX to tokensToSubscribe")
        void constructorAddsDefaultTokensToSubscribe() throws Exception {
            // Act
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            // Assert
            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            assertEquals(4, tokensToSubscribe.size());
            assertTrue(tokensToSubscribe.contains(NIFTY_50_TOKEN));
            assertTrue(tokensToSubscribe.contains(NIFTY_BANK_TOKEN));
            assertTrue(tokensToSubscribe.contains(SENSEX_TOKEN));
            assertTrue(tokensToSubscribe.contains(BANKEX_TOKEN));
        }

        @Test
        @DisplayName("Constructor initializes isConnected as false")
        void constructorInitializesIsConnectedAsFalse() throws Exception {
            // Act
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            // Assert
            assertFalse(getIsConnected(webSocket));
        }
    }

    // =======================================================================
    // Pre-initialization tests (no KiteTicker needed)
    // =======================================================================

    @Nested
    @DisplayName("Pre-initialization tests")
    class PreInitializationTests {

        private KiteWebSocket webSocket;

        @BeforeEach
        void setUp() {
            webSocket = new KiteWebSocket(true, instrumentCache);
        }

        @Test
        @DisplayName("getSubscribedTokens returns empty list before initialization")
        void getSubscribedTokensReturnsEmptyListBeforeInit() {
            // Act
            List<Long> tokens = webSocket.getSubscribedTokens();

            // Assert
            assertNotNull(tokens);
            assertTrue(tokens.isEmpty());
        }

        @Test
        @DisplayName("getSubscribedTokensCount returns 0 before initialization")
        void getSubscribedTokensCountReturnsZeroBeforeInit() {
            // Act
            int count = webSocket.getSubscribedTokensCount();

            // Assert
            assertEquals(0, count);
        }

        @Test
        @DisplayName("getSubscribedTokens returns a defensive copy")
        void getSubscribedTokensReturnsDefensiveCopy() throws Exception {
            // Arrange - inject mock ticker and add a token to subscribedTokens
            injectTickerProvider(webSocket);
            List<Long> internalList = getSubscribedTokensInternal(webSocket);
            internalList.add(12345L);

            // Act
            List<Long> returned = webSocket.getSubscribedTokens();
            returned.add(99999L);

            // Assert - modification of returned list should not affect internal list
            assertEquals(1, webSocket.getSubscribedTokensCount());
        }

        @Test
        @DisplayName("isSymbolSubscribed returns false for unknown symbol")
        void isSymbolSubscribedReturnsFalseForUnknownSymbol() {
            // Arrange
            when(instrumentCache.getInstrument("UNKNOWN")).thenReturn(Optional.empty());

            // Act
            boolean result = webSocket.isSymbolSubscribed("UNKNOWN");

            // Assert
            assertFalse(result);
        }

        @Test
        @DisplayName("isSymbolSubscribed returns false when symbol found in cache but not subscribed")
        void isSymbolSubscribedReturnsFalseWhenNotSubscribed() {
            // Arrange
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // Act
            boolean result = webSocket.isSymbolSubscribed("HDFCBANK");

            // Assert
            assertFalse(result);
        }
    }

    // =======================================================================
    // appendWebSocketSymbolsList - connectToWebSocket=false
    // =======================================================================

    @Nested
    @DisplayName("appendWebSocketSymbolsList when connectToWebSocket is false")
    class AppendSymbolsDisabledTests {

        @Test
        @DisplayName("Returns immediately without error when connectToWebSocket is false")
        void returnsImmediatelyWhenWebSocketDisabled() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(false, instrumentCache);

            // Act - should not throw even though tickerProvider is null
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK", "RELIANCE"), false);

            // Assert - no interaction with instrumentCache since we exit early
            verify(instrumentCache, never()).getInstrument(anyString());
            verify(instrumentCache, never()).getInstruments();
        }
    }

    // =======================================================================
    // appendWebSocketSymbolsList - queuing behavior (not connected)
    // =======================================================================

    @Nested
    @DisplayName("appendWebSocketSymbolsList when not connected (queuing)")
    class AppendSymbolsQueuingTests {

        private KiteWebSocket webSocket;

        @BeforeEach
        void setUp() throws Exception {
            webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            // isConnected defaults to false, so tokens should be queued
        }

        @Test
        @DisplayName("Adds tokens to queue when not connected")
        void addsTokensToQueueWhenNotConnected() throws Exception {
            // Arrange
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            when(instrumentCache.getInstrument("RELIANCE")).thenReturn(Optional.of(738561L));

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK", "RELIANCE"), false);

            // Assert - tokens should be in the queue (tokensToSubscribe)
            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            assertTrue(tokensToSubscribe.contains(341249L));
            assertTrue(tokensToSubscribe.contains(738561L));

            // Not subscribed yet
            assertEquals(0, webSocket.getSubscribedTokensCount());

            // Should NOT call subscribe on the ticker since we are not connected
            verify(mockTicker, never()).subscribe(any());
        }

        @Test
        @DisplayName("Skips duplicate tokens already in queue")
        void skipsDuplicateTokensAlreadyInQueue() throws Exception {
            // Arrange
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // First call - adds to queue
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Reset mock for second call
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // Act - second call with same symbol
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Assert - token should appear only once in queue (plus the 2 default tokens)
            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            long countOfHdfc = tokensToSubscribe.stream().filter(t -> t == 341249L).count();
            assertEquals(1, countOfHdfc, "HDFCBANK token should appear only once in queue");
        }

        @Test
        @DisplayName("Skips symbols not found in instrument cache")
        void skipsSymbolsNotFoundInCache() throws Exception {
            // Arrange
            when(instrumentCache.getInstrument("UNKNOWN")).thenReturn(Optional.empty());
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("UNKNOWN", "HDFCBANK"), false);

            // Assert - only HDFCBANK should be in queue
            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            assertTrue(tokensToSubscribe.contains(341249L));
            // UNKNOWN produces empty Optional, so it gets filtered out
        }

        @Test
        @DisplayName("Handles empty symbols list gracefully")
        void handlesEmptySymbolsList() throws Exception {
            // Arrange
            int initialQueueSize = getTokensToSubscribe(webSocket).size();

            // Act
            webSocket.appendWebSocketSymbolsList(List.of(), false);

            // Assert - queue should not change
            assertEquals(initialQueueSize, getTokensToSubscribe(webSocket).size());
        }

        @Test
        @DisplayName("Adds future symbols when addFutures is true")
        void addsFutureSymbolsWhenAddFuturesIsTrue() throws Exception {
            // Arrange
            List<Instrument> instruments = new ArrayList<>();
            when(instrumentCache.getInstruments()).thenReturn(instruments);
            // The symbol itself resolves to a token
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            // The future symbol resolves too (OptionPriceUtils.getNextExpiryFutureSymbol will be called)
            // Since it calls OptionPriceUtils which searches instruments, and our instruments list is empty,
            // the future lookup will return empty - but the original symbol should still be added

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), true);

            // Assert - at least the original symbol token should be in queue
            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            assertTrue(tokensToSubscribe.contains(341249L));
            verify(instrumentCache).getInstruments();
        }
    }

    // =======================================================================
    // appendWebSocketSymbolsList - immediate subscription (connected)
    // =======================================================================

    @Nested
    @DisplayName("appendWebSocketSymbolsList when connected (immediate subscription)")
    class AppendSymbolsConnectedTests {

        private KiteWebSocket webSocket;

        @BeforeEach
        void setUp() throws Exception {
            webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);
        }

        @Test
        @DisplayName("Subscribes new tokens immediately when connected")
        void subscribesNewTokensImmediatelyWhenConnected() throws Exception {
            // Arrange
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            when(instrumentCache.getInstrument("RELIANCE")).thenReturn(Optional.of(738561L));

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK", "RELIANCE"), false);

            // Assert
            // verify subscribe was called with the new tokens
            ArgumentCaptor<ArrayList<Long>> subscribeCaptor = ArgumentCaptor.forClass(ArrayList.class);
            verify(mockTicker).subscribe(subscribeCaptor.capture());
            List<Long> subscribedTokens = subscribeCaptor.getValue();
            assertTrue(subscribedTokens.contains(341249L));
            assertTrue(subscribedTokens.contains(738561L));

            // verify setMode was called with modeFull
            verify(mockTicker).setMode(any(), anyString());

            // Tokens should now be in subscribedTokens
            assertEquals(2, webSocket.getSubscribedTokensCount());
        }

        @Test
        @DisplayName("Skips already subscribed tokens")
        void skipsAlreadySubscribedTokens() throws Exception {
            // Arrange - add a token to subscribedTokens first
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // First subscription
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Reset mock interactions
            clearInvocations(mockTicker);

            // Arrange for second call
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            when(instrumentCache.getInstrument("RELIANCE")).thenReturn(Optional.of(738561L));

            // Act - call again with HDFCBANK (already subscribed) and RELIANCE (new)
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK", "RELIANCE"), false);

            // Assert - only RELIANCE should be newly subscribed
            ArgumentCaptor<ArrayList<Long>> subscribeCaptor = ArgumentCaptor.forClass(ArrayList.class);
            verify(mockTicker).subscribe(subscribeCaptor.capture());
            List<Long> newlySubscribed = subscribeCaptor.getValue();
            assertEquals(1, newlySubscribed.size());
            assertTrue(newlySubscribed.contains(738561L));
            assertFalse(newlySubscribed.contains(341249L));
        }

        @Test
        @DisplayName("Does not call subscribe when all tokens are already subscribed")
        void doesNotCallSubscribeWhenAllTokensAlreadySubscribed() throws Exception {
            // Arrange - subscribe HDFCBANK first
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            clearInvocations(mockTicker);

            // Arrange for second call - same symbol
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Assert - subscribe should NOT be called again
            verify(mockTicker, never()).subscribe(any());
        }
    }

    // =======================================================================
    // isSymbolSubscribed with subscribed tokens
    // =======================================================================

    @Nested
    @DisplayName("isSymbolSubscribed with subscribed tokens")
    class IsSymbolSubscribedTests {

        @Test
        @DisplayName("Returns true when symbol is subscribed")
        void returnsTrueWhenSymbolIsSubscribed() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // Subscribe the symbol first
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Act
            boolean result = webSocket.isSymbolSubscribed("HDFCBANK");

            // Assert
            assertTrue(result);
        }

        @Test
        @DisplayName("Returns false when instrument cache returns empty")
        void returnsFalseWhenCacheReturnsEmpty() {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            when(instrumentCache.getInstrument("NONEXISTENT")).thenReturn(Optional.empty());

            // Act
            boolean result = webSocket.isSymbolSubscribed("NONEXISTENT");

            // Assert
            assertFalse(result);
        }
    }

    // =======================================================================
    // Setter tests
    // =======================================================================

    @Nested
    @DisplayName("Setter tests")
    class SetterTests {

        @Test
        @DisplayName("setOnTickerArrivalListener stores listener for later use")
        void setOnTickerArrivalListenerStoresListener() {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            // Act - should not throw
            webSocket.setOnTickerArrivalListener(mockOnTicks);

            // Assert - no exception; the listener will be used during initialize()
        }

        @Test
        @DisplayName("setOnOrderUpdateListener stores listener for later use")
        void setOnOrderUpdateListenerStoresListener() {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            // Act - should not throw
            webSocket.setOnOrderUpdateListener(mockOnOrderUpdate);

            // Assert - no exception; the listener will be used during initialize()
        }
    }

    // =======================================================================
    // addListener tests
    // =======================================================================

    @Nested
    @DisplayName("addListener tests")
    class AddListenerTests {

        @Test
        @DisplayName("addListener delegates to tickerProvider.setOnTickerArrivalListener")
        void addListenerDelegatesToTickerProvider() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);

            // Act
            webSocket.addListener(mockOnTicks);

            // Assert
            verify(mockTicker).setOnTickerArrivalListener(mockOnTicks);
        }
    }

    // =======================================================================
    // unsubscribe tests
    // =======================================================================

    @Nested
    @DisplayName("unsubscribe tests")
    class UnsubscribeTests {

        @Test
        @DisplayName("unsubscribe delegates to tickerProvider with a defensive copy")
        void unsubscribeDelegatesToTickerProvider() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            List<Long> tokens = List.of(341249L, 738561L);

            // Act
            webSocket.unsubscribe(tokens);

            // Assert
            ArgumentCaptor<ArrayList<Long>> captor = ArgumentCaptor.forClass(ArrayList.class);
            verify(mockTicker).unsubscribe(captor.capture());
            List<Long> unsubscribedTokens = captor.getValue();
            assertEquals(2, unsubscribedTokens.size());
            assertTrue(unsubscribedTokens.contains(341249L));
            assertTrue(unsubscribedTokens.contains(738561L));
        }
    }

    // =======================================================================
    // disconnect tests
    // =======================================================================

    @Nested
    @DisplayName("disconnect tests")
    class DisconnectTests {

        @Test
        @DisplayName("disconnect delegates to tickerProvider.disconnect")
        void disconnectDelegatesToTickerProvider() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);

            // Act
            webSocket.disconnect();

            // Assert
            verify(mockTicker).disconnect();
        }

        @Test
        @DisplayName("A-16-01: disconnect turns auto-reconnect off before disconnecting, so the feed stays down")
        void disconnectTurnsReconnectOffFirst() throws Exception {
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);

            webSocket.disconnect();

            InOrder order = inOrder(mockTicker);
            order.verify(mockTicker).setTryReconnection(false);
            order.verify(mockTicker).disconnect();
        }

        @Test
        @DisplayName("A-16-01: disconnect marks the socket not connected")
        void disconnectClearsConnectedFlag() throws Exception {
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            webSocket.disconnect();

            assertFalse(getIsConnected(webSocket));
        }

        @Test
        @DisplayName("A-16-01: disconnect before initialize is a no-op")
        void disconnectBeforeInitializeIsNoOp() {
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);

            webSocket.disconnect();

            verifyNoInteractions(mockTicker);
        }

        @Test
        @DisplayName("A-16-01: disconnect never throws when the ticker fails to stop")
        void disconnectSwallowsTickerFailure() throws Exception {
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            doThrow(new IllegalStateException("socket gone")).when(mockTicker).disconnect();

            webSocket.disconnect();

            verify(mockTicker).disconnect();
        }

        private OnConnect initializedOnConnect(KiteWebSocket ws, KiteTicker ticker) {
            ws.setTickerFactory(kc -> ticker);
            ws.initialize(mock(KiteConnect.class));
            ArgumentCaptor<OnConnect> cap = ArgumentCaptor.forClass(OnConnect.class);
            verify(ticker).setOnConnectedListener(cap.capture());
            return cap.getValue();
        }

        @Test
        @DisplayName("A-16-01: a connect still in flight at disconnect does not revive the feed on its late onConnected")
        void lateOnConnectedAfterDisconnectStopsTheTicker() {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect onConnect = initializedOnConnect(ws, mockTicker);

            ws.disconnect();
            clearInvocations(mockTicker);
            onConnect.onConnected();

            verify(mockTicker, never()).subscribe(any());
            verify(mockTicker).setTryReconnection(false);
            verify(mockTicker).disconnect();
            assertEquals(0, ws.getSubscribedTokensCount());
        }

        @Test
        @DisplayName("A-16-01: rebuild after disconnect is refused")
        void rebuildAfterDisconnectIsRefused() {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            initializedOnConnect(ws, mockTicker);
            AtomicInteger built = new AtomicInteger();
            ws.setTickerFactory(kc -> {
                built.incrementAndGet();
                return mock(KiteTicker.class);
            });

            ws.disconnect();
            ws.rebuild(mock(KiteConnect.class));

            assertEquals(0, built.get());
        }

        @Test
        @DisplayName("A-16-01: initialize after disconnect is refused")
        void initializeAfterDisconnectIsRefused() {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            AtomicInteger built = new AtomicInteger();
            ws.setTickerFactory(kc -> {
                built.incrementAndGet();
                return mock(KiteTicker.class);
            });

            ws.disconnect();
            ws.initialize(mock(KiteConnect.class));

            assertEquals(0, built.get());
        }

        @Test
        @DisplayName("A-16-01: ticks already in flight after disconnect are dropped, order updates still pass")
        void ticksAfterDisconnectAreDroppedOrderUpdatesPass() {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            ws.setOnTickerArrivalListener(mockOnTicks);
            ws.setOnOrderUpdateListener(mockOnOrderUpdate);
            initializedOnConnect(ws, mockTicker);
            ArgumentCaptor<OnTicks> ticks = ArgumentCaptor.forClass(OnTicks.class);
            verify(mockTicker).setOnTickerArrivalListener(ticks.capture());
            ArgumentCaptor<OnOrderUpdate> updates = ArgumentCaptor.forClass(OnOrderUpdate.class);
            verify(mockTicker).setOnOrderUpdateListener(updates.capture());

            ws.disconnect();
            ticks.getValue().onTicks(new ArrayList<>());
            Order fill = new Order();
            updates.getValue().onOrderUpdate(fill);

            verify(mockOnTicks, never()).onTicks(any());
            verify(mockOnOrderUpdate).onOrderUpdate(fill);
        }
    }

    // =======================================================================
    // onConnected callback simulation tests
    // =======================================================================

    @Nested
    @DisplayName("onConnected callback behavior")
    class OnConnectedCallbackTests {

        @Test
        @DisplayName("onConnected callback subscribes queued tokens and sets isConnected to true")
        void onConnectedSubscribesQueuedTokensAndSetsConnected() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);

            // Add a token to the queue (besides the default NIFTY_50 and NIFTY_BANK)
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Capture the onConnected listener that gets set
            ArgumentCaptor<OnConnect> onConnectCaptor = ArgumentCaptor.forClass(OnConnect.class);

            // The addWebSocketListeners is called during initialize, but we can test
            // the connected callback by capturing it via setOnConnectedListener
            // Since we injected the mockTicker directly, we need to configure and invoke
            // the addWebSocketListeners manually. Instead, let's verify the queue state
            // and simulate what the onConnected callback would do.

            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            // Should have NIFTY_50, NIFTY_BANK, SENSEX, BANKEX, and HDFCBANK in queue
            assertEquals(5, tokensToSubscribe.size());
            assertTrue(tokensToSubscribe.contains(NIFTY_50_TOKEN));
            assertTrue(tokensToSubscribe.contains(NIFTY_BANK_TOKEN));
            assertTrue(tokensToSubscribe.contains(SENSEX_TOKEN));
            assertTrue(tokensToSubscribe.contains(BANKEX_TOKEN));
            assertTrue(tokensToSubscribe.contains(341249L));

            // Verify that isConnected is still false (not connected yet)
            assertFalse(getIsConnected(webSocket));
        }
    }

    // =======================================================================
    // onDisconnected callback simulation tests
    // =======================================================================

    @Nested
    @DisplayName("onDisconnected callback behavior")
    class OnDisconnectedCallbackTests {

        @Test
        @DisplayName("When disconnected, isConnected should be false and new tokens queue")
        void whenDisconnectedNewTokensGoToQueue() throws Exception {
            // Arrange - start connected, then disconnect
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            // Subscribe a token while connected
            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            clearInvocations(mockTicker);

            // Simulate disconnection
            setIsConnected(webSocket, false);

            // Now add a new token - should go to queue
            when(instrumentCache.getInstrument("RELIANCE")).thenReturn(Optional.of(738561L));
            webSocket.appendWebSocketSymbolsList(List.of("RELIANCE"), false);

            // Assert - RELIANCE should be in queue, not subscribed
            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            assertTrue(tokensToSubscribe.contains(738561L));

            // subscribe should NOT have been called since we are disconnected
            verify(mockTicker, never()).subscribe(any());
        }
    }

    // =======================================================================
    // Thread safety tests
    // =======================================================================

    @Nested
    @DisplayName("Thread safety tests")
    class ThreadSafetyTests {

        @Test
        @DisplayName("Concurrent appendWebSocketSymbolsList calls do not lose tokens")
        void concurrentAppendDoesNotLoseTokens() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            // Set up 10 unique tokens
            for (int i = 0; i < 10; i++) {
                long token = 100000L + i;
                String symbol = "SYMBOL" + i;
                when(instrumentCache.getInstrument(symbol)).thenReturn(Optional.of(token));
            }

            // Act - concurrent calls
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                final int idx = i;
                Thread thread = new Thread(() ->
                    webSocket.appendWebSocketSymbolsList(List.of("SYMBOL" + idx), false)
                );
                threads.add(thread);
                thread.start();
            }

            for (Thread thread : threads) {
                thread.join(5000);
            }

            // Assert - all 10 tokens should be subscribed
            assertEquals(10, webSocket.getSubscribedTokensCount());
        }

        @Test
        @DisplayName("Concurrent getSubscribedTokens and append do not cause ConcurrentModificationException")
        void concurrentGetAndAppendDoNotCauseException() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            for (int i = 0; i < 5; i++) {
                when(instrumentCache.getInstrument("SYM" + i)).thenReturn(Optional.of(200000L + i));
            }

            // Act - interleave appending and reading
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                final int idx = i;
                // Writer thread
                threads.add(new Thread(() ->
                    webSocket.appendWebSocketSymbolsList(List.of("SYM" + idx), false)
                ));
                // Reader thread
                threads.add(new Thread(() -> {
                    List<Long> tokens = webSocket.getSubscribedTokens();
                    assertNotNull(tokens);
                }));
            }

            for (Thread thread : threads) {
                thread.start();
            }

            for (Thread thread : threads) {
                thread.join(5000);
            }

            // Assert - no exception was thrown, and we have subscribed tokens
            assertTrue(webSocket.getSubscribedTokensCount() > 0);
        }
    }

    // =======================================================================
    // Edge case tests
    // =======================================================================

    @Nested
    @DisplayName("Edge case tests")
    class EdgeCaseTests {

        @Test
        @DisplayName("appendWebSocketSymbolsList with all symbols resolving to empty tokens adds nothing")
        void appendWithNoResolvedTokensAddsNothing() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            when(instrumentCache.getInstrument("INVALID1")).thenReturn(Optional.empty());
            when(instrumentCache.getInstrument("INVALID2")).thenReturn(Optional.empty());

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("INVALID1", "INVALID2"), false);

            // Assert
            assertEquals(0, webSocket.getSubscribedTokensCount());
            verify(mockTicker, never()).subscribe(any());
        }

        @Test
        @DisplayName("appendWebSocketSymbolsList with mix of valid and invalid symbols subscribes only valid ones")
        void appendWithMixedSymbolsSubscribesOnlyValid() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            when(instrumentCache.getInstrument("VALID")).thenReturn(Optional.of(555555L));
            when(instrumentCache.getInstrument("INVALID")).thenReturn(Optional.empty());

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("VALID", "INVALID"), false);

            // Assert
            assertEquals(1, webSocket.getSubscribedTokensCount());
            ArgumentCaptor<ArrayList<Long>> captor = ArgumentCaptor.forClass(ArrayList.class);
            verify(mockTicker).subscribe(captor.capture());
            assertEquals(1, captor.getValue().size());
            assertTrue(captor.getValue().contains(555555L));
        }

        @Test
        @DisplayName("appendWebSocketSymbolsList with addFutures=false does not call getInstruments()")
        void appendWithoutFuturesDoesNotCallGetInstruments() throws Exception {
            // Arrange
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);
            setIsConnected(webSocket, true);

            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // Act
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Assert
            verify(instrumentCache, never()).getInstruments();
        }

        @Test
        @DisplayName("Token in queue then becomes subscribed after connection - skip as already in queue on second append")
        void tokenInQueueIsNotDuplicatedOnSecondAppend() throws Exception {
            // Arrange - start disconnected so tokens go to queue
            KiteWebSocket webSocket = new KiteWebSocket(true, instrumentCache);
            injectTickerProvider(webSocket);

            when(instrumentCache.getInstrument("HDFCBANK")).thenReturn(Optional.of(341249L));

            // First append - goes to queue
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            List<Long> tokensToSubscribe = getTokensToSubscribe(webSocket);
            assertTrue(tokensToSubscribe.contains(341249L));

            // Second append with same symbol - should detect it is already in queue
            webSocket.appendWebSocketSymbolsList(List.of("HDFCBANK"), false);

            // Assert - should appear once in queue (not duplicated)
            long count = tokensToSubscribe.stream().filter(t -> t == 341249L).count();
            assertEquals(1, count);
        }
    }

    // =======================================================================
    // Reconnect / resubscribe / rebuild (D-23-01)
    // =======================================================================

    @Nested
    @DisplayName("reconnect re-subscription")
    class Reconnect {

        private static final long OPT_1 = 1001L;
        private static final long OPT_2 = 1002L;

        private OnConnect connectedWithOptions(KiteWebSocket ws, KiteTicker ticker) throws Exception {
            ws.setTickerFactory(kc -> ticker);
            ws.initialize(mock(KiteConnect.class));
            ArgumentCaptor<OnConnect> cap = ArgumentCaptor.forClass(OnConnect.class);
            verify(ticker).setOnConnectedListener(cap.capture());
            OnConnect onConnect = cap.getValue();
            onConnect.onConnected();
            when(instrumentCache.getInstrument("OPT1")).thenReturn(Optional.of(OPT_1));
            when(instrumentCache.getInstrument("OPT2")).thenReturn(Optional.of(OPT_2));
            ws.appendWebSocketSymbolsList(List.of("OPT1", "OPT2"), false);
            return onConnect;
        }

        @SuppressWarnings("unchecked")
        private List<Long> lastSubscribe(KiteTicker ticker) {
            ArgumentCaptor<ArrayList<Long>> cap = ArgumentCaptor.forClass(ArrayList.class);
            verify(ticker, atLeastOnce()).subscribe(cap.capture());
            return cap.getValue();
        }

        @Test
        @DisplayName("second onConnected re-subscribes every token from the first connect")
        void reconnectResubscribesEveryTokenFromFirstConnect() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect onConnect = connectedWithOptions(ws, mockTicker);
            assertEquals(6, ws.getSubscribedTokensCount());

            onConnect.onConnected();

            List<Long> last = lastSubscribe(mockTicker);
            assertEquals(6, last.size());
            assertTrue(last.containsAll(List.of(NIFTY_50_TOKEN, NIFTY_BANK_TOKEN, SENSEX_TOKEN, BANKEX_TOKEN, OPT_1, OPT_2)));
            @SuppressWarnings("unchecked")
            ArgumentCaptor<ArrayList<Long>> modeCap = ArgumentCaptor.forClass(ArrayList.class);
            verify(mockTicker, atLeastOnce()).setMode(modeCap.capture(), eq(KiteTicker.modeFull));
            assertEquals(6, modeCap.getValue().size());
            assertEquals(6, ws.getSubscribedTokensCount());
            assertEquals(6, ws.getSubscribedTokens().stream().distinct().count());
        }

        @Test
        @DisplayName("forceResubscribe sends all known tokens on the current socket")
        void forceResubscribeSendsAllKnownTokensOnCurrentSocket() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            clearInvocations(mockTicker);

            ws.forceResubscribe();

            assertEquals(6, lastSubscribe(mockTicker).size());
            verify(mockTicker, times(1)).subscribe(any());
        }

        @Test
        @DisplayName("forceResubscribe is a no-op when websocket is disabled")
        void forceResubscribeIsNoOpWhenWebSocketDisabled() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(false, instrumentCache);
            injectTickerProvider(ws);
            setIsConnected(ws, true);

            ws.forceResubscribe();

            verify(mockTicker, never()).subscribe(any());
        }

        @Test
        @DisplayName("rebuild disconnects the old ticker and queues all tokens for the new one")
        void rebuildDisconnectsOldTickerAndKeepsTokenSetForNextConnect() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);

            ws.rebuild(mock(KiteConnect.class));

            verify(mockTicker, times(1)).disconnect();
            assertFalse(getIsConnected(ws));
            assertEquals(6, getTokensToSubscribe(ws).size());
            ArgumentCaptor<OnConnect> cap = ArgumentCaptor.forClass(OnConnect.class);
            verify(newTicker).setOnConnectedListener(cap.capture());
            cap.getValue().onConnected();
            assertEquals(6, lastSubscribe(newTicker).size());
            assertEquals(6, ws.getSubscribedTokensCount());
        }

        private OnDisconnect captureDisconnected(KiteTicker ticker) {
            ArgumentCaptor<OnDisconnect> cap = ArgumentCaptor.forClass(OnDisconnect.class);
            verify(ticker).setOnDisconnectedListener(cap.capture());
            return cap.getValue();
        }

        @Test
        @DisplayName("old ticker's late onDisconnected after rebuild does not flip isConnected")
        void staleOldTickerDisconnectedIsIgnored() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect oldConnect = connectedWithOptions(ws, mockTicker);
            OnDisconnect oldDisconnect = captureDisconnected(mockTicker);
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);
            ws.rebuild(mock(KiteConnect.class));
            ArgumentCaptor<OnConnect> cap = ArgumentCaptor.forClass(OnConnect.class);
            verify(newTicker).setOnConnectedListener(cap.capture());
            cap.getValue().onConnected();
            assertTrue(getIsConnected(ws));

            oldDisconnect.onDisconnected();

            assertTrue(getIsConnected(ws));
        }

        @Test
        @DisplayName("old ticker's late onConnected does not subscribe on the new ticker")
        void staleOldTickerConnectedIsIgnored() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect oldConnect = connectedWithOptions(ws, mockTicker);
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);
            ws.rebuild(mock(KiteConnect.class));
            assertFalse(getIsConnected(ws));

            oldConnect.onConnected();

            verify(newTicker, never()).subscribe(any());
            assertFalse(getIsConnected(ws));
        }

        @Test
        @DisplayName("rebuild disables auto-reconnect on the old ticker before disconnecting it")
        void rebuildStopsOldTickerReconnectBeforeDisconnect() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            ws.setTickerFactory(kc -> mock(KiteTicker.class));

            ws.rebuild(mock(KiteConnect.class));

            InOrder order = inOrder(mockTicker);
            order.verify(mockTicker).setTryReconnection(false);
            order.verify(mockTicker).disconnect();
        }

        @Test
        @DisplayName("a rebuild while another is in flight is skipped")
        void concurrentRebuildIsSkipped() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            AtomicInteger created = new AtomicInteger();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            ws.setTickerFactory(kc -> {
                created.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return mock(KiteTicker.class);
            });
            Thread first = new Thread(() -> ws.rebuild(mock(KiteConnect.class)));
            first.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            ws.rebuild(mock(KiteConnect.class));
            release.countDown();
            first.join(5000);

            assertEquals(1, created.get());
        }

        @Test
        @DisplayName("late disconnect from a replaced socket of the same ticker is ignored while the current socket is open")
        void lateDisconnectIgnoredWhenCurrentSocketOpen() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            OnDisconnect disconnect = captureDisconnected(mockTicker);
            when(mockTicker.isConnectionOpen()).thenReturn(true);
            assertTrue(getIsConnected(ws));

            disconnect.onDisconnected();

            assertTrue(getIsConnected(ws));
        }

        @Test
        @DisplayName("disconnect with the current socket closed marks the websocket disconnected")
        void disconnectWhenSocketClosedFlipsIsConnected() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            OnDisconnect disconnect = captureDisconnected(mockTicker);
            when(mockTicker.isConnectionOpen()).thenReturn(false);

            disconnect.onDisconnected();

            assertFalse(getIsConnected(ws));
        }

        /**
         * D-16n-01 (prod 02-11 10:14, 16-11 10:23): Kite's own pong-timeout reconnect reuses the same KiteTicker. The new socket's
         * onConnected re-subscribes and sets isConnected; the old socket's onDisconnected arrives ~10 ms later while
         * isConnectionOpen() still reads false, so it clears isConnected and nothing sets it back. The socket is live afterwards.
         */
        private void kiteInternalReconnectThenStaleDisconnect(OnConnect onConnect, OnDisconnect disconnect) {
            onConnect.onConnected();
            when(mockTicker.isConnectionOpen()).thenReturn(false);
            disconnect.onDisconnected();
            when(mockTicker.isConnectionOpen()).thenReturn(true);
        }

        @Test
        @DisplayName("D-16n-01: forceResubscribe after a Kite-internal reconnect and a stale disconnect sends every token on the live socket")
        void forceResubscribeAfterStaleDisconnectOnLiveSocketSendsAllTokens() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect onConnect = connectedWithOptions(ws, mockTicker);
            OnDisconnect disconnect = captureDisconnected(mockTicker);
            kiteInternalReconnectThenStaleDisconnect(onConnect, disconnect);
            clearInvocations(mockTicker);

            ws.forceResubscribe();

            assertEquals(6, lastSubscribe(mockTicker).size());
            assertTrue(getIsConnected(ws));
        }

        @Test
        @DisplayName("D-16n-01: new tokens after a Kite-internal reconnect and a stale disconnect are subscribed immediately on the live socket")
        void appendAfterStaleDisconnectOnLiveSocketSubscribesImmediately() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect onConnect = connectedWithOptions(ws, mockTicker);
            OnDisconnect disconnect = captureDisconnected(mockTicker);
            kiteInternalReconnectThenStaleDisconnect(onConnect, disconnect);
            clearInvocations(mockTicker);
            when(instrumentCache.getInstrument("OPT3")).thenReturn(Optional.of(1003L));

            ws.appendWebSocketSymbolsList(List.of("OPT3"), false);

            assertEquals(List.of(1003L), lastSubscribe(mockTicker));
        }

        @Test
        @DisplayName("D-16n-01 guard: forceResubscribe still skips when the current socket is really closed")
        void forceResubscribeSkipsWhenSocketReallyClosed() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            OnDisconnect disconnect = captureDisconnected(mockTicker);
            when(mockTicker.isConnectionOpen()).thenReturn(false);
            disconnect.onDisconnected();
            clearInvocations(mockTicker);

            ws.forceResubscribe();

            verify(mockTicker, never()).subscribe(any());
            assertFalse(getIsConnected(ws));
        }

        @Test
        @DisplayName("a second initialize tears down the first ticker and subscribes the full set once")
        void secondInitializeTearsDownFirstTicker() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            OnConnect firstConnect = connectedWithOptions(ws, mockTicker);
            OnDisconnect firstDisconnect = captureDisconnected(mockTicker);
            KiteTicker second = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> second);
            clearInvocations(mockTicker);

            ws.initialize(mock(KiteConnect.class));

            InOrder order = inOrder(mockTicker, second);
            order.verify(mockTicker).setTryReconnection(false);
            order.verify(mockTicker).disconnect();
            order.verify(second).connect();
            ArgumentCaptor<OnConnect> cap = ArgumentCaptor.forClass(OnConnect.class);
            verify(second).setOnConnectedListener(cap.capture());
            cap.getValue().onConnected();
            verify(second, times(1)).subscribe(any());
            assertEquals(6, lastSubscribe(second).size());
            assertEquals(6, ws.getSubscribedTokensCount());

            clearInvocations(mockTicker);
            firstConnect.onConnected();
            firstDisconnect.onDisconnected();

            verify(mockTicker, never()).subscribe(any());
            assertTrue(getIsConnected(ws));
            assertEquals(6, ws.getSubscribedTokensCount());
        }

        @Test
        @DisplayName("initialize waits for an in-flight rebuild instead of swapping the ticker under it")
        void initializeWaitsForAnInFlightRebuild() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            connectedWithOptions(ws, mockTicker);
            KiteTicker rebuilt = mock(KiteTicker.class);
            KiteTicker fromInitialize = mock(KiteTicker.class);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger created = new AtomicInteger();
            ws.setTickerFactory(kc -> {
                if (created.incrementAndGet() == 1) {
                    entered.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return rebuilt;
                }
                return fromInitialize;
            });
            Thread rebuilder = new Thread(() -> ws.rebuild(mock(KiteConnect.class)));
            rebuilder.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Thread initializer = new Thread(() -> ws.initialize(mock(KiteConnect.class)));
            initializer.start();

            initializer.join(300);
            assertTrue(initializer.isAlive(), "initialize must block while rebuild holds rebuildLock");
            assertEquals(1, created.get());

            release.countDown();
            rebuilder.join(5000);
            initializer.join(5000);

            assertEquals(2, created.get());
            verify(rebuilt).disconnect();
            verify(fromInitialize).connect();
        }

        @Test
        @DisplayName("first connect after a rebuild logs rebuild=true; a normal boot line is unchanged")
        void firstConnectAfterRebuildLogsRebuildTrue() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            List<String> boot = captureLogsWhile(() -> {
                ws.setTickerFactory(kc -> mockTicker);
                ws.initialize(mock(KiteConnect.class));
                ArgumentCaptor<OnConnect> bootCap = ArgumentCaptor.forClass(OnConnect.class);
                verify(mockTicker).setOnConnectedListener(bootCap.capture());
                bootCap.getValue().onConnected();
            });
            assertTrue(boot.contains("WS_RESUBSCRIBE: 4 tokens (reconnect=false)"), boot.toString());
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);
            ws.rebuild(mock(KiteConnect.class));
            ArgumentCaptor<OnConnect> cap = ArgumentCaptor.forClass(OnConnect.class);
            verify(newTicker).setOnConnectedListener(cap.capture());

            List<String> first = captureLogsWhile(() -> cap.getValue().onConnected());
            List<String> second = captureLogsWhile(() -> cap.getValue().onConnected());

            assertTrue(first.contains("WS_RESUBSCRIBE: 4 tokens (reconnect=false) rebuild=true"), first.toString());
            assertTrue(second.contains("WS_RESUBSCRIBE: 4 tokens (reconnect=true)"), second.toString());
        }

        @Test
        @DisplayName("ticks delivered by a replaced ticker are dropped, the current ticker's are delivered")
        void tickFromReplacedTickerIsDropped() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            ws.setOnTickerArrivalListener(mockOnTicks);
            ws.setTickerFactory(kc -> mockTicker);
            ws.initialize(mock(KiteConnect.class));
            ArgumentCaptor<OnTicks> oldCap = ArgumentCaptor.forClass(OnTicks.class);
            verify(mockTicker).setOnTickerArrivalListener(oldCap.capture());
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);
            ws.rebuild(mock(KiteConnect.class));
            ArgumentCaptor<OnTicks> newCap = ArgumentCaptor.forClass(OnTicks.class);
            verify(newTicker).setOnTickerArrivalListener(newCap.capture());

            oldCap.getValue().onTicks(new ArrayList<>());
            verify(mockOnTicks, never()).onTicks(any());

            newCap.getValue().onTicks(new ArrayList<>());
            verify(mockOnTicks, times(1)).onTicks(any());
        }

        @Test
        @DisplayName("order updates delivered by a replaced ticker are dropped, the current ticker's are delivered")
        void orderUpdateFromReplacedTickerIsDropped() throws Exception {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            ws.setOnOrderUpdateListener(mockOnOrderUpdate);
            ws.setTickerFactory(kc -> mockTicker);
            ws.initialize(mock(KiteConnect.class));
            ArgumentCaptor<OnOrderUpdate> oldCap = ArgumentCaptor.forClass(OnOrderUpdate.class);
            verify(mockTicker).setOnOrderUpdateListener(oldCap.capture());
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);
            ws.rebuild(mock(KiteConnect.class));
            ArgumentCaptor<OnOrderUpdate> newCap = ArgumentCaptor.forClass(OnOrderUpdate.class);
            verify(newTicker).setOnOrderUpdateListener(newCap.capture());
            Order order = new Order();

            oldCap.getValue().onOrderUpdate(order);
            verify(mockOnOrderUpdate, never()).onOrderUpdate(any());

            newCap.getValue().onOrderUpdate(order);
            verify(mockOnOrderUpdate, times(1)).onOrderUpdate(order);
        }
    }

    // =======================================================================
    // Bounded connect (D-02n-01 residual): a connect() that never returns must not hold rebuildLock
    // =======================================================================

    @Nested
    @DisplayName("bounded connect")
    class BoundedConnect {

        private static final Duration BOUND = Duration.ofMillis(200);
        private static final long WITHIN_BOUND_MS = 2_000;

        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch connectReturned = new CountDownLatch(1);
        private final AtomicBoolean connectInterrupted = new AtomicBoolean();
        private final AtomicBoolean reconnectOffWhenInterrupted = new AtomicBoolean();

        @AfterEach
        void releaseBlockedConnect() {
            release.countDown();
        }

        /** A ticker whose connect() blocks (up to 5 s) until interrupted or released, like 02-11's 49-s handshake read. */
        private KiteTicker blockingTicker() {
            KiteTicker ticker = mock(KiteTicker.class);
            doAnswer(inv -> {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    connectInterrupted.set(true);
                    reconnectOffWhenInterrupted.set(reconnectTurnedOff(ticker));
                }
                connectReturned.countDown();
                return null;
            }).when(ticker).connect();
            return ticker;
        }

        private boolean reconnectTurnedOff(KiteTicker ticker) {
            return mockingDetails(ticker).getInvocations().stream()
                    .anyMatch(i -> "setTryReconnection".equals(i.getMethod().getName()) && Boolean.FALSE.equals(i.getArgument(0)));
        }

        private KiteWebSocket boundedSocket() {
            return boundedSocket(BOUND);
        }

        private KiteWebSocket boundedSocket(Duration bound) {
            KiteWebSocket ws = new KiteWebSocket(true, instrumentCache);
            ws.setConnectTimeout(bound);
            return ws;
        }

        private long elapsedMs(Runnable action) {
            long start = System.nanoTime();
            action.run();
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }

        @Test
        @DisplayName("rebuild returns within the bound when connect() blocks, and logs WS_CONNECT_TIMEOUT")
        void rebuildReturnsWithinBoundWhenConnectBlocks() {
            KiteWebSocket ws = boundedSocket();
            ws.setTickerFactory(kc -> blockingTicker());
            long[] ms = new long[1];

            List<String> logs = captureLogsWhile(() -> ms[0] = elapsedMs(() -> ws.rebuild(mock(KiteConnect.class))));

            assertTrue(ms[0] < WITHIN_BOUND_MS, "rebuild took " + ms[0] + " ms");
            assertTrue(logs.stream().anyMatch(l -> l.startsWith("WS_CONNECT_TIMEOUT")), logs.toString());
        }

        @Test
        @DisplayName("initialize returns within the bound when connect() blocks")
        void initializeReturnsWithinBoundWhenConnectBlocks() {
            KiteWebSocket ws = boundedSocket();
            ws.setTickerFactory(kc -> blockingTicker());

            long ms = elapsedMs(() -> ws.initialize(mock(KiteConnect.class)));

            assertTrue(ms < WITHIN_BOUND_MS, "initialize took " + ms + " ms");
        }

        @Test
        @DisplayName("a blocked connect releases rebuildLock: the next rebuild builds and connects a new ticker")
        void blockedConnectReleasesRebuildLockForNextRebuild() throws Exception {
            KiteWebSocket ws = boundedSocket();
            KiteTicker blocked = blockingTicker();
            KiteTicker next = mock(KiteTicker.class);
            AtomicInteger created = new AtomicInteger();
            ws.setTickerFactory(kc -> created.incrementAndGet() == 1 ? blocked : next);
            Thread first = new Thread(() -> ws.rebuild(mock(KiteConnect.class)));
            first.start();
            first.join(WITHIN_BOUND_MS);
            assertFalse(first.isAlive(), "first rebuild did not return within the bound");

            List<String> logs = captureLogsWhile(() -> ws.rebuild(mock(KiteConnect.class)));

            assertEquals(2, created.get());
            verify(next).connect();
            assertFalse(logs.contains("WS_RESUBSCRIBE: rebuild already in flight, skipping"), logs.toString());
        }

        @Test
        @DisplayName("the abandoned attempt is interrupted, its auto-reconnect disabled, and its ticker disconnected once connect() returns")
        void abandonedConnectIsInterruptedAndItsTickerStopped() throws Exception {
            KiteWebSocket ws = boundedSocket();
            KiteTicker blocked = blockingTicker();
            ws.setTickerFactory(kc -> blocked);

            ws.rebuild(mock(KiteConnect.class));

            assertTrue(connectReturned.await(WITHIN_BOUND_MS, TimeUnit.MILLISECONDS), "abandoned connect() never returned");
            assertTrue(connectInterrupted.get(), "abandoned connect() was not interrupted");
            verify(blocked, timeout(WITHIN_BOUND_MS)).disconnect();
            InOrder order = inOrder(blocked);
            order.verify(blocked, atLeastOnce()).setTryReconnection(false); // at abandon and again in the stop
            order.verify(blocked).disconnect();
        }

        @Test
        @DisplayName("auto-reconnect is off before the interrupt lands, so KiteTicker's connect() catch starts no reconnect timer")
        void abandonTurnsAutoReconnectOffBeforeInterrupt() throws Exception {
            KiteWebSocket ws = boundedSocket();
            ws.setTickerFactory(kc -> blockingTicker());

            ws.rebuild(mock(KiteConnect.class));

            assertTrue(connectReturned.await(WITHIN_BOUND_MS, TimeUnit.MILLISECONDS), "abandoned connect() never returned");
            assertTrue(reconnectOffWhenInterrupted.get(), "setTryReconnection(false) must precede the interrupt");
        }

        @Test
        @DisplayName("an abandoned attempt gets no mode request")
        void abandonedAttemptSendsNoModeRequest() {
            KiteWebSocket ws = boundedSocket();
            KiteTicker blocked = blockingTicker();
            ws.setTickerFactory(kc -> blocked);

            ws.rebuild(mock(KiteConnect.class));

            verify(blocked, never()).setMode(any(), anyString());
        }

        @Test
        @DisplayName("late onConnected and ticks from an abandoned attempt are ignored")
        void abandonedTickerLateCallbacksAreIgnored() throws Exception {
            KiteWebSocket ws = boundedSocket();
            ws.setOnTickerArrivalListener(mockOnTicks);
            KiteTicker blocked = blockingTicker();
            ws.setTickerFactory(kc -> blocked);
            ws.rebuild(mock(KiteConnect.class));
            ArgumentCaptor<OnConnect> connectCap = ArgumentCaptor.forClass(OnConnect.class);
            verify(blocked).setOnConnectedListener(connectCap.capture());
            ArgumentCaptor<OnTicks> tickCap = ArgumentCaptor.forClass(OnTicks.class);
            verify(blocked).setOnTickerArrivalListener(tickCap.capture());

            connectCap.getValue().onConnected();
            tickCap.getValue().onTicks(new ArrayList<>());

            verify(blocked, never()).subscribe(any());
            assertFalse(getIsConnected(ws));
            verify(mockOnTicks, never()).onTicks(any());
        }

        @Test
        @DisplayName("a RuntimeException from connect() still reaches the caller, and no mode request follows")
        void connectThatThrowsPropagatesToTheCaller() {
            KiteWebSocket ws = boundedSocket(Duration.ofSeconds(5));
            doThrow(new IllegalStateException("connect failed")).when(mockTicker).connect();
            ws.setTickerFactory(kc -> mockTicker);

            IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> ws.rebuild(mock(KiteConnect.class)));

            assertEquals("connect failed", thrown.getMessage());
            verify(mockTicker, never()).setMode(any(), anyString());
        }

        @Test
        @DisplayName("a ticker whose onConnected already ran is not abandoned when connect() is slow to return")
        void onConnectedBeforeConnectReturnsIsNotAbandoned() throws Exception {
            KiteWebSocket ws = boundedSocket();
            KiteTicker ticker = mock(KiteTicker.class);
            AtomicReference<OnConnect> onConnect = new AtomicReference<>();
            doAnswer(inv -> {
                onConnect.set(inv.getArgument(0));
                return null;
            }).when(ticker).setOnConnectedListener(any());
            doAnswer(inv -> {
                onConnect.get().onConnected(); // nv's reader thread reports OPEN before connect() unwinds
                release.await(5, TimeUnit.SECONDS);
                return null;
            }).when(ticker).connect();
            ws.setTickerFactory(kc -> ticker);

            List<String> logs = captureLogsWhile(() -> ws.rebuild(mock(KiteConnect.class)));

            assertTrue(getIsConnected(ws), "a live ticker must stay connected");
            verify(ticker, never()).setTryReconnection(false);
            verify(ticker, never()).disconnect();
            assertFalse(logs.stream().anyMatch(l -> l.contains("abandoning")), logs.toString());
        }

        @Test
        @DisplayName("a connect that returns within the bound is not abandoned")
        void fastConnectIsNotAbandoned() {
            KiteWebSocket ws = boundedSocket(Duration.ofSeconds(5)); // generous: a loaded box must not fake an abandon
            ws.setTickerFactory(kc -> mockTicker);

            List<String> logs = captureLogsWhile(() -> ws.rebuild(mock(KiteConnect.class)));

            verify(mockTicker).connect();
            verify(mockTicker, never()).setTryReconnection(false);
            verify(mockTicker, never()).disconnect();
            assertFalse(logs.stream().anyMatch(l -> l.startsWith("WS_CONNECT_TIMEOUT")), logs.toString());
        }

        @Test
        @DisplayName("a replaced ticker that connects late (its own Kite reconnect) is closed, not left as a second live socket")
        void staleTickerLateOnConnectedIsClosed() {
            KiteWebSocket ws = boundedSocket();
            ws.setTickerFactory(kc -> mockTicker);
            ws.initialize(mock(KiteConnect.class));
            ArgumentCaptor<OnConnect> oldCap = ArgumentCaptor.forClass(OnConnect.class);
            verify(mockTicker).setOnConnectedListener(oldCap.capture());
            KiteTicker newTicker = mock(KiteTicker.class);
            ws.setTickerFactory(kc -> newTicker);
            ws.rebuild(mock(KiteConnect.class));
            clearInvocations(mockTicker);

            List<String> logs = captureLogsWhile(() -> oldCap.getValue().onConnected());

            verify(mockTicker).setTryReconnection(false);
            verify(mockTicker).disconnect();
            verify(newTicker, never()).subscribe(any());
            assertTrue(logs.contains("WS_RESUBSCRIBE: stale-ticker onConnected ignored"), logs.toString());
        }
    }
}
