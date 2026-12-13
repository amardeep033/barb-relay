package com.barbrelay.core.ingress;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.ingress.dto.IncomingRequestEntry;
import com.barbrelay.core.common.dto.PageResult;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
public class IncomingRequestController {
    private final IncomingRequestService service;

    public IncomingRequestController(IncomingRequestService service) {
        this.service = service;
    }

    @GetMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID_INCOMING_REQUESTS)
    public PageResult<IncomingRequestEntry> application(@PathVariable("applicationId") UUID app_id,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(name = "apiKeyName", defaultValue = "") String api_key_name,
            @RequestParam(name = "authMethod", defaultValue = "") String auth_method, @RequestParam(name = "httpStatus", required = false) Integer http_status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.list(app_id, status, searchQuery, api_key_name, auth_method, http_status, page, size);
    }
}
