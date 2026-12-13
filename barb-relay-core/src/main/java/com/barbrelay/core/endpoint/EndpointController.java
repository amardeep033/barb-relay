package com.barbrelay.core.endpoint;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.common.dto.PageResult;
import com.barbrelay.core.endpoint.dto.AdminEndpointUpdate;
import com.barbrelay.core.endpoint.dto.IssuedEndpoint;
import com.barbrelay.core.endpoint.dto.RegisterEndpoint;
import com.barbrelay.core.endpoint.dto.UpdateEndpoint;
import com.barbrelay.core.endpoint.dto.WebhookEndpoint;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID_ENDPOINTS)
public class EndpointController {
    private final EndpointService service;

    public EndpointController(EndpointService service) {
        this.service = service;
    }

    @PostMapping("")
    public ResponseEntity<IssuedEndpoint> register(@PathVariable("applicationId") UUID app_id,
            @Valid @RequestBody RegisterEndpoint request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(service.registerEndpoint(app_id, request));
    }

    @GetMapping("")
    public PageResult<WebhookEndpoint> list(@PathVariable("applicationId") UUID app_id,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(defaultValue = "") String status,
            @PageableDefault(sort = "createdAt") Pageable pageable) {
        return service.listEndpoints(app_id, searchQuery, status, pageable);
    }

    @GetMapping(ApiPaths.ENDPOINT_ID)
    public WebhookEndpoint get(@PathVariable("applicationId") UUID app_id, @PathVariable("endpointId") UUID endpoint_id) {
        return service.getEndpoint(app_id, endpoint_id);
    }

    @PutMapping(ApiPaths.ENDPOINT_ID)
    public WebhookEndpoint update(@PathVariable("applicationId") UUID app_id, @PathVariable("endpointId") UUID endpoint_id,
            @Valid @RequestBody UpdateEndpoint request) {
        return service.updateEndpoint(app_id, endpoint_id, request);
    }

    @DeleteMapping(ApiPaths.ENDPOINT_ID)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("applicationId") UUID app_id, @PathVariable("endpointId") UUID endpoint_id) {
        service.deleteEndpoint(app_id, endpoint_id);
    }

    @PutMapping(ApiPaths.ENDPOINT_ID_ADMIN)
    public WebhookEndpoint admin(@PathVariable("applicationId") UUID app_id, @PathVariable("endpointId") UUID endpoint_id,
            @Valid @RequestBody AdminEndpointUpdate request) {
        return service.adminEndpointUpdate(app_id, endpoint_id, request);
    }

    @PostMapping(ApiPaths.ENDPOINT_ID_SIGNING_SECRET_ROTATE)
    public ResponseEntity<IssuedEndpoint> rotateSigningSecret(
            @PathVariable("applicationId") UUID app_id, @PathVariable("endpointId") UUID endpoint_id) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(service.rotateSigningSecret(app_id, endpoint_id));
    }

}
