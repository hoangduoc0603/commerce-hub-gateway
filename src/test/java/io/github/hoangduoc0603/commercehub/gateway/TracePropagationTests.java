package io.github.hoangduoc0603.commercehub.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.TimeUnit;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

// G1-09 bước 5 (N12, N11, api-gateway.md mục "Gọi backend"): trace đi xuyên gateway, và span của lời gọi xuống backend
// không mang query. Span đọc bằng InMemorySpanExporter (TestSpanExporterConfiguration), backend là WireMock.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestJwtConfiguration.class, TestSpanExporterConfiguration.class})
class TracePropagationTests {

    // Ví dụ trong spec W3C Trace Context: BFF seller-web gửi xuống đúng dạng này.
    static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String BFF_SPAN_ID = "00f067aa0ba902b7";

    @RegisterExtension
    static WireMockExtension order = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    // inventory giữ http://localhost:1 của config/application.yaml: lời gọi lỗi, để kiểm span của lỗi.
    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        registry.add("gateway.backends.order", order::baseUrl);
    }

    @LocalServerPort
    int port;

    @Autowired
    TestJwts jwts;

    @Autowired
    InMemorySpanExporter spans;

    // forceFlush() ép BatchSpanProcessor xuất ngay thay vì chờ tới 5 s.
    @Autowired
    SdkTracerProvider tracerProvider;

    @BeforeEach
    void reset() {
        spans.reset();
        order.stubFor(WireMock.any(anyUrl()).willReturn(aResponse().withStatus(200).withBody("[]")));
    }

    RestTestClient.RequestHeadersSpec<?> get(String path) {
        return RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build()
                .get().uri(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwts.valid());
    }

    List<String> traceparentsReceivedByOrder() {
        return order.getAllServeEvents().getFirst().getRequest().getHeaders().getHeader("traceparent").values();
    }

    // Span CLIENT kết thúc trước span SERVER, và span SERVER có thể kết thúc SAU lúc client nhận response: flush rồi
    // đọc lặp lại tới 5 s cho tới khi có span SERVER, như TracingExportTests.
    List<SpanData> finishedSpans() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            tracerProvider.forceFlush().join(5, TimeUnit.SECONDS);
            List<SpanData> all = spans.getFinishedSpanItems();
            if (all.stream().anyMatch(s -> s.getKind() == SpanKind.SERVER)) {
                return all;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("không có span SERVER nào sau 5 s");
    }

    static SpanData only(List<SpanData> all, SpanKind kind) {
        List<SpanData> found = all.stream().filter(s -> s.getKind() == kind).toList();
        assertThat(found).as("số span " + kind).hasSize(1);
        return found.getFirst();
    }

    @Test
    void N12_backendReceivesOneTraceparentFromGatewayClientSpan() throws InterruptedException {
        get("/v1/orders").header("traceparent", "00-" + TRACE_ID + "-" + BFF_SPAN_ID + "-01")
                .exchange().expectStatus().isOk();

        List<SpanData> all = finishedSpans();
        SpanData server = only(all, SpanKind.SERVER);
        SpanData client = only(all, SpanKind.CLIENT);
        // Gateway nối vào trace của BFF: span SERVER là con của span BFF, cùng trace ID.
        assertThat(server.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(server.getParentSpanId()).isEqualTo(BFF_SPAN_ID);
        assertThat(client.getTraceId()).isEqualTo(TRACE_ID);

        // Proxy chép mọi header của BFF xuống backend, rồi observation của RestClient đặt traceparent của span CLIENT.
        // Đúng MỘT giá trị, và trỏ vào span CLIENT của gateway, không phải span của BFF: trên Tempo, span của service nằm
        // dưới span gateway gọi nó. Hai giá trị thì backend tùy ý chọn một, trace có thể đứt.
        assertThat(traceparentsReceivedByOrder())
                .containsExactly("00-" + TRACE_ID + "-" + client.getSpanId() + "-01");
    }

    @Test
    void N12_requestWithoutTraceparentStartsTraceAtGateway() throws InterruptedException {
        get("/v1/orders").exchange().expectStatus().isOk();

        List<SpanData> all = finishedSpans();
        SpanData server = only(all, SpanKind.SERVER);
        SpanData client = only(all, SpanKind.CLIENT);
        // Trace bắt đầu ở gateway: OTel SDK đặt cờ 03 (sampled + random trace ID, W3C Trace Context level 2), không phải
        // 01 như traceparent BFF gửi ở test trên. Chỉ kiểm bit sampled (bit thấp nhất): backend phải giữ trace này.
        assertThat(traceparentsReceivedByOrder()).singleElement().satisfies(traceparent -> {
            assertThat(traceparent).startsWith("00-" + server.getTraceId() + "-" + client.getSpanId() + "-");
            assertThat(Integer.parseInt(traceparent.substring(traceparent.length() - 2), 16) & 1).isEqualTo(1);
        });
    }

    @Test
    void N11_clientSpanUrlHasNoQuery() throws InterruptedException {
        // Tìm đơn theo số điện thoại người mua: query mang PII, không được lên Tempo (N11, observability.md).
        get("/v1/orders?q=0912345678&status=Pending").exchange().expectStatus().isOk();

        List<SpanData> all = finishedSpans();
        SpanData client = only(all, SpanKind.CLIENT);
        // Vẫn giữ scheme, host, port, path: đủ biết gọi backend nào, đường nào.
        assertThat(client.getAttributes().get(AttributeKey.stringKey("http.url")))
                .isEqualTo(order.baseUrl() + "/v1/orders");
        assertNoSpanContains(all, "0912345678");
    }

    @Test
    void N11_failedCallSpanHasNoQuery() throws InterruptedException {
        // Lời gọi lỗi ghi thêm status ERROR và sự kiện exception vào span: cũng không được mang query.
        get("/v1/stock-items?q=0987654321").exchange().expectStatus().isEqualTo(502);

        List<SpanData> all = finishedSpans();
        assertThat(only(all, SpanKind.CLIENT).getAttributes().get(AttributeKey.stringKey("http.url")))
                .isEqualTo("http://localhost:1/v1/stock-items");
        assertNoSpanContains(all, "0987654321");
    }

    // Quét mọi thứ của span đi lên Tempo: tên, attribute, mô tả status, attribute của event (exception.message,
    // exception.stacktrace). SpanData.toString() gồm tất cả những phần đó.
    static void assertNoSpanContains(List<SpanData> all, String secret) {
        assertThat(all).allSatisfy(span -> assertThat(span.toString()).doesNotContain(secret));
    }
}
