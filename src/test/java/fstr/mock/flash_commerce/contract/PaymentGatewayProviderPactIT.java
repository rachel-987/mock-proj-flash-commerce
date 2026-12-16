package fstr.mock.flash_commerce.contract;

import au.com.dius.pact.provider.junit5.HttpTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.loader.PactFolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;

/** Explicit CI step: run against the actual Python gateway on an isolated port.
 * IT suffix deliberately excludes it from ordinary Surefire regression runs.
 */
@Provider("MockPaymentGateway")
@PactFolder("target/pacts")
class PaymentGatewayProviderPactIT {
    @BeforeEach
    void configureTarget(PactVerificationContext context) {
        context.setTarget(new HttpTestTarget("127.0.0.1", 18089, "/"));
    }

    @TestTemplate
    @ExtendWith(PactVerificationInvocationContextProvider.class)
    void verifyContract(PactVerificationContext context) {
        // Pact replays the consumer's request and checks the real response.
        // Any incompatible response fails the Maven build.
        context.verifyInteraction();
    }
}
