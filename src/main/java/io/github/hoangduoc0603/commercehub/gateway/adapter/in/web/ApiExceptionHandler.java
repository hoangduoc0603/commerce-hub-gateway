package io.github.hoangduoc0603.commercehub.gateway.adapter.in.web;

import java.net.http.HttpTimeoutException;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

// Chép từ hello (G0-28, G0-29), G1-09 bước 2. Bỏ hai override cho lỗi validate và sai kiểu tham số (cùng toJsonPointer):
// gateway không có controller nhận body hay @PathVariable, mọi request đi thẳng xuống service.
// Một chỗ duy nhất biến exception thành Problem Details (RFC 9457). Chuẩn: docs/standards/rest-api.md (repo docs).
// Kế thừa ResponseEntityExceptionHandler: lớp này đã có @ExceptionHandler cho mọi exception của Spring MVC
// (404 path lạ, 405...) và mọi ErrorResponseException; ta chỉ override chỗ cần đổi.
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final Tracer tracer;

    ApiExceptionHandler(Tracer tracer) {
        this.tracer = tracer;
    }

    // Mọi đường xử lý của ResponseEntityExceptionHandler đều kết thúc ở đây, nên gắn traceId một lần là phủ mọi lỗi.
    @Override
    protected ResponseEntity<Object> createResponseEntity(@Nullable Object body, HttpHeaders headers,
                                                          HttpStatusCode statusCode, WebRequest request) {
        if (body instanceof ProblemDetail problem) {
            // Span của request do ServerHttpObservationFilter mở; advice chạy bên trong filter nên span còn hiện hành.
            Span span = tracer.currentSpan();
            if (span != null) {
                problem.setProperty("traceId", span.context().traceId());
            }
        }
        return super.createResponseEntity(body, headers, statusCode, request);
    }

    // 401 từ filter của Spring Security (qua entry point trong SecurityConfig).
    @ExceptionHandler(AuthenticationException.class)
    @Nullable ResponseEntity<Object> handleAuthentication(AuthenticationException ex, WebRequest request) {
        // Không có token: RFC 6750 §3 chỉ "Bearer", không mã lỗi.
        HttpStatus status = HttpStatus.UNAUTHORIZED;
        String challenge = "Bearer";
        String detail = "Bearer token required";
        // Có token mà bị từ chối: chỉ mã lỗi RFC 6750 §3.1, không error_description (lý do nằm ở log TRACE).
        if (ex instanceof OAuth2AuthenticationException oauth2 && oauth2.getError() instanceof BearerTokenError error) {
            status = error.getHttpStatus();
            challenge = "Bearer error=\"%s\"".formatted(error.getErrorCode());
            detail = "Bearer token rejected: " + error.getErrorCode();
        }
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.WWW_AUTHENTICATE, challenge);
        return handleExceptionInternal(ex, ProblemDetail.forStatusAndDetail(status, detail), headers, status, request);
    }

    // Không KIỂM được token vì lỗi phía server (tải JWKS hỏng): 503, không 401, để client không xin token mới liên tục.
    @ExceptionHandler(AuthenticationServiceException.class)
    @Nullable ResponseEntity<Object> handleAuthenticationService(AuthenticationServiceException ex, WebRequest request) {
        log.error("Cannot verify bearer token", ex);
        // detail cố định: message gốc chứa địa chỉ Keycloak và chi tiết TLS.
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Token verification unavailable");
        return handleExceptionInternal(ex, body, new HttpHeaders(), HttpStatus.SERVICE_UNAVAILABLE, request);
    }

    // Lỗi khi gọi backend (G1-09 bước 4, api-gateway.md mục "Gọi backend"). Proxy gọi backend bằng RestClient, và
    // RestClient bọc mọi IOException thành ResourceAccessException; nguyên nhân thật nằm ở getCause(). Thiếu handler này
    // thì lỗi rơi vào handleUnexpected thành 500, tức là báo lỗi ở gateway trong khi chỗ hỏng là backend.
    @ExceptionHandler(ResourceAccessException.class)
    @Nullable ResponseEntity<Object> handleUpstreamFailure(ResourceAccessException ex, WebRequest request) {
        // HttpTimeoutException: quá read-timeout. Lớp con HttpConnectTimeoutException: quá connect-timeout. Cả hai là
        // backend không trả lời kịp: 504 (RFC 9110 §15.6.5). Còn lại (từ chối kết nối, không phân giải được tên,
        // đứt kết nối giữa chừng): không nhận được câu trả lời hợp lệ: 502 (RFC 9110 §15.6.3).
        boolean timedOut = ex.getCause() instanceof HttpTimeoutException;
        HttpStatus status = timedOut ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
        String detail = timedOut ? "Upstream service did not respond in time" : "Upstream service unavailable";
        // WARN không stack trace: lỗi vận hành của backend, không phải bug của gateway; tỉ lệ 502/504 đã có trong metric
        // http.server.requests. Chỉ ghi path, không query (cursor, từ khóa tìm kiếm) và không header (token).
        // Tên lớp của nguyên nhân thay cho message: message chứa địa chỉ nội bộ, vẫn đủ phân biệt timeout với từ chối.
        String path = request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : "?";
        String cause = ex.getCause() != null ? ex.getCause().getClass().getSimpleName() : "unknown";
        log.warn("Upstream call failed: status={} path={} cause={}", status.value(), path, cause);
        // detail cố định: message của ResourceAccessException chứa URL nội bộ của service.
        return handleExceptionInternal(ex, ProblemDetail.forStatusAndDetail(status, detail), new HttpHeaders(), status,
                request);
    }

    // Lưới cuối cho exception không ai xử lý. Thiếu handler này thì exception rơi xuống /error của Boot: JSON khác dạng,
    // không traceId.
    @ExceptionHandler(Exception.class)
    @Nullable ResponseEntity<Object> handleUnexpected(Exception ex, WebRequest request) {
        log.error("Unhandled exception", ex);
        // detail cố định, không lấy ex.getMessage(): ở gateway message có thể chứa header Authorization (N11).
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error");
        return handleExceptionInternal(ex, body, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
    }
}
