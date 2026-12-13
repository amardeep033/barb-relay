package com.barbrelay.core.apikey;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.apikey.dto.ApiKeyDetails;
import com.barbrelay.core.apikey.dto.CreateApiKey;
import com.barbrelay.core.apikey.dto.IssuedApiKey;
import com.barbrelay.core.common.dto.PageResult;
import com.barbrelay.core.common.dto.UpdateName;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID_API_KEYS)
public class ApiKeyController {
    private final ApiKeyService service;

    public ApiKeyController(ApiKeyService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<IssuedApiKey> create(@PathVariable("applicationId") UUID app_id,
            @Valid @RequestBody CreateApiKey request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(service.create(app_id, request.name()));
    }

    @GetMapping
    public PageResult<ApiKeyDetails> list(@PathVariable("applicationId") UUID app_id,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(defaultValue = "") String status,
            @PageableDefault(sort = "createdAt") Pageable pageable) {
        return service.list(app_id, searchQuery, status, pageable);
    }

    @GetMapping(ApiPaths.KEY_ID)
    public ApiKeyDetails get(@PathVariable("applicationId") UUID app_id, @PathVariable("keyId") UUID api_key_id) {
        return service.get(app_id, api_key_id);
    }

    @PutMapping(ApiPaths.KEY_ID)
    public ApiKeyDetails update(@PathVariable("applicationId") UUID app_id, @PathVariable("keyId") UUID api_key_id,
            @Valid @RequestBody UpdateName request) {
        return service.update(app_id, api_key_id, request);
    }

    @DeleteMapping(ApiPaths.KEY_ID)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable("applicationId") UUID app_id, @PathVariable("keyId") UUID api_key_id) {
        service.revoke(app_id, api_key_id);
    }

    @PostMapping(ApiPaths.KEY_ID_ROTATE)
    public ResponseEntity<IssuedApiKey> rotate(@PathVariable("applicationId") UUID app_id, @PathVariable("keyId") UUID api_key_id) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(service.rotate(app_id, api_key_id));
    }

}
