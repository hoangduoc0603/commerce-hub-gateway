package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.client.RestTestClient;

// G0-30 bước 1 (N12): Prometheus scrape được độ trễ HTTP dạng histogram ở cổng quản trị.
// @AutoConfigureMetrics: mặc định @SpringBootTest tắt export metric (chỉ SimpleMeterRegistry), nên không có
// PrometheusMeterRegistry và không có /actuator/prometheus dù cấu hình đúng. Annotation đổi khóa cache context:
// class này khởi động context và container riêng.
@AutoConfigureMetrics
// RANDOM_PORT: Tomcat thật. Metric http.server.requests do filter của MVC ghi, nên cần một request HTTP thật.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestJwtConfiguration.class)
class PrometheusMetricsTests {

    @LocalServerPort
    int serverPort;

    @LocalManagementPort
    int managementPort;

    RestTestClient on(int port) {
        return RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void N12_httpServerRequestsArePublishedAsHistogram() {
        // /livez mở không cần token (SecurityConfig), đủ để Timer http.server.requests có một lần đo.
        on(serverPort).get().uri("/livez").exchange().expectStatus().isOk();

        // Gọi đúng như Prometheus: cổng quản trị, không token (ServiceMonitor không gửi Authorization).
        String body = on(managementPort).get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        // Có _bucket mới tính được p99 phía server (histogram_quantile), gộp được giữa các pod.
        // Chỉ có _count/_sum/_max thì chỉ ra trung bình và max. Có "{" để không khớp nhầm dòng # HELP / # TYPE.
        assertThat(body).contains("http_server_requests_seconds_bucket{");
        // Request đang chạy (LongTaskTimer http.server.requests.active) không cần bucket: tắt để khỏi tốn series.
        assertThat(body).doesNotContain("http_server_requests_active_seconds_bucket{");
    }

    @Test
    void N12_histogramBucketCarriesExemplarOfSampledTrace() {
        // traceparent cờ 01: bên gọi đã quyết sample, sampler parent-based theo nên trace chắc chắn được giữ.
        // Biết trước trace-id thì kiểm được exemplar trỏ ĐÚNG trace của request, không chỉ "có một exemplar nào đó".
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        // /readyz, không phải /livez: mỗi bucket giữ một exemplar và chỉ thay sau tối thiểu 7 s (prometheus-metrics-core).
        // httpServerRequestsArePublishedAsHistogram đã gọi /livez trong cùng context; dùng uri khác để có bucket riêng.
        on(serverPort).get().uri("/readyz")
                .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                .exchange().expectStatus().isOk();

        String body = on(managementPort).get().uri("/actuator/prometheus")
                // Exemplar chỉ có trong OpenMetrics. Không gửi Accept thì endpoint trả text 0.0.4, không có exemplar.
                .header("Accept", "application/openmetrics-text; version=1.0.0")
                .exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        // Exemplar nằm cuối dòng bucket: ... 1 # {span_id="...",trace_id="..."} <giá trị> <thời điểm>.
        // Grafana đọc nhãn trace_id (exemplarTraceIdDestinations, G0-14) để mở Tempo.
        assertThat(body.lines())
                .anyMatch(line -> line.startsWith("http_server_requests_seconds_bucket{")
                        && line.contains("uri=\"/readyz\"")
                        && line.contains("# {span_id=")
                        && line.contains("trace_id=\"" + traceId + "\""));
    }
}
