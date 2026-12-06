package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// G0-30 bước 5 (N12): log stdout là JSON ECS, cặp MDC traceId/spanId phẳng ở gốc, để Collector
// (json_parser, parse_from: attributes.json.traceId, G0-14) đưa vào trường trace và Loki lọc theo trace_id.
// Cùng annotation với GatewayApplicationTests nên dùng chung context; OutputCaptureExtension không đổi khóa cache.
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingTests {

    static final Logger log = LoggerFactory.getLogger(StructuredLoggingTests.class);

    @Autowired
    Tracer tracer;

    @Test
    void N12_logLineIsEcsJsonWithTraceIdAtRoot(CapturedOutput output) {
        // Mở span và đặt làm span hiện tại: listener của Micrometer Tracing ghi traceId/spanId vào MDC,
        // giống hệt lúc filter MVC mở span server cho một request.
        Span span = tracer.nextSpan().name("logging-probe").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            log.info("logging probe");
        } finally {
            span.end();
        }

        // Mỗi log là đúng một dòng: Collector đọc stdout theo dòng, một dòng là một log record.
        String line = output.getOut().lines().filter(l -> l.contains("logging probe")).findFirst().orElseThrow();
        // Jackson 3 (tools.jackson) đi kèm Boot 4. Dòng không phải JSON thì readTree ném lỗi: test đỏ ngay.
        JsonNode json = JsonMapper.shared().readTree(line);
        // Khóa MDC phẳng ở gốc: đúng đường dẫn Collector đọc. Đổi thành trace.id lồng thì Loki mất trace_id.
        assertThat(json.path("traceId").asString()).isEqualTo(span.context().traceId());
        assertThat(json.path("spanId").asString()).isEqualTo(span.context().spanId());
        // Trường ECS là object lồng ("log":{"level":...}), không phải khóa có dấu chấm: đọc bằng JSON Pointer.
        assertThat(json.at("/log/level").asString()).isEqualTo("INFO");
        assertThat(json.at("/service/name").asString()).isEqualTo("gateway");
    }
}
