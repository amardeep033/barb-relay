package com.barbrelay.core.eventtype;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.common.dto.PageResult;
import com.barbrelay.core.eventtype.dto.Activation;
import com.barbrelay.core.eventtype.dto.EventTypeResponse;
import com.barbrelay.core.eventtype.dto.RegisterEventType;
import com.barbrelay.core.eventtype.dto.UpdateDescription;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID_EVENT_TYPES)
public class EventTypeController {
    private final EventTypeService service;

    public EventTypeController(EventTypeService service) {
        this.service = service;
    }

    @PostMapping("")
    @ResponseStatus(HttpStatus.CREATED)
    public EventTypeResponse register(@PathVariable("applicationId") UUID app_id, @Valid @RequestBody RegisterEventType request) {
        return service.registerEventType(app_id, request);
    }

    @GetMapping("")
    public PageResult<EventTypeResponse> list(@PathVariable("applicationId") UUID app_id,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(defaultValue = "") String status,
            @PageableDefault(sort = "createdAt") Pageable pageable) {
        return service.listEventTypes(app_id, searchQuery, status, pageable);
    }

    @GetMapping(ApiPaths.EVENT_TYPE_ID)
    public EventTypeResponse get(@PathVariable("applicationId") UUID app_id, @PathVariable("eventTypeId") UUID event_type_id) {
        return service.getEventType(app_id, event_type_id);
    }

    @PutMapping(ApiPaths.EVENT_TYPE_ID)
    public EventTypeResponse update(@PathVariable("applicationId") UUID app_id, @PathVariable("eventTypeId") UUID event_type_id,
            @Valid @RequestBody UpdateDescription request) {
        return service.updateEventType(app_id, event_type_id, request);
    }

    @PutMapping(ApiPaths.EVENT_TYPE_ID_ACTIVATION)
    public EventTypeResponse activation(@PathVariable("applicationId") UUID app_id, @PathVariable("eventTypeId") UUID event_type_id,
            @Valid @RequestBody Activation request) {
        return service.setEventTypeActive(app_id, event_type_id, request.active());
    }

    @DeleteMapping(ApiPaths.EVENT_TYPE_ID)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("applicationId") UUID app_id, @PathVariable("eventTypeId") UUID event_type_id) {
        service.deleteEventType(app_id, event_type_id);
    }

}
