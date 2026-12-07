package io.github.hoangduoc0603.commercehub.gateway.adapter.out.backend;

import io.micrometer.common.KeyValue;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.observation.ClientHttpObservationDocumentation.HighCardinalityKeyNames;
import org.springframework.http.client.observation.ClientRequestObservationContext;
import org.springframework.http.client.observation.DefaultClientRequestObservationConvention;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

// G1-09 bước 5 (N11, observability.md): span của lời gọi xuống backend ghi http.url KHÔNG có query.
// Mặc định của Spring (DefaultClientRequestObservationConvention.requestUri) ghi nguyên URI, kể cả query; gateway chuyển
// nguyên query của client (tìm đơn theo số điện thoại, tên người mua), nên PII lên Tempo. Phía server không bị:
// DefaultServerRequestObservationConvention ghi getRequestURI(), vốn không có query.
// Là bean thì RestClientObservationAutoConfiguration của Boot dùng nó thay cho convention mặc định, cho mọi RestClient
// dựng từ RestClient.Builder của Boot, trong đó có proxy của Gateway MVC. Tên observation cố định là mặc định
// (http.client.requests, constructor không tham số): metric và tên span không đổi. Hệ quả: property
// management.observations.http.client.requests.name không còn tác dụng, vì Boot chỉ đọc nó khi tự tạo convention.
@Component
class PathOnlyClientRequestObservationConvention extends DefaultClientRequestObservationConvention {

    @Override
    protected KeyValue requestUri(ClientRequestObservationContext context) {
        ClientHttpRequest request = context.getCarrier();
        if (request == null) {
            return super.requestUri(context);
        }
        // Giữ scheme, host, port, path: đủ biết gọi backend nào, đường nào. Bỏ query và fragment.
        // build(true): path đã mã hóa sẵn, không mã hóa lại "%".
        String url = UriComponentsBuilder.fromUri(request.getURI()).replaceQuery(null).fragment(null)
                .build(true).toUriString();
        return KeyValue.of(HighCardinalityKeyNames.HTTP_URL, url);
    }
}
