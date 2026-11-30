package study.traffic;

import java.time.Duration;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

@Component
class PaymentClient {
    record Charge(UUID paymentId, long amount) {}
    record Result(UUID paymentId, OrderService.Status status, Long amount) {}

    private final RestClient http;

    PaymentClient(RestClient.Builder builder, @Value("${payment.base-url}") String url,
                  @Value("${payment.read-timeout:35s}") Duration readTimeout) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(readTimeout);
        http = builder.baseUrl(url).requestFactory(factory).build();
    }

    Result submit(Charge charge) {
        return http.post().uri("/payments").body(charge).retrieve().body(Result.class);
    }

    Result reconcile(Charge charge) {
        try {
            return http.get().uri("/payments/{paymentId}", charge.paymentId()).retrieve().body(Result.class);
        } catch (HttpClientErrorException.NotFound missing) {
            // Covers a crash before the first POST and a request lost before receipt.
            return submit(charge);
        }
    }
}
