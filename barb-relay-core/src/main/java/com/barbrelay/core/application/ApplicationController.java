package com.barbrelay.core.application;

import com.barbrelay.core.common.ApiPaths;
import com.barbrelay.core.application.dto.ApplicationResponse;
import com.barbrelay.core.application.dto.RegisterApplication;
import com.barbrelay.core.application.dto.UpdateApplication;
import com.barbrelay.core.common.dto.PageResult;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(ApiPaths.API_V1_USERS_USER_ID_APPLICATIONS)
public class ApplicationController {
    private final ApplicationService service;

    public ApplicationController(ApplicationService service) {
        this.service = service;
    }

    @PostMapping("")
    @ResponseStatus(HttpStatus.CREATED)
    public ApplicationResponse register(@PathVariable("userId") UUID user_id, @Valid @RequestBody RegisterApplication request) {
        return service.registerApplication(user_id, request);
    }

    @GetMapping("")
    public PageResult<ApplicationResponse> list(@PathVariable("userId") UUID user_id,
            @RequestParam(name = "q", defaultValue = "") String searchQuery, @RequestParam(defaultValue = "") String status,
            @RequestParam(name = "clientId", required = false) UUID client_id, @PageableDefault(sort = "createdAt") Pageable pageable) {
        return service.listApplications(user_id, searchQuery, status, client_id, pageable);
    }

    @GetMapping(ApiPaths.APPLICATION_ID)
    public ApplicationResponse get(@PathVariable("userId") UUID user_id, @PathVariable("applicationId") UUID app_id) {
        return service.getApplication(user_id, app_id);
    }

    @PutMapping(ApiPaths.APPLICATION_ID)
    public ApplicationResponse update(@PathVariable("userId") UUID user_id, @PathVariable("applicationId") UUID app_id,
            @Valid @RequestBody UpdateApplication request) {
        return service.updateApplication(user_id, app_id, request);
    }

    @DeleteMapping(ApiPaths.APPLICATION_ID)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("userId") UUID user_id, @PathVariable("applicationId") UUID app_id) {
        service.deleteApplication(user_id, app_id);
    }

}
