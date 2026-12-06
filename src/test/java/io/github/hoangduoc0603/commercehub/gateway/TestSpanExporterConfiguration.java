package io.github.hoangduoc0603.commercehub.gateway;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

// Seam cho test span (G0-30): Boot gom MỌI bean SpanExporter vào CompositeSpanExporter của BatchSpanProcessor,
// nên chỉ cần khai báo bean này là span kết thúc cũng được ghi vào bộ nhớ, đọc lại được dưới dạng SpanData
// (tên, kind, attribute, parent, resource). Không phải sửa code chính.
// Đặt trong @Import của test cần nó, không quét tự động: các context khác không mang thêm exporter.
@TestConfiguration(proxyBeanMethods = false)
class TestSpanExporterConfiguration {

    @Bean
    InMemorySpanExporter inMemorySpanExporter() {
        return InMemorySpanExporter.create();
    }
}
