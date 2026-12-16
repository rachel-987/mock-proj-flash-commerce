package fstr.mock.flash_commerce.payment.infrastructure.gateway;

import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentGatewayResiliencePolicyTest {
    private final PaymentGateway delegate = mock(PaymentGateway.class);
    private static final String KEY = "payment:existing";
    private static final PaymentGatewayResult TEMP = PaymentGatewayResult.unknown("GATEWAY_HTTP_503");
    private ResilientPaymentGateway gateway(int limit) {
        // Long refresh period keeps permit-exhaustion assertions deterministic.
        return new ResilientPaymentGateway(delegate, Duration.ofSeconds(10), limit,
                Duration.ofMinutes(1), Duration.ofMillis(1));
    }
    private PaymentGatewayRequest request() {
        UUID order = UUID.randomUUID();
        return new PaymentGatewayRequest(UUID.randomUUID(), order,
                new BigDecimal("12000000"), "VND", "payment:" + order);
    }
    @Test void lookupRetriesTransientFailureAndRecovers() {
        var g = gateway(10);
        when(delegate.findByIdempotencyKey(KEY)).thenReturn(TEMP, PaymentGatewayResult.succeeded("GW-1"));
        assertTrue(g.findByIdempotencyKey(KEY).isSucceeded());
        verify(delegate, times(2)).findByIdempotencyKey(KEY);
        assertEquals(1, g.circuitBreaker().getMetrics().getNumberOfFailedCalls());
    }
    @Test void exhaustedLookupRemainsUnknown() {
        var g = gateway(10);
        when(delegate.findByIdempotencyKey(KEY)).thenReturn(TEMP);
        assertEquals(TEMP, g.findByIdempotencyKey(KEY));
        verify(delegate, times(2)).findByIdempotencyKey(KEY);
    }
    @Test void chargeNeverRetries() {
        var g = gateway(10);
        var request = request();
        when(delegate.charge(request)).thenReturn(TEMP);
        assertEquals(TEMP, g.charge(request));
        verify(delegate, times(1)).charge(request);
    }
    @Test void throttledCallDoesNotReachProviderOrCountAsBreakerFailure() {
        var g = gateway(1);
        when(delegate.findByIdempotencyKey(KEY)).thenReturn(PaymentGatewayResult.succeeded("GW-1"));
        assertTrue(g.findByIdempotencyKey(KEY).isSucceeded());
        assertEquals("GATEWAY_RATE_LIMITED", g.charge(request()).reason());
        verifyNoMoreInteractionsAfterLookup();
        assertEquals(0, g.circuitBreaker().getMetrics().getNumberOfFailedCalls());
    }
    private void verifyNoMoreInteractionsAfterLookup() {
        verify(delegate).findByIdempotencyKey(KEY);
        verifyNoMoreInteractions(delegate);
    }
    @Test void retryAlsoConsumesPermit() {
        var g = gateway(1);
        when(delegate.findByIdempotencyKey(KEY)).thenReturn(TEMP);
        assertEquals("GATEWAY_RATE_LIMITED", g.findByIdempotencyKey(KEY).reason());
        verify(delegate).findByIdempotencyKey(KEY);
        assertEquals(1, g.circuitBreaker().getMetrics().getNumberOfFailedCalls());
    }
    @Test void noRetryForMissingOrMalformedOrDeclined() {
        var g = gateway(10);
        var missing = PaymentGatewayResult.unknown("GATEWAY_TRANSACTION_NOT_FOUND");
        var invalid = PaymentGatewayResult.unknown("INVALID_GATEWAY_RESPONSE");
        var decline = PaymentGatewayResult.failed("INSUFFICIENT_FUNDS");
        when(delegate.findByIdempotencyKey(KEY)).thenReturn(missing, invalid, decline);
        assertEquals(missing, g.findByIdempotencyKey(KEY));
        assertEquals(invalid, g.findByIdempotencyKey(KEY));
        assertEquals(decline, g.findByIdempotencyKey(KEY));
        verify(delegate, times(3)).findByIdempotencyKey(KEY);
    }
    @Test void openBreakerStopsFurtherRetryAttempts() {
        var g = gateway(10);
        when(delegate.findByIdempotencyKey(KEY)).thenReturn(TEMP);
        g.findByIdempotencyKey(KEY);
        g.findByIdempotencyKey(KEY);
        assertEquals(CircuitBreaker.State.OPEN, g.circuitBreaker().getState());
        assertEquals("GATEWAY_CIRCUIT_OPEN", g.findByIdempotencyKey(KEY).reason());
        verify(delegate, times(4)).findByIdempotencyKey(KEY);
    }
    @Test void unexpectedExceptionIsNotRetried() {
        var g = gateway(10);
        when(delegate.findByIdempotencyKey(KEY)).thenThrow(new IllegalStateException("bug"));
        assertThrows(IllegalStateException.class, () -> g.findByIdempotencyKey(KEY));
        verify(delegate).findByIdempotencyKey(KEY);
    }
}
