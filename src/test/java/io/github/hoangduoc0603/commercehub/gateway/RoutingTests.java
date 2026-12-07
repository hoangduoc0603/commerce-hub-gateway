package io.github.hoangduoc0603.commercehub.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.havingExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

// G1-09 bước 3 (spec G1 story 106, ADR-0008): bảng route theo tiền tố trong application.yaml, chuẩn api-gateway.md.
// Mỗi backend là một WireMock riêng trên cổng riêng, trả tên của chính nó: body của response cho biết request tới đâu.
// RANDOM_PORT: Tomcat và HTTP client thật, đúng đường request trên lab (gateway đọc body từ servlet input stream).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestJwtConfiguration.class)
class RoutingTests {

    @RegisterExtension
    static WireMockExtension workspace = backend();
    @RegisterExtension
    static WireMockExtension channelConnector = backend();
    @RegisterExtension
    static WireMockExtension catalog = backend();
    @RegisterExtension
    static WireMockExtension inventory = backend();
    @RegisterExtension
    static WireMockExtension order = backend();

    // Cổng 0: hệ điều hành chọn cổng trống. Extension khởi động server trước mọi test và reset stub, request đã ghi
    // giữa các test.
    static WireMockExtension backend() {
        return WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();
    }

    // Đúng các property gitops đặt trên lab (env GATEWAY_BACKENDS_<SVC>, ticket 10). Chạy trước khi Boot bind route.
    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        registry.add("gateway.backends.workspace", workspace::baseUrl);
        registry.add("gateway.backends.channel-connector", channelConnector::baseUrl);
        registry.add("gateway.backends.catalog", catalog::baseUrl);
        registry.add("gateway.backends.inventory", inventory::baseUrl);
        registry.add("gateway.backends.order", order::baseUrl);
    }

    @LocalServerPort
    int port;

    @Autowired
    TestJwts jwts;

    @BeforeEach
    void stubBackends() {
        Map.of("workspace", workspace, "channel-connector", channelConnector, "catalog", catalog,
                "inventory", inventory, "order", order)
                .forEach((name, backend) -> backend.stubFor(WireMock.any(anyUrl())
                        .willReturn(aResponse().withStatus(200).withBody(name))));
    }

    RestTestClient client() {
        return RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    // Bảng route của spec G1 mục "gateway". Mỗi tiền tố thử cả đường gốc (không có "/" sau) lẫn đường con.
    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "/v1/me, workspace",
            "/v1/me/workspaces, workspace",
            "/v1/workspaces, workspace",
            "/v1/workspaces/0193a1b2-0000-7000-8000-000000000001/members, workspace",
            "/v1/shops, channel-connector",
            "/v1/shops/0193a1b2-0000-7000-8000-000000000002, channel-connector",
            "/v1/master-skus, catalog",
            "/v1/master-skus/imports, catalog",
            "/v1/listings, catalog",
            "/v1/listings/0193a1b2-0000-7000-8000-000000000003, catalog",
            "/v1/stock-items, inventory",
            "/v1/stock-items/0193a1b2-0000-7000-8000-000000000004/adjustments, inventory",
            "/v1/orders, order",
            "/v1/orders/0193a1b2-0000-7000-8000-000000000005, order"
    })
    void prefixRoutesToItsBackend(String path, String backend) {
        String body = client().get().uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(body).isEqualTo(backend);
    }

    @Test
    void getKeepsPathQueryAndHeaders() {
        String token = jwts.valid();
        String workspaceId = UUID.randomUUID().toString();
        // Query lặp tham số, có dấu tiếng Việt và khoảng trắng (đã mã hóa), cursor base64url: dạng thật của API danh sách.
        // URI.create: uri(String) coi chuỗi là template và mã hóa lại "%" thành "%25" (đã gặp: backend nhận
        // q=%C3%A1o%20thun nguyên văn). URI gửi đúng các byte đã mã hóa, như trình duyệt và BFF.
        client().get().uri(URI.create("http://localhost:" + port
                        + "/v1/orders?status=Pending&status=Shipped&q=%C3%A1o%20thun&cursor=eyJ2IjoxLCJrIjpbXX0"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("X-Workspace-Id", workspaceId)
                .exchange()
                .expectStatus().isOk();

        // Service tự kiểm JWT và Member (ADR-0008): token và Workspace phải tới nguyên văn, gateway không đổi gì.
        order.verify(1, getRequestedFor(urlPathEqualTo("/v1/orders"))
                .withQueryParam("status", havingExactly("Pending", "Shipped"))
                .withQueryParam("q", equalTo("áo thun"))
                .withQueryParam("cursor", equalTo("eyJ2IjoxLCJrIjpbXX0"))
                .withHeader(HttpHeaders.AUTHORIZATION, equalTo("Bearer " + token))
                .withHeader("X-Workspace-Id", equalTo(workspaceId)));
    }

    @Test
    void postKeepsBodyAndCommandHeaders() {
        String key = UUID.randomUUID().toString();
        client().post().uri("/v1/workspaces")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .header("Idempotency-Key", key)
                .header(HttpHeaders.IF_MATCH, "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"name": "Shop Áo Đẹp"}""")
                .exchange()
                .expectStatus().isOk();

        workspace.verify(1, postRequestedFor(urlPathEqualTo("/v1/workspaces"))
                .withHeader("Idempotency-Key", equalTo(key))
                .withHeader(HttpHeaders.IF_MATCH, equalTo("\"3\""))
                // RestTestClient tự thêm ";charset=UTF-8" khi ghi body String; gateway chuyển nguyên header của client.
                .withHeader(HttpHeaders.CONTENT_TYPE, equalTo("application/json;charset=UTF-8"))
                .withRequestBody(equalToJson("""
                        {"name": "Shop Áo Đẹp"}""")));
    }

    @Test
    void backendErrorIsReturnedUnchanged() {
        // Lỗi nghiệp vụ của service (ở đây 412 khi If-Match lệch, rest-api.md) đi nguyên về client: gateway không bọc
        // thành Problem Details của nó, không đổi status, giữ header của backend.
        String problem = """
                {"title":"Precondition Failed","status":412,"traceId":"4bf92f3577b34da6a3ce929d0e0e4736"}""";
        inventory.stubFor(WireMock.put(urlPathEqualTo("/v1/stock-items/x"))
                .willReturn(aResponse().withStatus(412)
                        .withHeader(HttpHeaders.CONTENT_TYPE, "application/problem+json")
                        .withHeader(HttpHeaders.ETAG, "\"7\"")
                        .withBody(problem)));

        client().put().uri("/v1/stock-items/x")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .exchange()
                .expectStatus().isEqualTo(412)
                .expectHeader().valueEquals(HttpHeaders.ETAG, "\"7\"")
                .expectHeader().contentType("application/problem+json")
                .expectBody().json(problem);
    }

    // Không khớp tiền tố nào: 404 của chính gateway, không backend nào nhận request. "/v1/meow" bắt đầu bằng "/v1/me"
    // nhưng không phải đường con của nó; "/actuator/health" ở cổng chính không bao giờ bị định tuyến.
    @ParameterizedTest
    @ValueSource(strings = {"/v1/meow", "/v1", "/v1/", "/v2/orders", "/orders", "/actuator/health"})
    void unknownPathIs404AndReachesNoBackend(String path) {
        client().get().uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.traceId").exists();
        assertNoBackendCalled();
    }

    @Test
    void BR04_requestWithoutTokenNeverReachesBackend() {
        // Security chạy trước định tuyến: token rác bị chặn ở cửa, không tốn tài nguyên của service.
        client().get().uri("/v1/orders").exchange().expectStatus().isUnauthorized();
        client().get().uri("/v1/orders").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
                .exchange().expectStatus().isUnauthorized();
        assertNoBackendCalled();
    }

    @Test
    void clientSuppliedForwardedHeadersAreDropped() {
        // Không đặt trusted-proxies (api-gateway.md): gateway xóa Forwarded và X-Forwarded-* do client gửi, để client
        // không giả được IP hay host gốc với service phía sau.
        client().get().uri("/v1/orders")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid())
                .header("X-Forwarded-For", "203.0.113.7")
                .header("X-Forwarded-Host", "evil.example")
                .header("Forwarded", "for=203.0.113.7;host=evil.example")
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = order.getAllServeEvents().getFirst().getRequest();
        assertThat(received.getHeaders().keys())
                .noneMatch(name -> name.equalsIgnoreCase("Forwarded") || name.toLowerCase().startsWith("x-forwarded-"));
    }

    void assertNoBackendCalled() {
        for (WireMockExtension backend : new WireMockExtension[] {workspace, channelConnector, catalog, inventory, order}) {
            backend.verify(0, anyRequestedFor(anyUrl()));
        }
    }
}
