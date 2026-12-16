package fstr.mock.flash_commerce.payment.infrastructure.gateway;

import fstr.mock.flash_commerce.payment.application.port.out.PaymentGateway;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayRequest;
import fstr.mock.flash_commerce.payment.application.port.out.PaymentGatewayResult;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Outbound decorator: protects the existing HTTP adapter without changing
 * the domain, PaymentService transaction boundaries or Saga workflow.
 * One breaker per application instance is shared by charge and lookup.
 */
@Component
@Primary
@ConditionalOnProperty(name = "app.payment.circuit-breaker.enabled", havingValue = "true")
public class ResilientPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(ResilientPaymentGateway.class);
    private final PaymentGateway delegate;
    private final CircuitBreaker breaker;
    private final RateLimiter limiter;
    private final Retry lookupRetry;

    @Autowired
    public ResilientPaymentGateway(
            HttpPaymentGatewayAdapter delegate,
            @Value("${app.payment.circuit-breaker.wait-duration:10s}") Duration waitDuration,
            @Value("${app.payment.rate-limiter.limit-for-period:100}") int limit,
            @Value("${app.payment.rate-limiter.refresh-period:1s}") Duration refreshPeriod,
            @Value("${app.payment.retry.wait-duration:100ms}") Duration retryWait) {
        this((PaymentGateway) delegate, waitDuration, limit, refreshPeriod, retryWait);
    }

    // Preserve the constructor used by the existing HTTP circuit-breaker tests.
    ResilientPaymentGateway(HttpPaymentGatewayAdapter delegate, Duration waitDuration) {
        this(delegate, waitDuration, 100, Duration.ofSeconds(1), Duration.ofMillis(100));
    }

    ResilientPaymentGateway(PaymentGateway delegate, Duration waitDuration,
                            int limit, Duration refreshPeriod, Duration retryWait) {
        this.delegate = delegate;
        // Local per-instance budget shared by charge and lookup attempts.
        this.limiter = RateLimiter.of("paymentGateway", RateLimiterConfig.custom()
                .limitForPeriod(limit)
                .limitRefreshPeriod(refreshPeriod)
                .timeoutDuration(Duration.ZERO)
                .build());
        // Retry only explicitly recognized temporary lookup results; never retry
        // programming exceptions, a charge, or a locally rejected call.
        this.lookupRetry = Retry.of("paymentLookup", RetryConfig.<PaymentGatewayResult>custom()
                .maxAttempts(2)
                .waitDuration(retryWait)
                .retryOnResult(ResilientPaymentGateway::isRetryableLookup)
                .retryOnException(ex -> false)
                .failAfterMaxAttempts(false)
                .build());
        this.breaker = CircuitBreaker.of("paymentGateway", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .waitDurationInOpenState(waitDuration)
                .permittedNumberOfCallsInHalfOpenState(2)
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                // The HTTP adapter converts technical exceptions to UNKNOWN.
                // Counting exceptions alone would miss those failures.
                .recordResult(ResilientPaymentGateway::isTechnicalFailure)
                .build());
        breaker.getEventPublisher().onStateTransition(event ->
                log.info("Payment gateway circuit breaker: {}", event.getStateTransition()));
    }

    private static boolean isTechnicalFailure(Object result) {
        // A valid decline is a healthy provider response, not a system failure.
        // A lookup 404 also proves the endpoint is reachable, although it does
        // not establish the final financial outcome of the original charge.
        // Other UNKNOWN results are conservatively counted as failures.
        return result == null || (result instanceof PaymentGatewayResult response
                && response.isUnknown()
                && !"GATEWAY_TRANSACTION_NOT_FOUND".equals(response.reason()));
    }

    @Override
    public PaymentGatewayResult charge(PaymentGatewayRequest request) {
        return execute(() -> delegate.charge(request));
    }

    @Override
    public PaymentGatewayResult findByIdempotencyKey(String idempotencyKey) {
        return lookupRetry.executeSupplier(
                () -> execute(() -> delegate.findByIdempotencyKey(idempotencyKey)));
    }

    private static boolean isRetryableLookup(PaymentGatewayResult result) {
        if (result == null || !result.isUnknown()) return false;
        return switch (result.reason()) {
            case "GATEWAY_COMMUNICATION_ERROR", "GATEWAY_HTTP_502",
                 "GATEWAY_HTTP_503", "GATEWAY_HTTP_504" -> true;
            default -> false;
        };
    }

    private PaymentGatewayResult execute(Supplier<PaymentGatewayResult> operation) {
        // Reject before entering the breaker: local throttling is not a
        // provider failure. Each retry consumes its own permit.
        if (!limiter.acquirePermission()) {
            return PaymentGatewayResult.unknown("GATEWAY_RATE_LIMITED");
        }
        try {
            PaymentGatewayResult result = breaker.executeSupplier(operation);
            return result == null ? PaymentGatewayResult.unknown("EMPTY_GATEWAY_RESULT") : result;
        } catch (CallNotPermittedException ex) {
            // Do not call the provider while OPEN. Never convert an unavailable
            // provider into a definitive financial decline or release stock.
            // No automatic charge retry: reconciliation uses the original key.
            return PaymentGatewayResult.unknown("GATEWAY_CIRCUIT_OPEN");
        }
        // Unexpected programming exceptions deliberately propagate rather than
        // being silently classified as a legitimate payment outcome.
    }

    // Package-private access for tests; no public administration endpoint.
    CircuitBreaker circuitBreaker() {
        return breaker;
    }
}
