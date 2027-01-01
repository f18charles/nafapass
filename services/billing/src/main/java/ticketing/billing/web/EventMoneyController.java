package ticketing.billing.web;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.EventMoneyResponse;
import ticketing.billing.app.EventMoneyService;

@RestController
@RequestMapping("/api/v1/billing/events")
public class EventMoneyController {
    private final EventMoneyService eventMoney;

    public EventMoneyController(EventMoneyService eventMoney) {
        this.eventMoney = eventMoney;
    }

    @GetMapping("/{event_id}/money")
    public EventMoneyResponse get(
        @AuthenticationPrincipal AuthPrincipal principal,
        @PathVariable("event_id") UUID eventId
    ) {
        return eventMoney.get(eventId, principal);
    }
}
