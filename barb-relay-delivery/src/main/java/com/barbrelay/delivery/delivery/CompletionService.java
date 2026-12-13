package com.barbrelay.delivery.delivery;

import com.barbrelay.contracts.auth.InternalServiceToken;
import com.barbrelay.delivery.delivery.dto.DeliveryCompletionPage;
import com.barbrelay.delivery.delivery.persistence.DeliveryStore;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class CompletionService {
    private final DeliveryStore store;
    private final InternalServiceToken token;

    public CompletionService(DeliveryStore store, InternalServiceToken token) {
        this.store = store;
        this.token = token;
    }

    public DeliveryCompletionPage list(String authorization, Instant after, UUID after_id, int size) {
        if (!token.matches(authorization))
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Service authentication required");

        if (size < 1 || size > 20 || after.isBefore(Instant.EPOCH))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid completion cursor");

        return new DeliveryCompletionPage(store.statusSnapshots(after, after_id, size));
    }
}
