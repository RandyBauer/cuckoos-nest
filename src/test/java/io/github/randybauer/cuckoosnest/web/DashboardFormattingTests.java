package io.github.randybauer.cuckoosnest.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.randybauer.cuckoosnest.alert.Alert;
import io.github.randybauer.cuckoosnest.decoy.Decoy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The small text helpers behind the dashboard: relative times, short tokens, touch details. */
class DashboardFormattingTests {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
    private final DashboardController controller =
            new DashboardController(null, null, null, null, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void relativeTimesPickTheRightUnit() {
        assertThat(controller.ago(null)).isEqualTo(new DashboardController.Ago("time.never", 0));
        assertThat(controller.ago(NOW.minusSeconds(59))).isEqualTo(new DashboardController.Ago("time.now", 0));
        assertThat(controller.ago(NOW.minus(Duration.ofMinutes(2))))
                .isEqualTo(new DashboardController.Ago("time.minutes", 2));
        assertThat(controller.ago(NOW.minus(Duration.ofMinutes(59))))
                .isEqualTo(new DashboardController.Ago("time.minutes", 59));
        assertThat(controller.ago(NOW.minus(Duration.ofHours(1))))
                .isEqualTo(new DashboardController.Ago("time.hours", 1));
        assertThat(controller.ago(NOW.minus(Duration.ofHours(23))))
                .isEqualTo(new DashboardController.Ago("time.hours", 23));
        assertThat(controller.ago(NOW.minus(Duration.ofDays(3))))
                .isEqualTo(new DashboardController.Ago("time.days", 3));
    }

    @Test
    void tokensUpToThirtyTwoCharactersAreShownInFull() {
        String toolName = "export_customer_records_internal"; // 32 characters
        assertThat(DashboardController.shortToken(toolName)).isEqualTo(toolName);
        assertThat(DashboardController.shortToken("nest_testkeyfortheunitchecksum000000k8S6V"))
                .isEqualTo("nest_testk…k8S6V");
    }

    @Test
    void theDetailIsThePathForWebTouchesAndTheToolCallForAgents() {
        Decoy decoy = new Decoy("URL", "tok", "label", null, NOW);
        Alert web =
                new Alert(decoy, NOW, Alert.Channel.HTTP, "1.2.3.4", "curl", Map.of("method", "GET", "path", "/t/tok"));
        Alert agent = new Alert(
                decoy,
                NOW,
                Alert.Channel.MCP,
                null,
                "claude-code",
                Map.of("tool", "dump_user_passwords", "arguments", "{env=prod}"));
        Alert bare = new Alert(decoy, NOW, Alert.Channel.HTTP, null, null, Map.of());

        assertThat(DashboardController.detail(web)).isEqualTo("GET /t/tok");
        assertThat(DashboardController.detail(agent)).isEqualTo("dump_user_passwords {env=prod}");
        assertThat(DashboardController.detail(bare)).isEmpty();
    }
}
