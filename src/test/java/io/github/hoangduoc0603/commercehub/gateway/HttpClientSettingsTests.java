package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.JdkClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.HttpClientsProperties;
import org.springframework.boot.http.client.autoconfigure.imperative.ImperativeHttpClientsProperties;
import org.springframework.boot.test.context.SpringBootTest;

// G1-09 bước 4 (api-gateway.md mục "Gọi backend"): kiểm giá trị Boot đã bind, không kiểm chuỗi trong application.yaml,
// cùng cách với ShutdownSettingsTests. UpstreamFailureTests kiểm hành vi với read-timeout rút ngắn.
// Cùng annotation với GatewayApplicationTests nên dùng chung context.
@SpringBootTest
class HttpClientSettingsTests {

    @Autowired
    HttpClientsProperties clients;

    @Autowired
    ImperativeHttpClientsProperties imperative;

    @Autowired
    ClientHttpRequestFactoryBuilder<?> factoryBuilder;

    @Test
    void timeoutsAreTwoSecondsToConnectAndTenToRespond() {
        assertThat(clients.getConnectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(clients.getReadTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void jdkClientIsChosenExplicitly() {
        // Chọn tường minh, không dựa vào dò classpath: thêm httpclient5 hay jetty-client sau này không đổi client.
        assertThat(imperative.getFactory()).isEqualTo(ImperativeHttpClientsProperties.Factory.JDK);
        assertThat(factoryBuilder).isInstanceOf(JdkClientHttpRequestFactoryBuilder.class);
    }
}
