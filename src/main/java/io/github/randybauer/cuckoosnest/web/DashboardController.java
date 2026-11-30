package io.github.randybauer.cuckoosnest.web;

import io.github.randybauer.cuckoosnest.alert.Alert;
import io.github.randybauer.cuckoosnest.alert.AlertService;
import io.github.randybauer.cuckoosnest.config.NestProperties;
import io.github.randybauer.cuckoosnest.decoy.Decoy;
import io.github.randybauer.cuckoosnest.decoy.DecoyService;
import io.github.randybauer.cuckoosnest.decoy.DecoyType;
import io.github.randybauer.cuckoosnest.decoy.DecoyTypeRegistry;
import io.github.randybauer.cuckoosnest.decoy.UnknownDecoyTypeException;
import io.github.randybauer.cuckoosnest.decoy.types.CredentialDecoyType;
import io.github.randybauer.cuckoosnest.decoy.types.McpToolDecoyType;
import io.github.randybauer.cuckoosnest.decoy.types.UrlDecoyType;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** The signed-in dashboard: plant decoys, see their bait, retire them, and watch alerts. */
@Controller
public class DashboardController {

    static final Duration ALERT_WINDOW = Duration.ofHours(24);
    static final int ALERT_LIMIT = 50;
    static final int TOKEN_SHOWN_IN_FULL = 32;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** The kinds of decoy in the order the picker shows them; plugins not listed come after. */
    private static final List<String> KIND_ORDER =
            List.of(UrlDecoyType.ID, CredentialDecoyType.ID, McpToolDecoyType.ID);

    private final DecoyService decoys;
    private final AlertService alerts;
    private final DecoyTypeRegistry types;
    private final NestProperties properties;
    private final Clock clock;

    public DashboardController(
            DecoyService decoys, AlertService alerts, DecoyTypeRegistry types, NestProperties properties, Clock clock) {
        this.decoys = decoys;
        this.alerts = alerts;
        this.types = types;
        this.properties = properties;
        this.clock = clock;
    }

    /** "2 min ago", as a message key plus the number that goes in it, so it can be translated. */
    public record Ago(String key, long count) {}

    /** One row of the decoy register. */
    public record DecoyRow(
            UUID id,
            String label,
            String type,
            String location,
            String created,
            String token,
            boolean active,
            long alerts,
            String bait) {}

    /** One line of the touch log. */
    public record AlertRow(
            String when,
            String time,
            Ago ago,
            String decoyLabel,
            String channel,
            String sourceIp,
            String client,
            String detail) {}

    /** The numbers in the summary strip. */
    public record Stats(long activeDecoys, long touches, long agentTouches, Ago lastTouch) {}

    @GetMapping("/")
    public String dashboard(Principal principal, Model model) {
        Map<UUID, Long> counts = alerts.countsByDecoy();
        List<Decoy> all = decoys.list();
        List<DecoyRow> rows = all.stream()
                .map(d -> new DecoyRow(
                        d.getId(),
                        d.getLabel(),
                        d.getType(),
                        d.getLocation(),
                        format(d.getCreatedAt()),
                        shortToken(d.getToken()),
                        d.isActive(),
                        counts.getOrDefault(d.getId(), 0L),
                        bait(d)))
                .toList();
        AlertService.Summary summary = alerts.summary(ALERT_WINDOW);
        model.addAttribute("username", principal.getName());
        model.addAttribute("types", kindsInOrder());
        model.addAttribute("decoys", rows);
        model.addAttribute("alerts", alertRows());
        model.addAttribute(
                "stats",
                new Stats(
                        all.stream().filter(Decoy::isActive).count(),
                        summary.touches(),
                        summary.agentTouches(),
                        ago(summary.lastTouch())));
        return "dashboard";
    }

    /** Just the touch log, for the page's 15-second refresh. */
    @GetMapping("/alerts/fragment")
    public String alertsFragment(Model model) {
        model.addAttribute("alerts", alertRows());
        return "fragments/alerts :: alerts";
    }

    @PostMapping("/decoys")
    public String create(
            @RequestParam String type,
            @RequestParam String label,
            @RequestParam(required = false) String location,
            RedirectAttributes redirect) {
        try {
            Decoy decoy = decoys.create(type, label, location);
            redirect.addFlashAttribute("createdLabel", decoy.getLabel());
            redirect.addFlashAttribute("createdBait", bait(decoy));
        } catch (UnknownDecoyTypeException e) {
            redirect.addFlashAttribute("errorKey", "error.type.unknown");
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute(
                    "errorKey", label == null || label.isBlank() ? "error.label.required" : "error.field.tooLong");
        }
        return "redirect:/";
    }

    @PostMapping("/decoys/{id}/retire")
    public String retire(@PathVariable UUID id, RedirectAttributes redirect) {
        decoys.retire(id);
        redirect.addFlashAttribute("retired", true);
        return "redirect:/";
    }

    private List<String> kindsInOrder() {
        return types.all().stream()
                .map(DecoyType::id)
                .sorted(Comparator.comparingInt((String id) -> {
                            int i = KIND_ORDER.indexOf(id);
                            return i < 0 ? KIND_ORDER.size() : i;
                        })
                        .thenComparing(Comparator.naturalOrder()))
                .toList();
    }

    private List<AlertRow> alertRows() {
        return alerts.recent(ALERT_WINDOW, ALERT_LIMIT).stream()
                .map(a -> new AlertRow(
                        format(a.getTouchedAt()),
                        TIME.format(a.getTouchedAt().atZone(ZoneOffset.UTC)),
                        ago(a.getTouchedAt()),
                        a.getDecoy().getLabel(),
                        a.getChannel().name(),
                        a.getSourceIp() == null ? "" : a.getSourceIp(),
                        a.getUserAgent() == null ? "" : a.getUserAgent(),
                        detail(a)))
                .toList();
    }

    /** The interesting part of a touch: the path that was requested, or the tool and its arguments. */
    static String detail(Alert alert) {
        Map<String, Object> details = alert.getDetails();
        if (alert.getChannel() == Alert.Channel.MCP) {
            Object tool = details.get("tool");
            Object args = details.get("arguments");
            return (tool == null ? "" : tool.toString()) + (args == null ? "" : " " + args);
        }
        Object method = details.get("method");
        Object path = details.get("path");
        return ((method == null ? "" : method + " ") + (path == null ? "" : path)).strip();
    }

    /** Long tokens are shortened for the table; the full bait is one click away. */
    static String shortToken(String token) {
        if (token.length() <= TOKEN_SHOWN_IN_FULL) {
            return token;
        }
        return token.substring(0, 10) + "…" + token.substring(token.length() - 5);
    }

    Ago ago(Instant then) {
        if (then == null) {
            return new Ago("time.never", 0);
        }
        Duration age = Duration.between(then, clock.instant());
        if (age.toMinutes() < 1) {
            return new Ago("time.now", 0);
        }
        if (age.toHours() < 1) {
            return new Ago("time.minutes", age.toMinutes());
        }
        if (age.toDays() < 1) {
            return new Ago("time.hours", age.toHours());
        }
        return new Ago("time.days", age.toDays());
    }

    private String bait(Decoy decoy) {
        return types.find(decoy.getType())
                .map(t -> t.bait(decoy, properties.publicBaseUrl()))
                .orElse("");
    }

    static String format(Instant instant) {
        return WHEN.withLocale(Locale.ROOT).format(instant.atZone(ZoneOffset.UTC));
    }
}
