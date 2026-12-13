package com.barbrelay.core.event;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.contracts.http.HttpHeaderNames;
import com.barbrelay.core.event.dto.EventAccepted;
import com.barbrelay.core.event.dto.EventDetails;
import com.barbrelay.core.event.dto.IngestRequest;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID_EVENTS)
public class EventController {
    private final EventIngestionService service;

    public EventController(EventIngestionService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EventAccepted receive(@PathVariable("applicationId") UUID app_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key,
            @RequestHeader(value = HttpHeaderNames.IDEMPOTENCY_KEY, required = false) String idempotency_key,
            @Valid @RequestBody IngestRequest request) {
        return service.receive(app_id, api_key, idempotency_key, request);
    }

    @GetMapping(ApiPaths.EVENT_ID)
    public EventDetails details(@PathVariable("applicationId") UUID app_id, @PathVariable("eventId") UUID event_id,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String api_key,
            @RequestParam(name = "includeDeliveries", defaultValue = "true") boolean include_deliveries) {
        return service.details(app_id, event_id, api_key, include_deliveries);
    }

}
