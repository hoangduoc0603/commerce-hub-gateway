package io.github.hoangduoc0603.commercehub.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

// G1-09 bước 4 (spec G1 story 107, ticket 09 Q2, api-gateway.md mục "Gọi backend"): backend chậm thì 504, không kết
// nối được thì 502, cả hai là Problem Details có traceId; không retry, không follow redirect.
// read-timeout rút xuống 500 ms chỉ trong class này để test chạy nhanh; giá trị thật 10 s do HttpClientSettingsTests kiểm.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.http.clients.read-timeout=500ms")
@Import(TestJwtConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class UpstreamFailureTests {

    @RegisterExtension
    static WireMockExtension order = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    // Chỉ order là WireMock. inventory giữ http://localhost:1 của config/application.yaml: không ai nghe ở cổng 1,
    // nên kết nối bị từ chối ngay, đúng tình huống service chưa chạy mà ticket 10 sẽ gặp trên lab.
    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        registry.add("gateway.backends.order", order::baseUrl);
    }

    @LocalServerPort
    int port;

    @Autowired
    TestJwts jwts;

    RestTestClient client() {
        return RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void slowBackendReturns504ProblemAndIsCalledOnlyOnce(CapturedOutput output) {
        // Trả lời sau 1,5 s, quá read-timeout 500 ms.
        order.stubFor(get(urlPathEqualTo("/v1/orders"))
                .willReturn(aResponse().withStatus(200).withBody("[]").withFixedDelay(1500)));
        String token = jwts.valid();

        String body = client().get().uri("/v1/orders?cursor=eyJ2IjoxfQ")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .exchange()
                .expectStatus().isEqualTo(504)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(JsonPath.<String>read(body, "$.title")).isEqualTo("Gateway Timeout");
        assertThat(JsonPath.<Integer>read(body, "$.status")).isEqualTo(504);
        assertThat(JsonPath.<String>read(body, "$.detail")).isEqualTo("Upstream service did not respond in time");
        String traceId = JsonPath.read(body, "$.traceId");
        assertThat(traceId).matches("[0-9a-f]{32}");

        // Không retry (story 107): trong 2 s sau khi client đã nhận 504, backend vẫn chỉ thấy đúng một request.
        // Retry ở gateway nhân tải lên đúng service đang quá tải.
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(3))
                .until(() -> order.findAll(getRequestedFor(urlPathEqualTo("/v1/orders"))).size() == 1);

        // Người trực đi từ traceId trong body tới một dòng WARN nói backend nào chậm. Dòng log không mang query hay token.
        assertThat(output.getOut().lines())
                .anyMatch(line -> line.contains("\"WARN\"") && line.contains(traceId)
                        && line.contains("Upstream call failed") && line.contains("/v1/orders"));
        assertThat(output.getOut()).doesNotContain(token).doesNotContain("eyJ2IjoxfQ");
    }

    @Test
    void refusedConnectionReturns502Problem() {
        String body = client().get().uri("/v1/stock-items")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .exchange()
                .expectStatus().isEqualTo(502)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(JsonPath.<String>read(body, "$.title")).isEqualTo("Bad Gateway");
        assertThat(JsonPath.<String>read(body, "$.detail")).isEqualTo("Upstream service unavailable");
        assertThat(JsonPath.<String>read(body, "$.traceId")).matches("[0-9a-f]{32}");
        // Địa chỉ nội bộ của service không ra tới client.
        assertThat(body).doesNotContain("localhost").doesNotContain("Connection refused");
    }

    @Test
    void redirectFromBackendIsReturnedNotFollowed() {
        // Gateway MVC tự đặt spring.http.clients.redirects=dont-follow (api-gateway.md). Follow thì gateway đi theo
        // Location do backend chọn, kể cả ra ngoài cụm. Test canh mặc định này, không đổi code.
        order.stubFor(get(urlPathEqualTo("/v1/orders/old"))
                .willReturn(aResponse().withStatus(302).withHeader(HttpHeaders.LOCATION, order.baseUrl() + "/v1/orders/new")));

        client().get().uri("/v1/orders/old")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .exchange()
                .expectStatus().isFound()
                .expectHeader().valueEquals(HttpHeaders.LOCATION, order.baseUrl() + "/v1/orders/new");
        order.verify(0, getRequestedFor(urlPathEqualTo("/v1/orders/new")));
        order.verify(1, anyRequestedFor(anyUrl()));
    }
}
