package io.github.hoangduoc0603.commercehub.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.boot.test.context.SpringBootTest;

// Kiểm giá trị Boot đã bind, không kiểm chuỗi trong application.yaml: đặt sai chỗ thì test đỏ (zero-downtime.md).
// Không đo thời gian dừng thật: việc đó làm khi rollout dưới tải.
@SpringBootTest
class ShutdownSettingsTests {

    @Autowired
    LifecycleProperties lifecycle;

    @Test
    void shutdownPhaseTimeoutIsTwentySeconds() {
        assertThat(lifecycle.getTimeoutPerShutdownPhase()).isEqualTo(Duration.ofSeconds(20));
    }
}
