package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

// Chép từ workspace (G0-30 bước 3), G1-09 bước 2 (N12): span rời khỏi pod qua OTLP HTTP và mang danh tính
// service.name/service.namespace. Phần span JDBC và log của workspace không áp cho gateway (không DB).
// RANDOM_PORT: span HTTP server do filter MVC tạo trên Tomcat thật, đúng đường request trên lab.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestSpanExporterConfiguration.class)
class TracingExportTests {

    record OtlpRequest(String method, String path, String contentType, byte[] body) {}

    // Collector giả: HttpServer của JDK, cổng 0 = hệ điều hành chọn cổng trống. Ghi lại mọi request rồi trả 200
    // để exporter coi là gửi thành công (không retry, không log lỗi).
    static final BlockingQueue<OtlpRequest> collectorRequests = new LinkedBlockingQueue<>();
    static final HttpServer fakeCollector = startFakeCollector();

    static HttpServer startFakeCollector() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                collectorRequests.add(new OtlpRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Content-Type"), body));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // Đúng property gitops đặt trên lab (qua env). @DynamicPropertySource chạy TRƯỚC khi Boot đánh giá điều kiện bean,
    // nên @ConditionalOnProperty(endpoint) của exporter OTLP thấy được.
    @DynamicPropertySource
    static void otlpEndpoint(DynamicPropertyRegistry registry) {
        registry.add("management.opentelemetry.tracing.export.otlp.endpoint",
                () -> "http://localhost:" + fakeCollector.getAddress().getPort() + "/v1/traces");
    }

    @AfterAll
    static void stopFakeCollector() {
        fakeCollector.stop(0);
    }

    @LocalServerPort
    int serverPort;

    @Autowired
    InMemorySpanExporter spans;

    // Bean Boot tạo cho OTel SDK. forceFlush() ép BatchSpanProcessor gửi ngay thay vì chờ tới 5 s.
    @Autowired
    SdkTracerProvider tracerProvider;

    // Context dùng chung giữa các test của class: xóa span và request cũ để mỗi test chỉ thấy của mình.
    @BeforeEach
    void reset() {
        spans.reset();
        collectorRequests.clear();
    }

    void get(String path) {
        RestTestClient.bindToServer().baseUrl("http://localhost:" + serverPort).build()
                .get().uri(path).exchange().expectStatus().isOk();
    }

    // Span server kết thúc khi filter MVC đóng Observation, có thể SAU lúc client đã nhận response.
    // Vì vậy flush rồi đọc lặp lại tới 5 s, thay vì flush một lần rồi kết luận "không có span".
    SpanData serverSpan() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            tracerProvider.forceFlush().join(5, TimeUnit.SECONDS);
            List<SpanData> server = spans.getFinishedSpanItems().stream()
                    .filter(s -> s.getKind() == SpanKind.SERVER).toList();
            if (!server.isEmpty()) {
                return server.getFirst();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("không có span SERVER nào sau 5 s");
    }

    @Test
    void N12_serverSpanCarriesResourceAttributes() throws InterruptedException {
        get("/livez");
        SpanData span = serverSpan();
        // Resource gắn cho cả SDK, không cho từng span: Tempo lọc theo service.name, Grafana gom theo service.namespace.
        assertThat(span.getResource().getAttribute(AttributeKey.stringKey("service.name"))).isEqualTo("gateway");
        // Thiếu khóa này thì Collector (k8sattributes) tự điền bằng tên namespace K8s ("gateway"), không phải commerce-hub.
        assertThat(span.getResource().getAttribute(AttributeKey.stringKey("service.namespace"))).isEqualTo("commerce-hub");
    }

    @Test
    void N12_spansAreExportedToCollectorOverOtlpHttp() throws InterruptedException {
        get("/livez");
        // Chờ span có trong bộ nhớ: forceFlush đã chạy, nên exporter OTLP cũng đã gửi lô của nó.
        serverSpan();
        OtlpRequest request = collectorRequests.poll(5, TimeUnit.SECONDS);
        assertThat(request).as("Collector giả không nhận request OTLP nào").isNotNull();
        // Hợp đồng OTLP/HTTP: POST protobuf tới /v1/traces. Collector trên lab (cổng 4318) nhận đúng dạng này.
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/traces");
        assertThat(request.contentType()).isEqualTo("application/x-protobuf");
    }
}
