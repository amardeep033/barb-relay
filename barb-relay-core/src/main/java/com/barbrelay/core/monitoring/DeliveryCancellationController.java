package com.barbrelay.core.monitoring;

import com.barbrelay.contracts.http.HttpHeaderNames;
import com.barbrelay.core.common.ApiPaths;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiPaths.API_V1_APPLICATIONS_APPLICATION_ID)
public class DeliveryCancellationController {
    private final DeliveryCancellationService service;

    public DeliveryCancellationController(DeliveryCancellationService service) { this.service = service; }

    public record Selection(@NotEmpty @Size(max = 100) List<@NotNull UUID> deliveryIds) {}

    @PostMapping("/deliveries/{deliveryId}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DeliveryCancellationService.Receipt cancel(@PathVariable UUID applicationId, @PathVariable UUID deliveryId,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String apiKey) {
        return service.request(applicationId, apiKey, List.of(deliveryId)).getFirst();
    }

    @PostMapping("/deliveries/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public List<DeliveryCancellationService.Receipt> cancelMany(@PathVariable UUID applicationId,
            @RequestHeader(value = HttpHeaderNames.API_KEY, required = false) String apiKey,
            @Valid @RequestBody Selection selection) {
        return service.request(applicationId, apiKey, selection.deliveryIds());
    }
}
