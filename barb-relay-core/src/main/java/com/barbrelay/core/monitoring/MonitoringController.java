package com.barbrelay.core.monitoring;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.contracts.http.HttpHeaderNames;
import com.barbrelay.core.monitoring.dto.DeliveryDetails;
import com.barbrelay.core.monitoring.dto.DeliverySummary;
import com.barbrelay.core.monitoring.dto.EventSummary;
import com.barbrelay.core.monitoring.dto.MonitoringSummary;
import com.barbrelay.core.monitoring.dto.ReplayReceipt;

import com.barbrelay.core.common.dto.PageResult;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID)
public class MonitoringController {
    private final MonitoringService service;

    public MonitoringController(MonitoringService service) {
        this.service = service;
    }

    @GetMapping(ApiPaths.EVENTS)
    public PageResult<EventSummary> events(@PathVariable("applicationId") UUID app_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.events(app_id, api_key, status, searchQuery, page, size);
    }

    @GetMapping(ApiPaths.DELIVERIES)
    public PageResult<DeliverySummary> deliveries(@PathVariable("applicationId") UUID app_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(name = "eventId", required = false) UUID event_id,
            @RequestParam(name = "endpointId", required = false) UUID endpoint_id,
            @RequestParam(name = "includeReplayed", defaultValue = "true") boolean include_replayed, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.deliveries(app_id, api_key, status, searchQuery, event_id, endpoint_id, include_replayed, page, size);
    }

    @GetMapping(ApiPaths.DELIVERIES_DELIVERY_ID)
    public DeliveryDetails delivery(@PathVariable("applicationId") UUID app_id, @PathVariable("deliveryId") UUID delivery_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key) {
        return service.delivery(app_id, delivery_id, api_key);
    }

    @PostMapping(ApiPaths.DELIVERIES_DELIVERY_ID_REPLAY)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReplayReceipt replay(@PathVariable("applicationId") UUID app_id, @PathVariable("deliveryId") UUID delivery_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key,
            @RequestHeader(value = HttpHeaderNames.IDEMPOTENCY_KEY, required = false) String idempotency_key) {
        return service.replay(app_id, delivery_id, api_key, idempotency_key);
    }

    @GetMapping(ApiPaths.ACTIVITY_SUMMARY)
    public MonitoringSummary summary(@PathVariable("applicationId") UUID app_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key) {
        return service.summary(app_id, api_key);
    }

}
