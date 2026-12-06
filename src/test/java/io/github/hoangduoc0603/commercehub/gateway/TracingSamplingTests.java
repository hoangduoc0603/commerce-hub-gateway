package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

// G0-30 bước 2 (N12): mọi trace bắt đầu ở gateway đều được giữ, để traceId trong Problem Details luôn tìm được trên Tempo.
// Cùng annotation với GatewayApplicationTests (MOCK) nên dùng chung context, không tốn thêm.
@SpringBootTest
class TracingSamplingTests {

    // Tracer của Micrometer, Boot nối sang OpenTelemetry SDK (bridge). Cùng bean ApiExceptionHandler đang dùng.
    @Autowired
    Tracer tracer;

    @Test
    void N12_everyRootSpanIsSampled() {
        // Span gốc: không có span hiện tại và không có traceparent, nên sampler parent-based tung xúc xắc theo
        // management.tracing.sampling.probability. KHÔNG kiểm bằng HTTP kèm traceparent cờ 01: request đó luôn được
        // sample (theo bên gọi), test xanh cả ở mức 0.1 và không chứng minh gì.
        int sampled = 0;
        for (int i = 0; i < 100; i++) {
            Span span = tracer.nextSpan().name("sampling-probe").start();
            // sampled() trả Boolean (null = chưa quyết), nên so bằng Boolean.TRUE.equals.
            if (Boolean.TRUE.equals(span.context().sampled())) {
                sampled++;
            }
            span.end();
        }
        // 100 trên 100 là tất định ở mức 1.0. Ở mức 0.1, xác suất lọt cả 100 là 10^-100, nên test không chập chờn.
        assertThat(sampled).as("số span gốc được sample trên 100").isEqualTo(100);
    }
}
