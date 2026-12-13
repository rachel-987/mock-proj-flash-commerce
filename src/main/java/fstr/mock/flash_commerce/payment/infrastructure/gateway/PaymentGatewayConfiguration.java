package fstr.mock.flash_commerce.payment.infrastructure.gateway;

import org.springframework.beans.factory.annotation.Value;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.http.client.JdkClientHttpRequestFactory;

import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * HTTP client configuration for the payment gateway.
 * <p>
 * Uses a dedicated RestClient so that payment-specific
 * timeouts do not affect other HTTP integrations.
 */
@Configuration(proxyBeanMethods = false)
public class PaymentGatewayConfiguration {

    @Bean("paymentRestClient")
    public RestClient paymentRestClient(

            @Value("${app.payment.gateway.base-url:http://localhost:8089}") String baseUrl,

            @Value("${app.payment.gateway.connect-timeout:1s}") Duration connectTimeout,

            @Value("${app.payment.gateway.read-timeout:2s}") Duration readTimeout) {

        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);

        requestFactory.setReadTimeout(readTimeout);

        return RestClient.builder()

                .baseUrl(baseUrl)

                .requestFactory(requestFactory)

                .build();
    }
}
