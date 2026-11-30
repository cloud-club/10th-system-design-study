package study.traffic.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentClientConfig.Settings.class)
class PaymentClientConfig {
    @ConfigurationProperties("payment")
    record Settings(String baseUrl, @DefaultValue("2s") Duration connectTimeout,
                    @DefaultValue("35s") Duration readTimeout) {}

    @Bean
    RestClient paymentRestClient(RestClient.Builder builder, Settings settings) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(settings.connectTimeout());
        factory.setReadTimeout(settings.readTimeout());
        return builder.baseUrl(settings.baseUrl()).requestFactory(factory).build();
    }
}
