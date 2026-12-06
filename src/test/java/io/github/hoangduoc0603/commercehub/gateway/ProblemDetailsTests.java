package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;
// jwt(): đặt sẵn JwtAuthenticationToken vào SecurityContext, KHÔNG qua JwtDecoder. Kiểm token thật: JwtAuthenticationTests.
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

// Dạng Problem Details (RFC 9457) cho lỗi HTTP chung, chép từ hello (G0-28), G1-09 bước 2. Chuẩn: docs/standards/rest-api.md.
// Gateway không có controller nhận body hay tham số, nên chỉ còn 404 của path không khớp.
// 401: JwtAuthenticationTests. 500: UnexpectedErrorTests. 503: JwksUnavailableTests.
@SpringBootTest
@AutoConfigureMockMvc
class ProblemDetailsTests {

    @Autowired
    MockMvcTester mvc;

    @Test
    void unknownPathReturns404Problem() {
        // Không handler nào khớp thì Spring ném NoResourceFoundException (là một ErrorResponse).
        MvcTestResult result = mvc.get().uri("/v1/khong-co").with(jwt()).exchange();
        assertThat(result)
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
        // Spring 7.0 không ghi type khi là about:blank; RFC 9457 §4.2.1: vắng type nghĩa là about:blank.
        assertThat(result).bodyJson().doesNotHavePath("$.type");
        assertThat(result).bodyJson().extractingPath("$.title").isEqualTo("Not Found");
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(404);
        assertThat(result).bodyJson().extractingPath("$.traceId").asString().matches("[0-9a-f]{32}");
    }

    @Test
    void N12_traceIdComesFromIncomingTraceparent() {
        // Ví dụ trong spec W3C Trace Context. BFF seller-web gửi traceparent thì lỗi của gateway phải mang đúng trace
        // đó, không mở trace mới: người trực đi từ lỗi trên trình duyệt tới trace có cả BFF lẫn gateway.
        MvcTestResult result = mvc.get().uri("/v1/khong-co").with(jwt())
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
                .exchange();
        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.traceId").isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    }
}
